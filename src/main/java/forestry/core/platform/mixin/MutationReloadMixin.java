package forestry.core.platform.mixin;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import forestry.core.platform.data.GeneticDataLoader;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener;
import net.minecraft.world.item.crafting.Recipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SimpleJsonResourceReloadListener.class)
abstract class MutationReloadMixin {
	private static final String SCAN_DIRECTORY = "scanDirectory(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/resources/FileToIdConverter;Lcom/mojang/serialization/DynamicOps;Lcom/mojang/serialization/Codec;Ljava/util/Map;)V";

	// Opening the resource or parsing its JSON can fail before Codec.parse is reached. Vanilla
	// catches these errors per file. Only escalate a failed replacement of a published mutation.
	@Inject(method = SCAN_DIRECTORY, at = @At(value = "INVOKE", target = "Lorg/slf4j/Logger;error(Ljava/lang/String;[Ljava/lang/Object;)V"))
	private static void forestry$checkUnreadableReplacement(CallbackInfo ci, @Local(argsOnly = true) Codec<?> codec,
			@Local(ordinal = 1) Identifier id, @Local Exception error) {
		if (codec == Recipe.CODEC && GeneticDataLoader.wasLoadedMutation(id)) {
			throw new IllegalStateException("Invalid mutation " + id, error);
		}
	}

	// Vanilla logs a failed decode and omits the key. By the time the genetics listener runs,
	// that omission is indistinguishable from an intentional removal. Fabric's load conditions
	// skip the codec or return a successful marker, so they are still evaluated exactly once.
	@WrapOperation(method = SCAN_DIRECTORY,
		at = @At(value = "INVOKE", target = "Lcom/mojang/serialization/Codec;parse(Lcom/mojang/serialization/DynamicOps;Ljava/lang/Object;)Lcom/mojang/serialization/DataResult;"))
	private static DataResult<?> forestry$requireValidMutation(Codec<?> codec, DynamicOps<JsonElement> ops,
			Object input, Operation<DataResult<?>> parse, @Local(ordinal = 1) Identifier id) {
		if (codec != Recipe.CODEC) {
			return parse.call(codec, ops, input);
		}
		boolean mutation = input instanceof JsonObject json && GeneticDataLoader.isEnabledMutation(json);
		try {
			var result = parse.call(codec, ops, input);
			if (result.isError() && (mutation || GeneticDataLoader.wasLoadedMutation(id))) {
				throw new IllegalStateException("Invalid mutation " + id + ": " + result.error().orElseThrow().message());
			}
			return result;
		} catch (JsonParseException | IllegalArgumentException error) {
			if (mutation) throw new IllegalStateException("Invalid mutation " + id, error);
			throw error;
		}
	}
}
