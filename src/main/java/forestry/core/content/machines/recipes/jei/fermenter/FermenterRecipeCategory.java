package forestry.core.content.machines.recipes.jei.fermenter;

import forestry.api.ForestryConstants;
import forestry.api.core.machines.IFermenterRecipe;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.content.machines.blocks.BlockTypeFactoryPlain;
import forestry.core.content.machines.features.FactoryBlocks;
import forestry.core.content.machines.recipes.FermenterRecipe;
import forestry.core.platform.config.Constants;
import forestry.core.platform.recipes.jei.ForestryRecipeCategory;
import forestry.core.platform.recipes.jei.ForestryRecipeType;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.IRecipeSlotBuilder;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.drawable.IDrawableAnimated;
import mezz.jei.api.gui.drawable.IDrawableStatic;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.helpers.IGuiHelper;
import mezz.jei.api.recipe.IFocusGroup;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.types.IRecipeType;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import forestry.api.core.fluids.FluidVolume;

import forestry.core.platform.util.JeiUtil;
import java.util.List;
import java.util.stream.Stream;
import forestry.api.ForestryDataMaps;
import forestry.core.platform.recipes.jei.JeiDataMaps;

public class FermenterRecipeCategory extends ForestryRecipeCategory<IFermenterRecipe> {
	private static final Identifier TEXTURE = ForestryConstants.forestry(Constants.TEXTURE_PATH_GUI + "/fermenter.png");

	private final IDrawableAnimated progressBar0;
	private final IDrawableAnimated progressBar1;
	private final IDrawable tankOverlay;
	private final IDrawable icon;

	public FermenterRecipeCategory(IGuiHelper guiHelper) {
		super(guiHelper.createDrawable(TEXTURE, 34, 18, 108, 60), "block.forestry.fermenter");

		IDrawableStatic progressBarDrawable0 = guiHelper.createDrawable(TEXTURE, 176, 60, 4, 18);
		this.progressBar0 = guiHelper.createAnimatedDrawable(progressBarDrawable0, 40, IDrawableAnimated.StartDirection.BOTTOM, false);
		IDrawableStatic progressBarDrawable1 = guiHelper.createDrawable(TEXTURE, 176, 78, 4, 18);
		this.progressBar1 = guiHelper.createAnimatedDrawable(progressBarDrawable1, 80, IDrawableAnimated.StartDirection.BOTTOM, false);
		this.tankOverlay = guiHelper.createDrawable(TEXTURE, 192, 0, 16, 58);
		ItemStack fermenter = new ItemStack(FactoryBlocks.PLAIN.get(BlockTypeFactoryPlain.FERMENTER).block());
		this.icon = guiHelper.createDrawableIngredient(VanillaTypes.ITEM_STACK, fermenter);
	}

	@Override
	public IRecipeType<IFermenterRecipe> getRecipeType() {
		return ForestryRecipeType.FERMENTER;
	}

	@Override
	public IDrawable getIcon() {
		return this.icon;
	}

	private record Batch(ItemStack resource, long milliBuckets) {}

	// Keep each output paired with the ingredient that produced it, including genetic saplings.
	private static Stream<Batch> batches(IFermenterRecipe recipe) {
		if (recipe.getOutput() == Fluids.EMPTY) return Stream.empty();
		return recipe.getInputItem().map(JeiUtil::ingredientStacks).orElseGet(() -> List.of(ItemStack.EMPTY)).stream()
			.map(stack -> new Batch(stack, FermenterRecipe.outputMilliBuckets(recipe.getFermentationValue(),
				recipe.getModifier(), RecipeUtils.fermentationModifier(stack))))
			.filter(batch -> batch.milliBuckets() > 0);
	}

	public static boolean hasOutput(IFermenterRecipe recipe) {
		return batches(recipe).findAny().isPresent();
	}

	@Override
	public void setRecipe(IRecipeLayoutBuilder builder, IFermenterRecipe recipe, IFocusGroup focuses) {
		var batches = batches(recipe).toList();
		if (batches.isEmpty()) return;
		IRecipeSlotBuilder ingredientInputSlot = builder.addSlot(RecipeIngredientRole.INPUT, 51, 5);
		if (recipe.getInputItem().isPresent()) ingredientInputSlot.addItemStacks(batches.stream().map(Batch::resource).toList());

		builder.addSlot(RecipeIngredientRole.INPUT, 41, 39)
			.addItemStacks(JeiDataMaps.stacks(ForestryDataMaps.FERMENTER_FUELS));

		long batchAmount = forestry.api.core.fluids.FluidUnits.fromMilliBuckets(recipe.getFermentationValue());
		var inputSlot = builder.addSlot(RecipeIngredientRole.INPUT, 1, 1)
			.setFluidRenderer(forestry.api.core.fluids.FluidUnits.fromMilliBuckets(3000), false, 16, 58)
			.setOverlay(this.tankOverlay, 0, 0);
		for (FluidVolume fluid : recipe.getFluidIngredient().candidates()) {
			inputSlot.add(fluid.getFluid(), batchAmount, fluid.variant().getComponentsPatch());
		}

		IRecipeSlotBuilder fluidOutputSlot = builder.addSlot(RecipeIngredientRole.OUTPUT, 91, 1)
			.setFluidRenderer(forestry.api.core.fluids.FluidUnits.fromMilliBuckets(3000), false, 16, 58)
			.setOverlay(this.tankOverlay, 0, 0);
		for (Batch batch : batches) {
			FluidVolume output = FluidVolume.milliBuckets(recipe.getOutput(), batch.milliBuckets());
			fluidOutputSlot.add(output.getFluid(), output.getAmount(), output.variant().getComponentsPatch());
		}

		if (recipe.getInputItem().isPresent()) builder.createFocusLink(ingredientInputSlot, fluidOutputSlot);
	}

	@Override
	public void draw(IFermenterRecipe recipe, IRecipeSlotsView recipeSlotsView, GuiGraphicsExtractor graphics, double mouseX, double mouseY) {
		super.draw(recipe, recipeSlotsView, graphics, mouseX, mouseY);
		this.progressBar0.draw(graphics, 40, 14);
		this.progressBar1.draw(graphics, 64, 28);
	}
}
