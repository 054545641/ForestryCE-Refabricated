package forestry.core.platform.util;

import forestry.api.core.machines.CountedIngredient;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.crafting.Ingredient;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;

/** Crafting matching shared by inventory transactions and stack utilities. */
public final class InventoryCrafting {
	private static final int[] EMPTY_CONSUME = new int[0];
	public static boolean isCraftingEquivalent(ItemStack base, ItemStack comparison) {
		if (base.isEmpty() || comparison.isEmpty()) {
			return false;
		}

		if (base.getItem() != comparison.getItem()) {
			return false;
		}

		CustomData baseData = base.get(DataComponents.CUSTOM_DATA);
		if (baseData == null || baseData.isEmpty()) {
			return true;
		}
		CustomData comparisonData = comparison.get(DataComponents.CUSTOM_DATA);
		return baseData.equals(comparisonData);
	}

	/**
	 * Compare two item stacks for crafting equivalency.
	 */
	public static boolean isCraftingEquivalent(ItemStack base, ItemStack comparison, boolean craftingTools) {
		if (base.isEmpty() || comparison.isEmpty()) {
			return false;
		}

		if (craftingTools && isCraftingToolEquivalent(base, comparison)) {
			return true;
		}

		return isCraftingEquivalent(base, comparison);
	}

	public static boolean isCraftingToolEquivalent(ItemStack base, ItemStack comparison) {
		if (base.isEmpty() || comparison.isEmpty()) {
			return false;
		}

		Item baseItem = base.getItem();

		if (baseItem != comparison.getItem()) {
			return false;
		}

		CustomData baseData = base.get(DataComponents.CUSTOM_DATA);
		return baseData == null || baseData.isEmpty();
	}

	public static int[] createConsume(List<Ingredient> set, Container inventory, boolean craftingTools) {
		return createConsume(set, inventory.getContainerSize(), inventory::getItem, craftingTools);
	}

	public static int[] createConsume(List<Ingredient> set, int stockCount, IntFunction<ItemStack> stock, boolean craftingTools) {
		return allocate(set.size(), set::get, i -> set.get(i).isEmpty() ? 0 : 1, stockCount, stock);
	}

	/** One amount per stock slot, or an empty array when the whole recipe cannot be supplied. */
	public static int[] createCountedConsume(List<CountedIngredient> inputs, List<ItemStack> stock) {
		if (inputs.isEmpty()) return EMPTY_CONSUME;
		return allocate(inputs.size(), i -> inputs.get(i).ingredient(), i -> inputs.get(i).count(), stock.size(), stock::get);
	}

	private static int[] allocate(int inputCount, IntFunction<Ingredient> ingredients, IntUnaryOperator counts,
			int slots, IntFunction<ItemStack> stock) {
		int[] used = new int[slots];
		int[] capacity = new int[slots];
		for (int slot = 0; slot < slots; slot++) capacity[slot] = stock.apply(slot).getCount();
		// Each compatible edge stores its assigned quantity. Counts are never expanded into individual items.
		int[][] assigned = new int[inputCount][slots];
		for (int i = 0; i < inputCount; i++) {
			int need = counts.applyAsInt(i);
			if (need == 0) continue;
			var ingredient = ingredients.apply(i);
			for (int slot = 0; slot < slots; slot++) {
				if (capacity[slot] == 0 || !ingredient.test(stock.apply(slot))) assigned[i][slot] = -1;
			}
			while (need > 0) {
				int moved = reserve(i, need, assigned, capacity, used, new boolean[i + 1]);
				if (moved == 0) return EMPTY_CONSUME;
				need -= moved;
			}
		}
		return used;
	}

	// Prefer free stock in slot order. Only displace earlier choices when a later input would otherwise fail.
	private static int reserve(int input, int need, int[][] assigned, int[] capacity, int[] used, boolean[] visited) {
		visited[input] = true;
		for (int slot = 0; slot < used.length; slot++) {
			if (assigned[input][slot] < 0 || used[slot] >= capacity[slot]) continue;
			int moved = Math.min(need, capacity[slot] - used[slot]);
			used[slot] += moved;
			assigned[input][slot] += moved;
			return moved;
		}
		for (int slot = 0; slot < used.length; slot++) {
			if (assigned[input][slot] < 0) continue;
			for (int other = 0; other < visited.length; other++) {
				if (visited[other] || assigned[other][slot] <= 0) continue;
				int moved = reserve(other, Math.min(need, assigned[other][slot]), assigned, capacity, used, visited);
				if (moved > 0) {
					assigned[other][slot] -= moved;
					assigned[input][slot] += moved;
					return moved;
				}
			}
		}
		return 0;
	}
}
