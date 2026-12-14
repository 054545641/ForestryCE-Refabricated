package forestry.core.engine.genetics;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;

import net.minecraft.core.Vec3i;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;

import forestry.api.core.RecipeCodecs;
import forestry.api.core.genetics.alleles.Allele;
import forestry.api.core.genetics.alleles.AlleleOverride;
import forestry.api.core.genetics.alleles.Chromosome;
import forestry.api.core.genetics.alleles.IChromosome;
import forestry.api.core.genetics.alleles.IKaryotype;

/**
 * Karyotype-aware codecs for sparse chromosome-keyed maps, shared by every place that serializes a partial set of
 * genome data (species genome overrides, mutation result alleles, taxon defaults, ...).
 * <p>
 * Keys are chromosome IDs. Values are serialized inline via the chromosome's own value codec, either as a single
 * {@link Allele} or as an {@link AlleleOverride} that may name one side of the pair. Both the JSON/NBT codec and the
 * network stream codec are keyed against a specific {@link IKaryotype}, which is only available once the owning
 * species type has been registered - callers build these lazily.
 */
public final class GenomeCodecs {
	private GenomeCodecs() {
	}

	/**
	 * @return A codec for a sparse {@code chromosome id -> allele} map, keyed against the given karyotype
	 */
	public static Codec<Map<Identifier, Allele<?>>> alleleMapCodec(IKaryotype karyotype) {
		return mapCodec(karyotype, GenomeCodecs::alleleCodec);
	}

	/**
	 * @return A stream codec for a sparse {@code chromosome id -> allele} map, keyed against the given karyotype
	 */
	public static StreamCodec<RegistryFriendlyByteBuf, Map<Identifier, Allele<?>>> alleleMapStreamCodec(IKaryotype karyotype) {
		return mapStreamCodec(karyotype, GenomeCodecs::alleleStreamCodec);
	}

	/**
	 * @return A codec for a sparse {@code chromosome id -> override} map, keyed against the given karyotype
	 */
	public static Codec<Map<Identifier, AlleleOverride<?>>> overrideMapCodec(IKaryotype karyotype) {
		return mapCodec(karyotype, GenomeCodecs::overrideCodec);
	}

	/**
	 * @return A stream codec for a sparse {@code chromosome id -> override} map, keyed against the given karyotype
	 */
	public static StreamCodec<RegistryFriendlyByteBuf, Map<Identifier, AlleleOverride<?>>> overrideMapStreamCodec(IKaryotype karyotype) {
		return mapStreamCodec(karyotype, GenomeCodecs::overrideStreamCodec);
	}

	private static <T> Codec<Map<Identifier, T>> mapCodec(IKaryotype karyotype, Function<IChromosome<?>, Codec<T>> entryCodec) {
		return Codec.<IChromosome<?>, T>dispatchedMap(karyotype.chromosomeKeyCodec(), entryCodec::apply)
			.xmap(
				byChromosome -> {
					Map<Identifier, T> byId = new LinkedHashMap<>(byChromosome.size());
					byChromosome.forEach((chromosome, entry) -> byId.put(chromosome.id(), entry));
					return byId;
				},
				byId -> {
					Map<IChromosome<?>, T> byChromosome = new LinkedHashMap<>(byId.size());
					byId.forEach((id, entry) -> {
						// Unknown chromosome ids are dropped on encode; a parsed map only ever holds valid ids.
						IChromosome<?> chromosome = karyotype.getChromosome(id);
						if (chromosome != null) {
							byChromosome.put(chromosome, entry);
						}
					});
					return byChromosome;
				}
			);
	}

	private static <T> StreamCodec<RegistryFriendlyByteBuf, Map<Identifier, T>> mapStreamCodec(IKaryotype karyotype, Function<IChromosome<?>, StreamCodec<RegistryFriendlyByteBuf, T>> entryStreamCodec) {
		return StreamCodec.of(
			(buf, map) -> {
				buf.writeVarInt(map.size());
				map.forEach((id, entry) -> {
					Identifier.STREAM_CODEC.encode(buf, id);
					entryStreamCodec.apply(chromosome(karyotype, id)).encode(buf, entry);
				});
			},
			buf -> {
				int size = forestry.core.platform.util.NetworkUtil.boundedLength(buf.readVarInt(), karyotype.getChromosomes().size());
				Map<Identifier, T> map = new LinkedHashMap<>(size);
				for (int i = 0; i < size; i++) {
					Identifier id = Identifier.STREAM_CODEC.decode(buf);
					if (map.put(id, entryStreamCodec.apply(chromosome(karyotype, id)).decode(buf)) != null) throw new IllegalArgumentException("Duplicate genome chromosome: " + id);
				}
				return map;
			}
		);
	}

	private static IChromosome<?> chromosome(IKaryotype karyotype, Identifier id) {
		IChromosome<?> chromosome = karyotype.getChromosome(id);
		if (chromosome == null) {
			throw new IllegalStateException("Unknown chromosome in genome allele map: " + id);
		}
		return chromosome;
	}

	// Sparse maps declare new genetic values. Full saved individuals still use Karyotype's original codecs.
	// Preserve the exact v3 IntTag/IntArrayTag writers and leave addon-defined serializers alone.
	private static final Codec<Integer> INTEGER = RecipeCodecs.intRange(Integer.MIN_VALUE, Integer.MAX_VALUE);
	private static final Codec<Vec3i> VECTOR = Codec.of(Vec3i.CODEC,
		Codec.list(INTEGER, 3, 3).map(values -> new Vec3i(values.get(0), values.get(1), values.get(2))));

	private static Codec<?> declarationCodec(IChromosome<?> chromosome) {
		Codec<?> codec = chromosome.valueCodec();
		if (chromosome instanceof Chromosome<?>) {
			if (codec == Codec.INT) return INTEGER;
			if (codec == Vec3i.CODEC) return VECTOR;
		}
		return codec;
	}

	private static StreamCodec<RegistryFriendlyByteBuf, ?> declarationStreamCodec(IChromosome<?> chromosome) {
		Codec<?> codec = declarationCodec(chromosome);
		return codec == INTEGER || codec == VECTOR ? ByteBufCodecs.fromCodecWithRegistries(codec) : chromosome.valueStreamCodec();
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static Codec<Allele<?>> alleleCodec(IChromosome<?> chromosome) {
		return (Codec) Allele.codec(declarationCodec(chromosome));
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static StreamCodec<RegistryFriendlyByteBuf, Allele<?>> alleleStreamCodec(IChromosome<?> chromosome) {
		return (StreamCodec) Allele.streamCodec(declarationStreamCodec(chromosome));
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static Codec<AlleleOverride<?>> overrideCodec(IChromosome<?> chromosome) {
		return (Codec) overrideDeclaration(declarationCodec(chromosome));
	}

	private static <V> Codec<AlleleOverride<V>> overrideDeclaration(Codec<V> value) {
		var original = AlleleOverride.codec(value);
		if (value != INTEGER && value != VECTOR) return original;
		// A failed whole allele must not fall through Codec.either to an unrelated active/inactive side.
		var whole = Allele.codec(value).map(AlleleOverride::both);
		return Codec.of(original, new Decoder<>() {
			@Override
			public <T> DataResult<Pair<AlleleOverride<V>, T>> decode(DynamicOps<T> ops, T input) {
				return ops.getMap(input).flatMap(fields ->
					fields.get("value") != null || RecipeCodecs.isExplicitNull(ops, fields, "value")
						? whole.decode(ops, input) : original.decode(ops, input));
			}
		});
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static StreamCodec<RegistryFriendlyByteBuf, AlleleOverride<?>> overrideStreamCodec(IChromosome<?> chromosome) {
		return (StreamCodec) AlleleOverride.streamCodec(declarationStreamCodec(chromosome));
	}
}
