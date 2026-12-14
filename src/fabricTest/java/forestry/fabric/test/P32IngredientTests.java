package forestry.fabric.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.machines.recipes.CentrifugeRecipe;
import forestry.core.content.machines.recipes.FabricatorSmeltingRecipe;
import forestry.core.content.machines.recipes.MoistenerRecipe;
import forestry.core.content.machines.recipes.SmelterRecipe;
import forestry.core.content.machines.recipes.SqueezerContainerRecipe;
import forestry.core.content.machines.recipes.SqueezerRecipe;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.level.material.Fluids;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class P32IngredientTests {
    private static JsonObject json(String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static <R extends Recipe<?>> R decode(GameTestHelper h, RecipeSerializer<R> serializer, JsonObject data) {
        var ops = h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        return serializer.codec().codec().parse(ops, data).getOrThrow();
    }

    private static void reject(GameTestHelper h, RecipeSerializer<?> serializer, JsonObject data, String... fields) {
        var ops = h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var error = serializer.codec().codec().parse(ops, data).error();
        require(error.isPresent(), "Invalid recipe accepted: " + data);
        for (String field : fields) {
            require(error.get().message().contains(field), "Missing " + field + " in " + error.get().message());
        }
    }

    private static <R extends Recipe<?>> R network(GameTestHelper h, RecipeSerializer<R> serializer, R value) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), h.getLevel().registryAccess());
        try {
            serializer.streamCodec().encode(buffer, value);
            R copy = serializer.streamCodec().decode(buffer);
            require(!buffer.isReadable(), "Unread recipe bytes for " + value.getClass().getSimpleName());
            return copy;
        } finally {
            buffer.release();
        }
    }

    @GameTest public void renamedFieldsRejectConflictsAndInvalidFallbacks(GameTestHelper h) {
        var centrifuge = json("""
            {"id":"forestrylifecycletest:alias","processing_steps":2,"time":2,
             "ingredient":"minecraft:amethyst_shard","input":"minecraft:amethyst_shard",
             "products":[{"chance":1.0,"item":"minecraft:diamond"}]}
            """);
        var recipe = decode(h, CentrifugeRecipe.SERIALIZER, centrifuge);
        require(recipe.getProcessingTime() == 2 && recipe.getInput().test(new ItemStack(Items.AMETHYST_SHARD)),
            "Equal old/new fields changed the centrifuge recipe");
        centrifuge.addProperty("time", 3);
        reject(h, CentrifugeRecipe.SERIALIZER, centrifuge, "time", "processing_steps");
        centrifuge.addProperty("time", 2);
        centrifuge.addProperty("processing_steps", 0);
        reject(h, CentrifugeRecipe.SERIALIZER, centrifuge, "processing_steps");
        centrifuge.addProperty("processing_steps", 2);
        centrifuge.addProperty("input", "minecraft:iron_ingot");
        reject(h, CentrifugeRecipe.SERIALIZER, centrifuge, "ingredient", "input");

        var moistener = json("""
            {"ingredient":"minecraft:amethyst_shard","result":{"id":"minecraft:diamond"},
             "processing_time":8,"product":{"id":"minecraft:emerald"}}
            """);
        reject(h, MoistenerRecipe.SERIALIZER, moistener, "product", "result");
        moistener.remove("product");
        moistener.addProperty("time", -1);
        reject(h, MoistenerRecipe.SERIALIZER, moistener, "time");

        var melting = json("""
            {"ingredient":"minecraft:amethyst_shard","melting_point":1000,
             "result_fluid":{"id":"minecraft:lava","amount":144},"melting":900}
            """);
        reject(h, FabricatorSmeltingRecipe.SERIALIZER, melting, "melting_point", "melting");
        melting.remove("melting");
        melting.getAsJsonObject("result_fluid").addProperty("amount", 0);
        reject(h, FabricatorSmeltingRecipe.SERIALIZER, melting, "result_fluid");
        h.succeed();
    }

    private static JsonObject alloy() {
        return json("""
            {"processing_steps":4,"ingredients":[{"ingredient":"minecraft:amethyst_shard","count":2}],
             "result":{"tag":"forestrylifecycletest:p2_alloys"}}
            """);
    }

    @GameTest public void smelterResultTagBoundsAndExplicitItem(GameTestHelper h) {
        var data = alloy();
        var serializer = SmelterRecipe.SERIALIZER;
        var single = decode(h, serializer, data);
        require(single.getOutput().getCount() == 1, "An omitted tag count must default to one");
        var result = data.getAsJsonObject("result");
        result.addProperty("tag", "#forestrylifecycletest:p2_alloys");
        reject(h, serializer, data, "result");
        result.addProperty("tag", "forestrylifecycletest:p2_alloys");
        result.addProperty("count", 99);
        var maximum = decode(h, serializer, data);
        require(maximum.getOutput().getCount() == 99 && ItemStack.matches(maximum.getOutput(), network(h, serializer, maximum).getOutput()),
            "The maximum tag result count changed in transit");
        for (int invalid : List.of(-1, 0, 100)) {
            result.addProperty("count", invalid);
            reject(h, serializer, data, "result");
        }
        result.addProperty("count", 7);
        result.addProperty("ingredient", "minecraft:diamond");
        reject(h, serializer, data, "result");
        result.remove("tag");
        var explicit = decode(h, serializer, data);
        require(ItemStack.matches(new ItemStack(Items.DIAMOND, 7), network(h, serializer, explicit).getOutput()),
            "Explicit smelter item or count changed in transit");
        data.add("output", json("""
            {"ingredient":"minecraft:iron_ingot","count":7}
            """));
        reject(h, serializer, data, "output", "result");
        data.remove("output");
        result.remove("ingredient");
        reject(h, serializer, data, "result");
        h.succeed();
    }

    private static JsonObject squeeze() {
        return json("""
            {"processing_steps":2,"ingredients":["minecraft:amethyst_shard"],
             "fluid_product":{"stack":{"id":"minecraft:water","amount":125}},"remnants_chance":0.0}
            """);
    }

    @GameTest public void machineInputListLimitsForOldAndNewFields(GameTestHelper h) {
        for (boolean smelter : List.of(true, false)) {
            var serializer = smelter ? SmelterRecipe.SERIALIZER : SqueezerRecipe.SERIALIZER;
            var data = smelter ? alloy() : squeeze();
            var ingredient = data.remove("ingredients").getAsJsonArray().get(0);
            for (String field : List.of("ingredients", smelter ? "inputs" : "resources")) {
                var inputs = new JsonArray();
                data.add(field, inputs);
                reject(h, serializer, data, field);
                for (int i = 0; i < 9; i++) inputs.add(ingredient.deepCopy());
                if (smelter) {
                    var recipe = decode(h, SmelterRecipe.SERIALIZER, data);
                    require(network(h, SmelterRecipe.SERIALIZER, recipe).getInputs().size() == 9, "Lost smelter inputs");
                } else {
                    var recipe = decode(h, SqueezerRecipe.SERIALIZER, data);
                    require(network(h, SqueezerRecipe.SERIALIZER, recipe).getInputs().size() == 9, "Lost squeezer inputs");
                }
                inputs.add(ingredient.deepCopy());
                reject(h, serializer, data, field);
                data.remove(field);
            }
        }
        var invalid = alloy();
        invalid.getAsJsonArray("ingredients").get(0).getAsJsonObject().addProperty("count", 0);
        reject(h, SmelterRecipe.SERIALIZER, invalid, "ingredients");
        h.succeed();
    }

    @GameTest public void squeezerEmptyRemnantsAndContainerAliases(GameTestHelper h) {
        var serializer = SqueezerRecipe.SERIALIZER;
        var data = squeeze();
        require(decode(h, serializer, data).getRemnants().isEmpty(), "Missing optional remnant produced an item");
        for (String field : List.of("remnant", "remnants")) {
            data.add(field, new JsonObject());
            var copy = network(h, serializer, decode(h, serializer, data));
            require(copy.getRemnants().isEmpty() && copy.getRemnantsChance() == 0.0f
                && copy.getFluidOutput().createFluidVolume().equals(FluidVolume.milliBuckets(Fluids.WATER, 125)),
                "Empty " + field + " changed the squeezer's output");
            data.getAsJsonObject(field).addProperty("count", 2);
            reject(h, serializer, data, field);
            data.remove(field);
        }
        data.addProperty("chance", 0.75);
        reject(h, serializer, data, "chance", "remnants_chance");
        data.remove("chance");
        for (double chance : List.of(-0.01, 1.01)) {
            data.addProperty("remnants_chance", chance);
            reject(h, serializer, data, "remnants_chance");
        }

        var container = json("""
            {"empty_container":{"id":"forestry:can"},"processing_steps":10,
             "remnants":{"id":"minecraft:iron_ingot"},"remnants_chance":0.25}
            """);
        var can = decode(h, SqueezerContainerRecipe.SERIALIZER, container);
        require(can.getRemnants().is(Items.IRON_INGOT) && can.getRemnantsChance() == 0.25f, "Wrong container remnants");
        container.addProperty("remnantsChance", 0.5);
        reject(h, SqueezerContainerRecipe.SERIALIZER, container, "remnantsChance", "remnants_chance");
        container.remove("remnantsChance");
        container.addProperty("processing_steps", -1);
        reject(h, SqueezerContainerRecipe.SERIALIZER, container, "processing_steps");
        h.succeed();
    }
}
