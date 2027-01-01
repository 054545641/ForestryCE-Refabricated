package forestry.core.content.backpacks.gui;

import forestry.api.core.ForestryError;
import forestry.core.content.backpacks.BrokenTag;
import forestry.core.platform.gui.ledgers.Ledger;
import forestry.core.platform.gui.ledgers.LedgerManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/** Keep long pack names and item ids readable even at large GUI scales. */
final class BrokenTagsLedger extends Ledger {
	private final List<FormattedCharSequence> heading;
	private final int bodyY;
	private final List<FormattedCharSequence> lines;
	private final int linesPerPage;
	private final int pages;
	private int page;

	BrokenTagsLedger(LedgerManager manager, BrokenTag.Summary errors) {
		super(manager, "error", false, 180);
		var text = Component.translatable("for.gui.broken_tags.help");
		for (var issue : errors.shown()) text.append("\n\n").append(issue.getMessage());
		int extra = errors.total() - errors.shown().size();
		if (extra > 0) text.append("\n\n").append(Component.translatable("for.gui.broken_tags.more", extra));

		var font = Minecraft.getInstance().font;
		this.heading = font.split(getTooltip(), Math.max(16, this.maxWidth - 28));
		this.bodyY = Math.max(24, 14 + this.heading.size() * font.lineHeight);
		this.lines = font.split(text, this.maxTextWidth);
		int available = Math.min(248, manager.gui.height - manager.gui.getGuiTop() - 12);
		this.linesPerPage = Math.max(1, (available - this.bodyY - 22) / font.lineHeight);
		this.pages = Math.ceilDiv(this.lines.size(), this.linesPerPage);
		this.maxHeight = this.bodyY + 8 + Math.min(this.lines.size(), this.linesPerPage) * font.lineHeight + (this.pages > 1 ? 14 : 0);
	}

	@Override
	public void draw(GuiGraphicsExtractor graphics, int y, int x) {
		drawBackground(graphics, y, x);
		drawSprite(graphics, ForestryError.INVALID.getSprite(), x + 5, y + 4);
		if (!isFullyOpened() || getHeight() < this.maxHeight) return;

		var font = Minecraft.getInstance().font;
		int headerColor = 0xff000000 | this.manager.gui.getFontColor().get("ledger.error.header");
		for (int i = 0; i < this.heading.size(); i++) {
			graphics.text(font, this.heading.get(i), x + 23, y + 8 + i * font.lineHeight, headerColor, true);
		}
		int color = 0xff000000 | this.manager.gui.getFontColor().get("ledger.error.text");
		int first = this.page * this.linesPerPage;
		int end = Math.min(this.lines.size(), first + this.linesPerPage);
		for (int i = first; i < end; i++) {
			graphics.text(font, this.lines.get(i), x + 10, y + this.bodyY + (i - first) * font.lineHeight, color, false);
		}
		if (this.pages > 1) {
			drawSubheader(graphics, Component.literal("< " + (this.page + 1) + "/" + this.pages + " >"), x + 10, y + this.maxHeight - 16);
		}
	}

	@Override
	public boolean handleMouseClicked(double x, double y, int mouseButton) {
		if (this.pages <= 1 || !isFullyOpened() || y < this.currentShiftY + this.maxHeight - 20) return false;
		this.page = Math.floorMod(this.page + (x < this.currentShiftX + 20 ? -1 : 1), this.pages);
		return true;
	}

	@Override
	public boolean shouldDrawTooltip() {
		return !isOpen();
	}

	@Override
	public Component getTooltip() {
		return Component.translatable("for.gui.broken_tags");
	}
}
