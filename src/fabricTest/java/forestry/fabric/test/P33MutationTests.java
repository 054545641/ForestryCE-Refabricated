package forestry.fabric.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import forestry.api.IForestryApi;
import forestry.api.core.genetics.ForestrySpeciesTypes;
import forestry.api.core.genetics.IMutation;
import forestry.api.core.genetics.IMutationCondition;
import forestry.api.core.genetics.ISpecies;
import forestry.api.core.genetics.ISpeciesType;
import forestry.api.core.genetics.alleles.Allele;
import forestry.api.core.genetics.alleles.BeeChromosomes;
import forestry.core.engine.genetics.mutations.MutationRecipe;
import forestry.core.features.GeneticsRecipeTypes;
import forestry.core.platform.data.GeneticDataLoader;
import forestry.core.platform.util.RecipeUtils;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.resource.v1.DataResourceStore;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class P33MutationTests {
    static Map<Identifier, Integer> expectedCounts() {
        return Map.of(ForestrySpeciesTypes.BEE, 114, ForestrySpeciesTypes.TREE, 42,
            ForestrySpeciesTypes.BUTTERFLY, FabricLoader.getInstance().isModLoaded("forestrybutterflies") ? 1 : 0);
    }

    private static JsonObject encode(HolderLookup.Provider registries, MutationRecipe recipe) {
        var json = Recipe.CODEC.encodeStart(registries.createSerializationContext(JsonOps.INSTANCE), recipe).getOrThrow().getAsJsonObject();
        require(!json.has("id"), "Canonical mutation still has an embedded id: " + json);
        return json;
    }

    // Compare the normal recipe map and the independently projected genetics index on either logical side.
    static Map<Identifier, JsonObject> verifyProjection(HolderLookup.Provider registries) {
        var all = new TreeMap<Identifier, JsonObject>();
        expectedCounts().forEach((species, expected) -> {
            var type = IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypeSafe(species);
            var recipes = RecipeUtils.getRecipeMap().byType(GeneticsRecipeTypes.forType(species).type());
            require(recipes.stream().filter(holder -> holder.id().identifier().getNamespace().equals("forestry")).count() == expected,
                "Incorrect built-in mutation count for " + species);
            if (expected == 0) {
                require(type == null && recipes.isEmpty(), "Butterfly mutations loaded without their species module");
                return;
            }
            require(type != null, "Missing species type " + species);
            var unmatched = new ArrayList<>(type.getMutations().getAllMutations());
            for (var holder : recipes) {
                var key = holder.id().identifier();
                var value = holder.value();
                require(value.getSpeciesTypeId().equals(species) && value.getChance() >= 0 && value.getChance() <= 1,
                    "Invalid mutation type or probability at " + key);
                require(all.put(key, encode(registries, value)) == null, "Duplicate mutation key " + key);
                var wanted = materialize(type, value);
                require(wanted != null, "Missing parent or result species at " + key);
                int match = -1;
                for (int i = 0; i < unmatched.size(); i++) {
                    if (sameMutation(registries, wanted, unmatched.get(i))) { match = i; break; }
                }
                require(match >= 0, "Mutation not projected into genetics: " + key);
                unmatched.remove(match);
            }
            require(unmatched.isEmpty(), "Duplicate or stale mutations in " + species);
        });
        require(!all.containsKey(Identifier.parse("forestrylifecycletest:p33_disabled_mutation")),
            "Fabric condition was ignored for a genetic mutation");
        return all;
    }

    private static <S extends ISpecies<?>> IMutation<S> materialize(ISpeciesType<S, ?> type, MutationRecipe recipe) {
        return recipe.toMutation(type, type::getSpeciesSafe);
    }

    private static boolean sameMutation(HolderLookup.Provider registries, IMutation<?> a, IMutation<?> b) {
        if (a.getFirstParent() != b.getFirstParent() || a.getSecondParent() != b.getSecondParent() || a.getResult() != b.getResult()
            || a.getChance() != b.getChance() || !a.getResultAlleles().equals(b.getResultAlleles())) return false;
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        return IMutationCondition.LIST_CODEC.encodeStart(ops, a.getConditions()).getOrThrow()
            .equals(IMutationCondition.LIST_CODEC.encodeStart(ops, b.getConditions()).getOrThrow());
    }

    private static void roundTrip(GameTestHelper test, Identifier key, MutationRecipe original) {
        var registries = test.getLevel().registryAccess();
        var json = encode(registries, original);
        var decoded = Recipe.CODEC.parse(registries.createSerializationContext(JsonOps.INSTANCE), json).getOrThrow();
        require(decoded instanceof MutationRecipe, "Wrong recipe type for " + key);
        var canonical = (MutationRecipe) decoded;
        canonical.bindHolder(key);
        require(canonical.getId().equals(key) && encode(registries, canonical).equals(json), "Mutation JSON round trip: " + key);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            RecipeHolder.STREAM_CODEC.encode(buffer, new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, key), original));
            var wire = RecipeHolder.STREAM_CODEC.decode(buffer);
            require(!buffer.isReadable() && wire.id().identifier().equals(key) && wire.value() instanceof MutationRecipe copy
                && copy.getId().equals(original.getId()) && encode(registries, copy).equals(json), "Mutation holder changed in transit: " + key);
        } finally {
            buffer.release();
        }
    }

    @GameTest
    public void loadedMutationsMatchGeneticSnapshotAndRecipeWire(GameTestHelper test) {
        var level = test.getLevel();
        var normal = verifyProjection(level.registryAccess());
        var genetics = ((DataResourceStore) level.getServer()).getOrThrow(GeneticDataLoader.KEY);
        var decoded = GeneticDataLoader.decode(genetics.wire().deepCopy(), level.registryAccess());
        require(decoded.mutations().keySet().equals(normal.keySet()), "Genetic snapshot mutation keys differ from the live recipe map");
        decoded.mutations().forEach((key, recipe) -> {
            var wireId = genetics.wire().getAsJsonObject("mutations").getAsJsonObject(key.toString()).get("id");
            require(wireId != null && wireId.getAsString().equals(recipe.getId().toString()), "Broken P3.2 snapshot id at " + key);
            require(encode(level.registryAccess(), recipe).equals(normal.get(key)), "Genetic snapshot differs at " + key);
            roundTrip(test, key, (MutationRecipe) RecipeUtils.getRecipe(key).value());
        });
        test.succeed();
    }

    @GameTest
    public void mixedLegacyAndCanonicalMutationsKeepConditionsAllelesAndNamespace(GameTestHelper test) {
        var level = test.getLevel();
        var genetics = ((DataResourceStore) level.getServer()).getOrThrow(GeneticDataLoader.KEY);
        var root = genetics.wire().deepCopy();
        var mutations = root.getAsJsonObject("mutations");
        var extra = JsonParser.parseString("""
            {"type":"forestry:bee_mutation","id":"old_pack:unrelated_alias","first":"forestry:forest","second":"forestry:marshy",
             "result":"forestry:common","chance":0.375,"conditions":[{"type":"forestry:cave"}],
             "result_alleles":{"forestry:fertility":{"value":4,"dominant":true}}}
            """).getAsJsonObject();
        var legacyKey = Identifier.parse("first_pack:bee_mutation/common_1");
        var currentKey = Identifier.parse("second_pack:bee_mutation/common_1");
        mutations.add(legacyKey.toString(), extra.deepCopy());
        extra.remove("id");
        mutations.add(currentKey.toString(), extra);
        if (!FabricLoader.getInstance().isModLoaded("forestrybutterflies")) {
            var missingType = extra.deepCopy();
            missingType.addProperty("type", "forestry:butterfly_mutation");
            mutations.add("third_pack:disabled_butterfly", missingType);
        }
        var staged = GeneticDataLoader.decode(root, level.registryAccess()).mutations();
        require(staged.size() == genetics.mutations().size() + 2, "Same-path mutations in different namespaces collided");
        var old = staged.get(legacyKey);
        var current = staged.get(currentKey);
        require(old.getId().equals(Identifier.parse("old_pack:unrelated_alias")) && current.getId().equals(currentKey),
            "Legacy alias or holder-bound id was lost");
        require(encode(level.registryAccess(), old).equals(extra) && encode(level.registryAccess(), current).equals(extra)
            && current.getResultAlleles().get(BeeChromosomes.FERTILITY.id()).equals(Allele.dominant(4)),
            "Custom mutation fields changed in the genetic snapshot");
        roundTrip(test, legacyKey, old);
        roundTrip(test, currentKey, current);
        test.succeed();
    }

    @GameTest
    public void malformedMutationFieldsCannotEnterTheGeneticIndex(GameTestHelper test) {
        var level = test.getLevel();
        var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var genetics = ((DataResourceStore) level.getServer()).getOrThrow(GeneticDataLoader.KEY);
        var key = Identifier.parse("forestry:bee_mutation/common_1");
        var valid = encode(level.registryAccess(), genetics.mutations().get(key));
        for (float chance : new float[]{-0.01f, 1.01f}) {
            var invalid = valid.deepCopy();
            invalid.addProperty("chance", chance);
            require(Recipe.CODEC.parse(ops, invalid).error().isPresent(), "Accepted invalid probability " + chance);
        }
        var badAlleles = valid.deepCopy();
        badAlleles.add("result_alleles", JsonParser.parseString("""
            {"forestrylifecycletest:unknown_chromosome":{"value":1}}
            """));
        require(Recipe.CODEC.parse(ops, badAlleles).error().isPresent(), "Accepted an unknown chromosome");
        var badCondition = valid.deepCopy();
        badCondition.add("conditions", JsonParser.parseString("""
            [{"type":"forestrylifecycletest:missing_condition"}]
            """));
        require(Recipe.CODEC.parse(ops, badCondition).error().isPresent(), "Accepted an unknown mutation condition");
        var root = genetics.wire().deepCopy();
        var mutations = root.getAsJsonObject("mutations");
        valid.addProperty("second", "forestrylifecycletest:missing_parent");
        mutations.add(key.toString(), valid);
        try {
            GeneticDataLoader.decode(root, level.registryAccess());
            throw new AssertionError("Projected a mutation with an unknown parent");
        } catch (IllegalArgumentException expected) {
            require(expected.getMessage().contains(key.toString()), "Mutation error omitted the offending key: " + expected);
        }
        require(verifyProjection(level.registryAccess()).keySet().equals(genetics.mutations().keySet()),
            "Rejected candidate changed the published mutation set");
        test.succeed();
    }
}
