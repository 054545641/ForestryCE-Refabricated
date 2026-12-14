package forestry.core.content.machines.recipes;

import java.util.Optional;
import forestry.api.core.machines.IForestryRecipe;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;

import forestry.api.core.IProduct;
import forestry.api.core.machines.ICentrifugeRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;

import static forestry.core.content.machines.inventory.InventoryCentrifuge.SLOT_PRODUCT_COUNT;

public class CentrifugeRecipe extends MachineRecipe implements ICentrifugeRecipe {
	private static final String PRODUCT_COUNT_ERROR = "Centrifuge recipes require 1 to " + SLOT_PRODUCT_COUNT + " products";
	// Early v3 servers could send any number of products. Bound the work spent skipping
	// an obsolete declaration without changing the nine-slot limit for new recipes.
	private static final int MAX_LEGACY_PRODUCTS = 256;
	private static final StreamCodec<RegistryFriendlyByteBuf, List<IProduct>> PRODUCTS_STREAM_CODEC =
		StreamCodec.of((buffer, products) -> {
			if (products.isEmpty() || products.size() > SLOT_PRODUCT_COUNT) throw new EncoderException(PRODUCT_COUNT_ERROR);
			IProduct.LIST_STREAM_CODEC.encode(buffer, products);
		}, buffer -> {
			int count = buffer.readVarInt();
			if (count < 0 || count > MAX_LEGACY_PRODUCTS) throw new DecoderException("Invalid legacy centrifuge product count " + count);
			if (count > SLOT_PRODUCT_COUNT) {
				// v3 has no per-recipe byte length. Consume every element to preserve the next recipe.
				for (int i = 0; i < count; i++) IProduct.STREAM_CODEC.decode(buffer);
				return List.of();
			}
			var products = new ArrayList<IProduct>(count);
			for (int i = 0; i < count; i++) products.add(IProduct.STREAM_CODEC.decode(buffer));
			return products;
		});

	private static final MapCodec<CentrifugeRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(POSITIVE, "processing_steps", "time").forGetter(CentrifugeRecipe::getProcessingTime),
		field(Ingredient.CODEC, "ingredient", "input").forGetter(CentrifugeRecipe::getInput),
		nonEmptyList(IProduct.CODEC, SLOT_PRODUCT_COUNT).fieldOf("products").forGetter(CentrifugeRecipe::getAllProducts)
	).apply(instance, CentrifugeRecipe::new));
	private static final StreamCodec<RegistryFriendlyByteBuf, CentrifugeRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, CentrifugeRecipe::legacyId,
		ByteBufCodecs.VAR_INT, CentrifugeRecipe::getProcessingTime,
		Ingredient.CONTENTS_STREAM_CODEC, CentrifugeRecipe::getInput,
		PRODUCTS_STREAM_CODEC, CentrifugeRecipe::getAllProducts,
		CentrifugeRecipe::new
	);

	private final int processingTime;
	private final Ingredient input;
	private final List<IProduct> products;

	public CentrifugeRecipe(Identifier id, int processingTime, Ingredient input, List<IProduct> products) {
		this(Optional.of(id), processingTime, input, products);
		if (this.products.isEmpty()) throw new IllegalArgumentException(PRODUCT_COUNT_ERROR);
	}

	// Only the legacy network decoder can supply an empty list. It denotes a disabled recipe.
	private CentrifugeRecipe(Optional<Identifier> id, int processingTime, Ingredient input, List<IProduct> products) {
		super(id);
		if (products.size() > SLOT_PRODUCT_COUNT) throw new IllegalArgumentException(PRODUCT_COUNT_ERROR);
		this.processingTime = processingTime;
		this.input = input;
		this.products = List.copyOf(products);
	}

	@Override
	public Ingredient getInput() {
		return this.input;
	}

	@Override
	public int getProcessingTime() {
		return this.processingTime;
	}

	@Override
	public List<ItemStack> getProducts(RandomSource random, double outputMult) {
		ArrayList<ItemStack> products = new ArrayList<>();

		for (IProduct entry : this.products) {
			double probability = entry.chance() * outputMult;

			if (probability >= 1.0 || random.nextFloat() < probability) {
				// Dynamic products (e.g. a tag that no loaded mod fills) can yield an empty stack; skip those.
				ItemStack stack = entry.createRandomStack(random);
				if (!stack.isEmpty()) {
					products.add(stack);
				}
			}
		}

		return products;
	}

	@Override
	public List<IProduct> getAllProducts() {
		return this.products;
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return ItemStack.EMPTY;
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.CENTRIFUGE.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.CENTRIFUGE.type();
	}

	public static final RecipeSerializer<CentrifugeRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
