package forestry.core.content.machines.inventory;

import forestry.api.core.machines.ICentrifugeRecipe;
import forestry.core.platform.inventory.InventoryAdapterTile;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.platform.util.SlotUtil;
import forestry.core.content.machines.tiles.TileCentrifuge;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;

public class InventoryCentrifuge extends InventoryAdapterTile<TileCentrifuge> {
	public static final int SLOT_RESOURCE = 0;
	public static final int SLOT_PRODUCT_1 = 1;
	public static final int SLOT_PRODUCT_COUNT = 9;

	public InventoryCentrifuge(TileCentrifuge centrifuge) {
		super(centrifuge, 10, "Items");
	}

	@Override
	public boolean canSlotAccept(int slotIndex, ItemStack stack) {
		if (slotIndex != SLOT_RESOURCE) return false;
		var recipe = RecipeUtils.getCentrifugeRecipe(RecipeUtils.getRecipeMap(this.tile.getLevel()), stack);
		return recipe != null && hasValidProducts(recipe);
	}

	/** Addon recipes can bypass the serializer. Check declarations without sampling dynamic products. */
	public static boolean hasValidProducts(ICentrifugeRecipe recipe) {
		var products = recipe.getAllProducts();
		if (products == null || products.isEmpty() || products.size() > SLOT_PRODUCT_COUNT) return false;
		for (var product : products) if (product == null) return false;
		return true;
	}

	@Override
	public boolean canTakeItemThroughFace(int slotIndex, ItemStack itemstack, Direction side) {
		return SlotUtil.isSlotInRange(slotIndex, SLOT_PRODUCT_1, SLOT_PRODUCT_COUNT);
	}
}
