package forestry.api.core;

import com.mojang.serialization.Codec;

import forestry.api.ForestryTags;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.biome.Biome;

import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Many things Forestry use temperature and humidity of a biome to determine whether they can or how they can work or spawn at a given location.
 * <p>
 * This enum concerns humidity.
 */
public enum HumidityType implements StringRepresentable {
	ARID(ForestryTags.Biomes.ARID_HUMIDITY, 0xaad0db),
	NORMAL(ForestryTags.Biomes.NORMAL_HUMIDITY, 0x4b7bff),
	DAMP(ForestryTags.Biomes.DAMP_HUMIDITY, 0x6e56b3);

	public static final List<HumidityType> VALUES = List.of(values());
	private static final Function<String, HumidityType> BY_NAME = StringRepresentable.createNameLookup(values());
	public static final Codec<HumidityType> CODEC = new StringRepresentable.EnumCodec<>(values(),
		name -> BY_NAME.apply(name.toLowerCase(Locale.ROOT)));
	public static final StreamCodec<ByteBuf, HumidityType> STREAM_CODEC =
		ByteBufCodecs.idMapper(VALUES::get, HumidityType::ordinal);

	public final TagKey<Biome> tag;
	public final int color;

	HumidityType(TagKey<Biome> tag, int color) {
		this.tag = tag;
		this.color = color;
	}

	@Override
	public String getSerializedName() {
		return name().toLowerCase(Locale.ROOT);
	}

	/**
	 * @return The humidity one tolerance step above, going no higher than {@link #DAMP}.
	 */
	public HumidityType up() {
		return up(1);
	}

	/**
	 * @return The humidity for any number of tolerance steps above, going no higher than {@link #DAMP}.
	 */
	public HumidityType up(int steps) {
		return VALUES.get(Mth.clamp(ordinal() + steps, 0, 2));
	}

	/**
	 * @return The humidity one tolerance step below, going no lower than {@link #ARID}.
	 */
	public HumidityType down() {
		return down(1);
	}

	/**
	 * @return The humidity for any number of tolerance step below, going no lower than {@link #ARID}.
	 */
	public HumidityType down(int steps) {
		return VALUES.get(Mth.clamp(ordinal() - steps, 0, 2));
	}

	/**
	 * @return If this humidity is wetter than or equal to another humidity.
	 */
	public boolean isWetterOrEqual(HumidityType other) {
		return ordinal() >= other.ordinal();
	}

	/**
	 * @return If this humidity is drier than or equal to another humidity.
	 */
	public boolean isDrierOrEqual(HumidityType other) {
		return ordinal() <= other.ordinal();
	}

	/**
	 * @return The humidity type corresponding to a biome's downfall value.
	 * @see forestry.api.core.climate.IClimateManager#getHumidity if you know the biome.
	 */
	public static HumidityType getFromValue(float downfall) {
		if (downfall > 0.85f) {
			return DAMP;
		} else if (downfall >= 0.3f) {
			return NORMAL;
		} else {
			return ARID;
		}
	}
}
