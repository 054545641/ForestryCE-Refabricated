package forestry.fabric.test;
import com.mojang.authlib.GameProfile;
import forestry.core.content.backpacks.*;
import forestry.core.content.backpacks.features.BackpackItems;
import forestry.core.content.backpacks.inventory.BackpackInventory;
import forestry.core.content.backpacks.items.BackpackItem;
import forestry.core.features.CoreDataComponents;
import forestry.core.features.CoreUtilityItems;
import forestry.core.platform.item.WithScreenItem;
import forestry.core.platform.network.MenuOpeningData;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.api.transfer.v1.transaction.Transaction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.*;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.*;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class F2BackpackTests {
    @GameTest public void backpackTagDiagnostics(GameTestHelper test) throws IOException {
        var server = test.getLevel().getServer();
        for (var definition : List.of(BackpackDefinitions.MINER, BackpackDefinitions.DIGGER, BackpackDefinitions.BUILDER,
                BackpackDefinitions.FORESTER, BackpackDefinitions.BREWER, BackpackDefinitions.ADVENTURER, BackpackDefinitions.HUNTER)) {
            var issues = ((BackpackFilter) definition.getFilter()).getBrokenTags(server.getResourceManager());
            test.assertTrue(issues.total() == 0, "Built-in backpack reported errors: " + issues);
        }
        var filter = new BackpackFilter(TagKey.create(Registries.ITEM, Identifier.parse("test:allow")),
            TagKey.create(Registries.ITEM, Identifier.parse("test:reject")));
        test.assertTrue(!filter.test(new ItemStack(Items.DIAMOND)), "Missing allow tag must not accept items");
        var root = Files.createTempDirectory(server.getWorldPath(LevelResource.ROOT), "backpack-tags-");
        try {
            var low = Files.createDirectories(root.resolve("low/data/test/tags/item"));
            var high = Files.createDirectories(root.resolve("high/data/test/tags/item"));
            Files.writeString(low.resolve("allow.json"), "{\"values\":[\"test:overridden\"]}");
            Files.writeString(high.resolve("allow.json"), "{\"replace\":true,\"values\":[\"#test:child\"]}");
            Files.writeString(high.resolve("child.json"), "{\"values\":[\"test:bad_item\",\"#test:missing\"]}");
            try (var manager = packs(root)) {
                var issues = filter.getBrokenTags(manager);
                test.assertTrue(issues.total() == 3 && issues == filter.getBrokenTags(manager), "Unexpected diagnostics or uncached read: " + issues);
                test.assertTrue(issues.shown().containsAll(List.of(
                    new BrokenTag("test:child", BrokenTag.Reason.MISSING_ENTRY, "test:bad_item", "high"),
                    new BrokenTag("test:child", BrokenTag.Reason.MISSING_ENTRY, "#test:missing", "high"),
                    new BrokenTag("test:reject", BrokenTag.Reason.UNDEFINED, "", ""))), "Incorrect pack source or missing nested entry: " + issues);
            }
            Files.writeString(high.resolve("reject.json"), "{\"values\":[]}");
            Files.writeString(high.resolve("child.json"), "{bad");
            try (var manager = packs(root)) {
                var issues = filter.getBrokenTags(manager);
                test.assertTrue(issues.shown().equals(List.of(new BrokenTag("test:child", BrokenTag.Reason.UNREADABLE, "", "high"))),
                    "Malformed child did not report its pack: " + issues);
            }
            Files.writeString(high.resolve("child.json"), "{\"values\":[\"#test:allow\"]}");
            try (var manager = packs(root)) {
                test.assertTrue(filter.getBrokenTags(manager).total() == 1, "Cyclic tag references must terminate with a diagnostic");
            }
            Files.writeString(high.resolve("child.json"), """
                {"values":["minecraft:diamond",{"id":"test:absent","required":false},{"id":"#test:missing","required":false}]}
                """);
            try (var manager = packs(root)) {
                test.assertTrue(filter.getBrokenTags(manager).total() == 0, "Optional entries or replaced resources caused false diagnostics");
            }
        } finally {
            try (var paths = Files.walk(root)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
        test.succeed();
    }

    private static MultiPackResourceManager packs(Path root) {
        return new MultiPackResourceManager(PackType.SERVER_DATA, List.of(pack(root, "low"), pack(root, "high")));
    }

    private static PathPackResources pack(Path root, String id) {
        return new PathPackResources(new PackLocationInfo(id, Component.literal(id), PackSource.WORLD, Optional.empty()), root.resolve(id));
    }

    @GameTest public void backpackDiagnosticsFitOpeningData(GameTestHelper test) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            BrokenTag.Summary.EMPTY.write(buffer);
            test.assertTrue(!buffer.isReadable() && BrokenTag.Summary.read(buffer).total() == 0, "Healthy and legacy menus must have no extra payload");
            var text = "测".repeat(1024);
            var issue = new BrokenTag(text, BrokenTag.Reason.MISSING_ENTRY, text, text);
            var summary = new BrokenTag.Summary(List.of(issue, issue, issue), 1000);
            summary.write(buffer);
            test.assertTrue(buffer.readableBytes() + 10 <= MenuOpeningData.MAX_BYTES, "Tag diagnostics overflowed the opening data limit");
            var copy = BrokenTag.Summary.read(buffer);
            test.assertTrue(copy.shown().size() == 3 && copy.total() == 1000 && copy.shown().getFirst().pack().endsWith("…")
                && !buffer.isReadable(), "Invalid bounded diagnostics round trip");
        } finally {
            buffer.release();
        }
        test.succeed();
    }

    @GameTest public void handheldMenusProtectOnlyTheirOpenItem(GameTestHelper test) {
        checkHandheldSwaps(test, CoreUtilityItems.PORTABLE_ANALYZER.stack());
        checkHandheldSwaps(test, CoreUtilityItems.SOLDERING_IRON.stack());
        checkHandheldSwaps(test, BackpackItems.MINER_BACKPACK.stack());
        checkHandheldSwaps(test, BackpackItems.APIARIST_BACKPACK.stack());
        test.succeed();
    }

    static void checkHandheldSwaps(GameTestHelper test, ItemStack item) {
        var player = FakePlayer.get(test.getLevel(), new GameProfile(UUID.randomUUID(), "F2HandSwap"));
        int hotbar = player.getInventory().getSelectedSlot();
        var uid = CoreDataComponents.ITEM_INVENTORY_UID.get();
        var spare = item.copy();
        spare.set(uid, 2);
        var apples = new ItemStack(Items.APPLE, 64);
        for (var hand : InteractionHand.values()) {
            boolean main = hand == InteractionHand.MAIN_HAND;
            var other = main ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            var parent = item.copy();
            parent.set(uid, 1);
            player.setItemInHand(hand, parent);
            player.setItemInHand(other, apples.copy());
            var menu = ((WithScreenItem) parent.getItem()).getContainer(3, player, parent);
            var context = item + " in " + hand;
            test.assertTrue(menu != null && menu.stillValid(player), "Failed to open " + context);
            player.containerMenu = menu;
            try {
                var slot = menu.getSlot(0);
                int locked = main ? hotbar : Inventory.SLOT_OFFHAND;
                int free = main ? Inventory.SLOT_OFFHAND : hotbar;
                test.assertTrue(slot.getItem().isEmpty(), "Expected empty inventory slot for " + context);
                menu.clicked(0, locked, ContainerInput.SWAP, player);
                test.assertTrue(slot.getItem().isEmpty() && player.getItemInHand(hand) == parent && menu.stillValid(player),
                    "Swapped open item into empty slot for " + context);
                menu.clicked(0, free, ContainerInput.SWAP, player);
                test.assertTrue(player.getItemInHand(other).isEmpty() && ItemStack.matches(slot.getItem(), apples),
                    "Blocked unrelated swap for " + context);
                menu.clicked(0, locked, ContainerInput.SWAP, player);
                test.assertTrue(player.getItemInHand(hand) == parent && ItemStack.matches(slot.getItem(), apples)
                    && menu.stillValid(player), "Swapped open item into occupied slot for " + context);
                player.setItemInHand(other, spare.copy());
                menu.clicked(0, free, ContainerInput.SWAP, player);
                test.assertTrue(ItemStack.matches(slot.getItem(), spare) && ItemStack.matches(player.getItemInHand(other), apples)
                    && menu.stillValid(player), "Blocked a different inventory of the same type for " + context);
                menu.clicked(0, free, ContainerInput.SWAP, player);
                test.assertTrue(ItemStack.matches(slot.getItem(), apples) && ItemStack.matches(player.getItemInHand(other), spare)
                    && menu.stillValid(player), "Failed to restore same-type stack for " + context);
            } finally {
                player.closeContainer();
                player.getInventory().clearContent();
            }
        }
    }

    @GameTest public void nestedStowAndResupplyRestoreSourceAndDestination(GameTestHelper h) {
        var player = net.fabricmc.fabric.api.entity.FakePlayer.get(h.getLevel(), new com.mojang.authlib.GameProfile(java.util.UUID.fromString("1ae6b7cd-d55d-4fc7-bf42-336b28a408ed"), "F2BagAbort"));
        player.getInventory().clearContent();
        var pack = BackpackItems.MINER_BACKPACK.stack(); player.getInventory().setItem(0, pack);
        var diamonds = new ItemStack(Items.DIAMOND, 10);
        try (var tx = Transaction.openOuter()) { BackpackItem.tryStowing(player, pack, diamonds); h.assertTrue(diamonds.isEmpty(), "Nested stow did not execute"); }
        h.assertTrue(diamonds.getCount() == 10 && new BackpackInventory(player, 15, pack).isEmpty(), "Aborted stow lost its external source stack");
        BackpackItem.tryStowing(player, pack, diamonds);
        BackpackMode.RESUPPLY.write(pack, CoreDataComponents.BACKPACK_MODE.get());
        player.getInventory().setItem(1, new ItemStack(Items.DIAMOND, 63));
        try (var tx = Transaction.openOuter()) { BackpackResupplyHandler.resupply(player); }
        h.assertTrue(player.getInventory().getItem(1).getCount() == 63 && new BackpackInventory(player, 15, pack).getItem(0).getCount() == 10, "Aborted resupply lost or duplicated items");
        h.succeed();
    }
    @GameTest public void realPickupPreservesDelayAndOwnership(GameTestHelper h) {
        var player = net.fabricmc.fabric.api.entity.FakePlayer.get(h.getLevel(), new com.mojang.authlib.GameProfile(java.util.UUID.fromString("2ae6b7cd-d55d-4fc7-bf42-336b28a408ed"), "F2BagPickup"));
        player.getInventory().clearContent();
        var pack = BackpackItems.MINER_BACKPACK.stack(); player.getInventory().setItem(0, pack);
        var pos = h.absolutePos(new BlockPos(2, 2, 2));
        var item = new net.minecraft.world.entity.item.ItemEntity(h.getLevel(), pos.getX(), pos.getY(), pos.getZ(), new ItemStack(Items.DIAMOND, 5));
        h.getLevel().addFreshEntity(item);
        item.setDefaultPickUpDelay(); item.playerTouch(player);
        h.assertTrue(item.getItem().getCount() == 5 && new BackpackInventory(player, 15, pack).isEmpty(), "Backpack bypassed pickup delay");
        item.setNoPickUpDelay(); item.setTarget(java.util.UUID.randomUUID()); item.playerTouch(player);
        h.assertTrue(item.getItem().getCount() == 5 && new BackpackInventory(player, 15, pack).isEmpty(), "Backpack bypassed item ownership");
        item.setTarget(player.getUUID()); item.playerTouch(player);
        h.assertTrue(item.isRemoved() && new BackpackInventory(player, 15, pack).getItem(0).getCount() == 5, "Native item pickup did not stow into the backpack exactly once");
        h.succeed();
    }
    @GameTest public void backpacks(GameTestHelper h) {
        var player = net.fabricmc.fabric.api.entity.FakePlayer.get(h.getLevel(), new com.mojang.authlib.GameProfile(java.util.UUID.fromString("0ae6b7cd-d55d-4fc7-bf42-336b28a408ed"), "F2Backpacks"));
        player.getInventory().clearContent();
        var pack = BackpackItems.MINER_BACKPACK.stack();
        player.getInventory().setItem(0, pack);
        var diamonds = new ItemStack(Items.DIAMOND, 17);
        BackpackItem.tryStowing(player, pack, diamonds);
        h.assertTrue(diamonds.isEmpty(), "Miner backpack stows accepted resources");
        var apples = new ItemStack(Items.APPLE, 3);
        BackpackItem.tryStowing(player, pack, apples);
        h.assertTrue(apples.getCount() == 3, "Miner backpack rejects food");
        BackpackMode.LOCKED.write(pack, CoreDataComponents.BACKPACK_MODE.get());
        var more = new ItemStack(Items.DIAMOND, 2);
        BackpackItem.tryStowing(player, pack, more);
        h.assertTrue(more.getCount() == 2, "Locked backpack rejects pickup");
        BackpackMode.RESUPPLY.write(pack, CoreDataComponents.BACKPACK_MODE.get());
        player.getInventory().setItem(1, new ItemStack(Items.DIAMOND, 63));
        BackpackResupplyHandler.resupply(player);
        h.assertTrue(player.getInventory().getItem(1).getCount() == 64, "Resupply tops up existing stack");
        var inventory = new BackpackInventory(player, 15, pack);
        h.assertTrue(inventory.getItem(0).getCount() == 16, "Resupply consumes exactly one stored item");
        var chestPos = h.absolutePos(new BlockPos(3, 2, 3));
        h.getLevel().setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
        var chest = (net.minecraft.world.level.block.entity.ChestBlockEntity) h.getLevel().getBlockEntity(chestPos);
        player.setItemInHand(net.minecraft.world.InteractionHand.MAIN_HAND, pack);
        player.setShiftKeyDown(true);
        var context = new net.minecraft.world.item.context.UseOnContext(player, net.minecraft.world.InteractionHand.MAIN_HAND,
            new net.minecraft.world.phys.BlockHitResult(net.minecraft.world.phys.Vec3.atCenterOf(chestPos), Direction.UP, chestPos, false));
        ((BackpackItem) pack.getItem()).useBeforeBlock(pack, context);
        h.assertTrue(chest.getItem(0).is(Items.DIAMOND) && chest.getItem(0).getCount() == 16, "Sneak-use deposits backpack contents into a real chest");
        h.assertTrue(new BackpackInventory(player, 15, pack).isEmpty(), "Chest transfer persisted the empty backpack");
        chest.setItem(1, new ItemStack(Items.APPLE, 3));
        BackpackMode.RECEIVE.write(pack, CoreDataComponents.BACKPACK_MODE.get());
        ((BackpackItem) pack.getItem()).useBeforeBlock(pack, context);
        h.assertTrue(chest.getItem(0).isEmpty() && chest.getItem(1).getCount() == 3
            && new BackpackInventory(player, 15, pack).getItem(0).getCount() == 16, "Receive mode retrieves accepted items and leaves rejected food");
        player.setShiftKeyDown(false);
        player.getInventory().clearContent();
        h.succeed();
    }

}
