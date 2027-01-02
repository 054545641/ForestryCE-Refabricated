package forestry.fabric.multiplayer;

import forestry.apiculture.bees.BeeHousingMenu;
import forestry.core.content.machines.gui.ContainerSmelter;
import forestry.core.content.machines.gui.GuiSmelter;
import forestry.core.content.worktable.screens.WorktableMenu;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.io.File;
import java.util.concurrent.atomic.AtomicInteger;

public final class MultiplayerClient extends MultiplayerProbe implements ClientModInitializer {
	Minecraft client;
	private GuiSmelter parent;

	@Override
	public void onInitializeClient() {
		checkEnvironment();
		check(ROLES.contains(ROLE), "Unknown client " + ROLE);
		awaitConnection();
		if (REJOIN) {
			await("receive manual before setup", () -> client.player.getInventory().countItem(item("foresters_manual")) > 0);
			act("check manual", () -> verifyManual(client.player, 1));
		}
		signal("joined");
		if (FEATURES) {
			features();
		} else {
			stations();
		}
		awaitServer("finished");
		delay(10);
		if (REJOIN) act("no manual after reconnect", () -> verifyManual(client.player, 0));
		if (!FEATURES) act("local inventory", () -> verifyInventory(ROLE, client.player));
		delay(ROLES.indexOf(ROLE) * 10 + 1);
		disconnect();
		signal("pass");
		act("quit", () -> client.stop());
		ClientTickEvents.END_CLIENT_TICK.register(current -> {
			client = current;
			tick();
		});
	}

	private void stations() {
		awaitServer("start");
		open(SMELTER, ContainerSmelter.class);
		smelterStep(0);
		smelterStep(20);
		if (REJOIN) reconnect();
		smelterStep(39);
		smelterStep(40);
		race(Race.BRONZE, 1);
		awaitServer("close-" + Race.BRONZE.key);
		closeMenu();

		awaitServer("worktable");
		open(WORKTABLE, WorktableMenu.class);
		for (int round = 1; round <= ROUNDS; round++) {
			String key = Race.TORCHES.key(round);
			await("torch recipe " + key, () -> worktable(menu(), true));
			if (round == 1) screenshot("torch-preview");
			signal("ready-" + key);
			race(Race.TORCHES, round);
		}
		awaitServer("close-" + Race.TORCHES.key);
		closeMenu();

		apiary();
		craft();
	}

	private void features() {
		awaitServer("models-start");
		ModelClient.queue(this);
		WorldClient.queue(this);
		awaitServer("analyzers");
		AnalyzerClient.analyze(this, false);
		signal("analyzed");
		if (ROLE.equals("B")) {
			// Disconnect without first closing the menu or extracting the specimen.
			rejoin();
		} else {
			awaitServer("offline");
			act("peer offline", () -> check(AnalyzerChecks.matches(ROLE, client.player), "Lost A's menu while B was offline"));
			signal("still-open");
			awaitServer("returned");
			act("peer back", () -> check(AnalyzerChecks.matches(ROLE, client.player), "Changed A's menu after B returned"));
			closeMenu();
		}
		awaitServer("reopen");
		await("saved handheld", () -> AnalyzerChecks.saved(ROLE, client.player));
		AnalyzerClient.analyze(this, true);
		signal("reopened");
		awaitServer("close-analyzers");
		closeMenu();
		await("final handheld", () -> AnalyzerChecks.saved(ROLE, client.player));
		signal("saved");
	}

	@Override
	String describe() {
		return "screen=" + client.gui.screen() + " " + state(client.player);
	}

	private void awaitConnection() {
		await("join with all players", () -> client.level != null && client.player != null && client.getConnection() != null
			&& client.gui.screen() == null && client.gui.overlay() == null
			&& client.getConnection().getOnlinePlayers().size() == ROLES.size());
		act("verify remote", () -> {
			var connection = client.getConnection().getConnection();
			check(client.getSingleplayerServer() == null && !connection.isMemoryConnection(), "Expected a remote connection");
			check(client.getLanguageManager().getSelected().equals("zh_cn"), "Expected Simplified Chinese");
			check(client.player.getGameProfile().name().equals(username(ROLE)), "Unexpected player name");
			log("CONNECTED remote=" + connection.getRemoteAddress() + " online=" + ROLES.size()
				+ " uuid=" + client.player.getUUID() + " jei=" + ROLE.equals("A"));
		});
	}

	private void disconnect() {
		act("disconnect", () -> {
			client.level.disconnect(Component.literal("Multiplayer test"));
			client.disconnectWithSavingScreen();
		});
		await("disconnected", () -> client.level == null && client.getConnection() == null);
	}

	private void reconnect() {
		if (ROLE.equals("B")) {
			rejoin();
			open(SMELTER, ContainerSmelter.class);
		}
		await("resync after rejoin", () -> smelter(menu(), 30));
		screenshot("rejoin-30");
		signal("step30");
	}

	private void rejoin() {
		awaitServer("leave");
		disconnect();
		act("return to title", () -> client.gui.setScreen(new TitleScreen()));
		awaitServer("reconnect");
		act("rejoin", () -> {
			String host = "127.0.0.1:" + Integer.getInteger("mp.port");
			ConnectScreen.startConnecting(client.gui.screen(), client, ServerAddress.parseString(host),
				new ServerData("localhost", host, ServerData.Type.OTHER), false, null);
		});
		awaitConnection();
	}

	AbstractContainerMenu menu() {
		return client.player.containerMenu;
	}

	private void open(BlockPos pos, Class<? extends AbstractContainerMenu> type) {
		await("reach " + pos, () -> client.gui.screen() == null && !client.level.getBlockState(pos).isAir()
			&& client.player.distanceToSqr(Vec3.atCenterOf(pos)) < 25);
		act("use " + pos, () -> {
			check(client.player.getMainHandItem().isEmpty() && client.player.getOffhandItem().isEmpty(), "Expected empty hands " + describe());
			client.gameMode.useItemOn(client.player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(pos), Direction.NORTH, pos, false));
		});
		await("open " + type.getSimpleName(), () -> client.gui.screen() != null && type.isInstance(menu()));
	}

	void closeMenu() {
		act("close", () -> client.player.closeContainer());
		await("closed", () -> client.gui.screen() == null && menu() == client.player.inventoryMenu);
	}

	void screenshot(String name) {
		// several catch-up ticks can run before the first frame of a newly opened menu
		var frames = new AtomicInteger();
		act("observe " + name, () -> ScreenEvents.afterExtract(client.gui.screen()).register(
			(screen, graphics, x, y, partialTick) -> frames.incrementAndGet()));
		await("render " + name, () -> frames.get() >= 3);
		act("snapshot " + name, () -> {
			log("STATE " + name + " " + describe());
			Screenshot.grab(client.gameDirectory, name + ".png", client.gameRenderer.mainRenderTarget(), 1, msg -> log(msg.getString()));
		});
		await("saved " + name, () -> new File(client.gameDirectory, "screenshots/" + name + ".png").isFile());
	}

	void click(int slot) {
		client.gameMode.handleContainerInput(menu().containerId, slot, 0, ContainerInput.PICKUP, client.player);
	}

	private void race(Race race, int round) {
		String key = race.key(round);
		awaitServer("go-" + key);
		await("race " + key, () -> {
			long now = System.currentTimeMillis();
			long start = Long.parseLong(read("S-go-" + key));
			if (now < start + (REJOIN && ROLE.equals("B") ? DELAY_MS / 2 : 0)) return false;
			check(menu().getSlot(race.output).hasItem() && menu().getCarried().isEmpty(), "Output already taken " + describe());
			click(race.output);
			client.player.getInventory().setSelectedSlot(race.hotbar(round));
			publish(ROLE + "-sent-" + key, Long.toString(now));
			return true;
		});
		awaitServer("won-" + key);
		await("corrected " + key, () -> exact(menu().getCarried(), race.product(), read("S-won-" + key).equals(ROLE) ? 4 : 0)
			&& race.depleted(menu()));
		screenshot("race-" + key);
		act("store " + key, () -> {
			if (!menu().getCarried().isEmpty()) click(race.destination);
		});
		await("stored " + key, () -> menu().getCarried().isEmpty()
			&& client.player.getInventory().countItem(race.product()) == race.expected(ROLE, round));
		signal("stored-" + key);
	}

	private void smelterStep(int step) {
		awaitServer("step" + step);
		await("smelter " + step, () -> client.gui.screen() instanceof GuiSmelter && smelter(menu(), step));
		screenshot("smelter-" + step);
		if (step == 0 && ROLE.equals("A")) checkJei();
		if (step == 20 && ROLE.equals("B") && !REJOIN && ROLES.size() == 2) {
			closeMenu();
			await("close round trip", () -> client.gui.screen() == null);
			open(SMELTER, ContainerSmelter.class);
			await("late menu sync", () -> smelter(menu(), 20));
			screenshot("reopen-20");
		}
		act("stable " + step, () -> check(smelter(menu(), step), "Smelter changed " + describe()));
		signal("step" + step);
	}

	private void checkJei() {
		await("JEI ready", JeiCheck::ready);
		act("remember smelter", () -> parent = (GuiSmelter) client.gui.screen());
		for (int x : new int[]{80, 115, 95}) {
			act("open JEI " + x, () -> JeiCheck.open(client, parent, x));
			await("draw recipes", () -> JeiCheck.shown(client, parent));
			screenshot("jei-" + x);
			act("back", () -> JeiCheck.back(client));
		}
	}

	private void apiary() {
		awaitServer("apiary");
		open(APIARY, BeeHousingMenu.class);
		awaitServer("install");
		if (ROLE.equals("A") || ROLE.equals("B")) {
			boolean top = ROLE.equals("A");
			await("frame in inventory", () -> client.player.getInventory().getItem(FRAME_INVENTORY_SLOT)
				.is(item(top ? "impregnated_frame" : "proven_frame")));
			act("insert frame", () -> {
				click(menu().findSlot(client.player.getInventory(), FRAME_INVENTORY_SLOT).orElseThrow());
				click(top ? FIRST_FRAME : FIRST_FRAME + 1);
			});
		}
		await("shared frames", () -> frames(menu()));
		screenshot("frames");
		signal("frames");
		awaitServer("close-hive");
		closeMenu();
	}

	private void craft() {
		awaitServer("craft");
		open(CRAFTING_TABLE, CraftingMenu.class);
		awaitServer("fill");
		if (crafts(ROLE)) {
			await("water bucket", () -> client.player.getInventory().getItem(MATERIALS + 4).is(Items.WATER_BUCKET));
			for (int i = 0; i < 9; i++) {
				int index = i;
				act("grid " + index, () -> {
					click(menu().findSlot(client.player.getInventory(), MATERIALS + index).orElseThrow());
					click(((CraftingMenu) menu()).getInputGridSlots().get(index).index);
				});
			}
		}
		awaitServer("preview");
		await("isolated preview", () -> grid(menu(), ROLE, false));
		screenshot("craft-preview");
		signal("preview");
		awaitServer("take");
		if (crafts(ROLE)) act("take earth", () -> click(CraftingMenu.RESULT_SLOT));
		await("isolated result", () -> grid(menu(), ROLE, true));
		signal("bog-ready");
		awaitServer("bog");
		screenshot("crafted");
		signal("bog");
		awaitServer("close-grid");
		if (crafts(ROLE)) {
			act("store earth", () -> click(menu().findSlot(client.player.getInventory(), MATERIALS).orElseThrow()));
		}
		closeMenu();
	}
}
