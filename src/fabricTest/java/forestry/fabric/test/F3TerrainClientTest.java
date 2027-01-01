package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.arboriculture.ForestryTreeSpecies;
import forestry.arboriculture.commands.TreeGenHelper;
import forestry.arboriculture.features.ArboricultureBlocks;
import forestry.arboriculture.wood.ForestryWoodType;
import forestry.arboriculture.worldgen.ForestryTreeFeature;
import forestry.arboriculture.worldgen.TreeBlockTypeLog;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3TerrainClientTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			var server = world.getServer();
			server.runCommand("gamemode survival @a");
			server.runCommand("fill -15 159 -8 15 159 27 minecraft:grass_block");
			growTrees(context, world);
		}
		Forestry.LOGGER.info("FORESTRY_TERRAIN_CLIENT_PASSED");
	}

	private static void growTrees(ClientGameTestContext context, TestSingleplayerContext world) {
		var server = world.getServer();
		var padauk = new BlockPos(-8, 160, 23);
		var kauri = new BlockPos(7, 160, 23);
		server.runCommand("tp @p 0.5 160 -6.5 0 -20");
		world.getConnection().waitForChunksRender();
		server.runOnServer(mc -> {
			var level = mc.overworld();
			for (var id : List.of(ForestryTreeSpecies.PADAUK, ForestryTreeSpecies.KAURI)) {
				var tree = SpeciesUtil.getTreeSpecies(id);
				var genome = tree.getDefaultGenome();
				int width = tree.getGirth(genome);
				var pos = new BlockPos(id.equals(ForestryTreeSpecies.PADAUK) ? -8 : 7, 160, -16);
				for (var p : BlockPos.betweenClosed(pos.offset(-1, 0, -1), pos.offset(width, 42, width))) {
					int x = p.getX() - pos.getX(), z = p.getZ() - pos.getZ();
					if (x == -1 || x == width || z == -1 || z == width) level.setBlock(p, Blocks.STONE.defaultBlockState(), 2);
				}
				var feature = (ForestryTreeFeature) tree.getGenerator().getTreeFeature(tree);
				var random = RandomSource.create(42);
				feature.preGenerate(genome, level, random, pos);
				var ends = new ArrayList<BlockPos>() {
					int attempts;
					@Override public boolean addAll(Collection<? extends BlockPos> batch) {
						require(++attempts <= 25 * width, "Unbounded branch retries for " + id);
						return super.addAll(batch);
					}
				};
				feature.generateTrunk(level, new ArrayList<>(), ends, random, new TreeBlockTypeLog(tree, genome), pos);
				require(ends.attempts == 25 * width, "Blocked tree did not exercise the branch limit for " + id);
				var open = id.equals(ForestryTreeSpecies.PADAUK) ? padauk : kauri;
				require(TreeGenHelper.generateTree(tree, genome, level, RandomSource.create(42), open), "Open tree failed " + id);
				Forestry.LOGGER.info("FORESTRY_TERRAIN_TREE species={} blockedAttempts={} open={}", id, ends.attempts, open);
			}
		});
		context.waitFor(client -> client.level.getBlockState(padauk).is(ArboricultureBlocks.LOGS.get(ForestryWoodType.PADAUK).block())
			&& client.level.getBlockState(kauri).is(ArboricultureBlocks.LOGS.get(ForestryWoodType.KAURI).block()));
		context.getInput().lookAt(new BlockPos(0, 173, 23));
		// Let the new trunk and crown sections finish rebuilding before capturing the view.
		context.waitTicks(30);
		world.getConnection().waitForChunksRender();
		context.takeScreenshot("terrain-padauk-kauri");
	}
}
