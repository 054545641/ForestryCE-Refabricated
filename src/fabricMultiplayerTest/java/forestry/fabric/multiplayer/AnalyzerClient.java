package forestry.fabric.multiplayer;

import forestry.api.core.ForestryError;
import forestry.core.content.analyzer.PortableAnalyzerScreen;
import forestry.core.platform.gui.widgets.ItemStackWidget;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;

import java.util.concurrent.atomic.AtomicBoolean;

import static forestry.core.platform.inventory.PortableAnalyzerInventory.*;
import static forestry.fabric.multiplayer.MultiplayerProbe.*;

final class AnalyzerClient {
	private final MultiplayerClient probe;
	private PortableAnalyzerScreen screen;

	private AnalyzerClient(MultiplayerClient probe) {
		this.probe = probe;
	}

	static void analyze(MultiplayerClient probe, boolean reopen) {
		new AnalyzerClient(probe).queue(reopen);
	}

	private void queue(boolean reopen) {
		probe.await("analyzer equipped", () -> probe.client.gui.screen() == null
			&& (reopen ? AnalyzerChecks.saved(ROLE, probe.client.player) : AnalyzerChecks.held(ROLE, probe.client.player)));
		probe.act("use analyzer", () -> probe.client.gameMode.useItem(probe.client.player, AnalyzerChecks.hand(ROLE)));
		probe.await("analyzer opened", () -> probe.client.gui.screen() instanceof PortableAnalyzerScreen);
		probe.act("remember analyzer", () -> screen = (PortableAnalyzerScreen) probe.client.gui.screen());
		if (!reopen) {
			// A local prediction can match the final state while older slot corrections are still in transit.
			var acknowledged = new AtomicBoolean();
			ClientReceiveMessageEvents.ALLOW_GAME.register((message, overlay) -> {
				if (!message.getString().equals(AnalyzerChecks.SYNC_MARKER)) return true;
				acknowledged.set(true);
				return false;
			});
			fill();
			probe.await("remote analyzer confirmation", acknowledged::get);
		}
		probe.await("analyzed specimen on page III", this::ready);
		probe.act("verify products", () -> {
			check(ready(), "Analyzer changed after server confirmation: " + probe.describe());
			checkIcon(ROLE.equals("A") ? "powdery_comb" : "mellow_comb");
			if (ROLE.equals("A")) checkIcon("parched_comb");
			probe.client.gui.toastManager().clear();
			log("ANALYZER role=" + ROLE + " species=" + AnalyzerChecks.species(ROLE)
				+ " honey=" + screen.getMenu().getItemInventory().getItem(SLOT_ENERGY).getCount()
				+ " reopen=" + reopen + " hints=" + screen.getHints().size());
		});
		probe.screenshot(reopen ? "analyzer-reopen" : "analyzer-open");
		if (!reopen && ROLE.equals("A")) {
			probe.await("analyzer JEI ready", JeiCheck::ready);
			lookup("parched_comb", false);
			lookup("powdery_comb", true);
		}
	}

	private void fill() {
		probe.await("fresh specimen", () -> AnalyzerChecks.specimen(ROLE, probe.menu().getSlot(0).getItem(), false)
			&& screen.getHints().isEmpty() && !hasHintsTab());
		probe.act("try to swap open analyzer", () -> {
			var player = probe.client.player;
			int button = ROLE.equals("A") ? player.getInventory().getSelectedSlot() : Inventory.SLOT_OFFHAND;
			probe.client.gameMode.handleContainerInput(probe.menu().containerId, 0, button, ContainerInput.SWAP, player);
		});
		// Successful subsequent clicks also prove the server processed the preceding swap without moving the parent.
		probe.act("insert specimen", () -> {
			check(AnalyzerChecks.held(ROLE, probe.client.player), "Swapped out the open analyzer");
			probe.click(0);
			probe.click(STOCK + (ROLE.equals("A") ? SLOT_SPECIMEN : SLOT_ANALYZE_3));
		});
		if (ROLE.equals("A")) {
			probe.await("ordinary analyzer waiting for honey", () -> {
				var inventory = screen.getMenu().getItemInventory();
				return inventory.getErrors().contains(ForestryError.NO_HONEY) && hasHintsTab()
					&& AnalyzerChecks.specimen(ROLE, inventory.getItem(SLOT_SPECIMEN), false)
					&& exact(probe.menu().getSlot(1).getItem(), item("honey_drop"), 2);
			});
			probe.act("supply honey", () -> {
				probe.click(1);
				probe.click(STOCK + SLOT_ENERGY);
			});
			probe.await("paid analysis", () -> AnalyzerChecks.specimen(ROLE, probe.menu().getSlot(STOCK + SLOT_ANALYZE_1).getItem(), true));
			probe.act("move specimen to page III", () -> {
				probe.click(STOCK + SLOT_ANALYZE_1);
				probe.click(STOCK + SLOT_ANALYZE_3);
			});
		}
	}

	private boolean hasHintsTab() {
		return screen.getExtraGuiAreas().stream().anyMatch(area -> area.getX() >= screen.getGuiLeft() + screen.getSizeX());
	}

	private boolean ready() {
		var bee = SpeciesUtil.getBeeSpecies(AnalyzerChecks.species(ROLE));
		return probe.client.gui.screen() == screen && AnalyzerChecks.matches(ROLE, probe.client.player)
			&& !screen.getHints().isEmpty() && hasHintsTab()
			&& screen.getWidgetManager().getWidgets().stream().filter(ItemStackWidget.class::isInstance).count()
				== bee.getProducts().size() + bee.getSpecialties().size();
	}

	private ItemStackWidget checkIcon(String name) {
		var widget = screen.getWidgetManager().getWidgets().stream().filter(ItemStackWidget.class::isInstance)
			.map(ItemStackWidget.class::cast).filter(w -> w.getItemStack().is(item(name))).findFirst()
			.orElseThrow(() -> new AssertionError("Missing analyzer icon " + name));
		var tip = widget.getToolTip(widget.getX() + 8, widget.getY() + 8);
		check(tip != null && tip.getLines().equals(Screen.getTooltipFromItem(probe.client, widget.getItemStack())),
			"Missing item tooltip for " + name);
		return widget;
	}

	private void lookup(String item, boolean uses) {
		probe.act("JEI analyzer " + item, () -> {
			var widget = checkIcon(item);
			JeiCheck.analyzer(screen, screen.getGuiLeft() + widget.getX(), screen.getGuiTop() + widget.getY(), widget.getItemStack(), uses);
		});
		probe.await("JEI recipe screen", () -> JeiCheck.shown(probe.client, screen));
		probe.screenshot(uses ? "analyzer-jei-uses" : "analyzer-jei-recipes");
		probe.act("return to analyzer", () -> probe.client.gui.screen().onClose());
		probe.await("analyzer still open", this::ready);
	}
}
