package forestry.fabric.test;

import forestry.Forestry;
import forestry.core.platform.gui.ContainerForestry;
import forestry.core.platform.gui.ContainerItemInventory;
import forestry.core.platform.gui.GuiForestry;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import org.lwjgl.glfw.GLFW;

import java.util.List;
import java.util.Properties;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;
import static net.minecraft.world.InteractionHand.MAIN_HAND;
import static net.minecraft.world.InteractionHand.OFF_HAND;

@SuppressWarnings("UnstableApiUsage")
public final class F3HandheldClientTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		// Opt in only on local test setups that already have a developer-accepted server EULA.
		if (Boolean.getBoolean("forestry.testHandheldDedicated")) {
			runDedicated(context);
		} else {
			try (var world = context.worldBuilder().create()) {
				world.getConnection().waitForChunksRender();
				checkMenus(context, world.getServer());
			}
		}
		Forestry.LOGGER.info("FORESTRY_HANDHELD_CLIENT_PASSED dedicated={}", Boolean.getBoolean("forestry.testHandheldDedicated"));
	}

	private static void runDedicated(ClientGameTestContext context) {
		var settings = new Properties();
		settings.setProperty("level-name", "forestry-handheld-test");
		settings.setProperty("server-ip", "127.0.0.1");
		try (var server = context.worldBuilder().createServer(settings); var connection = server.connect()) {
			connection.waitForChunksRender();
			checkMenus(context, server);
		}
	}

	private static void checkMenus(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("gamemode survival @a");
		server.runCommand("fill -3 99 -3 3 99 3 minecraft:stone");
		server.runCommand("fill -3 100 -3 3 104 3 minecraft:air");
		server.runCommand("tp @p 0.5 100 0.5 0 0");
		// Control: the same key and slot must still swap an unrelated offhand stack.
		open(context, server, "portable_analyzer", MAIN_HAND);
		swapOverFirstSlot(context);
		waitForSwap(context, server, true);
		swapOverFirstSlot(context);
		waitForSwap(context, server, false);
		close(context, server);

		for (String item : List.of("portable_analyzer", "miner_backpack", "apiarists_backpack", "soldering_iron")) {
			open(context, server, item, OFF_HAND);
			checkLocked(context, server, item);
			close(context, server);
		}
		if (FabricLoader.getInstance().isModLoaded("forestrymail")) checkLetter(context, server);
	}

	private static void open(ClientGameTestContext context, TestServerContext server, String name, InteractionHand hand) {
		var item = BuiltInRegistries.ITEM.getValue(id(name));
		server.runOnServer(mc -> {
			var player = mc.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(hand, new ItemStack(item));
			if (hand == MAIN_HAND) player.setItemInHand(OFF_HAND, new ItemStack(Items.APPLE, 3));
			else player.getInventory().setItem(10, new ItemStack(Items.STICK));
			player.inventoryMenu.broadcastChanges();
		});
		context.waitFor(mc -> mc.player.getItemInHand(hand).is(item) && mc.gui.screen() == null);
		useHeld(context, hand);
	}

	private static void useHeld(ClientGameTestContext context, InteractionHand hand) {
		context.runOnClient(mc -> mc.gameMode.useItem(mc.player, hand));
		context.waitFor(mc -> mc.gui.screen() instanceof GuiForestry<?>
			&& mc.player.containerMenu instanceof ContainerItemInventory<?>);
		context.waitTicks(3);
	}

	private static void close(ClientGameTestContext context, TestServerContext server) {
		context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
		context.waitFor(mc -> mc.gui.screen() == null);
		server.waitFor(mc -> {
			var player = mc.getPlayerList().getPlayers().getFirst();
			return player.containerMenu == player.inventoryMenu;
		});
	}

	private static void swapOverFirstSlot(ClientGameTestContext context) {
		hover(context, 0);
		context.getInput().pressKey(options -> options.keySwapOffhand);
	}

	private static void hover(ClientGameTestContext context, int index) {
		var point = context.computeOnClient(mc -> {
			var screen = (GuiForestry<?>) mc.gui.screen();
			var slot = screen.getMenu().getSlot(index);
			var window = mc.getWindow();
			return new double[]{
				(screen.getGuiLeft() + slot.x + 8.0) * window.getScreenWidth() / window.getGuiScaledWidth(),
				(screen.getGuiTop() + slot.y + 8.0) * window.getScreenHeight() / window.getGuiScaledHeight()
			};
		});
		context.getInput().setCursorPos(point[0], point[1]);
		context.waitTicks(2);
	}

	private static boolean swapped(Player player, boolean inSlot) {
		var slot = player.containerMenu.getSlot(0).getItem();
		var apples = inSlot ? slot : player.getOffhandItem();
		return apples.is(Items.APPLE) && apples.getCount() == 3 && (inSlot ? player.getOffhandItem() : slot).isEmpty();
	}

	private static void waitForSwap(ClientGameTestContext context, TestServerContext server, boolean inSlot) {
		server.waitFor(mc -> swapped(mc.getPlayerList().getPlayers().getFirst(), inSlot), 60);
		context.waitFor(mc -> swapped(mc.player, inSlot), 60);
	}

	private static void checkLocked(ClientGameTestContext context, TestServerContext server, String name) {
		int window = context.computeOnClient(mc -> mc.player.containerMenu.containerId);
		swapOverFirstSlot(context);
		// Confirm that the server processed the preceding swap by waiting for a subsequent legal click.
		clickSlots(context, 1, 2);
		server.waitFor(mc -> mc.getPlayerList().getPlayers().getFirst().getInventory().getItem(11).is(Items.STICK), 80);
		context.waitFor(mc -> mc.player.getInventory().getItem(11).is(Items.STICK), 80);
		context.runOnClient(mc -> assertLocked(mc.player, window, name));
		server.runOnServer(mc -> assertLocked(mc.getPlayerList().getPlayers().getFirst(), window, name));
		context.takeScreenshot("offhand-" + name);
		Forestry.LOGGER.info("FORESTRY_OFFHAND_LOCKED item={} menu={}", name, window);
	}

	private static void assertLocked(Player player, int window, String name) {
		var menu = player.containerMenu;
		require(menu.containerId == window && menu.getSlot(0).getItem().isEmpty()
			&& player.getOffhandItem().is(BuiltInRegistries.ITEM.getValue(id(name))), "Offhand item moved: " + name);
	}

	private static void checkLetter(ClientGameTestContext context, TestServerContext server) {
		open(context, server, "letter_empty_fresh", OFF_HAND);
		checkLocked(context, server, "letter_empty_fresh");
		server.runOnServer(mc -> {
			var player = mc.getPlayerList().getPlayers().getFirst();
			var tool = new ItemStack(Items.DIAMOND_PICKAXE);
			tool.enchant(player.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.FORTUNE), 3);
			player.getInventory().setItem(9, tool);
			player.containerMenu.broadcastChanges();
		});
		// Four postage slots precede the first attachment. Avoid loading mail classes in core-only runs.
		int attachment = ContainerForestry.PLAYER_INV_SLOTS + 4;
		checkTool(context, server, 0, attachment);
		clickSlots(context, 0, attachment);
		checkTool(context, server, attachment, 0);
		close(context, server);
		checkClosedLetter(context, server, true);
		useHeld(context, OFF_HAND);
		checkTool(context, server, attachment, 0);
		hover(context, attachment);
		context.takeScreenshot("letter-reopened-fortune-iii");
		clickSlots(context, attachment, 0);
		checkTool(context, server, 0, attachment);
		close(context, server);
		checkClosedLetter(context, server, false);
		useHeld(context, OFF_HAND);
		checkTool(context, server, 0, attachment);
		hover(context, 0);
		context.takeScreenshot("letter-attachment-returned");
		close(context, server);
		Forestry.LOGGER.info("FORESTRY_ENCHANTED_LETTER_ROUND_TRIP_PASSED");
	}

	private static void clickSlots(ClientGameTestContext context, int... slots) {
		for (int slot : slots) {
			hover(context, slot);
			context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
			context.waitTick();
		}
	}

	private static void checkTool(ClientGameTestContext context, TestServerContext server, int full, int empty) {
		server.waitFor(mc -> toolReady(mc.getPlayerList().getPlayers().getFirst(), full, empty), 80);
		context.waitFor(mc -> toolReady(mc.player, full, empty), 80);
	}

	private static boolean toolReady(Player player, int full, int empty) {
		var menu = player.containerMenu;
		return menu.getCarried().isEmpty() && menu.getSlot(empty).getItem().isEmpty()
			&& isFortunePickaxe(player, menu.getSlot(full).getItem());
	}

	private static boolean isFortunePickaxe(Player player, ItemStack stack) {
		var fortune = player.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.FORTUNE);
		return stack.is(Items.DIAMOND_PICKAXE) && stack.getCount() == 1 && EnchantmentHelper.getItemEnchantmentLevel(fortune, stack) == 3;
	}

	private static void checkClosedLetter(ClientGameTestContext context, TestServerContext server, boolean attached) {
		server.waitFor(mc -> Mail.matches(mc.getPlayerList().getPlayers().getFirst(), attached), 80);
		context.waitFor(mc -> Mail.matches(mc.player, attached), 80);
	}

	private static final class Mail {
		static boolean matches(Player player, boolean attached) {
			var letter = forestry.mail.letters.LetterUtils.getLetterData(player.getOffhandItem());
			return letter != null && letter.countAttachments() == (attached ? 1 : 0)
				&& isFortunePickaxe(player, attached ? letter.getItem(0) : player.getInventory().getItem(9))
				&& player.getInventory().countItem(Items.DIAMOND_PICKAXE) == (attached ? 0 : 1);
		}
	}
}
