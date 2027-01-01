package forestry.fabric.test;

import forestry.api.IForestryApi;
import forestry.api.arboriculture.ForestryTreeSpecies;
import forestry.api.arboriculture.genetics.TreeLifeStage;
import forestry.api.core.genetics.IGenome;
import forestry.arboriculture.features.ArboricultureBlocks;
import forestry.arboriculture.leaves.ForestryLeafType;
import forestry.arboriculture.leaves.LeavesBlockEntity;
import forestry.arboriculture.sapling.SaplingBlockEntity;
import forestry.arboriculture.trees.TreeUtil;
import forestry.arboriculture.worldgen.ForestryTreeFeature;
import forestry.arboriculture.worldgen.KauriFeature;
import forestry.arboriculture.worldgen.PadaukFeature;
import forestry.arboriculture.worldgen.TreeBlockTypeLog;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import static forestry.fabric.test.F1RegistrationTests.require;

public final class F2TreeTests {
    @GameTest(structure = "forestry:empty") public void padaukBranchesStopWhenBlocked(GameTestHelper test) {
        checkBranches(test, ForestryTreeSpecies.PADAUK);
    }

    @GameTest(structure = "forestry:empty") public void kauriBranchesStopWhenBlocked(GameTestHelper test) {
        checkBranches(test, ForestryTreeSpecies.KAURI);
    }

    private static void checkBranches(GameTestHelper test, Identifier id) {
        var world = test.getLevel();
        var tree = SpeciesUtil.getTreeSpecies(id);
        var genome = tree.getDefaultGenome();
        int width = tree.getGirth(genome);
        int limit = 25 * width;
        // Keep trunks and branches inside the 16 x 12 x 16 test structure.
        ForestryTreeFeature feature = id.equals(ForestryTreeSpecies.PADAUK) ? new PadaukFeature(tree) {
            @Override protected int determineHeight(LevelAccessor level, RandomSource random, IGenome genes, int base, int variation) {
                return 7;
            }
        } : new KauriFeature(tree) {
            @Override protected int determineHeight(LevelAccessor level, RandomSource random, IGenome genes, int base, int variation) {
                return 7;
            }
        };
        var pos = test.absolutePos(new BlockPos(6, 1, 6));
        for (int clearance : new int[]{5, 0}) {
            int min = -clearance - 1, max = width + clearance;
            for (var p : BlockPos.betweenClosed(pos.offset(min, 0, min), pos.offset(max, 8, max))) {
                int x = p.getX() - pos.getX(), z = p.getZ() - pos.getZ();
                boolean wall = x == min || x == max || z == min || z == max || p.getY() == pos.getY() + 8;
                world.setBlock(p, (wall ? Blocks.STONE : Blocks.AIR).defaultBlockState(), Block.UPDATE_CLIENTS);
            }
            var random = RandomSource.create(42);
            feature.preGenerate(genome, world, random, pos);
            // Count unsuccessful batches too and fail synchronously before a regression can hang the server.
            var ends = new ArrayList<BlockPos>() {
                int attempts;
                @Override public boolean addAll(Collection<? extends BlockPos> batch) {
                    test.assertTrue(++attempts <= limit, id + " exceeded " + limit + " branch attempts");
                    return super.addAll(batch);
                }
            };
            feature.generateTrunk(world, new ArrayList<>(), ends, random, new TreeBlockTypeLog(tree, genome), pos);
            require(!world.isEmptyBlock(pos), id + " trunk was not generated");
            if (clearance == 0) {
                require(ends.attempts == limit, id + " stopped before the blocked branch budget was exhausted");
            } else {
                require(ends.size() >= 3 && ends.attempts < limit, id + " failed to grow branches in open space");
            }
        }
        test.succeed();
    }

    @GameTest public void defaultLeavesDropDecorativeVariants(GameTestHelper test) {
        var level = test.getLevel();
        var pos = test.absolutePos(new BlockPos(2, 2, 2));
        var shears = new ItemStack(Items.SHEARS);
        var silk = new ItemStack(Items.DIAMOND_HOE);
        silk.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.SILK_TOUCH), 1);
        for (var type : ForestryLeafType.values()) {
            var decorative = ArboricultureBlocks.LEAVES_DECORATIVE.get(type).item();
            var plain = ArboricultureBlocks.LEAVES_DEFAULT.get(type).block();
            var fruit = ArboricultureBlocks.LEAVES_DEFAULT_FRUIT.get(type).block();
            for (Block leaves : List.of(plain, fruit)) {
                var state = leaves.defaultBlockState();
                level.setBlock(pos, state, Block.UPDATE_CLIENTS);
                var cut = Block.getDrops(state, level, pos, null, null, shears);
                // The shears hook uses the species' preferred stack (vanilla cherry leaves for cherry blossom).
                var expected = type.getIndividual().getSpecies().getDecorativeLeaves();
                require(cut.size() == 1 && ItemStack.matches(cut.getFirst(), expected), "Wrong shears drop " + leaves + ": " + cut);
                var silkDrops = Block.getDrops(state, level, pos, null, null, silk);
                require(silkDrops.stream().filter(s -> s.is(decorative)).mapToInt(ItemStack::getCount).sum() == 1
                    && silkDrops.stream().noneMatch(s -> s.is(plain.asItem()) || s.is(fruit.asItem())), "Wrong Silk Touch drop " + leaves + ": " + silkDrops);
                var ordinary = Block.getDrops(state, level, pos, null, null, ItemStack.EMPTY);
                require(ordinary.stream().noneMatch(s -> s.is(decorative) || s.is(plain.asItem()) || s.is(fruit.asItem())),
                    "Ordinary harvest dropped a leaf block " + leaves + ": " + ordinary);
                if (type == ForestryLeafType.OAK && leaves == fruit) {
                    require(ordinary.stream().anyMatch(s -> s.is(Items.APPLE)) && silkDrops.stream().anyMatch(s -> s.is(Items.APPLE)),
                        "Mature oak leaves lost their apples");
                }
            }
        }
        test.succeed();
    }

    @GameTest public void untaggedLeavesUseTranslatedName(GameTestHelper test) {
        var stack = new ItemStack(ArboricultureBlocks.LEAVES.item());
        require(stack.getHoverName().equals(Component.translatable("for.trees.grammar.leaves.type")), "Wrong generic name " + stack.getHoverName());
        test.succeed();
    }

    @GameTest public void fiftySpeciesAndTreeGenomePersistence(GameTestHelper test) {
        var type = SpeciesUtil.TREE_TYPE.get();
        require(type.getSpeciesCount() == 50, "Tree definitions missing");
        var oak = type.getSpecies(ForestryTreeSpecies.OAK);
        require(!type.getMutations().getMutationsFrom(oak).isEmpty(), "Tree mutation recipes not projected");
        var tree = oak.createIndividual(); tree.setMate(type.getSpecies(ForestryTreeSpecies.BIRCH).getDefaultGenome());
        var stack = tree.createStack(TreeLifeStage.SAPLING);
        var ops = test.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE);
        var data = ItemStack.CODEC.encodeStart(ops, stack).getOrThrow();
        require(ItemStack.matches(stack, ItemStack.CODEC.parse(ops, data).getOrThrow()), "Tree genome/mate lost in item component persistence");
        require(IForestryApi.INSTANCE.getTreeManager().getRegisteredWoodTypes().size() >= 40, "Original wood bindings missing");
        test.succeed();
    }

    @GameTest public void saplingBlockEntityAndOwnerSurviveNativeSave(GameTestHelper test) {
        var type = SpeciesUtil.TREE_TYPE.get();
        var tree = type.getSpecies(ForestryTreeSpecies.LIME).createIndividual();
        var pos = new BlockPos(2, 2, 2); test.setBlock(pos.below(), Blocks.DIRT);
        var owner = new com.mojang.authlib.GameProfile(java.util.UUID.fromString("e7a12f56-8797-4e99-8d1f-a77822210005"), "F2Arborist");
        require(type.plantSapling(test.getLevel(), tree, owner, test.absolutePos(pos)), "Real sapling placement failed");
        var sapling = test.getBlockEntity(pos, SaplingBlockEntity.class);
        var saved = sapling.saveWithFullMetadata(test.getLevel().registryAccess());
        var copy = (SaplingBlockEntity) BlockEntity.loadStatic(sapling.getBlockPos(), sapling.getBlockState(), saved, test.getLevel().registryAccess());
        require(copy != null && copy.getTree().getSpecies().id().equals(ForestryTreeSpecies.LIME), "Native block entity save lost tree species");
        require(copy.getOwnerHandler().getOwner().equals(owner), "Sapling ownership was lost");
        test.succeed();
    }

    @GameTest public void leafPollinationAndNurseryPayloadPersist(GameTestHelper test) {
        var type = SpeciesUtil.TREE_TYPE.get();
        var pos = new BlockPos(3, 3, 3); test.setBlock(pos, ArboricultureBlocks.LEAVES.block());
        var leaves = test.getBlockEntity(pos, LeavesBlockEntity.class);
        leaves.setTree(type.getSpecies(ForestryTreeSpecies.OAK).createIndividual());
        require(TreeUtil.tryMate(leaves, type.getSpecies(ForestryTreeSpecies.BIRCH).createIndividual()), "Leaf pollination failed");
        var saved = leaves.saveWithFullMetadata(test.getLevel().registryAccess());
        var copy = (LeavesBlockEntity) BlockEntity.loadStatic(leaves.getBlockPos(), leaves.getBlockState(), saved, test.getLevel().registryAccess());
        require(copy != null && copy.getTree().getMate() != null, "Pollinated leaf lost mate on reload");
        require(IForestryApi.INSTANCE.getPollenManager().getAllPollenTypes().size() >= 1, "Tree pollen manager not installed");
        test.succeed();
    }
}
