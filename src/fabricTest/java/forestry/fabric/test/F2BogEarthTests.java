package forestry.fabric.test;

import com.mojang.authlib.GameProfile;
import forestry.api.core.fluids.FluidUnits;
import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.machines.inventory.InventoryCarpenter;
import forestry.core.content.machines.inventory.InventoryMoistener;
import forestry.core.content.machines.tiles.TileCarpenter;
import forestry.core.content.machines.tiles.TileMoistener;
import forestry.core.content.soil.BlockBogEarth;
import forestry.core.features.CoreDataComponents;
import forestry.core.features.CoreTerrain;
import forestry.core.features.FluidsItems;
import forestry.core.platform.item.FluidContainerType;
import forestry.core.platform.util.RecipeUtils;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.util.RandomSource;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;

import java.util.List;
import java.util.UUID;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

public final class F2BogEarthTests {
	@GameTest
	public void moistureUsesWaterInPlantsAndRespectsTheTwoBlockLimit(GameTestHelper test) {
		var level = test.getLevel();
		var pos = test.absolutePos(new BlockPos(3, 3, 3));
		var near = pos.offset(-2, 0, 2);
		var far = pos.offset(0, 0, 3);
		var drySlab = Blocks.OAK_SLAB.defaultBlockState();
		level.setBlock(near.below(), Blocks.DIRT.defaultBlockState(), 2);
		level.setBlock(far, Blocks.WATER.defaultBlockState(), 2);
		// Complete each case in a single server tick, before the distant water can spread.
		for (var source : List.of(Blocks.AIR.defaultBlockState(), drySlab, Blocks.LAVA.defaultBlockState(),
			Blocks.WATER.defaultBlockState(), drySlab.setValue(BlockStateProperties.WATERLOGGED, true),
			Blocks.SEAGRASS.defaultBlockState(), Blocks.KELP.defaultBlockState())) {
			level.setBlock(near, source, 2);
			level.setBlock(pos, CoreTerrain.BOG_EARTH.defaultState(), 2);
			boolean wet = source.is(Blocks.WATER) || source.is(Blocks.SEAGRASS) || source.is(Blocks.KELP)
				|| source.is(Blocks.OAK_SLAB) && source.getValue(BlockStateProperties.WATERLOGGED);
			var random = RandomSource.create(42);
			int advances = 0;
			for (int tick = 0; tick < 1024 && advances < 3; tick++) {
				var before = level.getBlockState(pos);
				require(before.isRandomlyTicking(), "Bog Earth must receive random ticks");
				before.randomTick(level, pos, random);
				var after = level.getBlockState(pos);
				if (after == before) continue;
				advances++;
				require(wet && (advances == 3 ? after.is(CoreTerrain.PEAT.block())
					: after.is(CoreTerrain.BOG_EARTH.block()) && after.getValue(BlockBogEarth.MATURITY) == advances),
					"Unexpected maturation near " + source + " at step " + advances);
			}
			require(advances == (wet ? 3 : 0), "Wrong maturation near " + source + ", steps=" + advances);
		}
		test.succeed();
	}

	@GameTest
	public void craftingConsumesContainersAndReturnsOnlyBuckets(GameTestHelper test) {
		var level = test.getLevel();
		var pos = test.absolutePos(new BlockPos(2, 2, 2));
		level.setBlockAndUpdate(pos, Blocks.CRAFTING_TABLE.defaultBlockState());
		var player = FakePlayer.get(level, new GameProfile(UUID.randomUUID(), "BogEarthTest"));
		var menu = new CraftingMenu(1, player.getInventory(), ContainerLevelAccess.create(level, pos));
		player.containerMenu = menu;
		try {
			for (Item material : List.of(Items.SAND, Items.MUD)) {
				craft(menu, player, material, new ItemStack(Items.WATER_BUCKET), material == Items.MUD ? 9 : 6);
				for (var type : FluidContainerType.values()) {
					var container = FluidsItems.CONTAINERS.get(type).stack();
					container.set(CoreDataComponents.FLUID_CONTENT.get(), FluidVolume.milliBuckets(Fluids.WATER, 1000));
					craft(menu, player, material, container, material == Items.MUD ? 12 : 8);
				}
			}
		} finally {
			player.containerMenu = player.inventoryMenu;
		}
		test.succeed();
	}

	private static void craft(CraftingMenu menu, FakePlayer player, Item material, ItemStack container, int count) {
		var grid = menu.getInputGridSlots();
		String source = material + " with " + container;
		for (int i = 0; i < 9; i++) {
			if (i != 4) grid.get(i).set(new ItemStack(i % 2 == 0 ? Items.DIRT : material));
		}
		boolean bucket = container.is(Items.WATER_BUCKET);
		var center = grid.get(4);
		center.set(new ItemStack(bucket ? Items.BUCKET : container.getItem()));
		require(!menu.getResultSlot().hasItem(), "Accepted an empty container for " + source);
		if (!bucket) {
			var partial = container.copy();
			partial.set(CoreDataComponents.FLUID_CONTENT.get(), FluidVolume.milliBuckets(Fluids.WATER, 999));
			center.set(partial);
			require(!menu.getResultSlot().hasItem(), "Accepted too little water for " + source);
			var milk = container.copy();
			milk.set(CoreDataComponents.FLUID_CONTENT.get(), FluidVolume.milliBuckets(forestry.core.platform.fluids.MilkFluid.fluid(), 1000));
			center.set(milk);
			require(!menu.getResultSlot().hasItem(), "Accepted milk instead of water for " + source);
		}
		center.set(container);
		menu.clicked(CraftingMenu.RESULT_SLOT, 0, ContainerInput.PICKUP, player);
		require(ItemStack.matches(menu.getCarried(), new ItemStack(CoreTerrain.BOG_EARTH.item(), count)), "Wrong yield for " + source);
		for (int i = 0; i < grid.size(); i++) {
			var remaining = i == 4 && bucket ? new ItemStack(Items.BUCKET) : ItemStack.EMPTY;
			require(ItemStack.matches(grid.get(i).getItem(), remaining), "Wrong remainder in slot " + i + " for " + source);
		}
		require(player.getInventory().isEmpty(), "Unexpected item returned to player for " + source);
		menu.setCarried(ItemStack.EMPTY);
		center.set(ItemStack.EMPTY);
	}

	@GameTest
	public void carpenterUsesOneBucketForEachBogEarthRecipe(GameTestHelper test) {
		TileCarpenter carpenter = F2MachineTests.machine(test, "carpenter", 1);
		var mulch = BuiltInRegistries.ITEM.getValue(id("mulch"));
		var tank = carpenter.getTankManager().getTank(0);
		int first = InventoryCarpenter.SLOT_INVENTORY_1;
		for (Item material : List.of(Items.SAND, Items.MUD)) {
			var expected = new ItemStack(CoreTerrain.BOG_EARTH.item(), material == Items.MUD ? 16 : 12);
			for (int i = 0; i < 9; i++) {
				carpenter.getCraftingInventory().setItem(i, new ItemStack(i == 4 ? mulch : i % 2 == 0 ? Items.DIRT : material));
			}
			carpenter.setItem(first, new ItemStack(Items.DIRT, 4));
			carpenter.setItem(first + 1, new ItemStack(material, 4));
			carpenter.setItem(first + 2, new ItemStack(mulch));
			carpenter.getEnergyManager().setEnergyStored(10000);
			tank.setFluid(FluidVolume.milliBuckets(Fluids.WATER, 999));
			require(!carpenter.processWorkStep() && carpenter.getEnergyManager().getEnergyStored() == 10000
				&& tank.getAmount() == FluidUnits.fromMilliBuckets(999), "Insufficient water charged for " + material);
			tank.setFluid(FluidVolume.milliBuckets(Fluids.WATER, 1000));
			require(carpenter.hasWork() && carpenter.getStepsPerWorkCycle() == 5
				&& ItemStack.matches(carpenter.getCraftPreviewInventory().getItem(0), expected), "Wrong carpenter preview for " + material);
			for (int step = 0; step < 5; step++) require(carpenter.processWorkStep(), "Carpenter stalled on " + material);
			require(ItemStack.matches(carpenter.getItem(InventoryCarpenter.SLOT_PRODUCT), expected)
				&& tank.getAmount() == 0 && carpenter.getItem(first).isEmpty() && carpenter.getItem(first + 1).isEmpty()
				&& carpenter.getItem(first + 2).isEmpty(), "Incorrect carpenter inputs or yield for " + material);
			carpenter.setItem(InventoryCarpenter.SLOT_PRODUCT, ItemStack.EMPTY);
		}
		test.succeed();
	}

	@GameTest
	public void moistenerConvertsOneDirtAfterThousandWorkUnits(GameTestHelper test) {
		var moistener = (TileMoistener) F2MachineTests.place(test.getLevel(), test.absolutePos(new BlockPos(2, 2, 2)), "moistener");
		var dirt = new ItemStack(Items.DIRT, 2);
		var recipe = RecipeUtils.getMoistenerRecipeHolder(RecipeUtils.getRecipeMap(), dirt);
		require(recipe != null && recipe.id().identifier().equals(id("moistener/mud")) && recipe.value().getTimePerItem() == 1000,
			"Missing or incorrect dirt moistening recipe");
		moistener.setItem(InventoryMoistener.SLOT_RESOURCE, dirt);
		moistener.setItem(InventoryMoistener.SLOT_STASH_1, new ItemStack(Items.WHEAT));
		var tank = moistener.getTankManager().getTank(0);
		tank.setFluid(FluidVolume.milliBuckets(Fluids.WATER, 249));
		// At speed four each productive step spends 1 mB. Fuel rotation takes extra steps.
		for (int i = 0; i < 260; i++) moistener.processWorkStep(4);
		require(tank.getAmount() == 0 && moistener.getItem(InventoryMoistener.SLOT_PRODUCT).isEmpty()
			&& moistener.getItem(InventoryMoistener.SLOT_RESOURCE).getCount() == 2, "Moistener completed before the last work step");
		tank.setFluid(FluidVolume.milliBuckets(Fluids.WATER, 1));
		moistener.processWorkStep(4);
		require(tank.getAmount() == 0 && ItemStack.matches(moistener.getItem(InventoryMoistener.SLOT_PRODUCT), new ItemStack(Items.MUD))
			&& ItemStack.matches(moistener.getItem(InventoryMoistener.SLOT_RESOURCE), new ItemStack(Items.DIRT)), "Moistener did not convert exactly one dirt");
		test.succeed();
	}
}
