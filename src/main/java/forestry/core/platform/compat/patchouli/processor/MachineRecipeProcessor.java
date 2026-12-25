package forestry.core.platform.compat.patchouli.processor;

import forestry.Forestry;
import forestry.api.core.fluids.FluidUnits;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.machines.IForestryRecipe;
import forestry.core.platform.registration.FeatureRecipeType;
import forestry.core.platform.util.ModUtil;
import forestry.core.platform.util.RecipeUtils;
import net.minecraft.recipebook.PlaceRecipeHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapelessCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;
import vazkii.patchouli.api.IComponentProcessor;
import vazkii.patchouli.api.IVariable;
import vazkii.patchouli.api.IVariableProvider;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

abstract class MachineRecipeProcessor<R extends IForestryRecipe> implements IComponentProcessor {
	private final FeatureRecipeType<R> type;
	private final Map<String, IVariable> values = new HashMap<>();

	MachineRecipeProcessor(FeatureRecipeType<R> type) {
		this.type = type;
	}

	@Override
	public final void setup(Level level, IVariableProvider variables) {
		this.values.clear();
		var registries = level.registryAccess();
		ItemStack output = variables.get("item", registries).as(ItemStack.class, ItemStack.EMPTY);
		if (output.isEmpty()) return;

		R recipe = findRecipe(level, variables, output);
		// A data pack may have removed the recipe. Keep the title and output visible.
		this.values.put("output", IVariable.from(recipe == null ? output : recipe.getResultItem(registries), registries));
		if (recipe != null) setupRecipe(level, recipe);
	}

	@Nullable
	R findRecipe(Level level, IVariableProvider variables, ItemStack output) {
		// Prefer the production recipe over e.g. unpacking a crate of humus or bog earth.
		var preferred = ModUtil.getRegistryName(output.getItem()).withPrefix(this.type.getName() + "/");
		var match = RecipeUtils.getRecipeHolders(RecipeUtils.getRecipeMap(level), this.type)
			.filter(holder -> ItemStack.isSameItem(holder.value().getResultItem(level.registryAccess()), output))
			.min(Comparator.comparing(holder -> !holder.id().identifier().equals(preferred)));

		if (match.isEmpty()) {
			Forestry.LOGGER.warn("No {} recipe with output {} for the Forester's Manual", this.type.getName(), output);
			return null;
		}
		return match.get().value();
	}

	abstract void setupRecipe(Level level, R recipe);

	final void setGrid(Level level, CraftingRecipe grid, FluidVolume fluid) {
		var registries = level.registryAccess();
		if (!fluid.isEmpty()) {
			this.values.put("fluid", IVariable.wrap(ModUtil.getRegistryName(fluid.getFluid()).toString(), registries));
			this.values.put("fluidAmount", IVariable.wrap(fluid.amount() / FluidUnits.DROPLETS_PER_MILLIBUCKET, registries));
		}

		var context = SlotDisplayContext.fromLevel(level);
		PlaceRecipeHelper.Output<SlotDisplay> place = (slot, index, x, y) ->
			setItems(level, "ingredient" + (index + 1), slot.resolveForStacks(context).toArray(ItemStack[]::new));
		for (var display : grid.display()) {
			if (display instanceof ShapedCraftingRecipeDisplay shaped) {
				PlaceRecipeHelper.placeRecipe(3, 3, shaped.width(), shaped.height(), shaped.ingredients(), place);
				return;
			}
			if (display instanceof ShapelessCraftingRecipeDisplay shapeless) {
				PlaceRecipeHelper.placeRecipe(3, 3, 3, 3, shapeless.ingredients(), place);
				return;
			}
		}
	}

	final void setItems(Level level, String key, ItemStack[] choices) {
		if (choices.length > 0) this.values.put(key, IVariable.from(choices, level.registryAccess()));
	}

	@Override
	public final IVariable process(Level level, String key) {
		return this.values.getOrDefault(key, IVariable.empty());
	}
}
