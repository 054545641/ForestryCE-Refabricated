package forestry.core.content.machines.recipes;

import java.util.Optional;
import forestry.api.core.machines.IForestryRecipe;
import com.google.common.base.Preconditions;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.machines.IStillRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.fluids.FluidTemplate;
import forestry.api.core.fluids.FluidUnits;
import com.mojang.serialization.DataResult;

public class StillRecipe extends MachineRecipe implements IStillRecipe {
	private static final MapCodec<StillRecipe> CODEC = RecordCodecBuilder.<StillRecipe>mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(FluidUnits.POSITIVE_INT, "processing_steps", "time").forGetter(StillRecipe::getCyclesPerUnit),
		field(FluidIngredient.CODEC, "fluid_ingredient", FluidIngredient.LEGACY_CODEC, "input").forGetter(r -> r.input),
		field(FluidTemplate.CODEC, "result_fluid", "output").forGetter(r -> r.output)
	).apply(instance, StillRecipe::new)).validate(StillRecipe::validateBatch);
	private static final StreamCodec<RegistryFriendlyByteBuf, StillRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, StillRecipe::legacyId,
		ByteBufCodecs.VAR_INT, StillRecipe::getCyclesPerUnit,
		FluidIngredient.STREAM_CODEC, recipe -> recipe.input,
		FluidTemplate.STREAM_CODEC, recipe -> recipe.output,
		(id, cycles, input, output) -> validateBatch(new StillRecipe(id, cycles, input, output)).getOrThrow(IllegalArgumentException::new)
	);

	private final int timePerUnit;
	private final FluidIngredient input;
	private final FluidTemplate output;

	public StillRecipe(Identifier id, int timePerUnit, FluidVolume input, FluidVolume output) {
		this(id, timePerUnit, FluidTemplate.from(input), FluidTemplate.from(output));
	}

	public StillRecipe(Identifier id, int timePerUnit, FluidTemplate input, FluidTemplate output) {
		this(Optional.of(id), timePerUnit, FluidIngredient.of(input), output);
		validateBatch(this).getOrThrow(IllegalArgumentException::new);
	}

	private static DataResult<StillRecipe> validateBatch(StillRecipe recipe) {
		if (recipe.timePerUnit <= 0) return DataResult.error(() -> "Still processing_steps must be positive");
		long limit = Long.MAX_VALUE / recipe.timePerUnit;
		return recipe.input.amount() > limit || recipe.output.amount() > limit
			? DataResult.error(() -> "Still batch amount overflows processing_steps")
			: DataResult.success(recipe);
	}

	private StillRecipe(Optional<Identifier> id, int timePerUnit, FluidIngredient input, FluidTemplate output) {
		super(id);
		Preconditions.checkNotNull(input, "Still recipes need an input. Input was null.");
		Preconditions.checkNotNull(output, "Still recipes need an output. Output was null.");

		this.timePerUnit = timePerUnit;
		this.input = input;
		this.output = output;
	}

	@Override
	public int getCyclesPerUnit() {
		return this.timePerUnit;
	}

	@Override
	public FluidVolume getInput() {
		return this.input.representative();
	}

	@Override
	public FluidIngredient getFluidIngredient() {
		return this.input;
	}

	@Override
	public FluidVolume getOutput() {
		return this.output.create();
	}

	@Override
	public boolean matches(FluidVolume input) {
		return this.input.test(input);
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return ItemStack.EMPTY;
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.STILL.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.STILL.type();
	}

	public static final RecipeSerializer<StillRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
