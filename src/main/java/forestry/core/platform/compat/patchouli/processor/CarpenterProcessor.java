package forestry.core.platform.compat.patchouli.processor;

import forestry.api.core.machines.ICarpenterRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.world.level.Level;

@SuppressWarnings("unused")
public final class CarpenterProcessor extends MachineRecipeProcessor<ICarpenterRecipe> {
	public CarpenterProcessor() {
		super(FactoryRecipeTypes.CARPENTER);
	}

	@Override
	void setupRecipe(Level level, ICarpenterRecipe recipe) {
		setGrid(level, recipe.getCraftingGridRecipe(), recipe.getInputFluid());
	}
}
