package forestry.fabric.multiplayer;

import forestry.core.content.backpacks.features.BackpackItems;
import forestry.core.content.backpacks.gui.ContainerBackpack;
import forestry.core.content.soil.BlockBogEarth;
import forestry.core.features.CoreTerrain;
import forestry.core.platform.config.ForestryConfig;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.PackType;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static forestry.fabric.multiplayer.MultiplayerProbe.*;

final class WorldChecks {
	private static final BlockPos WET = new BlockPos(-1, 99, 3);
	private static final BlockPos DRY = new BlockPos(2, 99, 3);
	static final String PACK = "backpack_test";
	private CompletableFuture<Void> reload;

	enum Phase {
		BUILTIN("backpack-builtin"), BROKEN("backpack-tags-error"), REPAIRED("backpack-tags-repaired");

		final String key;

		Phase(String key) {
			this.key = key;
		}
	}

	static void queue(MultiplayerServer probe) {
		var test = new WorldChecks();
		probe.act("prepare wet and dry Bog Earth", () -> {
			check(ForestryConfig.SERVER.bogEarthMaturationChance.get() == 1, "Ignored server world configuration");
			var level = probe.server.overworld();
			level.getGameRules().set(GameRules.RANDOM_TICK_SPEED, 0, probe.server);
			level.setBlockAndUpdate(WET, CoreTerrain.BOG_EARTH.defaultState());
			level.setBlockAndUpdate(DRY, CoreTerrain.BOG_EARTH.defaultState());
			level.setBlockAndUpdate(WET.south().below(), Blocks.STONE.defaultBlockState());
			level.setBlockAndUpdate(WET.south(), Blocks.WATER.defaultBlockState());
		});
		// Do not advance until both remote worlds have received the exact preceding stage.
		for (int stage = 0; stage <= 3; stage++) {
			int expected = stage;
			probe.act("Bog Earth stage " + stage, () -> {
				var level = probe.server.overworld();
				if (expected > 0) {
					for (var pos : List.of(WET, DRY)) level.getBlockState(pos).randomTick(level, pos, RandomSource.create(42));
				}
				check(matches(level, expected), "Unexpected Bog Earth stage " + expected);
			});
			probe.signal("soil-" + stage);
			probe.awaitClients("soil-" + stage);
		}
		probe.act("equip miner backpacks", () -> {
			log("SOIL denominator=1 stages=0,1,2,peat dry=0");
			for (String role : ROLES) {
				var player = probe.player(role);
				player.getInventory().clearContent();
				player.setItemInHand(InteractionHand.MAIN_HAND, BackpackItems.MINER_BACKPACK.stack());
				player.getInventory().setItem(9, new ItemStack(Items.DIAMOND, diamonds(role)));
				player.inventoryMenu.broadcastChanges();
			}
		});
		for (var phase : Phase.values()) {
			if (phase != Phase.BUILTIN) {
				probe.act("reload " + phase.key, () -> test.reload = reloadPack(probe.server, phase == Phase.BROKEN));
				probe.await("tags ready " + phase.key, () -> test.reload.isDone());
				probe.act("check reload " + phase.key, () -> test.reload.join());
			}
			probe.signal(phase.key);
			probe.awaitClients("checked-" + phase.key);
			probe.await("server " + phase.key, () -> ROLES.stream().allMatch(role -> {
				var player = probe.player(role);
				return player != null && player.containerMenu instanceof ContainerBackpack menu && contents(menu, role, phase);
			}));
			probe.act("verify " + phase.key, () -> log("FILTER " + phase.key + " " + probe.describe()));
			probe.signal("close-" + phase.key);
			probe.await("closed " + phase.key, () -> probe.allPlayers(player -> player.containerMenu == player.inventoryMenu));
		}
	}

	static boolean matches(Level level, int stage) {
		var wet = stage == 3 ? CoreTerrain.PEAT.defaultState() : CoreTerrain.BOG_EARTH.defaultState().setValue(BlockBogEarth.MATURITY, stage);
		return level.getBlockState(WET) == wet && level.getBlockState(DRY) == CoreTerrain.BOG_EARTH.defaultState()
			&& level.getBlockState(WET.south()).is(Blocks.WATER);
	}

	static int diamonds(String role) {
		return ROLES.indexOf(role) + 1;
	}

	static boolean contents(ContainerBackpack menu, String role, Phase phase) {
		var slot = menu.getForestrySlot(0);
		int stored = phase == Phase.REPAIRED ? diamonds(role) : 0;
		return slot.mayPlace(new ItemStack(Items.DIAMOND)) == (phase != Phase.BROKEN)
			&& !slot.mayPlace(new ItemStack(Items.APPLE)) && menu.getCarried().isEmpty()
			&& exact(slot.getItem(), Items.DIAMOND, stored)
			&& exact(menu.getSlot(0).getItem(), Items.DIAMOND, diamonds(role) - stored);
	}

	private static CompletableFuture<Void> reloadPack(MinecraftServer server, boolean broken) {
		var root = server.getWorldPath(LevelResource.ROOT).resolve("datapacks/" + PACK);
		try {
			var tags = root.resolve("data/forestry/tags/item/backpack");
			Files.createDirectories(tags.resolve("allow"));
			Files.createDirectories(tags.resolve("reject"));
			var version = SharedConstants.getCurrentVersion().packVersion(PackType.SERVER_DATA);
			String range = "[" + version.major() + "," + version.minor() + "]";
			Files.writeString(root.resolve("pack.mcmeta"), """
				{"pack":{"description":"Backpack multiplayer regression","min_format":%s,"max_format":%s}}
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
		server.getPackRepository().reload();
		var selected = new LinkedHashSet<>(server.getPackRepository().getSelectedIds());
		selected.add("file/" + PACK);
		return server.reloadResources(selected);
	}
}
