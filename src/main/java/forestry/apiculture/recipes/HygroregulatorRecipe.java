package forestry.apiculture.recipes;

import java.util.Optional;
import forestry.core.content.machines.recipes.MachineRecipe;
import forestry.api.core.machines.IForestryRecipe;
import com.google.common.base.Preconditions;
import forestry.api.core.RecipeCodecs;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.machines.IHygroregulatorRecipe;
import forestry.apiculture.features.ApicultureRecipeTypes;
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

// recipes used by Alveary Hygroregulator
public class HygroregulatorRecipe extends MachineRecipe implements IHygroregulatorRecipe {
	private static final MapCodec<HygroregulatorRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(FluidIngredient.CODEC, "input_fluid", FluidIngredient.LEGACY_CODEC, "liquid").forGetter(r -> r.liquid),
		field(RecipeCodecs.intRange(0, Integer.MAX_VALUE), "retain_time", "time").forGetter(HygroregulatorRecipe::getRetainTime),
		RecipeCodecs.required("humidity_steps", RecipeCodecs.SIGNED_BYTE).forGetter(HygroregulatorRecipe::getHumiditySteps),
		RecipeCodecs.required("temperature_steps", RecipeCodecs.SIGNED_BYTE).forGetter(HygroregulatorRecipe::getTemperatureSteps)
	).apply(instance, HygroregulatorRecipe::new));
	private static final StreamCodec<RegistryFriendlyByteBuf, HygroregulatorRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, HygroregulatorRecipe::legacyId,
		FluidIngredient.STREAM_CODEC, recipe -> recipe.liquid,
		ByteBufCodecs.VAR_INT, HygroregulatorRecipe::getRetainTime,
		ByteBufCodecs.BYTE, HygroregulatorRecipe::getHumiditySteps,
		ByteBufCodecs.BYTE, HygroregulatorRecipe::getTemperatureSteps,
		HygroregulatorRecipe::new
	);

	private final FluidIngredient liquid;
	private final byte humiditySteps;
	private final byte temperatureSteps;
	private final int retainTime;

	public HygroregulatorRecipe(Identifier id, FluidVolume liquid, int retainTime, byte humiditySteps, byte temperatureSteps) {
		this(id, FluidTemplate.from(liquid), retainTime, humiditySteps, temperatureSteps);
	}

	public HygroregulatorRecipe(Identifier id, FluidTemplate liquid, int retainTime, byte humiditySteps, byte temperatureSteps) {
		this(Optional.of(id), FluidIngredient.of(liquid), retainTime, humiditySteps, temperatureSteps);
	}

	private HygroregulatorRecipe(Optional<Identifier> id, FluidIngredient liquid, int retainTime, byte humiditySteps, byte temperatureSteps) {
		super(id);
		Preconditions.checkNotNull(liquid);
		this.liquid = liquid;
		this.retainTime = retainTime;
		this.humiditySteps = humiditySteps;
		this.temperatureSteps = temperatureSteps;
	}

	@Override
	public FluidVolume getInputFluid() {
		return this.liquid.representative();
	}

	@Override
	public FluidIngredient getFluidIngredient() {
		return this.liquid;
	}

	@Override
	public int getRetainTime() {
		return this.retainTime;
	}

	@Override
	public byte getHumiditySteps() {
		return this.humiditySteps;
	}

	@Override
	public byte getTemperatureSteps() {
		return this.temperatureSteps;
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return ItemStack.EMPTY;
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return ApicultureRecipeTypes.HYGROREGULATOR.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return ApicultureRecipeTypes.HYGROREGULATOR.type();
	}

	public static final RecipeSerializer<HygroregulatorRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
