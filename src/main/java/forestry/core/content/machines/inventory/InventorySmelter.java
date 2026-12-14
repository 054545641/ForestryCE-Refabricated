package forestry.core.content.machines.inventory;

import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import forestry.core.content.machines.tiles.TileSmelter;
import forestry.core.platform.inventory.InventoryAdapterTile;
import forestry.core.platform.util.InventoryCrafting;
import forestry.core.platform.util.InventoryUtil;
import forestry.core.platform.util.SlotUtil;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import forestry.api.core.machines.CountedIngredient;

import java.util.List;

public class InventorySmelter extends InventoryAdapterTile<TileSmelter> {
	public static final int SLOT_INPUT_1 = 0;
	public static final int SLOT_INPUT_COUNT = 9;
	public static final int SLOT_OUTPUT = 10;

	public InventorySmelter(TileSmelter smelter) {
		super(smelter, 11, "Items");
	}

	@Override
	public boolean canSlotAccept(int slotIndex, ItemStack stack) {
		return SlotUtil.isSlotInRange(slotIndex, SLOT_INPUT_1, SLOT_INPUT_COUNT);
	}

	@Override
	public boolean canTakeItemThroughFace(int slotIndex, ItemStack itemstack, Direction side) {
		return slotIndex == SLOT_OUTPUT;
	}

	public boolean hasResources() {
		return !InventoryUtil.isEmpty(this, SLOT_INPUT_1, SLOT_INPUT_COUNT);
	}

	public List<ItemStack> getResources() {
		return InventoryUtil.getStacks(this, SLOT_INPUT_1, SLOT_INPUT_COUNT);
	}

	public boolean addResult(ItemStack product, boolean doAdd) {
		return InventoryUtil.tryAddStack(this, product, SLOT_OUTPUT, 1, true, doAdd);
	}

	public boolean removeResources(List<CountedIngredient> inputs) {
		int[] amounts = InventoryCrafting.createCountedConsume(inputs, getResources());
		if (amounts.length == 0) return false;
		try (var transaction = Transaction.openNested(Transaction.getCurrentUnsafe())) {
			for (int i = 0; i < amounts.length; i++) {
				if (amounts[i] == 0) continue;
				int slot = SLOT_INPUT_1 + i;
				var resource = ItemVariant.of(getItem(slot));
				if (getTransferHandler().getSlot(slot).extract(resource, amounts[i], transaction) != amounts[i]) return false;
			}
			transaction.commit();
			return true;
		}
	}
}
