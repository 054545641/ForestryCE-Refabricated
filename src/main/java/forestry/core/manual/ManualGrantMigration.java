package forestry.core.manual;

import com.mojang.serialization.Codec;
import forestry.api.ForestryConstants;
import forestry.core.content.tools.ForestersManualItem;
import net.fabricmc.fabric.api.attachment.v1.AttachmentRegistry;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.minecraft.advancements.AdvancementRewards;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.loot.LootTable;

/** Older Fabric builds completed the root advancement without shipping its reward table. */
public final class ManualGrantMigration {
    private static final AttachmentType<Boolean> CHECKED = AttachmentRegistry.create(
        ForestryConstants.forestry("manual_checked"), builder -> builder.persistent(Codec.BOOL).copyOnDeath());
    private static final ResourceKey<LootTable> GUIDE = ResourceKey.create(Registries.LOOT_TABLE, ForestryConstants.forestry("grant_guide"));

    private ManualGrantMigration() {}

    public static void initialize() {
        ServerPlayerEvents.JOIN.register(ManualGrantMigration::check);
    }

    static void check(ServerPlayer player) {
        if (player.hasAttached(CHECKED)) return;

        // JOIN runs after loading saved progress and before the first location trigger.
        // New players get the normal advancement reward, even if they later lose the book.
        var server = player.level().getServer();
        var root = server.getAdvancements().get(ForestryConstants.forestry("root"));
        if (root == null || !root.value().rewards().loot().contains(GUIDE)
            || server.reloadableRegistries().getLootTable(GUIDE) == LootTable.EMPTY) return;
        if (player.getAdvancements().getOrStartProgress(root).isDone()
            && !player.getInventory().hasAnyMatching(stack -> stack.getItem() instanceof ForestersManualItem)
            && !player.getEnderChestInventory().hasAnyMatching(stack -> stack.getItem() instanceof ForestersManualItem)) {
            AdvancementRewards.Builder.loot(GUIDE).build().grant(player);
        }
        player.setAttached(CHECKED, true);
    }
}
