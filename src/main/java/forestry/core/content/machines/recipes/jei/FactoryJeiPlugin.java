package forestry.core.content.machines.recipes.jei;

import forestry.api.modules.ForestryModuleIds;
import forestry.core.content.analyzer.PortableAnalyzerScreen;
import forestry.core.platform.client.ClientsideCode;
import forestry.core.features.FluidsItems;
import forestry.core.platform.gui.GuiForestry;
import forestry.core.platform.gui.widgets.ItemStackWidget;
import forestry.core.platform.gui.widgets.TankWidget;
import forestry.core.platform.recipes.jei.ForestryRecipeType;
import forestry.core.platform.util.JeiUtil;
import forestry.core.platform.util.ModUtil;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.content.machines.blocks.BlockTypeFactoryPlain;
import forestry.core.content.machines.blocks.BlockTypeFactoryTesr;
import forestry.core.content.machines.features.FactoryBlocks;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.gui.*;
import forestry.core.content.machines.recipes.jei.carpenter.CarpenterRecipeCategory;
import forestry.core.content.machines.recipes.jei.carpenter.CarpenterRecipeTransferHandler;
import forestry.core.content.machines.recipes.jei.centrifuge.CentrifugeRecipeCategory;
import forestry.core.content.machines.recipes.jei.fabricator.FabricatorRecipeCategory;
import forestry.core.content.machines.recipes.jei.fabricator.FabricatorRecipeTransferHandler;
import forestry.core.content.machines.recipes.jei.fermenter.FermenterRecipeCategory;
import forestry.core.content.machines.recipes.jei.moistener.MoistenerRecipeCategory;
import forestry.core.content.machines.recipes.jei.rainmaker.RainmakerRecipeCategory;
import forestry.core.content.machines.recipes.jei.smelter.SmelterRecipeCategory;
import forestry.core.content.machines.recipes.jei.squeezer.SqueezerRecipeCategory;
import forestry.core.content.machines.recipes.jei.still.StillRecipeCategory;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.JeiPlugin;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.handlers.IGuiContainerHandler;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.helpers.IJeiHelpers;
import mezz.jei.api.gui.builder.IClickableIngredientFactory;
import mezz.jei.api.ingredients.subtypes.ISubtypeInterpreter;
import mezz.jei.api.ingredients.subtypes.UidContext;
import mezz.jei.api.registration.*;
import mezz.jei.api.runtime.IClickableIngredient;
import mezz.jei.api.runtime.IIngredientManager;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeMap;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import forestry.api.ForestryDataMaps;
import forestry.core.platform.recipes.jei.JeiDataMaps;
import forestry.core.content.machines.recipes.jei.rainmaker.RainmakerJeiRecipe;

@JeiPlugin
public class FactoryJeiPlugin implements IModPlugin {
	@Override
	public Identifier getPluginUid() {
		return ForestryModuleIds.FACTORY;
	}

	@Override
	public void registerCategories(IRecipeCategoryRegistration registry) {
		IJeiHelpers jeiHelpers = registry.getJeiHelpers();
		IGuiHelper guiHelper = jeiHelpers.getGuiHelper();

		registry.addRecipeCategories(
			new CarpenterRecipeCategory(guiHelper),
			new CentrifugeRecipeCategory(guiHelper),
			new FabricatorRecipeCategory(guiHelper),
			new FermenterRecipeCategory(guiHelper),
			new MoistenerRecipeCategory(guiHelper),
			new RainmakerRecipeCategory(guiHelper),
			new SmelterRecipeCategory(guiHelper),
			new SqueezerRecipeCategory(guiHelper),
			new StillRecipeCategory(guiHelper)
		);
	}

	@Override
	public void registerRecipes(IRecipeRegistration registry) {
		RecipeMap manager = ClientsideCode.getRecipeMap();

		registry.addRecipes(ForestryRecipeType.CARPENTER, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.CARPENTER)
			.filter(recipe -> recipe.getFluidIngredient().isEmpty() || !recipe.getFluidIngredient().candidates().isEmpty())
			.toList());
		registry.addRecipes(ForestryRecipeType.CENTRIFUGE, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.CENTRIFUGE).toList());
		registry.addRecipes(ForestryRecipeType.FABRICATOR, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.FABRICATOR)
			.filter(recipe -> !recipe.getFluidIngredient().candidates().isEmpty())
			.toList());
		registry.addRecipes(ForestryRecipeType.FERMENTER, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.FERMENTER)
			.filter(recipe -> !recipe.getFluidIngredient().candidates().isEmpty())
			.filter(FermenterRecipeCategory::hasOutput)
			.toList());
		registry.addRecipes(ForestryRecipeType.MOISTENER, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.MOISTENER).toList());
		registry.addRecipes(ForestryRecipeType.RAINMAKER, JeiDataMaps.entries(ForestryDataMaps.RAINMAKER_FUELS).stream()
			.map(entry -> new RainmakerJeiRecipe(entry.getFirst(), entry.getSecond()))
			.sorted(Comparator.comparingInt(recipe -> recipe.fuel().duration()))
			.toList());
		registry.addRecipes(ForestryRecipeType.SMELTER, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.SMELTER)
			.filter(recipe -> !recipe.getOutput().isEmpty())
			.toList());
		registry.addRecipes(ForestryRecipeType.SQUEEZER, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.SQUEEZER)
			.filter(recipe -> !recipe.getFluidOutput().createFluidVolume().isEmpty())
			.toList());
		registry.addRecipes(ForestryRecipeType.STILL, RecipeUtils.getRecipes(manager, FactoryRecipeTypes.STILL)
			.filter(recipe -> !recipe.getFluidIngredient().candidates().isEmpty())
			.filter(recipe -> recipe.getCyclesPerUnit() > 0 && recipe.getFluidIngredient().amount() <= Long.MAX_VALUE / recipe.getCyclesPerUnit()
				&& recipe.getOutput().amount() <= Long.MAX_VALUE / recipe.getCyclesPerUnit())
			.toList());

		JeiUtil.addDescription(registry, FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.BOTTLER).block());
	}

	@Override
	public void registerRecipeTransferHandlers(IRecipeTransferRegistration registry) {
		registry.addRecipeTransferHandler(new CarpenterRecipeTransferHandler(), ForestryRecipeType.CARPENTER);
		registry.addRecipeTransferHandler(new FabricatorRecipeTransferHandler(), ForestryRecipeType.FABRICATOR);
	}

	@Override
	public void registerRecipeCatalysts(IRecipeCatalystRegistration registry) {
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.CARPENTER).block()), ForestryRecipeType.CARPENTER);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.CENTRIFUGE).block()), ForestryRecipeType.CENTRIFUGE);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.FABRICATOR).block()), ForestryRecipeType.FABRICATOR);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.FERMENTER).block()), ForestryRecipeType.FERMENTER);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.MOISTENER).block()), ForestryRecipeType.MOISTENER);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.TESR.get(BlockTypeFactoryTesr.RAINMAKER).block()), ForestryRecipeType.RAINMAKER);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.SMELTER).block()), ForestryRecipeType.SMELTER);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.SQUEEZER).block()), ForestryRecipeType.SQUEEZER);
		registry.addRecipeCatalyst(new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.STILL).block()), ForestryRecipeType.STILL);
	}

	@Override
	public void registerGuiHandlers(IGuiHandlerRegistration registry) {
		registry.addGenericGuiContainerHandler(GuiForestry.class, new ForestryAdvancedGuiHandler(registry.getJeiHelpers().getIngredientManager()));

		registry.addRecipeClickArea(GuiCarpenter.class, 98, 48, 21, 26, ForestryRecipeType.CARPENTER);

		registry.addRecipeClickArea(GuiCentrifuge.class, 38, 22, 38, 14, ForestryRecipeType.CENTRIFUGE);
		registry.addRecipeClickArea(GuiCentrifuge.class, 38, 54, 38, 14, ForestryRecipeType.CENTRIFUGE);

		registry.addRecipeClickArea(GuiFabricator.class, 121, 53, 18, 18, ForestryRecipeType.FABRICATOR);

		registry.addRecipeClickArea(GuiFermenter.class, 72, 40, 32, 18, ForestryRecipeType.FERMENTER);

		registry.addRecipeClickArea(GuiMoistener.class, 123, 35, 19, 21, ForestryRecipeType.MOISTENER);

		registry.addRecipeClickArea(GuiSmelter.class, 95, 57, 16, 16, ForestryRecipeType.SMELTER);
		registry.addRecipeClickArea(GuiSmelter.class, 80, 40, 11, 15, ForestryRecipeType.SMELTER);
		registry.addRecipeClickArea(GuiSmelter.class, 115, 40, 16, 15, ForestryRecipeType.SMELTER);

		registry.addRecipeClickArea(GuiSqueezer.class, 76, 41, 43, 16, ForestryRecipeType.SQUEEZER);

		registry.addRecipeClickArea(GuiStill.class, 73, 17, 33, 57, ForestryRecipeType.STILL);
	}

	@Override
	public void registerItemSubtypes(ISubtypeRegistration subtypeRegistry) {
		ISubtypeInterpreter<ItemStack> subtypeInterpreter = new ISubtypeInterpreter<>() {
			@Override
			public Object getSubtypeData(ItemStack itemStack, UidContext context) {
				var fluid = forestry.core.platform.fluids.FluidHelper.getFluidContained(itemStack);
				return fluid.isEmpty() ? null : fluid.variant();
			}

		};

		for (Item container : FluidsItems.CONTAINERS.itemArray()) {
			subtypeRegistry.registerSubtypeInterpreter(VanillaTypes.ITEM_STACK, container, subtypeInterpreter);
		}
	}


	static class ForestryAdvancedGuiHandler implements IGuiContainerHandler<GuiForestry<?>> {
		private final IIngredientManager manager;

		ForestryAdvancedGuiHandler(IIngredientManager manager) {
			this.manager = manager;
		}

		@Override
		public List<Rect2i> getGuiExtraAreas(GuiForestry<?> guiContainer) {
			return guiContainer.getExtraGuiAreas();
		}

		@Override
		public Optional<? extends IClickableIngredient<?>> getClickableIngredientUnderMouse(IClickableIngredientFactory factory, GuiForestry<?> guiContainer, double mouseX, double mouseY) {
			if (guiContainer instanceof PortableAnalyzerScreen analyzer) {
				int left = analyzer.getGuiLeft();
				int top = analyzer.getGuiTop();
				if (analyzer.getWidgetManager().getAtPosition(mouseX - left, mouseY - top) instanceof ItemStackWidget item) {
					return factory.createBuilder(item.getItemStack())
						.buildWithArea(left + item.getX(), top + item.getY(), item.getWidth(), item.getHeight());
				}
			}
			TankWidget widget = guiContainer.getTankAtPosition(mouseX, mouseY);

			if (widget == null || widget.getTank() == null) {
				return Optional.empty();
			}

			var contents = widget.getTank().getFluid();
			if (contents.isEmpty()) return Optional.empty();
			return this.manager.createTypedIngredient(mezz.jei.api.fabric.constants.FabricTypes.FLUID_STACK,
				new mezz.jei.api.fabric.ingredients.fluids.JeiFluidIngredient(contents.variant(), contents.amount()))
				.flatMap(typed -> factory.createBuilder(typed)
					.buildWithArea(guiContainer.getGuiLeft() + widget.getX(), guiContainer.getGuiTop() + widget.getY(), widget.getWidth(), widget.getHeight()));
		}
	}
}
