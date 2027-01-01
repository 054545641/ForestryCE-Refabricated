package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.arboriculture.genetics.TreeLifeStage;
import forestry.core.platform.data.GeneticDataLoader;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.resource.v1.DataResourceStore;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.CreativeModeTabs;

import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3CreativeCompatClientTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try (var world = context.worldBuilder().create()) {
            var wire = world.getServer().computeOnServer(server ->
                ((DataResourceStore) server).getOrThrow(GeneticDataLoader.KEY).wire().deepCopy());
            context.runOnClient(client -> {
                require(SpeciesUtil.TREE_TYPE.get().getSpeciesCount() == 50, "Expected all built-in trees before the early creative scan");
                CreativeModeTabs.tryRebuildTabContents(client.level.enabledFeatures(), true, client.level.registryAccess());
                var previousParameters = CreativeModeTabs.CACHED_PARAMETERS;
                // other mods can scan tabs between connection cleanup and genetic synchronization
                GeneticDataLoader.clearClient();
                require(previousParameters.needsUpdate(client.level.enabledFeatures(), true, client.level.registryAccess()),
                    "Connection cleanup did not invalidate cached genetic entries");
                CreativeModeTabs.tryRebuildTabContents(client.level.enabledFeatures(), false, client.level.registryAccess());
                var earlyParameters = CreativeModeTabs.CACHED_PARAMETERS;
                var tab = BuiltInRegistries.CREATIVE_MODE_TAB.getValue(F1RegistrationTests.id("arboriculture"));
                for (var stage : TreeLifeStage.values()) {
                    require(tab.getDisplayItems().stream().noneMatch(stack -> stack.is(stage.getItemForm())),
                        "Early creative scan unexpectedly contained tree specimens");
                }
                GeneticDataLoader.apply(GeneticDataLoader.decode(wire, client.level.registryAccess()));
                require(earlyParameters.needsUpdate(client.level.enabledFeatures(), false, client.level.registryAccess()),
                    "Genetic synchronization did not invalidate the early creative scan");
                CreativeModeTabs.tryRebuildTabContents(client.level.enabledFeatures(), false, client.level.registryAccess());
                require(!CreativeModeTabs.CACHED_PARAMETERS.needsUpdate(client.level.enabledFeatures(), false, client.level.registryAccess()),
                    "Unchanged genetic data should reuse the creative cache");
                F3WorldTests.verifyGeneticVariants(tab.getDisplayItems(), SpeciesUtil.TREE_TYPE.get(), "early scan recovery");
                F3WorldTests.verifyGeneticVariants(CreativeModeTabs.searchTab().getDisplayItems(), SpeciesUtil.TREE_TYPE.get(), "early scan search recovery");
                F1ClientTest.verifyCreativeSpecies(client);
                F3WorldTests.verifyHoneyDropTabs();
                Forestry.LOGGER.info("FORESTRY_CREATIVE_EARLY_SCAN_RECOVERED trees={} modernfix={}",
                    SpeciesUtil.TREE_TYPE.get().getSpeciesCount(), FabricLoader.getInstance().isModLoaded("modernfix"));
            });
            if (FabricLoader.getInstance().isModLoaded("jei")) {
                context.waitFor(client -> F1JeiProbe.isReady());
                context.runOnClient(client -> F1JeiProbe.verifyGeneticRefreshFromEmptyRegistry());
                context.runOnClient(client -> F1JeiProbe.verifyGeneticIngredients());
            }
        }
        Forestry.LOGGER.info("FORESTRY_CREATIVE_COMPAT_CLIENT_TEST_PASSED");
    }
}
