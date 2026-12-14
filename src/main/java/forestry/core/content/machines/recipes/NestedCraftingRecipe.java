package forestry.core.content.machines.recipes;

import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import forestry.api.core.RecipeCodecs;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.item.crafting.ShapelessRecipe;

import java.util.Optional;
import java.util.stream.Stream;

/** Restrict the inner grid to ordinary crafting, without dispatching arbitrary nested machine recipes. */
record NestedCraftingRecipe(CraftingRecipe recipe, Optional<ItemStackTemplate> override) {
	private static final Identifier SHAPED = Identifier.withDefaultNamespace("crafting_shaped");
	private static final Identifier SHAPELESS = Identifier.withDefaultNamespace("crafting_shapeless");

	NestedCraftingRecipe {
		if (!(recipe instanceof ShapedRecipe || recipe instanceof ShapelessRecipe)) {
			throw new IllegalArgumentException("Expected a shaped or shapeless crafting recipe");
		}
	}

	ItemStack result() {
		return override.map(ItemStackTemplate::create).orElseGet(() -> recipe.assemble(CraftingInput.EMPTY));
	}

	// Only the old Java constructors still pass a separate result. Data packs fold it into the grid on read.
	// The vanilla stream drops the pattern and key, so its decoded shape cannot be written back to JSON.
	private static final StreamCodec<RegistryFriendlyByteBuf, ShapedRecipe> SHAPED_STREAM =
		ByteBufCodecs.fromCodecWithRegistries(ShapedRecipe.MAP_CODEC.codec());

	static final StreamCodec<RegistryFriendlyByteBuf, CraftingRecipe> GRID_STREAM = StreamCodec.of((buffer, grid) -> {
		if (grid instanceof ShapedRecipe shaped) {
			buffer.writeBoolean(true);
			SHAPED_STREAM.encode(buffer, shaped);
		} else if (grid instanceof ShapelessRecipe shapeless) {
			buffer.writeBoolean(false);
			ShapelessRecipe.STREAM_CODEC.encode(buffer, shapeless);
		} else {
			throw new IllegalArgumentException("Unsupported nested recipe " + grid.getClass().getName());
		}
	}, buffer -> buffer.readBoolean() ? SHAPED_STREAM.decode(buffer) : ShapelessRecipe.STREAM_CODEC.decode(buffer));

	static final StreamCodec<RegistryFriendlyByteBuf, NestedCraftingRecipe> CARPENTER_STREAM = StreamCodec.composite(
		GRID_STREAM, NestedCraftingRecipe::recipe,
		ByteBufCodecs.optional(ItemStackTemplate.STREAM_CODEC), NestedCraftingRecipe::override,
		NestedCraftingRecipe::new
	);

	static final MapCodec<NestedCraftingRecipe> CARPENTER = new GridCodec(true);
	static final MapCodec<CraftingRecipe> FABRICATOR = new GridCodec(false)
		.xmap(NestedCraftingRecipe::recipe, grid -> new NestedCraftingRecipe(grid, Optional.empty()));

	private static final class GridCodec extends MapCodec<NestedCraftingRecipe> {
		private final boolean carpenter;

		private GridCodec(boolean carpenter) {
			this.carpenter = carpenter;
		}

		@Override
		public <T> Stream<T> keys(DynamicOps<T> ops) {
			return carpenter ? Stream.of(ops.createString("recipe"), ops.createString("result")) : Stream.of(ops.createString("recipe"));
		}

		@Override
		public <T> DataResult<NestedCraftingRecipe> decode(DynamicOps<T> ops, MapLike<T> input) {
			T raw = input.get("recipe");
			if (raw == null) return DataResult.error(() -> "Missing recipe");
			if (carpenter && RecipeCodecs.isExplicitNull(ops, input, "result")) return DataResult.error(() -> "Invalid null result");
			T result = carpenter ? input.get("result") : null;
			// The legacy circuit boards carry their tier on the outer stack, not the placeholder inside.
			boolean legacy = input.get(carpenter ? "time" : "molten") != null;
			if (result != null && !legacy) return DataResult.error(() -> "Use recipe.result instead of outer result");
			T grid = result == null ? raw : ops.set(ops.remove(raw, "result"), "result", result);
			return ops.getMap(grid).flatMap(fields -> type(ops, fields, legacy)).flatMap(type -> {
				if (type.equals(SHAPED)) {
					return ShapedRecipe.MAP_CODEC.codec().parse(ops, grid).map(value -> new NestedCraftingRecipe(value, Optional.empty()));
				}
				if (type.equals(SHAPELESS)) {
					return ShapelessRecipe.MAP_CODEC.codec().parse(ops, grid).map(value -> new NestedCraftingRecipe(value, Optional.empty()));
				}
				return DataResult.<NestedCraftingRecipe>error(() -> "type must be " + SHAPED + " or " + SHAPELESS + ", got " + type);
			}).mapError(error -> "recipe." + error);
		}

		private static <T> DataResult<Identifier> type(DynamicOps<T> ops, MapLike<T> fields, boolean legacy) {
			if (fields.get("type") != null) return Identifier.CODEC.parse(ops, fields.get("type")).mapError(error -> "type: " + error);
			if (RecipeCodecs.isExplicitNull(ops, fields, "type")) return DataResult.error(() -> "Invalid null type");
			if (!legacy) return DataResult.error(() -> "type is required");
			boolean shaped = fields.get("pattern") != null || fields.get("key") != null;
			if (shaped == (fields.get("ingredients") != null)) {
				return DataResult.error(() -> "type cannot be inferred from an ambiguous legacy grid");
			}
			return DataResult.success(shaped ? SHAPED : SHAPELESS);
		}

		@Override
		public <T> RecordBuilder<T> encode(NestedCraftingRecipe grid, DynamicOps<T> ops, RecordBuilder<T> prefix) {
			var encoded = Recipe.CODEC.encodeStart(ops, grid.recipe());
			if (grid.override().isPresent()) {
				encoded = encoded.flatMap(body -> ItemStackTemplate.CODEC.encodeStart(ops, grid.override().get())
					.map(result -> ops.set(ops.remove(body, "result"), "result", result)));
			}
			return prefix.add("recipe", encoded);
		}
	}
}
