package forestry.fabric.multiplayer;

import forestry.core.content.backpacks.BrokenTag;
import forestry.core.content.backpacks.features.BackpackItems;
import forestry.core.content.backpacks.gui.ContainerBackpack;
import forestry.core.content.backpacks.gui.GuiBackpack;
import forestry.fabric.multiplayer.WorldChecks.Phase;
import net.minecraft.client.Screenshot;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;

import java.io.File;

import static forestry.fabric.multiplayer.MultiplayerProbe.*;

final class WorldClient {
	static void queue(MultiplayerClient probe) {
		for (int stage = 0; stage <= 3; stage++) {
			int expected = stage;
			probe.awaitServer("soil-" + stage);
			probe.await("observe soil " + stage, () -> WorldChecks.matches(probe.client.level, expected));
			if (stage == 3) captureTerrain(probe);
			probe.signal("soil-" + stage);
		}
		for (var phase : Phase.values()) backpack(probe, phase);
	}

	private static void captureTerrain(MultiplayerClient probe) {
		probe.act("look at both soils", () -> {
			probe.client.player.setXRot(30);
			probe.client.player.setYRot(0);
			probe.client.gui.toastManager().clear();
		});
		probe.delay(12);
		probe.act("capture peat and dry control", () -> {
			var client = probe.client;
			check(client.gui.screen() == null && WorldChecks.matches(client.level, 3), "Expected wet peat and dry Bog Earth");
			Screenshot.grab(client.gameDirectory, "terrain-peat.png", client.gameRenderer.mainRenderTarget(), 1, msg -> log(msg.getString()));
		});
		probe.await("terrain screenshot", () -> new File(probe.client.gameDirectory, "screenshots/terrain-peat.png").isFile());
	}

	private static void backpack(MultiplayerClient probe, Phase phase) {
		probe.awaitServer(phase.key);
		probe.await("holding miner backpack", () -> probe.client.gui.screen() == null
			&& probe.client.player.getMainHandItem().is(BackpackItems.MINER_BACKPACK.item())
			&& exact(probe.client.player.getInventory().getItem(9), Items.DIAMOND, WorldChecks.diamonds(ROLE)));
		probe.act("use miner backpack", () -> probe.client.gameMode.useItem(probe.client.player, InteractionHand.MAIN_HAND));
		probe.await("open " + phase.key, () -> probe.client.gui.screen() instanceof GuiBackpack screen
			&& exact(screen.getMenu().getSlot(0).getItem(), Items.DIAMOND, WorldChecks.diamonds(ROLE)));
		probe.act("diagnostics " + phase.key, () -> {
			var screen = (GuiBackpack) probe.client.gui.screen();
			var issues = screen.getMenu().getBrokenTags();
			int count = phase == Phase.BROKEN ? 1 : 0;
			check(issues.total() == count && screen.getExtraGuiAreas().size() == count, "Unexpected diagnostic " + issues);
			if (count == 1) {
				var issue = issues.shown().getFirst();
				String text = issue.getMessage().getString();
				check(issue.reason() == BrokenTag.Reason.MISSING_ENTRY && text.contains("#forestry:backpack/sample")
					&& text.contains("absent:ore") && text.contains("file/" + WorldChecks.PACK), "Wrong diagnostic " + text);
				log("DIAGNOSTIC " + issue);
			}
			probe.client.gui.toastManager().clear();
		});
		if (phase == Phase.BROKEN) {
			probe.await("visible diagnostic tab", () -> {
				var screen = (GuiBackpack) probe.client.gui.screen();
				return screen.getExtraGuiAreas().getFirst().getX() < screen.getGuiLeft();
			});
			probe.act("expand error", () -> {
				var screen = (GuiBackpack) probe.client.gui.screen();
				var area = screen.getExtraGuiAreas().getFirst();
				int x = area.getX() + 12, y = area.getY() + 12;
				screen.mouseClicked(x, y, 0);
				screen.mouseReleased(x, y, 0);
			});
			probe.await("diagnostic expanded", () -> ((GuiBackpack) probe.client.gui.screen()).getExtraGuiAreas().getFirst().getWidth() > 100);
			probe.delay(12);
		}
		if (phase != Phase.BUILTIN) {
			probe.act("pick up diamonds", () -> probe.click(0));
			probe.act("attempt deposit", () -> probe.click(STOCK));
			if (phase == Phase.BROKEN) {
				probe.act("return rejected diamonds", () -> {
					check(exact(probe.menu().getCarried(), Items.DIAMOND, WorldChecks.diamonds(ROLE)), "Broken filter accepted diamonds");
					probe.click(0);
				});
			}
		}
		probe.await("client " + phase.key, () -> probe.menu() instanceof ContainerBackpack menu && WorldChecks.contents(menu, ROLE, phase));
		if (phase != Phase.BUILTIN) probe.screenshot(phase.key);
		probe.signal("checked-" + phase.key);
		probe.awaitServer("close-" + phase.key);
		probe.closeMenu();
	}
}
