package forestry.fabric.test;

import forestry.Forestry;
import forestry.core.content.backpacks.BrokenTag;
import forestry.core.content.backpacks.features.BackpackItems;
import forestry.core.content.backpacks.gui.ContainerBackpack;
import forestry.core.content.backpacks.gui.GuiBackpack;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.SharedConstants;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.LinkedHashSet;

import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3BackpackTagsClientTest implements FabricClientGameTest {
	private static final String PACK = "backpack_test";

	@Override
	public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			var server = world.getServer();
			server.runCommand("gamemode survival @a");
			world.getConnection().waitForChunksRender();
			server.runOnServer(mc -> {
				var player = mc.getPlayerList().getPlayers().getFirst();
				player.getInventory().clearContent();
				player.setItemInHand(InteractionHand.MAIN_HAND, BackpackItems.MINER_BACKPACK.stack());
				player.inventoryMenu.broadcastChanges();
			});
			context.waitFor(mc -> mc.gui.screen() == null && mc.player.getMainHandItem().is(BackpackItems.MINER_BACKPACK.item()));
			open(context, world, false);
			close(context, world);
			reload(context, world, true);
			open(context, world, true);
			showDiagnostic(context);
			close(context, world);
			reload(context, world, false);
			open(context, world, false);
			context.takeScreenshot("backpack-tags-repaired");
			close(context, world);
			Forestry.LOGGER.info("FORESTRY_BACKPACK_TAGS_PASSED broken=1 repaired=0");
		}
	}

	private static void reload(ClientGameTestContext context, TestSingleplayerContext world, boolean broken) {
		var root = world.getWorldSave().getSaveDirectory().resolve("datapacks/" + PACK);
		try {
			var tags = root.resolve("data/forestry/tags/item/backpack");
			Files.createDirectories(tags.resolve("allow"));
			Files.createDirectories(tags.resolve("reject"));
			var version = SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA);
			String range = "[" + version.major() + "," + version.minor() + "]";
			Files.writeString(root.resolve("pack.mcmeta"), """
				{"pack":{"description":"Backpack tag regression","min_format":%s,"max_format":%s}}
				""".formatted(range, range));
			Files.writeString(tags.resolve("allow/miner.json"), """
				{"replace":true,"values":["#forestry:backpack/sample",{"id":"#absent:optional","required":false}]}
				""");
			Files.writeString(tags.resolve("reject/miner.json"), """
				{"replace":true,"values":["minecraft:apple"]}
				""");
			Files.writeString(tags.resolve("sample.json"), """
				{"values":["minecraft:diamond","minecraft:apple",{"id":"absent:ore","required":%s}]}
				""".formatted(broken));
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		var future = world.getServer().computeOnServer(mc -> {
			mc.getPackRepository().reload();
			var selected = new LinkedHashSet<>(mc.getPackRepository().getSelectedIds());
			selected.add("file/" + PACK);
			return mc.reloadResources(selected);
		});
		context.waitFor(mc -> future.isDone());
		future.join();
		world.getConnection().waitForClientboundPackets();
	}

	private static void open(ClientGameTestContext context, TestSingleplayerContext world, boolean broken) {
		context.runOnClient(mc -> mc.gameMode.useItem(mc.player, InteractionHand.MAIN_HAND));
		context.waitFor(mc -> mc.gui.screen() instanceof GuiBackpack);
		context.waitTicks(3);
		world.getServer().runOnServer(mc -> verifyFilter((ContainerBackpack) mc.getPlayerList().getPlayers().getFirst().containerMenu, broken));
		context.runOnClient(mc -> {
			var screen = (GuiBackpack) mc.gui.screen();
			var menu = screen.getMenu();
			verifyFilter(menu, broken);
			var issues = menu.getBrokenTags();
			require(issues.total() == (broken ? 1 : 0) && screen.getExtraGuiAreas().size() == issues.total(),
				"Unexpected diagnostic after data pack reload: " + issues);
			if (broken) {
				var issue = issues.shown().getFirst();
				String text = issue.getMessage().getString();
				require(issue.reason() == BrokenTag.Reason.MISSING_ENTRY && text.contains("#forestry:backpack/sample")
					&& text.contains("absent:ore") && text.contains("file/" + PACK), "Missing translated diagnostic or pack id: " + text);
			}
		});
	}

	private static void verifyFilter(ContainerBackpack menu, boolean broken) {
		var slot = menu.getForestrySlot(0);
		require(slot.mayPlace(new ItemStack(Items.DIAMOND)) == !broken && !slot.mayPlace(new ItemStack(Items.APPLE)),
			"Backpack filter did not follow the live allow/reject tags");
	}

	private static void showDiagnostic(ClientGameTestContext context) {
		var point = context.computeOnClient(mc -> {
			var tab = ((GuiBackpack) mc.gui.screen()).getExtraGuiAreas().getFirst();
			var window = mc.getWindow();
			return new double[]{
				(tab.getX() + 12.0) * window.getScreenWidth() / window.getGuiScaledWidth(),
				(tab.getY() + 12.0) * window.getScreenHeight() / window.getGuiScaledHeight()
			};
		});
		context.getInput().setCursorPos(point[0], point[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.getInput().setCursorPos(2, 2);
		context.waitFor(mc -> ((GuiBackpack) mc.gui.screen()).getExtraGuiAreas().getFirst().getWidth() > 40, 80);
		context.waitTicks(15);
		context.takeScreenshot("backpack-tags-error");
	}

	private static void close(ClientGameTestContext context, TestSingleplayerContext world) {
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(mc -> mc.gui.screen() == null);
		world.getServer().waitFor(mc -> {
			var player = mc.getPlayerList().getPlayers().getFirst();
			return player.containerMenu == player.inventoryMenu;
		});
	}
}
