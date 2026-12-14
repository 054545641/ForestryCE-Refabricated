package forestry.api.core;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.PrimitiveCodec;

import java.math.BigDecimal;
import java.util.Optional;

/** Common numeric and field-presence rules for Forestry recipe declarations. */
public final class RecipeCodecs {
    private RecipeCodecs() {}

    // Codec.INT and Codec.LONG narrow Number before validating its range. Keep the original
    // decimal token for JSON and the actual binary value for floating point NBT.
    public static final Codec<Long> EXACT_LONG = new PrimitiveCodec<>() {
        @Override public <T> DataResult<Long> read(DynamicOps<T> ops, T input) {
            return ops.getNumberValue(input).flatMap(number -> {
                try {
                    BigDecimal value = number instanceof Float || number instanceof Double
                        ? new BigDecimal(number.doubleValue()) : new BigDecimal(number.toString());
                    return DataResult.success(value.longValueExact());
                } catch (ArithmeticException | NumberFormatException invalid) {
                    return DataResult.error(() -> "Expected an integer in long range, got " + number);
                }
            });
        }

        @Override public <T> T write(DynamicOps<T> ops, Long value) {
            return ops.createLong(value);
        }
    };

    public static Codec<Integer> intRange(int min, int max) {
        return Codec.of(Codec.intRange(min, max), EXACT_LONG.flatMap(value ->
            value >= min && value <= max ? DataResult.success(value.intValue())
                : DataResult.error(() -> "Expected an integer in " + min + ".." + max + ", got " + value)));
    }

    public static final Codec<Integer> POSITIVE_INT = intRange(1, Integer.MAX_VALUE);
    public static final Codec<Byte> SIGNED_BYTE = Codec.of(Codec.BYTE, intRange(Byte.MIN_VALUE, Byte.MAX_VALUE).map(Integer::byteValue));

    /** JsonOps hides explicit nulls from get(), but retains their keys in entries(). */
    public static <T> boolean isExplicitNull(DynamicOps<T> ops, MapLike<T> input, String name) {
        if (input.get(name) != null) return false;
        T key = ops.createString(name);
        return input.entries().anyMatch(entry -> key.equals(entry.getFirst()));
    }

    public static <A> MapCodec<Optional<A>> optional(String name, Codec<A> codec) {
        return checked(name, codec.optionalFieldOf(name));
    }

    public static <A> MapCodec<A> required(String name, Codec<A> codec) {
        return checked(name, codec.fieldOf(name));
    }

    public static <A> MapCodec<A> optional(String name, Codec<A> codec, A fallback) {
        return checked(name, codec.optionalFieldOf(name, fallback));
    }

    private static <A> MapCodec<A> checked(String name, MapCodec<A> field) {
        return field.mapResult(new MapCodec.ResultFunction<>() {
            @Override public <T> DataResult<A> apply(DynamicOps<T> ops, MapLike<T> input, DataResult<A> result) {
                if (isExplicitNull(ops, input, name)) return DataResult.error(() -> "Invalid null " + name);
                return result.mapError(error -> name + ": " + error);
            }

            @Override public <T> RecordBuilder<T> coApply(DynamicOps<T> ops, A value, RecordBuilder<T> builder) {
                return builder;
            }
        });
    }
}
