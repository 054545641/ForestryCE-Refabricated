package forestry.core.platform.mixin;

import forestry.core.content.machines.recipes.MachineRecipe;
import forestry.core.engine.genetics.mutations.MutationRecipe;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(RecipeHolder.class)
abstract class RecipeHolderMixin {
	@ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true)
	private static Recipe<?> forestry$bindRecipeKey(Recipe<?> value, ResourceKey<Recipe<?>> key) {
		if (value instanceof MachineRecipe machine) {
			machine.bindHolder(key.identifier());
		} else if (value instanceof MutationRecipe mutation) {
			return mutation.forHolder(key.identifier());
		}
		return value;
	}
}
