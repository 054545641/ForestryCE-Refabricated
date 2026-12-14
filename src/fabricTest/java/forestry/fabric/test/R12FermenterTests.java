package forestry.fabric.test;

import forestry.api.core.ForestryError;
import forestry.api.core.fluids.FluidUnits;
import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.machines.recipes.FermenterRecipe;
import forestry.core.content.machines.tiles.TileFermenter;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.util.ValueIOUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.material.Fluids;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;
import static forestry.fabric.test.F2MachineTests.abort;
import static forestry.fabric.test.F2MachineTests.machine;

public final class R12FermenterTests {
    private static final Identifier KEY = Identifier.parse("forestrylifecycletest:r12_fermenter");
    private static final String PROCESSED = "FermentationOutputProcessed";

    private static void install(float modifier) {
        var recipe = new FermenterRecipe(KEY, Ingredient.of(Items.AMETHYST_SHARD), 250, modifier,
            Fluids.LAVA, FluidVolume.milliBuckets(Fluids.WATER, 1));
        var holder = new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, KEY), recipe);
        RecipeManagers.replace(RecipeMap.create(List.of(holder)));
    }

    private static TileFermenter ready(GameTestHelper test, int x, Item fuel) {
        TileFermenter tile = machine(test, "fermenter", x);
        tile.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
        tile.setItem(1, new ItemStack(fuel, 2));
        tile.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 250));
        tile.getEnergyManager().setEnergyStored(4200);
        return tile;
    }

    private static CompoundTag save(GameTestHelper test, TileFermenter tile) {
        return tile.saveCustomOnly(test.getLevel().registryAccess());
    }

    private static TileFermenter reopen(GameTestHelper test, int x, CompoundTag tag) {
        TileFermenter tile = machine(test, "fermenter", x);
        ValueIOUtil.readTag(tag, test.getLevel().registryAccess(), tile::loadCustomOnly);
        return tile;
    }

    private static void advance(TileFermenter tile, int steps) {
        for (int i = 0; i < steps; i++) require(tile.processWorkStep(), "Unexpected fermentation pause at step " + i);
    }

    private static void blocked(GameTestHelper test, TileFermenter tile, ForestryError error) {
        var before = save(test, tile);
        require(!tile.processWorkStep() && tile.getErrorLogic().contains(error) && before.equals(save(test, tile)),
            "Blocked fermentation changed input, time, fuel or output carry: " + error);
    }

    private static void check(GameTestHelper test, TileFermenter tile, int remaining, int output) {
        var state = save(test, tile);
        require(tile.getTankManager().getTank(0).getAmount() == FluidUnits.fromMilliBuckets(remaining)
            && tile.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, output))
            && state.getIntOr("FermentationTime", -1) == remaining && tile.getWorkCounter() == (remaining == 0 ? 0 : 4)
            && tile.getItem(0).getCount() == 1 && tile.getItem(1).getCount() == 1 && tile.getEnergyManager().getEnergyStored() == 0,
            "Wrong paid batch state at " + remaining + " mB remaining and " + output + " mB expected");
        if (remaining == 0) require(!state.contains(PROCESSED) && !state.contains("ActiveRecipe"), "Completed batch retained carry");
    }

    @GameTest
    public void exactBatchRoundingIsIndependentOfFuelAndTailSize(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            install(0.01f);
            var coal = ready(test, 1, Items.COAL);
            var compost = ready(test, 2, BuiltInRegistries.ITEM.getValue(id("compost")));
            var fertilizer = ready(test, 3, BuiltInRegistries.ITEM.getValue(id("fertilizer")));
            // 250 * 0.01 = 2.5 mB. Compare each cumulative prefix against an independent table.
            verifyCycles(test, coal, 100, 1, 2, 3);
            verifyCycles(test, compost, 48, 0, 1, 1, 2, 2, 3);
            verifyCycles(test, fertilizer, 56, 1, 1, 2, 2, 3);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    private static void verifyCycles(GameTestHelper test, TileFermenter tile, int perCycle, int... cumulative) {
        advance(tile, 3);
        for (int i = 0; i < cumulative.length; i++) {
            advance(tile, 1);
            check(test, tile, Math.max(0, 250 - (i + 1) * perCycle), cumulative[i]);
        }
    }

    @GameTest
    public void zeroCyclesAndOneDropletShortCapacitySurviveRollbackAndRestart(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            install(0.004f);
            var first = ready(test, 1, Items.COAL);
            advance(first, 3);
            abort(test, first, () -> advance(first, 1));
            advance(first, 1);
            check(test, first, 150, 0);
            var state = save(test, first);
            require(state.getIntOr(PROCESSED, 0) == 100, "First zero-output cycle lost 0.4 mB of credit");
            var live = reopen(test, 2, state);
            var tank = live.getTankManager().getTank(1);
            var full = FluidVolume.milliBuckets(Fluids.LAVA, 1).withAmount(tank.getCapacity());
            long exact = full.amount() - FluidUnits.fromMilliBuckets(1);
            tank.setFluid(full.withAmount(exact + 1));
            blocked(test, live, ForestryError.NO_SPACE_TANK);
            tank.setFluid(full.withAmount(exact));
            require(live.hasWork(), "One mB of space should fit the next cumulative increment");
            tank.setFluid(full.withAmount(exact + 1));
            var blocked = save(test, live);
            require(!live.workCycle() && blocked.equals(save(test, live)), "Partial insertion leaked a paid cycle");
            tank.setFluid(full.withAmount(exact));
            abort(test, live, () -> advance(live, 1));
            advance(live, 1);
            var saved = save(test, live);
            require(tank.isFull() && saved.getIntOr(PROCESSED, 0) == 200, "Second cycle did not round 0.8 mB up to one");
            var tail = reopen(test, 3, saved);
            abort(test, tail, () -> advance(tail, 1));
            advance(tail, 1);
            require(tail.getTankManager().getTank(1).getFluid().equals(full) && tail.getTankManager().getTank(0).isEmpty()
                && tail.getWorkCounter() == 0 && !save(test, tail).contains(PROCESSED)
                && save(test, tail).getIntOr("FuelBurnTime", -1) == 2, "A zero-output tail must finish even with a full tank");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void oldPaidBatchStartsAccountingAtItsRemainingInput(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            install(0.006f);
            var seed = ready(test, 1, Items.COAL);
            advance(seed, 4);
            check(test, seed, 150, 1);
            var old = save(test, seed);
            old.remove(PROCESSED);
            var restored = reopen(test, 2, old);
            require(old.equals(save(test, restored)), "Loading an old signature invented historic credit");
            // The old cycle already paid 1 mB. The remaining 150 mB earn round(0.9) = 1 mB.
            advance(restored, 1);
            check(test, restored, 50, 2);
            var saved = save(test, restored);
            require(saved.getIntOr(PROCESSED, 0) == 100, "The old prefix was incorrectly counted a second time");
            var tail = reopen(test, 3, saved);
            advance(tail, 1);
            check(test, tail, 0, 2);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void unsignedOldTailCanFinishWithZeroAdditionalOutput(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            install(0.004f);
            var seed = ready(test, 1, Items.COAL);
            advance(seed, 5);
            // A P2 machine rounded both 100 mB cycles down independently, leaving no output.
            seed.getTankManager().getTank(1).setFluid(FluidVolume.EMPTY);
            var old = save(test, seed);
            old.remove(PROCESSED);
            old.remove("ActiveRecipeSignature");
            old.remove("ActiveRecipeKey");
            old.remove("WorkRecipeType");
            var restored = reopen(test, 2, old);
            advance(restored, 1);
            check(test, restored, 0, 0);
            var complete = save(test, restored);
            var reopened = reopen(test, 3, complete);
            require(!reopened.processWorkStep() && complete.equals(save(test, reopened)), "A completed old tail was issued twice");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void multiplierPrecisionAndImpossibleNewBatches(GameTestHelper test) {
        require(FermenterRecipe.outputMilliBuckets(250, 0.01f, 1) == 3
            && FermenterRecipe.outputMilliBuckets(250, 0.01f, 2) == 5
            && FermenterRecipe.outputMilliBuckets(250, 0.001f, 1) == 0
            && FermenterRecipe.outputMilliBuckets(Integer.MAX_VALUE, 2, 1) == 4294967294L,
            "Batch output rounded too early or narrowed the result to int");
        var previous = RecipeManagers.getRecipeMap();
        try {
            install(0.001f);
            var tile = ready(test, 1, Items.COAL);
            blocked(test, tile, ForestryError.NO_RECIPE);
            for (float invalid : new float[] {0, -1, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MAX_VALUE, 1.0e15f}) {
                require(FermenterRecipe.outputMilliBuckets(250, invalid, 1) < 0
                    && FermenterRecipe.outputMilliBuckets(250, 1, invalid) < 0, "Unsafe modifier " + invalid);
                install(invalid);
                blocked(test, tile, ForestryError.NO_RECIPE);
            }
            install(1);
            advance(tile, 4);
            check(test, tile, 150, 100);
            require(!save(test, tile).contains(PROCESSED), "An integer batch changed the old save shape");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }
}
