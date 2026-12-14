package forestry.core.content.machines.recipes;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import com.mojang.datafixers.util.Either;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.crafting.Ingredient;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;

import forestry.api.core.RecipeCodecs;
import forestry.api.core.machines.IForestryRecipe;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.resources.Identifier;

/** The holder owns the persistent key. Only legacy declarations carry a separate alias. */
public abstract class MachineRecipe implements IForestryRecipe {
	protected static final MapCodec<Optional<Identifier>> LEGACY_ID = RecipeCodecs.optional("id", Identifier.CODEC);
	protected static final StreamCodec<ByteBuf, Optional<Identifier>> WIRE_ID =
		ByteBufCodecs.optional(Identifier.STREAM_CODEC);
	protected static final Codec<Integer> POSITIVE = RecipeCodecs.POSITIVE_INT;

	private final Optional<Identifier> alias;
	private Identifier holderId;

	protected MachineRecipe(Optional<Identifier> alias) {
		this.alias = alias;
	}

	protected Optional<Identifier> legacyId() {
		return this.alias;
	}

	public void bindHolder(Identifier key) {
		if (this.holderId == null) {
			this.holderId = key;
		}
	}

	@Override
	public Identifier getId() {
		return this.alias.orElseGet(() -> Objects.requireNonNull(this.holderId, "Recipe has no holder yet"));
	}

	protected static <A> MapCodec<A> field(Codec<A> codec, String name, String oldName) {
		return field(codec, name, codec, oldName);
	}

	// A minimum of one inside ListCodec masks a bad first element as "list too short".
	// Check non-emptiness after decoding so the field error survives.
	protected static <A> Codec<List<A>> nonEmptyList(Codec<A> element, int maximum) {
		return Codec.list(element, 0, maximum).validate(values -> values.isEmpty()
			? DataResult.error(() -> "Expected 1 to " + maximum + " entries") : DataResult.success(values));
	}

	/** Only box and plan accept [] as the old spelling for no item. */
	protected static MapCodec<Optional<Ingredient>> optionalSlot(String name) {
		Codec<Optional<Ingredient>> slot = Codec.either(Codec.list(Codec.PASSTHROUGH, 0, 0), Ingredient.CODEC)
			.xmap(either -> either.right(), value -> Either.right(value.orElseThrow()));
		return RecipeCodecs.optional(name, slot, Optional.empty());
	}

	protected static <A> MapCodec<A> field(Codec<A> codec, String name, Codec<A> legacy, String oldName) {
		return alias(codec.fieldOf(name), name, legacy.fieldOf(oldName), oldName);
	}

	/** Pick by presence, never by parse success. Compare both spellings in their canonical form. */
	protected static <A> MapCodec<A> alias(MapCodec<A> current, String name, MapCodec<A> legacy, String oldName) {
		return new MapCodec<>() {
			@Override
			public <T> Stream<T> keys(DynamicOps<T> ops) {
				return Stream.of(ops.createString(name), ops.createString(oldName));
			}

			@Override
			public <T> DataResult<A> decode(DynamicOps<T> ops, MapLike<T> input) {
				if (RecipeCodecs.isExplicitNull(ops, input, oldName)) return DataResult.error(() -> "Invalid null " + oldName);
				if (RecipeCodecs.isExplicitNull(ops, input, name)) return DataResult.error(() -> "Invalid null " + name);
				if (input.get(oldName) == null) {
					return current.decode(ops, input).mapError(error -> name + ": " + error);
				}
				DataResult<A> old = legacy.decode(ops, input).mapError(error -> oldName + ": " + error);
				if (input.get(name) == null) return old;
				var parsed = current.decode(ops, input).mapError(error -> name + ": " + error);
				return parsed.flatMap(value -> old.flatMap(previous -> {
					var codec = current.codec();
					var left = codec.encodeStart(ops, previous);
					var right = codec.encodeStart(ops, value);
					return left.apply2stable(Objects::equals, right).flatMap(equal -> equal
						? DataResult.success(value)
						: DataResult.error(() -> "Conflicting " + name + " and " + oldName
							+ (input.get("id") == null ? "" : " in " + input.get("id"))));
				}));
			}

			@Override
			public <T> RecordBuilder<T> encode(A value, DynamicOps<T> ops, RecordBuilder<T> prefix) {
				return current.encode(value, ops, prefix);
			}
		};
	}
}
