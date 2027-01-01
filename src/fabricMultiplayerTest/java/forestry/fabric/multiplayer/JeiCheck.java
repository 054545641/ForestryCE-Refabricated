package forestry.fabric.multiplayer;

import forestry.api.core.machines.ISmelterRecipe;
import forestry.core.content.analyzer.PortableAnalyzerScreen;
import forestry.core.content.machines.gui.GuiSmelter;
import forestry.core.platform.recipes.jei.ForestryRecipeType;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.category.extensions.IRecipeCategoryDecorator;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

public final class JeiCheck implements IModPlugin {
	private static IJeiRuntime runtime;
	private static boolean drewSmelter;

	@Override public Identifier getPluginUid() { return Identifier.fromNamespaceAndPath("forestry_multiplayer_probe", "smelter_test"); }
	@Override public void onRuntimeAvailable(IJeiRuntime current) { runtime = current; }
	@Override public void onRuntimeUnavailable() { runtime = null; drewSmelter = false; }
	public static boolean ready() { return runtime != null; }

	static void analyzer(PortableAnalyzerScreen screen, int x, int y, ItemStack expected, boolean uses) {
		var hit = runtime.getScreenHelper().getClickableIngredientUnderMouse(screen, x + 8, y + 8)
			.filter(ingredient -> ingredient.getTypedIngredient().getItemStack()
				.filter(stack -> ItemStack.isSameItemSameComponents(stack, expected)).isPresent())
			.findFirst().orElseThrow(() -> new AssertionError("Missing JEI ingredient " + expected));
		var area = hit.getArea();
		if (area.getX() != x || area.getY() != y || area.getWidth() != 16 || area.getHeight() != 16) {
			throw new AssertionError("Incorrect JEI area for " + expected + " at " + area);
		}
		var focus = runtime.getJeiHelpers().getFocusFactory().createFocus(
			uses ? RecipeIngredientRole.INPUT : RecipeIngredientRole.OUTPUT, hit.getTypedIngredient());
		runtime.getRecipesGui().show(focus);
	}

	static boolean shown(Minecraft mc, PortableAnalyzerScreen screen) {
		return ready() && mc.gui.screen() == runtime.getRecipesGui()
			&& runtime.getRecipesGui().getParentScreen().orElse(null) == screen;
	}

	@Override
	public void registerAdvanced(IAdvancedRegistration registration) {
		registration.addRecipeCategoryDecorator(ForestryRecipeType.SMELTER, new IRecipeCategoryDecorator<ISmelterRecipe>() {
			@Override
			public void draw(ISmelterRecipe recipe, IRecipeCategory<ISmelterRecipe> category, IRecipeSlotsView slots,
							 GuiGraphicsExtractor graphics, double mouseX, double mouseY) {
				drewSmelter = true;
			}
		});
	}

	public static void open(Minecraft mc, GuiSmelter screen, int x) {
		if (!ready() || mc.gui.screen() != screen) throw new AssertionError("No active JEI smelter");
		if (x != 80 && x != 115 && x != 95) throw new IllegalArgumentException("Unexpected target x=" + x);
		int y = x == 95 ? 57 : 40;
		int w = x == 80 ? 11 : 16;
		int h = x == 95 ? 16 : 15;
		var helper = runtime.getScreenHelper();
		var target = helper.getGuiClickableArea(screen, x + w / 2.0, y + h / 2.0)
			.findFirst().orElseThrow(() -> new AssertionError("No JEI target x=" + x));
		var area = target.getArea();
		if (area.getX() != x || area.getY() != y || area.getWidth() != w || area.getHeight() != h) {
			throw new AssertionError("Incorrect JEI smelter area x=" + x + " area=" + area);
		}
		if (helper.getGuiClickableArea(screen, 103, 47).findAny().isPresent()) {
			throw new AssertionError("JEI overlaps the preview");
		}
		drewSmelter = false;
		target.onClick(runtime.getJeiHelpers().getFocusFactory(), runtime.getRecipesGui());
	}

	public static boolean shown(Minecraft mc, GuiSmelter screen) {
		if (!ready() || !drewSmelter) return false;
		var recipes = runtime.getRecipesGui();
		return mc.gui.screen() == recipes && recipes.getParentScreen().orElse(null) == screen;
	}

	public static void back(Minecraft mc) {
		var recipes = runtime.getRecipesGui();
		if (mc.gui.screen() != recipes || !(recipes.getParentScreen().orElse(null) instanceof GuiSmelter parent)) {
			throw new AssertionError("JEI lost the smelter parent");
		}
		mc.gui.screen().onClose();
		if (mc.gui.screen() != parent) throw new AssertionError("JEI did not return to the original smelter");
	}
}
