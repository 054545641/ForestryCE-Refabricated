package forestry.core.platform.fluids;

import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.machines.*;
import net.minecraft.core.registries.BuiltInRegistries;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.crafting.RecipeMap;

import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class FluidRecipeFilter extends ReloadableFluidFilter {
	public static final FluidRecipeFilter CARPENTER_INPUT = new FluidRecipeFilter(() -> RecipeUtils.getRecipes(RecipeUtils.getRecipeMap(), FactoryRecipeTypes.CARPENTER).map(ICarpenterRecipe::getFluidIngredient));
	public static final FluidRecipeFilter FERMENTER_INPUT = new FluidRecipeFilter(() -> RecipeUtils.getRecipes(RecipeUtils.getRecipeMap(), FactoryRecipeTypes.FERMENTER).map(IFermenterRecipe::getFluidIngredient));
	public static final FluidRecipeFilter FERMENTER_OUTPUT = new FluidRecipeFilter(manager -> RecipeUtils.getTargetFluids(manager, FactoryRecipeTypes.FERMENTER.type(), IFermenterRecipe::getOutput));
	public static final FluidRecipeFilter FABRICATOR_SMELTING_OUTPUT = new FluidRecipeFilter(manager -> RecipeUtils.getTargetFluidsFromStacks(manager, FactoryRecipeTypes.FABRICATOR_SMELTING.type(), IFabricatorSmeltingRecipe::getResultFluid));
	public static final FluidRecipeFilter STILL_INPUT = new FluidRecipeFilter(() -> RecipeUtils.getRecipes(RecipeUtils.getRecipeMap(), FactoryRecipeTypes.STILL).map(IStillRecipe::getFluidIngredient));
	public static final FluidRecipeFilter STILL_OUTPUT = new FluidRecipeFilter(manager -> RecipeUtils.getTargetFluidsFromStacks(manager, FactoryRecipeTypes.STILL.type(), IStillRecipe::getOutput));

	private final Predicate<FluidVolume> validator;

	public FluidRecipeFilter(Function<RecipeMap, Set<Identifier>> filters) {
		super(() -> filters.apply(RecipeUtils.getRecipeMap()));
		this.validator = fluid -> !fluid.isEmpty() && get().contains(BuiltInRegistries.FLUID.getKey(fluid.getFluid()));
	}

	/** The filter lists every fluid ID, but tanks must also check components and allow partial fills. */
	public FluidRecipeFilter(Supplier<Stream<FluidIngredient>> inputs) {
		super(() -> inputs.get().flatMap(input -> input.candidates().stream())
			.map(candidate -> BuiltInRegistries.FLUID.getKey(candidate.getFluid())).collect(Collectors.toSet()));
		this.validator = fluid -> !fluid.isEmpty() && inputs.get().anyMatch(input -> !input.isEmpty() && input.matchesVariant(fluid));
	}

	public FilteredTank applyTo(FilteredTank tank) {
		tank.setValidator(this.validator);
		return tank;
	}

	public FilteredTank applyTo(FilteredTank tank, Predicate<FluidVolume> allowed) {
		tank.setValidator(allowed.and(this.validator));
		return tank;
	}
}
