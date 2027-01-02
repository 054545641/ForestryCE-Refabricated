package forestry.fabric.test;

import forestry.Forestry;
import forestry.core.manual.ManualAccess;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.gamerules.GameRules;

import java.util.concurrent.atomic.AtomicBoolean;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3ManualClientTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        boolean installed = FabricLoader.getInstance().isModLoaded("patchouli");
        require(ManualAccess.get().isAvailable() == installed, "Manual access does not match Patchouli availability");
        TestWorldSave save;
        var manual = BuiltInRegistries.ITEM.getValue(id("foresters_manual"));
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            save = world.getWorldSave();
            var server = world.getServer();
            server.runCommand("gamemode survival @a");
            world.getConnection().waitForChunksRender();
            context.waitFor(client -> client.player.getMainHandItem().is(manual) && client.gui.screen() == null);
            checkInventory(context, world, manual, 1);
            if (installed) openManual(context);
            else checkMissingPatchouli(context);
            checkInventory(context, world, manual, 1);

            var beforeDeath = context.computeOnClient(client -> client.player);
            server.runOnServer(mc -> {
                mc.overworld().getGameRules().set(GameRules.KEEP_INVENTORY, true, mc);
                mc.overworld().getGameRules().set(GameRules.IMMEDIATE_RESPAWN, true, mc);
            });
            server.runCommand("kill @p");
            context.waitFor(client -> client.player != null && client.player != beforeDeath && client.player.isAlive()
                && client.gui.screen() == null && client.player.getMainHandItem().is(manual));
            context.waitTicks(25);
            checkInventory(context, world, manual, 1);

            // Reopening an empty inventory must not make this player eligible for the legacy grant.
            server.runCommand("clear @p forestry:foresters_manual");
            context.waitFor(client -> client.player.getInventory().countItem(manual) == 0);
        }
        try (var world = save.open()) {
            world.getConnection().waitForChunksRender();
            context.waitTicks(25);
            checkInventory(context, world, manual, 0);
        }
        Forestry.LOGGER.info("FORESTRY_MANUAL_FIRST_JOIN_PASSED patchouli={}", installed);
    }

    private static void checkInventory(ClientGameTestContext context, TestSingleplayerContext world, Item manual, int expected) {
        world.getServer().runOnServer(mc -> {
            var player = mc.getPlayerList().getPlayers().getFirst();
            var root = mc.getAdvancements().get(id("root"));
            require(root != null && player.getAdvancements().getOrStartProgress(root).isDone(), "Missing Forestry root advancement");
            require(player.getInventory().countItem(manual) == expected, "Expected " + expected + " manuals on the server");
        });
        context.runOnClient(client -> require(client.player.getInventory().countItem(manual) == expected,
            "Expected " + expected + " manuals on the client"));
    }

    private static void checkMissingPatchouli(ClientGameTestContext context) {
        var seen = new AtomicBoolean();
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (overlay && message.getContents() instanceof TranslatableContents text
                && text.getKey().equals("item.forestry.foresters_manual.missing_patchouli")) seen.set(true);
        });
        context.getInput().pressKey(options -> options.keyUse);
        context.waitFor(client -> seen.get() && client.gui.screen() == null);
        context.takeScreenshot("forestry-f3-manual-missing-patchouli");
    }

    private static void openManual(ClientGameTestContext context) {
        context.getInput().pressKey(options -> options.keyUse);
        context.waitFor(client -> client.gui.screen() != null);
        context.runOnClient(client -> {
            var screen = client.gui.screen();
            require(screen.getClass().getName().equals("vazkii.patchouli.client.book.gui.GuiBookLanding"),
                "Expected Patchouli's landing page, got " + screen.getClass().getName());
            require(screen.getTitle().getString().equals(Component.translatable("item.forestry.foresters_manual").getString()),
                "Opened the wrong book: " + screen.getTitle().getString());
            // Even an empty or errored book has an index button. Require a real category as well.
            long buttons = screen.children().stream().filter(widget -> widget.getClass().getSimpleName().equals("GuiButtonCategory")).count();
            require(buttons > 1, "The Forester's Manual has no categories");
        });
        context.waitTicks(5);
        context.takeScreenshot("forestry-f3-foresters-manual");
        context.setScreen(() -> null);
        Forestry.LOGGER.info("FORESTRY_F3_PATCHOULI_MANUAL_PASSED");
    }
}
