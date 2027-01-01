package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.core.fluids.FluidUnits;
import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.energy.menu.CombustionEngineMenu;
import forestry.core.content.energy.screen.CombustionEngineScreen;
import forestry.core.content.energy.tiles.CombustionEngineBlockEntity;
import forestry.core.platform.fluids.ForestryFluids;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.material.Fluids;

import java.util.Comparator;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3CombustionClientTest implements FabricClientGameTest {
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
				mc.getPlayerList().getPlayers().getFirst().getInventory().clearContent();
				mc.overworld().setBlockAndUpdate(POS, BuiltInRegistries.BLOCK.getValue(id("combustion_engine")).defaultBlockState());
			});
			world.getConnection().waitForChunksRender();
			context.waitFor(client -> client.level.getBlockEntity(POS) instanceof CombustionEngineBlockEntity && client.gui.screen() == null);
			context.getInput().lookAt(POS);
			context.waitTick();
			context.getInput().pressKey(options -> options.keyUse);
			context.waitFor(client -> client.gui.screen() instanceof CombustionEngineScreen screen && screen.getMenu().getTile().getBlockPos().equals(POS));
			// The energy tab is the last right-hand tab, after the optional hints.
			context.waitFor(client -> client.gui.screen() instanceof CombustionEngineScreen screen
				&& screen.getExtraGuiAreas().stream().anyMatch(area -> area.getX() >= screen.getGuiLeft() + screen.getSizeX()));
			context.runOnClient(client -> {
				var screen = (CombustionEngineScreen) client.gui.screen();
				var tab = screen.getExtraGuiAreas().stream().filter(area -> area.getX() >= screen.getGuiLeft() + screen.getSizeX())
					.max(Comparator.comparingInt(Rect2i::getY)).orElseThrow();
				screen.mouseClicked(tab.getX() + 10, tab.getY() + 10, 0);
				screen.mouseReleased(tab.getX() + 10, tab.getY() + 10, 0);
			});

			server.runOnServer(mc -> {
				// Start just above the first cooling threshold. Let normal ticks exhaust the ice.
				F2FuelTests.heat(engine(mc), 2002);
				fill(mc, FluidVolume.milliBuckets(ForestryFluids.BIO_ETHANOL.getFluid(), 2000));
				fill(mc, FluidVolume.milliBuckets(ForestryFluids.ICE.getFluid(), 1));
				mc.overworld().setBlockAndUpdate(POS.below(), Blocks.REDSTONE_BLOCK.defaultBlockState());
			});
			server.waitFor(mc -> engine(mc).getEnergyManager().getEnergyStored() > 0 && engine(mc).getTankManager().getTank(3).isEmpty(), 240);
			var dry = checkPaused(context, world, "ice-depleted");
			float remaining = server.computeOnServer(F3CombustionClientTest::burnTime);
			require(Math.abs(15000 - remaining - dry.energy() / 40 / 1.2f) < 0.1f, "Crushed ice did not improve ethanol efficiency");

			server.runOnServer(mc -> fill(mc, FluidVolume.milliBuckets(Fluids.WATER, 500)));
			context.waitFor(client -> client.player.containerMenu instanceof CombustionEngineMenu menu
				&& menu.getTile().getCurrentOutput() == 40 && menu.getTile().getEnergyManager().getEnergyStored() > dry.energy()
				&& menu.getTile().getTankManager().getFluid(3).getFluid() == Fluids.WATER, 100);
			server.waitFor(mc -> engine(mc).getEnergyManager().getEnergyStored() >= dry.energy() + 800, 100);
			server.runOnServer(mc -> mc.overworld().setBlockAndUpdate(POS.below(), Blocks.STONE.defaultBlockState()));
			// An unpowered engine still consumes coolant until its heat reaches 20%.
			server.waitFor(mc -> engine(mc).getHeat() <= 2000, 240);
			var paused = checkPaused(context, world, "water-paused");
			require(paused.coolingCapacity() == FluidUnits.fromMilliBuckets(5000)
				&& paused.cooling().getFluid() == Fluids.WATER && !paused.cooling().isEmpty(), "Half a bucket gave incorrect cooling credit");
			long cycles = (paused.energy() - dry.energy()) / 40;
			require(cycles >= 20 && remaining - server.computeOnServer(F3CombustionClientTest::burnTime) == cycles,
				"Water retained the ice bonus or restarted the ethanol batch");
			context.getInput().pressKey(options -> options.keyInventory);
			context.waitFor(client -> client.gui.screen() == null);
		}
		Forestry.LOGGER.info("FORESTRY_COMBUSTION_CLIENT_PASSED");
	}

	private static CombustionEngineBlockEntity engine(MinecraftServer server) {
		return (CombustionEngineBlockEntity) server.overworld().getBlockEntity(POS);
	}

	private static float burnTime(MinecraftServer server) {
		return engine(server).saveCustomOnly(server.overworld().registryAccess()).getFloatOr("burnTime", 0);
	}

	private static void fill(MinecraftServer server, FluidVolume volume) {
		var storage = FluidStorage.SIDED.find(server.overworld(), POS, Direction.NORTH);
		try (var tx = Transaction.openOuter()) {
			require(storage != null && storage.insert(volume.variant(), volume.amount(), tx) == volume.amount(), "Engine rejected " + volume);
			tx.commit();
		}
	}

	private static State checkPaused(ClientGameTestContext context, TestSingleplayerContext world, String stage) {
		var expected = world.getServer().computeOnServer(mc -> {
			require(mc.getPlayerList().getPlayers().getFirst().containerMenu instanceof CombustionEngineMenu menu
				&& menu.getTile() == engine(mc), "Server lost the combustion engine menu");
			return State.read(engine(mc));
		});
		require(expected.output() == 0 && expected.energy() % 40 == 0 && expected.coolant().isEmpty()
			&& expected.fuel().equals(FluidVolume.milliBuckets(ForestryFluids.BIO_ETHANOL.getFluid(), 1000)), "Unexpected engine state " + expected);
		context.waitFor(client -> client.gui.screen() instanceof CombustionEngineScreen screen
			&& State.read(screen.getMenu().getTile()).equals(expected), 80);
		Forestry.LOGGER.info("FORESTRY_COMBUSTION_CLIENT stage={} state={}", stage, expected);
		context.takeScreenshot("combustion-" + stage);
		return expected;
	}

	private record State(long energy, int output, FluidVolume fuel, FluidVolume coolant, FluidVolume burn, FluidVolume cooling, long coolingCapacity) {
		static State read(CombustionEngineBlockEntity engine) {
			var tanks = engine.getTankManager();
			return new State(engine.getEnergyManager().getEnergyStored(), engine.getCurrentOutput(),
				tanks.getFluid(0), tanks.getFluid(1), tanks.getFluid(2), tanks.getFluid(3), tanks.getTank(3).getCapacity());
		}
	}
}
