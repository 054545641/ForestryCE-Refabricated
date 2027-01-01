package forestry.fabric.multiplayer;

import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import forestry.core.content.analyzer.PortableAnalyzerMenu;
import forestry.core.features.CoreDataComponents;
import forestry.core.features.CoreUtilityItems;
import forestry.core.platform.util.SpeciesUtil;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

import java.util.function.IntFunction;

import static forestry.core.platform.inventory.PortableAnalyzerInventory.*;
import static forestry.fabric.multiplayer.MultiplayerProbe.*;

final class AnalyzerChecks {
	static final String SYNC_MARKER = "forestry_multiplayer_probe:analyzers_in_sync";

	static InteractionHand hand(String role) {
		return role.equals("A") ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
	}

	static Identifier species(String role) {
		return role.equals("A") ? ForestryBeeSpecies.AUSTERE : ForestryBeeSpecies.HERMITIC;
	}

	static void equip(String role, ServerPlayer player) {
		var inventory = player.getInventory();
		inventory.clearContent();
		var analyzer = role.equals("A") ? CoreUtilityItems.PORTABLE_ANALYZER : CoreUtilityItems.CREATIVE_PORTABLE_ANALYZER;
		player.setItemInHand(hand(role), analyzer.stack());
		inventory.setItem(9, SpeciesUtil.getBeeSpecies(species(role)).createStack(BeeLifeStage.PRINCESS));
		if (role.equals("A")) inventory.setItem(10, new ItemStack(item("honey_drop"), 2));
		player.inventoryMenu.broadcastChanges();
	}

	static boolean held(String role, Player player) {
		var analyzer = role.equals("A") ? CoreUtilityItems.PORTABLE_ANALYZER : CoreUtilityItems.CREATIVE_PORTABLE_ANALYZER;
		var stack = player.getItemInHand(hand(role));
		return stack.is(analyzer.item()) && stack.getCount() == 1;
	}

	static boolean specimen(String role, ItemStack stack, boolean analyzed) {
		return stack.getCount() == 1 && IIndividualHandlerItem.filter(stack, (bee, stage) ->
			stage == BeeLifeStage.PRINCESS && bee.isAnalyzed() == analyzed && bee.getSpecies().id().equals(species(role)));
	}

	private static boolean contents(String role, IntFunction<ItemStack> slot) {
		if (!exact(slot.apply(SLOT_ENERGY), item("honey_drop"), role.equals("A") ? 1 : 0)) return false;
		for (int i = SLOT_SPECIMEN; i <= SLOT_ANALYZE_5; i++) {
			if (i == SLOT_ANALYZE_3 ? !specimen(role, slot.apply(i), true) : !slot.apply(i).isEmpty()) return false;
		}
		return true;
	}

	static boolean matches(String role, Player player) {
		if (!(player.containerMenu instanceof PortableAnalyzerMenu menu) || !menu.getCarried().isEmpty()) return false;
		var inventory = menu.getItemInventory();
		return inventory.isCreative() == role.equals("B") && menu.getForestrySlot(SLOT_ENERGY).isActive() == role.equals("A")
			&& inventory.getErrors().isEmpty() && contents(role, inventory::getItem) && saved(role, player);
	}

	// Inspect the actual parent component. Reconstructing an inventory here could repair missing charges.
	static boolean saved(String role, Player player) {
		if (!held(role, player) || !player.getInventory().getItem(9).isEmpty() || !player.getInventory().getItem(10).isEmpty()) return false;
		var analyzer = player.getItemInHand(hand(role));
		if (analyzer.getOrDefault(CoreDataComponents.ALYZER_CHARGES.get(), 0) != (role.equals("A") ? 1 : 0)) return false;
		var contents = analyzer.get(DataComponents.CONTAINER);
		if (contents == null) return false;
		var slots = NonNullList.withSize(SLOT_ANALYZE_5 + 1, ItemStack.EMPTY);
		contents.copyInto(slots);
		return contents(role, slots::get);
	}
}
