package forestry.fabric.test;

import com.mojang.blaze3d.platform.NativeImage;
import forestry.Forestry;
import forestry.core.content.machines.gui.ContainerSmelter;
import forestry.core.content.machines.gui.GuiSmelter;
import forestry.core.content.machines.inventory.InventorySmelter;
import forestry.core.content.machines.tiles.TileSmelter;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3SmelterClientTest implements FabricClientGameTest {
	private static final BlockPos POS = new BlockPos(0, 100, 3);

	@Override
	public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			var server = world.getServer();
			server.runCommand("gamemode survival @a");
			server.runCommand("fill -4 99 -4 4 99 4 minecraft:stone");
			server.runCommand("fill -4 100 -4 4 103 4 minecraft:air");
			server.runCommand("tp @p 0.5 100 0.5 0 15");
			server.runOnServer(mc -> {
				var level = mc.overworld();
				mc.getPlayerList().getPlayers().getFirst().getInventory().clearContent();
				level.setBlockAndUpdate(POS, BuiltInRegistries.BLOCK.getValue(id("smelter")).defaultBlockState());
				var machine = (TileSmelter) level.getBlockEntity(POS);
				machine.setItem(0, new ItemStack(Items.COPPER_INGOT, 3));
				machine.setItem(1, new ItemStack(BuiltInRegistries.ITEM.getValue(id("tin_ingot"))));
				require(machine.hasWork() && machine.getStepsPerWorkCycle() == 40, "Missing bronze recipe");
			});
			world.getConnection().waitForChunksRender();
			context.waitFor(client -> client.level.getBlockEntity(POS) instanceof TileSmelter && client.gui.screen() == null);
			context.getInput().lookAt(POS);
			context.waitTick();
			context.getInput().pressKey(options -> options.keyUse);
			context.waitFor(client -> client.gui.screen() instanceof GuiSmelter);
			boolean jei = FabricLoader.getInstance().isModLoaded("jei");
			if (jei) context.waitFor(client -> F1JeiProbe.isReady());

			verifyProgress(context, world, 0, 0);
			checkClick(context, jei, 80, 40, 11, 15);
			checkClick(context, jei, 115, 40, 16, 15);
			checkClick(context, jei, 95, 57, 16, 16);
			verifyProgress(context, world, 20, 25);
			verifyProgress(context, world, 39, 48);
			verifyProgress(context, world, 40, 0);
			context.setScreen(() -> null);
			Forestry.LOGGER.info("FORESTRY_SMELTER_CLIENT_PASSED jei={}", jei);
		}
	}

	private static void checkClick(ClientGameTestContext context, boolean jei, int x, int y, int width, int height) {
		var screen = context.computeOnClient(client -> (GuiSmelter) client.gui.screen());
		var point = context.computeOnClient(client -> {
			if (jei) F1JeiProbe.checkSmelterArea(screen, x, y, width, height);
			var window = client.getWindow();
			return new double[]{
				(screen.getGuiLeft() + x + width / 2.0) * window.getScreenWidth() / window.getGuiScaledWidth(),
				(screen.getGuiTop() + y + height / 2.0) * window.getScreenHeight() / window.getGuiScaledHeight()
			};
		});
		context.getInput().setCursorPos(point[0], point[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		if (jei) {
			context.waitFor(client -> F1JeiProbe.showingSmelterRecipes(screen), 80);
			context.takeScreenshot("smelter-jei-" + x);
			context.getInput().pressKey(GLFW.GLFW_KEY_ESCAPE);
			context.waitFor(client -> client.gui.screen() == screen, 60);
		} else {
			context.waitTicks(3);
			context.runOnClient(client -> require(client.gui.screen() == screen, "Inactive click area changed screens"));
		}
		Forestry.LOGGER.info("FORESTRY_SMELTER_CLICK x={} y={} jei={}", x, y, jei);
	}

	private static void verifyProgress(ClientGameTestContext context, TestSingleplayerContext world, int step, int pixels) {
		var server = world.getServer();
		context.getInput().setCursorPos(4, 4);
		// Supply only enough energy to reach the next observation point on normal server ticks.
		server.runOnServer(mc -> {
			var machine = (TileSmelter) mc.overworld().getBlockEntity(POS);
			int remaining = step - machine.getWorkCounter();
			machine.getEnergyManager().setEnergyStored(remaining * machine.getEnergyPerWorkCycle() / machine.getStepsPerWorkCycle());
		});
		server.waitFor(mc -> atStep((TileSmelter) mc.overworld().getBlockEntity(POS), step, pixels), 240);
		context.waitFor(client -> client.player.containerMenu instanceof ContainerSmelter menu && atStep(menu.getTile(), step, pixels), 60);
		context.waitTicks(2);
		var origin = context.computeOnClient(client -> {
			var screen = (GuiSmelter) client.gui.screen();
			var window = client.getWindow();
			return new int[]{screen.getGuiLeft(), screen.getGuiTop(), window.getGuiScaledWidth(), window.getGuiScaledHeight()};
		});
		var path = context.takeScreenshot("smelter-step-" + step);
		try (var input = Files.newInputStream(path); var image = NativeImage.read(input)) {
			// The shafts brighten, the short connectors darken and the preview background fills left to right.
			for (int x : new int[]{85, 125}) {
				require((shade(image, origin, x, 46) > 200) == (x < 81 + pixels), "Wrong arrow at x=" + x + " step=" + step);
			}
			for (int x : new int[]{92, 112}) {
				require((shade(image, origin, x, 46) < 128) == (x < 81 + pixels), "Wrong connector at x=" + x + " step=" + step);
			}
			for (int x : new int[]{96, 109}) {
				require((shade(image, origin, x, 39) > 160) == (x < 81 + pixels), "Wrong preview at x=" + x + " step=" + step);
			}
		} catch (IOException error) {
			throw new UncheckedIOException(error);
		}
		Forestry.LOGGER.info("FORESTRY_SMELTER_PROGRESS step={} pixels={}", step, pixels);
	}

	private static int shade(NativeImage image, int[] origin, int x, int y) {
		int sx = (int) ((origin[0] + x + 0.5) * image.getWidth() / origin[2]);
		int sy = (int) ((origin[1] + y + 0.5) * image.getHeight() / origin[3]);
		return image.getPixel(sx, sy) & 255;
	}

	private static boolean atStep(TileSmelter machine, int step, int pixels) {
		if (machine.getProgressScaled(50) != pixels || machine.getWorkCounter() != step % 40) return false;
		var output = machine.getItem(InventorySmelter.SLOT_OUTPUT);
		var bronze = new ItemStack(BuiltInRegistries.ITEM.getValue(id("bronze_ingot")), 4);
		var preview = machine.getCraftPreviewInventory().getItem(0);
		if (step == 40) {
			return ItemStack.matches(output, bronze) && preview.isEmpty() && machine.getItem(0).isEmpty() && machine.getItem(1).isEmpty();
		}
		return output.isEmpty() && ItemStack.matches(preview, bronze);
	}
}
