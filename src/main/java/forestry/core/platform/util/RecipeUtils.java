package forestry.core.platform.util;

import forestry.api.core.machines.*;
import forestry.core.platform.client.ClientsideCode;
import forestry.core.platform.fluids.FluidHelper;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.inventory.InventoryCentrifuge;
import forestry.core.content.machines.recipes.FermenterRecipe;
import forestry.core.content.machines.recipes.SmelterRecipe;
import forestry.core.platform.registration.FeatureRecipeType;
import forestry.core.content.worktable.inventory.WorktableCraftingContainer;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.item.crafting.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;
import forestry.api.core.fluids.FluidVolume;

import javax.annotation.Nullable;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

public class RecipeUtils {
    public static RecipeMap getRecipeMap() { return forestry.core.platform.recipes.RecipeManagers.getRecipeMap(); }
    public static RecipeMap getRecipeMap(Level level) { return getRecipeMap(); }

	public static RegistryAccess getRegistryAccess() {
		MinecraftServer server = forestry.core.platform.data.LogicalData.isServer() ? forestry.core.platform.data.LogicalData.server() : null;
		return server == null ? (net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType() == net.fabricmc.api.EnvType.CLIENT ? ClientsideCode.getRegistryAccess() : null) : server.registryAccess();
	}

	public static Registry<Fluid> getFluidRegistry() {
		MinecraftServer server = forestry.core.platform.data.LogicalData.isServer() ? forestry.core.platform.data.LogicalData.server() : null;
		return server == null ? (net.fabricmc.loader.api.FabricLoader.getInstance().getEnvironmentType() == net.fabricmc.api.EnvType.CLIENT ? ClientsideCode.getFluidRegistry() : null) : server.registryAccess().lookupOrThrow(Registries.FLUID);
	}

	@Nullable
	public static <I extends RecipeInput, T extends Recipe<I>> RecipeHolder<T> getRecipe(@Nullable Identifier name) {
		if (name == null) {
			return null;
		}
		RecipeMap manager = getRecipeMap();
		if (manager == null) {
			return null;
		}
		return (RecipeHolder<T>) manager.byKey(ResourceKey.create(Registries.RECIPE, name));
	}

	public static <I extends RecipeInput, T extends Recipe<I>> List<RecipeHolder<T>> getRecipes(RecipeType<T> recipeType, I inventory, @Nullable Level world) {
		RecipeMap manager = getRecipeMap();
		if (manager == null || world == null) {
			return Collections.emptyList();
		}
		return manager.getRecipesFor(recipeType, inventory, world).toList();
	}

	public static List<RecipeHolder<CraftingRecipe>> findMatchingRecipes(CraftingInput inventory, Level level) {
		return getRecipeMap(level).getRecipesFor(RecipeType.CRAFTING, inventory, level).toList();
	}

	// Returns a crafting matrix for a certain recipe using available items
	@Nullable
	public static WorktableCraftingContainer getUsedMatrix(WorktableCraftingContainer originalMatrix, NonNullList<ItemStack> availableItems, Level level, CraftingRecipe recipe) {
		CraftingInput input = originalMatrix.asCraftInput();

		if (!recipe.matches(input, level)) {
			return null;
		}

		ItemStack expectedOutput = recipe.assemble(input);
		if (expectedOutput.isEmpty()) {
			return null;
		}

		WorktableCraftingContainer usedMatrix = new WorktableCraftingContainer();
		List<ItemStack> stockCopy = ItemStackUtil.condenseStacks(availableItems);

		for (int slot = 0; slot < originalMatrix.getContainerSize(); slot++) {
			ItemStack stack = originalMatrix.getItem(slot);

			if (!stack.isEmpty()) {
				ItemStack equivalent = getCraftingEquivalent(stockCopy, originalMatrix, slot, level, recipe, expectedOutput);
				if (equivalent.isEmpty()) {
					return null;
				} else {
					usedMatrix.setItem(slot, equivalent);
				}
			}
		}

		CraftingInput usedInput = usedMatrix.asCraftInput();

		if (recipe.matches(usedInput, level)) {
			ItemStack output = recipe.assemble(usedInput);
			if (ItemStack.matches(output, expectedOutput)) {
				return usedMatrix;
			}
		}

		return null;
	}

	private static ItemStack getCraftingEquivalent(List<ItemStack> stockCopy, WorktableCraftingContainer originalMatrix, int slot, Level level, CraftingRecipe recipe, ItemStack expectedOutput) {
		ItemStack originalStack = originalMatrix.getItem(slot);
		CraftingInput input = originalMatrix.asCraftInput();

		for (ItemStack stockStack : stockCopy) {
			if (!stockStack.isEmpty()) {
				ItemStack singleStockStack = stockStack.copy();
				singleStockStack.setCount(1);
				originalMatrix.setItem(slot, singleStockStack);

				if (recipe.matches(input, level)) {
					ItemStack output = recipe.assemble(input);
					if (ItemStack.matches(output, expectedOutput)) {
						originalMatrix.setItem(slot, originalStack);
						return stockStack.split(1);
					}
				}
			}
		}
		originalMatrix.setItem(slot, originalStack);
		return ItemStack.EMPTY;
	}

	@Nullable
	public static IFermenterRecipe getFermenterRecipe(RecipeMap manager, ItemStack inputItem, FluidVolume inputFluid) {
		return value(getFermenterRecipeHolder(manager, null, inputItem, inputFluid));
	}

	@Nullable
	public static RecipeHolder<IFermenterRecipe> getFermenterRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, ItemStack inputItem, FluidVolume inputFluid) {
		return getMatchingRecipeHolder(manager, preferred, FactoryRecipeTypes.FERMENTER, recipe -> recipe.matches(inputItem, inputFluid),
			recipe -> recipe.getOutput() != Fluids.EMPTY
				&& FermenterRecipe.outputMilliBuckets(recipe.getFermentationValue(), recipe.getModifier(), fermentationModifier(inputItem)) > 0);
	}

	public static float fermentationModifier(ItemStack resource) {
		return resource.getItem() instanceof IVariableFermentable variable ? variable.getFermentationModifier(resource) : 1.0f;
	}

	public static boolean isFermenterInput(RecipeMap manager, ItemStack stack) {
		return getRecipes(manager, FactoryRecipeTypes.FERMENTER)
			.anyMatch(recipe -> recipe.getInputItem().filter(ingredient -> ingredient.test(stack)).isPresent());
	}

	@Nullable
	public static ICarpenterRecipe getCarpenterRecipe(RecipeMap manager, FluidVolume fluid, ItemStack boxStack, Container craftingInventory, Level level) {
		return value(getCarpenterRecipeHolder(manager, null, fluid, boxStack, craftingInventory, level));
	}

	@Nullable
	public static RecipeHolder<ICarpenterRecipe> getCarpenterRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, FluidVolume fluid, ItemStack boxStack, Container craftingInventory, Level level) {
		return getMatchingRecipeHolder(manager, preferred, FactoryRecipeTypes.CARPENTER, recipe -> recipe.matches(fluid, boxStack, craftingInventory, level));
	}

	public static boolean isCarpenterBox(RecipeMap manager, ItemStack stack) {
		return getMatchingRecipe(manager, FactoryRecipeTypes.CARPENTER, recipe -> recipe.getBox().filter(ingredient -> ingredient.test(stack)).isPresent()) != null;
	}

	// Returns true if the item is part of any squeezer recipe.
	public static boolean isSqueezerIngredient(RecipeMap manager, ItemStack stack) {
		return getRecipes(manager, FactoryRecipeTypes.SQUEEZER).anyMatch(recipe -> {
			for (Ingredient ingredient : recipe.getInputs()) {
				if (ingredient.test(stack)) {
					return true;
				}
			}
			return false;
		});
	}

	@Nullable
	public static ISqueezerContainerRecipe getSqueezerContainerRecipe(RecipeMap manager, ItemStack stack) {
		return value(getSqueezerContainerRecipeHolder(manager, stack));
	}

	@Nullable
	public static RecipeHolder<ISqueezerContainerRecipe> getSqueezerContainerRecipeHolder(RecipeMap manager, ItemStack stack) {
		return getSqueezerContainerRecipeHolder(manager, null, stack);
	}

	@Nullable
	public static RecipeHolder<ISqueezerContainerRecipe> getSqueezerContainerRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, ItemStack stack) {
		if (!FluidHelper.isDrainableFilledContainer(stack)) {
			return null;
		}
		return getMatchingRecipeHolder(manager, preferred, FactoryRecipeTypes.SQUEEZER_CONTAINER, recipe -> ItemStack.isSameItem(recipe.getEmptyContainer(), stack));
	}

	@Nullable
	public static ICentrifugeRecipe getCentrifugeRecipe(RecipeMap manager, ItemStack stack) {
		return value(getCentrifugeRecipeHolder(manager, null, stack));
	}

	@Nullable
	public static RecipeHolder<ICentrifugeRecipe> getCentrifugeRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, ItemStack stack) {
		return getMatchingRecipeHolder(manager, preferred, FactoryRecipeTypes.CENTRIFUGE,
			recipe -> recipe.getInput().test(stack), InventoryCentrifuge::hasValidProducts);
	}

	@Nullable
	public static IFabricatorSmeltingRecipe getFabricatorMeltingRecipe(RecipeMap manager, ItemStack stack) {
		return getMatchingRecipe(manager, FactoryRecipeTypes.FABRICATOR_SMELTING, recipe -> recipe.getInput().test(stack));
	}

	@Nullable
	public static IFabricatorRecipe getFabricatorRecipe(RecipeMap manager, Level level, FluidVolume liquid, ItemStack stack, Container inventory) {
		return getMatchingRecipe(manager, FactoryRecipeTypes.FABRICATOR, recipe -> recipe.matches(level, liquid, stack, inventory));
	}

	public static boolean isFabricatorPlan(RecipeMap manager, ItemStack stack) {
		return getMatchingRecipe(manager, FactoryRecipeTypes.FABRICATOR, recipe -> recipe.getPlan().filter(ingredient -> ingredient.test(stack)).isPresent()) != null;
	}

	@Nullable
	public static IMoistenerRecipe getMoistenerRecipe(RecipeMap manager, ItemStack stack) {
		return value(getMoistenerRecipeHolder(manager, stack));
	}

	@Nullable
	public static RecipeHolder<IMoistenerRecipe> getMoistenerRecipeHolder(RecipeMap manager, ItemStack stack) {
		return getMatchingRecipeHolder(manager, FactoryRecipeTypes.MOISTENER, recipe -> recipe.getInput().test(stack));
	}

	@Nullable
	public static ISmelterRecipe getSmelterRecipe(RecipeMap manager, List<ItemStack> contents) {
		return value(getSmelterRecipeHolder(manager, null, contents));
	}

	@Nullable
	public static RecipeHolder<ISmelterRecipe> getSmelterRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, List<ItemStack> contents) {
		return getMatchingRecipeHolder(manager, preferred, FactoryRecipeTypes.SMELTER, recipe -> SmelterRecipe.canAlloy(recipe, contents),
			recipe -> !recipe.getOutput().isEmpty());
	}

	@Nullable
	public static ISqueezerRecipe getSqueezerRecipe(RecipeMap manager, List<ItemStack> inputs) {
		return value(getSqueezerRecipeHolder(manager, null, inputs));
	}

	@Nullable
	public static RecipeHolder<ISqueezerRecipe> getSqueezerRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, List<ItemStack> inputs) {
		return getMatchingRecipeHolder(manager, preferred, FactoryRecipeTypes.SQUEEZER,
			recipe -> matchesSqueezerInputs(recipe, inputs),
			recipe -> !recipe.getFluidOutput().createFluidVolume().isEmpty());
	}

	private static boolean matchesSqueezerInputs(ISqueezerRecipe recipe, List<ItemStack> inputs) {
		return !recipe.getInputs().isEmpty() && ItemStackUtil.createConsume(recipe.getInputs(), inputs.size(), inputs::get, false).length > 0;
	}

	/** A paid container has priority over a newly added ordinary recipe, regardless of its slot. */
	@Nullable
	public static RecipeHolder<? extends ISqueezerRecipe> getSqueezerWorkRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, List<ItemStack> inputs) {
		if (preferred != null && preferred.value() instanceof ISqueezerContainerRecipe) {
			for (var input : inputs) {
				var owner = getSqueezerContainerRecipeHolder(manager, preferred, input);
				if (owner == preferred) return owner;
			}
		}
		var ordinary = getSqueezerRecipeHolder(manager, preferred, inputs);
		if (ordinary != null) return ordinary;
		// Keep the raw container lookup usable for inventory filters. The built-in container
		// descriptors have no fluid output or consumable ingredients of their own.
		for (var input : inputs) {
			if (!FluidHelper.isDrainableFilledContainer(input)) continue;
			var holder = getMatchingRecipeHolder(manager, FactoryRecipeTypes.SQUEEZER_CONTAINER,
				recipe -> ItemStack.isSameItem(recipe.getEmptyContainer(), input) && matchesSqueezerInputs(recipe, inputs)
					&& !recipe.getFluidOutput().createFluidVolume().isEmpty());
			if (holder != null) return holder;
		}
		return null;
	}

	@Nullable
	public static IStillRecipe getStillRecipe(RecipeMap manager, FluidVolume input) {
		return value(getStillRecipeHolder(manager, null, input));
	}

	@Nullable
	public static RecipeHolder<IStillRecipe> getStillRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, FluidVolume input) {
		return getMatchingRecipeHolder(manager, preferred, FactoryRecipeTypes.STILL, recipe -> recipe.matches(input));
	}

	@Nullable
	public static <R extends IForestryRecipe> R getMatchingRecipe(RecipeMap manager, FeatureRecipeType<R> type, Predicate<R> matcher) {
		return value(getMatchingRecipeHolder(manager, type, matcher));
	}

	public static <R extends IForestryRecipe> Stream<R> getRecipes(RecipeMap manager, FeatureRecipeType<R> type) {
		return getRecipeHolders(manager, type).map(RecipeHolder::value);
	}

	/** Keep the resource key and the recipe together, even when two declarations share a legacy id. */
	public static <R extends IForestryRecipe> Stream<RecipeHolder<R>> getRecipeHolders(RecipeMap manager, FeatureRecipeType<R> type) {
		return manager.byType(type.type()).stream();
	}

	@Nullable
	public static <R extends IForestryRecipe> RecipeHolder<R> getMatchingRecipeHolder(RecipeMap manager, FeatureRecipeType<R> type, Predicate<R> matcher) {
		return getRecipeHolders(manager, type).filter(holder -> matcher.test(holder.value())).findFirst().orElse(null);
	}

	@Nullable
	private static <R extends IForestryRecipe> RecipeHolder<R> getMatchingRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, FeatureRecipeType<R> type, Predicate<R> matcher) {
		return getMatchingRecipeHolder(manager, preferred, type, matcher, recipe -> true);
	}

	@Nullable
	@SuppressWarnings("unchecked") // Verify the registered type and ownership before using a saved holder.
	private static <R extends IForestryRecipe> RecipeHolder<R> getMatchingRecipeHolder(RecipeMap manager, @Nullable RecipeHolder<?> preferred, FeatureRecipeType<R> type,
			Predicate<R> matcher, Predicate<R> canStart) {
		// A matching paid owner must pause on a missing output. Only a fresh selection can skip it.
		if (preferred != null && preferred.value().getType() == type.type() && manager.byKey(preferred.id()) == preferred) {
			var holder = (RecipeHolder<R>) preferred;
			if (matcher.test(holder.value())) return holder;
		}
		return getMatchingRecipeHolder(manager, type, matcher.and(canStart));
	}

	@Nullable
	private static <R extends IForestryRecipe> R value(@Nullable RecipeHolder<R> holder) {
		return holder == null ? null : holder.value();
	}

	public static <R extends Recipe<C>, C extends RecipeInput> Set<Identifier> getTargetFluidsFromIngredients(RecipeMap manager, RecipeType<R> type, Function<R, net.minecraft.core.HolderSet<Fluid>> targetFluid) {
		return getTargetFluidStreams(manager, type, recipe -> targetFluid.apply(recipe).stream().map(net.minecraft.core.Holder::value));
	}

	public static <R extends Recipe<I>, I extends RecipeInput> Set<Identifier> getTargetFluidsFromStacks(RecipeMap manager, RecipeType<R> type, Function<R, FluidVolume> targetFluid) {
		return getTargetFluidStreams(manager, type, recipe -> Stream.of(targetFluid.apply(recipe).getFluid()));
	}

	public static <R extends Recipe<I>, I extends RecipeInput> Set<Identifier> getTargetFluids(RecipeMap manager, RecipeType<R> type, Function<R, Fluid> targetFluid) {
		return getTargetFluidStreams(manager, type, recipe -> Stream.of(targetFluid.apply(recipe)));
	}

	private static <R extends Recipe<I>, I extends RecipeInput> Set<Identifier> getTargetFluidStreams(RecipeMap manager, RecipeType<R> type, Function<R, Stream<Fluid>> targetFluid) {
		return manager.byType(type).stream()
			.flatMap(holder -> targetFluid.apply(holder.value()).map(ModUtil::getRegistryName))
			.collect(Collectors.toSet());
	}

	@Nullable
	public static <R extends IForestryRecipe> R getRecipeByOutput(FeatureRecipeType<R> recipeType, RegistryAccess registryAccess, ItemStack output) {
		return getRecipes(getRecipeMap(), recipeType)
			.filter(recipe -> ItemStack.isSameItem(recipe.getResultItem(registryAccess), output))
			.findFirst()
			.orElse(null);
	}

	@Nullable
	public static <T extends Recipe<?>> T unwrap(@Nullable RecipeHolder<T> holder) {
		return holder == null ? null : holder.value();
	}
}
