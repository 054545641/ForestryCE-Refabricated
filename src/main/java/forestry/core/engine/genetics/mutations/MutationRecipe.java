package forestry.core.engine.genetics.mutations;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

import javax.annotation.Nullable;

import com.google.gson.JsonParseException;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;

import forestry.api.IForestryApi;
import forestry.api.core.genetics.IMutationCondition;
import forestry.api.core.genetics.ISpecies;
import forestry.api.core.genetics.ISpeciesType;
import forestry.api.core.genetics.alleles.Allele;
import forestry.api.core.genetics.alleles.IChromosome;
import forestry.api.core.genetics.alleles.IKaryotype;
import forestry.api.core.machines.IForestryRecipe;
import forestry.core.features.GeneticsRecipeTypes;
import forestry.core.engine.genetics.GenomeCodecs;
import forestry.core.platform.util.LazyMapCodec;
import forestry.core.platform.util.LazyStreamCodec;

public class MutationRecipe implements IForestryRecipe {
	private final Identifier speciesTypeId;
	private final boolean explicitAlias;
	@Nullable private volatile Identifier id;
	private final Identifier firstParentId;
	private final Identifier secondParentId;
	private final Identifier resultId;
	private final float chance;
	private final List<IMutationCondition> conditions;
	private final Map<Identifier, Allele<?>> resultAlleles;

	public MutationRecipe(Identifier speciesTypeId, @Nullable Identifier id, Identifier firstParentId, Identifier secondParentId, Identifier resultId, float chance, List<IMutationCondition> conditions, Map<Identifier, Allele<?>> resultAlleles) {
		if (!Float.isFinite(chance) || chance < 0 || chance > 1) throw new IllegalArgumentException("Mutation chance must be between 0 and 1");
		this.speciesTypeId = speciesTypeId;
		this.explicitAlias = id != null;
		this.id = id;
		this.firstParentId = firstParentId;
		this.secondParentId = secondParentId;
		this.resultId = resultId;
		this.chance = chance;
		this.conditions = List.copyOf(conditions);
		this.resultAlleles = Map.copyOf(resultAlleles);
	}

	public Identifier getSpeciesTypeId() {
		return this.speciesTypeId;
	}

	/** Legacy callers can still read an explicit alias. Resource identity always belongs to the holder. */
	public synchronized void bindHolder(Identifier key) {
		if (this.id == null) this.id = key;
	}

	/** A shared, alias-free value cannot expose two resource keys through getId(). Keep the first binding intact. */
	public synchronized MutationRecipe forHolder(Identifier key) {
		bindHolder(key);
		if (this.explicitAlias || key.equals(this.id)) return this;
		var copy = new MutationRecipe(this.speciesTypeId, null, this.firstParentId, this.secondParentId,
			this.resultId, this.chance, this.conditions, this.resultAlleles);
		copy.bindHolder(key);
		return copy;
	}

	@Override
	public Identifier getId() {
		return Objects.requireNonNull(this.id, "Mutation recipe has no holder yet");
	}

	public Identifier getFirstParentId() {
		return this.firstParentId;
	}

	public Identifier getSecondParentId() {
		return this.secondParentId;
	}

	public Identifier getResultId() {
		return this.resultId;
	}

	public float getChance() {
		return this.chance;
	}

	public List<IMutationCondition> getConditions() {
		return this.conditions;
	}

	public Map<Identifier, Allele<?>> getResultAlleles() {
		return this.resultAlleles;
	}

	@Nullable
	public <S extends ISpecies<?>> Mutation<S> toMutation(ISpeciesType<S, ?> type, Function<Identifier, S> lookup) {
		if (!this.speciesTypeId.equals(type.id())) return null;
		S first = lookup.apply(this.firstParentId);
		S second = lookup.apply(this.secondParentId);
		S result = lookup.apply(this.resultId);
		if (first == null || second == null || result == null
			|| !this.firstParentId.equals(first.id()) || !this.secondParentId.equals(second.id()) || !this.resultId.equals(result.id())) {
			return null;
		}
		IKaryotype karyotype = type.getKaryotype();
		Map<IChromosome<?>, Allele<?>> resolved = new IdentityHashMap<>();
		this.resultAlleles.forEach((chromId, allele) -> {
			IChromosome<?> chrom = karyotype.getChromosome(chromId);
			if (chrom == null) throw new IllegalArgumentException("Unknown mutation chromosome " + chromId);
			resolved.put(chrom, allele);
		});
		return new Mutation<>(type, first, second, result, resolved, this.chance, this.conditions);
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return ItemStack.EMPTY;
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return Objects.requireNonNull(GeneticsRecipeTypes.forType(this.speciesTypeId), () -> "No mutation recipe type for species type " + this.speciesTypeId).type();
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return Objects.requireNonNull(GeneticsRecipeTypes.forType(this.speciesTypeId), () -> "No mutation recipe type for species type " + this.speciesTypeId).serializer();
	}

	// The karyotype does not exist at serializer registration time.
	public static RecipeSerializer<MutationRecipe> createSerializer(Identifier speciesTypeId) {
		return new RecipeSerializer<>(
			new LazyMapCodec<>(() -> buildCodec(speciesTypeId)),
			new LazyStreamCodec<>(() -> buildStreamCodec(speciesTypeId)));
	}

	private static IKaryotype karyotype(Identifier speciesTypeId) {
		// The mutation recipe types are registered by base, but a species type only exists when the
		// jar that defines it is installed. Reporting that as a parse failure lets RecipeManager log
		// the recipe and carry on; the manager's own lookup throws IllegalStateException, which
		// RecipeManager does not catch and which takes the server down with it
		ISpeciesType<?, ?> speciesType = IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypeSafe(speciesTypeId);
		if (speciesType == null) {
			throw new JsonParseException("No species type is registered with id " + speciesTypeId + ", so its mutations cannot be read");
		}
		return speciesType.getKaryotype();
	}

	// Only check registry-independent invariants here. References may be defined by the same reload.
	private DataResult<MutationRecipe> validateShape(IKaryotype karyotype) {
		if (this.firstParentId.equals(this.secondParentId)) {
			return DataResult.error(() -> "Mutation needs two distinct parents: " + this.firstParentId);
		}
		var species = this.resultAlleles.get(karyotype.getSpeciesChromosome().id());
		if (species != null && !this.resultId.equals(species.value())) {
			return DataResult.error(() -> "Mutation result " + this.resultId + " conflicts with species allele " + species.value());
		}
		return DataResult.success(this);
	}

	private static MapCodec<MutationRecipe> buildCodec(Identifier speciesTypeId) {
		IKaryotype karyotype = karyotype(speciesTypeId);
		Codec<Map<Identifier, Allele<?>>> resultAllelesCodec = GenomeCodecs.alleleMapCodec(karyotype);
		return RecordCodecBuilder.<MutationRecipe>mapCodec(instance -> instance.group(
			Identifier.CODEC.optionalFieldOf("id").forGetter(recipe -> Optional.empty()),
			Identifier.CODEC.fieldOf("first").forGetter(MutationRecipe::getFirstParentId),
			Identifier.CODEC.fieldOf("second").forGetter(MutationRecipe::getSecondParentId),
			Identifier.CODEC.fieldOf("result").forGetter(MutationRecipe::getResultId),
			Codec.floatRange(0, 1).fieldOf("chance").forGetter(MutationRecipe::getChance),
			IMutationCondition.LIST_CODEC.optionalFieldOf("conditions", List.of()).forGetter(MutationRecipe::getConditions),
			resultAllelesCodec.optionalFieldOf("result_alleles", Map.of()).forGetter(MutationRecipe::getResultAlleles)
		).apply(instance, (id, first, second, result, chance, conditions, resultAlleles) ->
			new MutationRecipe(speciesTypeId, id.orElse(null), first, second, result, chance, conditions, resultAlleles)))
			.validate(recipe -> recipe.validateShape(karyotype));
	}

	// A v3 identifier starts with its non-negative UTF-8 length. Only the standalone, unbound
	// form uses -1. Holders bind a real key before encoding, so the existing v3 bytes stay intact.
	private static final int UNBOUND_ID = -1;

	@Nullable
	private static Identifier readWireId(RegistryFriendlyByteBuf buf) {
		int start = buf.readerIndex();
		if (buf.readVarInt() == UNBOUND_ID) return null;
		buf.readerIndex(start);
		return Identifier.STREAM_CODEC.decode(buf);
	}

	private static StreamCodec<RegistryFriendlyByteBuf, MutationRecipe> buildStreamCodec(Identifier speciesTypeId) {
		IKaryotype karyotype = karyotype(speciesTypeId);
		StreamCodec<RegistryFriendlyByteBuf, Map<Identifier, Allele<?>>> resultAllelesStreamCodec = GenomeCodecs.alleleMapStreamCodec(karyotype);
		return StreamCodec.of(
			(buf, recipe) -> {
				recipe.validateShape(karyotype).getOrThrow(IllegalArgumentException::new);
				if (recipe.id == null) {
					buf.writeVarInt(UNBOUND_ID);
				} else {
					Identifier.STREAM_CODEC.encode(buf, recipe.id);
				}
				Identifier.STREAM_CODEC.encode(buf, recipe.firstParentId);
				Identifier.STREAM_CODEC.encode(buf, recipe.secondParentId);
				Identifier.STREAM_CODEC.encode(buf, recipe.resultId);
				buf.writeFloat(recipe.chance);
				IMutationCondition.LIST_STREAM_CODEC.encode(buf, recipe.conditions);
				resultAllelesStreamCodec.encode(buf, recipe.resultAlleles);
			},
			buf -> {
				Identifier id = readWireId(buf);
				Identifier first = Identifier.STREAM_CODEC.decode(buf);
				Identifier second = Identifier.STREAM_CODEC.decode(buf);
				Identifier result = Identifier.STREAM_CODEC.decode(buf);
				float chance = buf.readFloat();
				List<IMutationCondition> conditions = IMutationCondition.LIST_STREAM_CODEC.decode(buf);
				Map<Identifier, Allele<?>> resultAlleles = resultAllelesStreamCodec.decode(buf);
				return new MutationRecipe(speciesTypeId, id, first, second, result, chance, conditions, resultAlleles)
					.validateShape(karyotype).getOrThrow(IllegalArgumentException::new);
			}
		);
	}
}
