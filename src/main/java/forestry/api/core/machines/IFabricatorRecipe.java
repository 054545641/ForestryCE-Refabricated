package forestry.api.core.machines;

import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidVolume;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;

import java.util.Optional;

public interface IFabricatorRecipe extends IForestryRecipe {
	/** A representative molten input for display. */
	FluidVolume getResultFluid();

	/** Match the actual tank contents against this ingredient before draining. */
	default FluidIngredient getFluidIngredient() {
		return FluidIngredient.of(getResultFluid());
	}

	Optional<Ingredient> getPlan();

	/**
	 * Legacy shaped-only view. Use {@link #getCraftingRecipe()} for either kind of grid.
	 * @throws UnsupportedOperationException if the recipe is shapeless
	 */
	ShapedRecipe getCraftingGridRecipe();

	default CraftingRecipe getCraftingRecipe() {
		return getCraftingGridRecipe();
	}

	boolean matches(Level level, FluidVolume liquid, ItemStack stack, Container inventory);
}
