package forestry.fabric.test;

import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.machines.recipes.FermenterRecipe;
import forestry.core.content.machines.recipes.StillRecipe;
import forestry.core.content.machines.tiles.TileFermenter;
import forestry.core.content.machines.tiles.TileStill;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.tile.TilePowered;
import forestry.core.platform.util.ValueIOUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.material.Fluids;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;
import static forestry.fabric.test.F2MachineTests.abort;
import static forestry.fabric.test.F2MachineTests.machine;

/** P2 saved paid work and reserved inputs, but no outer key or recipe signature. */
public final class R3MigrationTests {
    private static final String FERMENTER = "r3:fermenter/moved";
    private static final String STILL = "r3:still/moved";
    private static final Identifier OLD_FERMENTER = Identifier.parse("forestrylifecycletest:n3_fermenter");
    private static final Identifier OLD_STILL = Identifier.parse("forestrylifecycletest:n3_still");

    private static RecipeHolder<?> holder(String key, Recipe<?> recipe) {
        return new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, Identifier.parse(key)), recipe);
    }

    private static FluidVolume water(int amount) {
        return FluidVolume.milliBuckets(Fluids.WATER, amount);
    }

    private static FluidVolume lava(int amount) {
        return FluidVolume.milliBuckets(Fluids.LAVA, amount);
    }

    private static RecipeHolder<?> fermenter(float multiplier) {
        return holder(FERMENTER, new FermenterRecipe(OLD_FERMENTER, Ingredient.of(Items.AMETHYST_SHARD),
            300, multiplier, Fluids.LAVA, water(100)));
    }

    private static RecipeHolder<?> still(int output) {
        return holder(STILL, new StillRecipe(OLD_STILL, 4, water(9), lava(output)));
    }

    private static void replace(RecipeHolder<?>... recipes) {
        RecipeManagers.replace(RecipeMap.create(List.of(recipes)));
    }

    private static CompoundTag save(GameTestHelper test, TilePowered tile) {
        return tile.saveCustomOnly(test.getLevel().registryAccess());
    }

    private static void load(GameTestHelper test, TilePowered tile, CompoundTag tag) {
        ValueIOUtil.readTag(tag, test.getLevel().registryAccess(), tile::loadCustomOnly);
    }

    private static void paused(GameTestHelper test, TilePowered tile, String reason) {
        var before = save(test, tile);
        require(!tile.processWorkStep() && before.equals(save(test, tile)), reason);
    }

    private static CompoundTag fermenting(GameTestHelper test, int amount) {
        TileFermenter tile = machine(test, "fermenter", 1);
        tile.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
        tile.setItem(1, new ItemStack(Items.COAL, 3));
        tile.getTankManager().getTank(0).setFluid(water(amount));
        tile.getEnergyManager().setEnergyStored(4200);
        for (int i = 0; i < 4; i++) require(tile.processWorkStep(), "Could not start a paid fermentation");
        var tag = save(test, tile);
        require(tag.getIntOr("FermentationTime", 0) == 200 && tile.getWorkCounter() == 4
            && tag.getStringOr("ActiveRecipe", "").equals(OLD_FERMENTER.toString()), "Unexpected active batch");
        tag.remove("WorkRecipeType");
        tag.remove("ActiveRecipeKey");
        tag.remove("ActiveRecipeSignature");
        return tag;
    }

    private static void finishFermenting(GameTestHelper test, TileFermenter tile, int remaining) {
        abort(test, tile, () -> require(tile.processWorkStep(), "Could not simulate the paid cycle"));
        require(tile.processWorkStep() && tile.processWorkStep(), "The original recipe should resume the reserved input");
        var tag = save(test, tile);
        require(tile.getWorkCounter() == 0 && tile.getEnergyManager().getEnergyStored() == 0
            && tile.getItem(0).getCount() == 1 && tile.getItem(1).getCount() == 2
            && tile.getTankManager().getTank(0).getFluid().equals(water(remaining))
            && tile.getTankManager().getTank(1).getFluid().equals(lava(600))
            && tag.getIntOr("FuelBurnTime", 0) == 2 && !tag.contains("ActiveRecipeSignature"),
            "A resumed batch spent extra resources or used the wrong multiplier");
    }

    private static long fill(TileFermenter tile, FluidVolume fluid, boolean commit) {
        var port = FluidStorage.SIDED.find(tile.getLevel(), tile.getBlockPos(), Direction.NORTH);
        require(port != null, "Missing side storage on the real fermenter");
        try (var tx = Transaction.openOuter()) {
            long moved = port.insert(fluid.variant(), fluid.amount(), tx);
            if (commit) tx.commit();
            return moved;
        }
    }

    private static RecipeHolder<?> unrelated(String id, FluidVolume input) {
        return holder(id, new FermenterRecipe(Identifier.parse(id), Ingredient.of(Items.CACTUS), 300, 2, Fluids.LAVA, input));
    }

    @GameTest
    public void emptyLegacyFermenterRejectsUnrelatedRefillsUntilItsOwnerReturns(GameTestHelper test) {
        var legacy = fermenting(test, 100);
        var previous = RecipeManagers.getRecipeMap();
        try {
            var other = unrelated("r3:other_liquid", lava(100));
            var waterUser = unrelated("r3:other_water", water(100));
            replace(other, waterUser);
            TileFermenter live = machine(test, "fermenter", 2);
            load(test, live, legacy);
            var pending = save(test, live);
            require(fill(live, lava(250), true) == 0 && fill(live, water(250), true) == 0
                && pending.equals(save(test, live)), "An unrelated recipe filled a reserved empty tank");

            TileFermenter reopened = machine(test, "fermenter", 3);
            load(test, reopened, pending);
            var owner = fermenter(2);
            replace(other, waterUser, owner, holder("r3:also_claims_old_key", owner.value()));
            require(fill(reopened, water(250), true) == 0 && pending.equals(save(test, reopened)),
                "A refill selected an ambiguous legacy owner");

            replace(other, waterUser, owner);
            // No intervening tick or save. Aborting the fill must also restore the unresolved identity.
            require(fill(reopened, water(250), false) == water(250).amount(), "Restored owner could not immediately accept water");
            replace(other, waterUser);
            require(pending.equals(save(test, reopened)), "A simulated refill leaked fluid or a migrated batch key");

            replace(other, waterUser, owner);
            require(fill(reopened, water(1).withAmount(1), true) == 1, "A paid empty tank rejected a one-droplet refill");
            var state = save(test, reopened);
            require(FERMENTER.equals(state.getStringOr("WorkRecipe", "")) && state.contains("ActiveRecipeSignature"),
                "A committed refill did not migrate the paid batch");
            TileFermenter resumed = machine(test, "fermenter", 4);
            load(test, resumed, state);
            long rest = water(250).amount() - 1;
            require(fill(resumed, water(250).withAmount(rest), true) == rest, "Could not finish a partial refill after reopening");
            finishFermenting(test, resumed, 50);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void signedEmptyFermenterKeepsItsExactVariantWhilePaused(GameTestHelper test) {
        var legacy = fermenting(test, 100);
        var previous = RecipeManagers.getRecipeMap();
        try {
            var owner = fermenter(2);
            replace(owner);
            TileFermenter bound = machine(test, "fermenter", 2);
            load(test, bound, legacy);
            var signed = save(test, bound);
            require(signed.contains("ActiveRecipeSignature"), "Expected a signed empty batch");
            replace(unrelated("r3:other_liquid", lava(100)), unrelated("r3:other_water", water(100)));
            TileFermenter reopened = machine(test, "fermenter", 3);
            load(test, reopened, signed);
            require(fill(reopened, lava(250), true) == 0 && signed.equals(save(test, reopened)),
                "A signed batch accepted the wrong variant");
            require(fill(reopened, water(250), true) == water(250).amount(), "A signed batch lost its exact input");
            paused(test, reopened, "An unrelated recipe claimed a signed reservation");
            replace(owner);
            finishFermenting(test, reopened, 50);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void fermenterSaveWithoutProgressBindsMemoryAndDiskTogether(GameTestHelper test) {
        var legacy = fermenting(test, 1000);
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace();
            TileFermenter live = machine(test, "fermenter", 2);
            load(test, live, legacy);
            replace(fermenter(2));
            var saved = save(test, live);
            require(FERMENTER.equals(saved.getStringOr("WorkRecipe", "")) && FERMENTER.equals(saved.getStringOr("ActiveRecipe", ""))
                && saved.getBooleanOr("ActiveRecipeKey", false) && saved.contains("ActiveRecipeSignature")
                && saved.getIntOr("FermentationTime", 0) == 200, "Save-only migration did not bind both keys");
            replace(fermenter(3));
            TileFermenter reopened = machine(test, "fermenter", 3);
            load(test, reopened, saved);
            require(saved.equals(save(test, live)) && saved.equals(save(test, reopened)), "A reload rewrote the paid batch signature");
            paused(test, live, "An in-memory P2 reservation adopted a higher yield");
            paused(test, reopened, "A reopened P2 reservation adopted a higher yield");
            replace(fermenter(2));
            finishFermenting(test, live, 700);
            finishFermenting(test, reopened, 700);
            require(save(test, live).equals(save(test, reopened)), "Live and reopened fermentation diverged");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void emptyTankDoesNotUndoTheFirstRecoverableFermentation(GameTestHelper test) {
        var legacy = fermenting(test, 100);
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace();
            TileFermenter tile = machine(test, "fermenter", 2);
            load(test, tile, legacy);
            replace(fermenter(2));
            require(tile.getTankManager().getTank(0).isEmpty() && !tile.processWorkStep(), "Empty input should pause");
            // No intervening save. A blocked step rolls back work, but the recoverable identity must survive.
            replace(fermenter(3));
            tile.getTankManager().getTank(0).setFluid(water(250));
            paused(test, tile, "An empty-tank pause forgot the original yield");
            replace(fermenter(2));
            finishFermenting(test, tile, 50);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void fermenterAttachingToLevelBindsBeforeAnyTickOrSave(GameTestHelper test) {
        var legacy = fermenting(test, 1000);
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace(fermenter(2));
            TileFermenter placed = machine(test, "fermenter", 2);
            var detached = new TileFermenter(placed.getBlockPos(), placed.getBlockState());
            load(test, detached, legacy);
            detached.setLevel(test.getLevel());
            load(test, placed, legacy);
            replace(fermenter(3));
            paused(test, detached, "Loading before setLevel lost the first recoverable identity");
            paused(test, placed, "Loading after setLevel lost the first recoverable identity");
            replace(fermenter(2));
            finishFermenting(test, detached, 700);
            finishFermenting(test, placed, 700);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    private static CompoundTag buffered(GameTestHelper test) {
        TileStill tile = machine(test, "still", 1);
        tile.getTankManager().getTank(0).setFluid(water(36));
        tile.getEnergyManager().setEnergyStored(800);
        require(tile.processWorkStep(), "Expected one paid still step");
        var tag = save(test, tile);
        tag.remove("WorkRecipeType");
        var buffer = new CompoundTag();
        buffer.putString("id", "minecraft:water");
        buffer.putInt("amount", 36);
        tag.put("Buffer", buffer);
        return tag;
    }

    private static void finishStill(GameTestHelper test, TileStill tile) {
        require(tile.getWorkCounter() == 1 && tile.getEnergyManager().getEnergyStored() == 600, "Lost paid work");
        require(tile.processWorkStep() && tile.processWorkStep(), "Still could not resume the original buffer");
        abort(test, tile, () -> require(tile.processWorkStep(), "Could not simulate reserved distillation"));
        require(tile.processWorkStep() && tile.getWorkCounter() == 0 && tile.getEnergyManager().getEnergyStored() == 0
            && tile.getTankManager().getTank(0).getFluid().equals(water(36))
            && tile.getTankManager().getTank(1).getFluid().equals(lava(12)) && !save(test, tile).contains("Buffer"),
            "Still redirected its buffer or withdrew the fresh input");
    }

    @GameTest
    public void legacyStillRejectsSmallerAndLargerBatchesBeforeBinding(GameTestHelper test) {
        var legacy = buffered(test);
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace(holder(OLD_STILL.toString(), new StillRecipe(OLD_STILL, 4, water(8), lava(3))));
            TileStill live = machine(test, "still", 2);
            load(test, live, legacy);
            paused(test, live, "A 32 mB batch stranded part of a 36 mB buffer");
            var pending = save(test, live);
            require(!pending.contains("WorkRecipeType") && !pending.contains("BufferRecipe")
                && pending.getCompound("Buffer").orElseThrow().getLongOr("amount", 0) == water(36).amount(),
                "An incompatible smaller batch claimed the legacy key");
            replace(holder(OLD_STILL.toString(), new StillRecipe(OLD_STILL, 4, water(10), lava(3))));
            TileStill reopened = machine(test, "still", 3);
            load(test, reopened, pending);
            paused(test, reopened, "A 40 mB batch claimed a 36 mB buffer");
            require(pending.equals(save(test, reopened)), "A larger batch rewrote the pending reservation");
            replace(still(3));
            finishStill(test, live);
            finishStill(test, reopened);
            require(save(test, live).equals(save(test, reopened)), "Legacy still recovery changed after reopening");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void legacyStillKeepsMultipleWholeBatchesAcrossRestart(GameTestHelper test) {
        var legacy = buffered(test);
        legacy.getCompound("Buffer").orElseThrow().putInt("amount", 72);
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace(still(3));
            TileStill tile = machine(test, "still", 2);
            load(test, tile, legacy);
            tile.getEnergyManager().setEnergyStored(1400);
            for (int i = 0; i < 3; i++) require(tile.processWorkStep(), "First whole batch did not resume paid work");
            var half = save(test, tile);
            require(half.getCompound("Buffer").orElseThrow().getLongOr("amount", 0) == water(36).amount()
                && tile.getTankManager().getTank(1).getFluid().equals(lava(12)) && tile.getEnergyManager().getEnergyStored() == 800,
                "The first batch consumed more than one reserved cycle");
            TileStill reopened = machine(test, "still", 3);
            load(test, reopened, half);
            for (int i = 0; i < 3; i++) require(reopened.processWorkStep(), "The second batch stalled");
            abort(test, reopened, () -> require(reopened.processWorkStep(), "Could not simulate final buffered conversion"));
            require(reopened.processWorkStep() && !save(test, reopened).contains("Buffer")
                && reopened.getTankManager().getTank(0).getFluid().equals(water(36))
                && reopened.getTankManager().getTank(1).getFluid().equals(lava(24))
                && reopened.getEnergyManager().getEnergyStored() == 0, "A whole legacy batch was lost or used fresh liquid");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void stillSaveWithoutProgressBindsMemoryAndDiskTogether(GameTestHelper test) {
        var legacy = buffered(test);
        var previous = RecipeManagers.getRecipeMap();
        try {
            replace();
            TileStill live = machine(test, "still", 2);
            load(test, live, legacy);
            replace(still(3));
            var saved = save(test, live);
            require(STILL.equals(saved.getStringOr("WorkRecipe", "")) && STILL.equals(saved.getStringOr("BufferRecipe", ""))
                && saved.contains("BufferOutput") && saved.getIntOr("WorkCounter", 0) == 1, "Partial buffer migration");
            replace(still(5));
            TileStill reopened = machine(test, "still", 3);
            load(test, reopened, saved);
            require(saved.equals(save(test, live)) && saved.equals(save(test, reopened)), "A reload rewrote the buffer signature");
            paused(test, live, "The live buffer adopted a replacement yield");
            paused(test, reopened, "The reopened buffer adopted a replacement yield");
            replace(still(3));
            finishStill(test, live);
            finishStill(test, reopened);
            require(save(test, live).equals(save(test, reopened)), "Live and reopened distillation diverged");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void keylessBufferWaitsForOneRecipeAndKeepsItAcrossReordering(GameTestHelper test) {
        var legacy = buffered(test);
        legacy.remove("WorkRecipe");
        legacy.putInt("WorkCounter", 0);
        var previous = RecipeManagers.getRecipeMap();
        try {
            var other = holder("r3:alternative", new StillRecipe(Identifier.parse("r3:alternative"), 4, water(9), lava(5)));
            replace(other, still(3));
            TileStill tile = machine(test, "still", 2);
            load(test, tile, legacy);
            tile.getEnergyManager().setEnergyStored(800);
            paused(test, tile, "A keyless buffer must not pick the first of two matching recipes");
            require(!save(test, tile).contains("BufferRecipe"), "Ambiguous input acquired a recipe on save");
            replace(still(3));
            var migrated = save(test, tile);
            require(STILL.equals(migrated.getStringOr("BufferRecipe", "")) && STILL.equals(migrated.getStringOr("WorkRecipe", "")),
                "A unique keyless buffer did not migrate before the first work step");
            replace(other);
            paused(test, tile, "Removing the unique owner must not transfer its reserved buffer");
            replace(other, still(3));
            require(tile.processWorkStep(), "The pinned recipe should retain priority over a new candidate");
            finishStill(test, tile);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void stillDoesNotUseFallbackForAnIncompatibleLegacyBuffer(GameTestHelper test) {
        var legacy = buffered(test);
        var previous = RecipeManagers.getRecipeMap();
        try {
            var other = holder("r3:other", new StillRecipe(Identifier.parse("r3:other"), 4, water(9), lava(5)));
            replace(other, holder(STILL, new StillRecipe(OLD_STILL, 4, lava(9), water(3))));
            TileStill tile = machine(test, "still", 2);
            load(test, tile, legacy);
            paused(test, tile, "An incompatible legacy key must not fall through to the next matching fluid");
            replace(other, holder(STILL, new StillRecipe(OLD_STILL, 3, water(9), lava(3))));
            paused(test, tile, "Changing the saved step count must not discard paid credit");
            replace(other, holder(STILL, new StillRecipe(OLD_STILL, 4, water(10), lava(3))));
            paused(test, tile, "A single matching step does not make a complete buffer");
            var pending = save(test, tile);
            require(OLD_STILL.toString().equals(pending.getStringOr("WorkRecipe", "")) && !pending.contains("WorkRecipeType")
                && !pending.contains("BufferRecipe"), "A mismatched buffer was partially migrated");
            replace(still(3));
            tile.getEnergyManager().setEnergyStored(0);
            require(!tile.processWorkStep(), "A powerless still unexpectedly progressed");
            replace(other, still(5));
            tile.getEnergyManager().setEnergyStored(600);
            paused(test, tile, "A no-power pause discarded the buffer's original terms");
            replace(other, still(3));
            finishStill(test, tile);
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }
}
