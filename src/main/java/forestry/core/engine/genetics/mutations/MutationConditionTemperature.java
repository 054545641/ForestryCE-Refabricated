package forestry.core.engine.genetics.mutations;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import forestry.api.core.climate.IClimateProvider;
import forestry.api.core.TemperatureType;
import forestry.api.core.genetics.ClimateHelper;
import forestry.api.core.genetics.IGenome;
import forestry.api.core.genetics.IMutation;
import forestry.api.core.genetics.IMutationCondition;
import forestry.api.core.genetics.MutationConditionType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.level.Level;

public class MutationConditionTemperature implements IMutationCondition {
	private static final String INVALID_RANGE = "Temperature min must not exceed max";
	public static final MapCodec<MutationConditionTemperature> CODEC = Codec.mapPair(
		TemperatureType.CODEC.fieldOf("min"), TemperatureType.CODEC.fieldOf("max")
	).validate(bounds -> bounds.getFirst().compareTo(bounds.getSecond()) > 0
		? DataResult.error(() -> INVALID_RANGE + ": " + bounds) : DataResult.success(bounds))
		.xmap(bounds -> new MutationConditionTemperature(bounds.getFirst(), bounds.getSecond()),
			condition -> Pair.of(condition.getMin(), condition.getMax()));
	public static final StreamCodec<RegistryFriendlyByteBuf, MutationConditionTemperature> STREAM_CODEC = StreamCodec.composite(
		TemperatureType.STREAM_CODEC, MutationConditionTemperature::getMin,
		TemperatureType.STREAM_CODEC, MutationConditionTemperature::getMax,
		MutationConditionTemperature::new
	);
	public static final MutationConditionType<MutationConditionTemperature> TYPE = new MutationConditionType<>(CODEC, STREAM_CODEC);

	private final TemperatureType minTemperature;
	private final TemperatureType maxTemperature;

	public MutationConditionTemperature(TemperatureType minTemperature, TemperatureType maxTemperature) {
		if (minTemperature.compareTo(maxTemperature) > 0) throw new IllegalArgumentException(INVALID_RANGE);
		this.minTemperature = minTemperature;
		this.maxTemperature = maxTemperature;
	}

	public TemperatureType getMin() {
		return this.minTemperature;
	}

	public TemperatureType getMax() {
		return this.maxTemperature;
	}

	@Override
	public float modifyChance(Level level, BlockPos pos, IMutation<?> mutation, IGenome genome0, IGenome genome1, IClimateProvider climate, float currentChance) {
		TemperatureType biomeTemperature = climate.temperature();

		if (biomeTemperature.ordinal() < this.minTemperature.ordinal() || biomeTemperature.ordinal() > this.maxTemperature.ordinal()) {
			return 0f;
		}
		return currentChance;
	}

	@Override
	public Component getDescription() {
		Component minString = ClimateHelper.toDisplay(this.minTemperature);

		if (this.minTemperature != this.maxTemperature) {
			Component maxString = ClimateHelper.toDisplay(this.maxTemperature);
			return Component.translatable("for.mutation.condition.temperature.range", minString, maxString);
		} else {
			return Component.translatable("for.mutation.condition.temperature.single", minString);
		}
	}

	@Override
	public MutationConditionType<?> type() {
		return TYPE;
	}
}
