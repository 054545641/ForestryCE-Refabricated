package forestry.core.engine.genetics.mutations;

import com.google.common.collect.ImmutableList;
import com.mojang.authlib.GameProfile;
import forestry.api.core.climate.IClimateProvider;
import forestry.api.core.genetics.*;
import forestry.api.core.genetics.alleles.Allele;
import forestry.api.core.genetics.alleles.AllelePair;
import forestry.api.core.genetics.alleles.IChromosome;
import forestry.api.core.genetics.alleles.ButterflyChromosomes;
import forestry.api.lepidopterology.genetics.IButterflySpeciesType;
import net.minecraft.resources.Identifier;
import forestry.core.engine.genetics.ItemResearchNote;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.List;
import java.util.Map;

public class Mutation<S extends ISpecies<?>> implements IMutation<S> {
	private final ISpeciesType<S, ?> type;
	private final float chance;
	private final List<IMutationCondition> conditions;
	private final List<Component> specialConditions;
	private final S firstParent;
	private final S secondParent;
	private final S result;
	private final ImmutableList<AllelePair<?>> resultAlleles;
	private final boolean secret;

	public Mutation(ISpeciesType<S, ?> type, S firstParent, S secondParent, S result, Map<IChromosome<?>, Allele<?>> resultAlleles, float chance, List<IMutationCondition> conditions) {
		if (firstParent.id().equals(secondParent.id())) {
			throw new IllegalArgumentException("Mutation needs two distinct parents: " + firstParent.id());
		}
		if (firstParent.getType() != type || secondParent.getType() != type || result.getType() != type) {
			throw new IllegalArgumentException("Mutation species do not belong to " + type.id());
		}
		this.type = type;
		this.chance = chance;
		this.conditions = conditions;
		ImmutableList.Builder<Component> specialConditions = ImmutableList.builderWithExpectedSize(conditions.size());
		for (IMutationCondition condition : conditions) {
			specialConditions.add(condition.getDescription());
		}
		this.specialConditions = specialConditions.build();
		this.firstParent = firstParent;
		this.secondParent = secondParent;
		this.result = result;
		this.resultAlleles = buildResultAlleles(type, result, resultAlleles);
		this.secret = result.isSecret() || firstParent.isSecret() || secondParent.isSecret();
	}

	private static ImmutableList<AllelePair<?>> buildResultAlleles(ISpeciesType<?, ?> type, ISpecies<?> result,
			Map<IChromosome<?>, Allele<?>> overrides) {
		var karyotype = type.getKaryotype();
		var species = karyotype.getSpeciesChromosome();
		for (var entry : overrides.entrySet()) {
			var chromosome = entry.getKey();
			if (!karyotype.contains(chromosome)) throw new IllegalArgumentException("Unknown mutation chromosome " + chromosome.id());
			var resolver = chromosome.resolver();
			if (resolver == null) continue;
			if (!(entry.getValue().value() instanceof Identifier ref)) {
				throw new IllegalArgumentException("Invalid mutation reference for " + chromosome.id());
			}
			if (chromosome == species && !result.id().equals(ref)) {
				throw new IllegalArgumentException("Mutation result " + result.id() + " conflicts with species allele " + ref);
			}
			// Saved butterflies can fall back to a default effect or cocoon. A new mutation must name an actual entry.
			Object target;
			if (type instanceof IButterflySpeciesType butterflies && chromosome == ButterflyChromosomes.EFFECT) {
				target = butterflies.getButterflyEffectSafe(ref);
			} else if (type instanceof IButterflySpeciesType butterflies && chromosome == ButterflyChromosomes.COCOON) {
				target = butterflies.getCocoonSafe(ref);
			} else {
				target = resolver.get(ref);
			}
			if (target == null) throw new IllegalArgumentException("Unknown mutation reference " + ref + " for " + chromosome.id());
		}
		// Reuse the genome's intrinsic reference dominance rules. Literal overrides retain their own dominance.
		var genome = result.getDefaultGenome().copyWith(overrides);
		if (!result.id().equals(genome.getActiveValue(species)) || !result.id().equals(genome.getInactiveValue(species))) {
			throw new IllegalArgumentException("Mutation genome does not match the result species " + result.id());
		}
		return genome.getAllelePairs();
	}

	public static float getChance(IMutation<?> mutation, Level level, BlockPos pos, IGenome firstGenome, IGenome secondGenome, IClimateProvider climate) {
		float mutationChance = mutation.getChance();
		for (IMutationCondition condition : mutation.getConditions()) {
			mutationChance = condition.modifyChance(level, pos, mutation, firstGenome, secondGenome, climate, mutationChance);
			if (mutationChance == 0f) {
				return 0f;
			}
		}
		return Math.max(0f, mutationChance);
	}

	@Override
	public ISpeciesType<S, ?> getType() {
		return this.type;
	}

	@Override
	public List<IMutationCondition> getConditions() {
		return this.conditions;
	}

	@Override
	public List<Component> getSpecialConditions() {
		return this.specialConditions;
	}

	@Override
	public S getFirstParent() {
		return this.firstParent;
	}

	@Override
	public S getSecondParent() {
		return this.secondParent;
	}

	@Override
	public S getResult() {
		return this.result;
	}

	@Override
	public ImmutableList<AllelePair<?>> getResultAlleles() {
		return this.resultAlleles;
	}

	@Override
	public float getChance() {
		return this.chance;
	}

	@Override
	public boolean isPartner(ISpecies<?> species) {
		return this.firstParent == species || this.secondParent == species;
	}

	@Override
	public ISpecies<?> getPartner(ISpecies<?> species) {
		if (this.firstParent == species) {
			return this.secondParent;
		} else if (this.secondParent == species) {
			return this.firstParent;
		} else {
			throw new IllegalArgumentException("Tried to get partner for allele that is not part of this mutation.");
		}
	}

	@Override
	public boolean isSecret() {
		return this.secret;
	}

	@Override
	public ItemStack getMutationNote(GameProfile researcher) {
		return ItemResearchNote.createMutationNoteStack(researcher, this);
	}
}
