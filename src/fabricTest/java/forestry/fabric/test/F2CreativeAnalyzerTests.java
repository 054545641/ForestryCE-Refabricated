package forestry.fabric.test;

import com.mojang.authlib.GameProfile;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.core.ForestryError;
import forestry.api.core.genetics.IIndividual;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import forestry.api.core.machines.ICarpenterRecipe;
import forestry.core.content.analyzer.PortableAnalyzerMenu;
import forestry.core.features.CoreDataComponents;
import forestry.core.platform.inventory.PortableAnalyzerInventory;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.component.ItemContainerContents;

import java.util.List;
import java.util.UUID;

import static forestry.core.features.CoreUtilityItems.CREATIVE_PORTABLE_ANALYZER;
import static forestry.core.features.CoreUtilityItems.PORTABLE_ANALYZER;
import static forestry.core.platform.inventory.PortableAnalyzerInventory.*;
import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

public final class F2CreativeAnalyzerTests {
	@GameTest
	public void creativeAnalyzerRegistrationAndHandProtection(GameTestHelper test) {
		var level = test.getLevel();
		var stack = CREATIVE_PORTABLE_ANALYZER.stack();
		require(stack.getMaxStackSize() == 1 && stack.get(DataComponents.RARITY) == Rarity.EPIC, "Creative analyzer item properties");
		var tab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(id("forestry"));
		tab.buildContents(new CreativeModeTab.ItemDisplayParameters(level.enabledFeatures(), true, level.registryAccess()));
		var analyzers = tab.getDisplayItems().stream().filter(s -> s.is(PORTABLE_ANALYZER.item()) || s.is(CREATIVE_PORTABLE_ANALYZER.item())).toList();
		require(analyzers.size() == 2 && analyzers.getFirst().is(PORTABLE_ANALYZER.item()) && analyzers.getLast().is(CREATIVE_PORTABLE_ANALYZER.item()),
			"Both analyzer variants must appear in the Forestry tab");
		var results = level.getServer().getRecipeManager().getRecipes().stream()
			.filter(holder -> holder.value() instanceof ICarpenterRecipe)
			.map(holder -> ((ICarpenterRecipe) holder.value()).getResultItem(level.registryAccess())).toList();
		require(results.stream().anyMatch(result -> result.is(PORTABLE_ANALYZER.item()))
			&& results.stream().noneMatch(result -> result.is(CREATIVE_PORTABLE_ANALYZER.item())), "Only the ordinary analyzer is craftable");
		F2BackpackTests.checkHandheldSwaps(test, stack);
		test.succeed();
	}

	@GameTest
	public void ordinaryAnalyzerRetainsExistingInventoryAndChargesOnce(GameTestHelper test) {
		var player = FakePlayer.get(test.getLevel(), new GameProfile(UUID.randomUUID(), "F2Analyzer"));
		// Existing analyzers store honey first, then the input and the five page slots.
		var ordinary = PORTABLE_ANALYZER.stack();
		ordinary.set(CoreDataComponents.ITEM_INVENTORY_UID.get(), 243);
		ordinary.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(honey(2))));
		ordinary.set(CoreDataComponents.ALYZER_CHARGES.get(), 2);
		var parent = reload(test, ordinary);
		player.setItemInHand(InteractionHand.MAIN_HAND, parent);
		var inventory = new PortableAnalyzerInventory(player, parent);
		require(!inventory.isCreative() && inventory.getItem(SLOT_ENERGY).getCount() == 2, "Lost saved honey");
		require(!inventory.canSlotAccept(SLOT_ANALYZE_1, drone()), "Ordinary analyzer bypassed the specimen slot");
		inventory.setItem(SLOT_SPECIMEN, drone());
		checkAnalyzed(inventory, SLOT_ANALYZE_1);
		var analyzed = inventory.removeItem(SLOT_ANALYZE_1, 1);
		inventory.setItem(SLOT_SPECIMEN, analyzed);
		require(inventory.getItem(SLOT_ENERGY).getCount() == 1 && parent.get(CoreDataComponents.ALYZER_CHARGES.get()) == 1,
			"Ordinary analyzer should charge once per new specimen");
		parent = reload(test, parent);
		player.setItemInHand(InteractionHand.MAIN_HAND, parent);
		inventory = new PortableAnalyzerInventory(player, parent);
		require(parent.get(CoreDataComponents.ITEM_INVENTORY_UID.get()) == 243 && inventory.getItem(SLOT_ENERGY).getCount() == 1,
			"Charge or identity lost after reload");
		checkAnalyzed(inventory, SLOT_ANALYZE_1);
		inventory.removeItem(SLOT_ANALYZE_1, 1);
		inventory.removeItem(SLOT_ENERGY, 1);
		inventory.setItem(SLOT_SPECIMEN, drone());
		require(inventory.getErrors().contains(ForestryError.NO_HONEY) && inventory.getItem(SLOT_ANALYZE_1).isEmpty()
			&& IIndividualHandlerItem.filter(inventory.getItem(SLOT_SPECIMEN), bee -> !bee.isAnalyzed()), "Unpaid specimen was analyzed");
		inventory.setItem(SLOT_ENERGY, honey(1));
		checkAnalyzed(inventory, SLOT_ANALYZE_1);
		require(inventory.getItem(SLOT_ENERGY).isEmpty() && parent.getOrDefault(CoreDataComponents.ALYZER_CHARGES.get(), 0) == 0,
			"Adding honey after the specimen must use one charge");
		test.succeed();
	}

	@GameTest
	public void creativeAnalyzerAcceptsUnanalyzedSpecimensOnEveryPage(GameTestHelper test) {
		var player = FakePlayer.get(test.getLevel(), new GameProfile(UUID.randomUUID(), "F2FreeAnalyzer"));
		var parent = CREATIVE_PORTABLE_ANALYZER.stack();
		player.setItemInHand(InteractionHand.OFF_HAND, parent);
		var inventory = new PortableAnalyzerInventory(player, parent);
		var menu = new PortableAnalyzerMenu(3, inventory, player);
		var energy = menu.getForestrySlot(SLOT_ENERGY);
		require(inventory.isCreative() && !energy.isActive() && !energy.mayPlace(honey(1)), "Creative honey slot is accessible");
		for (int slot = SLOT_SPECIMEN; slot <= SLOT_ANALYZE_5; slot++) {
			var sample = slot == SLOT_ANALYZE_5 ? new ItemStack(Items.OAK_SAPLING) : drone();
			require(menu.getForestrySlot(slot).mayPlace(sample), "Creative slot rejected specimen " + slot);
			menu.getForestrySlot(slot).set(sample);
			int page = Math.max(slot, SLOT_ANALYZE_1);
			checkAnalyzed(inventory, page);
			require(inventory.getErrors().isEmpty() && !inventory.canSlotAccept(SLOT_SPECIMEN, drone()),
				"Creative analyzer requires honey or accepts multiple specimens");
			if (slot != SLOT_ANALYZE_5) inventory.removeItem(page, 1);
		}
		var restored = reload(test, parent);
		player.setItemInHand(InteractionHand.OFF_HAND, restored);
		var reopened = new PortableAnalyzerInventory(player, restored);
		checkAnalyzed(reopened, SLOT_ANALYZE_5);
		require(reopened.isCreative() && reopened.getItem(SLOT_ENERGY).isEmpty() && reopened.getItem(SLOT_ANALYZE_1).isEmpty(),
			"Creative sapling conversion moved pages or created fuel");
		test.succeed();
	}

	private static ItemStack drone() {
		return SpeciesUtil.BEE_TYPE.get().getDefaultSpecies().createStack(BeeLifeStage.DRONE);
	}

	private static ItemStack honey(int count) {
		return new ItemStack(BuiltInRegistries.ITEM.getValue(id("honey_drop")), count);
	}

	private static void checkAnalyzed(PortableAnalyzerInventory inventory, int page) {
		var stack = inventory.getItem(page);
		require(inventory.getItem(SLOT_SPECIMEN).isEmpty() && stack.getCount() == 1
			&& IIndividualHandlerItem.filter(stack, IIndividual::isAnalyzed), "Missing analyzed specimen on slot " + page);
	}

	private static ItemStack reload(GameTestHelper test, ItemStack stack) {
		var ops = test.getLevel().registryAccess().createSerializationContext(NbtOps.INSTANCE);
		return ItemStack.CODEC.parse(ops, ItemStack.CODEC.encodeStart(ops, stack).getOrThrow()).getOrThrow();
	}
}
