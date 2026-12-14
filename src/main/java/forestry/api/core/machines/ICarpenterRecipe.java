package forestry.api.core.machines;

import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidVolume;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.Level;

import java.util.Optional;

public interface ICarpenterRecipe extends IForestryRecipe {
	/** Number of work cycles required to craft the recipe once. */
	int getPackagingTime();

	CraftingRecipe getCraftingGridRecipe();

	/** The required box, or an empty optional when no box is required. */
	Optional<Ingredient> getBox();

	/** A representative stack for display. An unpopulated tag can also have no representative. */
	FluidVolume getInputFluid();

	/** Only {@link FluidIngredient#EMPTY} denotes a recipe that requires no fluid. */
	default FluidIngredient getFluidIngredient() {
		FluidVolume input = getInputFluid();
		return input.isEmpty() ? FluidIngredient.EMPTY : FluidIngredient.of(input);
	}

	boolean matches(FluidVolume fluid, ItemStack boxStack, Container craftingInventory, Level level);
}
