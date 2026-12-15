package forestry.fabric.test;

import forestry.Forestry;
import forestry.core.manual.ManualAccess;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3ManualClientTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        boolean installed = FabricLoader.getInstance().isModLoaded("patchouli");
        require(ManualAccess.get().isAvailable() == installed, "Manual access does not match Patchouli availability");
        if (!installed) return;

        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            world.getServer().runCommand("item replace entity @p weapon.mainhand with forestry:foresters_manual");
            world.getConnection().waitForChunksRender();
            var manual = BuiltInRegistries.ITEM.getValue(id("foresters_manual"));
            context.waitFor(client -> client.player.getMainHandItem().is(manual) && client.gui.screen() == null);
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
        }
        Forestry.LOGGER.info("FORESTRY_F3_PATCHOULI_MANUAL_PASSED");
    }
}
