package forestry.fabric.multiplayer;

import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.core.platform.util.SpeciesUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static forestry.fabric.multiplayer.MultiplayerProbe.*;

/** Dedicated-server side of the release feature scenario. Both clients use ordinary game packets. */
final class FeatureServer {
	private final Map<String, ItemStack> originals = new HashMap<>();
	private UUID beta;
	private int alphaMenu;

	static void queue(MultiplayerServer probe) {
		probe.act("prepare model samples", () -> {
			probe.preparePlatform();
			for (String role : ROLES) {
				var player = probe.player(role);
				for (var stage : BeeLifeStage.values()) {
					player.getInventory().setItem(9 + stage.ordinal(), SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST).createStack(stage));
					player.getInventory().setItem(18 + stage.ordinal(), SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.VANILLA).createStack(stage));
				}
				player.inventoryMenu.broadcastChanges();
			}
		});
		probe.signal("models-start");
		probe.awaitClients("models-builtin");
		probe.awaitClients("models-override");
		probe.awaitClients("models-done");
		probe.await("both inventories closed", () -> probe.allPlayers(p -> p.containerMenu == p.inventoryMenu));
		WorldChecks.queue(probe);
		new FeatureServer().analyzers(probe);
	}

	private void analyzers(MultiplayerServer probe) {
		probe.act("equip analyzers", () -> ROLES.forEach(role -> AnalyzerChecks.equip(role, probe.player(role))));
		probe.signal("analyzers");
		probe.await("concurrent page III", () -> ROLES.stream().allMatch(role -> AnalyzerChecks.matches(role, probe.player(role))));
		// Send this after menu corrections on the same ordered connection. A file marker can overtake packets.
		probe.act("acknowledge page III", () -> ROLES.forEach(role ->
			probe.player(role).sendSystemMessage(Component.literal(AnalyzerChecks.SYNC_MARKER))));
		probe.awaitClients("analyzed");
		probe.act("save pre-disconnect state", () -> {
			beta = probe.player("B").getUUID();
			alphaMenu = probe.player("A").containerMenu.containerId;
			for (String role : ROLES) {
				var player = probe.player(role);
				var stack = player.getItemInHand(AnalyzerChecks.hand(role)).copy();
				originals.put(role, stack);
				var ops = player.registryAccess().createSerializationContext(NbtOps.INSTANCE);
				var expected = (CompoundTag) ItemStack.CODEC.encodeStart(ops, stack).getOrThrow();
				try {
					NbtIo.writeCompressed(expected, Path.of(System.getProperty("mp.dir"), "S-analyzer-" + role + ".dat"));
				} catch (IOException error) {
					throw new UncheckedIOException(error);
				}
			}
			log("CONCURRENT ANALYZERS " + probe.describe());
		});
		probe.signal("leave");
		probe.await("B offline", () -> probe.player("B") == null && probe.server.getPlayerList().getPlayers().size() == 1);
		probe.signal("offline");
		probe.await("A observed disconnect", () -> exists("A-still-open"));
		probe.act("check A during disconnect", () -> checkAlpha(probe.player("A")));
		probe.signal("reconnect");
		probe.await("B rejoined", () -> probe.player("B") != null && probe.player("B").getUUID().equals(beta));
		probe.act("check A after reconnect", () -> checkAlpha(probe.player("A")));
		probe.signal("returned");
		probe.await("both closed", () -> probe.allPlayers(p -> p.containerMenu == p.inventoryMenu));
		probe.act("check both restored", () -> verify(probe, false));
		probe.signal("reopen");
		probe.awaitClients("reopened");
		probe.act("unchanged on reopen", () -> verify(probe, true));
		probe.signal("close-analyzers");
		probe.awaitClients("saved");
		probe.await("closed before logout", () -> probe.allPlayers(p -> p.containerMenu == p.inventoryMenu));
		probe.act("verify final analyzers", () -> verify(probe, false));
	}

	private void checkAlpha(ServerPlayer player) {
		check(player.containerMenu.containerId == alphaMenu && AnalyzerChecks.matches("A", player)
			&& ItemStack.matches(originals.get("A"), player.getMainHandItem()), "A's analyzer changed during B's reconnect");
	}

	private void verify(MultiplayerServer probe, boolean open) {
		for (String role : ROLES) {
			var player = probe.player(role);
			check((open ? AnalyzerChecks.matches(role, player) : AnalyzerChecks.saved(role, player))
				&& ItemStack.matches(originals.get(role), player.getItemInHand(AnalyzerChecks.hand(role))),
				"Rejoined with altered analyzer " + role + " " + probe.describe());
		}
		log("ANALYZERS VERIFIED rejoined=" + beta + " open=" + open);
	}
}
