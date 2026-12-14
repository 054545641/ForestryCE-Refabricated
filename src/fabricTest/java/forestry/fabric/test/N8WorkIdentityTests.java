package forestry.fabric.test;

import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.machines.recipes.MoistenerRecipe;
import forestry.core.content.machines.recipes.StillRecipe;
import forestry.core.content.machines.tiles.TileCentrifuge;
import forestry.core.content.machines.tiles.TileMoistener;
import forestry.core.content.machines.tiles.TileStill;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.util.ValueIOUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluids;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;
import static forestry.fabric.test.F2MachineTests.machine;
import static forestry.fabric.test.F2MachineTests.place;

public final class N8WorkIdentityTests {
    private static RecipeHolder<?> holder(String path, Recipe<?> recipe) {
        return new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, Identifier.parse(path)), recipe);
    }

    private static void replace(RecipeHolder<?>... recipes) {
        RecipeManagers.replace(RecipeMap.create(List.of(recipes)));
    }

    private static CompoundTag save(GameTestHelper test, BlockEntity tile) {
        return tile.saveCustomOnly(test.getLevel().registryAccess());
    }

    private static void load(GameTestHelper test, BlockEntity tile, CompoundTag state) {
        ValueIOUtil.readTag(state, test.getLevel().registryAccess(), tile::loadCustomOnly);
    }

    @GameTest
    public void paidStepsStayWithTheFirstPathEvenWhenOnlySaved(GameTestHelper test) {
        TileStill original = machine(test, "still", 1);
        var water = FluidVolume.milliBuckets(Fluids.WATER, 36);
        original.getTankManager().getTank(0).setFluid(water);
        original.getEnergyManager().setEnergyStored(800);
        require(original.processWorkStep() && original.processWorkStep(), "Expected two paid steps");
        var legacy = save(test, original);
        legacy.remove("WorkRecipeType");
        var alias = Identifier.parse(legacy.getStringOr("WorkRecipe", ""));
        var first = holder("n8:first", new StillRecipe(alias, 4, water.withAmount(water.amount() / 4),
            FluidVolume.milliBuckets(Fluids.LAVA, 3)));
        var moved = holder("n8:moved", new StillRecipe(alias, 4, water.withAmount(water.amount() / 4),
            FluidVolume.milliBuckets(Fluids.LAVA, 5)));
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace();
            TileStill live = machine(test, "still", 2);
            load(test, live, legacy);
            replace(first, moved);
            require(legacy.equals(save(test, live)), "Ambiguous alias migrated");
            replace(first);
            try (var ignored = Transaction.openOuter()) {
                require(save(test, live).contains("WorkRecipeType"), "Simulated save could not bind the first path");
            }
            replace();
            require(legacy.equals(save(test, live)), "Parent abort retained the migration");
            replace(first);
            var migrated = save(test, live);
            require("n8:first".equals(migrated.getStringOr("WorkRecipe", "")) && migrated.contains("WorkRecipeType")
                && !migrated.contains("Buffer") && live.getWorkCounter() == 2, "Incorrect work-only migration");

            replace(moved);
            TileStill reopened = machine(test, "still", 3);
            load(test, reopened, migrated);
            for (TileStill tile : List.of(live, reopened)) {
                require(!tile.processWorkStep() && migrated.equals(save(test, tile)), "Another path took paid work");
            }
            replace(first);
            for (TileStill tile : List.of(live, reopened)) {
                require(tile.processWorkStep() && tile.processWorkStep() && tile.getWorkCounter() == 0
                    && tile.getEnergyManager().getEnergyStored() == 0 && tile.getTankManager().getTank(0).isEmpty()
                    && tile.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 12)),
                    "Paid still progress did not resume on its original path");
            }
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void attachedMachineBindsBeforeAnySaveOrUnpoweredStep(GameTestHelper test) {
        TileCentrifuge original = machine(test, "centrifuge", 1);
        original.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
        original.getEnergyManager().setEnergyStored(10000);
        require(original.processWorkStep() && original.getWorkCounter() == 1, "Expected paid centrifuge work");
        var legacy = save(test, original);
        legacy.remove("WorkRecipeType");
        var previous = RecipeManagers.getRecipeMap();
        var key = ResourceKey.create(Registries.RECIPE, Identifier.parse(legacy.getStringOr("WorkRecipe", "")));
        var recipe = previous.byKey(key).value();
        try {
            replace(holder("n8:first", recipe));
            TileCentrifuge tile = machine(test, "centrifuge", 2);
            load(test, tile, legacy);
            replace(holder("n8:moved", recipe));
            require(!tile.processWorkStep() && tile.getWorkCounter() == 1
                && "n8:first".equals(save(test, tile).getStringOr("WorkRecipe", "")), "Attached tile followed a moved alias");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    private static TileMoistener moistener(GameTestHelper test, int x) {
        return (TileMoistener) place(test.getLevel(), test.absolutePos(new BlockPos(x, 2, 1)), "moistener");
    }

    @GameTest
    public void moistenerSavePinsCompatibleProductAndTimeWithoutSpendingFuel(GameTestHelper test) {
        var original = moistener(test, 1);
        original.setItem(6, new ItemStack(Items.WHEAT, 2));
        original.setItem(11, new ItemStack(Items.AMETHYST_SHARD, 3));
        original.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 100));
        original.processWorkStep(2);
        original.processWorkStep(2);
        var legacy = save(test, original);
        legacy.remove("ActiveRecipeKey");
        var alias = Identifier.parse(legacy.getStringOr("ActiveRecipe", ""));
        var input = Ingredient.of(Items.AMETHYST_SHARD);
        var product = new ItemStack(Items.DIAMOND, 2);
        var first = holder("n8:first", new MoistenerRecipe(alias, input, product, 8));
        var moved = holder("n8:moved", new MoistenerRecipe(alias, input, product.copy(), 8));
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace();
            var live = moistener(test, 2);
            load(test, live, legacy);
            replace(holder("n8:wrong", new MoistenerRecipe(alias, input, new ItemStack(Items.EMERALD), 8)));
            require(legacy.equals(save(test, live)), "An incompatible product claimed the alias");
            replace(first);
            try (var ignored = Transaction.openOuter()) {
                require(save(test, live).getBooleanOr("ActiveRecipeKey", false), "Missing simulated moistener key");
            }
            replace();
            require(legacy.equals(save(test, live)), "Rolled-back moistener binding survived");
            replace(first);
            var migrated = save(test, live);
            require("n8:first".equals(migrated.getStringOr("ActiveRecipe", "")) && migrated.getBooleanOr("ActiveRecipeKey", false)
                && migrated.getIntOr("ProductionTime", 0) == 6, "Saving advanced or lost the moistener");
            replace(moved);
            var reopened = moistener(test, 3);
            load(test, reopened, migrated);
            for (var tile : List.of(live, reopened)) {
                tile.processWorkStep(2);
                require(migrated.equals(save(test, tile)), "A moved alias took over the moistener");
            }
            replace(first);
            for (var tile : List.of(live, reopened)) {
                tile.processWorkStep(2);
                tile.processWorkStep(4);
                require(ItemStack.matches(tile.getItem(10), product) && tile.getItem(11).getCount() == 2
                    && tile.getTankManager().getTank(0).getFluid().equals(FluidVolume.milliBuckets(Fluids.WATER, 97)),
                    "Resuming the moistener changed the cost or output");
            }
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }
}
