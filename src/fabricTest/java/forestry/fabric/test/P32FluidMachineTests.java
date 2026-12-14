package forestry.fabric.test;

import forestry.api.core.climate.IClimateControlled;
import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidUnits;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.machines.IForestryRecipe;
import forestry.apiculture.alveary.multiblock.AlvearyHygroregulatorBlockEntity;
import forestry.apiculture.features.ApicultureRecipeTypes;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import forestry.core.content.machines.inventory.InventoryCarpenter;
import forestry.core.content.machines.inventory.InventoryFabricator;
import forestry.core.content.machines.inventory.InventoryFermenter;
import forestry.core.content.machines.tiles.TileCarpenter;
import forestry.core.content.machines.tiles.TileFabricator;
import forestry.core.content.machines.tiles.TileFermenter;
import forestry.core.content.machines.tiles.TileStill;
import forestry.core.platform.fluids.ForestryFluids;
import forestry.core.platform.registration.FeatureRecipeType;
import forestry.core.platform.tile.ILiquidTankTile;
import forestry.core.platform.tile.TilePowered;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.platform.util.ValueIOUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidStorage;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.material.Fluids;

import static forestry.fabric.test.F1RegistrationTests.require;
import static forestry.fabric.test.F2MachineTests.abort;
import static forestry.fabric.test.F2MachineTests.machine;

public final class P32FluidMachineTests {
    private static <R extends IForestryRecipe> R recipe(FeatureRecipeType<R> type, String name) {
        var id = Identifier.fromNamespaceAndPath("forestrylifecycletest", "p32_" + name);
        return RecipeUtils.getRecipeHolders(RecipeUtils.getRecipeMap(), type)
            .filter(holder -> holder.id().identifier().equals(id)).findFirst()
            .orElseThrow(() -> new AssertionError("Test recipe was not loaded: " + id)).value();
    }

    private static FluidVolume second(FluidIngredient ingredient, int milliBuckets) {
        var choices = ingredient.candidates();
        require(choices.size() == 2 && choices.getFirst().getFluid() == ForestryFluids.EXPERIENCE.getFluid()
            && choices.get(1).getFluid() == ForestryFluids.SHORT_MEAD.getFluid(), "Missing tagged alternatives: " + choices);
        var actual = choices.get(1);
        require(actual.amount() == FluidUnits.fromMilliBuckets(milliBuckets) && ingredient.test(actual)
            && !ingredient.test(actual.withAmount(actual.amount() - 1))
            && ingredient.resolve(actual.withAmount(actual.amount() + 1)).equals(actual), "Ingredient resolved the wrong variant or amount");
        return actual;
    }

    private static void insert(ILiquidTankTile tile, FluidVolume fluid) {
        var storage = FluidStorage.SIDED.find(tile.getLevel(), tile.getBlockPos(), Direction.NORTH);
        require(storage != null, "Missing automation port on " + tile);
        try (var tx = Transaction.openOuter()) {
            require(storage.insert(fluid.variant(), fluid.amount(), tx) == fluid.amount(), "Port rejected " + fluid + " on " + tile);
            tx.commit();
        }
    }

    private static void blocked(GameTestHelper test, TilePowered tile, String reason) {
        var registries = test.getLevel().registryAccess();
        var saved = tile.saveCustomOnly(registries);
        require(!tile.processWorkStep() && saved.equals(tile.saveCustomOnly(registries)), reason);
    }

    @GameTest
    public void stillUsesSecondFluidAndMultipliesThePerStepQuantity(GameTestHelper test) {
        var input = second(recipe(FactoryRecipeTypes.STILL, "still").getFluidIngredient(), 7);
        TileStill original = machine(test, "still", 1);
        original.getEnergyManager().setEnergyStored(600);
        insert(original, input.withAmount(3 * input.amount() - 1));
        blocked(test, original, "Still accepted less than one batch");
        insert(original, input.withAmount(1));
        var output = original.getTankManager().getTank(1);
        output.setFluid(ForestryFluids.BIO_ETHANOL.getFluid(1).withAmount(output.getCapacity()));
        blocked(test, original, "Full output spent liquid or power");
        output.setFluid(FluidVolume.EMPTY);
        require(original.processWorkStep(), "Still rejected an exact batch");
        var registries = test.getLevel().registryAccess();
        var saved = original.saveCustomOnly(registries);
        TileStill restored = machine(test, "still", 2);
        ValueIOUtil.readTag(saved, registries, restored::loadCustomOnly);
        require(restored.processWorkStep(), "Could not resume paid distillation");
        abort(test, restored, () -> require(restored.processWorkStep(), "Still could not simulate its last step"));
        require(restored.processWorkStep() && restored.getTankManager().getTank(0).isEmpty()
            && restored.getTankManager().getTank(1).getFluid().equals(ForestryFluids.BIO_ETHANOL.getFluid(12))
            && restored.getEnergyManager().getEnergyStored() == 0, "Expected exactly 21 mB of short mead to produce 12 mB");
        test.succeed();
    }

    @GameTest
    public void legacyBiomassStillRecipeKeepsItsBatchRatio(GameTestHelper test) {
        TileStill still = machine(test, "still", 1);
        insert(still, ForestryFluids.BIOMASS.getFluid(1000));
        still.getEnergyManager().setEnergyStored(20000);
        for (int i = 0; i < 100; i++) require(still.processWorkStep(), "Ethanol batch stopped at " + i);
        require(still.getTankManager().getTank(0).isEmpty()
            && still.getTankManager().getTank(1).getFluid().equals(ForestryFluids.BIO_ETHANOL.getFluid(300)),
            "Production distillation did not convert 1000 mB of biomass into 300 mB of ethanol");
        test.succeed();
    }

    private static final class Climate implements IClimateControlled {
        int humidity;
        int temperature;
        @Override public void addHumidityChange(byte steps) { humidity += steps; }
        @Override public void addTemperatureChange(byte steps) { temperature += steps; }
    }

    @GameTest
    public void hygroregulatorRemembersTheActualLiquidAndRemainingTicks(GameTestHelper test) {
        var input = second(recipe(ApicultureRecipeTypes.HYGROREGULATOR, "hygroregulator").getFluidIngredient(), 5);
        var level = test.getLevel();
        var registries = level.registryAccess();
        var tile = (AlvearyHygroregulatorBlockEntity) F2MachineTests.place(level, test.absolutePos(new BlockPos(1, 2, 1)), "alveary_hygroregulator");
        var climate = new Climate();
        insert(tile, input.withAmount(input.amount() - 1));
        tile.changeClimate(1, climate);
        require(tile.getTankManager().getTank(0).getAmount() == input.amount() - 1 && climate.temperature == 0 && climate.humidity == 0,
            "Hygroregulator ran one droplet short");
        insert(tile, input.withAmount(1));
        var before = tile.saveCustomOnly(registries);
        try (var outer = Transaction.openOuter()) {
            tile.changeClimate(2, climate);
            require(tile.getTankManager().getTank(0).isEmpty(), "Tagged hygroregulator input was not consumed");
        }
        require(before.equals(tile.saveCustomOnly(registries)) && climate.temperature == 0 && climate.humidity == 0,
            "Aborted climate change escaped its transaction");
        tile.changeClimate(2, climate);
        var saved = tile.saveCustomOnly(registries);
        var liquid = FluidVolume.CODEC.parse(registries.createSerializationContext(NbtOps.INSTANCE), saved.getCompound("CurrentLiquid").orElseThrow()).getOrThrow();
        require(liquid.equals(input) && saved.getIntOr("TransferTime", 0) == 2 && climate.temperature == 2 && climate.humidity == -1,
            "Hygroregulator saved the representative instead of the consumed variant or changed the signed effect");
        var restored = (AlvearyHygroregulatorBlockEntity) F2MachineTests.place(level, test.absolutePos(new BlockPos(3, 2, 1)), "alveary_hygroregulator");
        ValueIOUtil.readTag(saved, registries, restored::loadCustomOnly);
        for (int tick = 3; tick <= 5; tick++) restored.changeClimate(tick, climate);
        require(climate.temperature == 6 && climate.humidity == -3 && restored.getTankManager().getTank(0).isEmpty(),
            "Restart changed the three-tick climate effect or charged fluid twice");
        test.succeed();
    }

    @GameTest
    public void carpenterUsesTheActualFluidWithABoxAndShapelessGrid(GameTestHelper test) {
        var input = second(recipe(FactoryRecipeTypes.CARPENTER, "carpenter").getFluidIngredient(), 50);
        TileCarpenter tile = machine(test, "carpenter", 1);
        tile.getCraftingInventory().setItem(0, new ItemStack(Items.QUARTZ));
        tile.getCraftingInventory().setItem(1, new ItemStack(Items.ECHO_SHARD));
        tile.setItem(InventoryCarpenter.SLOT_INVENTORY_1, new ItemStack(Items.ECHO_SHARD));
        tile.setItem(InventoryCarpenter.SLOT_INVENTORY_1 + 1, new ItemStack(Items.QUARTZ));
        tile.setItem(InventoryCarpenter.SLOT_BOX, new ItemStack(Items.BARREL));
        tile.getEnergyManager().setEnergyStored(408);
        insert(tile, input.withAmount(input.amount() - 1));
        blocked(test, tile, "Carpenter accepted an incomplete fluid ingredient");
        insert(tile, input.withAmount(2));
        var result = new ItemStack(Items.EMERALD, 2);
        require(tile.processWorkStep() && ItemStack.matches(tile.getCraftPreviewInventory().getItem(0), result), "Invalid carpenter preview");
        abort(test, tile, () -> require(tile.processWorkStep(), "Could not simulate carpenter output"));
        require(tile.processWorkStep() && tile.getTankManager().getTank(0).getFluid().equals(input.withAmount(1))
            && tile.getItem(InventoryCarpenter.SLOT_BOX).isEmpty() && tile.getItem(InventoryCarpenter.SLOT_INVENTORY_1).isEmpty()
            && tile.getItem(InventoryCarpenter.SLOT_INVENTORY_1 + 1).isEmpty() && ItemStack.matches(tile.getItem(InventoryCarpenter.SLOT_PRODUCT), result),
            "Carpenter consumed the wrong components or rounded away the remaining droplet");
        test.succeed();
    }

    @GameTest
    public void unpopulatedFluidTagDoesNotMakeCarpentryFree(GameTestHelper test) {
        var input = recipe(FactoryRecipeTypes.CARPENTER, "empty_carpenter").getFluidIngredient();
        require(!input.isEmpty() && input.candidates().isEmpty() && !input.test(FluidVolume.EMPTY), "An empty tag became an optional input");
        TileCarpenter tile = machine(test, "carpenter", 1);
        tile.getCraftingInventory().setItem(0, new ItemStack(Items.PRISMARINE_SHARD));
        tile.getCraftingInventory().setItem(1, new ItemStack(Items.PRISMARINE_SHARD));
        tile.setItem(InventoryCarpenter.SLOT_INVENTORY_1, new ItemStack(Items.PRISMARINE_SHARD, 2));
        tile.getEnergyManager().setEnergyStored(408);
        blocked(test, tile, "Empty tag accepted an empty tank");
        insert(tile, ForestryFluids.SHORT_MEAD.getFluid(50));
        blocked(test, tile, "Empty tag accepted an unrelated fluid");
        test.succeed();
    }

    @GameTest
    public void fabricatorMeltsAndConsumesTheSecondTaggedFluid(GameTestHelper test) {
        var input = second(recipe(FactoryRecipeTypes.FABRICATOR, "fabricator").getFluidIngredient(), 75);
        TileFabricator tile = machine(test, "thermionic_fabricator", 1);
        tile.workCycle();
        tile.setItem(InventoryFabricator.SLOT_METAL, new ItemStack(Items.PRISMARINE_CRYSTALS));
        tile.serverTick(test.getLevel(), tile.getBlockPos(), tile.getBlockState());
        var tank = tile.getTankManager().getTank(0);
        require(tile.getItem(InventoryFabricator.SLOT_METAL).isEmpty() && tank.getFluid().equals(input.withAmount(FluidUnits.fromMilliBuckets(100))),
            "Fabricator smelting did not supply the second tagged option");
        tile.getCraftingInventory().setItem(0, new ItemStack(Items.ECHO_SHARD));
        tile.getCraftingInventory().setItem(1, new ItemStack(Items.ECHO_SHARD));
        tile.setItem(InventoryFabricator.SLOT_INVENTORY_1, new ItemStack(Items.ECHO_SHARD, 2));
        require(tile.hasWork(), "Fabricator rejected molten short mead");
        abort(test, tile, () -> {
            tile.workCycle();
            require(!tile.getItem(InventoryFabricator.SLOT_RESULT).isEmpty(), "No simulated fabrication result");
        });
        tile.workCycle();
        require(tank.getFluid().equals(ForestryFluids.SHORT_MEAD.getFluid(25)) && tile.getItem(InventoryFabricator.SLOT_INVENTORY_1).isEmpty()
            && ItemStack.matches(tile.getItem(InventoryFabricator.SLOT_RESULT), new ItemStack(Items.LAPIS_LAZULI, 2)),
            "Fabricator did not charge exactly 75 mB of the actual molten fluid");
        test.succeed();
    }

    @GameTest
    public void shapelessFabricatorChecksFluidComponentsBeforeConsumingAnything(GameTestHelper test) {
        var input = second(recipe(FactoryRecipeTypes.FABRICATOR, "unordered_fabricator").getFluidIngredient(), 75);
        TileFabricator tile = machine(test, "thermionic_fabricator", 1);
        tile.getCraftingInventory().setItem(0, new ItemStack(Items.ECHO_SHARD));
        tile.getCraftingInventory().setItem(1, new ItemStack(Items.PRISMARINE_SHARD));
        tile.setItem(InventoryFabricator.SLOT_INVENTORY_1, new ItemStack(Items.PRISMARINE_SHARD));
        tile.setItem(InventoryFabricator.SLOT_INVENTORY_1 + 1, new ItemStack(Items.ECHO_SHARD));
        var tank = tile.getTankManager().getTank(0);
        var tag = new CompoundTag();
        tag.putString("quality", "unrefined");
        var patch = DataComponentPatch.builder().set(DataComponents.CUSTOM_DATA, CustomData.of(tag)).build();
        var wrong = new FluidVolume(FluidVariant.of(input.getFluid(), patch), input.amount());
        tank.setFluid(wrong);
        require(!tile.hasWork(), "Fabricator accepted a conflicting fluid component");
        tile.workCycle();
        require(tank.getFluid().equals(wrong) && tile.getItem(InventoryFabricator.SLOT_RESULT).isEmpty()
            && !tile.getItem(InventoryFabricator.SLOT_INVENTORY_1).isEmpty()
            && !tile.getItem(InventoryFabricator.SLOT_INVENTORY_1 + 1).isEmpty(), "Component mismatch consumed resources");
        tank.setFluid(ForestryFluids.SHORT_MEAD.getFluid(75));
        require(!tile.hasWork(), "Fabricator ignored a missing required fluid component");
        tank.setFluid(input);
        require(tile.hasWork(), "Valid component-bearing shapeless recipe was rejected");
        tile.workCycle();
        require(tank.isEmpty() && tile.getItem(InventoryFabricator.SLOT_INVENTORY_1).isEmpty()
            && tile.getItem(InventoryFabricator.SLOT_INVENTORY_1 + 1).isEmpty()
            && ItemStack.matches(tile.getItem(InventoryFabricator.SLOT_RESULT), new ItemStack(Items.AMETHYST_SHARD, 3)),
            "Shapeless fabrication did not use both ingredients and the specified fluid components");
        test.succeed();
    }

    @GameTest
    public void fermenterResumesSecondFluidUsingTheRealFuelRate(GameTestHelper test) {
        var input = second(recipe(FactoryRecipeTypes.FERMENTER, "fermenter").getFluidIngredient(), 100);
        TileFermenter original = machine(test, "fermenter", 1);
        original.setItem(InventoryFermenter.SLOT_RESOURCE, new ItemStack(Items.ECHO_SHARD, 2));
        original.setItem(InventoryFermenter.SLOT_FUEL, new ItemStack(Items.COAL, 2));
        original.getEnergyManager().setEnergyStored(4200);
        insert(original, input.withAmount(input.amount() - 1));
        blocked(test, original, "Fermenter accepted less than one fuel cycle");
        insert(original, input.withAmount(FluidUnits.fromMilliBuckets(150) + 2));
        for (int i = 0; i < 3; i++) require(original.processWorkStep(), "Unpaid fermenter preparation");
        abort(test, original, () -> require(original.processWorkStep(), "Could not simulate ingredient reservation"));
        require(original.processWorkStep(), "First fuel cycle failed");
        var registries = test.getLevel().registryAccess();
        var saved = original.saveCustomOnly(registries);
        require(saved.getStringOr("ActiveRecipe", "").equals("forestrylifecycletest:p32_fermenter")
            && saved.getIntOr("FermentationTime", 0) == 150 && original.getTankManager().getTank(1).getFluid().equals(ForestryFluids.BIOMASS.getFluid(200)),
            "Expected a 100 mB first cycle and 150 mB left to ferment");
        TileFermenter restored = machine(test, "fermenter", 2);
        ValueIOUtil.readTag(saved, registries, restored::loadCustomOnly);
        var tank = restored.getTankManager().getTank(0);
        var remaining = tank.getFluid();
        tank.setFluid(FluidVolume.milliBuckets(Fluids.WATER, 1000));
        blocked(test, restored, "Active batch accepted a fluid outside its tag");
        tank.setFluid(ForestryFluids.EXPERIENCE.getFluid(250));
        blocked(test, restored, "An active batch silently switched to a different tag member");
        tank.setFluid(FluidVolume.EMPTY);
        var other = ForestryFluids.EXPERIENCE.getFluid(250);
        var port = FluidStorage.SIDED.find(restored.getLevel(), restored.getBlockPos(), Direction.NORTH);
        try (var tx = Transaction.openOuter()) {
            require(port != null && port.insert(other.variant(), other.amount(), tx) == 0, "Wrong tag member clogged a paid batch");
            tx.commit();
        }
        insert(restored, remaining);
        require(restored.processWorkStep() && restored.processWorkStep() && tank.getFluid().equals(input.withAmount(1))
            && restored.getTankManager().getTank(1).getFluid().equals(ForestryFluids.BIOMASS.getFluid(500))
            && restored.getItem(InventoryFermenter.SLOT_RESOURCE).getCount() == 1 && restored.getItem(InventoryFermenter.SLOT_FUEL).getCount() == 1
            && restored.getWorkCounter() == 0 && restored.getEnergyManager().getEnergyStored() == 0,
            "Expected three fuel cycles of 100, 100, 50 mB with no duplicate charge");
        test.succeed();
    }

    @GameTest
    public void fermenterLegacyFluidResourceRequiresTheDeclaredStartAmount(GameTestHelper test) {
        verifyFermenterStart(test, "legacy", Items.QUARTZ, FluidVolume.milliBuckets(Fluids.WATER, 250), 0);
    }

    @GameTest
    public void fermenterTaggedStartKeepsTheSecondVariantAndSurplus(GameTestHelper test) {
        var liquid = second(recipe(FactoryRecipeTypes.FERMENTER, "r4_fermenter_tagged").getFluidIngredient(), 250);
        verifyFermenterStart(test, "tagged", Items.LAPIS_LAZULI, liquid, 1);
    }

    @GameTest
    public void fermenterOmittedAmountRequiresOneBucketOnlyAtStart(GameTestHelper test) {
        verifyFermenterStart(test, "default", Items.AMETHYST_BLOCK, FluidVolume.milliBuckets(Fluids.WATER, 1000), 0);
    }

    private static void verifyFermenterStart(GameTestHelper test, String fixture, Item resource, FluidVolume threshold, long surplus) {
        String name = "r4_fermenter_" + fixture;
        var recipe = recipe(FactoryRecipeTypes.FERMENTER, name);
        var input = new ItemStack(resource, 2);
        var shortByOne = threshold.withAmount(threshold.amount() - 1);
        require(recipe.getFluidIngredient().amount() == threshold.amount() && !recipe.matches(input, shortByOne)
            && recipe.matches(input, threshold), "Incorrect declared starting amount for " + fixture);

        TileFermenter original = machine(test, "fermenter", 1);
        original.setItem(InventoryFermenter.SLOT_RESOURCE, input);
        original.setItem(InventoryFermenter.SLOT_FUEL, new ItemStack(Items.COAL, 2));
        original.getEnergyManager().setEnergyStored(8400);
        insert(original, shortByOne);
        blocked(test, original, "One droplet short of " + fixture + " startup amount paid for work");
        insert(original, threshold.withAmount(1 + surplus));
        for (int step = 1; step <= 3; step++) {
            require(original.processWorkStep() && original.getWorkCounter() == step, "Preparation failed at step " + step + " for " + fixture);
        }
        abort(test, original, () -> require(original.processWorkStep(), "First cycle failed inside caller transaction"));
        require(original.processWorkStep(), "Could not start the " + fixture + " fermentation batch");
        var registries = test.getLevel().registryAccess();
        var saved = original.saveCustomOnly(registries);
        long supplied = threshold.amount() + surplus;
        var remaining = threshold.withAmount(supplied - FluidUnits.fromMilliBuckets(100));
        require(saved.getStringOr("ActiveRecipe", "").equals("forestrylifecycletest:p32_" + name)
            && saved.getIntOr("FermentationTime", 0) == 150 && original.getTankManager().getTank(0).getFluid().equals(remaining)
            && original.getTankManager().getTank(1).getFluid().equals(ForestryFluids.BIOMASS.getFluid(200))
            && original.getEnergyManager().getEnergyStored() == 4200 && !recipe.matches(input, remaining),
            "Expected one paid 100 mB cycle leaving less than the start amount for " + fixture);

        TileFermenter restored = machine(test, "fermenter", 2);
        ValueIOUtil.readTag(saved, registries, restored::loadCustomOnly);
        require(restored.processWorkStep()
            && restored.getTankManager().getTank(0).getFluid().equals(threshold.withAmount(supplied - FluidUnits.fromMilliBuckets(200)))
            && restored.getTankManager().getTank(1).getFluid().equals(ForestryFluids.BIOMASS.getFluid(400)),
            "Reloaded " + fixture + " batch could not continue below its starting minimum");
        require(restored.processWorkStep() && restored.getWorkCounter() == 0
            && restored.getTankManager().getTank(0).getFluid().equals(threshold.withAmount(supplied - FluidUnits.fromMilliBuckets(250)))
            && restored.getTankManager().getTank(1).getFluid().equals(ForestryFluids.BIOMASS.getFluid(500))
            && restored.getItem(InventoryFermenter.SLOT_RESOURCE).getCount() == 1
            && restored.getItem(InventoryFermenter.SLOT_FUEL).getCount() == 1
            && restored.getEnergyManager().getEnergyStored() == 4200
            && restored.saveCustomOnly(registries).getIntOr("FuelBurnTime", -1) == 2,
            "The final 50 mB cycle changed the batch cost or yield for " + fixture);
        blocked(test, restored, "A new " + fixture + " batch started with less than the declared amount");
        test.succeed();
    }
}
