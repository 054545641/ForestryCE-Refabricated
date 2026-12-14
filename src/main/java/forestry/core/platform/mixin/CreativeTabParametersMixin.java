package forestry.core.platform.mixin;

import forestry.core.platform.client.ForestryFabricClient;
import net.minecraft.world.item.CreativeModeTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(CreativeModeTab.ItemDisplayParameters.class)
abstract class CreativeTabParametersMixin {
    @Unique
    private long forestry$geneticDataRevision;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void forestry$captureGeneticDataRevision(CallbackInfo ci) {
        this.forestry$geneticDataRevision = ForestryFabricClient.geneticDataRevision();
    }

    @Inject(method = "needsUpdate", at = @At("RETURN"), cancellable = true)
    private void forestry$checkGeneticDataRevision(CallbackInfoReturnable<Boolean> cir) {
        // per-tab caches such as ModernFix also need to observe genetic data changes
        if (this.forestry$geneticDataRevision != ForestryFabricClient.geneticDataRevision()) {
            cir.setReturnValue(true);
        }
    }
}
