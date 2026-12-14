package forestry.fabric.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import forestry.core.engine.genetics.mutations.MutationRecipe;
import forestry.core.platform.data.GeneticDataLoader;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.resource.v1.DataResourceStore;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;

import java.util.Arrays;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class R8MutationTests {
    private static final int TRAILER = 0x12345678;

    @SuppressWarnings("unchecked")
    private static StreamCodec<RegistryFriendlyByteBuf, MutationRecipe> codec(MutationRecipe recipe) {
        return (StreamCodec<RegistryFriendlyByteBuf, MutationRecipe>) recipe.getSerializer().streamCodec();
    }

    private static JsonObject canonical(GameTestHelper test, Recipe<?> recipe) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var json = Recipe.CODEC.encodeStart(ops, recipe).getOrThrow().getAsJsonObject();
        require(!json.has("id"), "Standalone mutation acquired a fabricated id in JSON");
        return json;
    }

    @GameTest
    public void unboundMutationSurvivesStandaloneAndHolderRoundTrips(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var genetics = ((DataResourceStore) test.getLevel().getServer()).getOrThrow(GeneticDataLoader.KEY);
        int count = 0;
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            for (var entry : genetics.mutations().entrySet()) {
                var key = entry.getKey();
                var expected = canonical(test, entry.getValue());
                var raw = (MutationRecipe) Recipe.CODEC.parse(ops, expected).getOrThrow();
                var stream = codec(raw);
                buf.clear();
                buf.writeInt(1); // Decode from a non-zero reader index.
                stream.encode(buf, raw);
                Recipe.STREAM_CODEC.encode(buf, raw);
                buf.writeInt(TRAILER);
                buf.readInt();
                int start = buf.readerIndex();
                require(buf.readVarInt() == -1, "Missing standalone marker at " + key);
                buf.readerIndex(start);
                var decoded = stream.decode(buf);
                var dispatched = (MutationRecipe) Recipe.STREAM_CODEC.decode(buf);
                require(buf.readInt() == TRAILER && !buf.isReadable(), "Mutation read into the next record: " + key);
                require(expected.equals(canonical(test, decoded)) && expected.equals(canonical(test, dispatched)), "Standalone mutation changed: " + key);
                // Different future holders must be free to supply their own keys.
                var other = key.withPath("other/" + key.getPath());
                var holder = new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, key), decoded);
                new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, other), dispatched);
                require(decoded.getId().equals(key) && dispatched.getId().equals(other), "Standalone decode invented an alias: " + key);
                buf.clear();
                RecipeHolder.STREAM_CODEC.encode(buf, holder);
                byte[] actual = ByteBufUtil.getBytes(buf);
                var copy = RecipeHolder.STREAM_CODEC.decode(buf);
                require(!buf.isReadable() && copy.id().equals(holder.id()) && ((MutationRecipe) copy.value()).getId().equals(key),
                    "Holder did not retain the resource key " + key);
                buf.clear();
                RecipeHolder.STREAM_CODEC.encode(buf, new RecipeHolder<>(holder.id(), entry.getValue()));
                require(Arrays.equals(actual, ByteBufUtil.getBytes(buf)), "Binding changed the v3 holder bytes: " + key);
                count++;
            }
        } finally {
            buf.release();
        }
        require(count == P33MutationTests.expectedCounts().values().stream().mapToInt(Integer::intValue).sum(),
            "Missing built-in mutation coverage: " + count);
        System.out.println("FORESTRY_R8_UNBOUND_VERIFIED mutations=" + count);
        test.succeed();
    }

    @GameTest
    public void legacyAliasAndUnboundBodiesDifferOnlyByTheirPrefix(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var ops = registries.createSerializationContext(JsonOps.INSTANCE);
        var input = JsonParser.parseString("""
            {"type":"forestry:bee_mutation","first":"forestry:forest","second":"forestry:marshy",
             "result":"forestry:common","chance":0.375,"conditions":[{"type":"forestry:cave"}],
             "result_alleles":{"forestry:fertility":{"value":4,"dominant":true}}}
            """).getAsJsonObject();
        var raw = (MutationRecipe) Recipe.CODEC.parse(ops, input).getOrThrow();
        var alias = Identifier.parse("legacy:" + "a".repeat(160));
        input.addProperty("id", alias.toString());
        var legacy = (MutationRecipe) Recipe.CODEC.parse(ops, input).getOrThrow();
        var buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            var stream = codec(raw);
            stream.encode(buf, raw);
            require(buf.readVarInt() == -1, "Unbound body must not send an identifier");
            byte[] body = ByteBufUtil.getBytes(buf);
            buf.clear();
            stream.encode(buf, legacy);
            require(Identifier.STREAM_CODEC.decode(buf).equals(alias) && Arrays.equals(body, ByteBufUtil.getBytes(buf)),
                "Legacy prefix or condition/allele bytes changed");
            buf.readerIndex(0);
            var copy = stream.decode(buf);
            copy.bindHolder(Identifier.parse("pack:some_path"));
            require(copy.getId().equals(alias) && canonical(test, copy).equals(canonical(test, raw)) && !buf.isReadable(),
                "The holder replaced a legacy alias or lost custom fields");
            buf.clear();
            buf.writeVarInt(-2);
            buf.writeBytes(body);
            try {
                stream.decode(buf);
                throw new AssertionError("Non-marker negative identifier length was accepted");
            } catch (DecoderException expected) {
                // Only -1 is reserved for a standalone mutation.
            }
            buf.clear();
            buf.writeVarInt(-1);
            try {
                stream.decode(buf);
                throw new AssertionError("Truncated standalone mutation was accepted");
            } catch (IndexOutOfBoundsException | DecoderException expected) {
                // The body is still mandatory.
            }
        } finally {
            buf.release();
        }
        test.succeed();
    }
}
