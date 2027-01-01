package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.core.content.analyzer.PortableAnalyzerScreen;
import forestry.core.features.CoreUtilityItems;
import forestry.core.platform.gui.widgets.ItemStackWidget;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import org.lwjgl.glfw.GLFW;

import static forestry.core.platform.gui.ContainerForestry.PLAYER_INV_SLOTS;
import static forestry.core.platform.inventory.PortableAnalyzerInventory.SLOT_ANALYZE_3;
import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3AnalyzerProductsClientTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		boolean jei = FabricLoader.getInstance().isModLoaded("jei");
		try (var world = context.worldBuilder().create()) {
			world.getServer().runCommand("gamemode survival @a");
			world.getConnection().waitForChunksRender();
			world.getServer().runOnServer(server -> {
				var player = server.getPlayerList().getPlayers().getFirst();
				player.getInventory().clearContent();
				player.setItemInHand(InteractionHand.MAIN_HAND, CoreUtilityItems.CREATIVE_PORTABLE_ANALYZER.stack());
				player.getInventory().setItem(9, SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.AUSTERE).createStack(BeeLifeStage.PRINCESS));
				player.inventoryMenu.broadcastChanges();
			});
			context.waitFor(client -> client.player.getMainHandItem().is(CoreUtilityItems.CREATIVE_PORTABLE_ANALYZER.item())
				&& client.gui.screen() == null && (!jei || F1JeiProbe.isReady()));
			context.runOnClient(client -> client.gameMode.useItem(client.player, InteractionHand.MAIN_HAND));
			context.waitFor(client -> client.gui.screen() instanceof PortableAnalyzerScreen screen && screen.getMenu().getSlot(0).hasItem());
			F3CreativeAnalyzerClientTest.click(context, 0, PLAYER_INV_SLOTS + SLOT_ANALYZE_3);
			var screen = context.computeOnClient(client -> (PortableAnalyzerScreen) client.gui.screen());
			context.waitFor(client -> screen.getWidgetManager().getWidgets().stream().filter(ItemStackWidget.class::isInstance).count() == 2, 80);
			context.runOnClient(client -> client.gui.toastManager().clear());
			checkItem(context, screen, "parched_comb", false, jei);
			checkItem(context, screen, "powdery_comb", true, jei);
			F3CreativeAnalyzerClientTest.click(context, PLAYER_INV_SLOTS + SLOT_ANALYZE_3, 0);
			context.waitFor(client -> screen.getWidgetManager().getWidgets().stream().noneMatch(ItemStackWidget.class::isInstance), 60);
			context.setScreen(() -> null);
		}
		Forestry.LOGGER.info("FORESTRY_ANALYZER_PRODUCTS_PASSED jei={}", jei);
	}

	private static void checkItem(ClientGameTestContext context, PortableAnalyzerScreen screen, String item, boolean specialty, boolean jei) {
		var position = context.computeOnClient(client -> {
			var widget = screen.getWidgetManager().getWidgets().stream().filter(ItemStackWidget.class::isInstance)
				.map(ItemStackWidget.class::cast).filter(w -> w.getItemStack().is(BuiltInRegistries.ITEM.getValue(id(item))))
				.findFirst().orElseThrow();
			var stack = widget.getItemStack();
			int x = widget.getX(), y = widget.getY();
			require(widget.isMouseOver(x, y) && widget.isMouseOver(x + 15, y + 15)
				&& !widget.isMouseOver(x + 16, y) && !widget.isMouseOver(x, y + 16), "Incorrect icon bounds for " + item);
			var tooltip = widget.getToolTip(x + 8, y + 8);
			require(tooltip != null && tooltip.getLines().equals(Screen.getTooltipFromItem(client, stack)), "Incomplete tooltip for " + item);
			if (jei) F1JeiProbe.checkAnalyzerIngredient(screen, screen.getGuiLeft() + x, screen.getGuiTop() + y, stack);
			var window = client.getWindow();
			double scaleX = (double) window.getScreenWidth() / window.getGuiScaledWidth();
			double scaleY = (double) window.getScreenHeight() / window.getGuiScaledHeight();
			return new double[]{(screen.getGuiLeft() + x + 8) * scaleX, (screen.getGuiTop() + y + 8) * scaleY,
				(screen.getGuiTop() + y - 7) * scaleY};
		});
		if (specialty) {
			context.getInput().setCursorPos(position[0], position[2]);
			context.waitTicks(4);
			context.takeScreenshot("analyzer-specialty-climate");
		}
		context.getInput().setCursorPos(position[0], position[1]);
		context.waitTicks(4);
		context.takeScreenshot("analyzer-" + item);
		if (jei) {
			context.getInput().pressKey(specialty ? GLFW.GLFW_KEY_U : GLFW.GLFW_KEY_R);
			context.waitFor(client -> F1JeiProbe.showingAnalyzerRecipes(screen), 80);
			context.waitTicks(3);
			context.takeScreenshot(specialty ? "analyzer-jei-uses" : "analyzer-jei-recipes");
			context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
			context.waitFor(client -> client.gui.screen() == screen && !screen.getWidgetManager().getWidgets().isEmpty(), 60);
		}
	}
}
