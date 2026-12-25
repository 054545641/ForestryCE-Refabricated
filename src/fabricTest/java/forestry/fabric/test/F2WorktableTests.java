package forestry.fabric.test;

import com.mojang.authlib.GameProfile;
import forestry.core.content.worktable.inventory.WorktableCraftingContainer;
import forestry.core.content.worktable.screens.WorktableMenu;
import forestry.core.content.worktable.tiles.WorktableTile;
import forestry.core.platform.gui.slots.WorktableSlot;
import forestry.core.platform.inventory.InventoryGhostCrafting;
import forestry.core.platform.util.RecipeUtils;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.level.GameType;

import java.util.Map;
import java.util.UUID;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class F2WorktableTests {
	private static final int RESULT = InventoryGhostCrafting.SLOT_CRAFTING_RESULT;

	@GameTest
	public void worktableCraftsTorchesUntilStockRunsOut(GameTestHelper test) {
		var tile = worktable(test, Items.COAL, Items.STICK);
		tile.setItem(0, new ItemStack(Items.COAL, 2));
		tile.setItem(1, new ItemStack(Items.STICK, 2));
		var player = FakePlayer.get(test.getLevel(), new GameProfile(UUID.randomUUID(), "TorchTest"));
		var menu = new WorktableMenu(42, player.getInventory(), tile);
		player.containerMenu = menu;
		try {
			var output = menu.slots.stream().filter(WorktableSlot.class::isInstance).findFirst().orElseThrow();
			var torches = new ItemStack(Items.TORCH, 4);
			require(ItemStack.matches(output.getItem(), torches), "Missing torch preview");
			for (int count = 2; count > 0; count--) {
				require(output.hasItem() && output.mayPickup(player), "Mixed stock blocked torch crafting");
				require(tile.getItem(0).getCount() == count && tile.getItem(1).getCount() == count, "Preview consumed stock");
				menu.clicked(output.index, 0, ContainerInput.PICKUP, player);
				require(ItemStack.matches(menu.getCarried(), torches), "Expected four torches per click");
				require(tile.getItem(0).getCount() == count - 1 && tile.getItem(1).getCount() == count - 1, "Incorrect torch cost");
				menu.clicked(0, 0, ContainerInput.PICKUP, player);
			}
			require(ItemStack.matches(tile.getMemory().getRecipeDisplayOutput(test.getLevel(), 0), torches), "Lost torch recipe");
			menu.clicked(output.index, 0, ContainerInput.PICKUP, player);
			require(menu.getCarried().isEmpty() && ItemStack.matches(menu.getSlot(0).getItem(), new ItemStack(Items.TORCH, 8)),
				"Empty worktable gave extra torches");
		} finally {
			player.containerMenu = player.inventoryMenu;
		}
		test.succeed();
	}

	@GameTest
	public void worktableUsesFirstCompatibleStackWithExactComponents(GameTestHelper test) {
		var tile = worktable(test, Items.COAL, Items.STICK);
		var named = new ItemStack(Items.CHARCOAL);
		named.set(DataComponents.CUSTOM_NAME, Component.literal("First"));
		tile.setItem(0, new ItemStack(Items.DIRT, 5));
		tile.setItem(1, new ItemStack(Items.STICK));
		tile.setItem(2, named.copy());
		tile.setItem(3, new ItemStack(Items.CHARCOAL, 3));
		tile.setItem(4, new ItemStack(Items.COAL));
		require(tile.mayPickup(RESULT), "Unrelated stock blocked a valid substitute");
		require(tile.getCraftingDisplay().getItem(0).is(Items.COAL), "Preview changed the pattern");
		require(tile.onCraftingStart(test.makeMockPlayer(GameType.SURVIVAL)), "Charcoal did not substitute for coal");
		require(tile.getItem(1).isEmpty() && tile.getItem(2).isEmpty() && ItemStack.matches(tile.getCraftingDisplay().getItem(0), named),
			"Did not consume the first compatible stack with its components");
		require(tile.getItem(0).getCount() == 5 && tile.getItem(3).getCount() == 3 && tile.getItem(4).getCount() == 1,
			"Consumed unrelated stock or a different variant");
		test.succeed();
	}

	@GameTest
	public void worktableRequiresOneItemPerRepeatedSlot(GameTestHelper test) {
		var tile = worktable(test, Items.OAK_PLANKS, Items.OAK_PLANKS);
		var player = test.makeMockPlayer(GameType.SURVIVAL);
		tile.setItem(0, new ItemStack(Items.BIRCH_PLANKS));
		require(!tile.mayPickup(RESULT) && !tile.onCraftingStart(player), "One plank supplied two slots");
		require(tile.getItem(0).getCount() == 1 && tile.getCraftingDisplay().getItem(0).is(Items.OAK_PLANKS), "Failed craft changed stock or pattern");
		tile.setItem(5, new ItemStack(Items.BIRCH_PLANKS));
		require(tile.onCraftingStart(player) && tile.isEmpty(), "Split planks did not supply both slots");
		test.succeed();
	}

	@GameTest
	public void worktableReservesScarceIngredientsForRestrictedSlots(GameTestHelper test) {
		var pattern = ShapedRecipePattern.of(Map.of(
			'A', Ingredient.of(Items.OAK_PLANKS, Items.BIRCH_PLANKS),
			'B', Ingredient.of(Items.BIRCH_PLANKS, Items.SPRUCE_PLANKS),
			'C', Ingredient.of(Items.OAK_PLANKS)), "A", "B", "C");
		var recipe = new ShapedRecipe(new Recipe.CommonInfo(true),
			new CraftingRecipe.CraftingBookInfo(CraftingBookCategory.MISC, ""), pattern, new ItemStackTemplate(Items.STICK));
		var grid = new WorktableCraftingContainer();
		grid.setItem(0, new ItemStack(Items.OAK_PLANKS));
		grid.setItem(3, new ItemStack(Items.BIRCH_PLANKS));
		grid.setItem(6, new ItemStack(Items.OAK_PLANKS));
		var stock = NonNullList.of(ItemStack.EMPTY, new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.BIRCH_PLANKS),
			new ItemStack(Items.SPRUCE_PLANKS));
		var used = RecipeUtils.getUsedMatrix(grid, stock, test.getLevel(), recipe);
		require(used != null && used.getItem(0).is(Items.BIRCH_PLANKS) && used.getItem(3).is(Items.SPRUCE_PLANKS)
			&& used.getItem(6).is(Items.OAK_PLANKS), "A flexible slot took the only oak plank");
		require(grid.getItem(0).is(Items.OAK_PLANKS) && grid.getItem(3).is(Items.BIRCH_PLANKS)
			&& stock.stream().allMatch(stack -> stack.getCount() == 1), "Selection mutated the pattern or stock");
		test.succeed();
	}

	@GameTest
	public void worktablePreservesFireworkStarColor(GameTestHelper test) {
		var tile = worktable(test, Items.GUNPOWDER, Items.DYE.red());
		var player = test.makeMockPlayer(GameType.SURVIVAL);
		var red = tile.getCurrentRecipe().getOutputIcon(test.getLevel());
		require(red.is(Items.FIREWORK_STAR), "Missing firework star preview");
		tile.setItem(0, new ItemStack(Items.DYE.blue()));
		tile.setItem(1, new ItemStack(Items.GUNPOWDER));
		require(!tile.mayPickup(RESULT) && !tile.onCraftingStart(player), "Accepted a different firework star color");
		require(tile.getItem(0).is(Items.DYE.blue()) && tile.getItem(1).is(Items.GUNPOWDER), "Failed color match consumed stock");
		tile.setItem(2, new ItemStack(Items.DYE.red()));
		require(tile.onCraftingStart(player) && ItemStack.matches(red, tile.getCurrentRecipe().getOutputIcon(test.getLevel())),
			"Did not skip the dye that changes the result");
		require(tile.getItem(0).is(Items.DYE.blue()) && tile.getItem(1).isEmpty() && tile.getItem(2).isEmpty(), "Consumed the wrong dye");
		test.succeed();
	}

	private static WorktableTile worktable(GameTestHelper test, Item top, Item bottom) {
		var pos = test.absolutePos(new BlockPos(3, 2, 3));
		var tile = (WorktableTile) F2MachineTests.place(test.getLevel(), pos, "worktable");
		var pattern = new WorktableCraftingContainer();
		pattern.setItem(0, new ItemStack(top));
		pattern.setItem(3, new ItemStack(bottom));
		tile.setCurrentRecipe(pattern);
		return tile;
	}
}
