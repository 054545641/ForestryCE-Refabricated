package forestry.fabric.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import forestry.api.core.machines.IForestryRecipe;
import forestry.core.content.machines.recipes.MachineRecipe;
import forestry.core.platform.util.RecipeUtils;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.TreeMap;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class P32RecipeTests {
    @GameTest public void legacyAndCanonicalRecipesPreserveMeaningAndKeys(GameTestHelper h) {
        var ops = h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var counts = new TreeMap<String, Integer>();
        var production = new TreeMap<String, Integer>();
        int shapeless = 0;
        var tiers = new java.util.TreeSet<Integer>();
        for (var holder : RecipeUtils.getRecipeMap().values()) {
            if (!(holder.value() instanceof MachineRecipe recipe)) continue;
            try {
                JsonObject json = encode(ops, recipe);
                String type = json.get("type").getAsString();
                counts.merge(type, 1, Integer::sum);
                require(!json.has("id"), "Embedded ID leaked into canonical JSON");
                var path = holder.id().identifier();
                if (path.getNamespace().equals("forestry")) {
                    production.merge(type, 1, Integer::sum);
                    if (type.equals("forestry:carpenter") || type.equals("forestry:fabricator")) {
                        require(!json.has("result"), "Outer crafting result leaked");
                        var grid = json.getAsJsonObject("recipe");
                        if (grid.get("type").getAsString().equals("minecraft:crafting_shapeless")) {
                            require(type.equals("forestry:carpenter"), "Unexpected shapeless production grid");
                            shapeless++;
                        }
                        if (path.getPath().startsWith("carpenter/circuits/")) {
                            tiers.add(grid.getAsJsonObject("result").getAsJsonObject("components")
                                .getAsJsonObject("minecraft:custom_data").get("T").getAsInt());
                        }
                    } else if (path.getPath().equals("smelter/bronze_from_ingots")) {
                        var inputs = json.getAsJsonArray("ingredients");
                        var result = json.getAsJsonObject("result");
                        require(inputs.size() == 2 && inputs.get(0).getAsJsonObject().get("count").getAsInt() == 3
                            && inputs.get(1).getAsJsonObject().get("count").getAsInt() == 1
                            && result.get("tag").getAsString().equals("c:ingots/bronze") && result.get("count").getAsInt() == 4
                            && json.get("processing_steps").getAsInt() == 40, "Changed bronze recipe");
                    }
                }
                Recipe<?> parsed = Recipe.CODEC.parse(ops, json).getOrThrow();
                var canonical = new RecipeHolder<>(holder.id(), parsed);
                var key = holder.id().identifier();
                require(((IForestryRecipe) canonical.value()).getId().equals(key), "Missing holder fallback");
                require(json.equals(encode(ops, parsed)), "Unstable canonical JSON");
                for (var value : new Recipe<?>[] {recipe, parsed}) {
                    var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), h.getLevel().registryAccess());
                    try {
                        Recipe.STREAM_CODEC.encode(buf, value);
                        var copy = new RecipeHolder<>(holder.id(), Recipe.STREAM_CODEC.decode(buf));
                        require(!buf.isReadable(), "Unread recipe bytes");
                        require(((IForestryRecipe) copy.value()).getId().equals(((IForestryRecipe) value).getId()), "Lost alias");
                        var synced = encode(ops, copy.value());
                        require(json.equals(synced), "Network mismatch " + json + " vs " + synced);
                    } finally {
                        buf.release();
                    }
                }
            } catch (RuntimeException | AssertionError error) {
                throw new AssertionError(holder.id() + " failed: " + error, error);
            }
        }
        System.out.println("P32_RECIPE_ROUNDTRIPS " + counts);
        System.out.println("P32_PRODUCTION " + production + " shapeless=" + shapeless + " tiers=" + tiers);
        boolean mail = net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("forestrymail");
        int carpenters = mail ? 218 : 210;
        require(production.size() == 11 && production.get("forestry:carpenter") == carpenters
            && production.get("forestry:fabricator") == 288 && tiers.equals(java.util.Set.of(0, 1, 2, 3)), "Missing production recipes or circuit tiers");
        require(production.values().stream().mapToInt(Integer::intValue).sum() - production.get("forestry:smelter") == carpenters + 370,
            "Unexpected number of non-conditional recipes");
        if (mail) require(shapeless == 89, "Expected 129 shaped and 89 shapeless carpenter recipes");
        h.succeed();
    }

    @GameTest public void taggedFluidsValidateUnitsAndBatchBounds(GameTestHelper h) {
        var ops = h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var json = com.google.gson.JsonParser.parseString("""
            {"type":"forestry:still","processing_steps":2,
             "fluid_ingredient":{"amount":50,"ingredient":{"fluid":"minecraft:water"}},
             "input":{"id":"minecraft:water","amount":50},
             "result_fluid":{"id":"minecraft:lava","amount":1}}
            """).getAsJsonObject();
        var canonical = encode(ops, Recipe.CODEC.parse(ops, json).getOrThrow());
        var input = canonical.getAsJsonObject("fluid_ingredient");
        require(input.get("amount").getAsLong() == 4050 && !canonical.has("input"), "Wrong unit or legacy alias");
        json.getAsJsonObject("input").addProperty("amount", 51);
        reject(ops, json, "fluid_ingredient");
        input.addProperty("amount", 4051);
        require(encode(ops, Recipe.CODEC.parse(ops, canonical).getOrThrow()).equals(canonical), "Lost fractional mB");
        input.getAsJsonObject("ingredient").addProperty("tag", "forestrylifecycletest:p32_inputs");
        reject(ops, canonical, "ingredient");
        input.getAsJsonObject("ingredient").remove("fluid");
        for (long value : new long[] {0, -1, Long.MAX_VALUE}) {
            input.addProperty("amount", value);
            reject(ops, canonical, value > 0 ? "processing_steps" : "fluid_ingredient");
        }
        input.addProperty("unit", "mB");
        reject(ops, canonical, "schema");
        input.addProperty("schema", 1);
        reject(ops, canonical, "fluid_ingredient");
        var climate = fixture(ops, "hygroregulator");
        climate.addProperty("time", -1);
        reject(ops, climate, "time");
        climate.remove("time");
        climate.addProperty("retain_time", 0);
        Recipe.CODEC.parse(ops, climate).getOrThrow();
        climate.add("liquid", json.get("input"));
        reject(ops, climate, "input_fluid");
        h.succeed();
    }

    @GameTest public void fermenterDefaultsOnlyUnsizedNewIngredientsToOneBucket(GameTestHelper h) {
        var ops = h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var recipe = fixture(ops, "r4_fermenter_default");
        var canonical = recipe.getAsJsonObject("fluid_ingredient");
        require(canonical.get("amount").getAsLong() == 81000 && canonical.get("schema").getAsInt() == 2
            && canonical.get("unit").getAsString().equals("droplet"), "Missing canonical bucket size");
        var mixed = recipe.deepCopy();
        mixed.add("fluidResource", com.google.gson.JsonParser.parseString("{\"id\":\"minecraft:water\",\"amount\":1000}"));
        var input = mixed.getAsJsonObject("fluid_ingredient");
        input.remove("amount");
        require(encode(ops, Recipe.CODEC.parse(ops, mixed).getOrThrow()).equals(recipe), "Unsized schema 2 was not one bucket");
        input.addProperty("unit", "mB");
        reject(ops, mixed, "schema");
        input.remove("schema");
        require(encode(ops, Recipe.CODEC.parse(ops, mixed).getOrThrow()).equals(recipe), "Unsized mB disagrees with legacy input");
        mixed.getAsJsonObject("fluidResource").addProperty("amount", 999);
        reject(ops, mixed, "fluid_ingredient");
        mixed.remove("fluidResource");
        for (long amount : new long[]{0, -1, Long.MAX_VALUE}) {
            input.addProperty("amount", amount);
            reject(ops, mixed, "fluid_ingredient");
        }
        mixed.remove("fluid_ingredient");
        mixed.add("fluidResource", com.google.gson.JsonParser.parseString("{\"id\":\"minecraft:water\"}"));
        reject(ops, mixed, "fluidResource");
        h.succeed();
    }

    @GameTest public void nestedGridAndOptionalInputsAreUnambiguous(GameTestHelper h) {
        var ops = h.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (String name : new String[] {"carpenter", "fabricator"}) {
            var data = fixture(ops, name);
            String optional = name.equals("carpenter") ? "box" : "plan";
            data.add(optional, new com.google.gson.JsonArray());
            require(!encode(ops, Recipe.CODEC.parse(ops, data).getOrThrow()).has(optional), "Empty " + optional + " retained");
            if (name.equals("carpenter")) {
                var empty = data.deepCopy();
                empty.add("fluid_ingredient", new JsonObject());
                reject(ops, empty, "fluid_ingredient");
                empty = data.deepCopy();
                empty.add("result", com.google.gson.JsonParser.parseString("{\"id\":\"minecraft:coal\"}"));
                reject(ops, empty, "recipe.result");
            }
            String old = name.equals("carpenter") ? "liquid" : "molten";
            data.add(old, com.google.gson.JsonParser.parseString("{\"id\":\"minecraft:water\",\"amount\":1}"));
            reject(ops, data, old);
            data.remove(old);
            var grid = data.getAsJsonObject("recipe");
            grid.addProperty("type", "forestry:carpenter");
            reject(ops, data, "recipe.type");
            grid.remove("type");
            reject(ops, data, "recipe.type");
        }
        var fermenter = fixture(ops, "fermenter");
        fermenter.addProperty("modifier", 1);
        reject(ops, fermenter, "result_amount_multiplier");
        fermenter.remove("modifier");
        fermenter.add("ingredient", new JsonObject());
        reject(ops, fermenter, "ingredient");
        fermenter.remove("ingredient");
        require(!encode(ops, Recipe.CODEC.parse(ops, fermenter).getOrThrow()).has("ingredient"), "Forced an item for a fluid-only recipe");
        fermenter.addProperty("fermentation_value", 0);
        reject(ops, fermenter, "fermentation_value");
        h.succeed();
    }

    private static JsonObject fixture(DynamicOps<JsonElement> ops, String name) {
        return encode(ops, RecipeUtils.getRecipe(net.minecraft.resources.Identifier.parse("forestrylifecycletest:p32_" + name)).value());
    }

    private static void reject(DynamicOps<JsonElement> ops, JsonObject data, String field) {
        var error = Recipe.CODEC.parse(ops, data).error();
        require(error.isPresent() && error.get().message().contains(field), "Expected " + field + " error for " + data + ", got " + error);
    }

    private static JsonObject encode(DynamicOps<JsonElement> ops, Recipe<?> recipe) {
        return Recipe.CODEC.encodeStart(ops, recipe).getOrThrow().getAsJsonObject();
    }
}
