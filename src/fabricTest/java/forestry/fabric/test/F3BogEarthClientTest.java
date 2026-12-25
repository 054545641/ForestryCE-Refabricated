package forestry.fabric.test;

import forestry.Forestry;
import forestry.core.features.CoreTerrain;
import forestry.core.platform.compat.patchouli.processor.CarpenterProcessor;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import vazkii.patchouli.api.IVariable;
import vazkii.patchouli.api.IVariableProvider;
import vazkii.patchouli.api.PatchouliAPI;
import vazkii.patchouli.client.book.gui.GuiBookEntry;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3BogEarthClientTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			craftWithMud(context, world);
			if (FabricLoader.getInstance().isModLoaded("jei")) {
				context.waitFor(client -> F1JeiProbe.isReady());
				context.runOnClient(client -> F1JeiProbe.verifyBogEarthLayouts());
				context.waitTicks(8);
				context.takeScreenshot("jei-bog-earth-carpenter");
				context.setScreen(() -> null);
			}
			if (FabricLoader.getInstance().isModLoaded("patchouli")) {
				Manual.verify(context);
			}
		}
		Forestry.LOGGER.info("FORESTRY_BOG_EARTH_CLIENT_PASSED");
	}

	private static void craftWithMud(ClientGameTestContext context, TestSingleplayerContext world) {
		var pos = new BlockPos(0, 100, 3);
		var server = world.getServer();
		server.runCommand("gamemode survival @a");
		server.runCommand("fill -4 99 -4 4 99 4 minecraft:stone");
		server.runCommand("fill -4 100 -4 4 103 4 minecraft:air");
		server.runCommand("tp @p 0.5 100 0.5 0 15");
		server.runOnServer(mc -> {
			var inventory = mc.getPlayerList().getPlayers().getFirst().getInventory();
			inventory.clearContent();
			for (int i = 0; i < 9; i++) {
				inventory.setItem(9 + i, new ItemStack(i == 4 ? Items.WATER_BUCKET : i % 2 == 0 ? Items.DIRT : Items.MUD));
			}
			mc.overworld().setBlockAndUpdate(pos, Blocks.CRAFTING_TABLE.defaultBlockState());
		});
		world.getConnection().waitForChunksRender();
		context.waitFor(client -> client.level.getBlockState(pos).is(Blocks.CRAFTING_TABLE) && client.gui.screen() == null);
		context.getInput().lookAt(pos);
		context.waitTick();
		context.getInput().pressKey(options -> options.keyUse);
		context.waitFor(client -> client.player.containerMenu instanceof CraftingMenu menu && menu.getSlot(14).getItem().is(Items.WATER_BUCKET));
		context.runOnClient(client -> {
			var menu = (CraftingMenu) client.player.containerMenu;
			for (int i = 0; i < 9; i++) {
				client.gameMode.handleContainerInput(menu.containerId, 10 + i, 0, ContainerInput.PICKUP, client.player);
				client.gameMode.handleContainerInput(menu.containerId, menu.getInputGridSlots().get(i).index, 0, ContainerInput.PICKUP, client.player);
			}
		});
		var expected = new ItemStack(CoreTerrain.BOG_EARTH.item(), 9);
		context.waitFor(client -> ItemStack.matches(client.player.containerMenu.getSlot(CraftingMenu.RESULT_SLOT).getItem(), expected), 80);
		context.takeScreenshot("bog-earth-mud-bucket");
		context.runOnClient(client -> client.gameMode.handleContainerInput(client.player.containerMenu.containerId,
			CraftingMenu.RESULT_SLOT, 0, ContainerInput.PICKUP, client.player));
		server.waitFor(mc -> mc.getPlayerList().getPlayers().getFirst().containerMenu instanceof CraftingMenu menu
			&& hasResult(menu, expected), 80);
		context.waitFor(client -> client.player.containerMenu instanceof CraftingMenu menu && hasResult(menu, expected), 80);
		context.takeScreenshot("bog-earth-returned-bucket");
		context.runOnClient(client -> client.player.closeContainer());
		context.waitFor(client -> client.gui.screen() == null);
	}

	private static boolean hasResult(CraftingMenu menu, ItemStack expected) {
		return ItemStack.matches(menu.getCarried(), expected) && menu.getInputGridSlots().get(4).getItem().is(Items.BUCKET)
			&& menu.getInputGridSlots().stream().filter(slot -> slot.hasItem()).count() == 1;
	}

	private static final class Manual {
		static void verify(ClientGameTestContext context) {
			for (String entry : List.of("bog_earth", "humus")) {
				var key = id("core/" + entry);
				context.runOnClient(client -> PatchouliAPI.get().openBookEntry(id("foresters_manual"), key, 0));
				context.waitFor(client -> client.gui.screen() instanceof GuiBookEntry page && page.getEntry().getId().equals(key), 80);
				context.waitTicks(4);
				context.takeScreenshot("manual-" + entry);
			}
			context.runOnClient(client -> checkProcessor(client.level));
			context.setScreen(() -> null);
			Forestry.LOGGER.info("FORESTRY_BOG_EARTH_MANUAL_PASSED");
		}

		private static void checkProcessor(Level level) {
			var processor = new CarpenterProcessor();
			for (String recipe : List.of("", "forestry:carpenter/bog_earth", "forestry:carpenter/bog_earth_mud")) {
				processor.setup(level, new Variables(recipe));
				boolean mud = recipe.endsWith("_mud");
				var result = processor.process(level, "output").as(ItemStack.class);
				require(ItemStack.matches(result, new ItemStack(CoreTerrain.BOG_EARTH.item(), mud ? 16 : 12)), "Wrong manual output for " + recipe);
				var alternatives = processor.process(level, "ingredient2").as(ItemStack[].class);
				require(java.util.Arrays.stream(alternatives).anyMatch(stack -> stack.is(mud ? Items.MUD : Items.SAND)), "Wrong manual ingredient for " + recipe);
				require(processor.process(level, "fluidAmount").asNumber().intValue() == 1000, "Wrong manual water cost");
			}
			for (String invalid : List.of("invalid id", "forestry:missing", "forestry:moistener/mud", "forestry:carpenter/humus")) {
				processor.setup(level, new Variables(invalid));
				require(processor.process(level, "output").as(ItemStack.class).is(CoreTerrain.BOG_EARTH.item())
					&& processor.process(level, "ingredient2").unwrap().isJsonNull() && processor.process(level, "fluid").unwrap().isJsonNull(),
					"Manual used unrelated ingredients for " + invalid);
			}
		}

		private record Variables(String recipe) implements IVariableProvider {
			@Override
			public IVariable get(String name, HolderLookup.Provider registries) {
				return switch (name) {
					case "item" -> IVariable.from(CoreTerrain.BOG_EARTH.stack(), registries);
					case "recipe" -> IVariable.wrap(recipe, registries);
					default -> IVariable.empty();
				};
			}

			@Override
			public boolean has(String name) {
				return name.equals("item") || (name.equals("recipe") && !recipe.isEmpty());
			}
		}
	}
}
