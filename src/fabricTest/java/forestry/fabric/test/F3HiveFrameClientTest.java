package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.IForestryApi;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.apiculture.apiary.ApiaryBlockEntity;
import forestry.apiculture.apiary.ApiaryInventory;
import forestry.apiculture.bees.BeeHousingMenu;
import forestry.apiculture.bees.BeeHousingScreen;
import forestry.core.platform.gui.ContainerForestry;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3HiveFrameClientTest implements FabricClientGameTest {
	private static final int TOP = ContainerForestry.PLAYER_INV_SLOTS + 2;
	private static final int MIDDLE = TOP + 1;

	@Override
	public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			var pos = new BlockPos(0, 100, 3);
			var impregnated = BuiltInRegistries.ITEM.getValue(id("impregnated_frame"));
			var proven = BuiltInRegistries.ITEM.getValue(id("proven_frame"));
			var creative = BuiltInRegistries.ITEM.getValue(id("creative_frame"));
			var server = world.getServer();
			server.runCommand("gamemode survival @a");
			server.runCommand("fill -4 99 -4 4 99 4 minecraft:stone");
			server.runCommand("fill -4 100 -4 4 103 4 minecraft:air");
			server.runCommand("tp @p 0.5 100 0.5 0 15");
			server.runOnServer(mc -> {
				var inventory = mc.getPlayerList().getPlayers().getFirst().getInventory();
				inventory.clearContent();
				inventory.setItem(9, new ItemStack(impregnated));
				inventory.setItem(10, new ItemStack(proven));
				inventory.setItem(11, new ItemStack(creative));
				mc.overworld().setBlockAndUpdate(pos, BuiltInRegistries.BLOCK.getValue(id("apiary")).defaultBlockState());
			});
			world.getConnection().waitForChunksRender();
			context.waitFor(client -> client.level.getBlockEntity(pos) instanceof ApiaryBlockEntity && client.gui.screen() == null);
			context.getInput().lookAt(pos);
			context.waitTick();
			context.getInput().pressKey(options -> options.keyUse);
			context.waitFor(client -> client.gui.screen() instanceof BeeHousingScreen screen
				&& screen.getMenu().getSlot(2).getItem().is(creative));

			click(context, 0, TOP, 1, MIDDLE);
			verify(context, world, impregnated, proven, 0.12f, 0.4f, "impregnated-proven");
			click(context, TOP, 0, MIDDLE, TOP, 0, MIDDLE);
			verify(context, world, proven, impregnated, 0.12f, 0.4f, "proven-impregnated");
			click(context, TOP, 1, 2, TOP);
			verify(context, world, creative, impregnated, 0f, 10000f, "creative-impregnated");
			context.setScreen(() -> null);
		}
		Forestry.LOGGER.info("FORESTRY_HIVE_FRAME_CLIENT_PASSED");
	}

	private static void verify(ClientGameTestContext context, TestSingleplayerContext world, Item first, Item second,
							   float decay, float speed, String stage) {
		world.getServer().waitFor(server -> ready(server.getPlayerList().getPlayers().getFirst().containerMenu,
			first, second, decay, speed), 60);
		context.waitFor(client -> ready(client.player.containerMenu, first, second, decay, speed), 60);
		context.takeScreenshot("apiary-" + stage);
	}

	private static boolean ready(AbstractContainerMenu menu, Item first, Item second, float decay, float speed) {
		if (!(menu instanceof BeeHousingMenu housing) || !menu.getCarried().isEmpty()) return false;
		var tile = housing.getTile();
		if (!tile.getItem(ApiaryInventory.SLOT_FRAMES_1).is(first) || !tile.getItem(ApiaryInventory.SLOT_FRAMES_1 + 1).is(second)) return false;
		var modifier = IForestryApi.INSTANCE.getHiveManager().createBeeHousingModifier(tile);
		var genome = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST).getDefaultGenome();
		float actualDecay = modifier.modifyGeneticDecay(genome, 1f);
		float actualSpeed = modifier.modifyProductionSpeed(genome, 1f);
		Forestry.LOGGER.info("FORESTRY_HIVE_FRAMES first={} second={} decay={} speed={}", first, second, actualDecay, actualSpeed);
		require(Math.abs(actualDecay - decay) < 1e-6f, "Unexpected genetic decay " + actualDecay);
		require(actualSpeed == speed, "Unexpected production speed " + actualSpeed);
		return true;
	}

	private static void click(ClientGameTestContext context, int... slots) {
		for (int index : slots) {
			context.runOnClient(client -> {
				var screen = (BeeHousingScreen) client.gui.screen();
				var slot = screen.getMenu().getSlot(index);
				double x = screen.getGuiLeft() + slot.x + 8;
				double y = screen.getGuiTop() + slot.y + 8;
				screen.mouseClicked(x, y, 0);
				screen.mouseReleased(x, y, 0);
			});
			context.waitTick();
		}
	}
}
