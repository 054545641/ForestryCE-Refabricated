package forestry.fabric.test;

import forestry.Forestry;
import forestry.apiculture.compat.ApicultureJeiPlugin;
import forestry.apiculture.compat.MutationDisplay;
import forestry.api.core.genetics.ForestrySpeciesTypes;
import forestry.api.core.genetics.alleles.BeeChromosomes;
import forestry.api.core.genetics.alleles.TreeChromosomes;
import forestry.api.arboriculture.genetics.TreeLifeStage;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import forestry.api.core.fluids.FluidUnits;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.IProduct;
import forestry.api.core.Product;
import forestry.core.content.analyzer.PortableAnalyzerScreen;
import forestry.core.content.machines.recipes.CentrifugeRecipe;
import forestry.api.core.machines.IForestryRecipe;
import forestry.api.core.machines.ISmelterRecipe;
import forestry.api.core.machines.IVariableFermentable;
import forestry.core.content.machines.recipes.FermenterRecipe;
import forestry.core.content.machines.gui.GuiSmelter;
import forestry.core.platform.fluids.ForestryFluids;
import forestry.core.platform.recipes.jei.ForestryRecipeType;
import forestry.core.platform.util.JeiUtil;
import forestry.core.platform.util.SpeciesUtil;
import mezz.jei.api.IModPlugin;
import mezz.jei.api.constants.RecipeTypes;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.recipe.RecipeIngredientRole;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.recipe.category.extensions.IRecipeCategoryDecorator;
import mezz.jei.api.recipe.types.IRecipeType;
import mezz.jei.api.registration.IAdvancedRegistration;
import mezz.jei.api.runtime.IJeiRuntime;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;
import net.fabricmc.fabric.api.recipe.v1.ingredient.DefaultCustomIngredients;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.material.Fluids;
import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class F1JeiProbe implements IModPlugin {
    private static IJeiRuntime runtime;
    private static int smelterDraws;

    @Override public Identifier getPluginUid() { return F1RegistrationTests.id("f1_test"); }
    @Override public void onRuntimeAvailable(IJeiRuntime available) { runtime = available; }
    @Override public void onRuntimeUnavailable() { runtime = null; }
    public static boolean isReady() { return runtime != null; }

    static void checkAnalyzerIngredient(PortableAnalyzerScreen screen, int x, int y, ItemStack expected) {
        var found = runtime.getScreenHelper().getClickableIngredientUnderMouse(screen, x + 8, y + 8)
            .filter(ingredient -> ingredient.getTypedIngredient().getItemStack()
                .filter(stack -> ItemStack.isSameItemSameComponents(stack, expected)).isPresent())
            .findFirst().orElseThrow(() -> new AssertionError("JEI did not find " + expected));
        var area = found.getArea();
        require(area.getX() == x && area.getY() == y && area.getWidth() == 16 && area.getHeight() == 16,
            "JEI ingredient hitbox is offset from " + expected);
    }

    static boolean showingAnalyzerRecipes(PortableAnalyzerScreen parent) {
        var recipes = runtime.getRecipesGui();
        return Minecraft.getInstance().gui.screen() == recipes && recipes.getParentScreen().orElse(null) == parent;
    }

    @Override
    public void registerAdvanced(IAdvancedRegistration registration) {
        registration.addRecipeCategoryDecorator(ForestryRecipeType.SMELTER, new IRecipeCategoryDecorator<ISmelterRecipe>() {
            @Override
            public void draw(ISmelterRecipe recipe, IRecipeCategory<ISmelterRecipe> category, IRecipeSlotsView slots,
                             GuiGraphicsExtractor graphics, double mouseX, double mouseY) {
                smelterDraws++;
            }
        });
    }

    static void checkSmelterArea(GuiSmelter screen, int x, int y, int width, int height) {
        var helper = runtime.getScreenHelper();
        var area = helper.getGuiClickableArea(screen, x, y).findFirst().orElseThrow().getArea();
        require(area.getX() == x && area.getY() == y && area.getWidth() == width && area.getHeight() == height,
            "Wrong JEI smelter click area at " + x + ", " + y);
        require(helper.getGuiClickableArea(screen, 103, 47).findAny().isEmpty(), "JEI click area covers the preview slot");
        smelterDraws = 0;
    }

    static boolean showingSmelterRecipes(GuiSmelter parent) {
        var recipes = runtime.getRecipesGui();
        return Minecraft.getInstance().gui.screen() == recipes && recipes.getParentScreen().orElse(null) == parent && smelterDraws > 0;
    }

    public static void verifyGeneticIngredients() {
        var stacks = runtime.getIngredientManager().getAllItemStacks();
        F3WorldTests.verifyGeneticVariants(stacks, forestry.core.platform.util.SpeciesUtil.BEE_TYPE.get(), "JEI bees");
        F3WorldTests.verifyGeneticVariants(stacks, forestry.core.platform.util.SpeciesUtil.TREE_TYPE.get(), "JEI trees");
        var butterflies = forestry.core.platform.util.SpeciesUtil.getButterflyTypeSafe();
        if (butterflies != null) F3WorldTests.verifyGeneticVariants(stacks, butterflies, "JEI butterflies");
        Forestry.LOGGER.info("FORESTRY_GENETIC_JEI_VERIFIED");
    }

    public static void verifyGeneticRefreshFromEmptyRegistry() {
        var items = forestry.api.IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypes().stream()
            .flatMap(type -> type.getLifeStages().stream()).map(stage -> stage.getItemForm()).collect(java.util.stream.Collectors.toSet());
        var ingredients = runtime.getIngredientManager();
        var previous = ingredients.getAllItemStacks().stream().filter(stack -> items.contains(stack.getItem())).toList();
        var unrelated = ingredients.getAllItemStacks().stream().filter(stack -> !items.contains(stack.getItem())).findFirst().orElseThrow().copy();
        if (!previous.isEmpty()) ingredients.removeIngredientsAtRuntime(VanillaTypes.ITEM_STACK, previous);
        F1RegistrationTests.require(ingredients.getAllItemStacks().stream().noneMatch(stack -> items.contains(stack.getItem())),
            "JEI empty initial scan fixture still contains genetic ingredients");
        var plugin = new ApicultureJeiPlugin();
        for (int refresh = 0; refresh < 2; refresh++) {
            plugin.onRuntimeAvailable(runtime);
            verifyGeneticIngredients();
            F1RegistrationTests.require(ingredients.getAllItemStacks().stream().anyMatch(stack -> ItemStack.isSameItemSameComponents(stack, unrelated)),
                "Genetic refresh removed an unrelated ingredient");
        }
        Forestry.LOGGER.info("FORESTRY_GENETIC_JEI_EMPTY_SCAN_VERIFIED treeSpecies={}", SpeciesUtil.TREE_TYPE.get().getSpeciesCount());
    }

    public static void showApatiteRecipe() {
        var recipes = runtime.getRecipeManager().createRecipeLookup(RecipeTypes.CRAFTING).get()
            .filter(recipe -> recipe.id().identifier().equals(F1RegistrationTests.id("apatite_block"))).toList();
        F1RegistrationTests.require(recipes.size() == 1, "JEI must expose the Forestry apatite compression recipe");
        runtime.getIngredientFilter().setFilterText("@forestry");
        runtime.getRecipesGui().showRecipes(runtime.getRecipeManager().getRecipeCategory(RecipeTypes.CRAFTING), recipes, List.of());
        Forestry.LOGGER.info("FORESTRY_F2_JEI_RECIPE_VERIFIED forestry:apatite_block");
    }

    public static List<String> forestryCategories() {
        return runtime.getRecipeManager().createRecipeCategoryLookup().get()
            .map(category -> category.getRecipeType().getUid()).filter(id -> id.getNamespace().equals("forestry"))
            .map(Identifier::getPath).sorted().toList();
    }

    public static <Recipe> void showForestryCategory(String name) {
        @SuppressWarnings("unchecked")
        var type = (mezz.jei.api.recipe.types.IRecipeType<Recipe>) runtime.getRecipeManager().getRecipeType(F1RegistrationTests.id(name)).orElseThrow();
        var recipes = runtime.getRecipeManager().createRecipeLookup(type).get().toList();
        F1RegistrationTests.require(!recipes.isEmpty(), "Empty Forestry JEI category: " + name);
        var category = runtime.getRecipeManager().getRecipeCategory(type);
        for (var recipe : recipes) {
            F1RegistrationTests.require(runtime.getRecipeManager().createRecipeLayoutDrawable(category, recipe,
                runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).isPresent(), "Invalid JEI layout in " + name);
        }
        Forestry.LOGGER.info("FORESTRY_F3_JEI_LAYOUTS_VERIFIED category={} recipes={}", name, recipes.size());
        runtime.getRecipesGui().showRecipes(runtime.getRecipeManager().getRecipeCategory(type), recipes, List.of());
    }

    public static void verifyMutationLayouts(int worldValue) {
        var manager = runtime.getRecipeManager();
        var focuses = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
        P33MutationTests.expectedCounts().forEach((species, count) -> {
            var id = forestry.core.platform.util.ModUtil.withSuffix(species, "_mutations");
            var type = manager.getRecipeType(id, MutationDisplay.class);
            if (count == 0) {
                require(type.isEmpty(), "JEI loaded butterfly mutations without the module");
                return;
            }
            var category = manager.getRecipeCategory(type.orElseThrow());
            var recipes = manager.createRecipeLookup(type.orElseThrow()).get().toList();
            boolean extra = worldValue != 0 && species.equals(ForestrySpeciesTypes.BEE);
            require(recipes.size() == count + (extra ? 1 : 0), "Stale JEI mutation count for " + id + ": " + recipes.size());
            int custom = 0;
            for (var recipe : recipes) {
                var layout = manager.createRecipeLayoutDrawable(category, recipe, focuses).orElseThrow().getRecipeSlotsView();
                var inputs = layout.getSlotViews(RecipeIngredientRole.INPUT);
                var outputs = layout.getSlotViews(RecipeIngredientRole.OUTPUT);
                require(inputs.size() == 2 && outputs.size() == 1, "Mutation layout lost a parent or result in " + id);
                var result = IIndividualHandlerItem.getIndividual(outputs.getFirst().getDisplayedItemStack().orElseThrow());
                require(result != null, "Missing mutation result genome in " + id);
                if (result.getSpecies().id().equals(F1RegistrationTests.id("lifecycle_test_bee"))) {
                    custom++;
                    R2MutationTests.checkCustomResult(result.getGenome(), worldValue);
                    require(result.getGenome().getActiveValue(BeeChromosomes.FERTILITY) == (worldValue == 22 ? 3 : 4),
                        "JEI showed the default genome instead of the mutation result alleles");
                }
            }
            require(custom == (extra ? 1 : 0), "Missing or duplicate data pack mutation in JEI: " + id);
        });
    }

    private static boolean checkedAddonProducts;

    public static void verifyProductLayouts() {
        if (!checkedAddonProducts) {
            checkedAddonProducts = true;
            verifyCentrifugeAddons();
        }
        var key = forestry.core.platform.util.ModUtil.withSuffix(ForestrySpeciesTypes.BEE, "_products");
        verifyBeeProducts(runtime.getRecipeManager().getRecipeType(key).orElseThrow());
    }

    private static <R> void verifyBeeProducts(IRecipeType<R> type) {
        var manager = runtime.getRecipeManager();
        var category = manager.getRecipeCategory(type);
        var focuses = runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup();
        var id = F1RegistrationTests.id("lifecycle_test_bee");
        var expected = SpeciesUtil.BEE_TYPE.get().getAllSpecies().stream().filter(bee -> bee.id().equals(id)).findFirst();
        var actual = new java.util.ArrayList<List<Item>>();
        for (var recipe : manager.createRecipeLookup(type).get().toList()) {
            var slots = manager.createRecipeLayoutDrawable(category, recipe, focuses).orElseThrow().getRecipeSlotsView();
            var stack = slots.getSlotViews(RecipeIngredientRole.INPUT).getFirst().getDisplayedItemStack().orElseThrow();
            var bee = IIndividualHandlerItem.getIndividual(stack);
            var outputs = slots.getSlotViews(RecipeIngredientRole.OUTPUT).stream()
                .map(slot -> slot.getDisplayedItemStack().orElse(ItemStack.EMPTY).getItem()).toList();
            if ((bee != null && bee.getSpecies().id().equals(id)) || outputs.contains(Items.DISC_FRAGMENT_5)
                || outputs.contains(Items.HEART_OF_THE_SEA)) actual.add(outputs);
        }
        var wanted = expected.map(bee -> bee.getDefaultGenome().getActiveValue(BeeChromosomes.FERTILITY) == 4
            ? List.of(Items.HEART_OF_THE_SEA, Items.NETHER_STAR) : List.of(Items.ECHO_SHARD, Items.DISC_FRAGMENT_5)).stream().toList();
        Forestry.LOGGER.info("FORESTRY_JEI_BEE_PRODUCTS expected={} actual={} matches={}", wanted, actual, wanted.equals(actual));
        require(wanted.equals(actual), "Stale or duplicate JEI product and specialty page " + actual + ", expected " + wanted);
    }

    private static void verifyCentrifugeAddons() {
        var manager = runtime.getRecipeManager();
        var type = ForestryRecipeType.CENTRIFUGE;
        var category = manager.getRecipeCategory(type);
        for (int size : List.of(0, 1, 9, 10)) {
            var recipe = new CentrifugeRecipe(Identifier.parse("forestrylifecycletest:extension_" + size), 1,
                Ingredient.of(Items.ECHO_SHARD), List.of(Product.of(Items.DIAMOND))) {
                @Override public List<IProduct> getAllProducts() {
                    return java.util.Collections.nCopies(size, Product.of(Items.DIAMOND));
                }
            };
            manager.addRecipes(type, List.of(recipe));
            boolean visible = manager.createRecipeLookup(type).get().anyMatch(value -> value == recipe);
            try {
                long outputs = visible ? manager.createRecipeLayoutDrawable(category, recipe,
                    runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).orElseThrow().getRecipeSlotsView()
                    .getSlotViews(RecipeIngredientRole.OUTPUT).stream().filter(slot -> slot.getDisplayedItemStack().isPresent()).count() : 0;
                Forestry.LOGGER.info("FORESTRY_JEI_CENTRIFUGE_ADDON declared={} visible={} outputs={}", size, visible, outputs);
                require(visible == (size == 1 || size == 9) && outputs == (visible ? size : 0),
                    "JEI displayed an invalid or truncated centrifuge extension with " + size + " products");
            } finally {
                if (visible) manager.hideRecipes(type, List.of(recipe));
            }
        }
    }

    public static void verifySmelterOutput(Identifier id, ItemStack expected) {
        // The lifecycle pack removes and restores the alloy and fluid output tags together.
        verifySqueezerOutput(!expected.isEmpty());
        verifyAlternativesAfterReload(expected.isEmpty());
        var type = forestry.core.platform.recipes.jei.ForestryRecipeType.SMELTER;
        var manager = runtime.getRecipeManager();
        var recipes = manager.createRecipeLookup(type).get().filter(recipe -> recipe.getId().equals(id)).toList();
        F1RegistrationTests.require(recipes.size() == (expected.isEmpty() ? 0 : 1),
            "JEI has " + recipes.size() + " smelter recipes for " + id + ", expected output " + expected);
        if (expected.isEmpty()) return;
        var layout = manager.createRecipeLayoutDrawable(manager.getRecipeCategory(type), recipes.getFirst(),
            runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).orElseThrow();
        var outputs = layout.getRecipeSlotsView().getSlotViews(mezz.jei.api.recipe.RecipeIngredientRole.OUTPUT);
        F1RegistrationTests.require(outputs.size() == 1 && ItemStack.matches(outputs.getFirst().getDisplayedItemStack().orElseThrow(), expected),
            "JEI smelter output differs from the server for " + id);
    }

    private static void verifyAlternativesAfterReload(boolean active) {
        var manager = runtime.getRecipeManager();
        String alloy = "forestrylifecycletest:zz_n10_alloy";
        String press = "forestrylifecycletest:zz_n10_press";
        String ferment = "forestrylifecycletest:zz_n10_ferment";
        if (active) {
            var fluids = runtime.getJeiHelpers().getPlatformFluidHelper().getFluidIngredientType();
            var named = new ItemStack(Items.DIAMOND, 3);
            named.set(DataComponents.CUSTOM_NAME, net.minecraft.network.chat.Component.literal("Component alloy"));
            for (String id : List.of("forestrylifecycletest:n11_exact", "forestrylifecycletest:n11_fabric")) {
                require(ItemStack.matches(output(machineLayout(ForestryRecipeType.SMELTER, id)), named),
                    "JEI alloy output lost the custom name: " + id);
            }
            Forestry.LOGGER.info("FORESTRY_JEI_ALLOY_COMPONENTS_VERIFIED exact=true fabric=true");
            require(ItemStack.matches(output(machineLayout(ForestryRecipeType.SMELTER, alloy)), new ItemStack(Items.EMERALD, 3)),
                "JEI selected the wrong alternative alloy");
            require(fluidSlot(machineLayout(ForestryRecipeType.SQUEEZER, press), RecipeIngredientRole.OUTPUT, fluids)
                .equals(List.of(ForestryFluids.BIOMASS.getFluid(125))), "JEI selected the wrong alternative press output");
            require(fluidSlot(machineLayout(ForestryRecipeType.FERMENTER, ferment), RecipeIngredientRole.OUTPUT, fluids)
                .equals(List.of(ForestryFluids.BIOMASS.getFluid(300))), "JEI selected the wrong alternative fermentation yield");
        } else {
            require(manager.createRecipeLookup(ForestryRecipeType.SMELTER).get().noneMatch(r -> r.getId().toString().equals(alloy))
                && manager.createRecipeLookup(ForestryRecipeType.SQUEEZER).get().noneMatch(r -> r.getId().toString().equals(press))
                && manager.createRecipeLookup(ForestryRecipeType.FERMENTER).get().noneMatch(r -> r.getId().toString().equals(ferment)),
                "JEI retained alternative outputs from a different recipe set");
        }
        Forestry.LOGGER.info("FORESTRY_N10_JEI_VERIFIED alternatives={}", active);
    }

    private static void verifySqueezerOutput(boolean available) {
        var id = R11SqueezerTests.RECIPE;
        var holder = forestry.core.platform.util.RecipeUtils.getRecipe(id);
        var expected = available ? ForestryFluids.SHORT_MEAD.getFluid(125) : FluidVolume.EMPTY;
        require(holder != null && holder.value() instanceof forestry.api.core.machines.ISqueezerRecipe recipe
            && recipe.getFluidOutput().createFluidVolume().equals(expected), "Synchronized squeezer recipe or product changed: " + id);
        var type = ForestryRecipeType.SQUEEZER;
        var visible = runtime.getRecipeManager().createRecipeLookup(type).get().filter(recipe -> recipe.getId().equals(id)).count();
        require(visible == (available ? 1 : 0), "JEI showed " + visible + " recipes for " + id + " with " + expected);
        if (available) {
            var layout = machineLayout(type, id.toString());
            var fluidType = runtime.getJeiHelpers().getPlatformFluidHelper().getFluidIngredientType();
            require(fluidSlot(layout, RecipeIngredientRole.OUTPUT, fluidType).equals(List.of(expected)),
                "JEI squeezer did not show the maximum fluid output");
        }
        Forestry.LOGGER.info("FORESTRY_R11_JEI_VERIFIED visible={} droplets={}", visible, expected.amount());
    }

    private static <R extends IForestryRecipe> IRecipeSlotsView machineLayout(IRecipeType<R> type, String key) {
        var id = Identifier.parse(key);
        var manager = runtime.getRecipeManager();
        var matches = manager.createRecipeLookup(type).get().filter(recipe -> recipe.getId().equals(id)).toList();
        require(matches.size() == 1, "Expected one JEI layout for " + key + ", got " + matches.size());
        return manager.createRecipeLayoutDrawable(manager.getRecipeCategory(type), matches.getFirst(),
            runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).orElseThrow().getRecipeSlotsView();
    }

    private static <T> List<FluidVolume> fluidSlot(IRecipeSlotsView slots, RecipeIngredientRole role, IIngredientType<T> type) {
        var tanks = slots.getSlotViews(role).stream().map(slot -> slot.getIngredients(type).toList())
            .filter(values -> !values.isEmpty()).toList();
        require(tanks.size() == 1, "Expected a single " + role + " fluid tank in the JEI layout");
        var ingredients = runtime.getIngredientManager();
        var helper = ingredients.getIngredientHelper(type);
        var codec = ingredients.getIngredientCodec(type);
        var ops = Minecraft.getInstance().level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        // Fabric JEI encodes the normalized variant. Quantity belongs to the individual slot ingredient.
        return tanks.getFirst().stream().map(value -> new FluidVolume(
            FluidVariant.CODEC.parse(ops, codec.encodeStart(ops, value).getOrThrow()).getOrThrow(),
            helper.getAmount(value))).toList();
    }

    private static void verifyAlternatives(IRecipeSlotsView layout, int milliBuckets, boolean withQuality) {
        var type = runtime.getJeiHelpers().getPlatformFluidHelper().getFluidIngredientType();
        var fluids = fluidSlot(layout, RecipeIngredientRole.INPUT, type);
        require(fluids.size() == 2 && fluids.stream().anyMatch(ForestryFluids.EXPERIENCE::is)
            && fluids.stream().anyMatch(ForestryFluids.SHORT_MEAD::is), "JEI lost a fluid alternative: " + fluids);
        for (var fluid : fluids) {
            require(fluid.amount() == FluidUnits.fromMilliBuckets(milliBuckets), "Wrong JEI batch amount: " + fluid);
            var quality = fluid.variant().get(DataComponents.CUSTOM_DATA);
            require(withQuality ? quality != null && quality.copyTag().getIntOr("quality", -1) == 2 : quality == null,
                "Wrong JEI fluid components: " + fluid);
        }
    }

    private static ItemStack output(IRecipeSlotsView layout) {
        var slots = layout.getSlotViews(RecipeIngredientRole.OUTPUT);
        require(slots.size() == 1, "Expected one JEI item output");
        return slots.getFirst().getDisplayedItemStack().orElseThrow();
    }

    static void verifyBogEarthLayouts() {
        var manager = runtime.getRecipeManager();
        var fluids = runtime.getJeiHelpers().getPlatformFluidHelper().getFluidIngredientType();
        var bogEarth = forestry.core.features.CoreTerrain.BOG_EARTH.item();
        var crafting = manager.createRecipeLookup(RecipeTypes.CRAFTING).get()
            .filter(recipe -> recipe.id().identifier().getNamespace().equals("forestry")
                && recipe.id().identifier().getPath().startsWith("bog_earth_mud_")).toList();
        require(crafting.size() == 4, "Expected four JEI mud crafting recipes");
        for (var recipe : crafting) {
            var layout = manager.createRecipeLayoutDrawable(manager.getRecipeCategory(RecipeTypes.CRAFTING), recipe,
                runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).orElseThrow().getRecipeSlotsView();
            boolean bucket = recipe.id().identifier().equals(F1RegistrationTests.id("bog_earth_mud_bucket"));
            require(ItemStack.matches(output(layout), new ItemStack(bogEarth, bucket ? 9 : 12)), "Wrong JEI yield for " + recipe.id());
            require(layout.getSlotViews(RecipeIngredientRole.INPUT).stream().flatMap(slot -> slot.getIngredients(VanillaTypes.ITEM_STACK))
                .anyMatch(stack -> bucket ? stack.is(Items.WATER_BUCKET) : forestry.core.platform.item.FluidContainerItem.getContained(stack)
                    .equals(FluidVolume.milliBuckets(Fluids.WATER, 1000))), "Missing full water container for " + recipe.id());
        }
        for (boolean mud : new boolean[]{false, true}) {
            var path = mud ? "forestry:carpenter/bog_earth_mud" : "forestry:carpenter/bog_earth";
            var layout = machineLayout(ForestryRecipeType.CARPENTER, path);
            var material = mud ? Items.MUD : Items.SAND;
            var slot = layout.getSlotViews().stream().filter(s -> s.getSlotName().filter("forestry_crafting_1"::equals).isPresent())
                .findFirst().orElseThrow();
            require(slot.getIngredients(VanillaTypes.ITEM_STACK).anyMatch(stack -> stack.is(material)), "Wrong JEI input for " + path);
            require(ItemStack.matches(output(layout), new ItemStack(bogEarth, mud ? 16 : 12)), "Wrong JEI output for " + path);
            require(fluidSlot(layout, RecipeIngredientRole.INPUT, fluids).equals(List.of(FluidVolume.milliBuckets(Fluids.WATER, 1000))),
                "Wrong JEI carpenter water cost for " + path);
        }
        var moistener = machineLayout(ForestryRecipeType.MOISTENER, "forestry:moistener/mud");
        require(moistener.getSlotViews(RecipeIngredientRole.INPUT).stream().flatMap(s -> s.getIngredients(VanillaTypes.ITEM_STACK))
            .anyMatch(stack -> stack.is(Items.DIRT)), "Missing dirt input in JEI");
        require(moistener.getSlotViews(RecipeIngredientRole.OUTPUT).stream().flatMap(s -> s.getIngredients(VanillaTypes.ITEM_STACK))
            .anyMatch(stack -> ItemStack.matches(stack, new ItemStack(Items.MUD))), "Missing mud output in JEI");
        require(fluidSlot(moistener, RecipeIngredientRole.INPUT, fluids).equals(List.of(FluidVolume.milliBuckets(Fluids.WATER, 250))),
            "Wrong JEI moistener water cost at full speed");
        var carpenters = manager.createRecipeLookup(ForestryRecipeType.CARPENTER).get()
            .filter(recipe -> recipe.getId().getPath().startsWith("carpenter/bog_earth")).toList();
        runtime.getRecipesGui().showRecipes(manager.getRecipeCategory(ForestryRecipeType.CARPENTER), carpenters, List.of());
        Forestry.LOGGER.info("FORESTRY_BOG_EARTH_JEI_PASSED");
    }

    private static void verifyShapeless(IRecipeSlotsView layout, Item second, ItemStack result) {
        var grid = JeiUtil.getCraftingItems(layout).stream().filter(stack -> !stack.isEmpty()).toList();
        require(grid.size() == 2 && grid.stream().anyMatch(stack -> stack.is(Items.ECHO_SHARD))
            && grid.stream().anyMatch(stack -> stack.is(second)), "Invalid shapeless JEI ghost grid: " + grid);
        require(ItemStack.matches(output(layout), result), "Incorrect shapeless JEI output, expected " + result);
    }

    private static void verifyFermenterYields() {
        var type = ForestryRecipeType.FERMENTER;
        var fluids = runtime.getJeiHelpers().getPlatformFluidHelper().getFluidIngredientType();
        var manager = runtime.getRecipeManager();
        var low = machineLayout(type, "forestrylifecycletest:r12_jei_fractional");
        verifyAlternatives(low, 250, false);
        require(fluidSlot(low, RecipeIngredientRole.OUTPUT, fluids).equals(List.of(ForestryFluids.BIOMASS.getFluid(3))),
            "250 mB at 0.01 must yield 3 mB for a fresh batch");
        var zero = Identifier.parse("forestrylifecycletest:r12_jei_zero");
        require(forestry.core.platform.util.RecipeUtils.getRecipe(zero) != null
            && manager.createRecipeLookup(type).get().noneMatch(recipe -> recipe.getId().equals(zero)),
            "The zero-yield fixture must be synchronized but absent from JEI");
        for (var name : List.of("cactus", "cactus_honey")) {
            var layout = machineLayout(type, "forestry:fermenter/" + name);
            var input = name.equals("cactus") ? FluidVolume.milliBuckets(Fluids.WATER, 50) : ForestryFluids.HONEY.getFluid(50);
            var output = ForestryFluids.BIOMASS.getFluid(name.equals("cactus") ? 50 : 75);
            require(fluidSlot(layout, RecipeIngredientRole.INPUT, fluids).equals(List.of(input))
                && fluidSlot(layout, RecipeIngredientRole.OUTPUT, fluids).equals(List.of(output)), "Wrong built-in batch: " + name);
        }

        // Use an actual genome component so the layout must apply both multipliers before rounding.
        var species = SpeciesUtil.TREE_TYPE.get().getAllSpecies().stream()
            .max(java.util.Comparator.comparingDouble(tree -> tree.getDefaultGenome().getActiveValue(TreeChromosomes.SAPPINESS))).orElseThrow();
        var sapling = species.createStack(TreeLifeStage.SAPLING);
        float modifier = ((IVariableFermentable) sapling.getItem()).getFermentationModifier(sapling);
        require(modifier > 1, "Expected a high-sappiness sapling");
        var recipe = new FermenterRecipe(Identifier.parse("forestrylifecycletest:r12_jei_tree"),
            DefaultCustomIngredients.components(sapling), 250, 0.01f, ForestryFluids.BIOMASS.getFluid(), FluidVolume.milliBuckets(Fluids.WATER, 100));
        var layout = manager.createRecipeLayoutDrawable(manager.getRecipeCategory(type), recipe,
            runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).orElseThrow().getRecipeSlotsView();
        int expected = new java.math.BigDecimal("2.5").multiply(new java.math.BigDecimal(Float.toString(modifier)))
            .setScale(0, java.math.RoundingMode.HALF_UP).intValueExact();
        require(fluidSlot(layout, RecipeIngredientRole.OUTPUT, fluids).equals(List.of(ForestryFluids.BIOMASS.getFluid(expected))),
            "JEI rounded the base yield before applying the sapling modifier");
        Forestry.LOGGER.info("FORESTRY_R12_JEI_VERIFIED fractional=3 zeroHidden=true cactus=50 honey=75 modifier={} tree={}", modifier, expected);
    }

    public static void verifyP32MachineLayouts() {
        verifyFermenterYields();
        var still = machineLayout(ForestryRecipeType.STILL, "forestrylifecycletest:p32_still");
        verifyAlternatives(still, 21, false);
        var fluidType = runtime.getJeiHelpers().getPlatformFluidHelper().getFluidIngredientType();
        require(fluidSlot(still, RecipeIngredientRole.OUTPUT, fluidType).equals(List.of(ForestryFluids.BIO_ETHANOL.getFluid(12))),
            "JEI still output must include all three steps");
        var fermenter = machineLayout(ForestryRecipeType.FERMENTER, "forestrylifecycletest:p32_fermenter");
        verifyAlternatives(fermenter, 250, false);
        require(fluidSlot(fermenter, RecipeIngredientRole.OUTPUT, fluidType).equals(List.of(ForestryFluids.BIOMASS.getFluid(500))),
            "JEI fermentation output does not reflect the multiplier");
        var carpenter = machineLayout(ForestryRecipeType.CARPENTER, "forestrylifecycletest:p32_carpenter");
        verifyAlternatives(carpenter, 50, false);
        verifyShapeless(carpenter, Items.QUARTZ, new ItemStack(Items.EMERALD, 2));
        var empty = Identifier.parse("forestrylifecycletest:p32_empty_carpenter");
        require(runtime.getRecipeManager().createRecipeLookup(ForestryRecipeType.CARPENTER).get().noneMatch(recipe -> recipe.getId().equals(empty)),
            "JEI advertised a carpenter recipe with no valid fluid candidates");

        var shaped = machineLayout(ForestryRecipeType.FABRICATOR, "forestrylifecycletest:p32_fabricator");
        verifyAlternatives(shaped, 75, false);
        require(shaped.getSlotViews(RecipeIngredientRole.CRAFTING_STATION).stream().flatMap(slot -> slot.getItemStacks())
            .anyMatch(stack -> stack.is(Items.PRISMARINE_CRYSTALS)), "JEI dropped the smelting input for the second fluid");
        var unordered = machineLayout(ForestryRecipeType.FABRICATOR, "forestrylifecycletest:p32_unordered_fabricator");
        verifyAlternatives(unordered, 75, true);
        verifyShapeless(unordered, Items.PRISMARINE_SHARD, new ItemStack(Items.AMETHYST_SHARD, 3));
        require(unordered.getSlotViews(RecipeIngredientRole.CRAFTING_STATION).stream().flatMap(slot -> slot.getItemStacks())
            .noneMatch(stack -> stack.is(Items.PRISMARINE_CRYSTALS)), "JEI ignored the required smelting components");

        var boards = List.of("basic", "enhanced", "refined", "intricate");
        for (int tier = 0; tier < boards.size(); tier++) {
            var name = boards.get(tier);
            var board = output(machineLayout(ForestryRecipeType.CARPENTER, "forestry:carpenter/circuits/" + name));
            var data = board.get(DataComponents.CUSTOM_DATA);
            require(BuiltInRegistries.ITEM.getKey(board.getItem()).equals(F1RegistrationTests.id(name + "_circuit_board"))
                && board.getCount() == 1 && data != null && data.copyTag().getIntOr("T", -1) == tier,
                "Wrong JEI circuit board tier " + tier + ": " + board);
        }
        Forestry.LOGGER.info("FORESTRY_P32_JEI_VERIFIED fluidLayouts=5 shapeless=2 circuitBoards=4");
    }

    public static void transferCarpenter(net.minecraft.client.Minecraft client) {
        var type = forestry.core.platform.recipes.jei.ForestryRecipeType.CARPENTER;
        var category = runtime.getRecipeManager().getRecipeCategory(type);
        var recipe = runtime.getRecipeManager().createRecipeLookup(type).get().findFirst().orElseThrow();
        var layout = runtime.getRecipeManager().createRecipeLayoutDrawable(category, recipe,
            runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).orElseThrow();
        var menu = (forestry.core.content.machines.gui.ContainerCarpenter) client.player.containerMenu;
        var handler = runtime.getRecipeTransferManager().getRecipeTransferHandler(menu, category).orElseThrow();
        F1RegistrationTests.require(handler.transferRecipe(menu, recipe, layout.getRecipeSlotsView(), client.player, false, true) == null,
            "Real JEI carpenter transfer rejected");
    }

    public static void transferFabricator(net.minecraft.client.Minecraft client) {
        var type = forestry.core.platform.recipes.jei.ForestryRecipeType.FABRICATOR;
        var category = runtime.getRecipeManager().getRecipeCategory(type);
        var recipe = runtime.getRecipeManager().createRecipeLookup(type).get().findFirst().orElseThrow();
        var layout = runtime.getRecipeManager().createRecipeLayoutDrawable(category, recipe,
            runtime.getJeiHelpers().getFocusFactory().getEmptyFocusGroup()).orElseThrow();
        var menu = (forestry.core.content.machines.gui.ContainerFabricator) client.player.containerMenu;
        var handler = runtime.getRecipeTransferManager().getRecipeTransferHandler(menu, category).orElseThrow();
        F1RegistrationTests.require(handler.transferRecipe(menu, recipe, layout.getRecipeSlotsView(), client.player, false, true) == null,
            "Real JEI fabricator transfer rejected");
    }
}
