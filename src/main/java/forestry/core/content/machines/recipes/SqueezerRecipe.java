package forestry.core.content.machines.recipes;

import forestry.api.core.machines.IForestryRecipe;
import com.google.common.base.Preconditions;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.IFluidProduct;
import forestry.api.core.machines.ISqueezerRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import java.util.Optional;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;

import java.util.List;

public class SqueezerRecipe extends MachineRecipe implements ISqueezerRecipe {
	private static final Codec<Optional<ItemStackTemplate>> REMNANT = net.minecraft.util.ExtraCodecs.optionalEmptyMap(ItemStackTemplate.CODEC);
	private static final MapCodec<SqueezerRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(POSITIVE, "processing_steps", "time").forGetter(SqueezerRecipe::getProcessingTime),
		field(Codec.list(Ingredient.CODEC, 1, 9), "ingredients", "resources").forGetter(SqueezerRecipe::getInputs),
		// A fluid product nested under "fluid_product" (dispatch codec): a plain FluidProduct serializes with no "type" key;
		// addon-provided dynamic products (tag resolution, random amount, chance) declare their own "type".
		field(IFluidProduct.CODEC, "fluid_product", "output").forGetter(SqueezerRecipe::getFluidOutput),
		// "remnants" is optional: many squeezer recipes drop no remnant.
		// Templates decode before item defaults bind; an absent remnant represents EMPTY.
		alias(REMNANT.optionalFieldOf("remnants", Optional.empty()), "remnants",
			REMNANT.optionalFieldOf("remnant", Optional.empty()), "remnant").forGetter(r -> r.remnants),
		field(Codec.floatRange(0, 1), "remnants_chance", "chance").forGetter(SqueezerRecipe::getRemnantsChance)
	).apply(instance, (id, time, resources, fluid, remnants, chance) -> new SqueezerRecipe(id, time, resources, fluid, remnants, chance)));
	private static final StreamCodec<RegistryFriendlyByteBuf, SqueezerRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, SqueezerRecipe::legacyId,
		ByteBufCodecs.VAR_INT, SqueezerRecipe::getProcessingTime,
		Ingredient.CONTENTS_STREAM_CODEC.apply(ByteBufCodecs.list(9)), SqueezerRecipe::getInputs,
		IFluidProduct.STREAM_CODEC, SqueezerRecipe::getFluidOutput,
		ByteBufCodecs.optional(ItemStackTemplate.STREAM_CODEC), recipe -> recipe.remnants,
		ByteBufCodecs.FLOAT, SqueezerRecipe::getRemnantsChance,
		SqueezerRecipe::new
	);

	private final int processingTime;
	private final List<Ingredient> resources;
	private final IFluidProduct fluidOutput;
	private final Optional<ItemStackTemplate> remnants;
	private final float remnantsChance;

	public SqueezerRecipe(Identifier id, int processingTime, List<Ingredient> resources, IFluidProduct fluidOutput, ItemStack remnants, float remnantsChance) {
		this(id, processingTime, resources, fluidOutput, remnants.isEmpty() ? Optional.empty() : Optional.of(ItemStackTemplate.fromNonEmptyStack(remnants)), remnantsChance);
	}

	public SqueezerRecipe(Identifier id, int processingTime, List<Ingredient> resources, IFluidProduct fluidOutput, Optional<ItemStackTemplate> remnants, float remnantsChance) {
		this(Optional.of(id), processingTime, resources, fluidOutput, remnants, remnantsChance);
	}

	private SqueezerRecipe(Optional<Identifier> id, int processingTime, List<Ingredient> resources, IFluidProduct fluidOutput, Optional<ItemStackTemplate> remnants, float remnantsChance) {
		super(id);
		Preconditions.checkNotNull(resources);
		Preconditions.checkArgument(!resources.isEmpty() && resources.size() <= 9);
		Preconditions.checkNotNull(fluidOutput);
		Preconditions.checkNotNull(remnants);

		this.processingTime = processingTime;
		this.resources = resources;
		this.fluidOutput = fluidOutput;
		this.remnants = remnants;
		this.remnantsChance = remnantsChance;
	}

	@Override
	public List<Ingredient> getInputs() {
		return this.resources;
	}

	@Override
	public ItemStack getRemnants() {
		return this.remnants.map(ItemStackTemplate::create).orElse(ItemStack.EMPTY);
	}

	@Override
	public float getRemnantsChance() {
		return this.remnantsChance;
	}

	@Override
	public IFluidProduct getFluidOutput() {
		return this.fluidOutput;
	}

	@Override
	public int getProcessingTime() {
		return this.processingTime;
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return ItemStack.EMPTY;
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.SQUEEZER.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.SQUEEZER.type();
	}

	public static final RecipeSerializer<SqueezerRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
