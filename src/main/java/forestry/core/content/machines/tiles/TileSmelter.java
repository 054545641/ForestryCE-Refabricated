package forestry.core.content.machines.tiles;

import forestry.api.IForestryApi;
import forestry.api.core.ForestryError;
import forestry.api.core.IErrorLogic;
import forestry.api.core.circuits.ForestryCircuitSocketTypes;
import forestry.api.core.circuits.ICircuitBoard;
import forestry.api.core.machines.ISmelterRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.features.FactoryTiles;
import forestry.core.content.machines.gui.ContainerSmelter;
import forestry.core.content.machines.inventory.InventorySmelter;
import forestry.core.engine.circuits.ISocketable;
import forestry.core.platform.block.BlockBase;
import forestry.core.platform.config.Constants;
import forestry.core.platform.inventory.InventoryAdapter;
import forestry.core.platform.tile.IItemStackDisplay;
import forestry.core.platform.tile.TilePowered;
import forestry.core.platform.util.RecipeUtils;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

import javax.annotation.Nullable;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import forestry.core.platform.util.ValueIOUtil;

public class TileSmelter extends TilePowered implements WorldlyContainer, ISocketable, IItemStackDisplay {
	private static final int STEPS_PER_RECIPE_TIME = 1;
	private static final int ENERGY_PER_WORK_CYCLE = 2000;
	private static final int ENERGY_PER_RECIPE_TIME = ENERGY_PER_WORK_CYCLE / 10;
	// How often the flame and smoke plume is emitted, in game ticks. Deviation from 1.20.1: that tree
	// spelled this WORK_TICK_INTERVAL * 4, and the work tick interval is private to TilePowered here
	private static final int PARTICLE_INTERVAL = 20;

	private final InventoryAdapter sockets = new InventoryAdapter(1, "sockets");
	private final ResultContainer craftPreviewInventory;
	private final InventorySmelter inventory;

	@Nullable
	private ISmelterRecipe currentRecipe;
	// Paid work rolls back with the machine. The preview follows the currently loaded recipes.
	@Override protected Object captureProcessingState() { return this.currentRecipe; }
	@Override protected void restoreProcessingState(Object state) { this.currentRecipe = (ISmelterRecipe) state; }

	public TileSmelter(BlockPos pos, BlockState state) {
		super(FactoryTiles.SMELTER.tileType(), pos, state, 1100, Constants.MACHINE_MAX_ENERGY, FactoryRecipeTypes.SMELTER.type());

		this.craftPreviewInventory = new ResultContainer();
		this.inventory = new InventorySmelter(this);
		setInternalInventory(this.inventory);
	}

	/* ISocketable */
	@Override
	public int getSocketCount() {
		return this.sockets.getContainerSize();
	}

	@Override
	public ItemStack getSocket(int slot) {
		return this.sockets.getItem(slot);
	}

	@Override
	public void setSocket(int slot, ItemStack stack) {
		if (!stack.isEmpty() && !IForestryApi.INSTANCE.getCircuitManager().isCircuitBoard(stack)) {
			return;
		}

		// Dispose correctly of old chipsets
		if (!this.sockets.getItem(slot).isEmpty()) {
			if (IForestryApi.INSTANCE.getCircuitManager().isCircuitBoard(this.sockets.getItem(slot))) {
				ICircuitBoard chipset = IForestryApi.INSTANCE.getCircuitManager().getCircuitBoard(this.sockets.getItem(slot));
				if (chipset != null) {
					chipset.onRemoval(this);
				}
			}
		}

		this.sockets.setItem(slot, stack);
		// sockets has no tile link of its own
		setChanged();
		if (stack.isEmpty()) {
			return;
		}

		ICircuitBoard chipset = IForestryApi.INSTANCE.getCircuitManager().getCircuitBoard(stack);
		if (chipset != null) {
			chipset.onInsertion(this);
		}
	}

	@Override
	public Identifier getSocketType() {
		return ForestryCircuitSocketTypes.MACHINE;
	}

	/* LOADING & SAVING */
	@Override
	protected void saveAdditional(ValueOutput output) {
		CompoundTag compound = new CompoundTag();
		HolderLookup.Provider registries = this.level != null ? this.level.registryAccess() : net.minecraft.core.RegistryAccess.EMPTY;
		super.saveAdditional(output);

		this.sockets.write(compound, registries);
	
		ValueIOUtil.mergeInto(output, compound);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		CompoundTag compound = ValueIOUtil.toTag(input);
		HolderLookup.Provider registries = input.lookup();
		super.loadAdditional(input);
		this.currentRecipe = null;

		this.sockets.read(compound, registries);

		ItemStack chip = this.sockets.getItem(0);
		if (!chip.isEmpty()) {
			ICircuitBoard chipset = IForestryApi.INSTANCE.getCircuitManager().getCircuitBoard(chip);
			if (chipset != null) {
				loadMachineUpgrade(chipset);
			}
		}
		recoverLegacyWork();
	}

	@Override
	public void writeGuiData(RegistryFriendlyByteBuf data) {
		super.writeGuiData(data);
		this.sockets.writeData(data);
	}

	@Override
	public void readGuiData(RegistryFriendlyByteBuf data) {
		super.readGuiData(data);
		this.sockets.readData(data);
	}

	/* WORKING */
	@Override
	public void serverTick(Level level, BlockPos pos, BlockState state) {
		super.serverTick(level, pos, state);

		// for particles sake
		if (updateOnInterval(PARTICLE_INTERVAL)) {
			if (level instanceof ServerLevel serverLevel) {
				if (getErrorLogic().hasErrors()) {
					return;
				}

				Direction facing = state.getValue(BlockBase.FACING);

				float posX = pos.getX();
				float posY = pos.getY() + (1f / 4f);
				float posZ = pos.getZ();

				float dX = 0;
				float dY = (1f / 8f);
				float dZ = 0;

				switch (facing) {
					case NORTH -> {
						posX += 0.5f;
						posZ -= (1f / 16f);
						dX = 0.2f;
					}
					case EAST -> {
						posX += (17f / 16f);
						posZ += 0.5f;
						dZ = 0.2f;
					}
					case SOUTH -> {
						posX += 0.5f;
						posZ += (17f / 16f);
						dX = 0.2f;
					}
					case WEST -> {
						posX -= (1f / 16f);
						posZ += 0.5f;
						dZ = 0.2f;
					}
					default -> {
					}
				}

				serverLevel.sendParticles(ParticleTypes.FLAME, posX, posY, posZ, 3, dX, dY, dZ, 0);
				serverLevel.sendParticles(ParticleTypes.SMOKE, posX, posY, posZ, 3, dX, dY, dZ, 0);
			}
		}
	}

	// Called by super.serverTick()
	@Override
	public boolean hasWork() {
		ItemStack output = checkRecipeOutput();
		boolean hasResources = this.inventory.hasResources();
		boolean hasRecipe = !output.isEmpty();
		boolean canAdd = hasResources && hasRecipe && this.inventory.addResult(output, false);

		IErrorLogic errorLogic = getErrorLogic();
		errorLogic.setCondition(!hasResources, ForestryError.NO_RESOURCE);
		errorLogic.setCondition(hasResources ? !hasRecipe : !hasResolvableWork(), ForestryError.NO_RECIPE);
		errorLogic.setCondition(hasResources && hasRecipe && !canAdd, ForestryError.NO_SPACE_INVENTORY);

		return canAdd;
	}

	public boolean checkRecipe() {
		return !checkRecipeOutput().isEmpty();
	}

	@Nullable
	private RecipeHolder<ISmelterRecipe> findRecipe() {
		RecipeMap manager = RecipeUtils.getRecipeMap();
		return manager == null ? null : RecipeUtils.getSmelterRecipeHolder(manager, paidRecipe(), this.inventory.getResources());
	}

	/** Refresh an open menu without changing machine progress, even when redstone has paused work. */
	public void refreshCraftPreview() {
		var holder = hasResolvableWork() ? findRecipe() : null;
		handleItemStackForDisplay(holder == null ? ItemStack.EMPTY : holder.value().getOutput().copy());
	}

	private ItemStack checkRecipeOutput() {
		var holder = findRecipe();
		ItemStack output = holder == null ? ItemStack.EMPTY : holder.value().getOutput();
		this.currentRecipe = null;
		if (holder != null && !output.isEmpty()) {
			int recipeTime = holder.value().getProcessingTime();
			if (configureWork(holder, recipeTime, STEPS_PER_RECIPE_TIME, ENERGY_PER_RECIPE_TIME)) {
				this.currentRecipe = holder.value();
			} else {
				output = ItemStack.EMPTY;
			}
		} else {
			canResumeWork();
		}

		if (!ItemStack.matches(this.craftPreviewInventory.getItem(0), output)) {
			handleItemStackForDisplay(output.copy());
			var transaction = Transaction.getCurrentUnsafe();
			// A caller may have supplied inputs in a nested scope that rolls back before the root commits.
			if (transaction != null) transaction.getOpenTransaction(0).addOuterCloseCallback(result -> refreshCraftPreview());
		}

		getErrorLogic().setCondition(this.currentRecipe == null, ForestryError.NO_RECIPE);
		return output;
	}

	@Override
	protected boolean workCycle() {
		if (this.currentRecipe == null) {
			return false;
		}

		try (var transaction = beginWorkTransaction()) {
			ItemStack output = this.currentRecipe.getOutput();
			if (output.isEmpty()) return false;
			if (!this.inventory.removeResources(this.currentRecipe.getInputs())) return false;
			if (!this.inventory.addResult(output, true)) return false;
			transaction.commit();
			return true;
		}
	}

	public Container getCraftPreviewInventory() {
		return this.craftPreviewInventory;
	}

	@Override
	public void handleItemStackForDisplay(ItemStack itemStack) {
		this.craftPreviewInventory.setItem(0, itemStack);
	}

	@Override
	public AbstractContainerMenu createMenu(int windowId, Inventory inventory, Player player) {
		return new ContainerSmelter(windowId, player.getInventory(), this);
	}
}
