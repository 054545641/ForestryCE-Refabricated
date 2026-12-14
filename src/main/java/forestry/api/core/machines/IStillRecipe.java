package forestry.api.core.machines;

import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidVolume;

public interface IStillRecipe extends IForestryRecipe {
	/**
	 * @return Amount of work cycles required to run through the conversion once.
	 */
	int getCyclesPerUnit();

	/**
	 * @return FluidVolume representing the input liquid.
	 */
	FluidVolume getInput();

	default FluidIngredient getFluidIngredient() {
		return FluidIngredient.of(getInput());
	}

	/**
	 * @return FluidVolume representing the output liquid.
	 */
	FluidVolume getOutput();

	boolean matches(FluidVolume input);
}
