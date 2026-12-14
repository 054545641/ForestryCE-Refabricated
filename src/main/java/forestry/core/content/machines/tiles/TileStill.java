package forestry.core.content.machines.tiles;

import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;

import com.google.common.base.Preconditions;
import forestry.api.core.ForestryError;
import forestry.api.core.IErrorLogic;
import forestry.api.core.machines.IStillRecipe;
import forestry.core.platform.config.Constants;
import forestry.core.platform.fluids.FilteredTank;
import forestry.core.platform.fluids.FluidHelper;
import forestry.core.platform.fluids.FluidRecipeFilter;
import forestry.core.platform.fluids.TankManager;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.render.TankRenderInfo;
import forestry.core.platform.tile.ILiquidTankTile;
import forestry.core.platform.tile.TilePowered;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.content.machines.blocks.BlockFactoryPlain;
import forestry.core.content.machines.features.FactoryTiles;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.gui.ContainerStill;
import forestry.core.content.machines.inventory.InventoryStill;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.fluids.FluidUnits;
import net.fabricmc.fabric.api.transfer.v1.storage.SlottedStorage;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;

import javax.annotation.Nullable;
import java.util.Objects;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import forestry.core.platform.util.ValueIOUtil;

public class TileStill extends TilePowered implements WorldlyContainer, ILiquidTankTile {
	private static final int ENERGY_PER_RECIPE_TIME = 200;

	private final FilteredTank resourceTank;
	private final FilteredTank productTank;
	private final TankManager tankManager;

	@Nullable
	private IStillRecipe currentRecipe;
	private int recipeRevision = -1;
	private FluidVolume bufferedLiquid = FluidVolume.EMPTY;
	// A legacy Buffer has already been withdrawn. Never redirect it to another output after reload.
	@Nullable private BufferedBatch bufferedBatch;
	private record BufferedBatch(String key, int cycles, long inputAmount, FluidVolume output) {
		static BufferedBatch of(String key, IStillRecipe recipe) {
			return new BufferedBatch(key, recipe.getCyclesPerUnit(), recipe.getFluidIngredient().amount(), recipe.getOutput());
		}
	}
	private record ProcessingState(IStillRecipe recipe, int revision, FluidVolume buffer, BufferedBatch batch) {}
	@Override protected Object captureProcessingState() { return new ProcessingState(this.currentRecipe, this.recipeRevision, this.bufferedLiquid.copy(), this.bufferedBatch); }
	@Override protected void restoreProcessingState(Object state) {
		var previous = (ProcessingState) state;
		this.currentRecipe = previous.recipe();
		this.recipeRevision = previous.revision();
		this.bufferedLiquid = previous.buffer();
		this.bufferedBatch = previous.batch();
	}

	public TileStill(BlockPos pos, BlockState state) {
		super(FactoryTiles.STILL.tileType(), pos, state, 1100, 80000, FactoryRecipeTypes.STILL.type());
		setInternalInventory(new InventoryStill(this));

		this.resourceTank = FluidRecipeFilter.STILL_INPUT.applyTo(new FilteredTank(Constants.PROCESSOR_TANK_CAPACITY, true, true));
		this.productTank = new FilteredTank(Constants.PROCESSOR_TANK_CAPACITY, false, true).setFilter(FluidRecipeFilter.STILL_OUTPUT);
		this.tankManager = new TankManager(this, this.resourceTank, this.productTank);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		CompoundTag compoundNBT = new CompoundTag();
		HolderLookup.Provider registries = this.level != null ? this.level.registryAccess() : net.minecraft.core.RegistryAccess.EMPTY;
		super.saveAdditional(output);
        this.tankManager.write(output);

		if (!this.bufferedLiquid.isEmpty()) {
			output.store("Buffer", FluidVolume.CODEC, this.bufferedLiquid);
			var batch = this.bufferedBatch;
			if (batch != null) {
				output.putString("BufferRecipe", batch.key());
				output.putInt("BufferCycles", batch.cycles());
				output.putLong("BufferInputAmount", batch.inputAmount());
				output.store("BufferOutput", FluidVolume.CODEC, batch.output());
			}
		}
	
		ValueIOUtil.mergeInto(output, compoundNBT);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		CompoundTag compoundNBT = ValueIOUtil.toTag(input);
		HolderLookup.Provider registries = input.lookup();
		super.loadAdditional(input);
		this.currentRecipe = null;
        this.tankManager.read(compoundNBT, registries);

		this.bufferedLiquid = input.read("Buffer", FluidVolume.CODEC).orElse(FluidVolume.EMPTY);
		String key = input.getStringOr("BufferRecipe", "");
		this.bufferedBatch = key.isEmpty() || this.bufferedLiquid.isEmpty() ? null :
			new BufferedBatch(key, input.read("BufferCycles", FluidUnits.POSITIVE_INT).orElse(0), input.read("BufferInputAmount", FluidUnits.AMOUNT).orElse(0L),
				input.read("BufferOutput", FluidVolume.CODEC).orElse(FluidVolume.EMPTY));
		recoverLegacyWork();
	}

	@Override
	protected void recoverLegacyWork() {
		if (this.bufferedLiquid.isEmpty()) {
			super.recoverLegacyWork();
			return;
		}
		if (this.bufferedBatch != null || this.level == null || this.level.isClientSide()) return;
		var holder = super.savedWork();
		if (!hasSavedWorkKey()) {
			// Very old buffers may predate WorkRecipe. Never choose a winner by iteration order.
			var candidates = RecipeUtils.getRecipeHolders(RecipeManagers.getRecipeMap(), FactoryRecipeTypes.STILL)
				.filter(candidate -> canRecoverBuffer(candidate.value())).limit(2).toList();
			if (candidates.size() != 1) return;
			holder = candidates.getFirst();
		}
		if (holder == null || !(holder.value() instanceof IStillRecipe recipe) || !canRecoverBuffer(recipe)) return;
		var batch = BufferedBatch.of(holder.id().identifier().toString(), recipe);
		bindReservedWork(holder);
		this.bufferedBatch = batch;
	}

	private boolean canRecoverBuffer(IStillRecipe recipe) {
		// A legacy buffer may contain several batches, but a fractional last batch can never be drained.
		long reserved = this.bufferedLiquid.amount();
		int steps = recipe.getCyclesPerUnit();
		long perStep = recipe.getFluidIngredient().amount();
		return matchesSavedStepCount(steps) && recipe.matches(this.bufferedLiquid) && batchFits(recipe, reserved)
			&& perStep > 0 && reserved % (perStep * steps) == 0;
	}

	private static boolean batchFits(IStillRecipe recipe, long inputLimit) {
		int steps = recipe.getCyclesPerUnit();
		return steps > 0 && steps <= Integer.MAX_VALUE / ENERGY_PER_RECIPE_TIME
			&& recipe.getFluidIngredient().amount() <= inputLimit / steps
			&& recipe.getOutput().amount() <= Long.MAX_VALUE / steps;
	}

	@Nullable
	@Override
	protected RecipeHolder<?> savedWork() {
		// Do not migrate a key by itself if its original recipe cannot consume the buffer.
		if (!this.bufferedLiquid.isEmpty() && this.bufferedBatch == null) return null;
		return super.savedWork();
	}

	@Override
	public void writeData(RegistryFriendlyByteBuf data) {
		super.writeData(data);
        this.tankManager.writeData(data);
	}

	@Override
	public void readData(RegistryFriendlyByteBuf data) {
		super.readData(data);
        this.tankManager.readData(data);
	}

	@Override
	public void serverTick(Level level, BlockPos pos, BlockState state) {
		super.serverTick(level, pos, state);

		if (updateOnInterval(20)) {
			FluidHelper.drainContainers(this.tankManager, this, InventoryStill.SLOT_CAN);

			FluidVolume fluidStack = this.productTank.getFluid();
			if (!fluidStack.isEmpty()) {
				FluidHelper.fillContainers(this.tankManager, this, InventoryStill.SLOT_RESOURCE, InventoryStill.SLOT_PRODUCT, fluidStack.getFluid(), true);
			}

			TankRenderInfo resourceTankInfo = this.getResourceTankInfo();
			TankRenderInfo productTankInfo = this.getProductTankInfo();

			int newLevelLeft = resourceTankInfo.getLevel().getLevelScaled(4);
			int newLevelRight = productTankInfo.getLevel().getLevelScaled(4);
			boolean update = false;

			if (state.hasProperty(BlockFactoryPlain.TANK_RESOURCE_LEVEL) &&
				state.getValue(BlockFactoryPlain.TANK_RESOURCE_LEVEL) != newLevelLeft) {
				state = state.setValue(BlockFactoryPlain.TANK_RESOURCE_LEVEL, newLevelLeft);
				update = true;
			}

			if (state.hasProperty(BlockFactoryPlain.TANK_PRODUCT_LEVEL) &&
				state.getValue(BlockFactoryPlain.TANK_PRODUCT_LEVEL) != newLevelRight) {
				state = state.setValue(BlockFactoryPlain.TANK_PRODUCT_LEVEL, newLevelRight);
				update = true;
			}

			if (update) {
				level.setBlock(pos, state, BlockFactoryPlain.UPDATE_CLIENTS);
			}
		}
	}

	@Override
	public boolean workCycle() {
		if (this.currentRecipe == null || this.recipeRevision != RecipeManagers.getRecipeReloads()) return false;
		int cycles = this.currentRecipe.getCyclesPerUnit();
		FluidVolume output = this.currentRecipe.getOutput();

		FluidVolume input = this.currentRecipe.getFluidIngredient().resolve(recipeLiquid());
		if (input.isEmpty()) return false;
		long amount = Math.multiplyExact(input.amount(), cycles);
		FluidVolume product = output.copyWithAmount(Math.multiplyExact(output.amount(), cycles));
		try (var tx = beginWorkTransaction()) {
			if (this.bufferedLiquid.isEmpty()) {
				if (this.resourceTank.extractInternal(input.variant(), amount, tx) != amount) return false;
			} else {
				if (!FluidVolume.isSameFluidSameComponents(this.bufferedLiquid, input) || this.bufferedLiquid.getAmount() < amount) return false;
				this.bufferedLiquid = this.bufferedLiquid.copyWithAmount(this.bufferedLiquid.getAmount() - amount);
				if (this.bufferedLiquid.isEmpty()) this.bufferedBatch = null;
			}
			if (!product.isEmpty() && this.productTank.insertInternal(product.variant(), product.getAmount(), tx) != product.getAmount()) return false;
			tx.commit();
		}

		return true;
	}

	private FluidVolume recipeLiquid() {
		return this.bufferedLiquid.isEmpty() ? this.resourceTank.getFluid() : this.bufferedLiquid;
	}

	private void checkRecipe() {
		recoverLegacyWork();
		FluidVolume recipeLiquid = recipeLiquid();

		int revision = RecipeManagers.getRecipeReloads();
		if (this.recipeRevision != revision || this.currentRecipe == null || !this.currentRecipe.matches(recipeLiquid)) {
			Level level = Objects.requireNonNull(this.level);
			this.recipeRevision = revision;
			this.currentRecipe = null;
			RecipeHolder<IStillRecipe> holder;
			if (this.bufferedLiquid.isEmpty()) {
				holder = RecipeUtils.getStillRecipeHolder(RecipeUtils.getRecipeMap(level), paidRecipe(), recipeLiquid);
			} else {
				if (this.bufferedBatch == null) {
					canResumeWork();
					return;
				}
				holder = RecipeManagers.resolveSaved(this.bufferedBatch.key(), true, FactoryRecipeTypes.STILL);
				if (holder == null || holder != savedWork() || !holder.value().matches(recipeLiquid)
					|| !this.bufferedBatch.equals(BufferedBatch.of(this.bufferedBatch.key(), holder.value()))) {
					warnUnresolvedRecipe(this.bufferedBatch.key());
					return;
				}
			}
			if (holder != null) {
				int recipeTime = holder.value().getCyclesPerUnit();
				if (!batchFits(holder.value(), Long.MAX_VALUE)) return;
				if (configureWork(holder, recipeTime, ENERGY_PER_RECIPE_TIME * recipeTime)) {
					this.currentRecipe = holder.value();
				}
			} else {
				canResumeWork();
			}
		}
	}

	@Override
	public boolean hasWork() {
		checkRecipe();

		boolean hasRecipe = this.currentRecipe != null;
		boolean hasTankSpace = true;
		boolean hasLiquidResource = true;

		if (hasRecipe) {
			int cycles = this.currentRecipe.getCyclesPerUnit();
			FluidVolume output = this.currentRecipe.getOutput();
			FluidVolume fluidStack = output.copyWithAmount(Math.multiplyExact(output.amount(), cycles));
			hasTankSpace = FluidHelper.simulateFill(this.productTank.internal(), fluidStack) == fluidStack.amount();
			FluidVolume input = this.currentRecipe.getFluidIngredient().resolve(recipeLiquid());
			hasLiquidResource = !input.isEmpty();
			if (hasLiquidResource) {
				var batch = input.withAmount(Math.multiplyExact(input.amount(), cycles));
				hasLiquidResource = this.bufferedLiquid.isEmpty()
					? FluidVolume.matches(batch, FluidHelper.simulateDrain(this.resourceTank.internal(), batch))
					: this.bufferedLiquid.amount() >= batch.amount();
			}
		}

		IErrorLogic errorLogic = getErrorLogic();
		errorLogic.setCondition(!hasRecipe, ForestryError.NO_RECIPE);
		errorLogic.setCondition(!hasTankSpace, ForestryError.NO_SPACE_TANK);
		errorLogic.setCondition(!hasLiquidResource, ForestryError.NO_RESOURCE_LIQUID);

		return hasRecipe && hasLiquidResource && hasTankSpace;
	}

	@Override
	public TankRenderInfo getResourceTankInfo() {
		return new TankRenderInfo(this.resourceTank);
	}

	@Override
	public TankRenderInfo getProductTankInfo() {
		return new TankRenderInfo(this.productTank);
	}


	@Override
	public TankManager getTankManager() {
		return this.tankManager;
	}


	public SlottedStorage<FluidVariant> getFluidHandler(@Nullable Direction facing) {
		return this.tankManager;
	}

	@Override
	public AbstractContainerMenu createMenu(int windowId, Inventory inv, Player player) {
		return new ContainerStill(windowId, player.getInventory(), this);
	}

}
