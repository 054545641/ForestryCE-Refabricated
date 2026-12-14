package forestry.fabric.test;

import com.mojang.serialization.JsonOps;
import forestry.api.core.FluidProduct;
import forestry.api.core.fluids.FluidTemplate;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.machines.CountedIngredient;
import forestry.core.content.machines.recipes.SmelterRecipe;
import forestry.core.content.machines.recipes.SqueezerRecipe;
import forestry.core.content.machines.tiles.TileSmelter;
import forestry.core.content.machines.tiles.TileSqueezer;
import forestry.core.features.CoreDataComponents;
import forestry.core.features.FluidsItems;
import forestry.core.platform.item.FluidContainerType;
import forestry.core.platform.recipes.ExactComponentIngredient;
import forestry.core.platform.recipes.FluidContainerIngredient;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.util.InventoryCrafting;
import forestry.core.platform.util.ValueIOUtil;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.recipe.v1.ingredient.DefaultCustomIngredients;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.material.Fluids;

import java.util.Arrays;
import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;
import static forestry.fabric.test.F2MachineTests.abort;
import static forestry.fabric.test.F2MachineTests.machine;

public final class AlloyCompatibilityTests {
    private static final Identifier KEY = Identifier.parse("forestrylifecycletest:component_alloy");

    private static void install(Recipe<?> recipe) {
        RecipeManagers.replace(RecipeMap.create(List.of(new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, KEY), recipe))));
    }

    private static CountedIngredient iron(int count) {
        return new CountedIngredient(Ingredient.of(Items.IRON_INGOT), count);
    }

    private static CountedIngredient either(int count) {
        return new CountedIngredient(Ingredient.of(Items.IRON_INGOT, Items.GOLD_INGOT), count);
    }

    private static SmelterRecipe alloy(List<CountedIngredient> inputs) {
        return new SmelterRecipe(KEY, inputs, new CountedIngredient(Ingredient.of(Items.DIAMOND), 1), 2);
    }

    @GameTest
    public void explicitComponentsSurviveJsonWirePreviewAndProduction(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var named = new ItemStack(Items.DIAMOND);
            named.set(DataComponents.CUSTOM_NAME, Component.literal("Component alloy"));
            verifyOutput(test, 1, DefaultCustomIngredients.components(named), named.copyWithCount(3));
            verifyOutput(test, 2, new ExactComponentIngredient(ItemStackTemplate.fromNonEmptyStack(named)).toVanilla(), named.copyWithCount(2));
            var can = FluidsItems.CONTAINERS.get(FluidContainerType.CAN).stack();
            var water = FluidVolume.milliBuckets(Fluids.WATER, 1000);
            can.set(CoreDataComponents.FLUID_CONTENT.get(), water);
            verifyOutput(test, 3, new FluidContainerIngredient(can.typeHolder(), FluidTemplate.from(water)).toVanilla(), can);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    private static void verifyOutput(GameTestHelper test, int x, Ingredient result, ItemStack expected) {
        var recipe = new SmelterRecipe(KEY, List.of(iron(1)), new CountedIngredient(result, expected.getCount()), 2);
        var registries = test.getLevel().registryAccess();
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var codec = SmelterRecipe.SERIALIZER.codec().codec();
        var json = codec.encodeStart(ops, recipe).getOrThrow().getAsJsonObject();
        var parsed = codec.parse(ops, json).getOrThrow();
        json.add("output", json.remove("result"));
        json.getAsJsonObject("output").addProperty("count", expected.getCount());
        require(ItemStack.matches(codec.parse(ops, json).getOrThrow().getOutput(), expected), "Legacy output lost components");
        require(ItemStack.matches(parsed.getOutput(), expected), "Explicit result lost components");
        parsed.getOutput().setCount(0);
        require(ItemStack.matches(parsed.getOutput(), expected), "Output was not a fresh stack");
        var wire = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            var stream = SmelterRecipe.SERIALIZER.streamCodec();
            stream.encode(wire, parsed);
            var copy = stream.decode(wire);
            require(!wire.isReadable() && ItemStack.matches(copy.getOutput(), expected), "Server-selected output changed on the wire");
        } finally {
            wire.release();
        }
        install(parsed);
        TileSmelter tile = machine(test, "smelter", x);
        tile.setItem(0, new ItemStack(Items.IRON_INGOT));
        tile.getEnergyManager().setEnergyStored(400);
        require(tile.processWorkStep() && ItemStack.matches(tile.getCraftPreviewInventory().getItem(0), expected),
            "The preview stripped output components");
        abort(test, tile, () -> require(tile.processWorkStep(), "Cannot simulate component alloy"));
        require(tile.processWorkStep() && tile.getItem(0).isEmpty() && ItemStack.matches(tile.getItem(10), expected),
            "Machine did not produce the selected component stack");
    }

    @GameTest
    public void insufficientOverlapNeverPrepaysAndRestoringStockResumes(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            install(alloy(List.of(either(1), iron(1))));
            TileSmelter tile = machine(test, "smelter", 1);
            tile.setItem(0, new ItemStack(Items.IRON_INGOT));
            tile.getEnergyManager().setEnergyStored(400);
            var registries = test.getLevel().registryAccess();
            var before = tile.saveCustomOnly(registries);
            require(!tile.processWorkStep() && before.equals(tile.saveCustomOnly(registries))
                && tile.getCraftPreviewInventory().isEmpty(), "One iron was counted twice or used to prepay energy");
            tile.setItem(8, new ItemStack(Items.GOLD_INGOT));
            require(tile.processWorkStep() && tile.getWorkCounter() == 1 && tile.getEnergyManager().getEnergyStored() == 200,
                "A feasible assignment to the last slot was missed");
            tile.setItem(8, ItemStack.EMPTY);
            var paused = tile.saveCustomOnly(registries);
            require(!tile.processWorkStep() && paused.equals(tile.saveCustomOnly(registries)), "A shortage discarded paid work");
            tile.setItem(8, new ItemStack(Items.GOLD_INGOT));
            abort(test, tile, () -> require(tile.processWorkStep(), "Could not roll back the assigned slots"));
            require(tile.processWorkStep() && tile.getItem(0).isEmpty() && tile.getItem(8).isEmpty()
                && tile.getItem(10).is(Items.DIAMOND) && tile.getEnergyManager().getEnergyStored() == 0,
                "Restored inventory did not complete exactly once");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void countedOverlapReroutesSeveralStacksAcrossRestart(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var copperOrGold = new CountedIngredient(Ingredient.of(Items.GOLD_INGOT, Items.COPPER_INGOT), 2);
            install(alloy(List.of(either(3), copperOrGold, iron(2))));
            TileSmelter tile = machine(test, "smelter", 1);
            tile.setItem(0, new ItemStack(Items.IRON_INGOT, 2));
            tile.setItem(1, new ItemStack(Items.GOLD_INGOT, 3));
            tile.setItem(7, new ItemStack(Items.COPPER_INGOT));
            tile.setItem(8, new ItemStack(Items.COPPER_INGOT));
            tile.getEnergyManager().setEnergyStored(400);
            require(tile.processWorkStep(), "A three-way allocation should be feasible");
            var registries = test.getLevel().registryAccess();
            TileSmelter loaded = machine(test, "smelter", 2);
            ValueIOUtil.readTag(tile.saveCustomOnly(registries), registries, loaded::loadCustomOnly);
            require(loaded.processWorkStep() && loaded.getItem(10).is(Items.DIAMOND) && loaded.getEnergyManager().getEnergyStored() == 0,
                "A greedy choice stranded a valid paid batch");
            for (int i = 0; i < 9; i++) require(loaded.getItem(i).isEmpty(), "Wrong amount left in slot " + i);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void countedAllocationPreservesSlotOrderAndRejectsHugeDemand(GameTestHelper test) {
        var stock = List.of(new ItemStack(Items.IRON_INGOT, 2), new ItemStack(Items.IRON_INGOT, 3),
            new ItemStack(Items.GOLD_INGOT, 4));
        require(Arrays.equals(InventoryCrafting.createCountedConsume(List.of(iron(4)), stock), new int[]{2, 2, 0}),
            "Ordinary split input must keep slot order");
        require(Arrays.equals(InventoryCrafting.createCountedConsume(List.of(either(3), iron(4)), stock), new int[]{2, 3, 2}),
            "The overlap did not preserve remaining stock");
        require(!SmelterRecipe.canAlloy(alloy(List.of(iron(Integer.MAX_VALUE), iron(Integer.MAX_VALUE))), stock),
            "Oversized demand wrapped or was expanded into individual units");
        require(!SmelterRecipe.canAlloy(alloy(List.of(iron(3), iron(3))), stock), "Duplicate ingredients shared the same five items");
        test.succeed();
    }

    @GameTest
    public void squeezerUsesTheSameAssignmentForSelectionAndConsumption(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            install(new SqueezerRecipe(KEY, 2, List.of(either(1).ingredient(), iron(1).ingredient()),
                FluidProduct.of(Fluids.WATER, 50), ItemStack.EMPTY, 0));
            TileSqueezer tile = machine(test, "squeezer", 1);
            tile.setItem(0, new ItemStack(Items.IRON_INGOT));
            tile.getEnergyManager().setEnergyStored(400);
            require(!tile.processWorkStep() && tile.getEnergyManager().getEnergyStored() == 400,
                "A simple recipe double-counted an input");
            tile.setItem(8, new ItemStack(Items.GOLD_INGOT));
            require(tile.processWorkStep(), "Simple overlapping ingredients were rejected");
            abort(test, tile, () -> require(tile.processWorkStep(), "Squeezer simulation failed"));
            require(tile.processWorkStep() && tile.getItem(0).isEmpty() && tile.getItem(8).isEmpty()
                && tile.getTankManager().getTank(0).getFluid().equals(FluidVolume.milliBuckets(Fluids.WATER, 50))
                && tile.getEnergyManager().getEnergyStored() == 0, "Squeezer did not consume the assigned items exactly once");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }
}
