package forestry.core.platform.compat.patchouli.processor;

import forestry.api.core.machines.IFabricatorRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.platform.util.RecipeUtils;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.Level;

@SuppressWarnings("unused")
public final class FabricatorProcessor extends MachineRecipeProcessor<IFabricatorRecipe> {
	public FabricatorProcessor() {
		super(FactoryRecipeTypes.FABRICATOR);
	}

	@Override
	void setupRecipe(Level level, IFabricatorRecipe recipe) {
		setGrid(level, recipe.getCraftingRecipe(), recipe.getResultFluid());

		var context = SlotDisplayContext.fromLevel(level);
		recipe.getPlan().ifPresent(plan ->
			setItems(level, "plan", plan.display().resolveForStacks(context).toArray(ItemStack[]::new)));

		var molten = recipe.getFluidIngredient();
		var inputs = RecipeUtils.getRecipes(RecipeUtils.getRecipeMap(level), FactoryRecipeTypes.FABRICATOR_SMELTING)
			.filter(smelting -> molten.matchesVariant(smelting.getResultFluid()))
			.flatMap(smelting -> smelting.getInput().display().resolveForStacks(context).stream())
			.toArray(ItemStack[]::new);
		setItems(level, "metal", inputs);
	}
}
