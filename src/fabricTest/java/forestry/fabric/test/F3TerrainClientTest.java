package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.arboriculture.ForestryTreeSpecies;
import forestry.arboriculture.commands.TreeGenHelper;
import forestry.arboriculture.features.ArboricultureBlocks;
import forestry.arboriculture.leaves.ForestryLeafType;
import forestry.arboriculture.wood.ForestryWoodType;
import forestry.arboriculture.worldgen.ForestryTreeFeature;
import forestry.arboriculture.worldgen.TreeBlockTypeLog;
import forestry.core.content.soil.BlockBogEarth;
import forestry.core.features.CoreTerrain;
import forestry.core.platform.config.ForestryConfig;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.BlockHitResult;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3TerrainClientTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		TestWorldSave save;
		try (var world = context.worldBuilder().create()) {
			save = world.getWorldSave();
			var server = world.getServer();
			server.runCommand("gamemode survival @a");
			server.runCommand("fill -15 159 -8 15 159 27 minecraft:grass_block");
			// Catch the drops in a recess so the player can collect them regardless of their initial velocity.
			server.runCommand("fill -1 160 1 1 160 3 minecraft:stone");
			server.runCommand("tp @p 0.5 161 1.5 0 45");
			server.runOnServer(mc -> {
				// Only the deliberate random ticks below should mature the soil or grow the kelp.
				mc.overworld().getGameRules().set(GameRules.RANDOM_TICK_SPEED, 0, mc);
				var inventory = mc.getPlayerList().getPlayers().getFirst().getInventory();
				inventory.clearContent();
				var hoe = new ItemStack(Items.DIAMOND_HOE);
				hoe.enchant(mc.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SILK_TOUCH), 1);
				inventory.setItem(inventory.getSelectedSlot(), hoe);
			});
			world.getConnection().waitForChunksRender();
			context.waitFor(client -> client.gui.screen() == null && client.player.getMainHandItem().isEnchanted());
			harvest(context, world, false);
			harvest(context, world, true);
			matureSoil(context, world);
			growTrees(context, world);
		}
		checkMaturationConfig(context, save);
		Forestry.LOGGER.info("FORESTRY_TERRAIN_CLIENT_PASSED");
	}

	private static void checkMaturationConfig(ClientGameTestContext context, TestWorldSave save) {
		var file = save.getSaveDirectory().resolve("serverconfig/forestry-server.json");
		try {
			var json = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
			json.addProperty("bog_earth_maturation_chance", 1);
			Files.writeString(file, json.toString());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		try (var world = save.open()) {
			var server = world.getServer();
			var wet = new BlockPos(-2, 159, 12);
			var dry = new BlockPos(2, 159, 12);
			server.runCommand("tp @p 0.5 160 9.5 0 35");
			world.getConnection().waitForChunksRender();
			server.runOnServer(mc -> {
				require(ForestryConfig.SERVER.bogEarthMaturationChance.get() == 1, "World restart ignored the maturation setting");
				var level = mc.overworld();
				level.getGameRules().set(GameRules.RANDOM_TICK_SPEED, 0, mc);
				level.setBlockAndUpdate(wet, CoreTerrain.BOG_EARTH.defaultState());
				level.setBlockAndUpdate(dry, CoreTerrain.BOG_EARTH.defaultState());
				level.setBlockAndUpdate(wet.south().below(), Blocks.STONE.defaultBlockState());
				level.setBlockAndUpdate(wet.south(), Blocks.WATER.defaultBlockState());
			});
			context.waitFor(client -> client.level.getBlockState(wet).is(CoreTerrain.BOG_EARTH.block())
				&& client.level.getBlockState(dry).is(CoreTerrain.BOG_EARTH.block()));
			for (int tick = 1; tick <= 3; tick++) {
				var expected = tick == 3 ? CoreTerrain.PEAT.defaultState() : CoreTerrain.BOG_EARTH.defaultState().setValue(BlockBogEarth.MATURITY, tick);
				server.runOnServer(mc -> {
					var level = mc.overworld();
					for (var pos : List.of(wet, dry)) level.getBlockState(pos).randomTick(level, pos, RandomSource.create(42));
					require(level.getBlockState(wet) == expected && level.getBlockState(dry) == CoreTerrain.BOG_EARTH.defaultState(),
						"Every moist tick must advance exactly once while dry Bog Earth stays unchanged");
				});
				context.waitFor(client -> client.level.getBlockState(wet) == expected
					&& client.level.getBlockState(dry) == CoreTerrain.BOG_EARTH.defaultState());
			}
			context.waitTicks(5);
			context.takeScreenshot("terrain-configured-peat-and-dry-bog");
			Forestry.LOGGER.info("FORESTRY_BOG_EARTH_CONFIG_PASSED denominator=1 wet=peat dry=0 ticks=3");
		}
	}

	private static void harvest(ClientGameTestContext context, TestSingleplayerContext world, boolean fruit) {
		var server = world.getServer();
		var type = ForestryLeafType.OAK;
		var leaves = fruit ? ArboricultureBlocks.LEAVES_DEFAULT_FRUIT.get(type).block() : ArboricultureBlocks.LEAVES_DEFAULT.get(type).block();
		var decorative = ArboricultureBlocks.LEAVES_DECORATIVE.get(type).item();
		var pos = new BlockPos(0, 160, 2);
		int count = fruit ? 2 : 1;
		if (fruit) server.runCommand("tp @p 0.5 161 1.5 0 45");
		server.runOnServer(mc -> mc.overworld().setBlockAndUpdate(pos, leaves.defaultBlockState().setValue(LeavesBlock.PERSISTENT, true)));
		context.waitFor(client -> client.level.getBlockState(pos).is(leaves) && client.player.blockPosition().equals(pos.north().above()));
		context.getInput().lookAt(pos);
		context.waitFor(client -> client.hitResult instanceof BlockHitResult hit && hit.getBlockPos().equals(pos));
		context.takeScreenshot(fruit ? "terrain-fruit-oak" : "terrain-plain-oak");
		context.getInput().holdKey(options -> options.keyAttack);
		try {
			context.waitFor(client -> client.level.isEmptyBlock(pos), 60);
		} finally {
			context.getInput().releaseKey(options -> options.keyAttack);
		}
		server.waitFor(mc -> mc.overworld().isEmptyBlock(pos), 60);
		server.runCommand("tp @p 0.5 160 2.5 0 10");
		server.waitFor(mc -> {
			var inventory = mc.getPlayerList().getPlayers().getFirst().getInventory();
			return inventory.countItem(decorative) == count && (!fruit || inventory.countItem(Items.APPLE) == 1);
		}, 100);
		context.waitFor(client -> client.player.getInventory().countItem(decorative) == count
			&& (!fruit || client.player.getInventory().countItem(Items.APPLE) == 1), 100);
		Forestry.LOGGER.info("FORESTRY_TERRAIN_SILK_TOUCH leaves={} decorative={} apples={}", leaves, count, fruit ? 1 : 0);
	}

	private static void matureSoil(ClientGameTestContext context, TestSingleplayerContext world) {
		var server = world.getServer();
		var left = new BlockPos(-2, 159, 5);
		var right = new BlockPos(2, 159, 5);
		server.runCommand("tp @p 0.5 161 3.5 0 45");
		server.runOnServer(mc -> {
			var level = mc.overworld();
			for (var pos : List.of(left, right)) {
				level.setBlockAndUpdate(pos, CoreTerrain.BOG_EARTH.defaultState());
				level.setBlockAndUpdate(pos.south().below(), Blocks.DIRT.defaultBlockState());
				level.setBlockAndUpdate(pos.south(), (pos.equals(left) ? Blocks.SEAGRASS : Blocks.KELP).defaultBlockState());
			}
		});
		context.waitFor(client -> client.level.getBlockState(left).is(CoreTerrain.BOG_EARTH.block())
			&& client.level.getBlockState(right).is(CoreTerrain.BOG_EARTH.block())
			&& client.level.getBlockState(left.south()).is(Blocks.SEAGRASS) && client.level.getBlockState(right.south()).is(Blocks.KELP));
		context.getInput().lookAt(new BlockPos(0, 159, 5));
		context.waitTicks(5);
		context.takeScreenshot("terrain-bog-earth");
		server.runOnServer(mc -> {
			var level = mc.overworld();
			for (var pos : List.of(left, right)) {
				var random = RandomSource.create(42);
				int ticks = 0;
				while (ticks < 1024 && level.getBlockState(pos).is(CoreTerrain.BOG_EARTH.block())) {
					level.getBlockState(pos).randomTick(level, pos, random);
					ticks++;
				}
				require(level.getBlockState(pos).is(CoreTerrain.PEAT.block()), "Bog Earth failed to mature at " + pos);
				Forestry.LOGGER.info("FORESTRY_TERRAIN_PEAT source={} ticks={}", level.getBlockState(pos.south()), ticks);
			}
		});
		context.waitFor(client -> client.level.getBlockState(left).is(CoreTerrain.PEAT.block())
			&& client.level.getBlockState(right).is(CoreTerrain.PEAT.block()));
		context.waitTicks(5);
		context.takeScreenshot("terrain-peat");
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
