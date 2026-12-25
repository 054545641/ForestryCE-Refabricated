package forestry.core.platform.compat.patchouli.component;

import java.util.List;
import java.util.function.UnaryOperator;

import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariantAttributes;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;

import vazkii.patchouli.api.IComponentRenderContext;
import vazkii.patchouli.api.ICustomComponent;
import vazkii.patchouli.api.IVariable;

@SuppressWarnings("unused")
public class FluidComponent implements ICustomComponent {
	public IVariable fluid;
	public IVariable amount;
	public IVariable max;
	public IVariable width;
	public IVariable height;

	private transient int x, y, w, h;
	private transient long amountMb, capacityMb;
	private transient FluidVariant variant = FluidVariant.blank();

	@Override
	public void build(int componentX, int componentY, int pageNum) {
		this.x = componentX;
		this.y = componentY;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, IComponentRenderContext context, float pticks, int mouseX, int mouseY) {
		if (this.variant.isBlank() || this.amountMb <= 0 || this.capacityMb <= 0 || this.w <= 0 || this.h <= 0) return;

		var minecraft = Minecraft.getInstance();
		var state = this.variant.getFluid().defaultFluidState();
		var model = minecraft.getModelManager().getFluidStateModelSet().get(state);
		var sprite = model.stillMaterial().sprite();
		int color = -1;
		if (model.tintSource() != null) {
			var block = state.createLegacyBlock();
			color = ARGB.opaque(minecraft.level == null || minecraft.player == null
				? model.tintSource().color(block)
				: model.tintSource().colorInWorld(block, minecraft.level, minecraft.player.blockPosition()));
		}
		int filled = (int) Math.clamp((double) this.amountMb * this.h / this.capacityMb, 1, this.h);
		int bottom = this.y + this.h;
		graphics.enableScissor(this.x, bottom - filled, this.x + this.w, bottom);
		for (int dx = 0; dx < this.w; dx += 16) {
			for (int dy = 0; dy < filled; dy += 16) {
				graphics.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, this.x + dx, bottom - dy - 16, 16, 16, color);
			}
		}
		graphics.disableScissor();

		if (context.isAreaHovered(mouseX, mouseY, this.x, this.y, this.w, this.h)) {
			context.setHoverTooltipComponents(List.of(FluidVariantAttributes.getName(this.variant),
				Component.translatable("for.gui.tooltip.liquid.amount", this.amountMb, this.capacityMb)));
		}
	}

	@Override
	public void onVariablesAvailable(UnaryOperator<IVariable> lookup, HolderLookup.Provider registries) {
		// A data pack may remove the recipe referenced by this page.
		Identifier id = Identifier.tryParse(lookup.apply(this.fluid).asString());
		this.variant = id == null ? FluidVariant.blank() : FluidVariant.of(BuiltInRegistries.FLUID.getValue(id));
		this.w = lookup.apply(this.width).asNumber().intValue();
		this.h = lookup.apply(this.height).asNumber().intValue();
		this.amountMb = lookup.apply(this.amount).asNumber().longValue();
		this.capacityMb = lookup.apply(this.max).asNumber().longValue();
	}
}
