package forestry.core.content.machines.tiles;

import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;

import forestry.api.core.ForestryError;
import forestry.api.core.IErrorLogic;
import forestry.api.core.machines.ICarpenterRecipe;
import forestry.core.platform.config.Constants;
import forestry.core.platform.fluids.FilteredTank;
import forestry.core.platform.fluids.FluidHelper;
import forestry.core.platform.fluids.FluidRecipeFilter;
import forestry.core.platform.fluids.TankManager;
import forestry.core.platform.inventory.InventoryAdapterTile;
import forestry.core.platform.inventory.InventoryGhostCrafting;
import forestry.core.platform.inventory.wrappers.InventoryMapper;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.render.TankRenderInfo;
import forestry.core.platform.tile.IItemStackDisplay;
import forestry.core.platform.tile.ILiquidTankTile;
import forestry.core.platform.tile.TilePowered;
import forestry.core.platform.util.InventoryUtil;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.content.machines.blocks.BlockFactoryPlain;
import forestry.core.content.machines.features.FactoryTiles;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.gui.ContainerCarpenter;
import forestry.core.content.machines.inventory.InventoryCarpenter;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import forestry.api.core.fluids.FluidVolume;
import net.fabricmc.fabric.api.transfer.v1.storage.SlottedStorage;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;

import javax.annotation.Nullable;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import forestry.core.platform.util.ValueIOUtil;

public class TileCarpenter extends TilePowered implements WorldlyContainer, ILiquidTankTile, IItemStackDisplay {
	private static final int STEPS_PER_RECIPE_TIME = 1;
	private static final int ENERGY_PER_WORK_CYCLE = 2040;
	private static final int ENERGY_PER_RECIPE_TIME = ENERGY_PER_WORK_CYCLE / 10;

	private final FilteredTank resourceTank;
	private final TankManager tankManager;
	private final InventoryAdapterTile craftingInventory;
	private final ResultContainer craftPreviewInventory;

	@Nullable
	private ICarpenterRecipe currentRecipe;
	private int recipeRevision = -1;
	private record ProcessingState(ICarpenterRecipe recipe, int revision) {}
	@Override protected Object captureProcessingState() { return new ProcessingState(this.currentRecipe, this.recipeRevision); }
	@Override protected void restoreProcessingState(Object state) {
		var previous = (ProcessingState) state;
		this.currentRecipe = previous.recipe();
		this.recipeRevision = previous.revision();
	}

	private ItemStack getBoxStack() {
		return getInternalInventory().getItem(InventoryCarpenter.SLOT_BOX);
	}

	public TileCarpenter(BlockPos pos, BlockState state) {
		super(FactoryTiles.CARPENTER.tileType(), pos, state, 1100, Constants.MACHINE_MAX_ENERGY, FactoryRecipeTypes.CARPENTER.type());
		setEnergyPerWorkCycle(ENERGY_PER_WORK_CYCLE);
        this.resourceTank = FluidRecipeFilter.CARPENTER_INPUT.applyTo(new FilteredTank(Constants.PROCESSOR_TANK_CAPACITY));

        this.craftingInventory = new InventoryGhostCrafting<>(this, 10);
        this.craftPreviewInventory = new ResultContainer();
		setInternalInventory(new InventoryCarpenter(this));

        this.tankManager = new TankManager(this, this.resourceTank);
	}

	/* LOADING & SAVING */

	@Override
	protected void saveAdditional(ValueOutput output) {
		CompoundTag compoundNBT = new CompoundTag();
		HolderLookup.Provider registries = this.level != null ? this.level.registryAccess() : net.minecraft.core.RegistryAccess.EMPTY;
		super.saveAdditional(output);

        this.tankManager.write(output);
        this.craftingInventory.write(compoundNBT, registries);

		ValueIOUtil.mergeInto(output, compoundNBT);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		CompoundTag compoundNBT = ValueIOUtil.toTag(input);
		HolderLookup.Provider registries = input.lookup();
		super.loadAdditional(input);
		this.currentRecipe = null;
        this.tankManager.read(compoundNBT, registries);
        this.craftingInventory.read(compoundNBT, registries);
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

	@Nullable
	private RecipeHolder<ICarpenterRecipe> findRecipe() {
		return RecipeUtils.getCarpenterRecipeHolder(RecipeUtils.getRecipeMap(this.level), paidRecipe(), this.resourceTank.getFluid(), getBoxStack(), this.craftingInventory, this.level);
	}

	public void checkRecipe(RegistryAccess registryAccess) {
		if (this.level.isClientSide()) {
			return;
		}

		int revision = RecipeManagers.getRecipeReloads();
		if (this.recipeRevision != revision || this.currentRecipe == null || this.craftPreviewInventory.isEmpty()
			|| !this.currentRecipe.matches(this.resourceTank.getFluid(), getBoxStack(), this.craftingInventory, this.level)) {
			var holder = findRecipe();
			this.recipeRevision = revision;
			this.currentRecipe = null;
			if (holder != null) {
				int recipeTime = holder.value().getPackagingTime();
				if (configureWork(holder, recipeTime, STEPS_PER_RECIPE_TIME, ENERGY_PER_RECIPE_TIME)) {
					this.currentRecipe = holder.value();
				}
			} else {
				canResumeWork();
			}
			ItemStack preview = this.currentRecipe == null ? ItemStack.EMPTY : this.currentRecipe.getResultItem(registryAccess);
			if (!ItemStack.matches(this.craftPreviewInventory.getItem(0), preview)) {
				this.craftPreviewInventory.setItem(0, preview);
				var transaction = Transaction.getCurrentUnsafe();
				// Show the reloaded recipe against the final box and fluid contents, even after rollback.
				if (transaction != null) transaction.getOpenTransaction(0).addOuterCloseCallback(result -> {
					var active = hasResolvableWork() ? findRecipe() : null;
					this.craftPreviewInventory.setItem(0, active == null ? ItemStack.EMPTY : active.value().getResultItem(registryAccess));
				});
			}
		}
	}

	@Override
	public void serverTick(Level level, BlockPos pos, BlockState state) {
		super.serverTick(level, pos, state);

		if (updateOnInterval(20)) {
			FluidHelper.drainContainers(this.tankManager, this, InventoryCarpenter.SLOT_CAN_INPUT);

			TankRenderInfo resourceTankInfo = this.getResourceTankInfo();

			int newLevel = resourceTankInfo.getLevel().getLevelScaled(4);
			boolean update = false;

			if (state.hasProperty(BlockFactoryPlain.TANK_RESOURCE_LEVEL) &&
				state.getValue(BlockFactoryPlain.TANK_RESOURCE_LEVEL) != newLevel) {
				state = state.setValue(BlockFactoryPlain.TANK_RESOURCE_LEVEL, newLevel);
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
		try (var tx = beginWorkTransaction()) {
			var ingredient = this.currentRecipe.getFluidIngredient();
			if (!ingredient.isEmpty()) {
				var fluid = ingredient.resolve(this.resourceTank.getFluid());
				if (fluid.isEmpty() || this.resourceTank.extractInternal(fluid.variant(), fluid.amount(), tx) != fluid.amount()) return false;
			}
			if (this.currentRecipe.getBox().isPresent()) {
				ItemStack box = getBoxStack();
				if (!this.currentRecipe.getBox().get().test(box) || getTransferHandler().getSlot(InventoryCarpenter.SLOT_BOX).extract(ItemVariant.of(box), 1, tx) != 1) return false;
			}
			Container ingredients = new InventoryMapper(getInternalInventory(), InventoryCarpenter.SLOT_INVENTORY_1, InventoryCarpenter.SLOT_INVENTORY_COUNT);
			if (!InventoryUtil.consumeIngredients(ingredients, this.currentRecipe.getCraftingGridRecipe().placementInfo().ingredients(), null, true, false, true)) return false;
			if (!InventoryUtil.tryAddStack(this, this.currentRecipe.getResultItem(this.level.registryAccess()), InventoryCarpenter.SLOT_PRODUCT, InventoryCarpenter.SLOT_PRODUCT_COUNT, true)) return false;
			tx.commit();
			return true;
		}
	}

	private boolean hasLiquidResources() {
		if (this.currentRecipe == null || this.currentRecipe.getFluidIngredient().isEmpty()) return true;
		FluidVolume fluid = this.currentRecipe.getFluidIngredient().resolve(this.resourceTank.getFluid());
		return !fluid.isEmpty() && FluidVolume.matches(fluid, FluidHelper.simulateDrain(this.resourceTank.internal(), fluid));
	}

	private boolean hasItemVariants() {
		if (this.currentRecipe == null) {
			return true;
		}

		if (!this.currentRecipe.getBox().isEmpty()) {
			ItemStack box = getItem(InventoryCarpenter.SLOT_BOX);
			if (!this.currentRecipe.getBox().get().test(box)) {
				return false;
			}
		}

		Container inventory = new InventoryMapper(getInternalInventory(), InventoryCarpenter.SLOT_INVENTORY_1, InventoryCarpenter.SLOT_INVENTORY_COUNT);
		return InventoryUtil.consumeIngredients(inventory, this.currentRecipe.getCraftingGridRecipe().placementInfo().ingredients(), null, true, false, false);
	}

	/* STATE INFORMATION */
	@Override
	public boolean hasWork() {
		checkRecipe(this.level.registryAccess());

		boolean hasRecipe = this.currentRecipe != null;
		boolean hasLiquidResources = true;
		boolean hasItemVariants = true;
		boolean canAdd = true;

		if (hasRecipe) {
			hasLiquidResources = hasLiquidResources();
			hasItemVariants = hasItemVariants();

			ItemStack pendingProduct = this.currentRecipe.getResultItem(this.level.registryAccess());
			canAdd = InventoryUtil.tryAddStack(this, pendingProduct, InventoryCarpenter.SLOT_PRODUCT, InventoryCarpenter.SLOT_PRODUCT_COUNT, true, false);
		}

		IErrorLogic errorLogic = getErrorLogic();
		errorLogic.setCondition(!hasRecipe, ForestryError.NO_RECIPE);
		errorLogic.setCondition(!hasLiquidResources, ForestryError.NO_RESOURCE_LIQUID);
		errorLogic.setCondition(!hasItemVariants, ForestryError.NO_RESOURCE_INVENTORY);
		errorLogic.setCondition(!canAdd, ForestryError.NO_SPACE_INVENTORY);

		return hasRecipe && hasItemVariants && hasLiquidResources && canAdd;
	}

	@Override
	public TankRenderInfo getResourceTankInfo() {
		return new TankRenderInfo(this.resourceTank);
	}

	/**
	 * @return Inaccessible crafting inventory for the craft grid.
	 */
	public Container getCraftingInventory() {
		return this.craftingInventory;
	}

	public Container getCraftPreviewInventory() {
		return this.craftPreviewInventory;
	}

	@Override
	public void handleItemStackForDisplay(ItemStack itemStack) {
        this.craftPreviewInventory.setItem(0, itemStack);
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
		return new ContainerCarpenter(windowId, player.getInventory(), this);
	}
}
