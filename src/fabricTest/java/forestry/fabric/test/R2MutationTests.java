package forestry.fabric.test;

import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import forestry.api.apiculture.ForestryFlowerTypes;
import forestry.api.apiculture.genetics.IBeeSpecies;
import forestry.api.core.genetics.IGenome;
import forestry.api.core.genetics.alleles.Allele;
import forestry.api.core.genetics.alleles.AllelePair;
import forestry.api.core.genetics.alleles.BeeChromosomes;
import forestry.api.core.genetics.alleles.ButterflyChromosomes;
import forestry.core.engine.genetics.mutations.MutationRecipe;
import forestry.core.platform.data.GeneticDataLoader;
import forestry.core.platform.util.SpeciesUtil;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.resource.v1.DataResourceStore;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.crafting.Recipe;

import java.util.List;
import java.util.Map;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class R2MutationTests {
    private static final String COMMON = "forestry:bee_mutation/common_1";
    private static final Identifier EXTRA = Identifier.parse("forestry:lifecycle_test_bee");
    private static final Identifier FLOWER = Identifier.parse("forestrylifecycletest:r2_flower");

    private static JsonObject snapshot(GameTestHelper test) {
        return ((DataResourceStore) test.getLevel().getServer()).getOrThrow(GeneticDataLoader.KEY).wire().deepCopy();
    }

    private static JsonObject override(String chromosome, String id, boolean dominant) {
        var allele = new JsonObject();
        allele.addProperty("value", id);
        allele.addProperty("dominant", dominant);
        var result = new JsonObject();
        result.add(chromosome, allele);
        return result;
    }

    @GameTest
    public void invalidParentsAndContradictorySpeciesCannotEnterRecipes(GameTestHelper test) {
        var lookup = test.getLevel().registryAccess();
        var ops = lookup.createSerializationContext(JsonOps.INSTANCE);
        var valid = snapshot(test).getAsJsonObject("mutations").getAsJsonObject(COMMON);
        for (boolean legacy : new boolean[] {true, false}) {
            var duplicate = valid.deepCopy();
            var conflict = valid.deepCopy();
            if (!legacy) {
                duplicate.remove("id");
                conflict.remove("id");
            }
            duplicate.add("second", duplicate.get("first"));
            conflict.add("result_alleles", override("forestry:bee_species", "forestry:forest", true));
            for (var json : List.of(duplicate, conflict)) {
                require(Recipe.CODEC.parse(ops, json).error().isPresent(), "Accepted contradictory mutation " + json);
            }
        }
        // The legacy v3 wire writes the holder id, two parents, result, chance, conditions and allele map.
        var recipe = (MutationRecipe) Recipe.CODEC.parse(ops, valid).getOrThrow();
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), lookup);
        try {
            for (boolean sameParent : new boolean[] {true, false}) {
                buffer.clear();
                for (var id : List.of(recipe.getId(), recipe.getFirstParentId(),
                        sameParent ? recipe.getFirstParentId() : recipe.getSecondParentId(), recipe.getResultId())) {
                    Identifier.STREAM_CODEC.encode(buffer, id);
                }
                buffer.writeFloat(1);
                buffer.writeVarInt(0);
                buffer.writeVarInt(sameParent ? 0 : 1);
                if (!sameParent) {
                    Identifier.STREAM_CODEC.encode(buffer, BeeChromosomes.SPECIES.id());
                    BeeChromosomes.SPECIES.valueStreamCodec().encode(buffer, recipe.getFirstParentId());
                    buffer.writeBoolean(true);
                }
                try {
                    recipe.getSerializer().streamCodec().decode(buffer);
                    throw new AssertionError("Accepted invalid v3 mutation");
                } catch (IllegalArgumentException expected) {
                    require(expected.getMessage().contains(sameParent ? "distinct parents" : "species allele"), "Wrong wire rejection: " + expected);
                }
            }
        } finally {
            buffer.release();
        }
        test.succeed();
    }

    @GameTest
    public void missingReferenceDoesNotFallBackOrChangePublishedMutations(GameTestHelper test) {
        var root = snapshot(test);
        var lookup = test.getLevel().registryAccess();
        var live = P33MutationTests.verifyProjection(lookup);
        var mutations = root.getAsJsonObject("mutations");
        var checks = new java.util.LinkedHashMap<String, List<String>>();
        checks.put("bee_mutation", List.of("forestry:activity", "forestry:flower_type", "forestry:bee_effect"));
        checks.put("tree_mutation", List.of("forestry:fruits", "forestry:tree_effect"));
        if (FabricLoader.getInstance().isModLoaded("forestrybutterflies")) {
            checks.put("butterfly_mutation", List.of("forestry:butterfly_effect", "forestry:cocoon", "forestry:flower_type"));
        }
        for (var check : checks.entrySet()) {
            var key = mutations.keySet().stream().filter(id -> id.startsWith("forestry:" + check.getKey() + "/")).findFirst().orElseThrow();
            var definition = mutations.getAsJsonObject(key);
            for (var chromosome : check.getValue()) {
                definition.add("result_alleles", override(chromosome, "forestrylifecycletest:unknown_reference", true));
                try {
                    GeneticDataLoader.decode(root, lookup);
                    throw new AssertionError("Unregistered reference accepted on " + chromosome);
                } catch (IllegalArgumentException expected) {
                    require(expected.getMessage().contains(key) && expected.getMessage().contains("unknown_reference"),
                        "Missing mutation key or reference in " + expected);
                }
            }
            definition.remove("result_alleles");
        }
        require(P33MutationTests.verifyProjection(lookup).equals(live), "A failed projection changed published mutations");
        if (checks.containsKey("butterfly_mutation")) {
            // Reading legacy genomes is still allowed to use the default effect and cocoon.
            var missing = Identifier.parse("forestrylifecycletest:unknown_reference");
            require(ButterflyChromosomes.COCOON.resolver().get(missing) != null
                && ButterflyChromosomes.EFFECT.resolver().get(missing) != null, "Lost old butterfly fallback");
        }
        test.succeed();
    }

    @GameTest
    public void referenceDominanceIsResolvedWhileLiteralDominanceIsPreserved(GameTestHelper test) {
        var type = SpeciesUtil.BEE_TYPE.get();
        var lookup = test.getLevel().registryAccess();
        var original = (MutationRecipe) Recipe.CODEC.parse(lookup.createSerializationContext(JsonOps.INSTANCE),
            snapshot(test).getAsJsonObject("mutations").get(COMMON)).getOrThrow();
        var result = type.getSpecies(original.getResultId());
        var initial = result.getDefaultGenome().getAllelePairs();
        for (var ref : List.of(ForestryFlowerTypes.CACTI, ForestryFlowerTypes.ANCIENT)) {
            boolean dominant = ref.equals(ForestryFlowerTypes.ANCIENT);
            var recipe = new MutationRecipe(type.id(), original.getId(), original.getFirstParentId(), original.getSecondParentId(),
                result.id(), 1, List.of(), Map.of(BeeChromosomes.FLOWER_TYPE.id(), Allele.of(ref, !dominant),
                BeeChromosomes.FERTILITY.id(), Allele.of(4, !dominant),
                BeeChromosomes.SPECIES.id(), Allele.of(result.id(), !result.isDominant())));
            var mutation = recipe.toMutation(type, type::getSpeciesSafe);
            var child = SpeciesUtil.createOffspring(RandomSource.create(42), mutation.getFirstParent().getDefaultGenome(),
                mutation.getSecondParent().getDefaultGenome(), (first, second) -> mutation.getResultAlleles(), result::createIndividual);
            var genome = child.getGenome();
            require(genome.getAllelePair(BeeChromosomes.FLOWER_TYPE).equals(AllelePair.both(Allele.of(ref, dominant)))
                && genome.getAllelePair(BeeChromosomes.FERTILITY).equals(AllelePair.both(Allele.of(4, !dominant)))
                && genome.getAllelePair(BeeChromosomes.SPECIES).equals(AllelePair.both(Allele.of(result.id(), result.isDominant()))),
                "Mutation lost intrinsic or literal dominance: " + ref);
        }
        require(result.getDefaultGenome().getAllelePairs().equals(initial), "Mutation overwrote the species default genome");
        test.succeed();
    }

    static void checkOffspring(MinecraftServer server, int worldValue) {
        var type = SpeciesUtil.BEE_TYPE.get();
        var first = type.getSpecies(Identifier.parse("forestry:forest")).getDefaultGenome();
        var second = type.getSpecies(Identifier.parse("forestry:marshy")).getDefaultGenome();
        var child = SpeciesUtil.createOffspring(RandomSource.create(42), first, second,
            (a, b) -> SpeciesUtil.<IBeeSpecies>mutateSpecies(server.overworld(), BlockPos.ZERO, null, a, b, BeeChromosomes.SPECIES,
                (mutation, level, pos, p1, p2, climate) -> mutation.getResult().id().equals(EXTRA) ? 1 : 0),
            type.getSpecies(EXTRA)::createIndividual);
        checkCustomResult(child.getGenome(), worldValue);
    }

    static void checkCustomResult(IGenome genome, int worldValue) {
        require(genome.getAllelePair(BeeChromosomes.FLOWER_TYPE).equals(AllelePair.both(Allele.of(FLOWER, worldValue == 11)))
            && genome.getAllelePair(BeeChromosomes.FERTILITY).equals(AllelePair.both(Allele.dominant(worldValue == 22 ? 3 : 4)))
            && genome.getActiveValue(BeeChromosomes.SPECIES).equals(EXTRA) && genome.getInactiveValue(BeeChromosomes.SPECIES).equals(EXTRA),
            "Wrong offspring or JEI genome in world " + worldValue);
    }
}
