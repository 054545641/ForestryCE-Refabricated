package forestry.core.content.machines.recipes;

import java.util.Optional;
import forestry.api.core.machines.IForestryRecipe;
import com.google.common.base.Preconditions;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.machines.IMoistenerRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;

public class MoistenerRecipe extends MachineRecipe implements IMoistenerRecipe {
	private static final MapCodec<MoistenerRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(Ingredient.CODEC, "ingredient", "resource").forGetter(MoistenerRecipe::getInput),
		field(ItemStackTemplate.CODEC, "result", "product").forGetter(r -> r.product),
		field(POSITIVE, "processing_time", "time").forGetter(MoistenerRecipe::getTimePerItem)
	).apply(instance, MoistenerRecipe::new));
	private static final StreamCodec<RegistryFriendlyByteBuf, MoistenerRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, MoistenerRecipe::legacyId,
		Ingredient.CONTENTS_STREAM_CODEC, MoistenerRecipe::getInput,
		ItemStackTemplate.STREAM_CODEC, recipe -> recipe.product,
		ByteBufCodecs.VAR_INT, MoistenerRecipe::getTimePerItem,
		MoistenerRecipe::new
	);

	private final int timePerItem;
	private final Ingredient resource;
	private final ItemStackTemplate product;

	public MoistenerRecipe(Identifier id, Ingredient resource, ItemStack product, int timePerItem) {
		this(id, resource, ItemStackTemplate.fromNonEmptyStack(product), timePerItem);
	}

	public MoistenerRecipe(Identifier id, Ingredient resource, ItemStackTemplate product, int timePerItem) {
		this(Optional.of(id), resource, product, timePerItem);
	}

	private MoistenerRecipe(Optional<Identifier> id, Ingredient resource, ItemStackTemplate product, int timePerItem) {
		super(id);
		Preconditions.checkNotNull(resource, "Resource cannot be null");
		Preconditions.checkNotNull(product, "Product cannot be null");

		this.timePerItem = timePerItem;
		this.resource = resource;
		this.product = product;
	}

	@Override
	public int getTimePerItem() {
		return timePerItem;
	}

	@Override
	public Ingredient getInput() {
		return resource;
	}

	@Override
	public ItemStack getProduct() {
		return this.product.create();
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return this.product.create();
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.MOISTENER.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.MOISTENER.type();
	}

	public static final RecipeSerializer<MoistenerRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
