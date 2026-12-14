package forestry.fabric.test;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.crafting.Recipe;

import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class R5RecipeMigrationTests {
    @GameTest
    public void runtimeMatchesGeneratorAliasFixtures(GameTestHelper test) throws IOException {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/forestry-recipe-aliases.json"));
             var reader = new InputStreamReader(input, StandardCharsets.UTF_8)) {
            var fixtures = JsonParser.parseReader(reader).getAsJsonArray();
            int checked = 0;
            int numeric = 0;
            int cases = 0;
            for (var entry : fixtures) {
                var fixture = entry.getAsJsonObject();
                var recipe = fixture.getAsJsonObject("recipe");
                var canonical = roundTrip(ops, recipe);
                reject(ops, with(recipe, "id", JsonNull.INSTANCE), "id");
                for (var alias : fixture.getAsJsonArray("aliases")) {
                    var pair = alias.getAsJsonObject();
                    String old = pair.get("old").getAsString();
                    String current = pair.get("current").getAsString();
                    var mixed = with(recipe, old, pair.get("value"));
                    var legacy = mixed.deepCopy();
                    legacy.remove(current);
                    require(roundTrip(ops, legacy).equals(canonical), "Legacy value changed " + legacy);
                    require(roundTrip(ops, mixed).equals(canonical), "Aliases changed " + mixed);
                    reject(ops, with(mixed, current, pair.get("conflict")), old, current);
                    for (String field : List.of(old, current)) {
                        var single = field.equals(old) ? legacy : recipe;
                        reject(ops, with(single, field, JsonNull.INSTANCE), field);
                        reject(ops, with(mixed, field, JsonNull.INSTANCE), field);
                        if (pair.has("minimum")) {
                            checkInteger(ops, single, mixed, field, current, pair.get("minimum").getAsInt());
                            numeric++;
                        }
                    }
                    checked++;
                }
                if (!fixture.has("cases")) continue;
                for (var sample : fixture.getAsJsonArray("cases")) {
                    var spec = sample.getAsJsonObject();
                    var inputRecipe = recipe.deepCopy();
                    if (spec.has("remove")) spec.getAsJsonArray("remove").forEach(key -> inputRecipe.remove(key.getAsString()));
                    if (spec.has("set")) spec.getAsJsonObject("set").entrySet().forEach(e -> inputRecipe.add(e.getKey(), e.getValue()));
                    if (spec.has("error")) {
                        reject(ops, inputRecipe, spec.get("error").getAsString());
                    } else {
                        var output = roundTrip(ops, inputRecipe);
                        if (spec.has("grid_type")) {
                            require(spec.get("grid_type").equals(output.getAsJsonObject("recipe").get("type")),
                                "Wrong nested crafting type in " + output);
                        }
                    }
                    cases++;
                }
            }
            require(fixtures.size() == 11 && checked == 32 && numeric == 20 && cases == 62, "Incomplete recipe alias coverage");
        }
        test.succeed();
    }

    private static JsonObject with(JsonObject recipe, String field, JsonElement value) {
        var copy = recipe.deepCopy();
        copy.add(field, value);
        return copy;
    }

    private static JsonObject roundTrip(DynamicOps<JsonElement> ops, JsonObject recipe) {
        var decoded = Recipe.CODEC.parse(ops, recipe).getOrThrow(message -> new AssertionError(recipe + " " + message));
        return Recipe.CODEC.encodeStart(ops, decoded).getOrThrow().getAsJsonObject();
    }

    private static void reject(DynamicOps<JsonElement> ops, JsonObject recipe, String... fields) {
        var error = Recipe.CODEC.parse(ops, recipe).error().orElseThrow(() -> new AssertionError("Accepted " + recipe));
        for (String field : fields) {
            require(error.message().contains(field), "Missing " + field + " in error for " + recipe + " " + error.message());
        }
    }

    private static void checkInteger(DynamicOps<JsonElement> ops, JsonObject single, JsonObject mixed,
                                     String field, String current, int minimum) {
        for (int valid : List.of(minimum, Integer.MAX_VALUE)) {
            var output = roundTrip(ops, with(single, field, new JsonPrimitive(valid)));
            require(output.get(current).getAsInt() == valid, "Changed " + field + " in " + output);
        }
        for (var invalid : List.of(new JsonPrimitive(minimum - 1), new JsonPrimitive(1.5), new JsonPrimitive(99.9),
            new JsonPrimitive(2147483648L), new JsonPrimitive(4294967297L),
            new JsonPrimitive(new BigInteger("18446744073709551617")), new JsonPrimitive("1"), new JsonPrimitive(true))) {
            reject(ops, with(single, field, invalid), field);
            reject(ops, with(mixed, field, invalid), field);
        }
    }
}
