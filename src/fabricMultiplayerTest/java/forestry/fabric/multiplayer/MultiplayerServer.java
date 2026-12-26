package forestry.fabric.multiplayer;

import forestry.apiculture.bees.BeeHousingMenu;
import forestry.core.content.machines.tiles.TileSmelter;
import forestry.core.content.worktable.features.WorktableBlocks;
import forestry.core.content.worktable.inventory.WorktableCraftingContainer;
import forestry.core.content.worktable.tiles.WorktableTile;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public final class MultiplayerServer extends MultiplayerProbe implements DedicatedServerModInitializer {
	private MinecraftServer server;
	private TileSmelter machine;
	private UUID reconnectingPlayer;

	@Override
	public void onInitializeServer() {
		checkEnvironment();
		check(ROLE.equals("S"), "Expected server role");
		awaitClients("joined");
		await("players online", () -> allPlayers(player -> true));
		act("prepare stations", this::prepare);
		delay(15);
		signal("start");

		smelterStep(0);
		smelterStep(20);
		if (REJOIN) reconnect();
		smelterStep(39);
		smelterStep(40);
		race(Race.BRONZE);

		signal("worktable");
		await("shared torch recipe", () -> allPlayers(player -> worktable(player.containerMenu, true)));
		awaitClients("table-open");
		race(Race.TORCHES);

		signal("apiary");
		await("open apiary", () -> allPlayers(player -> player.containerMenu instanceof BeeHousingMenu));
		signal("install");
		await("frame modifiers", () -> allPlayers(player -> frames(player.containerMenu)));
		awaitClients("frames");
		act("verify frames", () -> log("P1 MATCH decay=0.12 speed=0.4 " + describe()));
		closeMenus("hive");

		signal("craft");
		await("open crafting table", () -> allPlayers(player -> player.containerMenu instanceof CraftingMenu));
		signal("fill");
		await("separate previews", () -> gridsMatch(false));
		signal("preview");
		awaitClients("preview");
		signal("take");
		await("separate results", () -> gridsMatch(true));
		awaitClients("bog-ready");
		act("verify buckets", () -> log("P2 ISOLATED " + describe()));
		signal("bog");
		awaitClients("bog");
		closeMenus("grid");

		act("verify inventories", () -> ROLES.forEach(role -> verifyInventory(role, player(role))));
		signal("finished");
		awaitClients("pass");
		await("players disconnected", () -> server.getPlayerList().getPlayers().isEmpty());
		signal("pass");

		ServerTickEvents.END_SERVER_TICK.register(current -> {
			server = current;
			tick();
		});
	}

	private ServerPlayer player(String role) {
		return server.getPlayerList().getPlayerByName(username(role));
	}

	private boolean allPlayers(Predicate<ServerPlayer> condition) {
		return server.getPlayerList().getPlayers().size() == ROLES.size()
			&& ROLES.stream().allMatch(role -> player(role) != null && condition.test(player(role)));
	}

	@Override
	String describe() {
		return ROLES.stream().map(role -> state(player(role))).collect(Collectors.joining(" | "));
	}

	private void prepare() {
		var level = server.overworld();
		for (BlockPos pos : BlockPos.betweenClosed(-5, 99, -5, 5, 103, 5)) {
			level.setBlockAndUpdate(pos, (pos.getY() == 99 ? Blocks.STONE : Blocks.AIR).defaultBlockState());
		}
		level.setBlockAndUpdate(SMELTER, BuiltInRegistries.BLOCK.getValue(id("smelter")).defaultBlockState());
		level.setBlockAndUpdate(WORKTABLE, WorktableBlocks.WORKTABLE.defaultState());
		level.setBlockAndUpdate(APIARY, BuiltInRegistries.BLOCK.getValue(id("apiary")).defaultBlockState());
		level.setBlockAndUpdate(CRAFTING_TABLE, Blocks.CRAFTING_TABLE.defaultBlockState());

		machine = (TileSmelter) level.getBlockEntity(SMELTER);
		machine.setItem(0, new ItemStack(Items.COPPER_INGOT, 3));
		machine.setItem(1, new ItemStack(item("tin_ingot")));
		check(machine.hasWork() && machine.getStepsPerWorkCycle() == STEPS, "Missing bronze recipe");

		var table = (WorktableTile) level.getBlockEntity(WORKTABLE);
		table.setItem(0, new ItemStack(Items.COAL));
		table.setItem(1, new ItemStack(Items.STICK));
		var pattern = new WorktableCraftingContainer();
		pattern.setItem(0, new ItemStack(Items.COAL));
		pattern.setItem(3, new ItemStack(Items.STICK));
		table.setCurrentRecipe(pattern);

		for (int index = 0; index < ROLES.size(); index++) {
			String role = ROLES.get(index);
			var player = player(role);
			player.teleportTo(level, index % 2 == 0 ? -.35 : 1.35, 100, .5 + index / 2, Set.of(), 0f, 15f, false);
			var inventory = player.getInventory();
			inventory.clearContent();
			if (index < 2) {
				inventory.setItem(FRAME_INVENTORY_SLOT, new ItemStack(item(index == 0 ? "impregnated_frame" : "proven_frame")));
			}
			if (crafts(role)) {
				for (int i = 0; i < 9; i++) inventory.setItem(MATERIALS + i, new ItemStack(ingredient(i)));
			}
		}
		log("ONLINE " + ROLES.size() + " " + describe());
	}

	private void powerTo(int step) {
		int remaining = step - machine.getWorkCounter();
		machine.getEnergyManager().setEnergyStored(remaining * machine.getEnergyPerWorkCycle() / machine.getStepsPerWorkCycle());
	}

	private void smelterStep(int step) {
		if (step != 0) act("power to " + step, () -> powerTo(step));
		await("bronze step " + step, () -> machine.getEnergyManager().getEnergyStored() == 0
			&& allPlayers(player -> smelter(player.containerMenu, step)));
		act("verify " + step, () -> log("P3 SYNC step=" + step + " " + describe()));
		signal("step" + step);
		awaitClients("step" + step);
	}

	private void reconnect() {
		act("remember player", () -> reconnectingPlayer = player("B").getUUID());
		signal("leave");
		await("B disconnected", () -> player("B") == null && server.getPlayerList().getPlayers().size() == ROLES.size() - 1);
		act("advance during disconnect", () -> powerTo(30));
		await("step 30 during disconnect", () -> smelter(player("A").containerMenu, 30) && player("B") == null);
		act("verify while absent", () -> log("OFFLINE B step=30 " + describe()));
		signal("reconnect");
		await("B rejoined", () -> player("B") != null && player("B").getUUID().equals(reconnectingPlayer));
		await("step 30 after reconnect", () -> allPlayers(player -> smelter(player.containerMenu, 30)));
		awaitClients("step30");
		act("verify reconnect", () -> log("REJOIN step=30 " + describe()));
	}

	private void race(Race race) {
		act("schedule " + race.key, () -> publish("S-go-" + race.key, Long.toString(System.currentTimeMillis() + 1000)));
		awaitClients("sent-" + race.key);
		// the hotbar change follows the click on the same connection, even with retransmissions
		await("all inputs received", () -> allPlayers(player -> player.getInventory().getSelectedSlot() == race.destination + 1));
		act("verify " + race.key, () -> verifyRace(race));
		awaitClients("stored-" + race.key);
		await("stored " + race.key, () -> ROLES.stream().allMatch(role -> player(role).containerMenu.getCarried().isEmpty()
			&& player(role).getInventory().countItem(race.product()) == race.expected(role)));
		act("count " + race.key, () -> log("CONSERVED " + race.key + " " + describe()));
		closeMenus(race.key);
	}

	private void verifyRace(Race race) {
		var times = ROLES.stream().mapToLong(role -> Long.parseLong(read(role + "-sent-" + race.key))).summaryStatistics();
		long spread = times.getMax() - times.getMin();
		check(spread < 2L * DELAY_MS + 50, "Race outside one round trip plus a tick: " + spread + "ms");
		var winners = ROLES.stream().filter(role -> !player(role).containerMenu.getCarried().isEmpty()).toList();
		check(winners.size() == 1, "Expected one winner " + describe());
		String winner = winners.getFirst();
		check(exact(player(winner).containerMenu.getCarried(), race.product(), 4), "Incorrect output " + describe());
		check(allPlayers(player -> race.depleted(player.containerMenu) && player.getInventory().countItem(race.product()) == 0),
			"Unexpected stock " + describe());
		log(race.key + " race delta_ms=" + spread + " winner=" + winner + " " + describe());
		publish("S-won-" + race.key, winner);
	}

	private void closeMenus(String key) {
		signal("close-" + key);
		await("closed " + key, () -> allPlayers(player -> player.containerMenu == player.inventoryMenu));
	}

	private boolean gridsMatch(boolean made) {
		return ROLES.stream().allMatch(role -> grid(player(role).containerMenu, role, made));
	}
}
