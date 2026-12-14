package forestry.fabric.test;

import com.mojang.serialization.Lifecycle;
import forestry.api.arboriculture.genetics.TreeLifeStage;
import forestry.api.core.FluidProduct;
import forestry.api.core.FluidProductType;
import forestry.api.core.ForestryError;
import forestry.api.core.IFluidProduct;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.genetics.alleles.TreeChromosomes;
import forestry.api.core.machines.CountedIngredient;
import forestry.api.core.machines.IVariableFermentable;
import forestry.core.content.machines.recipes.FermenterRecipe;
import forestry.core.content.machines.recipes.SmelterRecipe;
import forestry.core.content.machines.recipes.SqueezerContainerRecipe;
import forestry.core.content.machines.recipes.SqueezerRecipe;
import forestry.core.content.machines.tiles.TileFermenter;
import forestry.core.content.machines.tiles.TileSmelter;
import forestry.core.content.machines.tiles.TileSqueezer;
import forestry.core.features.CoreDataComponents;
import forestry.core.features.FluidsItems;
import forestry.core.platform.item.FluidContainerType;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.tile.TilePowered;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.material.Fluids;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

import static forestry.fabric.test.F1RegistrationTests.require;
import static forestry.fabric.test.F2MachineTests.abort;
import static forestry.fabric.test.F2MachineTests.machine;

public final class N10SelectionTests {
    private static final Identifier FIRST = Identifier.parse("n10:first");
    private static final Identifier SECOND = Identifier.parse("n10:second");

    private static RecipeHolder<?> holder(Identifier id, Recipe<?> recipe) {
        return new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, id), recipe);
    }

    private static void replace(RecipeHolder<?>... holders) {
        RecipeManagers.replace(RecipeMap.create(List.of(holders)));
    }

    private static void owner(TilePowered tile, Identifier key) {
        var state = tile.saveCustomOnly(tile.getLevel().registryAccess());
        require(key.toString().equals(state.getStringOr("WorkRecipe", "")), "Wrong recipe owner, expected " + key + " in " + state);
    }

    private static void paused(TilePowered tile) {
        var registries = tile.getLevel().registryAccess();
        var before = tile.saveCustomOnly(registries);
        require(!tile.processWorkStep() && before.equals(tile.saveCustomOnly(registries))
            && tile.getErrorLogic().contains(ForestryError.NO_RECIPE), "An unavailable owner lost or transferred paid work");
    }

    private static RecipeHolder<?> alloy(Identifier id, Item input, Ingredient output) {
        return holder(id, new SmelterRecipe(id, List.of(new CountedIngredient(Ingredient.of(input), 1)),
            new CountedIngredient(output, 1), 2));
    }

    private static Ingredient missingAlloy() {
        var tag = TagKey.create(Registries.ITEM, Identifier.parse("n10:missing"));
        var registry = new MappedRegistry<>(Registries.ITEM, Lifecycle.stable());
        registry.bindTags(Map.of(tag, List.of()));
        return Ingredient.of(registry.freeze().getOrThrow(tag));
    }

    @GameTest
    public void smelterPreviewAndPaidWorkUseTheSameOwner(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var first = alloy(FIRST, Items.AMETHYST_SHARD, Ingredient.of(Items.DIAMOND));
            var second = alloy(SECOND, Items.AMETHYST_SHARD, Ingredient.of(Items.EMERALD));
            replace(alloy(FIRST, Items.AMETHYST_SHARD, missingAlloy()), second);
            TileSmelter tile = machine(test, "smelter", 1);
            tile.setItem(0, new ItemStack(Items.AMETHYST_SHARD));
            tile.getEnergyManager().setEnergyStored(400);
            tile.refreshCraftPreview();
            require(tile.getCraftPreviewInventory().getItem(0).is(Items.EMERALD), "An empty tag hid the usable preview");
            require(tile.processWorkStep(), "An empty tag blocked the alternative alloy");
            owner(tile, SECOND);
            replace(first, alloy(SECOND, Items.AMETHYST_SHARD, missingAlloy()));
            paused(tile);
            require(tile.getCraftPreviewInventory().isEmpty(), "A fallback preview replaced the paid owner");
            replace(first);
            paused(tile);
            replace(first, second);
            abort(test, tile, () -> require(tile.processWorkStep(), "Could not simulate restored alloy"));
            require(tile.processWorkStep() && tile.getItem(0).isEmpty() && tile.getItem(10).is(Items.EMERALD)
                && tile.getEnergyManager().getEnergyStored() == 0, "Another recipe claimed the second paid step");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void replacingTheInputStillStartsFreshPaidWork(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace(alloy(FIRST, Items.AMETHYST_SHARD, Ingredient.of(Items.DIAMOND)),
                alloy(SECOND, Items.QUARTZ, Ingredient.of(Items.EMERALD)));
            TileSmelter tile = machine(test, "smelter", 1);
            tile.setItem(0, new ItemStack(Items.AMETHYST_SHARD));
            tile.getEnergyManager().setEnergyStored(600);
            require(tile.processWorkStep(), "First material did not start");
            tile.setItem(0, new ItemStack(Items.QUARTZ));
            require(tile.processWorkStep() && tile.getWorkCounter() == 1 && tile.getItem(10).isEmpty(), "A new material inherited credit");
            owner(tile, SECOND);
            require(tile.processWorkStep() && tile.getItem(10).is(Items.EMERALD) && tile.getEnergyManager().getEnergyStored() == 0,
                "Changing inputs did not select a new valid recipe");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    private static FluidVolume water(int amount) {
        return FluidVolume.milliBuckets(Fluids.WATER, amount);
    }

    private static RecipeHolder<?> fermenter(Identifier id, Ingredient input, float multiplier) {
        return holder(id, new FermenterRecipe(id, input, 250, multiplier, Fluids.LAVA, water(1)));
    }

    private static TileFermenter fermenter(GameTestHelper test, int x, ItemStack item) {
        TileFermenter tile = machine(test, "fermenter", x);
        tile.setItem(0, item);
        tile.setItem(1, new ItemStack(Items.COAL, 2));
        tile.getTankManager().getTank(0).setFluid(water(250));
        tile.getEnergyManager().setEnergyStored(4200);
        return tile;
    }

    @GameTest
    public void zeroYieldDoesNotShadowFreshOrStealPaidFermentation(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var item = Ingredient.of(Items.AMETHYST_SHARD);
            var first = fermenter(FIRST, item, 2);
            var second = fermenter(SECOND, item, 1);
            var unavailable = fermenter(SECOND, item, 0.001f);
            replace(fermenter(FIRST, item, 0.001f), second);
            var tile = fermenter(test, 1, new ItemStack(Items.AMETHYST_SHARD, 2));
            require(tile.processWorkStep(), "A zero-yield recipe hid the usable fermenter");
            owner(tile, SECOND);
            replace(first, unavailable);
            paused(tile);
            replace(first);
            paused(tile);
            replace(first, second);
            for (int i = 0; i < 3; i++) require(tile.processWorkStep(), "Could not resume paid fermentation");
            require(tile.getItem(0).getCount() == 1 && tile.getTankManager().getTank(0).getFluid().equals(water(150)),
                "The batch was not reserved exactly once");
            replace(first, unavailable);
            paused(tile);
            replace(first, second);
            abort(test, tile, () -> require(tile.processWorkStep(), "The reserved owner cannot simulate a cycle"));
            require(tile.processWorkStep() && tile.processWorkStep() && tile.getWorkCounter() == 0
                && tile.getEnergyManager().getEnergyStored() == 0 && tile.getItem(0).getCount() == 1 && tile.getItem(1).getCount() == 1
                && tile.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 250)),
                "Wrong yield, energy or items after restoring a paid batch");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void geneticSaplingCanMakeTheFirstRecipeViable(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var species = SpeciesUtil.TREE_TYPE.get().getAllSpecies().stream()
                .max(Comparator.comparingDouble(tree -> tree.getDefaultGenome().getActiveValue(TreeChromosomes.SAPPINESS))).orElseThrow();
            var sapling = species.createStack(TreeLifeStage.SAPLING);
            float modifier = ((IVariableFermentable) sapling.getItem()).getFermentationModifier(sapling);
            require(modifier >= 2, "Expected a sapling capable of producing at least half a mB");
            var item = Ingredient.of(Items.OAK_SAPLING, sapling.getItem());
            replace(fermenter(FIRST, item, 0.001f), fermenter(SECOND, item, 1));
            var ordinary = fermenter(test, 1, new ItemStack(Items.OAK_SAPLING));
            var genetic = fermenter(test, 2, sapling);
            for (int i = 0; i < 6; i++) {
                require(ordinary.processWorkStep() && genetic.processWorkStep(), "Sapling batch stalled");
                owner(ordinary, SECOND);
                owner(genetic, FIRST);
            }
            require(ordinary.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 250))
                && genetic.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, Math.round(0.25f * modifier))),
                "Selection ignored the real sapling's modifier");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    private static final class DynamicProduct implements IFluidProduct {
        boolean available = true;
        int rolls;

        @Override public FluidVolume createFluidVolume() {
            return available ? water(100) : FluidVolume.EMPTY;
        }
        @Override public FluidVolume createRandomFluidVolume(RandomSource random) {
            rolls++;
            return FluidVolume.EMPTY;
        }
        @Override public FluidProductType<?> type() {
            throw new UnsupportedOperationException("Runtime-only test product");
        }
    }

    private static RecipeHolder<?> squeezer(Identifier id, Item item, IFluidProduct product) {
        return holder(id, new SqueezerRecipe(id, 2, List.of(Ingredient.of(item)), product, new ItemStack(Items.DIAMOND), 1));
    }

    @GameTest
    public void dynamicPreviewReselectsWithoutReloadAndNeverRerollsAnEmptyResult(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var product = new DynamicProduct();
            var first = squeezer(FIRST, Items.NAUTILUS_SHELL, product);
            var second = squeezer(SECOND, Items.NAUTILUS_SHELL, FluidProduct.of(Fluids.LAVA, 50));
            replace(first, second);
            TileSqueezer tile = machine(test, "squeezer", 1);
            tile.setItem(0, new ItemStack(Items.NAUTILUS_SHELL, 2));
            tile.getEnergyManager().setEnergyStored(800);
            for (boolean available : List.of(true, false, true)) {
                product.available = available;
                require(tile.hasWork() && tile.getWorkCounter() == 0 && product.rolls == 0, "Preview sampled or cached a dynamic output");
                owner(tile, available ? FIRST : SECOND);
            }
            require(tile.processWorkStep(), "Could not pay the first step");
            product.available = false;
            paused(tile);
            replace(second, first);
            paused(tile);
            product.available = true;
            require(tile.processWorkStep() && tile.getTankManager().getTank(0).isEmpty() && product.rolls == 1
                && tile.getItem(0).getCount() == 1 && tile.getItem(9).getCount() == 1, "A legitimate empty roll triggered a fallback");
            replace(first, second);
            product.available = false;
            require(tile.processWorkStep(), "A missing representative blocked the next fresh batch");
            owner(tile, SECOND);
            abort(test, tile, () -> require(tile.processWorkStep(), "Fallback simulation failed"));
            require(tile.processWorkStep() && tile.getItem(0).isEmpty() && tile.getItem(9).getCount() == 2
                && tile.getTankManager().getTank(0).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 50))
                && tile.getEnergyManager().getEnergyStored() == 0 && product.rolls == 1, "Squeezer fallback spent the wrong resources");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void containerLookupKeepsTheFilledCheckAndPaidOwner(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var empty = FluidsItems.CONTAINERS.get(FluidContainerType.CAN).stack();
            var filled = empty.copy();
            filled.set(CoreDataComponents.FLUID_CONTENT.get(), water(1000));
            var descriptor = holder(FIRST, new SqueezerContainerRecipe(FIRST, empty, 2, new ItemStack(Items.DIAMOND), 1));
            var custom = new SqueezerContainerRecipe(SECOND, empty, 2, new ItemStack(Items.EMERALD), 1) {
                @Override public List<Ingredient> getInputs() { return List.of(Ingredient.of(empty.getItem())); }
                @Override public IFluidProduct getFluidOutput() { return FluidProduct.of(Fluids.WATER, 75); }
            };
            var second = holder(SECOND, custom);
            replace(descriptor);
            TileSqueezer tile = machine(test, "squeezer", 1);
            tile.setItem(0, filled);
            tile.getEnergyManager().setEnergyStored(400);
            require(RecipeUtils.getSqueezerContainerRecipeHolder(RecipeManagers.getRecipeMap(), filled) == descriptor,
                "Raw filled-container lookup lost the descriptor");
            paused(tile);
            replace(descriptor, second);
            tile.setItem(0, empty.copy());
            paused(tile);
            tile.setItem(0, filled);
            require(tile.processWorkStep(), "A descriptor hid a usable container recipe");
            owner(tile, SECOND);
            var ordinary = squeezer(Identifier.parse("n10:ordinary"), empty.getItem(), FluidProduct.of(Fluids.LAVA, 50));
            replace(ordinary, descriptor, holder(SECOND, new SqueezerContainerRecipe(SECOND, empty, 2, new ItemStack(Items.EMERALD), 1)));
            paused(tile);
            replace(ordinary, descriptor, second);
            abort(test, tile, () -> require(tile.processWorkStep(), "Paid container conversion could not roll back"));
            require(tile.processWorkStep() && tile.getItem(0).isEmpty() && tile.getItem(9).is(Items.EMERALD)
                && tile.getTankManager().getTank(0).getFluid().equals(water(75)) && tile.getEnergyManager().getEnergyStored() == 0,
                "An ordinary recipe stole a paid container batch");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }
}
