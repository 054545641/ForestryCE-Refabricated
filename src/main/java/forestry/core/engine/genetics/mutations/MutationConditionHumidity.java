package forestry.core.engine.genetics.mutations;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import forestry.api.core.climate.IClimateProvider;
import forestry.api.core.HumidityType;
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

public class MutationConditionHumidity implements IMutationCondition {
	private static final String INVALID_RANGE = "Humidity min must not exceed max";
	public static final MapCodec<MutationConditionHumidity> CODEC = Codec.mapPair(
		HumidityType.CODEC.fieldOf("min"), HumidityType.CODEC.fieldOf("max")
	).validate(bounds -> bounds.getFirst().compareTo(bounds.getSecond()) > 0
		? DataResult.error(() -> INVALID_RANGE + ": " + bounds) : DataResult.success(bounds))
		.xmap(bounds -> new MutationConditionHumidity(bounds.getFirst(), bounds.getSecond()),
			condition -> Pair.of(condition.getMin(), condition.getMax()));
	public static final StreamCodec<RegistryFriendlyByteBuf, MutationConditionHumidity> STREAM_CODEC = StreamCodec.composite(
		HumidityType.STREAM_CODEC, MutationConditionHumidity::getMin,
		HumidityType.STREAM_CODEC, MutationConditionHumidity::getMax,
		MutationConditionHumidity::new
	);
	public static final MutationConditionType<MutationConditionHumidity> TYPE = new MutationConditionType<>(CODEC, STREAM_CODEC);

	private final HumidityType minHumidity;
	private final HumidityType maxHumidity;

	public MutationConditionHumidity(HumidityType minHumidity, HumidityType maxHumidity) {
		if (minHumidity.compareTo(maxHumidity) > 0) throw new IllegalArgumentException(INVALID_RANGE);
		this.minHumidity = minHumidity;
		this.maxHumidity = maxHumidity;
	}

	public HumidityType getMin() {
		return this.minHumidity;
	}

	public HumidityType getMax() {
		return this.maxHumidity;
	}

	@Override
	public float modifyChance(Level level, BlockPos pos, IMutation<?> mutation, IGenome genome0, IGenome genome1, IClimateProvider climate, float currentChance) {
		HumidityType biomeHumidity = climate.humidity();

		if (biomeHumidity.ordinal() < this.minHumidity.ordinal() || biomeHumidity.ordinal() > this.maxHumidity.ordinal()) {
			return 0f;
		}
		return currentChance;
	}

	@Override
	public Component getDescription() {
		Component minHumidityString = ClimateHelper.toDisplay(this.minHumidity);

		if (this.minHumidity != this.maxHumidity) {
			Component maxHumidityString = ClimateHelper.toDisplay(this.maxHumidity);
			return Component.translatable("for.mutation.condition.humidity.range", minHumidityString, maxHumidityString);
		} else {
			return Component.translatable("for.mutation.condition.humidity.single", minHumidityString);
		}
	}

	@Override
	public MutationConditionType<?> type() {
		return TYPE;
	}
}
