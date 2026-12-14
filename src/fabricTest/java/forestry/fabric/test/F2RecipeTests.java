package forestry.fabric.test;
import forestry.core.features.*;
import forestry.core.platform.item.FluidContainerType;
import forestry.core.platform.recipes.FluidContainerIngredient;
import forestry.core.platform.util.RecipeUtils;
import forestry.api.core.machines.CountedIngredient;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.recipes.SmelterRecipe;
import forestry.core.platform.config.ForestryConfig;
import io.netty.buffer.Unpooled;
import forestry.api.core.fluids.*;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.material.Fluids;
import java.util.List;
import static forestry.fabric.test.F1RegistrationTests.require;
public final class F2RecipeTests {
    @GameTest public void machineRecipeHoldersKeepNamespacesAndIgnoreDuplicateEmbeddedIds(GameTestHelper h) {
        var iron = new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, Identifier.parse("alpha:smelter/alloy")), alloy(Ingredient.of(Items.IRON_INGOT)));
        var gold = new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, Identifier.parse("beta:smelter/alloy")), alloy(Ingredient.of(Items.GOLD_INGOT)));
        require(iron.value().getId().equals(gold.value().getId()), "Expected a shared legacy alias");
        var map = RecipeMap.create(List.of(iron, gold));
        var keys = RecipeUtils.getRecipeHolders(map, FactoryRecipeTypes.SMELTER).map(RecipeHolder::id).toList();
        require(keys.equals(List.of(iron.id(), gold.id())), "Lost recipe namespace or changed matching order: " + keys);
        var match = RecipeUtils.getMatchingRecipeHolder(map, FactoryRecipeTypes.SMELTER, recipe -> recipe.getOutput().is(Items.GOLD_INGOT));
        require(match != null && match.id().equals(gold.id()) && match.value() == gold.value(),
            "Matching exposed an embedded id instead of the selected recipe holder");
        require(RecipeUtils.getMatchingRecipe(map, FactoryRecipeTypes.SMELTER, recipe -> true) == iron.value(),
            "Value-only recipe lookup no longer returns the first match");
        h.succeed();
    }

    @GameTest public void filledSqueezerContainerLookupPreservesItsOwnKey(GameTestHelper h) {
        var recipe = RecipeUtils.getRecipe(Identifier.parse("forestry:squeezer/container/can")).value();
        var outer = ResourceKey.create(Registries.RECIPE, Identifier.parse("pack_a:renamed/can"));
        var map = RecipeMap.create(List.of(new RecipeHolder<>(outer, recipe)));
        var can = FluidsItems.CONTAINERS.get(FluidContainerType.CAN).stack();
        require(RecipeUtils.getSqueezerContainerRecipeHolder(map, can) == null, "Empty can matched a container fallback");
        can.set(CoreDataComponents.FLUID_CONTENT.get(), FluidVolume.milliBuckets(Fluids.WATER, 1000));
        var match = RecipeUtils.getSqueezerContainerRecipeHolder(map, can);
        require(match != null && match.id().equals(outer) && match.value() == recipe
            && RecipeUtils.getSqueezerContainerRecipe(map, can) == recipe, "Squeezer fallback lost the enclosing container key");
        h.succeed();
    }

    @GameTest public void smelterSortsOnlyTagResultsAndSyncsServerChoice(GameTestHelper h) {
        var priority = ForestryConfig.SERVER.preferredResultNamespaces;
        var previous = priority.get();
        try {
            var smelter = (SmelterRecipe) RecipeUtils.getRecipe(Identifier.parse("forestrylifecycletest:p2_smelter")).value();
            var bronze = BuiltInRegistries.ITEM.getValue(Identifier.parse("forestry:bronze_ingot"));
            var iron = new ItemStack(Items.IRON_INGOT, 4);
            var reverse = alloy(taggedOutput("p2_alloys_reversed"));
            var tie = alloy(taggedOutput("p2_alloys_tie"));
            priority.set(List.of("minecraft", "forestry"));
            require(ItemStack.matches(smelter.getOutput(), iron) && ItemStack.matches(reverse.getOutput(), iron),
                "Tag insertion order changed the preferred result");
            require(tie.getOutput().is(Items.GOLD_INGOT), "Same-namespace results must sort by path");
            var synced = roundTrip(h, smelter);
            priority.set(List.of("missing_mod", "forestry", "minecraft"));
            require(smelter.getOutput().is(bronze) && reverse.getOutput().is(bronze), "Ignored server namespace order");
            synced.getOutput().shrink(1);
            require(ItemStack.matches(synced.getOutput(), iron), "Synchronized recipe reselected the output or exposed its mutable stack");
            priority.set(List.of());
            require(tie.getOutput().is(bronze), "Without preferences the lowest Identifier must win");
            require(alloy(Ingredient.of(Items.IRON_INGOT, bronze)).getOutput().is(Items.IRON_INGOT),
                "Explicit ingredient alternatives must retain their order");
            var empty = alloy(taggedOutput("p2_empty"));
            require(empty.getOutput().isEmpty() && roundTrip(h, empty).getOutput().isEmpty(), "Empty tag gained a network result");
        } finally {
            priority.set(previous);
        }
        h.succeed();
    }

    private static Ingredient taggedOutput(String name) {
        return Ingredient.of(BuiltInRegistries.ITEM.getOrThrow(TagKey.create(Registries.ITEM, Identifier.parse("forestrylifecycletest:" + name))));
    }

    private static SmelterRecipe alloy(Ingredient output) {
        return new SmelterRecipe(Identifier.parse("forestrylifecycletest:p2_test"),
            List.of(new CountedIngredient(Ingredient.of(Items.AMETHYST_BLOCK), 2)), new CountedIngredient(output, 4), 2);
    }

    private static SmelterRecipe roundTrip(GameTestHelper h, SmelterRecipe recipe) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), h.getLevel().registryAccess());
        try {
            var codec = SmelterRecipe.SERIALIZER.streamCodec();
            codec.encode(buffer, recipe);
            var copy = codec.decode(buffer);
            require(!buffer.isReadable() && copy.getId().equals(recipe.getId()) && copy.getProcessingTime() == 2
                && copy.getInputs().getFirst().count() == 2, "Smelter network round trip changed the recipe");
            return copy;
        } finally { buffer.release(); }
    }

    @GameTest public void filledIngredientTestsComponentsAndNativeWireCodec(GameTestHelper h) {
        var json = com.google.gson.JsonParser.parseString("{\"fabric:type\":\"forestry:fluid_container\",\"item\":\"forestry:can\",\"fluid\":{\"id\":\"minecraft:water\",\"amount\":1000}}");
        var ingredient = net.minecraft.world.item.crafting.Ingredient.CODEC.parse(h.getLevel().registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE), json).getOrThrow();
        var stack = FluidsItems.CONTAINERS.get(FluidContainerType.CAN).stack();
        require(!ingredient.test(stack), "Empty can accepted by filled ingredient");
        stack.set(CoreDataComponents.FLUID_CONTENT.get(), FluidVolume.milliBuckets(Fluids.WATER, 999)); require(!ingredient.test(stack), "Partial capsule accepted by recipe");
        stack.set(CoreDataComponents.FLUID_CONTENT.get(), FluidVolume.milliBuckets(Fluids.WATER, 1000)); require(ingredient.test(stack), "Full native ingredient failed");
        var buffer = new net.minecraft.network.RegistryFriendlyByteBuf(io.netty.buffer.Unpooled.buffer(), h.getLevel().registryAccess());
        try { net.minecraft.world.item.crafting.Ingredient.CONTENTS_STREAM_CODEC.encode(buffer, ingredient); require(net.minecraft.world.item.crafting.Ingredient.CONTENTS_STREAM_CODEC.decode(buffer).test(stack), "Filled ingredient lost custom predicate over network"); }
        finally { buffer.release(); }
        var custom = new FluidContainerIngredient(stack.getItem().builtInRegistryHolder(), FluidTemplate.from(FluidVolume.milliBuckets(Fluids.WATER, 1000)));
        require(custom.test(custom.createDisplayStack()), "Recipe display does not match its ingredient");
        h.succeed();
    }
    @GameTest public void migratedCompoundConditionalAndComponentRecipesAreAvailable(GameTestHelper h) {
        for (String path : java.util.List.of("genetic_filter", "cake_can", "cake_wax_capsule", "cake_refractory_capsule", "bog_earth_can", "charcoal_from_block", "centrifuge/amber_drone", "centrifuge/amber_sapling", "smelter/silicon_from_coal", "carpenter/kit_axe"))
            require(RecipeUtils.getRecipe(Identifier.fromNamespaceAndPath("forestry", path)) != null, "Migrated server recipe missing: " + path);
        require(RecipeUtils.getRecipe(Identifier.parse("forestry:smelter/silicon_from_coke")) == null, "Absent coke tag did not disable conditional recipe");
        require(RecipeUtils.getRecipe(Identifier.parse("forestry:smelter/brass_from_ingots")) == null, "Absent brass/zinc tags did not disable conditional recipe");
        h.succeed();
    }
}
