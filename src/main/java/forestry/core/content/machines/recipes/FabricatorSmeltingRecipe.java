package forestry.core.content.machines.recipes;

import java.util.Optional;
import forestry.api.core.machines.IForestryRecipe;
import com.google.common.base.Preconditions;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.machines.IFabricatorSmeltingRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.fluids.FluidTemplate;

public class FabricatorSmeltingRecipe extends MachineRecipe implements IFabricatorSmeltingRecipe {
	private static final MapCodec<FabricatorSmeltingRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(Ingredient.CODEC, "ingredient", "resource").forGetter(FabricatorSmeltingRecipe::getInput),
		field(FluidTemplate.CODEC, "result_fluid", "product").forGetter(r -> r.product),
		field(POSITIVE, "melting_point", "melting").forGetter(FabricatorSmeltingRecipe::getMeltingPoint)
	).apply(instance, FabricatorSmeltingRecipe::new));
	private static final StreamCodec<RegistryFriendlyByteBuf, FabricatorSmeltingRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, FabricatorSmeltingRecipe::legacyId,
		Ingredient.CONTENTS_STREAM_CODEC, FabricatorSmeltingRecipe::getInput,
		FluidTemplate.STREAM_CODEC, recipe -> recipe.product,
		ByteBufCodecs.VAR_INT, FabricatorSmeltingRecipe::getMeltingPoint,
		FabricatorSmeltingRecipe::new
	);

	private final Ingredient resource;
	private final FluidTemplate product;
	private final int meltingPoint;

	public FabricatorSmeltingRecipe(Identifier id, Ingredient resource, FluidVolume molten, int meltingPoint) {
		this(id, resource, FluidTemplate.from(molten), meltingPoint);
	}

	public FabricatorSmeltingRecipe(Identifier id, Ingredient resource, FluidTemplate molten, int meltingPoint) {
		this(Optional.of(id), resource, molten, meltingPoint);
	}

	private FabricatorSmeltingRecipe(Optional<Identifier> id, Ingredient resource, FluidTemplate molten, int meltingPoint) {
		super(id);
		Preconditions.checkNotNull(resource);
		Preconditions.checkArgument(!resource.isEmpty());
		Preconditions.checkNotNull(molten);

		this.resource = resource;
		this.product = molten;
		this.meltingPoint = meltingPoint;
	}

	@Override
	public Ingredient getInput() {
		return this.resource;
	}

	@Override
	public FluidVolume getResultFluid() {
		return this.product.create();
	}

	@Override
	public int getMeltingPoint() {
		return this.meltingPoint;
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return ItemStack.EMPTY;
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.FABRICATOR_SMELTING.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.FABRICATOR_SMELTING.type();
	}

	public static final RecipeSerializer<FabricatorSmeltingRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
