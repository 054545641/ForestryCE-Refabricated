package forestry.core.content.machines.recipes;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import forestry.api.core.machines.IForestryRecipe;
import com.google.common.base.Preconditions;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.machines.IFermenterRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.material.Fluid;
import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.fluids.FluidTemplate;
import forestry.api.core.fluids.FluidUnits;

public class FermenterRecipe extends MachineRecipe implements IFermenterRecipe {
	private static final BigDecimal MAX_MILLIBUCKETS = BigDecimal.valueOf(Long.MAX_VALUE / FluidUnits.DROPLETS_PER_MILLIBUCKET);

	/** Whole mB for a batch, or -1 if its multipliers or converted droplet count are invalid. */
	public static long outputMilliBuckets(int fermented, float recipeModifier, float resourceModifier) {
		return cycleOutput(0, fermented, recipeModifier, resourceModifier).milliBuckets();
	}

	public record CycleOutput(long milliBuckets, int processed) {
		private static final CycleOutput INVALID = new CycleOutput(-1, 0);
	}

	/** Pay the difference between cumulative totals. An exact whole mB boundary needs no carry. */
	public static CycleOutput cycleOutput(int processed, int fermented, float recipeModifier, float resourceModifier) {
		if (processed < 0 || fermented < 0 || processed > Integer.MAX_VALUE - fermented
			|| !Float.isFinite(recipeModifier) || recipeModifier <= 0
			|| !Float.isFinite(resourceModifier) || resourceModifier <= 0) return CycleOutput.INVALID;
		// Use the declared decimal values so e.g. 250 * 0.01f rounds up from exactly 2.5 mB.
		BigDecimal rate = new BigDecimal(Float.toString(recipeModifier)).multiply(new BigDecimal(Float.toString(resourceModifier)));
		BigDecimal exact = rate.multiply(BigDecimal.valueOf(processed + fermented));
		BigDecimal rounded = exact.setScale(0, RoundingMode.HALF_UP);
		if (rounded.compareTo(MAX_MILLIBUCKETS) > 0) return CycleOutput.INVALID;
		long previous = processed == 0 ? 0 : rate.multiply(BigDecimal.valueOf(processed)).setScale(0, RoundingMode.HALF_UP).longValueExact();
		return new CycleOutput(rounded.longValueExact() - previous, exact.compareTo(rounded) == 0 ? 0 : processed + fermented);
	}

	private static final MapCodec<FermenterRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		alias(Ingredient.CODEC.optionalFieldOf("ingredient"), "ingredient", Ingredient.CODEC.optionalFieldOf("resource"), "resource").forGetter(FermenterRecipe::getInputItem),
		field(FluidUnits.POSITIVE_INT, "fermentation_value", "fermentationValue").forGetter(FermenterRecipe::getFermentationValue),
		field(Codec.floatRange(Float.MIN_VALUE, Float.MAX_VALUE), "result_amount_multiplier", "modifier").forGetter(FermenterRecipe::getModifier),
		field(BuiltInRegistries.FLUID.byNameCodec().validate(fluid -> fluid == net.minecraft.world.level.material.Fluids.EMPTY
			? com.mojang.serialization.DataResult.error(() -> "Empty fermentation result")
			: com.mojang.serialization.DataResult.success(fluid)), "result_fluid", "output").forGetter(FermenterRecipe::getOutput),
		field(FluidIngredient.CODEC, "fluid_ingredient", FluidIngredient.LEGACY_CODEC, "fluidResource").forGetter(r -> r.fluidResource)
	).apply(instance, (id, resource, value, mod, out, fluidRes) -> new FermenterRecipe(id, resource, value, mod, out, fluidRes)));
	private static final StreamCodec<RegistryFriendlyByteBuf, FermenterRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, FermenterRecipe::legacyId,
		Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC, FermenterRecipe::getInputItem,
		ByteBufCodecs.VAR_INT, FermenterRecipe::getFermentationValue,
		ByteBufCodecs.FLOAT, FermenterRecipe::getModifier,
		ByteBufCodecs.registry(Registries.FLUID), FermenterRecipe::getOutput,
		FluidIngredient.STREAM_CODEC, FermenterRecipe::getFluidIngredient,
		FermenterRecipe::new
	);

	private final Optional<Ingredient> resource;
	private final int fermentationValue;
	private final float modifier;
	private final Fluid output;
	private final FluidIngredient fluidResource;

	public FermenterRecipe(Identifier id, Ingredient resource, int fermentationValue, float modifier, Fluid output, FluidVolume fluidResource) {
		this(id, resource, fermentationValue, modifier, output, FluidTemplate.from(fluidResource));
	}

	public FermenterRecipe(Identifier id, Ingredient resource, int fermentationValue, float modifier, Fluid output, FluidTemplate fluidResource) {
		this(id, Optional.of(resource), fermentationValue, modifier, output, fluidResource);
	}

	public FermenterRecipe(Identifier id, Optional<Ingredient> resource, int fermentationValue, float modifier, Fluid output, FluidVolume fluidResource) {
		this(id, resource, fermentationValue, modifier, output, FluidTemplate.from(fluidResource));
	}

	public FermenterRecipe(Identifier id, Optional<Ingredient> resource, int fermentationValue, float modifier, Fluid output, FluidTemplate fluidResource) {
		this(Optional.of(id), resource, fermentationValue, modifier, output, FluidIngredient.of(fluidResource));
	}

	private FermenterRecipe(Optional<Identifier> id, Optional<Ingredient> resource, int fermentationValue, float modifier, Fluid output, FluidIngredient fluidResource) {
		super(id);
		Preconditions.checkNotNull(resource, "Fermenter Resource cannot be null!");
		Preconditions.checkNotNull(output, "Fermenter Output cannot be null!");
		Preconditions.checkNotNull(fluidResource, "Fermenter Liquid cannot be null!");

		this.resource = resource;
		this.fermentationValue = fermentationValue;
		this.modifier = modifier;
		this.output = output;
		this.fluidResource = fluidResource;
	}

	public FermenterRecipe(Identifier id, int fermentationValue, float modifier, Fluid output, FluidVolume fluidResource) {
		this(id, fermentationValue, modifier, output, FluidTemplate.from(fluidResource));
	}

	public FermenterRecipe(Identifier id, int fermentationValue, float modifier, Fluid output, FluidTemplate fluidResource) {
		this(id, Optional.empty(), fermentationValue, modifier, output, fluidResource);
	}

	@Override
	public Optional<Ingredient> getInputItem() {
		return this.resource;
	}

	@Override
	public FluidVolume getInputFluid() {
		return this.fluidResource.representative();
	}

	@Override
	public FluidIngredient getFluidIngredient() {
		return this.fluidResource;
	}

	@Override
	public int getFermentationValue() {
		return this.fermentationValue;
	}

	@Override
	public float getModifier() {
		return this.modifier;
	}

	@Override
	public Fluid getOutput() {
		return this.output;
	}

	@Override
	public boolean matches(ItemStack inputItem, FluidVolume inputFluid) {
		return Ingredient.testOptionalIngredient(this.resource, inputItem) && this.fluidResource.test(inputFluid);
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return ItemStack.EMPTY;
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.FERMENTER.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.FERMENTER.type();
	}

	public static final RecipeSerializer<FermenterRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
