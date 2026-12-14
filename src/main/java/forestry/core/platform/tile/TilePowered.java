package forestry.core.platform.tile;

import forestry.api.core.ForestryError;
import forestry.api.core.IErrorLogic;
import forestry.core.engine.circuits.IMachineUpgradable;
import forestry.core.platform.network.IStreamableGui;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.render.TankRenderInfo;
import forestry.core.content.energy.EnergyHelper;
import forestry.core.content.energy.EnergyTransferMode;
import forestry.core.content.energy.ForestryEnergyStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import team.reborn.energy.api.EnergyStorage;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import forestry.core.platform.transfer.CommitParticipant;
import forestry.core.platform.transfer.CommitAction;

import javax.annotation.Nullable;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import forestry.core.platform.util.ValueIOUtil;

/**
 * Base class for machines that consume energy to do work.
 *
 * <p>Work is measured in "steps", not game ticks. One step happens every {@link #TICKS_PER_STEP} game
 * ticks, and a work cycle takes some number of steps to complete.
 */
public abstract class TilePowered extends TileBase implements IRenderableTile, IMachineUpgradable, IStreamableGui, IPowerHandler {
	// the number of game ticks between two work steps
	private static final int TICKS_PER_STEP = 5;

	private final ForestryEnergyStorage energyStorage;
	protected float speedMultiplier = 1.0f;
	protected float powerMultiplier = 1.0f;
	protected double outputMultiplier = 1.0f;
	// The number of steps into the current work cycle. Between 0 and stepsPerWorkCycle
	private int workCounter;
	// The number of steps a work cycle takes to complete
	private int stepsPerWorkCycle;
	// The amount of energy consumed over the course of an entire work cycle
	private int energyPerWorkCycle;
	// the number of steps that this tile has had no power
	private int noPowerTime = 0;
	private String workRecipe = "";
	private String workRecipeType = "";
	private final RecipeType<?>[] workTypes;
	private int warnedRevision = -1;
	private boolean migrationPendingSave;
	private boolean worldWorkScheduled;
	private long processingSeed = net.minecraft.world.level.levelgen.RandomSupport.generateUniqueSeed();
	private record WorkState(int counter, int steps, int energy, String recipe, String type, long seed, boolean scheduled, Object processing) {}
	private final CommitParticipant<WorkState> workJournal = new CommitParticipant<>() {
		@Override protected WorkState createSnapshot() {
			return new WorkState(workCounter, stepsPerWorkCycle, energyPerWorkCycle, workRecipe, workRecipeType, processingSeed, worldWorkScheduled, captureProcessingState());
		}
		@Override protected void readSnapshot(WorkState state) {
			workCounter = state.counter();
			stepsPerWorkCycle = state.steps();
			energyPerWorkCycle = state.energy();
			workRecipe = state.recipe();
			workRecipeType = state.type();
			processingSeed = state.seed();
			worldWorkScheduled = state.scheduled();
			restoreProcessingState(state.processing());
		}
		@Override protected void onCommitted(WorkState previous) { setChanged(); }
	};

	protected Object captureProcessingState() { return null; }
	protected void restoreProcessingState(Object state) {}

	protected final Transaction beginWorkTransaction() {
		var transaction = Transaction.openNested(Transaction.getCurrentUnsafe());
		this.workJournal.updateSnapshots(transaction);
		return transaction;
	}

	protected final void afterWorkCommit(Runnable action) {
		var transaction = Transaction.getCurrentUnsafe();
		if (transaction == null) action.run();
		else new CommitAction(action).updateSnapshots(transaction);
	}

	protected final net.minecraft.util.RandomSource workRandom() {
		var random = net.minecraft.util.RandomSource.create(this.processingSeed);
		this.processingSeed = random.nextLong();
		return random;
	}

	protected final net.minecraft.util.RandomSource previewWorkRandom() {
		var random = net.minecraft.util.RandomSource.create(this.processingSeed);
		random.nextLong();
		return random;
	}

	private static String typeKey(RecipeHolder<?> holder) {
		return BuiltInRegistries.RECIPE_TYPE.getKey(holder.value().getType()).toString();
	}

	/** Pin the first unambiguous path before work can roll back. Reserved batches verify their own terms first. */
	protected void recoverLegacyWork() {
		if (this.workTypes.length == 0 || !this.workRecipeType.isEmpty() || this.workRecipe.isEmpty()
			|| this.level == null || this.level.isClientSide()) return;
		var holder = savedWork();
		if (holder != null) bindReservedWork(holder);
	}

	@Override
	public void setLevel(Level level) {
		super.setLevel(level);
		recoverLegacyWork();
	}

	protected final boolean hasSavedWorkKey() {
		return !this.workRecipe.isEmpty() || !this.workRecipeType.isEmpty() || this.workCounter > 0;
	}

	protected final boolean matchesSavedStepCount(int steps) {
		return this.workCounter == 0 || this.stepsPerWorkCycle == steps;
	}

	protected final void bindReservedWork(RecipeHolder<?> holder) {
		// Keep an enclosing transfer reversible, but do not let an unpowered step undo migration.
		var transaction = Transaction.getCurrentUnsafe();
		if (transaction != null) this.workJournal.updateSnapshots(transaction);
		else this.migrationPendingSave = true; // Chunk attachment is too early to call setChanged().
		this.workRecipe = holder.id().identifier().toString();
		this.workRecipeType = typeKey(holder);
	}

	@Nullable
	protected RecipeHolder<?> savedWork() {
		var saved = RecipeManagers.resolveSaved(this.workRecipe, !this.workRecipeType.isEmpty(), this.workTypes);
		if (saved == null || (!this.workRecipeType.isEmpty() && !this.workRecipeType.equals(typeKey(saved)))) return null;
		return saved;
	}

	protected final void warnUnresolvedRecipe(String key) {
		int revision = RecipeManagers.getRecipeReloads();
		if (this.warnedRevision != revision) {
			this.warnedRevision = revision;
			forestry.Forestry.LOGGER.warn("Paused machine at {}: missing, ambiguous or incompatible saved recipe '{}'", getBlockPos(), key);
		}
	}

	protected final boolean hasResolvableWork() {
		return this.workCounter <= 0 || this.workTypes.length == 0 || savedWork() != null;
	}

	@Nullable
	protected final RecipeHolder<?> paidRecipe() {
		return this.workCounter > 0 ? savedWork() : null;
	}

	protected final boolean canResumeWork() {
		if (this.workCounter <= 0 || this.workTypes.length == 0) return true;
		var saved = savedWork();
		if (saved == null) {
			warnUnresolvedRecipe(this.workRecipe);
			getErrorLogic().setCondition(true, ForestryError.NO_RECIPE);
			return false;
		}
		this.workRecipe = saved.id().identifier().toString();
		this.workRecipeType = typeKey(saved);
		return true;
	}

	/** Validate data pack and addon step counts before multiplying into the persisted int fields. */
	protected final boolean configureWork(RecipeHolder<?> holder, int units, int stepsPerUnit, int energyPerUnit) {
		if (units <= 0 || units > Integer.MAX_VALUE / Math.max(stepsPerUnit, energyPerUnit)) return false;
		return configureWork(holder, units * stepsPerUnit, units * energyPerUnit);
	}

	protected final boolean configureWork(RecipeHolder<?> holder, int steps, int energy) {
		if (!canResumeWork()) return false;
		configureWork(holder.id().identifier().toString(), steps, energy);
		this.workRecipeType = typeKey(holder);
		return true;
	}

	/** Stable recipe identity preserves paid progress on reload, but resets it when the recipe changes. */
	protected final void configureWork(String recipe, int steps, int energy) {
		if (!this.workRecipe.equals(recipe) || this.stepsPerWorkCycle != Math.max(1, steps)
			|| this.energyPerWorkCycle != EnergyHelper.scaleForDifficulty(energy)) this.workCounter = 0;
		this.workRecipe = recipe;
		this.workRecipeType = "";
		this.stepsPerWorkCycle = Math.max(1, steps);
		setEnergyPerWorkCycle(energy);
	}

	protected enum CycleResult { BLOCKED, PROGRESS, COMPLETE }
	protected CycleResult completeWorkCycle() { return workCycle() ? CycleResult.COMPLETE : CycleResult.BLOCKED; }

	/** World edits are irreversible side effects: spend the saved work credit only after root commit. */
	protected final CycleResult deferWorldWork(java.util.function.BooleanSupplier work) {
		this.worldWorkScheduled = true;
		afterWorkCommit(() -> forestry.core.platform.transfer.WorldWorkQueue.enqueue(this.level, () -> {
			this.worldWorkScheduled = false;
			if (isRemoved()) return;
			if (work.getAsBoolean()) this.workCounter = 0;
			setChanged();
		}));
		return CycleResult.PROGRESS;
	}

	protected TilePowered(BlockEntityType<?> type, BlockPos pos, BlockState state, int maxTransfer, int capacity) {
		this(type, pos, state, maxTransfer, capacity, new RecipeType<?>[0]);
	}

	protected TilePowered(BlockEntityType<?> type, BlockPos pos, BlockState state, int maxTransfer, int capacity, RecipeType<?>... workTypes) {
		super(type, pos, state);
		this.workTypes = workTypes;

		this.energyStorage = EnergyHelper.createStorage(maxTransfer, capacity, EnergyTransferMode.RECEIVE, this::setChanged);

		this.stepsPerWorkCycle = 4;
	}

	public ForestryEnergyStorage getEnergyManager() {
		return this.energyStorage;
	}

	public int getWorkCounter() {
		return this.workCounter;
	}

	public void setStepsPerWorkCycle(int stepsPerWorkCycle) {
		this.stepsPerWorkCycle = stepsPerWorkCycle;
		this.workCounter = 0;
	}

	public int getStepsPerWorkCycle() {
		if (this.level.isClientSide()) {
			return this.stepsPerWorkCycle;
		}
		return Math.round(this.stepsPerWorkCycle / this.speedMultiplier);
	}

	// energy drawn per step is energyPerWorkCycle / stepsPerWorkCycle
	public void setEnergyPerWorkCycle(int energyPerWorkCycle) {
		this.energyPerWorkCycle = EnergyHelper.scaleForDifficulty(energyPerWorkCycle);
	}

	public int getEnergyPerWorkCycle() {
		return Math.round(this.energyPerWorkCycle * this.powerMultiplier);
	}

	/* STATE INFORMATION */
	public boolean hasResourcesMin(float percentage) {
		return false;
	}

	public boolean hasFuelMin(float percentage) {
		return false;
	}

	// Called every tick to determine whether the tile can start working or continue working
	public abstract boolean hasWork();

	@Override
	public void serverTick(Level level, BlockPos pos, BlockState state) {
		super.serverTick(level, pos, state);

		if (this.migrationPendingSave) {
			this.migrationPendingSave = false;
			setChanged();
		}
		if (!updateOnInterval(TICKS_PER_STEP)) {
			return;
		}

		IErrorLogic errorLogic = getErrorLogic();

		boolean disabled = isRedstoneActivated();
		errorLogic.setCondition(disabled, ForestryError.DISABLED_BY_REDSTONE);
		if (disabled) {
			recoverLegacyWork();
			return;
		}
		processWorkStep();
	}

	/** One paid step, including final conversion, is atomic with a caller's transaction. */
	public final boolean processWorkStep() {
		if (this.worldWorkScheduled) return false;
		recoverLegacyWork();
		try (var transaction = beginWorkTransaction()) {
			if (!hasWork()) return false;
			int steps = Math.max(1, getStepsPerWorkCycle());
			if (this.workCounter < steps) {
				if (!EnergyHelper.consumeEnergyToDoWork(this.energyStorage, steps, getEnergyPerWorkCycle())) {
					if (++this.noPowerTime > 4) getErrorLogic().setCondition(true, ForestryError.NO_POWER);
					return false;
				}
				this.workCounter++;
			}
			if (this.workCounter >= steps) {
				CycleResult result = completeWorkCycle();
				if (result == CycleResult.BLOCKED) return false;
				if (result == CycleResult.COMPLETE) this.workCounter = 0;
			}
			getErrorLogic().setCondition(false, ForestryError.NO_POWER);
			this.noPowerTime = 0;
			transaction.commit();
			return true;
		}
	}

	// Called when the tile reaches the end of a work cycle. Consume inputs and produce outputs here.
	protected abstract boolean workCycle();

	// Returns the width for a progress bar. pixels is the full width of the progress bar.
	public int getProgressScaled(int pixels) {
		int stepsPerWorkCycle = getStepsPerWorkCycle();
		if (stepsPerWorkCycle == 0) {
			return 0;
		}

		return this.workCounter * pixels / stepsPerWorkCycle;
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		recoverLegacyWork();
		CompoundTag nbt = new CompoundTag();
		HolderLookup.Provider registries = this.level != null ? this.level.registryAccess() : net.minecraft.core.RegistryAccess.EMPTY;
		super.saveAdditional(output);
		this.energyStorage.write(nbt, registries);
		output.putInt("WorkCounter", this.workCounter);
		output.putInt("WorkSteps", this.stepsPerWorkCycle);
		output.putInt("WorkEnergy", this.energyPerWorkCycle);
		output.putString("WorkRecipe", this.workRecipe);
		if (!this.workRecipeType.isEmpty()) output.putString("WorkRecipeType", this.workRecipeType);
		output.putLong("ProcessingSeed", this.processingSeed);

		ValueIOUtil.mergeInto(output, nbt);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		CompoundTag nbt = ValueIOUtil.toTag(input);
		HolderLookup.Provider registries = input.lookup();
		super.loadAdditional(input);
		this.speedMultiplier = 1.0f;
		this.powerMultiplier = 1.0f;
		this.outputMultiplier = 1.0;
		this.energyStorage.read(nbt, registries);
		this.workCounter = Math.max(0, input.getIntOr("WorkCounter", 0));
		this.stepsPerWorkCycle = Math.max(1, input.getIntOr("WorkSteps", this.stepsPerWorkCycle));
		this.energyPerWorkCycle = Math.max(0, input.getIntOr("WorkEnergy", this.energyPerWorkCycle));
		this.workRecipe = input.getStringOr("WorkRecipe", "");
		this.workRecipeType = input.getStringOr("WorkRecipeType", "");
		this.migrationPendingSave = false;
		this.warnedRevision = -1;
		this.processingSeed = input.getLongOr("ProcessingSeed", this.processingSeed);
	}

	@Override
	public void writeGuiData(RegistryFriendlyByteBuf data) {
		this.energyStorage.writeData(data);
		data.writeVarInt(this.workCounter);
		data.writeVarInt(getStepsPerWorkCycle());
	}

	@Override
	public void readGuiData(RegistryFriendlyByteBuf data) {
		this.energyStorage.readData(data);
		this.workCounter = data.readVarInt();
		this.stepsPerWorkCycle = data.readVarInt();
	}

	/* IMachineUpgradable */
	protected final void loadMachineUpgrade(forestry.api.core.circuits.ICircuitBoard board) {
		int savedWork = this.workCounter;
		board.onLoad(this);
		this.workCounter = savedWork;
	}

	/* IMachineUpgradable */
	public void applyMachineUpgrade(double speedChange, double powerChange, double outputChange) {
		this.speedMultiplier += speedChange;
		this.powerMultiplier += powerChange;
		this.outputMultiplier *= outputChange;
		this.workCounter = 0;
	}

	/* IMachineUpgradable */
	@Override
	public void removeMachineUpgrade(double speedChange, double powerChange, double outputChange) {
		this.speedMultiplier -= speedChange;
		this.powerMultiplier -= powerChange;
		this.outputMultiplier /= outputChange;
		this.workCounter = 0;

		if (Float.isNaN((float) this.outputMultiplier)) {
			this.outputMultiplier = 1.0f;
		}
	}

	/* IRenderableTile */
	@Override
	public TankRenderInfo getResourceTankInfo() {
		return TankRenderInfo.EMPTY;
	}

	@Override
	public TankRenderInfo getProductTankInfo() {
		return TankRenderInfo.EMPTY;
	}

	@Nullable
	public EnergyStorage getEnergyStorage(@Nullable Direction facing) {
		return this.remove ? null : this.energyStorage;
	}
}
