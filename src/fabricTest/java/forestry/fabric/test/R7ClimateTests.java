package forestry.fabric.test;

import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import forestry.api.core.ClimateCodecs;
import forestry.api.core.HumidityType;
import forestry.api.core.TemperatureType;
import forestry.api.core.genetics.IMutationCondition;
import forestry.core.engine.genetics.SpeciesCore;
import forestry.core.engine.genetics.mutations.MutationConditionHumidity;
import forestry.core.engine.genetics.mutations.MutationConditionTemperature;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class R7ClimateTests {
    // The position in each frozen table is the v3 VarInt. Never derive it from the current enum order.
    private static final List<String> TEMPERATURES = List.of("icy", "cold", "normal", "warm", "hot", "hellish");
    private static final List<String> HUMIDITIES = List.of("arid", "normal", "damp");

    @GameTest
    @SuppressWarnings("deprecation")
    public void climateEnumsAndLegacyApiShareJsonAndV3Bytes(GameTestHelper test) {
        checkEnum(test, TEMPERATURES, TemperatureType.values(), TemperatureType.CODEC, ClimateCodecs.TEMPERATURE,
            TemperatureType.STREAM_CODEC, ClimateCodecs.TEMPERATURE_STREAM);
        checkEnum(test, HUMIDITIES, HumidityType.values(), HumidityType.CODEC, ClimateCodecs.HUMIDITY,
            HumidityType.STREAM_CODEC, ClimateCodecs.HUMIDITY_STREAM);
        test.succeed();
    }

    private static <E extends Enum<E>> void checkEnum(GameTestHelper test, List<String> names, E[] values,
            Codec<E> current, Codec<E> legacy, StreamCodec<ByteBuf, E> stream, StreamCodec<ByteBuf, E> legacyStream) {
        require(names.size() == values.length, "Climate enum changed since v3: " + Arrays.toString(values));
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            E value = values[i];
            require(value.name().equals(name.toUpperCase(Locale.ROOT)), "Changed v3 ordinal for " + name);
            for (var codec : List.of(current, legacy)) {
                for (var spelling : List.of(name, value.name(), mixedCase(name))) {
                    require(codec.parse(JsonOps.INSTANCE, new JsonPrimitive(spelling)).getOrThrow() == value,
                        "Climate spelling changed value: " + spelling);
                }
                require(codec.encodeStart(JsonOps.INSTANCE, value).getOrThrow().equals(new JsonPrimitive(name)),
                    "Non-canonical climate name for " + value);
            }
            for (var codec : List.of(stream, legacyStream)) {
                require(checkWire(test, codec, value, new byte[]{(byte) i}) == value, "Wrong v3 climate value at " + i);
            }
        }
        for (var codec : List.of(current, legacy)) {
            for (var invalid : List.of(new JsonPrimitive(""), new JsonPrimitive("missing"), new JsonPrimitive("normal "),
                    new JsonPrimitive(1), JsonNull.INSTANCE)) {
                require(codec.parse(JsonOps.INSTANCE, invalid).error().isPresent(), "Accepted invalid climate " + invalid);
            }
        }
        for (var codec : List.of(stream, legacyStream)) {
            rejectWire(test, codec, new byte[]{(byte) names.size()});
            rejectWire(test, codec, new byte[]{-1, -1, -1, -1, 15}); // VarInt -1
        }
    }

    @GameTest
    public void speciesCoreKeepsClimateDefaultsAndV3FieldOrder(GameTestHelper test) {
        var codec = SpeciesCore.MAP_CODEC.codec();
        var fields = JsonParser.parseString("""
            {"genus":"g","species":"s","dominant":true,"secret":true,"complexity":300,"authority":"a","escritoire_color":16909060}
            """).getAsJsonObject();
        for (int t = 0; t < TEMPERATURES.size(); t++) {
            for (int h = 0; h < HUMIDITIES.size(); h++) {
                String temperature = TEMPERATURES.get(t);
                String humidity = HUMIDITIES.get(h);
                var input = fields.deepCopy();
                input.addProperty("temperature", mixedCase(temperature));
                input.addProperty("humidity", humidity.toUpperCase(Locale.ROOT));
                var core = new SpeciesCore("g", "s", true, false, true, 300, "a", 0x01020304,
                    TemperatureType.valueOf(temperature.toUpperCase(Locale.ROOT)), HumidityType.valueOf(humidity.toUpperCase(Locale.ROOT)));
                require(codec.parse(JsonOps.INSTANCE, input).getOrThrow().equals(core), "Wrong species climate: " + input);
                var canonical = fields.deepCopy();
                if (!temperature.equals("normal")) canonical.addProperty("temperature", temperature);
                if (!humidity.equals("normal")) canonical.addProperty("humidity", humidity);
                require(codec.encodeStart(JsonOps.INSTANCE, core).getOrThrow().equals(canonical)
                    && codec.parse(JsonOps.INSTANCE, canonical).getOrThrow().equals(core), "Wrong species defaults: " + canonical);
                // Two UTF strings, three flags, VarInt 300, UTF authority, big-endian color, temperature, humidity.
                byte[] v3 = {1, 'g', 1, 's', 1, 0, 1, (byte) 0xac, 2, 1, 'a', 1, 2, 3, 4, (byte) t, (byte) h};
                require(checkWire(test, SpeciesCore.STREAM_CODEC, core, v3).equals(core), "Wrong species v3 climate: " + core);
            }
        }
        for (String field : List.of("temperature", "humidity")) {
            var invalid = fields.deepCopy();
            invalid.addProperty(field, "missing");
            require(codec.parse(JsonOps.INSTANCE, invalid).error().isPresent(), "Species silently defaulted invalid " + field);
        }
        test.succeed();
    }

    @GameTest
    public void mutationConditionsKeepV3BoundsAndCanonicalNames(GameTestHelper test) {
        checkConditions(test, "forestry:temperature", TEMPERATURES, MutationConditionTemperature.class,
            MutationConditionTemperature.STREAM_CODEC, MutationConditionTemperature::getMin, MutationConditionTemperature::getMax);
        checkConditions(test, "forestry:humidity", HUMIDITIES, MutationConditionHumidity.class,
            MutationConditionHumidity.STREAM_CODEC, MutationConditionHumidity::getMin, MutationConditionHumidity::getMax);
        test.succeed();
    }

    private static <C extends IMutationCondition, E extends Enum<E>> void checkConditions(GameTestHelper test,
            String type, List<String> names, Class<C> conditionClass, StreamCodec<RegistryFriendlyByteBuf, C> stream,
            Function<C, E> min, Function<C, E> max) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (int low = 0; low < names.size(); low++) {
            for (int high = low; high < names.size(); high++) {
                var input = new JsonObject();
                input.addProperty("type", type);
                input.addProperty("min", mixedCase(names.get(low)));
                input.addProperty("max", names.get(high).toUpperCase(Locale.ROOT));
                var condition = conditionClass.cast(IMutationCondition.CODEC.parse(ops, input).getOrThrow());
                var decoded = checkWire(test, stream, condition, new byte[]{(byte) low, (byte) high});
                var canonical = input.deepCopy();
                canonical.addProperty("min", names.get(low));
                canonical.addProperty("max", names.get(high));
                for (var value : List.of(condition, decoded)) {
                    require(min.apply(value).name().equals(names.get(low).toUpperCase(Locale.ROOT))
                        && max.apply(value).name().equals(names.get(high).toUpperCase(Locale.ROOT)), "Wrong climate range: " + input);
                    require(IMutationCondition.CODEC.encodeStart(ops, value).getOrThrow().equals(canonical),
                        "Non-canonical mutation condition: " + input);
                }
            }
        }
        for (String bound : List.of("min", "max")) {
            var invalid = new JsonObject();
            invalid.addProperty("type", type);
            invalid.addProperty("min", "normal");
            invalid.addProperty("max", "normal");
            invalid.addProperty(bound, "missing");
            require(IMutationCondition.CODEC.parse(ops, invalid).error().isPresent(), "Accepted invalid bound: " + invalid);
        }
        rejectWire(test, stream, new byte[]{0, (byte) names.size()});
    }

    private static String mixedCase(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static <T> T checkWire(GameTestHelper test, StreamCodec<? super RegistryFriendlyByteBuf, T> codec, T value, byte[] v3) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
        try {
            buffer.writeBytes(v3);
            var decoded = codec.decode(buffer);
            require(!buffer.isReadable(), "Unread v3 climate bytes for " + value);
            buffer.clear();
            codec.encode(buffer, value);
            require(Arrays.equals(ByteBufUtil.getBytes(buffer), v3), "Changed v3 climate bytes for " + value);
            return decoded;
        } finally {
            buffer.release();
        }
    }

    private static void rejectWire(GameTestHelper test, StreamCodec<? super RegistryFriendlyByteBuf, ?> codec, byte[] invalid) {
        var buffer = new RegistryFriendlyByteBuf(Unpooled.wrappedBuffer(invalid), test.getLevel().registryAccess());
        try {
            codec.decode(buffer);
            throw new AssertionError("Accepted invalid v3 climate ordinal: " + Arrays.toString(invalid));
        } catch (DecoderException | IndexOutOfBoundsException | IllegalArgumentException expected) {
            // A bad ordinal must never map to NORMAL or another valid climate.
        } finally {
            buffer.release();
        }
    }
}
