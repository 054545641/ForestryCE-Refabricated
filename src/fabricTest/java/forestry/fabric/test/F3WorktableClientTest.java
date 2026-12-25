package forestry.fabric.test;

import forestry.Forestry;
import forestry.core.content.worktable.features.WorktableBlocks;
import forestry.core.content.worktable.inventory.WorktableInventory;
import forestry.core.content.worktable.screens.WorktableMenu;
import forestry.core.content.worktable.screens.WorktableScreen;
import forestry.core.content.worktable.tiles.WorktableTile;
import forestry.core.platform.gui.ContainerForestry;
import forestry.core.platform.inventory.InventoryGhostCrafting;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3WorktableClientTest implements FabricClientGameTest {
	private static final int STOCK = ContainerForestry.PLAYER_INV_SLOTS;
	private static final int GRID = STOCK + WorktableInventory.SLOT_INVENTORY_COUNT;
	private static final int OUTPUT = GRID + InventoryGhostCrafting.SLOT_CRAFTING_RESULT;

	@Override
	public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			var pos = new BlockPos(0, 100, 3);
			var server = world.getServer();
			server.runCommand("gamemode survival @a");
			server.runCommand("fill -4 99 -4 4 99 4 minecraft:stone");
			server.runCommand("fill -4 100 -4 4 103 4 minecraft:air");
			server.runCommand("tp @p 0.5 100 0.5 0 15");
			server.runOnServer(mc -> {
				var level = mc.overworld();
				mc.getPlayerList().getPlayers().getFirst().getInventory().clearContent();
				level.setBlockAndUpdate(pos, WorktableBlocks.WORKTABLE.defaultState());
				var tile = (WorktableTile) level.getBlockEntity(pos);
				tile.setItem(0, new ItemStack(Items.COAL, 2));
				tile.setItem(1, new ItemStack(Items.STICK, 2));
			});
			world.getConnection().waitForChunksRender();
			context.waitFor(client -> client.level.getBlockEntity(pos) instanceof WorktableTile && client.gui.screen() == null);
			context.getInput().lookAt(pos);
			context.waitTick();
			context.getInput().pressKey(options -> options.keyUse);
			context.waitFor(client -> client.gui.screen() instanceof WorktableScreen screen
				&& screen.getMenu().getSlot(STOCK + 1).getItem().is(Items.STICK));

			for (int slot : new int[]{STOCK, GRID, STOCK, STOCK + 1, GRID + 3, STOCK + 1}) {
				click(context, slot);
			}
			context.waitFor(client -> client.player.containerMenu.getSlot(OUTPUT).hasItem(), 60);
			context.takeScreenshot("worktable-torch-preview");
			for (int batch = 1; batch <= 2; batch++) {
				click(context, OUTPUT);
				context.runOnClient(client -> require(ItemStack.matches(client.player.containerMenu.getCarried(),
					new ItemStack(Items.TORCH, 4)), "Expected four torches on the cursor"));
				click(context, 0);
				int crafted = batch;
				server.waitFor(mc -> mc.getPlayerList().getPlayers().getFirst().containerMenu instanceof WorktableMenu menu
					&& afterCraft(menu, crafted), 60);
				context.waitFor(client -> client.player.containerMenu instanceof WorktableMenu menu && afterCraft(menu, crafted), 60);
				context.takeScreenshot("worktable-torch-batch-" + batch);
			}
			click(context, OUTPUT);
			context.runOnClient(client -> require(afterCraft((WorktableMenu) client.player.containerMenu, 2), "Crafted without stock"));
			server.runOnServer(mc -> require(afterCraft((WorktableMenu) mc.getPlayerList().getPlayers().getFirst().containerMenu, 2),
				"Server granted a third batch without stock"));
			context.setScreen(() -> null);
		}
		Forestry.LOGGER.info("FORESTRY_WORKTABLE_CLIENT_PASSED");
	}

	private static boolean afterCraft(WorktableMenu menu, int batch) {
		return menu.getCarried().isEmpty() && ItemStack.matches(menu.getSlot(0).getItem(), new ItemStack(Items.TORCH, 4 * batch))
			&& menu.getSlot(STOCK).getItem().getCount() == 2 - batch && menu.getSlot(STOCK + 1).getItem().getCount() == 2 - batch
			&& menu.getTile().getMemory().getRecipe(0) != null && menu.getSlot(OUTPUT).hasItem() == (batch == 1);
	}

	private static void click(ClientGameTestContext context, int index) {
		context.runOnClient(client -> {
			var screen = (WorktableScreen) client.gui.screen();
			var slot = screen.getMenu().getSlot(index);
			double x = screen.getGuiLeft() + slot.x + 8;
			double y = screen.getGuiTop() + slot.y + 8;
			screen.mouseClicked(x, y, 0);
			screen.mouseReleased(x, y, 0);
		});
		context.waitTick();
	}
}
