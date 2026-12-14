package forestry.fabric.test;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.List;

final class GuiItemRenderState extends ItemStackRenderState {
    final List<LayerRenderState> captured = new ArrayList<>();

    static GuiItemRenderState capture(Minecraft client, ItemStack stack) {
        var state = new GuiItemRenderState();
        client.getItemModelResolver().updateForTopItem(state, stack, ItemDisplayContext.GUI, client.level, client.player, 0);
        return state;
    }

    @Override
    public LayerRenderState newLayer() {
        var layer = super.newLayer();
        this.captured.add(layer);
        return layer;
    }
}
