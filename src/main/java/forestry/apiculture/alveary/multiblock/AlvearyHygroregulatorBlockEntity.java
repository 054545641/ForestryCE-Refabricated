package forestry.apiculture.alveary.multiblock;

import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import forestry.core.platform.transfer.CommitParticipant;
import forestry.core.platform.transfer.CommitAction;
import forestry.api.core.climate.IClimateControlled;
import forestry.api.core.multiblock.IAlvearyComponent;
import forestry.apiculture.alveary.AlvearyBlock;
import forestry.api.core.machines.IHygroregulatorRecipe;
import forestry.apiculture.features.ApicultureRecipeTypes;
import forestry.apiculture.alveary.AlvearyHygroregulatorMenu;
import forestry.apiculture.alveary.AlvearyHygroregulatorInventory;
import forestry.core.platform.config.Constants;
import forestry.core.platform.data.LogicalData;
import forestry.core.platform.fluids.FilteredTank;
import forestry.core.platform.fluids.FluidHelper;
import forestry.core.platform.fluids.FluidRecipeFilter;
import forestry.core.platform.fluids.TankManager;
import forestry.api.core.IInventoryAdapter;
import forestry.core.platform.tile.ILiquidTankTile;
import forestry.core.platform.util.RecipeUtils;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.level.block.state.BlockState;
import forestry.api.core.fluids.FluidVolume;
import net.fabricmc.fabric.api.transfer.v1.storage.SlottedStorage;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;

import javax.annotation.Nullable;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import forestry.core.platform.util.ValueIOUtil;

public class AlvearyHygroregulatorBlockEntity extends AbstractAlvearyBlockEntity implements Container, ILiquidTankTile, IAlvearyComponent.Climatiser<AlvearyMultiblockLogic>, IAlvearyComponent.HasInventory {
	// Both of these lived in core (FluidRecipeFilter and RecipeUtils) and named the hygroregulator
	// recipe type, which is apiculture's. This tile is their only consumer
	private static final FluidRecipeFilter HYGROREGULATOR_INPUT = new FluidRecipeFilter(() -> RecipeUtils.getRecipes(RecipeUtils.getRecipeMap(), ApicultureRecipeTypes.HYGROREGULATOR).map(IHygroregulatorRecipe::getFluidIngredient));

	private final TankManager tankManager;
	private final FilteredTank liquidTank;
	private final IInventoryAdapter inventory;

	private record Effect(byte humidity, byte temperature) {
		static Effect of(IHygroregulatorRecipe recipe) {
			return new Effect(recipe.getHumiditySteps(), recipe.getTemperatureSteps());
		}
	}

	// Liquid is withdrawn once. A positive timer without an effect is an unresolved legacy save.
	private record Batch(int ticks, FluidVolume liquid, @Nullable Effect effect) {
		static final Batch IDLE = new Batch(0, FluidVolume.EMPTY, null);
	}
	private Batch batch = Batch.IDLE;
	private final CommitParticipant<Batch> workJournal = new CommitParticipant<>() {
		@Override protected Batch createSnapshot() { return batch; }
		@Override protected void readSnapshot(Batch previous) { batch = previous; }
		@Override protected void onCommitted(Batch previous) { if (batch != previous) setChanged(); }
	};

	public AlvearyHygroregulatorBlockEntity(BlockPos pos, BlockState state) {
		super(AlvearyBlock.Type.HYGROREGULATOR, pos, state);

		this.inventory = new AlvearyHygroregulatorInventory(this);
		this.liquidTank = HYGROREGULATOR_INPUT.applyTo(new FilteredTank(Constants.PROCESSOR_TANK_CAPACITY));
		this.tankManager = new TankManager(this, this.liquidTank);
	}

	@Override
	public IInventoryAdapter getInternalInventory() {
		return this.inventory;
	}

	@Override
	public boolean allowsAutomation() {
		return true;
	}

	/* UPDATING */
	@Override
	public void changeClimate(int tickCount, IClimateControlled climateControlled) {
		try (var transaction = Transaction.openNested(Transaction.getCurrentUnsafe())) {
			this.workJournal.updateSnapshots(transaction);
			if (this.batch.ticks() == 0) {
				var available = this.liquidTank.getFluid();
				var recipe = RecipeUtils.getMatchingRecipe(RecipeUtils.getRecipeMap(), ApicultureRecipeTypes.HYGROREGULATOR,
					candidate -> candidate.getFluidIngredient().test(available));
				if (recipe != null) {
					var fluid = recipe.getFluidIngredient().resolve(available);
					if (fluid.isEmpty() || this.liquidTank.extractInternal(fluid.variant(), fluid.amount(), transaction) != fluid.amount()) return;
					this.batch = new Batch(duration(recipe), fluid, Effect.of(recipe));
				}
			} else if (this.batch.effect() == null) {
				recoverLegacyEffect();
				if (this.batch.effect() == null) return;
			}
			var effect = this.batch.effect();
			if (effect != null) {
				this.batch = this.batch.ticks() == 1 ? Batch.IDLE : new Batch(this.batch.ticks() - 1, this.batch.liquid(), effect);
				new CommitAction(() -> {
					climateControlled.addHumidityChange(effect.humidity());
					climateControlled.addTemperatureChange(effect.temperature());
				}).updateSnapshots(transaction);
			}
			if (tickCount % 20 == 0) FluidHelper.drainContainers(this.tankManager, this, 0);
			transaction.commit();
		}
	}

	/* SAVING & LOADING */
	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		var tag = ValueIOUtil.toTag(input);
		this.tankManager.read(tag, input.lookup());
		int remaining = input.getIntOr("TransferTime", 0);
		this.batch = Batch.IDLE;
		if (remaining > 0) {
			var liquid = input.read("CurrentLiquid", FluidVolume.CODEC).orElse(FluidVolume.EMPTY);
			var effect = tag.getByte("CurrentHumiditySteps").flatMap(humidity ->
				tag.getByte("CurrentTemperatureSteps").map(temperature -> new Effect(humidity, temperature)));
			this.batch = new Batch(remaining, liquid, effect.orElse(null));
			recoverLegacyEffect();
		}
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		// Unassembled members may have seen a recipe reload without ever receiving a climate tick.
		recoverLegacyEffect();
		super.saveAdditional(output);
		this.tankManager.write(output);
		output.putInt("TransferTime", this.batch.ticks());
		if (!this.batch.liquid().isEmpty()) output.store("CurrentLiquid", FluidVolume.CODEC, this.batch.liquid());
		var effect = this.batch.effect();
		if (effect != null) {
			output.putByte("CurrentHumiditySteps", effect.humidity());
			output.putByte("CurrentTemperatureSteps", effect.temperature());
		}
	}

	/* ILIQUIDTANKCONTAINER */
	@Override
	public TankManager getTankManager() {
		return this.tankManager;
	}

	@Nullable
	public SlottedStorage<FluidVariant> getFluidHandler(@Nullable Direction facing) {
		return this.tankManager;
	}

	@Override
	public AbstractContainerMenu createMenu(int windowId, Inventory inv, Player player) {
		return new AlvearyHygroregulatorMenu(windowId, inv, this);
	}

	private static int duration(IHygroregulatorRecipe recipe) {
		return recipe.getRetainTime() > 0 ? recipe.getRetainTime() : 20;
	}

	private void recoverLegacyEffect() {
		if (this.batch.ticks() <= 0 || this.batch.effect() != null) return;
		if (!LogicalData.isServer() || (this.level != null && this.level.isClientSide())) return;
		var liquid = this.batch.liquid();
		if (liquid.isEmpty()) return;
		// Old saves recorded the exact withdrawal after at least one tick had already been applied.
		// Never let the order of overlapping recipes decide which effect the remaining ticks receive.
		Effect match = null;
		for (var holder : RecipeUtils.getRecipeMap().byType(ApicultureRecipeTypes.HYGROREGULATOR.type())) {
			var recipe = holder.value();
			if (duration(recipe) <= this.batch.ticks() || !recipe.getFluidIngredient().resolve(liquid).equals(liquid)) continue;
			var effect = Effect.of(recipe);
			if (match != null && !match.equals(effect)) return;
			match = effect;
		}
		if (match == null) return;
		// A save may run inside an enclosing transfer. Keep the inferred effect only if it commits.
		var transaction = Transaction.getCurrentUnsafe();
		if (transaction != null) this.workJournal.updateSnapshots(transaction);
		this.batch = new Batch(this.batch.ticks(), liquid, match);
	}
}
