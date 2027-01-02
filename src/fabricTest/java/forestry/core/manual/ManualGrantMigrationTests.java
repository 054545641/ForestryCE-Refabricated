package forestry.core.manual;

import forestry.api.ForestryConstants;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;

public final class ManualGrantMigrationTests {
    @GameTest
    public void existingManualPreventsLegacyGrant(GameTestHelper test) {
        var manual = BuiltInRegistries.ITEM.getValue(ForestryConstants.forestry("foresters_manual"));
        var root = test.getLevel().getServer().getAdvancements().get(ForestryConstants.forestry("root"));
        if (root == null) throw new AssertionError("Missing Forestry root advancement");
        for (boolean inEnderChest : new boolean[]{false, true}) {
            var player = (ServerPlayer) test.makeMockServerPlayer(GameType.SURVIVAL);
            // Seed a pre-fix completion without running the corrected reward.
            var progress = player.getAdvancements().getOrStartProgress(root);
            progress.grantProgress("used_forestry");
            if (!progress.isDone()) throw new AssertionError("Legacy root fixture was not completed");
            var storage = inEnderChest ? player.getEnderChestInventory() : player.getInventory();
            storage.setItem(0, manual.getDefaultInstance());
            ManualGrantMigration.check(player);
            if (player.getInventory().countItem(manual) + player.getEnderChestInventory().countItem(manual) != 1) {
                throw new AssertionError("Duplicated a manual already in " + (inEnderChest ? "ender chest" : "inventory"));
            }
            storage.removeItemNoUpdate(0);
            ManualGrantMigration.check(player);
            if (player.getInventory().countItem(manual) != 0) throw new AssertionError("Replaced a discarded manual");
        }
        test.succeed();
    }
}
