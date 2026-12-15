package forestry.core.platform.compat.patchouli.component;

import forestry.core.platform.gui.Drawable;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.Identifier;
import vazkii.patchouli.api.IComponentRenderContext;
import vazkii.patchouli.api.ICustomComponent;
import vazkii.patchouli.api.IVariable;

import java.util.function.UnaryOperator;

// Patchouli 94's image component passes pixel offsets to the normalized UV blit overload on 26.2.
@SuppressWarnings("unused")
public final class ManualImageComponent implements ICustomComponent {
	public IVariable image;
	public int u, v, width, height;
	public boolean full;

	private transient Drawable drawable;
	private transient int x, y;

	@Override
	public void onVariablesAvailable(UnaryOperator<IVariable> lookup, HolderLookup.Provider registries) {
		Identifier texture = Identifier.parse(lookup.apply(this.image).asString());
		// Farm illustrations use the entire image. Machine recipes share a 256 x 256 texture.
		this.drawable = this.full
			? new Drawable(texture, 0, 0, this.width, this.height, this.width, this.height)
			: new Drawable(texture, this.u, this.v, this.width, this.height);
	}

	@Override
	public void build(int componentX, int componentY, int pageNum) {
		this.x = componentX;
		this.y = componentY;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, IComponentRenderContext context, float pticks, int mouseX, int mouseY) {
		this.drawable.draw(graphics, this.y, this.x);
	}
}
