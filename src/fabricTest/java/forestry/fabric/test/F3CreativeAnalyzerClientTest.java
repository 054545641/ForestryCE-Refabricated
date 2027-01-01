package forestry.fabric.test;

import com.mojang.blaze3d.platform.NativeImage;
import forestry.Forestry;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import forestry.core.content.analyzer.PortableAnalyzerMenu;
import forestry.core.content.analyzer.PortableAnalyzerScreen;
import forestry.core.features.CoreDataComponents;
import forestry.core.platform.config.ForestryConfig;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

import static forestry.core.features.CoreUtilityItems.CREATIVE_PORTABLE_ANALYZER;
import static forestry.core.features.CoreUtilityItems.PORTABLE_ANALYZER;
import static forestry.core.platform.gui.ContainerForestry.PLAYER_INV_SLOTS;
import static forestry.core.platform.inventory.PortableAnalyzerInventory.*;
import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3CreativeAnalyzerClientTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			var server = world.getServer();
			server.runCommand("gamemode survival @a");
			server.runCommand("fill -3 99 -3 3 99 3 minecraft:stone");
			server.runCommand("fill -3 100 -3 3 104 3 minecraft:air");
			server.runCommand("tp @p 0.5 100 0.5 0 0");
			world.getConnection().waitForChunksRender();
			checkVariant(context, world, false);
			checkVariant(context, world, true);
		}
		Forestry.LOGGER.info("FORESTRY_CREATIVE_ANALYZER_CLIENT_PASSED");
	}

	private static void checkVariant(ClientGameTestContext context, TestSingleplayerContext world, boolean creative) {
		var feature = creative ? CREATIVE_PORTABLE_ANALYZER : PORTABLE_ANALYZER;
		var hand = creative ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
		world.getServer().runOnServer(server -> {
			var player = server.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.setItemInHand(hand, feature.stack());
			player.getInventory().setItem(9, SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST).createStack(BeeLifeStage.DRONE));
			player.getInventory().setItem(10, new ItemStack(BuiltInRegistries.ITEM.getValue(id("honey_drop")), 2));
			player.inventoryMenu.broadcastChanges();
		});
		context.waitFor(client -> client.player.getItemInHand(hand).is(feature.item()) && client.gui.screen() == null);
		context.runOnClient(client -> {
			var stack = client.player.getItemInHand(hand);
			var model = GuiItemRenderState.capture(client, stack);
			require(model.captured.stream().flatMap(layer -> layer.prepareQuadList().stream())
				.anyMatch(quad -> quad.materialInfo().sprite().contents().name().equals(id("item/" + feature.id().getPath()))),
				"Incorrect analyzer model " + feature.id());
			require(!stack.getHoverName().getString().equals(feature.item().getDescriptionId()), "Untranslated analyzer name");
			var tooltip = stack.getTooltipLines(Item.TooltipContext.EMPTY, client.player, TooltipFlag.Default.NORMAL);
			var charges = Component.translatable("item.forestry.portable_analyzer.charges", 0).getString();
			require(tooltip.stream().anyMatch(line -> line.getString().equals(charges)) != creative
				&& tooltip.stream().noneMatch(line -> line.getString().contains("creative_portable_analyzer.charges")), "Wrong analyzer charge tooltip");
			client.gameMode.useItem(client.player, hand);
		});
		context.waitFor(client -> client.gui.screen() instanceof PortableAnalyzerScreen screen
			&& screen.getMenu().getItemInventory().isCreative() == creative && !screen.getMenu().getSlot(0).getItem().isEmpty());
		checkState(context, world, creative, -1, 0);
		checkScreen(context, creative, -1);

		if (creative) {
			click(context, 0, PLAYER_INV_SLOTS + SLOT_ANALYZE_2);
		} else {
			click(context, 0, PLAYER_INV_SLOTS + SLOT_SPECIMEN);
			checkState(context, world, false, SLOT_SPECIMEN, 0);
			checkScreen(context, false, SLOT_SPECIMEN);
			click(context, 1, PLAYER_INV_SLOTS + SLOT_ENERGY);
		}
		int page = creative ? SLOT_ANALYZE_2 : SLOT_ANALYZE_1;
		int charges = creative ? 0 : 1;
		checkState(context, world, creative, page, charges);
		checkScreen(context, creative, page);
		close(context, world);
		context.runOnClient(client -> client.gameMode.useItem(client.player, hand));
		checkState(context, world, creative, page, charges);
		click(context, PLAYER_INV_SLOTS + page, 0);
		checkState(context, world, creative, -1, charges);
		world.getServer().runOnServer(mc -> {
			var player = mc.getPlayerList().getPlayers().getFirst();
			var bee = player.getInventory().getItem(9);
			require(bee.getCount() == 1 && IIndividualHandlerItem.filter(bee, individual -> individual.isAnalyzed()), "Lost analyzed drone");
			require(player.getInventory().getItem(10).getCount() == (creative ? 2 : 0), "Unexpected honey consumption");
			require(player.getItemInHand(hand).getOrDefault(CoreDataComponents.ALYZER_CHARGES.get(), 0) == charges, "Lost saved charge");
		});
		close(context, world);
	}

	private static void checkState(ClientGameTestContext context, TestSingleplayerContext world, boolean creative, int slot, int charges) {
		world.getServer().waitFor(server -> matches(server.getPlayerList().getPlayers().getFirst(), creative, slot, charges), 80);
		context.waitFor(client -> client.gui.screen() instanceof PortableAnalyzerScreen screen && matches(client.player, creative, slot, charges)
			&& screen.getHints().isEmpty() == (slot < 0)
			&& screen.getExtraGuiAreas().stream().anyMatch(area -> area.getX() >= screen.getGuiLeft() + screen.getSizeX())
				== (slot >= 0 && ForestryConfig.CLIENT.enableHints.get()), 80);
	}

	private static boolean matches(Player player, boolean creative, int slot, int charges) {
		if (!(player.containerMenu instanceof PortableAnalyzerMenu menu) || !menu.getCarried().isEmpty()) return false;
		var inventory = menu.getItemInventory();
		if (inventory.isCreative() != creative || menu.getForestrySlot(SLOT_ENERGY).isActive() == creative
			|| inventory.getItem(SLOT_ENERGY).getCount() != charges) return false;
		if (slot < 0) return !inventory.hasSpecimen();
		return inventory.getItem(slot).getCount() == 1 && IIndividualHandlerItem.filter(inventory.getItem(slot),
			individual -> individual.isAnalyzed() == (slot >= SLOT_ANALYZE_1));
	}

	static void click(ClientGameTestContext context, int... slots) {
		for (int index : slots) {
			context.runOnClient(client -> {
				var screen = (PortableAnalyzerScreen) client.gui.screen();
				var slot = screen.getMenu().getSlot(index);
				int x = screen.getGuiLeft() + slot.x + 8;
				int y = screen.getGuiTop() + slot.y + 8;
				screen.mouseClicked(x, y, 0);
				screen.mouseReleased(x, y, 0);
			});
			context.waitTick();
		}
	}

	private static void close(ClientGameTestContext context, TestSingleplayerContext world) {
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitFor(client -> client.gui.screen() == null);
		world.getServer().waitFor(mc -> {
			var player = mc.getPlayerList().getPlayers().getFirst();
			return player.containerMenu == player.inventoryMenu;
		});
	}

	private static void checkScreen(ClientGameTestContext context, boolean creative, int occupied) {
		context.getInput().setCursorPos(4, 4);
		// Advancement and recipe toasts can cover the entire right-hand column at GUI scale 2.
		context.runOnClient(client -> client.gui.toastManager().clear());
		context.waitTicks(2);
		var origin = context.computeOnClient(client -> {
			var screen = (PortableAnalyzerScreen) client.gui.screen();
			return new int[]{screen.getGuiLeft(), screen.getGuiTop(), client.getWindow().getGuiScaledWidth(), client.getWindow().getGuiScaledHeight()};
		});
		String stage = switch (occupied) {
			case SLOT_SPECIMEN -> "waiting-for-honey";
			case SLOT_ANALYZE_1 -> "ordinary-paid";
			case SLOT_ANALYZE_2 -> "creative-free";
			default -> creative ? "creative-empty" : "ordinary-empty";
		};
		var path = context.takeScreenshot("analyzer-" + stage);
		try (var input = Files.newInputStream(path); var image = NativeImage.read(input)) {
			if (occupied < 0) {
				int stripe = pixel(image, origin, 10, 12);
				require(((stripe >> 16 & 255) > (stripe >> 8 & 255)) == creative && stripe != pixel(image, origin, 10, 20),
					"Expected distinct pink and blue stripes");
				require(((pixel(image, origin, 230, 16) & 255) > 160) == creative, "Wrong honey slot background");
			}
			// These parts of the question mark and Roman numerals are transparent on every drone animation frame.
			require(((pixel(image, origin, 228, 29) & 255) < 95) == (occupied != SLOT_SPECIMEN), "Specimen icon visibility " + stage);
			require(((pixel(image, origin, 230, 61) & 255) < 95) == (occupied != SLOT_ANALYZE_1), "Page I icon visibility " + stage);
			require(((pixel(image, origin, 228, 79) & 255) < 95) == (occupied != SLOT_ANALYZE_2), "Page II icon visibility " + stage);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static int pixel(NativeImage image, int[] origin, int x, int y) {
		int sx = (int) ((origin[0] + x + 0.5) * image.getWidth() / origin[2]);
		int sy = (int) ((origin[1] + y + 0.5) * image.getHeight() / origin[3]);
		return image.getPixel(sx, sy);
	}
}
