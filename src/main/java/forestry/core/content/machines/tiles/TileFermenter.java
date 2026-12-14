package forestry.core.content.machines.tiles;

import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.transaction.TransactionContext;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import forestry.api.core.fluids.FluidUnits;
import java.util.Objects;

import forestry.api.core.ForestryError;
import forestry.api.core.IErrorLogic;
import forestry.api.core.machines.fuels.FermenterFuel;
import forestry.api.core.machines.IFermenterRecipe;
import forestry.core.platform.config.Constants;
import forestry.core.platform.fluids.FilteredTank;
import forestry.core.platform.fluids.FluidHelper;
import forestry.core.platform.fluids.FluidRecipeFilter;
import forestry.core.platform.fluids.TankManager;
import forestry.core.platform.render.TankRenderInfo;
import forestry.core.platform.tile.ILiquidTankTile;
import forestry.core.platform.tile.TilePowered;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.blocks.BlockFactoryPlain;
import forestry.core.content.machines.features.FactoryTiles;
import forestry.core.content.machines.gui.ContainerFermenter;
import forestry.core.content.machines.inventory.InventoryFermenter;
import forestry.core.content.machines.recipes.FermenterRecipe;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluids;
import forestry.api.core.fluids.FluidVolume;
import net.fabricmc.fabric.api.transfer.v1.storage.SlottedStorage;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;

import javax.annotation.Nullable;
import forestry.api.ForestryDataMaps;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import forestry.core.platform.util.ValueIOUtil;

public class TileFermenter extends TilePowered implements WorldlyContainer, ILiquidTankTile {
	private final FilteredTank resourceTank;
	private final FilteredTank productTank;
	private final TankManager tankManager;

	@Nullable
	private RecipeHolder<IFermenterRecipe> currentRecipe;
	private float currentResourceModifier;
	private int fermentationTime = 0;
	private int fermentationTotalTime = 0;
	private int outputProcessed;
	private int fuelBurnTime = 0;
	private int fuelTotalTime = 0;
	private int fuelCurrentFerment = 0;
	@Nullable
	private Batch batch;
	private record Batch(String key, boolean pathKey, @Nullable CompoundTag signature, FluidVolume input) {}
	private record ProcessingState(RecipeHolder<IFermenterRecipe> recipe, Batch active, float modifier,
		int time, int total, int processed, int fuel, int fuelTotal, int perCycle) {}
	@Override protected Object captureProcessingState() {
		return new ProcessingState(this.currentRecipe, this.batch, this.currentResourceModifier,
			this.fermentationTime, this.fermentationTotalTime, this.outputProcessed, this.fuelBurnTime, this.fuelTotalTime, this.fuelCurrentFerment);
	}
	@Override protected void restoreProcessingState(Object value) {
		var previous = (ProcessingState) value;
		this.currentRecipe = previous.recipe();
		this.batch = previous.active();
		this.currentResourceModifier = previous.modifier();
		this.fermentationTime = previous.time();
		this.fermentationTotalTime = previous.total();
		this.outputProcessed = previous.processed();
		this.fuelBurnTime = previous.fuel();
		this.fuelTotalTime = previous.fuelTotal();
		this.fuelCurrentFerment = previous.perCycle();
	}
	@Override protected CycleResult completeWorkCycle() {
		int before = this.fermentationTime;
		if (workCycle()) return CycleResult.COMPLETE;
		return this.fermentationTime != before ? CycleResult.PROGRESS : CycleResult.BLOCKED;
	}

	public TileFermenter(BlockPos pos, BlockState state) {
		super(FactoryTiles.FERMENTER.tileType(), pos, state, 2000, 80000, FactoryRecipeTypes.FERMENTER.type());
		setEnergyPerWorkCycle(4200);
		setInternalInventory(new InventoryFermenter(this));

		this.resourceTank = FluidRecipeFilter.FERMENTER_INPUT.applyTo(new FilteredTank(Constants.PROCESSOR_TANK_CAPACITY, true, false),
			this::acceptsBatchFluid);
		this.productTank = new FilteredTank(Constants.PROCESSOR_TANK_CAPACITY, false, true).setFilter(FluidRecipeFilter.FERMENTER_OUTPUT);

		// only finished product may leave through automation
		this.tankManager = new TankManager(this, this.resourceTank, this.productTank);
	}

	private boolean acceptsBatchFluid(FluidVolume fluid) {
		if (this.batch == null) return true;
		// The input tank cannot be drained by automation. Never let a refill guess the reserved variant.
		if (this.batch.input().isEmpty()) recoverLegacyWork();
		return !this.batch.input().isEmpty() && FluidVolume.isSameFluidSameComponents(fluid, this.batch.input());
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		CompoundTag compoundNBT = new CompoundTag();
		HolderLookup.Provider registries = this.level != null ? this.level.registryAccess() : net.minecraft.core.RegistryAccess.EMPTY;
		super.saveAdditional(output);

		compoundNBT.putInt("FermentationTime", this.fermentationTime);
		compoundNBT.putInt("FermentationTotalTime", this.fermentationTotalTime);
		compoundNBT.putInt("FuelBurnTime", this.fuelBurnTime);
		compoundNBT.putInt("FuelTotalTime", this.fuelTotalTime);
		compoundNBT.putInt("FuelCurrentFerment", this.fuelCurrentFerment);
		if (this.batch != null) {
			if (this.outputProcessed != 0) output.putInt("FermentationOutputProcessed", this.outputProcessed);
			output.putString("ActiveRecipe", this.batch.key());
			if (this.batch.pathKey()) output.putBoolean("ActiveRecipeKey", true);
			if (this.batch.signature() != null) output.store("ActiveRecipeSignature", CompoundTag.CODEC, this.batch.signature());
		}
		output.putFloat("ResourceModifier", this.currentResourceModifier);

        this.tankManager.write(output);

		ValueIOUtil.mergeInto(output, compoundNBT);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		CompoundTag compoundNBT = ValueIOUtil.toTag(input);
		HolderLookup.Provider registries = input.lookup();
		super.loadAdditional(input);

        this.fermentationTime = compoundNBT.getIntOr("FermentationTime", 0);
        this.fermentationTotalTime = compoundNBT.getIntOr("FermentationTotalTime", 0);
        this.fuelBurnTime = compoundNBT.getIntOr("FuelBurnTime", 0);
        this.fuelTotalTime = compoundNBT.getIntOr("FuelTotalTime", 0);
        this.fuelCurrentFerment = compoundNBT.getIntOr("FuelCurrentFerment", 0);
		String active = input.getStringOr("ActiveRecipe", "");
		var signature = input.read("ActiveRecipeSignature", CompoundTag.CODEC).orElse(null);
		var fluid = signature == null ? FluidVolume.EMPTY : signature.getCompound("Fluid")
			.flatMap(tag -> FluidVolume.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), tag).result())
			.orElse(FluidVolume.EMPTY);
		this.batch = this.fermentationTime > 0 ? new Batch(active, input.getBooleanOr("ActiveRecipeKey", false), signature, fluid) : null;
		// Old saves have already dispensed their rounded cycles. Start accounting at the remaining input.
		this.outputProcessed = this.batch == null ? 0 : input.getIntOr("FermentationOutputProcessed", 0);
		this.currentResourceModifier = input.getFloatOr("ResourceModifier", 1.0f);
		this.currentRecipe = null;

		this.tankManager.read(compoundNBT, registries);
		recoverLegacyWork();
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
			FluidHelper.drainContainers(this.tankManager, this, InventoryFermenter.SLOT_INPUT);

			FluidVolume fluidStack = this.productTank.getFluid();
			if (fluidStack != null) {
				FluidHelper.fillContainers(this.tankManager, this, InventoryFermenter.SLOT_CAN_INPUT, InventoryFermenter.SLOT_CAN_OUTPUT, fluidStack.getFluid(), true);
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
		if (this.currentRecipe == null || RecipeUtils.getRecipeMap().byKey(this.currentRecipe.id()) != this.currentRecipe) return false;
		var recipe = this.currentRecipe.value();
		if (recipe.getOutput() == Fluids.EMPTY) return false;
		var available = this.resourceTank.getFluid();
		var fluid = resolveInput(recipe, available);
		if (fluid.isEmpty()) return false;
		// Recheck the start threshold before reserving an item, never on an already paid batch.
		if (this.batch == null ? available.amount() < fluid.amount() : !this.batch.input().equals(fluid)) return false;

		try (var tx = beginWorkTransaction()) {
			if (this.fermentationTime <= 0) {
				ItemStack resource = getItem(InventoryFermenter.SLOT_RESOURCE);
				float modifier = RecipeUtils.fermentationModifier(resource);
				if (FermenterRecipe.outputMilliBuckets(recipe.getFermentationValue(), recipe.getModifier(), modifier) <= 0) return false;
				if (recipe.getInputItem().isPresent()) {
					if (!recipe.getInputItem().get().test(resource) || getTransferHandler().getSlot(InventoryFermenter.SLOT_RESOURCE).extract(ItemVariant.of(resource), 1, tx) != 1) return false;
				}
				this.currentResourceModifier = modifier;
				this.fermentationTotalTime = this.fermentationTime = recipe.getFermentationValue();
				this.batch = describeBatch(this.currentRecipe);
			}
			if (this.fuelBurnTime <= 0) {
				ItemStack fuel = getItem(InventoryFermenter.SLOT_FUEL);
				FermenterFuel definition = ForestryDataMaps.FERMENTER_FUELS.get(fuel.typeHolder());
				if (definition == null || getTransferHandler().getSlot(InventoryFermenter.SLOT_FUEL).extract(ItemVariant.of(fuel), 1, tx) != 1) return false;
				this.fuelBurnTime = this.fuelTotalTime = definition.burnDuration();
				this.fuelCurrentFerment = definition.fermentPerCycle();
			}
			int fermented = Math.min(this.fermentationTime, this.fuelCurrentFerment);
			if (fermented <= 0) return false;
			var output = cycleOutput(recipe, this.currentResourceModifier, fermented);
			if (output.milliBuckets() < 0) return false;
			FluidVolume product = FluidVolume.milliBuckets(recipe.getOutput(), output.milliBuckets());
			if (!product.isEmpty() && this.productTank.insertInternal(product.variant(), product.amount(), tx) != product.amount()) return false;
			if (this.resourceTank.extractInternal(fluid.variant(), FluidUnits.fromMilliBuckets(fermented), tx) != FluidUnits.fromMilliBuckets(fermented)) return false;
			this.fuelBurnTime--;
			this.fermentationTime -= fermented;
			boolean complete = this.fermentationTime <= 0;
			this.outputProcessed = complete ? 0 : output.processed();
			if (complete) {
				this.currentRecipe = null;
				this.batch = null;
			}
			tx.commit();
			return complete;
		}
	}

	private FermenterRecipe.CycleOutput cycleOutput(IFermenterRecipe recipe, float modifier, int fermented) {
		int processed = this.outputProcessed;
		if (processed > recipe.getFermentationValue() - this.fermentationTime) processed = -1;
		return FermenterRecipe.cycleOutput(processed, fermented, recipe.getModifier(), modifier);
	}

	// Fuel determines the actual mB consumed each cycle. The signature retains the recipe's declared amount.
	private static FluidVolume resolveInput(IFermenterRecipe recipe, FluidVolume actual) {
		return recipe.getFluidIngredient().resolve(actual);
	}

	private FluidVolume batchInput(IFermenterRecipe recipe) {
		if (this.batch != null && this.batch.signature() != null) return this.batch.input();
		var actual = this.resourceTank.getFluid();
		if (!actual.isEmpty()) return resolveInput(recipe, actual);
		// A pre-signature save with an empty tank can only be inferred for a single candidate.
		var candidates = recipe.getFluidIngredient().candidates();
		return candidates.size() == 1 ? candidates.getFirst() : FluidVolume.EMPTY;
	}

	// The resource has already been removed. Keep the terms of the batch independently of either ID.
	private Batch describeBatch(RecipeHolder<IFermenterRecipe> holder) {
		var recipe = holder.value();
		var ops = this.level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
		var terms = new CompoundTag();
		recipe.getInputItem().ifPresent(item -> terms.put("Item", Ingredient.CODEC.encodeStart(ops, item).getOrThrow()));
		var input = batchInput(recipe);
		terms.put("Fluid", FluidVolume.CODEC.encodeStart(ops, input).getOrThrow());
		terms.putInt("Value", recipe.getFermentationValue());
		terms.putFloat("Modifier", recipe.getModifier());
		terms.putString("Output", BuiltInRegistries.FLUID.getKey(recipe.getOutput()).toString());
		return new Batch(holder.id().identifier().toString(), true, terms, input);
	}

	@Nullable
	@Override
	protected RecipeHolder<?> savedWork() {
		// Never rewrite just one of the two saved IDs while a reserved batch is paused.
		if (this.batch == null) return super.savedWork();
		return this.batch.pathKey() ? resolveBatch() : null;
	}

	@Override
	protected void recoverLegacyWork() {
		if (this.batch == null) {
			super.recoverLegacyWork();
			return;
		}
		if (this.batch.pathKey() || this.level == null || this.level.isClientSide()) return;
		var holder = resolveBatch();
		if (holder != null) {
			var resolved = describeBatch(holder);
			bindReservedWork(holder);
			this.batch = resolved;
		}
	}

	@Nullable
	private RecipeHolder<IFermenterRecipe> resolveBatch() {
		if (this.level == null) return null;
		var saved = RecipeManagers.resolveSaved(this.batch.key(), this.batch.pathKey(), FactoryRecipeTypes.FERMENTER);
		if (saved == null || super.savedWork() != saved || saved.value().getFermentationValue() != this.fermentationTotalTime) return null;
		var input = batchInput(saved.value());
		if (input.isEmpty() || !saved.value().getFluidIngredient().resolve(input).equals(input)) return null;
		if (this.batch.signature() != null) {
			if (saved != this.currentRecipe && !this.batch.signature().equals(describeBatch(saved).signature())) return null;
		} else {
			// P2 did not store a recipe signature. Check the remaining evidence before adopting the new key.
			var product = this.productTank.getFluid();
			if (this.batch.pathKey() || (!product.isEmpty() && product.getFluid() != saved.value().getOutput())) return null;
		}
		return saved;
	}

	private void checkRecipe() {
		if (this.batch != null) {
			recoverLegacyWork();
			this.currentRecipe = this.batch.pathKey() ? resolveBatch() : null;
			if (this.currentRecipe == null) warnUnresolvedRecipe(this.batch.key());
			return;
		}

		ItemStack resource = getItem(InventoryFermenter.SLOT_RESOURCE);
		FluidVolume fluid = this.resourceTank.getFluid();

		this.currentRecipe = fluid.isEmpty() ? null : RecipeUtils.getFermenterRecipeHolder(RecipeUtils.getRecipeMap(this.level), paidRecipe(), resource, fluid);
	}

	@Override
	public boolean hasResourcesMin(float percentage) {
		ItemStack fermentationStack = getItem(InventoryFermenter.SLOT_RESOURCE);
		if (fermentationStack.isEmpty()) {
			return false;
		}

		return (float) fermentationStack.getCount() / (float) fermentationStack.getMaxStackSize() > percentage;
	}

	@Override
	public boolean hasFuelMin(float percentage) {
		ItemStack fuelStack = getItem(InventoryFermenter.SLOT_FUEL);
		if (fuelStack.isEmpty()) {
			return false;
		}

		return (float) fuelStack.getCount() / (float) fuelStack.getMaxStackSize() > percentage;
	}

	@Override
	public boolean hasWork() {
		checkRecipe();
		if (this.currentRecipe == null) canResumeWork();
		else if (!configureWork(this.currentRecipe, 4, 4200)) this.currentRecipe = null;
		var recipe = this.currentRecipe == null ? null : this.currentRecipe.value();
		FermenterFuel fuel = ForestryDataMaps.FERMENTER_FUELS.get(getItem(InventoryFermenter.SLOT_FUEL).typeHolder());
		int perCycle = this.fuelBurnTime > 0 ? this.fuelCurrentFerment : fuel == null ? 0 : fuel.fermentPerCycle();
		int remaining = this.fermentationTime > 0 ? this.fermentationTime : recipe == null ? 0 : recipe.getFermentationValue();
		int fermented = Math.min(remaining, perCycle);

		boolean hasRecipe = recipe != null && recipe.getOutput() != Fluids.EMPTY;
		boolean hasFuel = this.fuelBurnTime > 0 || fuel != null;
		boolean hasResource = this.fermentationTime > 0 || hasRecipe && (recipe.getInputItem().isEmpty() || recipe.getInputItem().get().test(getItem(InventoryFermenter.SLOT_RESOURCE)));
		FluidVolume available = this.resourceTank.getFluid();
		boolean hasFluidVariant = hasRecipe && fermented > 0 && available.getAmount() >= FluidUnits.fromMilliBuckets(fermented)
			&& recipe.getFluidIngredient().matchesVariant(available)
			&& (this.batch == null || FluidVolume.isSameFluidSameComponents(available, this.batch.input()));
		boolean hasFluidSpace = true;

		if (hasRecipe) {
			float modifier = this.fermentationTime > 0 ? this.currentResourceModifier : RecipeUtils.fermentationModifier(getItem(InventoryFermenter.SLOT_RESOURCE));
			var output = cycleOutput(recipe, modifier, fermented);
			hasRecipe = output.milliBuckets() >= 0 && (this.batch != null
				|| FermenterRecipe.outputMilliBuckets(recipe.getFermentationValue(), recipe.getModifier(), modifier) > 0);
			if (hasRecipe && output.milliBuckets() > 0) {
				FluidVolume fluidStack = FluidVolume.milliBuckets(recipe.getOutput(), output.milliBuckets());
				hasFluidSpace = FluidHelper.simulateFill(this.productTank.internal(), fluidStack) == fluidStack.getAmount();
			}
		}

		IErrorLogic errorLogic = getErrorLogic();
		errorLogic.setCondition(!hasRecipe, ForestryError.NO_RECIPE);
		errorLogic.setCondition(!hasFuel, ForestryError.NO_FUEL);
		errorLogic.setCondition(!hasResource, ForestryError.NO_RESOURCE);
		errorLogic.setCondition(!hasFluidVariant, ForestryError.NO_RESOURCE_LIQUID);
		errorLogic.setCondition(!hasFluidSpace, ForestryError.NO_SPACE_TANK);

		return hasRecipe && hasFuel && hasResource && hasFluidVariant && hasFluidSpace;
	}

	public int getBurnTimeRemainingScaled(int i) {
		if (this.fuelTotalTime == 0) {
			return 0;
		}

		return this.fuelBurnTime * i / this.fuelTotalTime;
	}

	public int getFermentationProgressScaled(int i) {
		if (this.fermentationTotalTime == 0) {
			return 0;
		}

		return this.fermentationTime * i / this.fermentationTotalTime;
	}

	@Override
	public TankRenderInfo getResourceTankInfo() {
		return new TankRenderInfo(this.resourceTank);
	}

	@Override
	public TankRenderInfo getProductTankInfo() {
		return new TankRenderInfo(this.productTank);
	}

	/* SMP GUI */
	public int getGUINetworkData(int index) {
		return switch (index) {
			case 0 -> this.fuelBurnTime;
			case 1 -> this.fuelTotalTime;
			case 2 -> this.fermentationTime;
			case 3 -> this.fermentationTotalTime;
			default -> throw new IndexOutOfBoundsException(index);
		};
	}

	public void getGUINetworkData(int i, int j) {
		switch (i) {
			case 0 -> this.fuelBurnTime = j;
			case 1 -> this.fuelTotalTime = j;
			case 2 -> this.fermentationTime = j;
			case 3 -> this.fermentationTotalTime = j;
		}
	}

	@Override
	public TankManager getTankManager() {
		return this.tankManager;
	}

	@Override
	public AbstractContainerMenu createMenu(int windowId, Inventory inv, Player player) {
		return new ContainerFermenter(windowId, inv, this);
	}

	public SlottedStorage<FluidVariant> getFluidHandler(@Nullable Direction facing) {
		return this.tankManager;
	}
}
