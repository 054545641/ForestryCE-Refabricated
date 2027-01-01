package forestry.core.content.backpacks.gui;

import forestry.core.content.backpacks.BrokenTag;
import forestry.core.platform.gui.ContainerItemInventory;
import forestry.core.platform.gui.slots.SlotFilteredInventory;
import forestry.core.content.backpacks.features.BackpackMenuTypes;
import forestry.core.content.backpacks.inventory.BackpackInventory;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

public class ContainerBackpack extends ContainerItemInventory<BackpackInventory> {
	public enum Size {
		DEFAULT(3, 5, 44, 19),
		T2(5, 9, 8, 8);

		final int rows;
		final int columns;
		final int startX;
		final int startY;

		Size(int rows, int columns, int startX, int startY) {
			this.rows = rows;
			this.columns = columns;
			this.startX = startX;
			this.startY = startY;
		}

		public int getSize() {
			return this.rows * this.columns;
		}
	}

	private final Size size;
	private final BrokenTag.Summary brokenTags;

	public static ContainerBackpack fromNetwork(int windowID, Inventory inv, RegistryFriendlyByteBuf buffer) {
		ItemStack parent = forestry.core.content.backpacks.items.BackpackItem.readParentIdentity(inv.player, buffer);
        Size size = buffer.readEnum(Size.class);
		return new ContainerBackpack(windowID, inv.player, size, parent, BrokenTag.Summary.read(buffer));
	}

	public ContainerBackpack(int windowID, Player player, Size size, ItemStack parent) {
		this(windowID, player, size, parent, BrokenTag.Summary.EMPTY);
	}

	private ContainerBackpack(int windowID, Player player, Size size, ItemStack parent, BrokenTag.Summary brokenTags) {
		super(windowID, new BackpackInventory(player, size.getSize(), parent), player.getInventory(), 8, 11 + size.startY + size.rows * 18, BackpackMenuTypes.BACKPACK.menuType());
		this.size = size;
		this.brokenTags = brokenTags;
		// Inventory
		for (int j = 0; j < size.rows; j++) {
			for (int k = 0; k < size.columns; k++) {
				int slot = k + j * size.columns;
				addSlot(new SlotFilteredInventory(this.inventory, slot, size.startX + k * 18, size.startY + j * 18));
			}
		}
	}

	public Size getSize() {
		return this.size;
	}

	public BrokenTag.Summary getBrokenTags() {
		return this.brokenTags;
	}
}
