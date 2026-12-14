package forestry.fabric.test;

import forestry.api.core.climate.IClimateControlled;
import forestry.api.core.fluids.FluidVolume;
import forestry.apiculture.alveary.multiblock.AlvearyHygroregulatorBlockEntity;
import forestry.apiculture.recipes.HygroregulatorRecipe;
import forestry.core.platform.data.LogicalData;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.util.ValueIOUtil;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.level.material.Fluids;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class R6HygroregulatorTests {
	private static final class Climate implements IClimateControlled {
		int humidity;
		int temperature;
		@Override public void addHumidityChange(byte steps) { humidity += steps; }
		@Override public void addTemperatureChange(byte steps) { temperature += steps; }

		void expect(int humidity, int temperature) {
			require(this.humidity == humidity && this.temperature == temperature,
				"Unexpected climate delta " + this.humidity + " / " + this.temperature);
		}
	}

	private static RecipeHolder<?> recipe(String path, int amount, int duration, int humidity, int temperature) {
		var key = Identifier.fromNamespaceAndPath("forestrylifecycletest", path);
		return new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, key),
			new HygroregulatorRecipe(key, water(amount), duration, (byte) humidity, (byte) temperature));
	}

	private static FluidVolume water(int amount) {
		return FluidVolume.milliBuckets(Fluids.WATER, amount);
	}

	private static AlvearyHygroregulatorBlockEntity place(GameTestHelper test, int x) {
		return (AlvearyHygroregulatorBlockEntity) F2MachineTests.place(test.getLevel(),
			test.absolutePos(new BlockPos(x, 2, 1)), "alveary_hygroregulator");
	}

	private static AlvearyHygroregulatorBlockEntity restore(GameTestHelper test, int x, CompoundTag saved) {
		var tile = place(test, x);
		ValueIOUtil.readTag(saved, test.getLevel().registryAccess(), tile::loadCustomOnly);
		return tile;
	}

	private static CompoundTag save(AlvearyHygroregulatorBlockEntity tile) {
		return tile.saveCustomOnly(tile.getLevel().registryAccess());
	}

	private static void checkPaid(AlvearyHygroregulatorBlockEntity tile, int remaining) {
		var saved = save(tile);
		require(saved.getIntOr("TransferTime", -1) == remaining && tile.getTankManager().getTank(0).getFluid().equals(water(5)),
			"Paid duration changed or the next batch was charged early");
		if (remaining > 0) {
			require(saved.getByteOr("CurrentHumiditySteps", (byte) 0) == -2
				&& saved.getByteOr("CurrentTemperatureSteps", (byte) 0) == 3, "Lost the paid climate change");
		} else {
			require(!saved.contains("CurrentLiquid") && !saved.contains("CurrentHumiditySteps")
				&& !saved.contains("CurrentTemperatureSteps"), "Finished effect was retained");
		}
	}

	@GameTest
	public void paidClimateSurvivesReplacementRemovalAndChunkUnload(GameTestHelper test) {
		var previous = RecipeManagers.getRecipeMap();
		try {
			RecipeManagers.replace(RecipeMap.create(List.of(recipe("original", 5, 4, -2, 3))));
			var tile = place(test, 1);
			tile.getTankManager().getTank(0).setFluid(water(10));
			var climate = new Climate();
			tile.changeClimate(1, climate);
			checkPaid(tile, 3);
			climate.expect(-2, 3);

			var changed = recipe("original", 5, 1, 5, -1);
			RecipeManagers.replace(RecipeMap.create(List.of(changed)));
			var restored = restore(test, 2, save(tile));
			restored.changeClimate(2, climate);
			checkPaid(restored, 2);
			climate.expect(-4, 6);

			RecipeManagers.replace(RecipeMap.EMPTY);
			restored.onChunkUnloaded();
			var unloaded = save(restored);
			var resumed = restore(test, 3, unloaded);
			try (var outer = Transaction.openOuter()) {
				resumed.changeClimate(3, climate);
				resumed.changeClimate(4, climate);
				checkPaid(resumed, 0);
			}
			require(unloaded.equals(save(resumed)), "Rollback did not restore the paid batch");
			climate.expect(-4, 6);
			resumed.changeClimate(3, climate);
			checkPaid(resumed, 1);
			climate.expect(-6, 9);

			var alternate = recipe("alternate", 5, 1, 1, 1);
			RecipeManagers.replace(RecipeMap.create(List.of(alternate, changed)));
			var last = restore(test, 4, save(resumed));
			last.changeClimate(4, climate);
			checkPaid(last, 0);
			climate.expect(-8, 12);
			RecipeManagers.replace(RecipeMap.create(List.of(changed)));
			last.changeClimate(5, climate);
			climate.expect(-3, 11);
			require(last.getTankManager().getTank(0).isEmpty(), "Next batch did not use the replacement recipe");
		} finally {
			RecipeManagers.replace(previous);
		}
		test.succeed();
	}

	private static CompoundTag legacy(GameTestHelper test) {
		var tile = place(test, 1);
		tile.getTankManager().getTank(0).setFluid(water(5));
		var saved = save(tile);
		var liquid = new CompoundTag();
		liquid.putString("id", "minecraft:water");
		liquid.putInt("amount", 5);
		saved.put("CurrentLiquid", liquid);
		saved.putInt("TransferTime", 2);
		return saved;
	}

	@GameTest
	public void legacyClimatePinsExactWithdrawalBeforeFirstTick(GameTestHelper test) {
		var previous = RecipeManagers.getRecipeMap();
		try {
			var old = legacy(test);
			RecipeManagers.replace(RecipeMap.create(List.of(recipe("smaller", 1, 3, 1, 1),
				recipe("too_short", 5, 2, -1, -1), recipe("original", 5, 0, -2, 3))));
			var live = restore(test, 2, old);
			checkPaid(live, 2);
			var migrated = save(live);
			RecipeManagers.replace(RecipeMap.create(List.of(recipe("original", 5, 20, 4, -5))));
			var restarted = restore(test, 3, migrated);
			for (var tile : List.of(live, restarted)) {
				var climate = new Climate();
				tile.changeClimate(1, climate);
				tile.changeClimate(2, climate);
				checkPaid(tile, 0);
				climate.expect(-4, 6);
			}
		} finally {
			RecipeManagers.replace(previous);
		}
		test.succeed();
	}

	@GameTest
	public void unassembledLegacyClimateRecoversOnSaveWithoutSpendingATick(GameTestHelper test) {
		var previous = RecipeManagers.getRecipeMap();
		try {
			var old = legacy(test);
			var original = recipe("original", 5, 4, -2, 3);
			var alternate = recipe("alternate", 5, 4, 7, -8);
			RecipeManagers.replace(RecipeMap.EMPTY);
			var missing = restore(test, 2, old);
			RecipeManagers.replace(RecipeMap.create(List.of(original, alternate)));
			var ambiguous = restore(test, 3, old);
			for (var tile : List.of(missing, ambiguous)) {
				var unresolved = save(tile);
				require(!unresolved.contains("CurrentHumiditySteps") && !unresolved.contains("CurrentTemperatureSteps")
					&& unresolved.getIntOr("TransferTime", 0) == 2, "A conflicting effect was chosen");
			}
			// Multiple recipes agree on the exact paid effect. Neither tile has a working controller.
			RecipeManagers.replace(RecipeMap.create(List.of(original, recipe("same_effect", 5, 8, -2, 3))));
			var first = save(missing);
			var second = save(ambiguous);
			RecipeManagers.replace(RecipeMap.create(List.of(alternate)));
			for (var tile : List.of(missing, ambiguous, restore(test, 4, first), restore(test, 5, second))) {
				checkPaid(tile, 2);
				var climate = new Climate();
				tile.changeClimate(1, climate);
				climate.expect(-2, 3);
				checkPaid(tile, 1);
			}
		} finally {
			RecipeManagers.replace(previous);
		}
		test.succeed();
	}

	@GameTest
	public void savedDropletBatchesKeepTheirRemainingEffectThroughReplacement(GameTestHelper test) throws Exception {
		// Machine fields from three pre-R6 block entities, with the original NBT number types.
		CompoundTag snapshot;
		try (var input = Objects.requireNonNull(getClass().getResourceAsStream("/n9-old-hygroregulators.snbt"))) {
			snapshot = TagParser.parseCompoundFully(new String(input.readAllBytes(), StandardCharsets.UTF_8));
		}
		var previous = RecipeManagers.getRecipeMap();
		try {
			var tiles = snapshot.getListOrEmpty("tiles");
			require(tiles.size() == 3, "Missing pre-R6 hygroregulator records");
			for (var entry : tiles) {
				RecipeManagers.replace(RecipeMap.EMPTY);
				var live = restore(test, 1, (CompoundTag) entry);
				var paid = live.getTankManager().getTank(0).getFluid();
				require(!paid.isEmpty() && !save(live).contains("CurrentHumiditySteps"), "Unexpected legacy climate state");
				var id = Identifier.parse("forestrylifecycletest:n9");
				var key = ResourceKey.create(Registries.RECIPE, id);
				var original = new HygroregulatorRecipe(id, paid, 4, (byte) -2, (byte) 3);
				RecipeManagers.replace(RecipeMap.create(List.of(new RecipeHolder<>(key, original))));
				var migrated = save(live);
				require(migrated.getIntOr("TransferTime", 0) == 3 && migrated.getByteOr("CurrentHumiditySteps", (byte) 0) == -2
					&& migrated.getByteOr("CurrentTemperatureSteps", (byte) 0) == 3, "Save did not pin the outstanding effect");
				var changed = new HygroregulatorRecipe(id, paid, 4, (byte) 7, (byte) -8);
				RecipeManagers.replace(RecipeMap.create(List.of(new RecipeHolder<>(key, changed))));
				for (var tile : List.of(live, restore(test, 2, migrated))) {
					var climate = new Climate();
					for (int tick = 1; tick <= 3; tick++) tile.changeClimate(tick, climate);
					climate.expect(-6, 9);
					require(tile.getTankManager().getTank(0).getFluid().equals(paid) && save(tile).getIntOr("TransferTime", -1) == 0,
						"Old effect consumed the following batch");
					tile.changeClimate(4, climate);
					climate.expect(1, 1);
					require(tile.getTankManager().getTank(0).isEmpty(), "Replacement did not charge the next batch");
				}
			}
		} finally {
			RecipeManagers.replace(previous);
		}
		test.succeed();
	}

	@GameTest
	public void legacyClimateSaveRecoveryIsServerOnlyAndReversible(GameTestHelper test) {
		var previous = RecipeManagers.getRecipeMap();
		try {
			var old = legacy(test);
			RecipeManagers.replace(RecipeMap.EMPTY);
			var tile = restore(test, 2, old);
			var unresolved = save(tile);
			var unique = RecipeMap.create(List.of(recipe("original", 5, 4, -2, 3)));
			LogicalData.prepare(false, () -> {
				RecipeManagers.replace(unique);
				require(unresolved.equals(save(tile)), "Client-side serialization inferred a server effect");
			});
			RecipeManagers.replace(unique);
			try (var outer = Transaction.openOuter()) {
				try (var inner = Transaction.openNested(outer)) {
					checkPaid(tile, 2);
					inner.commit();
				}
			}
			// Remove the recipe before inspecting the rollback, or another save would simply infer it again.
			RecipeManagers.replace(RecipeMap.EMPTY);
			require(unresolved.equals(save(tile)), "Rolled-back save pinned the effect in memory");
			RecipeManagers.replace(unique);
			try (var outer = Transaction.openOuter()) {
				checkPaid(tile, 2);
				outer.commit();
			}
			RecipeManagers.replace(RecipeMap.EMPTY);
			checkPaid(tile, 2);
		} finally {
			RecipeManagers.replace(previous);
		}
		test.succeed();
	}

	@GameTest
	public void ambiguousLegacyClimateWaitsWithoutSpendingTicksOrLiquid(GameTestHelper test) {
		var previous = RecipeManagers.getRecipeMap();
		try {
			var old = legacy(test);
			var original = recipe("original", 5, 3, -2, 3);
			var alternate = recipe("alternate", 5, 4, 1, -1);
			RecipeManagers.replace(RecipeMap.create(List.of(alternate, original)));
			var live = restore(test, 2, old);
			var paused = save(live);
			var climate = new Climate();
			live.changeClimate(1, climate);
			require(paused.equals(save(live)) && !paused.contains("CurrentHumiditySteps")
				&& paused.contains("CurrentLiquid") && paused.getIntOr("TransferTime", 0) == 2,
				"Conflicting recipes took over a legacy batch");
			RecipeManagers.replace(RecipeMap.EMPTY);
			var restarted = restore(test, 3, paused);
			restarted.changeClimate(2, climate);
			require(paused.equals(save(restarted)), "Missing recipe discarded the old batch");
			climate.expect(0, 0);
			RecipeManagers.replace(RecipeMap.create(List.of(original)));
			restarted.changeClimate(3, climate);
			checkPaid(restarted, 1);
			RecipeManagers.replace(RecipeMap.EMPTY);
			restarted.changeClimate(4, climate);
			checkPaid(restarted, 0);
			climate.expect(-4, 6);
		} finally {
			RecipeManagers.replace(previous);
		}
		test.succeed();
	}
}
