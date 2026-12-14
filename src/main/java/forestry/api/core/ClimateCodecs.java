package forestry.api.core;

import com.mojang.serialization.Codec;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.StreamCodec;

/** @deprecated Use the codecs on {@link TemperatureType} and {@link HumidityType}. */
@Deprecated
public final class ClimateCodecs {
	public static final Codec<TemperatureType> TEMPERATURE = TemperatureType.CODEC;
	public static final Codec<HumidityType> HUMIDITY = HumidityType.CODEC;
	public static final StreamCodec<ByteBuf, TemperatureType> TEMPERATURE_STREAM = TemperatureType.STREAM_CODEC;
	public static final StreamCodec<ByteBuf, HumidityType> HUMIDITY_STREAM = HumidityType.STREAM_CODEC;

	private ClimateCodecs() {}
}
