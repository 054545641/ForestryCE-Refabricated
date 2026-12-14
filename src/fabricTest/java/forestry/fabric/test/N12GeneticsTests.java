package forestry.fabric.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import forestry.api.IForestryApi;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.apiculture.genetics.IBee;
import forestry.api.core.HumidityType;
import forestry.api.core.TemperatureType;
import forestry.api.core.genetics.ForestrySpeciesTypes;
import forestry.api.core.genetics.alleles.Allele;
import forestry.api.core.genetics.alleles.AllelePair;
import forestry.api.core.genetics.alleles.BeeChromosomes;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import forestry.core.engine.genetics.GenomeCodecs;
import forestry.core.engine.genetics.mutations.MutationConditionHumidity;
import forestry.core.engine.genetics.mutations.MutationConditionTemperature;
import forestry.core.engine.genetics.mutations.MutationRecipe;
import forestry.core.platform.util.SpeciesUtil;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class N12GeneticsTests {
    private static JsonObject mutation() {
        return JsonParser.parseString("""
            {"type":"forestry:bee_mutation","first":"forestry:forest","second":"forestry:marshy",
             "result":"forestry:common","chance":0.5,"result_alleles":{"forestry:fertility":{"value":4,"dominant":true}}}
            """).getAsJsonObject();
    }

    private static void reject(Runnable action, String what) {
        try {
            action.run();
            throw new AssertionError("Accepted " + what);
        } catch (IllegalArgumentException | DecoderException expected) {
            // The old v3 representation is valid structurally. Only the domain check should reject the value.
        }
    }

    @GameTest
    public void reversedClimateRangesFailBeforeProjection(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            for (String kind : List.of("temperature", "humidity")) {
                boolean temperature = kind.equals("temperature");
                Enum<?>[] values = temperature ? TemperatureType.values() : HumidityType.values();
                for (var min : values) {
                    for (var max : values) {
                        if (min.ordinal() <= max.ordinal()) continue; // R7 freezes all ordered pairs and singletons.
                        var raw = mutation();
                        var bounds = new JsonObject();
                        bounds.addProperty("type", "forestry:" + kind);
                        bounds.addProperty("min", min.name());
                        bounds.addProperty("max", max.name());
                        var conditions = new com.google.gson.JsonArray();
                        conditions.add(bounds);
                        raw.add("conditions", conditions);
                        var error = Recipe.CODEC.parse(ops, raw).error().orElseThrow();
                        require(error.message().contains("min") && error.message().contains("max"), "Wrong error " + error);
                        buf.clear();
                        buf.writeVarInt(min.ordinal());
                        buf.writeVarInt(max.ordinal());
                        if (temperature) {
                            reject(() -> new MutationConditionTemperature((TemperatureType) min, (TemperatureType) max), bounds.toString());
                            reject(() -> MutationConditionTemperature.STREAM_CODEC.decode(buf), bounds.toString());
                        } else {
                            reject(() -> new MutationConditionHumidity((HumidityType) min, (HumidityType) max), bounds.toString());
                            reject(() -> MutationConditionHumidity.STREAM_CODEC.decode(buf), bounds.toString());
                        }
                        require(!buf.isReadable(), "Unconsumed climate bounds");
                    }
                }
            }
        } finally {
            buf.release();
        }
        test.succeed();
    }

    @GameTest
    public void sparseIntegerDeclarationsRejectLossyConversions(GameTestHelper test) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        int checked = 0;
        for (var id : List.of(ForestrySpeciesTypes.BEE, ForestrySpeciesTypes.TREE, ForestrySpeciesTypes.BUTTERFLY)) {
            var type = IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypeSafe(id);
            if (type == null) continue;
            var karyotype = type.getKaryotype();
            var alleles = GenomeCodecs.alleleMapCodec(karyotype);
            var overrides = GenomeCodecs.overrideMapCodec(karyotype);
            for (var chromosome : karyotype.getChromosomes()) {
                boolean vector = chromosome == BeeChromosomes.TERRITORY;
                if (!vector && chromosome.valueCodec() != Codec.INT) continue;
                checked++;
                for (String invalid : List.of("1.5", "-0.1", "1e-2", "2147483648", "-2147483649", "4294967297", "18446744073709551617")) {
                    var allele = new JsonObject();
                    allele.add("value", JsonParser.parseString(vector ? "[1," + invalid + ",3]" : invalid));
                    var map = new JsonObject();
                    map.add(chromosome.id().toString(), allele);
                    require(alleles.parse(ops, map).error().isPresent() && overrides.parse(ops, map).error().isPresent(),
                        "Narrowed a genetic declaration " + map);
                    if (id.equals(ForestrySpeciesTypes.BEE)) {
                        var recipe = mutation();
                        recipe.add("result_alleles", map);
                        require(Recipe.CODEC.parse(ops, recipe).error().isPresent(), "Narrowed a mutation " + recipe);
                    }
                    for (String side : List.of("active", "inactive")) {
                        var oneSide = new JsonObject();
                        oneSide.add(side, allele);
                        map.add(chromosome.id().toString(), oneSide);
                        require(overrides.parse(ops, map).error().isPresent(), "Narrowed " + map);
                        var mixed = allele.deepCopy();
                        mixed.add(side, JsonParser.parseString(vector ? "{\"value\":[1,2,3]}" : "{\"value\":2}"));
                        map.add(chromosome.id().toString(), mixed);
                        require(overrides.parse(ops, map).error().isPresent(), "Ignored invalid whole allele " + map);
                    }
                }
                if (!vector) {
                    for (int value : List.of(Integer.MIN_VALUE, 0, Integer.MAX_VALUE)) {
                        var data = JsonParser.parseString("{\"" + chromosome.id() + "\":{\"value\":" + value + ".0}}");
                        require(alleles.parse(ops, data).getOrThrow().get(chromosome.id()).equals(Allele.recessive(value)),
                            "Changed exact integer " + data);
                    }
                }
            }
        }
        require(checked >= 6, "Missing bee or tree integer chromosomes");
        test.succeed();
    }

    @GameTest
    public void exactDeclarationWireAndStoredIndividualsKeepV3Values(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        var species = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST);
        var karyotype = species.getType().getKaryotype();
        var fertility = BeeChromosomes.FERTILITY;
        var territory = BeeChromosomes.TERRITORY;
        var area = new Vec3i(9, 6, 9);
        var genome = species.getDefaultGenome().copyWithPairs(Map.of(
            fertility, new AllelePair<>(Allele.dominant(4), Allele.recessive(2)),
            territory, AllelePair.both(Allele.recessive(area))));
        var queen = species.createIndividual(genome);
        queen.setMate(genome);
        var saved = ItemStack.CODEC.encodeStart(ops, queen.createStack(BeeLifeStage.QUEEN)).getOrThrow();
        var reloaded = (IBee) IIndividualHandlerItem.getIndividual(ItemStack.CODEC.parse(ops, saved).getOrThrow());
        require(reloaded != null && genome.equals(reloaded.getGenome()) && genome.equals(reloaded.getMate()),
            "Lost the queen or mate's active/inactive alleles");
        require(saved.equals(ItemStack.CODEC.encodeStart(ops, reloaded.createStack(BeeLifeStage.QUEEN)).getOrThrow()),
            "Rewrote stored queen NBT");
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            karyotype.getGenomeStreamCodec().encode(buf, genome);
            require(genome.equals(karyotype.getGenomeStreamCodec().decode(buf)) && !buf.isReadable(), "Stored genome wire changed");
            var stream = GenomeCodecs.alleleMapStreamCodec(karyotype);
            buf.clear();
            buf.writeVarInt(2);
            Identifier.STREAM_CODEC.encode(buf, fertility.id());
            ByteBufCodecs.fromCodecWithRegistries(Codec.INT).encode(buf, 4);
            buf.writeBoolean(true);
            Identifier.STREAM_CODEC.encode(buf, territory.id());
            ByteBufCodecs.fromCodecWithRegistries(Vec3i.CODEC).encode(buf, area);
            buf.writeBoolean(false);
            var bytes = ByteBufUtil.getBytes(buf);
            var decoded = stream.decode(buf);
            require(!buf.isReadable() && decoded.equals(Map.of(fertility.id(), Allele.dominant(4), territory.id(), Allele.recessive(area))),
                "Failed to decode a v3 genetic declaration");
            buf.clear();
            stream.encode(buf, decoded);
            require(Arrays.equals(bytes, ByteBufUtil.getBytes(buf)), "Changed v3 integer or vector bytes");
            for (boolean vector : List.of(true, false)) {
                buf.clear();
                buf.writeVarInt(1);
                Identifier.STREAM_CODEC.encode(buf, vector ? territory.id() : fertility.id());
                if (vector) ByteBufCodecs.fromCodecWithRegistries(Codec.DOUBLE.listOf()).encode(buf, List.of(1.0, 1.5, 3.0));
                else ByteBufCodecs.fromCodecWithRegistries(Codec.DOUBLE).encode(buf, 1.5);
                buf.writeBoolean(false);
                reject(() -> stream.decode(buf), "fractional v3 genetic declaration");
            }
        } finally {
            buf.release();
        }
        test.succeed();
    }

    @GameTest
    public void reusedMutationBindsEachHolderWithoutChangingAnExplicitAlias(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var first = ResourceKey.create(Registries.RECIPE, Identifier.parse("test:first"));
        var second = ResourceKey.create(Registries.RECIPE, Identifier.parse("other:second"));
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            for (boolean alias : List.of(false, true)) {
                var raw = mutation();
                if (alias) raw.addProperty("id", first.identifier().toString()); // Alias may equal the first key.
                var shared = (MutationRecipe) Recipe.CODEC.parse(ops, raw).getOrThrow();
                var a = new RecipeHolder<>(first, shared);
                var b = new RecipeHolder<>(second, shared);
                require(a.value() == shared && shared.getId().equals(first.identifier()), "Second holder stole first key");
                for (var holder : List.of(a, b)) {
                    var expected = alias ? first.identifier() : holder.id().identifier();
                    require(expected.equals(holder.value().getId()), "Stale shared mutation key " + holder.id());
                    require(Recipe.CODEC.encodeStart(ops, holder.value()).getOrThrow().equals(mutation()), "Changed mutation payload");
                    buf.clear();
                    RecipeHolder.STREAM_CODEC.encode(buf, holder);
                    var copy = RecipeHolder.STREAM_CODEC.decode(buf);
                    require(!buf.isReadable() && copy.id().equals(holder.id()) && ((MutationRecipe) copy.value()).getId().equals(expected),
                        "Changed holder key or alias on v3 " + holder.id());
                }
            }
        } finally {
            buf.release();
        }
        test.succeed();
    }
}
