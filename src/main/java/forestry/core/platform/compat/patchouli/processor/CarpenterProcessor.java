package forestry.core.platform.compat.patchouli.processor;

import forestry.Forestry;
import forestry.api.core.machines.ICarpenterRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.platform.util.RecipeUtils;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import vazkii.patchouli.api.IVariableProvider;

@SuppressWarnings("unused")
public final class CarpenterProcessor extends MachineRecipeProcessor<ICarpenterRecipe> {
	public CarpenterProcessor() {
		super(FactoryRecipeTypes.CARPENTER);
	}

	@Override
	@Nullable
	ICarpenterRecipe findRecipe(Level level, IVariableProvider variables, ItemStack output) {
		if (!variables.has("recipe")) return super.findRecipe(level, variables, output);

		var registries = level.registryAccess();
		var key = variables.get("recipe", registries).unwrap();
		if (key.isJsonPrimitive() && key.getAsJsonPrimitive().isString()) {
			var holder = RecipeUtils.getRecipe(Identifier.tryParse(key.getAsString()));
			if (holder != null && holder.value() instanceof ICarpenterRecipe recipe
				&& ItemStack.isSameItem(recipe.getResultItem(registries), output)) {
				return recipe;
			}
		}
		Forestry.LOGGER.warn("No carpenter recipe with ID {} and output {} for the Forester's Manual", key, output);
		return null;
	}

	@Override
	void setupRecipe(Level level, ICarpenterRecipe recipe) {
		setGrid(level, recipe.getCraftingGridRecipe(), recipe.getInputFluid());
	}
}
