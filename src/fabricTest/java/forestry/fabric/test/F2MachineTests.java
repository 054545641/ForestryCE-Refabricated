package forestry.fabric.test;
import com.mojang.serialization.Lifecycle;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import forestry.api.core.ForestryError;
import forestry.api.core.fluids.FluidUnits;
import forestry.api.core.machines.CountedIngredient;

import forestry.core.content.energy.EnergyHelper;
import forestry.core.content.energy.EnergyTransferMode;
import forestry.core.content.energy.ForestryEnergyStorage;
import forestry.core.content.machines.recipes.FermenterRecipe;
import forestry.core.content.machines.recipes.MoistenerRecipe;
import forestry.core.content.machines.recipes.SmelterRecipe;
import forestry.core.content.machines.recipes.StillRecipe;
import forestry.core.content.machines.tiles.TileStill;
import forestry.core.content.machines.tiles.TileCarpenter;
import forestry.core.content.machines.tiles.TileFermenter;
import forestry.core.content.machines.tiles.TileMoistener;
import forestry.core.content.machines.tiles.TileSqueezer;
import forestry.core.content.machines.tiles.TileCentrifuge;
import forestry.core.content.machines.tiles.TileSmelter;
import forestry.core.content.machines.tiles.TileFabricator;
import forestry.core.content.machines.tiles.TileBottler;
import forestry.core.platform.block.BlockBase;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.tile.TilePowered;
import forestry.core.content.analyzer.TileAnalyzer;
import forestry.core.platform.util.SpeciesUtil;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.core.features.CoreDataComponents;
import forestry.core.platform.util.ValueIOUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.Shapes;
import forestry.api.core.fluids.FluidVolume;
import net.fabricmc.fabric.api.transfer.v1.item.ItemVariant;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;

import java.util.List;
import java.util.Map;

/** F2 ports of the N3 resource-conservation regressions, using real registered machines and Fabric transactions. */
public final class F2MachineTests {
	@GameTest public void analyzer(GameTestHelper h) {
		TileAnalyzer machine = machine(h, "analyzer", 1);
		ItemStack specimen = SpeciesUtil.BEE_TYPE.get().getDefaultSpecies().createStack(BeeLifeStage.DRONE);
		machine.setItem(2, specimen);
		machine.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(BuiltInRegistries.FLUID.getValue(Identifier.parse("forestry:honey")), 500));
		h.assertTrue(machine.hasWork(), "Analyzer staged specimen");
		abort(h, machine, () -> h.assertTrue(machine.workCycle(), "Analyzer nested conversion"));
		for (int i = 8; i < 12; i++) machine.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
		var before = machine.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!machine.workCycle() && before.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Analyzer full output rolls back honey and analysis component");
		ItemStack analyzed = specimen.copy();
		analyzed.set(CoreDataComponents.ANALYZED.get(), true);
		analyzed.setCount(63);
		machine.setItem(8, analyzed);
		h.assertTrue(machine.hasWork() && machine.workCycle(), "Prospective analyzed stack fits existing analyzed output");
		h.assertTrue(machine.getItem(8).getCount() == 64 && machine.getItem(0).isEmpty() && machine.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(400), "Analyzer exact conversion");
		h.succeed();
	}

    static net.minecraft.world.level.block.entity.BlockEntity place(net.minecraft.server.level.ServerLevel level, BlockPos pos, String path) {
        var block = BuiltInRegistries.BLOCK.getValue(Identifier.fromNamespaceAndPath("forestry", path));
        if (block == net.minecraft.world.level.block.Blocks.AIR) throw new AssertionError("Missing real machine " + path);
        level.setBlockAndUpdate(pos, block.defaultBlockState());
        return java.util.Objects.requireNonNull(level.getBlockEntity(pos));
    }
	@GameTest public void upgradedProgress(GameTestHelper h) {
		var circuits = forestry.api.IForestryApi.INSTANCE.getCircuitManager();
		var board = forestry.core.engine.circuits.ItemCircuitBoard.createCircuitboard(forestry.core.engine.circuits.EnumCircuitBoardType.BASIC,
			circuits.getLayout(forestry.api.core.circuits.ForestryCircuitLayouts.MACHINE_UPGRADE),
			new forestry.api.core.circuits.ICircuit[]{circuits.getCircuit("machine.speed.boost.1")});
		String[] ids = {"smelter", "squeezer", "centrifuge"};
		for (int i = 0; i < ids.length; i++) {
			TilePowered machine = machine(h, ids[i], 1);
			((forestry.core.engine.circuits.ISocketable) machine).setSocket(0, board.copy());
			machine.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 4));
			machine.getEnergyManager().setEnergyStored(10000);
			h.assertTrue(machine.processWorkStep() && machine.getWorkCounter() == 1, "Upgraded machine pays first step: " + ids[i]);
			var saved = machine.saveCustomOnly(h.getLevel().registryAccess());
			TilePowered restored = machine(h, ids[i], 2);
			ValueIOUtil.readTag(saved, h.getLevel().registryAccess(), restored::loadCustomOnly);
			ValueIOUtil.readTag(saved, h.getLevel().registryAccess(), restored::loadCustomOnly);
			h.assertTrue(restored.getWorkCounter() == 1 && restored.getStepsPerWorkCycle() == machine.getStepsPerWorkCycle()
				&& restored.getEnergyPerWorkCycle() == machine.getEnergyPerWorkCycle(), "Repeated load preserves progress and does not stack upgrades: " + ids[i]);
		}
		h.succeed();
	}

	static <T extends TilePowered> T machine(GameTestHelper h, String id, int x) {
		return (T) F2MachineTests.place(h.getLevel(), h.absolutePos(new BlockPos(x, 2, 1)), id);
	}

	static void abort(GameTestHelper h, TilePowered machine, Runnable operation) {
		var before = machine.saveCustomOnly(h.getLevel().registryAccess());
		try (var transaction = Transaction.openOuter()) { operation.run(); }
		h.assertTrue(before.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Parent rollback restores complete machine state: " + machine.getClass().getSimpleName());
	}

	@GameTest public void progress(GameTestHelper h) {
		TileStill still = machine(h, "still", 1);
		still.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 72));
		still.getEnergyManager().setEnergyStored(800);
		abort(h, still, () -> h.assertTrue(still.processWorkStep(), "Step can be simulated"));
		h.assertTrue(still.processWorkStep() && still.processWorkStep(), "Two paid steps");
		h.assertTrue(still.getWorkCounter() == 2 && still.getEnergyManager().getEnergyStored() == 400, "Energy and progress advance together");
		TileStill restored = machine(h, "still", 2);
		ValueIOUtil.readTag(still.saveCustomOnly(h.getLevel().registryAccess()), h.getLevel().registryAccess(), restored::loadCustomOnly);
		restored.getEnergyManager().setEnergyStored(0);
		var paused = restored.saveCustomOnly(h.getLevel().registryAccess());
		for (int i = 0; i < 8; i++) h.assertTrue(!restored.processWorkStep(), "No work without energy");
		h.assertTrue(paused.equals(restored.saveCustomOnly(h.getLevel().registryAccess())), "Power loss preserves paid progress and resources");
		restored.getEnergyManager().setEnergyStored(400);
		h.assertTrue(restored.processWorkStep(), "Resume third step");
		abort(h, restored, () -> h.assertTrue(restored.processWorkStep(), "Final step with inputs, output and energy can roll back"));
		h.assertTrue(restored.processWorkStep(), "Finish resumed batch");
		h.assertTrue(restored.getWorkCounter() == 0 && restored.getEnergyManager().getEnergyStored() == 0
			&& restored.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(36) && restored.getTankManager().getTank(1).getFluidAmount() == FluidUnits.fromMilliBuckets(12), "Restart consumes exactly remaining energy and one batch");
		h.succeed();
	}

	private static RecipeHolder<?> holder(String key, Recipe<?> recipe) {
		return new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, Identifier.parse(key)), recipe);
	}

	private static void assertPaused(GameTestHelper h, TilePowered machine, String reason) {
		var registries = h.getLevel().registryAccess();
		var before = machine.saveCustomOnly(registries);
		h.assertTrue(!machine.processWorkStep() && before.equals(machine.saveCustomOnly(registries)),
			"Paid work must pause without losing the saved recipe or any resources: " + reason);
	}

	@GameTest public void legacyPaidWorkNeedsOneUnambiguousRecipe(GameTestHelper h) {
		var registries = h.getLevel().registryAccess();
		TileStill original = machine(h, "still", 1);
		original.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 36));
		original.getEnergyManager().setEnergyStored(800);
		h.assertTrue(original.processWorkStep(), "Expected one paid still step");
		var legacy = original.saveCustomOnly(registries);
		legacy.remove("WorkRecipeType");
		var oldId = legacy.getStringOr("WorkRecipe", "");
		var previous = RecipeManagers.getRecipeMap();
		var recipe = previous.byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse(oldId))).value();
		var moved = holder("pack_a:still/alloy", recipe);
		var duplicate = holder("pack_b:still/alloy", recipe);
		var alternative = new StillRecipe(Identifier.parse("pack_b:other"), 4,
			FluidVolume.milliBuckets(Fluids.WATER, 9), FluidVolume.milliBuckets(Fluids.LAVA, 5));
		var fallback = holder("pack_b:other", alternative);
		var wrongType = previous.byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse("forestrylifecycletest:n3_smelter"))).value();
		try {
			RecipeManagers.replace(RecipeMap.create(List.of(fallback)));
			TileStill restored = machine(h, "still", 2);
			ValueIOUtil.readTag(legacy, registries, restored::loadCustomOnly);
			assertPaused(h, restored, "missing id despite matching input");
			RecipeManagers.replace(RecipeMap.create(List.of(holder(oldId, wrongType), fallback)));
			assertPaused(h, restored, "wrong recipe type at saved key");
			RecipeManagers.replace(RecipeMap.create(List.of(moved, duplicate)));
			assertPaused(h, restored, "ambiguous embedded alias");
			RecipeManagers.replace(RecipeMap.create(List.of(holder(oldId, alternative), moved)));
			assertPaused(h, restored, "outer key collides with a different recipe's embedded alias");

			RecipeManagers.replace(RecipeMap.create(List.of(moved)));
			h.assertTrue(restored.processWorkStep() && restored.getWorkCounter() == 2, "Unique legacy alias reset paid progress");
			var migrated = restored.saveCustomOnly(registries);
			h.assertTrue(migrated.getStringOr("WorkRecipe", "").equals(moved.id().identifier().toString())
				&& !migrated.getStringOr("WorkRecipeType", "").isEmpty(), "WorkRecipe did not migrate to the typed outer key");
			TileStill resumed = machine(h, "still", 3);
			ValueIOUtil.readTag(migrated, registries, resumed::loadCustomOnly);
			var aliasOnly = new StillRecipe(moved.id().identifier(), 4,
				FluidVolume.milliBuckets(Fluids.WATER, 9), FluidVolume.milliBuckets(Fluids.LAVA, 5));
			RecipeManagers.replace(RecipeMap.create(List.of(holder("pack_b:alternative", aliasOnly))));
			assertPaused(h, resumed, "typed outer key must not resolve as another embedded alias");
			RecipeManagers.replace(RecipeMap.create(List.of(moved)));
			h.assertTrue(resumed.processWorkStep() && resumed.processWorkStep() && resumed.getWorkCounter() == 0
				&& resumed.getEnergyManager().getEnergyStored() == 0 && resumed.getTankManager().getTank(0).isEmpty()
				&& resumed.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 12)),
				"Restoring the migrated key must finish exactly one batch on the remaining paid budget");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.succeed();
	}

	@GameTest public void stillConsumesReservedLegacyBufferBeforeFreshInput(GameTestHelper h) {
		var registries = h.getLevel().registryAccess();
		TileStill original = machine(h, "still", 1);
		original.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 36));
		original.getEnergyManager().setEnergyStored(800);
		h.assertTrue(original.processWorkStep(), "Expected a paid still step");
		var legacy = original.saveCustomOnly(registries);
		legacy.remove("WorkRecipeType");
		var reserved = new CompoundTag();
		reserved.putString("id", "minecraft:water");
		reserved.putInt("amount", 36);
		legacy.put("Buffer", reserved);
		TileStill restored = machine(h, "still", 2);
		ValueIOUtil.readTag(legacy, registries, restored::loadCustomOnly);
		h.assertTrue(restored.processWorkStep(), "Legacy buffer could not resume");
		var migrated = restored.saveCustomOnly(registries);
		var previous = RecipeManagers.getRecipeMap();
		try {
			var replacement = new StillRecipe(Identifier.parse("legacy:different"), 4,
				FluidVolume.milliBuckets(Fluids.WATER, 9), FluidVolume.milliBuckets(Fluids.LAVA, 5));
			RecipeManagers.replace(RecipeMap.create(List.of(holder("forestrylifecycletest:n3_still", replacement))));
			assertPaused(h, restored, "buffered input cannot be redirected after a yield change");
			ValueIOUtil.readTag(migrated, registries, restored::loadCustomOnly);
			assertPaused(h, restored, "buffered input cannot be redirected after restart");
		} finally {
			RecipeManagers.replace(previous);
		}
		for (int i = 0; i < 2; i++) h.assertTrue(restored.processWorkStep(), "Legacy buffer could not resume");
		h.assertTrue(!restored.saveCustomOnly(registries).contains("Buffer")
			&& restored.getTankManager().getTank(0).getFluid().equals(FluidVolume.milliBuckets(Fluids.WATER, 36))
			&& restored.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 12))
			&& restored.getEnergyManager().getEnergyStored() == 0, "Reserved liquid charged fresh inputs or produced the wrong amount");
		h.succeed();
	}

	@GameTest public void stillRefreshesMatchingInputsAfterRecipeReplacement(GameTestHelper h) {
		TileStill still = machine(h, "still", 1);
		still.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 36));
		still.getEnergyManager().setEnergyStored(800);
		h.assertTrue(still.processWorkStep(), "Expected a cached still recipe");
		var previous = RecipeManagers.getRecipeMap();
		try {
			RecipeManagers.replace(RecipeMap.EMPTY);
			assertPaused(h, still, "deleted recipe with unchanged fluid input");
			var replacement = new StillRecipe(Identifier.parse("legacy:renamed"), 4,
				FluidVolume.milliBuckets(Fluids.WATER, 9), FluidVolume.milliBuckets(Fluids.LAVA, 5));
			RecipeManagers.replace(RecipeMap.create(List.of(holder("forestrylifecycletest:n3_still", replacement))));
			for (int i = 0; i < 3; i++) h.assertTrue(still.processWorkStep(), "Replacement should consume remaining paid steps");
			h.assertTrue(still.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 20))
				&& still.getTankManager().getTank(0).isEmpty() && still.getEnergyManager().getEnergyStored() == 0,
				"Still used a stale recipe or reset paid work when the embedded id changed");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.succeed();
	}

	@GameTest public void paidRecipeKeepsPriorityOverNewMatchingRecipes(GameTestHelper h) {
		TileStill still = machine(h, "still", 1);
		still.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 36));
		still.getEnergyManager().setEnergyStored(800);
		h.assertTrue(still.processWorkStep(), "Expected one paid step");
		var previous = RecipeManagers.getRecipeMap();
		var saved = previous.byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse("forestrylifecycletest:n3_still")));
		var other = new StillRecipe(Identifier.parse("other:still"), 4,
			FluidVolume.milliBuckets(Fluids.WATER, 9), FluidVolume.milliBuckets(Fluids.LAVA, 5));
		try {
			RecipeManagers.replace(RecipeMap.create(List.of(holder("other:still", other), saved)));
			for (int i = 0; i < 3; i++) h.assertTrue(still.processWorkStep(), "Could not resume paid recipe");
			h.assertTrue(still.getWorkCounter() == 0 && still.getEnergyManager().getEnergyStored() == 0
				&& still.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 12)),
				"A higher-priority recipe took over a paid batch");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.succeed();
	}

	@GameTest public void carpenter(GameTestHelper h) {
		TileCarpenter machine = machine(h, "carpenter", 1);
		machine.getCraftingInventory().setItem(0, new ItemStack(Items.AMETHYST_SHARD));
		machine.getCraftingInventory().setItem(1, new ItemStack(Items.AMETHYST_SHARD));
		machine.setItem(9, new ItemStack(Items.CHEST, 4));
		machine.setItem(12, new ItemStack(Items.AMETHYST_SHARD, 8));
		machine.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 200));
		machine.checkRecipe(h.getLevel().registryAccess());
		h.assertTrue(machine.hasWork(), "Carpenter fixture recipe available");
		abort(h, machine, () -> h.assertTrue(machine.workCycle(), "Carpenter nested conversion"));
		machine.setItem(10, new ItemStack(Items.COBBLESTONE, 64));
		var full = machine.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!machine.workCycle() && full.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Late full output restores fluid, box and ingredients");
		machine.setItem(10, ItemStack.EMPTY);
		h.assertTrue(machine.workCycle() && machine.getItem(10).getCount() == 2 && machine.getItem(12).getCount() == 6
			&& machine.getItem(9).getCount() == 3 && machine.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(100), "Carpenter exact committed quantities");
		h.succeed();
	}

	@GameTest public void fermenter(GameTestHelper h) {
		TileFermenter machine = machine(h, "fermenter", 1);
		machine.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
		machine.setItem(1, new ItemStack(Items.COAL, 3));
		machine.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 1000));
		h.assertTrue(machine.hasWork() && machine.getItem(0).getCount() == 2 && machine.getItem(1).getCount() == 3, "Fermenter readiness preserves inputs and fuel");
		abort(h, machine, machine::workCycle);
		machine.getTankManager().getTank(1).setFluid(FluidVolume.milliBuckets(Fluids.LAVA, 10000));
		var full = machine.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!machine.workCycle() && full.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Full tank restores newly reserved fermentable and fuel");
		machine.getTankManager().getTank(1).setFluid(FluidVolume.EMPTY);
		machine.getEnergyManager().setEnergyStored(4200);
		for (int i = 0; i < 4; i++) h.assertTrue(machine.processWorkStep(), "Fermenter paid step " + i);
		h.assertTrue(machine.getItem(0).getCount() == 1 && machine.getItem(1).getCount() == 2 && machine.getTankManager().getTank(1).getFluidAmount() == FluidUnits.fromMilliBuckets(200), "One resource/fuel reserved for an active batch");
		TileFermenter restored = machine(h, "fermenter", 2);
		ValueIOUtil.readTag(machine.saveCustomOnly(h.getLevel().registryAccess()), h.getLevel().registryAccess(), restored::loadCustomOnly);
		restored.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.LAVA, 900));
		var wrongFluid = restored.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!restored.processWorkStep() && wrongFluid.equals(restored.saveCustomOnly(h.getLevel().registryAccess())), "Active fermenter batch cannot consume a replaced, incompatible fluid");
		restored.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 900));
		h.assertTrue(restored.processWorkStep() && restored.processWorkStep(), "Resume already-paid fermenter batch");
		h.assertTrue(restored.getItem(0).getCount() == 1 && restored.getItem(1).getCount() == 2 && restored.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(700)
			&& restored.getTankManager().getTank(1).getFluidAmount() == FluidUnits.fromMilliBuckets(600) && restored.getEnergyManager().getEnergyStored() == 0, "Active recipe and counters resume without consuming another item or energy charge");
		h.succeed();
	}

	private static CompoundTag reservedFermenterBatch(GameTestHelper h) {
		TileFermenter original = machine(h, "fermenter", 1);
		original.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
		original.setItem(1, new ItemStack(Items.COAL, 3));
		original.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 1000));
		original.getEnergyManager().setEnergyStored(4200);
		for (int i = 0; i < 4; i++) h.assertTrue(original.processWorkStep(), "Expected first fermentation cycle");
		return original.saveCustomOnly(h.getLevel().registryAccess());
	}

	private static CompoundTag legacyFermenterBatch(GameTestHelper h) {
		var legacy = reservedFermenterBatch(h);
		legacy.remove("WorkRecipeType");
		legacy.remove("ActiveRecipeKey");
		legacy.remove("ActiveRecipeSignature");
		return legacy;
	}

	@GameTest public void incompatibleFermenterAliasDoesNotPartiallyMigrateOnSave(GameTestHelper h) {
		var registries = h.getLevel().registryAccess();
		var legacy = legacyFermenterBatch(h);
		var oldId = legacy.getStringOr("ActiveRecipe", "");
		var incompatible = new FermenterRecipe(Identifier.parse(oldId), Ingredient.of(Items.AMETHYST_SHARD),
			400, 2.0f, Fluids.LAVA, FluidVolume.milliBuckets(Fluids.WATER, 100));
		var previous = RecipeManagers.getRecipeMap();
		CompoundTag paused;
		try {
			RecipeManagers.replace(RecipeMap.create(List.of(holder("pack_b:incompatible", incompatible))));
			TileFermenter restored = machine(h, "fermenter", 2);
			ValueIOUtil.readTag(legacy, registries, restored::loadCustomOnly);
			assertPaused(h, restored, "renamed fermenter with incompatible total time");
			paused = restored.saveCustomOnly(registries);
			h.assertTrue(oldId.equals(paused.getStringOr("WorkRecipe", "")) && oldId.equals(paused.getStringOr("ActiveRecipe", ""))
				&& !paused.contains("WorkRecipeType") && !paused.getBooleanOr("ActiveRecipeKey", false),
				"Saving an incompatible batch migrated one of the two legacy keys");
		} finally {
			RecipeManagers.replace(previous);
		}
		TileFermenter reopened = machine(h, "fermenter", 3);
		ValueIOUtil.readTag(paused, registries, reopened::loadCustomOnly);
		h.assertTrue(reopened.processWorkStep() && reopened.processWorkStep() && reopened.getWorkCounter() == 0
			&& reopened.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 600))
			&& reopened.getItem(0).getCount() == 1 && reopened.getItem(1).getCount() == 2,
			"Restoring the old pack after an intermediate save stranded the reserved batch");
		h.succeed();
	}

	@GameTest public void fermenterRequiresMatchingPaidAndReservedKeys(GameTestHelper h) {
		var registries = h.getLevel().registryAccess();
		var saved = reservedFermenterBatch(h);
		var activeId = Identifier.parse(saved.getStringOr("ActiveRecipe", ""));
		var previous = RecipeManagers.getRecipeMap();
		var active = previous.byKey(ResourceKey.create(Registries.RECIPE, activeId));
		var other = holder("pack_b:second_valid_fermenter", active.value());
		saved.putString("WorkRecipe", other.id().identifier().toString());
		try {
			RecipeManagers.replace(RecipeMap.create(List.of(active, other)));
			TileFermenter restored = machine(h, "fermenter", 2);
			ValueIOUtil.readTag(saved, registries, restored::loadCustomOnly);
			// There is enough energy to accidentally restart the already paid cycle.
			restored.getEnergyManager().setEnergyStored(4200);
			assertPaused(h, restored, "two valid but different typed keys for the same reserved batch");
			var paused = restored.saveCustomOnly(registries);
			h.assertTrue(other.id().identifier().toString().equals(paused.getStringOr("WorkRecipe", ""))
				&& activeId.toString().equals(paused.getStringOr("ActiveRecipe", "")), "Conflicting recipe keys were silently rewritten");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.succeed();
	}

	@GameTest public void legacyFermenterBatchPausesUntilItsOwnRecipeReturns(GameTestHelper h) {
		var registries = h.getLevel().registryAccess();
		var legacy = legacyFermenterBatch(h);
		var oldId = legacy.getStringOr("ActiveRecipe", "");
		h.assertTrue(oldId.equals("forestrylifecycletest:n3_fermenter") && legacy.getIntOr("FermentationTime", 0) == 200,
			"Expected an active batch with two cycles still due");
		var previous = RecipeManagers.getRecipeMap();
		var recipe = previous.byKey(ResourceKey.create(Registries.RECIPE, Identifier.parse(oldId))).value();
		var moved = holder("pack_a:fermenter/renamed", recipe);
		try {
			RecipeManagers.replace(RecipeMap.create(List.of(moved, holder("pack_b:fermenter/renamed", recipe))));
			TileFermenter restored = machine(h, "fermenter", 2);
			ValueIOUtil.readTag(legacy, registries, restored::loadCustomOnly);
			assertPaused(h, restored, "two recipes claim a reserved batch");
			RecipeManagers.replace(RecipeMap.EMPTY);
			assertPaused(h, restored, "active recipe removed");
			RecipeManagers.replace(RecipeMap.create(List.of(moved)));
			h.assertTrue(restored.processWorkStep(), "Returning recipe did not resume the reserved batch");
			var migrated = restored.saveCustomOnly(registries);
			String key = moved.id().identifier().toString();
			h.assertTrue(key.equals(migrated.getStringOr("ActiveRecipe", "")) && key.equals(migrated.getStringOr("WorkRecipe", ""))
				&& migrated.getBooleanOr("ActiveRecipeKey", false) && migrated.contains("ActiveRecipeSignature"),
				"ActiveRecipe and WorkRecipe did not migrate together");
			var changed = new FermenterRecipe(Identifier.parse(oldId), Ingredient.of(Items.AMETHYST_SHARD),
				300, 3.0f, Fluids.LAVA, FluidVolume.milliBuckets(Fluids.WATER, 100));
			RecipeManagers.replace(RecipeMap.create(List.of(holder(key, changed))));
			assertPaused(h, restored, "same key but different yield after the item was consumed");
			TileFermenter restarted = machine(h, "fermenter", 3);
			ValueIOUtil.readTag(migrated, registries, restarted::loadCustomOnly);
			assertPaused(h, restarted, "incompatible batch after saving and reopening");
			RecipeManagers.replace(RecipeMap.create(List.of(moved)));
			h.assertTrue(restarted.processWorkStep() && restarted.getWorkCounter() == 0
				&& restarted.getItem(0).getCount() == 1 && restarted.getItem(1).getCount() == 2
				&& restarted.getTankManager().getTank(0).getFluid().equals(FluidVolume.milliBuckets(Fluids.WATER, 700))
				&& restarted.getTankManager().getTank(1).getFluid().equals(FluidVolume.milliBuckets(Fluids.LAVA, 600))
				&& restarted.getEnergyManager().getEnergyStored() == 0
				&& !restarted.saveCustomOnly(registries).contains("ActiveRecipe"),
				"Reserved fermentation must finish once without consuming another item, fuel or energy");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.succeed();
	}

	@GameTest public void moistenerResumesLegacyProductionUnderItsOuterKey(GameTestHelper h) {
		var level = h.getLevel();
		var original = (TileMoistener) place(level, h.absolutePos(new BlockPos(1, 2, 1)), "moistener");
		original.setItem(6, new ItemStack(Items.WHEAT, 2));
		original.setItem(11, new ItemStack(Items.AMETHYST_SHARD, 3));
		original.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 100));
		original.processWorkStep(2);
		original.processWorkStep(2);
		var legacy = original.saveCustomOnly(level.registryAccess());
		legacy.remove("ActiveRecipeKey");
		var previous = RecipeManagers.getRecipeMap();
		var oldId = Identifier.parse(legacy.getStringOr("ActiveRecipe", ""));
		var moved = holder("pack_a:moistener/renamed", previous.byKey(ResourceKey.create(Registries.RECIPE, oldId)).value());
		try {
			RecipeManagers.replace(RecipeMap.EMPTY);
			var restored = (TileMoistener) place(level, h.absolutePos(new BlockPos(2, 2, 1)), "moistener");
			ValueIOUtil.readTag(legacy, level.registryAccess(), restored::loadCustomOnly);
			var paused = restored.saveCustomOnly(level.registryAccess());
			restored.processWorkStep(2);
			h.assertTrue(paused.equals(restored.saveCustomOnly(level.registryAccess())), "Missing moistener recipe spent water, fuel or progress");
			RecipeManagers.replace(RecipeMap.create(List.of(moved)));
			restored.processWorkStep(2);
			var migrated = restored.saveCustomOnly(level.registryAccess());
			h.assertTrue(migrated.getStringOr("ActiveRecipe", "").equals(moved.id().identifier().toString())
				&& migrated.getBooleanOr("ActiveRecipeKey", false) && migrated.getIntOr("ProductionTime", 0) == 4,
				"Moistener lost progress or failed to migrate the embedded id");
			var changed = new MoistenerRecipe(oldId, Ingredient.of(Items.AMETHYST_SHARD), new ItemStack(Items.EMERALD, 2), 8);
			RecipeManagers.replace(RecipeMap.create(List.of(new RecipeHolder<>(moved.id(), changed))));
			restored.processWorkStep(4);
			h.assertTrue(migrated.equals(restored.saveCustomOnly(level.registryAccess())), "Changed product took over a partial moistener batch");
			RecipeManagers.replace(RecipeMap.create(List.of(moved)));
			restored.processWorkStep(4);
			h.assertTrue(ItemStack.matches(restored.getItem(10), new ItemStack(Items.DIAMOND, 2)) && restored.getItem(11).getCount() == 2
				&& restored.getTankManager().getTank(0).getAmount() == FluidUnits.fromMilliBuckets(97),
				"Moistener failed to finish the migrated batch exactly once");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.succeed();
	}

	@GameTest public void squeezer(GameTestHelper h) {
		TileSqueezer machine = machine(h, "squeezer", 1);
		machine.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 3));
		h.assertTrue(machine.hasWork(), "Squeezer ready");
		abort(h, machine, () -> h.assertTrue(machine.workCycle(), "Squeezer nested conversion"));
		machine.setItem(9, new ItemStack(Items.COBBLESTONE, 64));
		var before = machine.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!machine.workCycle() && before.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Remnant rejection restores input, fluid and random state");
		machine.setItem(9, ItemStack.EMPTY);
		h.assertTrue(machine.workCycle() && machine.getItem(0).getCount() == 2 && machine.getItem(9).getCount() == 1 && machine.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(125), "Squeezer exact output");
		h.succeed();
	}

	@GameTest public void centrifuge(GameTestHelper h) {
		TileCentrifuge machine = machine(h, "centrifuge", 1);
		machine.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 3));
		h.assertTrue(machine.hasWork(), "Centrifuge ready");
		abort(h, machine, () -> h.assertTrue(machine.workCycle(), "Centrifuge nested conversion"));
		for (int i = 1; i < 10; i++) machine.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
		machine.setItem(1, ItemStack.EMPTY);
		var before = machine.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!machine.workCycle() && before.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Second product failure restores first insertion and input");
		machine.setItem(2, ItemStack.EMPTY);
		h.assertTrue(machine.workCycle() && machine.getItem(0).getCount() == 2 && machine.getItem(1).is(Items.DIAMOND) && machine.getItem(2).is(Items.EMERALD), "Both centrifuge products commit once");
		h.succeed();
	}

	@GameTest public void smelterShape(GameTestHelper h) {
		TileSmelter smelter = machine(h, "smelter", 1);
		TileFabricator fabricator = machine(h, "thermionic_fabricator", 2);
		for (Direction facing : Direction.Plane.HORIZONTAL) {
			var state = smelter.getBlockState().setValue(BlockBase.FACING, facing);
			var expected = facing.getAxis() == Direction.Axis.Z
				? Shapes.or(Block.box(0, 0, 0, 16, 16, 4), Block.box(2, 2, 4, 14, 14, 12), Block.box(0, 0, 12, 16, 16, 16))
				: Shapes.or(Block.box(0, 0, 0, 4, 16, 16), Block.box(4, 2, 2, 12, 14, 14), Block.box(12, 0, 0, 16, 16, 16));
			h.assertTrue(Shapes.equal(state.getShape(h.getLevel(), smelter.getBlockPos()), expected)
				&& Shapes.equal(state.getCollisionShape(h.getLevel(), smelter.getBlockPos()), expected), "Smelter outline and collision facing " + facing);
			var full = fabricator.getBlockState().setValue(BlockBase.FACING, facing);
			h.assertTrue(Shapes.equal(full.getShape(h.getLevel(), fabricator.getBlockPos()), Shapes.block()), "Fabricator stays full facing " + facing);
		}
		h.succeed();
	}

	private static Ingredient emptyAlloyTag() {
		var tag = TagKey.create(Registries.ITEM, Identifier.parse("forestrylifecycletest:empty_alloy"));
		var items = new MappedRegistry<>(Registries.ITEM, Lifecycle.stable());
		items.bindTags(Map.of(tag, List.of()));
		return Ingredient.of(items.freeze().getOrThrow(tag));
	}

	private static RecipeMap smelterOutput(Ingredient output, int count) {
		var id = Identifier.parse("forestrylifecycletest:n3_smelter");
		var recipe = new SmelterRecipe(id, List.of(new CountedIngredient(Ingredient.of(Items.AMETHYST_SHARD), 2)),
			new CountedIngredient(output, count), 2);
		return RecipeMap.create(List.of(new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, id), recipe)));
	}

	@GameTest public void smelterRejectsEmptyResultTag(GameTestHelper h) {
		TileSmelter machine = machine(h, "smelter", 1);
		machine.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
		machine.getEnergyManager().setEnergyStored(10000);
		h.assertTrue(machine.checkRecipe() && !machine.getCraftPreviewInventory().isEmpty(), "Expected a valid initial smelter preview");
		var previous = RecipeManagers.getRecipeMap();
		try {
			RecipeManagers.replace(smelterOutput(emptyAlloyTag(), 2));
			h.assertTrue(!machine.processWorkStep(), "A cached valid recipe must not start work after its output tag becomes empty");
			h.assertTrue(machine.getCraftPreviewInventory().isEmpty()
				&& machine.getErrorLogic().contains(ForestryError.NO_RECIPE), "Empty result tag must clear the old preview and report no recipe");
			h.assertTrue(!machine.hasWork() && !machine.processWorkStep(), "Empty result tag must prevent paid work");
			h.assertTrue(machine.getEnergyManager().getEnergyStored() == 10000 && machine.getWorkCounter() == 0
				&& machine.getItem(0).getCount() == 2 && machine.getItem(10).isEmpty(), "Empty result tag consumed energy or materials");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.assertTrue(machine.processWorkStep() && machine.processWorkStep() && machine.getItem(0).isEmpty()
			&& machine.getItem(10).is(Items.DIAMOND) && machine.getItem(10).getCount() == 2, "Valid smelting resumes after recipe reload");
		h.succeed();
	}

	@GameTest public void smelterReloadWhileWorking(GameTestHelper h) {
		TileSmelter machine = machine(h, "smelter", 1);
		machine.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
		machine.getEnergyManager().setEnergyStored(10000);
		var preview = machine.getCraftPreviewInventory();
		h.assertTrue(machine.processWorkStep() && machine.getWorkCounter() == 1
			&& ItemStack.matches(preview.getItem(0), new ItemStack(Items.DIAMOND, 2)), "First paid step should display the original alloy");
		var previous = RecipeManagers.getRecipeMap();
		try {
			var paid = machine.saveCustomOnly(h.getLevel().registryAccess());
			RecipeManagers.replace(smelterOutput(emptyAlloyTag(), 2));
			h.assertTrue(!machine.processWorkStep() && preview.isEmpty() && machine.getErrorLogic().contains(ForestryError.NO_RECIPE),
				"Empty tag must clear the preview when the work transaction rolls back");
			h.assertTrue(paid.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Empty tag changed paid progress or resources");

			machine.setItem(10, new ItemStack(Items.DIAMOND, 2));
			var blocked = machine.saveCustomOnly(h.getLevel().registryAccess());
			var expected = new ItemStack(Items.EMERALD, 3);
			RecipeManagers.replace(smelterOutput(Ingredient.of(Items.EMERALD), 3));
			h.assertTrue(!machine.processWorkStep() && ItemStack.matches(preview.getItem(0), expected)
				&& machine.getErrorLogic().contains(ForestryError.NO_SPACE_INVENTORY)
				&& !machine.getErrorLogic().contains(ForestryError.NO_RECIPE), "Old output must block the new alloy without hiding its preview");
			h.assertTrue(blocked.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Blocked alloy changed inventory, energy or progress");

			machine.setItem(10, ItemStack.EMPTY);
			abort(h, machine, () -> h.assertTrue(machine.processWorkStep() && ItemStack.matches(machine.getItem(10), expected),
				"The remaining step should complete inside the caller transaction"));
			h.assertTrue(machine.processWorkStep() && machine.getItem(0).isEmpty() && !machine.processWorkStep()
				&& ItemStack.matches(machine.getItem(10), expected), "Unblocking must produce exactly one batch of the new alloy");
		} finally {
			RecipeManagers.replace(previous);
		}
		h.succeed();
	}

	@GameTest public void smelterPreviewAfterCallerRollback(GameTestHelper h) {
		TileSmelter machine = machine(h, "smelter", 1);
		machine.getEnergyManager().setEnergyStored(10000);
		var before = machine.saveCustomOnly(h.getLevel().registryAccess());
		for (boolean commitOuter : List.of(false, true)) {
			try (var outer = Transaction.openOuter()) {
				try (var inputs = outer.openNested()) {
					h.assertTrue(machine.getTransferHandler().getSlot(0).insert(ItemVariant.of(Items.AMETHYST_SHARD), 2, inputs) == 2,
						"Caller should be able to supply the smelter inputs");
					h.assertTrue(machine.processWorkStep() && !machine.getCraftPreviewInventory().isEmpty(), "Expected preview for temporary inputs");
					if (!commitOuter) inputs.commit();
				}
				if (commitOuter) outer.commit();
			}
			h.assertTrue(machine.getCraftPreviewInventory().isEmpty() && before.equals(machine.saveCustomOnly(h.getLevel().registryAccess())),
				"Caller rollback left temporary inputs, paid progress or preview behind (outer committed: " + commitOuter + ")");
		}
		h.succeed();
	}

	@GameTest public void smelterProgressTracksPaidBronzeSteps(GameTestHelper h) {
		TileSmelter machine = machine(h, "smelter", 1);
		var bronze = new ItemStack(BuiltInRegistries.ITEM.getValue(F1RegistrationTests.id("bronze_ingot")), 4);
		machine.setItem(0, new ItemStack(Items.COPPER_INGOT, 3));
		machine.setItem(1, new ItemStack(BuiltInRegistries.ITEM.getValue(F1RegistrationTests.id("tin_ingot"))));
		h.assertTrue(machine.hasWork() && machine.getStepsPerWorkCycle() == 40, "Expected the bronze ingot recipe");
		h.assertTrue(!machine.processWorkStep() && machine.getProgressScaled(50) == 0, "Unpowered smelter advanced");
		machine.getEnergyManager().setEnergyStored(machine.getEnergyPerWorkCycle());
		for (int step = 0; step < 40; step++) {
			h.assertTrue(machine.getProgressScaled(50) == step * 50 / 40, "Incorrect arrow width at step " + step);
			h.assertTrue(ItemStack.matches(machine.getCraftPreviewInventory().getItem(0), bronze)
				&& machine.getItem(10).isEmpty(), "Preview or output changed early");
			h.assertTrue(machine.processWorkStep(), "Smelting stalled at step " + step);
		}
		h.assertTrue(machine.getProgressScaled(50) == 0 && machine.getEnergyManager().getEnergyStored() == 0
			&& machine.getItem(0).isEmpty() && machine.getItem(1).isEmpty() && ItemStack.matches(machine.getItem(10), bronze),
			"Completed smelt must reset progress and produce one batch");
		h.succeed();
	}

	@GameTest public void smelter(GameTestHelper h) {
		TileSmelter machine = machine(h, "smelter", 1);
		machine.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 4));
		machine.getEnergyManager().setEnergyStored(10000);
		machine.setItem(10, new ItemStack(Items.COBBLESTONE, 64));
		var before = machine.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!machine.processWorkStep() && before.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Full smelter preserves input and energy");
		machine.setItem(10, ItemStack.EMPTY);
		abort(h, machine, () -> { for (int i = 0; i < 8 && machine.getItem(10).isEmpty(); i++) machine.processWorkStep(); });
		for (int i = 0; i < 8 && machine.getItem(10).isEmpty(); i++) machine.processWorkStep();
		h.assertTrue(machine.getItem(0).getCount() == 2 && machine.getItem(10).getCount() == 2, "Smelter commits full sized ingredients/output");
		h.succeed();
	}

	@GameTest public void bottler(GameTestHelper h) {
		TileBottler machine = machine(h, "bottler", 1);
		machine.setItem(3, new ItemStack(Items.BUCKET));
		machine.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 2000));
		h.assertTrue(machine.hasWork(), "Real bucket filling recipe available");
		abort(h, machine, () -> h.assertTrue(machine.workCycle(), "Bottler nested conversion"));
		machine.setItem(5, new ItemStack(Items.COBBLESTONE, 64));
		var before = machine.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!machine.workCycle() && before.equals(machine.saveCustomOnly(h.getLevel().registryAccess())), "Bottler full output keeps bucket/fluid");
		machine.setItem(5, ItemStack.EMPTY);
		h.assertTrue(machine.workCycle() && machine.getItem(5).is(Items.WATER_BUCKET) && machine.getItem(3).isEmpty() && machine.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(1000), "Bucket fill commits once");
		h.succeed();
	}

	@GameTest public void fabricator(GameTestHelper h) {
		TileFabricator machine = machine(h, "thermionic_fabricator", 1);
		machine.getCraftingInventory().setItem(0, new ItemStack(Items.AMETHYST_SHARD));
		machine.getCraftingInventory().setItem(1, new ItemStack(Items.AMETHYST_SHARD));
		machine.setItem(3, new ItemStack(Items.AMETHYST_SHARD, 4));
		machine.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.LAVA, 200));
		abort(h, machine, () -> h.assertTrue(machine.workCycle(), "Fabricator heat and conversion are transactional"));
		machine.setItem(2, new ItemStack(Items.COBBLESTONE, 64));
		machine.workCycle();
		h.assertTrue(machine.getItem(3).getCount() == 4 && machine.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(200), "Blocked fabrication retains all crafting resources while retaining paid heat");
		machine.setItem(2, ItemStack.EMPTY);
		h.assertTrue(machine.workCycle() && machine.getItem(2).getCount() == 2 && machine.getItem(3).getCount() == 2 && machine.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(100), "Fabricator exact conversion");
		h.succeed();
	}
	@GameTest public void energyRollback(GameTestHelper h) {
		int[] notifications = {0};
		var energy = new ForestryEnergyStorage(1000, 10000, EnergyTransferMode.RECEIVE).onChange(() -> notifications[0]++);
		energy.setEnergyStored(1000);
		notifications[0] = 0;
		try (var outer = Transaction.openOuter()) {
			h.assertTrue(EnergyHelper.consumeEnergyToDoWork(energy, 4, 400), "Work step draws energy");
			h.assertTrue(energy.getEnergyStored() == 900, "Energy visible inside transaction");
		}
		h.assertTrue(energy.getEnergyStored() == 1000 && notifications[0] == 0, "Aborted work step restores energy without dirty callback");
		h.succeed();
	}

	@GameTest public void stillReadiness(GameTestHelper h) {
		var still = (TileStill) F2MachineTests.place(h.getLevel(), h.absolutePos(new BlockPos(1, 2, 1)), "still");
		still.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 36));
		var before = still.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(still.hasWork(), "Deterministic still recipe available");
		h.assertTrue(still.getTankManager().getTank(0).getFluidAmount() == FluidUnits.fromMilliBuckets(36) && still.getTankManager().getTank(1).isEmpty(), "Readiness does not reserve or consume resources");
		still.getTankManager().getTank(1).setFluid(FluidVolume.milliBuckets(Fluids.LAVA, 10000));
		before = still.saveCustomOnly(h.getLevel().registryAccess());
		h.assertTrue(!still.hasWork(), "Full output tank blocks work");
		h.assertTrue(before.equals(still.saveCustomOnly(h.getLevel().registryAccess())), "Full output keeps all inputs and energy");
		h.succeed();
	}

	@GameTest public void stillOuterRollback(GameTestHelper h) {
		var still = (TileStill) F2MachineTests.place(h.getLevel(), h.absolutePos(new BlockPos(1, 2, 1)), "still");
		still.getTankManager().getTank(0).setFluid(FluidVolume.milliBuckets(Fluids.WATER, 36));
		h.assertTrue(still.hasWork(), "Still ready");
		var before = still.saveCustomOnly(h.getLevel().registryAccess());
		try (var outer = Transaction.openOuter()) {
			h.assertTrue(still.workCycle(), "Still completes inside caller transaction");
		}
		h.assertTrue(before.equals(still.saveCustomOnly(h.getLevel().registryAccess())), "Caller rollback restores input, output and processing state");
		h.succeed();
	}
}
