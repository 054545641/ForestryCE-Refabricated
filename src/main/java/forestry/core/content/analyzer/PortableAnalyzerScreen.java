package forestry.core.content.analyzer;

import forestry.api.client.IForestryClientApi;
import forestry.api.client.genetics.IAnalyzerGraphics;
import forestry.api.client.genetics.IAnalyzerPlugin;
import forestry.api.core.genetics.IIndividual;
import forestry.api.core.genetics.ILifeStage;
import forestry.api.core.genetics.ISpecies;
import forestry.api.core.genetics.ISpeciesType;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import forestry.apiimpl.client.genetics.AnalyzerScreenGraphics;
import forestry.core.platform.client.ForestryColors;
import forestry.core.platform.config.Constants;
import forestry.core.platform.gui.ContainerForestry;
import forestry.core.platform.gui.GuiForestry;
import forestry.core.platform.gui.widgets.WidgetManager;
import forestry.core.platform.inventory.PortableAnalyzerInventory;
import forestry.core.platform.render.ColourProperties;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

import java.util.List;

// Portable analyzer
public class PortableAnalyzerScreen extends GuiForestry<PortableAnalyzerMenu> {
	private final PortableAnalyzerInventory itemInventory;
	private List<String> hints = List.of();

	public PortableAnalyzerScreen(PortableAnalyzerMenu container, Inventory playerInv, Component name) {
		super(Constants.TEXTURE_PATH_GUI + "/portable_analyzer.png", container, playerInv, name, 247, 238);

		this.itemInventory = container.getItemInventory();
	}

	public static int getColorCoding(boolean dominant) {
		return dominant ? ForestryColors.DOMINANT_RED : ForestryColors.RECESSIVE_BLUE;
	}

	@Override
	protected void drawBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		this.widgetManager.clear();
		super.drawBackground(graphics);
		if (this.itemInventory.isCreative()) {
			graphics.blit(RenderPipelines.GUI_TEXTURED, this.textureFile, this.leftPos + 8, this.topPos + 8, 248, 8, 209, 137, 1, 137, 256, 256);
		} else {
			boolean empty = this.itemInventory.getItem(PortableAnalyzerInventory.SLOT_ENERGY).isEmpty();
			// The energy icon includes its frame. Use the specimen frame when honey covers it.
			graphics.blit(RenderPipelines.GUI_TEXTURED, this.textureFile, this.leftPos + 222, this.topPos + 7,
				empty ? 220 : 222, empty ? 238 : 25, 18, 18, 256, 256);
		}
		drawEmptySlotIcon(graphics, PortableAnalyzerInventory.SLOT_SPECIMEN, 204);
		for (int slot = PortableAnalyzerInventory.SLOT_ANALYZE_1; slot <= PortableAnalyzerInventory.SLOT_ANALYZE_5; slot++) {
			drawEmptySlotIcon(graphics, slot, (slot - PortableAnalyzerInventory.SLOT_ANALYZE_1) * 16);
		}

		int specimenSlot = getSpecimenSlot();
		if (specimenSlot < PortableAnalyzerInventory.SLOT_ANALYZE_1) {
			drawAnalyticsOverview(graphics);
			return;
		}

		ItemStack stackInSlot = this.itemInventory.getItem(specimenSlot);

		IIndividualHandlerItem.ifPresent(stackInSlot, (individual, stage) -> {
			drawIndividualInfo(graphics, mouseX, mouseY, specimenSlot, individual, stage, stackInSlot);
		});
	}

	private void drawEmptySlotIcon(GuiGraphicsExtractor graphics, int index, int u) {
		var slot = this.menu.getSlot(ContainerForestry.PLAYER_INV_SLOTS + index);
		if (!slot.hasItem()) {
			graphics.blit(RenderPipelines.GUI_TEXTURED, this.textureFile, this.leftPos + slot.x, this.topPos + slot.y, u, 240, 16, 16, 256, 256);
		}
	}

	private <S extends ISpecies<I>, I extends IIndividual> void drawIndividualInfo(GuiGraphicsExtractor graphics, int mouseX, int mouseY, int slot, I individual, ILifeStage stage, ItemStack stack) {
		ISpeciesType<S, I> type = individual.getType().cast();
		IAnalyzerPlugin<S, I> plugin = IForestryClientApi.INSTANCE.getGeneticManager().getAnalyzerPlugin(type);

		// prefer new style plugin, but fallback to old style
		if (plugin != null) {
			IAnalyzerGraphics<S, I> analyzerGraphics = new AnalyzerScreenGraphics<>(graphics, this, mouseX, mouseY, individual);

			switch (slot) {
				case PortableAnalyzerInventory.SLOT_ANALYZE_1 -> plugin.drawPage1(analyzerGraphics, individual, stage, stack);
				case PortableAnalyzerInventory.SLOT_ANALYZE_2 -> plugin.drawPage2(analyzerGraphics, individual, stage, stack);
				case PortableAnalyzerInventory.SLOT_ANALYZE_3 -> plugin.drawPage3(analyzerGraphics, individual, stage, stack);
				case PortableAnalyzerInventory.SLOT_ANALYZE_4 -> plugin.drawPage4(analyzerGraphics, individual, stage, stack);
				case PortableAnalyzerInventory.SLOT_ANALYZE_5 -> plugin.drawPage5(analyzerGraphics, individual, stage, stack);
				default -> drawAnalyticsOverview(graphics);
			}
		} else {
			// draw "unsupported" screen
		}
	}

	private int getSpecimenSlot() {
		for (int k = PortableAnalyzerInventory.SLOT_SPECIMEN; k <= PortableAnalyzerInventory.SLOT_ANALYZE_5; k++) {
			ItemStack stackInSlot = this.itemInventory.getItem(k);

			if (!stackInSlot.isEmpty() && IIndividualHandlerItem.filter(stackInSlot, IIndividual::isAnalyzed)) {
				return k;
			}
		}
		return -1;
	}

	public void drawAnalyticsOverview(GuiGraphicsExtractor graphics) {
		this.textLayout.startPage(graphics);

		this.textLayout.newLine();
		Component title = this.itemInventory.isCreative() ? Component.translatable("item.forestry.creative_portable_analyzer")
			: Component.translatable("for.gui.portablealyzer");
		this.textLayout.drawCenteredLine(graphics, title, 8, 208, ColourProperties.INSTANCE.get("gui.screen"));
		this.textLayout.newLine();

		var help = Component.translatable(this.itemInventory.isCreative() ? "for.gui.creative_portablealyzer.help" : "for.gui.portablealyzer.help");
		graphics.textWithWordWrap(this.font, help, this.leftPos + 16, this.topPos + 42, 200, 0xFF000000 | ColourProperties.INSTANCE.get("gui.screen"));
		this.textLayout.newLine();
		this.textLayout.newLine();
		this.textLayout.newLine();
		this.textLayout.newLine();

		this.textLayout.drawLine(graphics, Component.translatable("for.gui.alyzer.overview").append(":"), 0 + 16);
		this.textLayout.newLine();
		this.textLayout.drawLine(graphics, Component.literal("I  : ").append(Component.translatable("for.gui.general")), 0 + 16);
		this.textLayout.newLine();
		this.textLayout.drawLine(graphics, Component.literal("II : ").append(Component.translatable("for.gui.environment")), 0 + 16);
		this.textLayout.newLine();
		this.textLayout.drawLine(graphics, Component.literal("III: ").append(Component.translatable("for.gui.produce")), 0 + 16);
		this.textLayout.newLine();
		this.textLayout.drawLine(graphics, Component.literal("IV : ").append(Component.translatable("for.gui.evolution")), 0 + 16);

		this.textLayout.endPage(graphics);
	}

	public WidgetManager getWidgetManager() {
		return this.widgetManager;
	}

	@Override
	protected void addLedgers() {
		addErrorLedger(this.itemInventory);
		this.hints = getHints();
		addHintLedger(this.hints);
	}

	@Override
	public void containerTick() {
		super.containerTick();
		var hints = getHints();
		if (!this.hints.equals(hints)) {
			this.hints = hints;
			// The error ledger is tracked separately and remains bound to this inventory.
			this.ledgerManager.clear();
			addHintLedger(hints);
		}
	}

	public List<String> getHints() {
		IIndividual individual = IIndividualHandlerItem.getIndividual(this.itemInventory.getSpecimen());
		if (individual == null) {
			return List.of();
		}

		IAnalyzerPlugin<?, ?> plugin = IForestryClientApi.INSTANCE.getGeneticManager().getAnalyzerPlugin(individual.getType());
		if (plugin == null) {
			return List.of();
		}

		return plugin.getHints();
	}
}
