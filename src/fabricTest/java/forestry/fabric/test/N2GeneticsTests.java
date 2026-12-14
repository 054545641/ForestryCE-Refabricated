package forestry.fabric.test;

import forestry.api.ForestryTags;
import forestry.api.IForestryApi;
import forestry.api.apiculture.ForestryBeeEffects;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.ForestryFlowerTypes;
import forestry.api.apiculture.IBeeHousing;
import forestry.api.apiculture.IFlowerType;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.apiculture.genetics.IBee;
import forestry.api.apiculture.genetics.IBeeEffect;
import forestry.api.core.genetics.IEffectData;
import forestry.api.core.genetics.IGenome;
import forestry.api.core.genetics.alleles.Allele;
import forestry.api.core.genetics.alleles.AllelePair;
import forestry.api.core.genetics.alleles.BeeChromosomes;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import forestry.apiculture.bees.AbstractBeeHousingBlockEntity;
import forestry.apiculture.bees.HasFlowersCache;
import forestry.apiculture.bees.genetics.ApicultureReloadHandler;
import forestry.apiculture.bees.genetics.effects.DummyBeeEffect;
import forestry.core.engine.genetics.flowers.TagFlowerType;
import forestry.core.engine.genetics.mutations.MutationRecipe;
import forestry.core.platform.data.GeneticDataLoader;
import forestry.core.platform.data.LogicalData;
import forestry.core.platform.util.GeneticsUtil;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.resource.v1.DataResourceStore;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class N2GeneticsTests {
    private static final Identifier FLOWER = Identifier.parse("forestrylifecycletest:n2_flower");
    private static final Identifier EFFECT = Identifier.parse("forestrylifecycletest:n2_effect");

    private static final class CountingFlower extends TagFlowerType {
        int searches;

        CountingFlower(boolean dominant) {
            super(ForestryTags.Blocks.VANILLA_FLOWERS, dominant);
        }

        @Override public boolean isAcceptableFlower(Level level, BlockPos pos) {
            searches++;
            return false;
        }
    }

    private static final class CountingEffect extends DummyBeeEffect {
        int calls;

        CountingEffect(boolean dominant) {
            super(dominant);
        }

        @Override public IEffectData doEffect(IGenome genome, IEffectData data, IBeeHousing housing) {
            calls++;
            return data;
        }
    }

    private static void checkGenes(IGenome genome, IFlowerType flower, IBeeEffect effect) {
        require(genome.resolveActive(BeeChromosomes.FLOWER_TYPE) == flower
                && genome.resolveInactive(BeeChromosomes.FLOWER_TYPE) == flower, "Wrong resolved flower");
        require(genome.resolveActive(BeeChromosomes.EFFECT) == effect
                && genome.resolveInactive(BeeChromosomes.EFFECT) == effect, "Wrong resolved bee effect");
        require(genome.getAllelePair(BeeChromosomes.FLOWER_TYPE).equals(AllelePair.both(Allele.recessive(FLOWER)))
                && genome.getAllelePair(BeeChromosomes.EFFECT).equals(AllelePair.both(Allele.recessive(EFFECT))),
            "Lookup rewrote a stored ID or its dominance");
    }

    @GameTest
    public void oldQueenAndHerOffspringKeepBothGenesAcrossRemovalAndRestoration(GameTestHelper test) {
        var level = test.getLevel();
        var housing = (AbstractBeeHousingBlockEntity) F2MachineTests.place(level, test.absolutePos(new BlockPos(3, 2, 3)), "apiary");
        var manager = IForestryApi.INSTANCE.getFlowerTypeManager();
        var registered = manager.getAllFlowerTypes();
        var effects = ((DataResourceStore) level.getServer()).getOrThrow(GeneticDataLoader.KEY).effects();
        var vanilla = manager.getFlowerType(ForestryFlowerTypes.VANILLA);
        var none = SpeciesUtil.BEE_TYPE.get().getBeeEffect(ForestryBeeEffects.NONE);
        var ops = level.registryAccess().createSerializationContext(NbtOps.INSTANCE);
        // All three definition sets are visible only to this thread. Never publish test registries.
        LogicalData.prepare(true, () -> {
            var flower = new CountingFlower(false);
            var effect = new CountingEffect(false);
            var customFlowers = new HashMap<>(registered);
            var customEffects = new HashMap<>(effects);
            customFlowers.put(FLOWER, flower);
            customEffects.put(EFFECT, effect);
            manager.setFlowerTypes(customFlowers);
            ApicultureReloadHandler.rebuildBeeEffects(customEffects);
            var species = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST);
            var genome = species.getDefaultGenome().copyWith(Map.of(
                BeeChromosomes.FLOWER_TYPE, Allele.reference(FLOWER), BeeChromosomes.EFFECT, Allele.reference(EFFECT)));
            var queen = species.createIndividual(genome);
            queen.setMate(genome);
            checkGenes(genome, flower, effect);
            var saved = ItemStack.CODEC.encodeStart(ops, queen.createStack(BeeLifeStage.QUEEN)).getOrThrow();
            var cache = new HasFlowersCache();
            cache.update(queen, housing);
            cache.addFlowerPos(housing.getBlockPos());
            var storage = queen.doEffect(new IEffectData[2], housing);
            require(flower.searches > 0 && effect.calls == 1, "Custom behavior was never used");
            int before = flower.searches;

            manager.setFlowerTypes(registered);
            ApicultureReloadHandler.rebuildBeeEffects(effects);
            checkGenes(genome, vanilla, none);
            cache.update(queen, housing);
            require(!cache.getFlowerCoords().contains(housing.getBlockPos()), "Cached flower survived its definition");
            cache.forceLookForFlowers(queen, housing);
            queen.doEffect(storage, housing);
            queen.produceStacks(housing);
            require(flower.searches == before && effect.calls == 1, "Removed behavior still ran");

            var loaded = ItemStack.CODEC.parse(ops, saved).getOrThrow();
            var reloaded = (IBee) IIndividualHandlerItem.getIndividual(loaded);
            require(reloaded != null && reloaded.getMate() != null, "Stored queen lost her mate");
            checkGenes(reloaded.getGenome(), vanilla, none);
            checkGenes(reloaded.getMate(), vanilla, none);
            require(ItemStack.CODEC.encodeStart(ops, reloaded.createStack(BeeLifeStage.QUEEN)).getOrThrow().equals(saved),
                "Reading a queen with removed definitions changed her saved data");
            new HasFlowersCache().update(reloaded, housing);
            reloaded.doEffect(new IEffectData[2], housing);
            reloaded.produceStacks(housing);
            require(!GeneticsUtil.getActiveName(genome, BeeChromosomes.FLOWER_TYPE).getString().isEmpty()
                && !GeneticsUtil.getInactiveName(genome, BeeChromosomes.EFFECT).getString().isEmpty(), "Missing old gene display name");
            var child = SpeciesUtil.createOffspring(RandomSource.create(2), reloaded.getGenome(), reloaded.getMate(),
                (a, b) -> null, species::createIndividual);
            checkGenes(child.getGenome(), vanilla, none);

            var restoredFlower = new CountingFlower(true);
            var restoredEffect = new CountingEffect(true);
            customFlowers.put(FLOWER, restoredFlower);
            customEffects.put(EFFECT, restoredEffect);
            manager.setFlowerTypes(customFlowers);
            ApicultureReloadHandler.rebuildBeeEffects(customEffects);
            for (var restored : List.of(genome, reloaded.getGenome(), reloaded.getMate(), child.getGenome())) {
                checkGenes(restored, restoredFlower, restoredEffect);
            }
            cache.update(queen, housing);
            queen.doEffect(storage, housing);
            require(restoredFlower.searches > 0 && restoredEffect.calls == 1, "Live queen did not resume restored behavior");
        });
        require(manager.getAllFlowerTypes() == registered, "Published an isolated flower definition");
        test.succeed();
    }

    @GameTest
    public void fallbackIsPerAlleleAndNeverValidatesNewMutations(GameTestHelper test) {
        var type = SpeciesUtil.BEE_TYPE.get();
        var flowers = IForestryApi.INSTANCE.getFlowerTypeManager();
        var validFlower = ForestryFlowerTypes.CACTI;
        var validEffect = ForestryBeeEffects.AGGRESSIVE;
        var original = type.getSpecies(ForestryBeeSpecies.FOREST).getDefaultGenome();
        var genome = original.copyWithPairs(Map.of(
            BeeChromosomes.FLOWER_TYPE, new AllelePair<>(Allele.dominant(validFlower), Allele.recessive(FLOWER)),
            BeeChromosomes.EFFECT, new AllelePair<>(Allele.dominant(validEffect), Allele.recessive(EFFECT))));
        require(genome.resolveActive(BeeChromosomes.FLOWER_TYPE) == flowers.getFlowerType(validFlower)
            && genome.resolveInactive(BeeChromosomes.FLOWER_TYPE) == flowers.getFlowerType(ForestryFlowerTypes.VANILLA)
            && genome.resolveActive(BeeChromosomes.EFFECT) == type.getBeeEffect(validEffect)
            && genome.resolveInactive(BeeChromosomes.EFFECT) == type.getBeeEffect(ForestryBeeEffects.NONE),
            "An inactive missing gene affected a valid active gene");
        for (var entry : Map.of(BeeChromosomes.FLOWER_TYPE, FLOWER, BeeChromosomes.EFFECT, EFFECT).entrySet()) {
            var recipe = new MutationRecipe(type.id(), null, ForestryBeeSpecies.FOREST, ForestryBeeSpecies.MARSHY,
                ForestryBeeSpecies.COMMON, 1, List.of(), Map.of(entry.getKey().id(), Allele.reference(entry.getValue())));
            try {
                recipe.toMutation(type, type::getSpeciesSafe);
                throw new AssertionError("New mutation accepted missing reference " + entry.getValue());
            } catch (IllegalArgumentException expected) {
                require(expected.getMessage().contains(entry.getValue().toString()), "Missing offending allele ID");
            }
        }
        test.succeed();
    }
}
