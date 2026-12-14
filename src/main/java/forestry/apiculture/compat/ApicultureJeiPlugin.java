package forestry.apiculture.compat;


import forestry.api.ForestryConstants;
import forestry.api.IForestryApi;
import forestry.api.core.IProductProducer;
import forestry.api.core.ISpecialtyProducer;
import forestry.api.core.genetics.ISpeciesType;
import forestry.api.core.genetics.ForestrySpeciesTypes;
import forestry.api.core.genetics.alleles.BeeChromosomes;
import forestry.api.modules.ForestryModuleIds;
import forestry.apiculture.apiary.CreativeHiveFrameItem;
import forestry.core.platform.util.JeiUtil;
import forestry.core.platform.util.SpeciesUtil;
import forestry.core.platform.data.GeneticDataLoader;
import forestry.core.platform.data.LogicalData;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.registration.IRecipeCategoryRegistration;
import mezz.jei.api.registration.IRecipeRegistration;
import mezz.jei.api.registration.ISubtypeRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@JeiPlugin
public class ApicultureJeiPlugin implements IModPlugin {
	static final Identifier BACKGROUND = ForestryConstants.forestry("textures/gui/jei/recipes.png");
	static final List<ProductsRecipeCategory> productsCategories = new ArrayList<>();
	static final List<MutationsRecipeCategory> mutationsCategories = new ArrayList<>();
	private static final Map<MutationsRecipeCategory, List<MutationDisplay>> registeredMutations = new LinkedHashMap<>();
	private static final Map<ProductsRecipeCategory, List<ProductRecipe>> registeredProducts = new LinkedHashMap<>();
	private static IJeiRuntime runtime;

	static {
		GeneticDataLoader.afterApply(ApicultureJeiPlugin::refreshGeneticIngredients);
	}

	@Override
	public void onRuntimeAvailable(IJeiRuntime available) {
		runtime = available;
		refreshGeneticIngredients();
	}

	@Override
	public void onRuntimeUnavailable() {
		runtime = null;
		registeredMutations.clear();
		registeredProducts.clear();
	}

	private static void refreshGeneticIngredients() {
		if (runtime == null || LogicalData.isServer() || SpeciesUtil.BEE_TYPE.get().getSpeciesCount() == 0) return;
		var types = IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypes().stream()
			.filter(type -> type.id().equals(ForestrySpeciesTypes.BEE) || type.id().equals(ForestrySpeciesTypes.TREE)
				|| type.id().equals(ForestrySpeciesTypes.BUTTERFLY)).toList();
		var items = types.stream().flatMap(type -> type.getLifeStages().stream()).map(stage -> stage.getItemForm()).collect(java.util.stream.Collectors.toSet());
		var ingredients = runtime.getIngredientManager();
		var previous = ingredients.getAllItemStacks().stream().filter(stack -> items.contains(stack.getItem())).toList();
		var current = new ArrayList<ItemStack>();
		for (var type : types) {
			for (var stage : type.getLifeStages()) {
				for (var species : type.getAllSpecies()) current.add(species.createStack(stage));
			}
		}
		// JEI rejects empty updates when its initial creative tab scan found no species
		if (!previous.isEmpty()) ingredients.removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, previous);
		if (!current.isEmpty()) ingredients.addIngredientsAtRuntime(VanillaTypes.ITEM_STACK, current);

		// JEI can restart on recipe synchronization before the new species and their genomes arrive.
		// Replace only this plugin's stale displays, leaving other plugins' recipes in the same category.
		var manager = runtime.getRecipeManager();
		registeredMutations.replaceAll((category, displays) -> {
			var mutations = category.speciesType.getMutations().getAllMutations();
			if (displays.stream().map(display -> display.mutation).toList().equals(mutations)) return displays;
			var updated = mutations.stream().map(MutationDisplay::new).toList();
			if (!displays.isEmpty()) manager.hideRecipes(category.getRecipeType(), displays);
			if (!updated.isEmpty()) manager.addRecipes(category.getRecipeType(), updated);
			return updated;
		});
		registeredProducts.replaceAll((category, displays) -> {
			var updated = productRecipes(category);
			// A reload may replace a species without changing its ID, products count or life stages.
			if (displays.size() == updated.size() && java.util.stream.IntStream.range(0, updated.size())
				.allMatch(i -> displays.get(i).matchesDisplay(updated.get(i)))) return displays;
			if (!displays.isEmpty()) manager.hideRecipes(category.getRecipeType(), displays);
			if (!updated.isEmpty()) manager.addRecipes(category.getRecipeType(), updated);
			return updated;
		});
	}

	private static List<ProductRecipe> productRecipes(ProductsRecipeCategory category) {
		return category.speciesType.getAllSpecies().stream()
			.filter(species -> (species instanceof IProductProducer producer && !producer.getProducts().isEmpty())
				|| (species instanceof ISpecialtyProducer specialty && !specialty.getSpecialties().isEmpty()))
			.map(species -> new ProductRecipe(species.cast()))
			.toList();
	}

	@Override
	public Identifier getPluginUid() {
		return ForestryModuleIds.APICULTURE;
	}

	@Override
	public void registerCategories(IRecipeCategoryRegistration registration) {
		productsCategories.clear();
		mutationsCategories.clear();
		registeredMutations.clear();
		registeredProducts.clear();
		IGuiHelper helper = registration.getJeiHelpers().getGuiHelper();
		IDrawable productsBackground = helper.createDrawable(BACKGROUND, 0, 61 + 30, 162, 61);
		IDrawable mutationsBackground = helper.createDrawable(BACKGROUND, 0, 30, 162, 61);

		for (ISpeciesType<?, ?> type : IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypes()) {
			IDrawable icon = helper.createDrawableItemStack(type.createDefaultStack());

			// products
			if (type.getDefaultSpecies() instanceof IProductProducer) {
				ProductsRecipeCategory category = new ProductsRecipeCategory(type, productsBackground, icon);
				productsCategories.add(category);
				registration.addRecipeCategories(category);
			}
			// mutations
			MutationsRecipeCategory category = new MutationsRecipeCategory(type, mutationsBackground, icon);
			mutationsCategories.add(category);
			registration.addRecipeCategories(category);
		}
	}

	@Override
	public void registerItemSubtypes(ISubtypeRegistration registry) {
		JeiUtil.registerItemSubtypes(registry, BeeChromosomes.SPECIES, SpeciesUtil.BEE_TYPE.get());
		// show both creative frames in JEI
		registry.registerSubtypeInterpreter(JeiUtil.item("creative_frame"), new ISubtypeInterpreter<>() {
			@Override
			public Object getSubtypeData(ItemStack stack, UidContext context) {
				return CreativeHiveFrameItem.hasForceMutations(stack);
			}

		});
	}

	@Override
	public void registerRecipes(IRecipeRegistration registry) {
		JeiUtil.addDescription(registry, "frames",
			JeiUtil.item("impregnated_frame"),
			JeiUtil.item("proven_frame"),
			JeiUtil.item("untreated_frame")
		);

		JeiUtil.addDescription(registry, "apiarist.suit",
			JeiUtil.item("apiarists_shoes"),
			JeiUtil.item("apiarists_shirt"),
			JeiUtil.item("apiarists_hat"),
			JeiUtil.item("apiarists_pants")
		);

		JeiUtil.addDescription(registry, JeiUtil.item("scoop"));
		JeiUtil.addDescription(registry, JeiUtil.item("proven_scoop"));
		JeiUtil.addDescription(registry, JeiUtil.item("experience_drop"));

		for (MutationsRecipeCategory category : mutationsCategories) {
			var displays = category.speciesType.getMutations().getAllMutations().stream().map(MutationDisplay::new).toList();
			registeredMutations.put(category, displays);
			registry.addRecipes(category.getRecipeType(), displays);
		}
		for (ProductsRecipeCategory category : productsCategories) {
			var displays = productRecipes(category);
			registeredProducts.put(category, displays);
			registry.addRecipes(category.getRecipeType(), displays);
		}
		mutationsCategories.clear();
		productsCategories.clear();
	}
}
