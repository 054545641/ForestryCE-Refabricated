package forestry.core.content.machines.recipes;

import java.util.Optional;
import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import net.minecraft.world.item.crafting.Ingredient;
import forestry.api.core.machines.IForestryRecipe;
import com.google.common.base.Preconditions;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.machines.ISmelterRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.platform.config.ForestryConfig;
import forestry.core.platform.data.LogicalData;
import forestry.core.platform.util.InventoryCrafting;
import net.minecraft.util.context.ContextMap;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplayContext;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import forestry.api.core.RecipeCodecs;
import forestry.api.core.machines.CountedIngredient;

import javax.annotation.Nullable;
import java.util.Comparator;
import java.util.List;

public class SmelterRecipe extends MachineRecipe implements ISmelterRecipe {
	// Decode through Ingredient so tags use the reload's lookup, including tags not yet bound.
	private static final Codec<Ingredient> TAG = new Codec<>() {
		@Override
		public <T> DataResult<Pair<Ingredient, T>> decode(DynamicOps<T> ops, T input) {
			return Identifier.CODEC.parse(ops, input).flatMap(id -> Ingredient.CODEC.decode(ops, ops.createString("#" + id)));
		}

		@Override
		public <T> DataResult<T> encode(Ingredient ingredient, DynamicOps<T> ops, T prefix) {
			return Identifier.CODEC.encode(((SlotDisplay.TagSlotDisplay) ingredient.display()).tag().location(), ops, prefix);
		}
	};

	private record Result(Optional<Ingredient> tag, Optional<Ingredient> explicit, int count) {
		private static Result from(CountedIngredient output) {
			var ingredient = output.ingredient();
			boolean tag = ingredient.getCustomIngredient() == null && ingredient.display() instanceof SlotDisplay.TagSlotDisplay;
			return tag ? new Result(Optional.of(ingredient), Optional.empty(), output.count())
				: new Result(Optional.empty(), Optional.of(ingredient), output.count());
		}
	}

	private static final Codec<CountedIngredient> RESULT = RecordCodecBuilder.<Result>create(instance -> instance.group(
		RecipeCodecs.optional("tag", TAG).forGetter(Result::tag),
		RecipeCodecs.optional("ingredient", Ingredient.CODEC).forGetter(Result::explicit),
		RecipeCodecs.optional("count", RecipeCodecs.intRange(1, 99), 1).forGetter(Result::count)
	).apply(instance, Result::new)).comapFlatMap(result -> result.tag.isPresent() == result.explicit.isPresent()
		? DataResult.error(() -> "Expected exactly one of result.tag or result.ingredient")
		: DataResult.success(new CountedIngredient(result.tag.or(() -> result.explicit).orElseThrow(), result.count)), Result::from);

	private static final Codec<CountedIngredient> LEGACY_OUTPUT = CountedIngredient.NESTED_CODEC.validate(output ->
		output.count() <= 99 ? DataResult.success(output) : DataResult.error(() -> "output.count must be in 1..99"));

	private static final MapCodec<SmelterRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(nonEmptyList(CountedIngredient.NESTED_CODEC, 9), "ingredients", "inputs").forGetter(SmelterRecipe::getInputs),
		field(RESULT, "result", LEGACY_OUTPUT, "output").forGetter(recipe -> recipe.output),
		field(POSITIVE, "processing_steps", "processingTime").forGetter(SmelterRecipe::getProcessingTime)
	).apply(instance, (id, inputs, output, time) -> new SmelterRecipe(id, inputs, output, time, null)));
	private static final StreamCodec<RegistryFriendlyByteBuf, SmelterRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, SmelterRecipe::legacyId,
		CountedIngredient.STREAM_CODEC.apply(ByteBufCodecs.list(9)), SmelterRecipe::getInputs,
		CountedIngredient.STREAM_CODEC, recipe -> recipe.output,
		ByteBufCodecs.VAR_INT, SmelterRecipe::getProcessingTime,
		ItemStack.OPTIONAL_STREAM_CODEC, recipe -> LogicalData.withServerSnapshot(recipe::getOutput),
		SmelterRecipe::new
	);

	private final List<CountedIngredient> inputs;
	private final CountedIngredient output;
	private final int processingTime;
	// Null on the server. An empty synchronized stack means the tag had no result.
	@Nullable private final ItemStack synchronizedOutput;

	public SmelterRecipe(Identifier id, List<CountedIngredient> inputs, CountedIngredient output, int processingTime) {
		this(Optional.of(id), inputs, output, processingTime, null);
	}

	private SmelterRecipe(Optional<Identifier> id, List<CountedIngredient> inputs, CountedIngredient output, int processingTime, @Nullable ItemStack synchronizedOutput) {
		super(id);
		Preconditions.checkNotNull(inputs);
		Preconditions.checkArgument(!inputs.isEmpty() && inputs.size() <= 9);
		Preconditions.checkNotNull(output);

		this.inputs = inputs;
		this.output = output;
		this.processingTime = processingTime;
		this.synchronizedOutput = synchronizedOutput;
	}

	@Override
	public List<CountedIngredient> getInputs() {
		return this.inputs;
	}

	@Override
	public ItemStack getOutput() {
		if (this.synchronizedOutput != null) return this.synchronizedOutput.copy();
		// Resolve after tag binding. A custom ingredient can display a tag without being one.
		var ingredient = this.output.ingredient();
		if (ingredient.getCustomIngredient() == null && ingredient.display() instanceof SlotDisplay.TagSlotDisplay) {
			var preferred = ForestryConfig.SERVER.preferredResultNamespaces.get();
			var order = Comparator.<Holder<Item>>comparingInt(holder -> {
				int rank = preferred.indexOf(holder.unwrapKey().orElseThrow().identifier().getNamespace());
				return rank < 0 ? Integer.MAX_VALUE : rank;
			}).thenComparing(holder -> holder.unwrapKey().orElseThrow().identifier());
			return ingredient.items().min(order)
				.map(item -> new ItemStack(item, this.output.count())).orElse(ItemStack.EMPTY);
		}
		if (ingredient.getCustomIngredient() != null) {
			// items() exposes only item holders. Resolve the actual stack, including its component patch.
			var server = LogicalData.isServer() ? LogicalData.server() : null;
			var level = server == null ? null : server.overworld();
			var context = level == null ? new ContextMap.Builder().create(SlotDisplayContext.CONTEXT) : SlotDisplayContext.fromLevel(level);
			for (var stack : ingredient.display().resolveForStacks(context)) {
				if (!stack.isEmpty() && ingredient.test(stack)) return stack.copyWithCount(this.output.count());
			}
		}
		return ingredient.items().map(item -> new ItemStack(item, this.output.count()))
			.filter(ingredient::test).findFirst().orElse(ItemStack.EMPTY);
	}

	@Override
	public int getProcessingTime() {
		return this.processingTime;
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return getOutput();
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.SMELTER.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.SMELTER.type();
	}

	/**
	 * Used to see if a smelter holds enough resources to alloy a certain recipe.
	 *
	 * @param recipe   The smelter recipe to check against
	 * @param contents The contents of the given smelter
	 * @return Whether the contents of the smelter are sufficient to alloy the given recipe
	 */
	public static boolean canAlloy(ISmelterRecipe recipe, List<ItemStack> contents) {
		return InventoryCrafting.createCountedConsume(recipe.getInputs(), contents).length > 0;
	}

	@Override
	public String toString() {
		return legacyId() + "= \n[ " + this.inputs + " ]: " + this.output;
	}

	public static final RecipeSerializer<SmelterRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);

}
