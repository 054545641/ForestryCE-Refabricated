package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.ForestryDataMaps;
import forestry.api.arboriculture.ForestryTreeSpecies;
import forestry.api.core.genetics.alleles.TreeChromosomes;
import forestry.api.core.machines.ISmelterRecipe;
import forestry.core.content.machines.gui.ContainerSmelter;
import forestry.core.content.machines.inventory.InventorySmelter;
import forestry.core.content.machines.tiles.TileSmelter;
import forestry.core.platform.config.ForestryConfig;
import forestry.core.platform.data.ForestryDataMapRuntime;
import forestry.core.platform.data.GeneticDataLoader;
import forestry.core.platform.network.packets.PacketPlatformSnapshot;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.*;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.fabricmc.fabric.api.resource.v1.DataResourceStore;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.Blocks;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F2LifecycleClientTest implements FabricClientGameTest {
    private static final Identifier APPLE = Identifier.parse("minecraft:apple");
    private static final Identifier SMELTER_RECIPE = Identifier.parse("forestrylifecycletest:p2_smelter");
    private static final String ALLOY_TAG = "data/forestrylifecycletest/tags/item/p2_alloys.json";
    private static final String FLOWER_PATH = "data/forestrylifecycletest/flower_type/r2_flower.json";
    private static final String MUTATION_PATH = "data/forestrylifecycletest/recipe/bee_mutation/common_1.json";
    // Add matching alternatives only while the tag-backed products are unavailable.
    private static final Map<String, String> ALTERNATIVES = Map.of(
        "n11_exact", """
            {"type":"forestry:smelter","processing_steps":2,"ingredients":[{"ingredient":"minecraft:reinforced_deepslate","count":1}],
             "result":{"count":3,"ingredient":{"fabric:type":"forestry:exact_components",
               "stack":{"id":"minecraft:diamond","components":{"minecraft:custom_name":"Component alloy"}}}}}
            """,
        "n11_fabric", """
            {"type":"forestry:smelter","processing_steps":2,"ingredients":[{"ingredient":"minecraft:dragon_egg","count":1}],
             "result":{"count":3,"ingredient":{"fabric:type":"fabric:components","base":"minecraft:diamond",
               "components":{"minecraft:custom_name":"Component alloy"}}}}
            """,
        "zz_n10_alloy", """
            {"type":"forestry:smelter","processing_steps":2,"ingredients":[{"ingredient":"minecraft:amethyst_block","count":2}],
             "result":{"ingredient":"minecraft:emerald","count":3}}
            """,
        "zz_n10_press", """
            {"type":"forestry:squeezer","processing_steps":2,"ingredients":["minecraft:nautilus_shell"],
             "fluid_product":{"stack":{"id":"forestry:biomass","amount":125}},"remnants_chance":0}
            """,
        "zz_n10_ferment", """
            {"type":"forestry:fermenter","ingredient":"minecraft:heart_of_the_sea","fermentation_value":250,
             "result_amount_multiplier":1.2,"fluid_ingredient":{"ingredient":{"fluid":"minecraft:water"},"amount":250},
             "result_fluid":"forestry:biomass"}
            """);
    private final AtomicInteger stoppingSpecies = new AtomicInteger();
    private final AtomicInteger stoppingTrees = new AtomicInteger();
    @Override public void runTest(ClientGameTestContext context) {
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            stoppingSpecies.set(SpeciesUtil.BEE_TYPE.get().getSpeciesCount());
            stoppingTrees.set(SpeciesUtil.TREE_TYPE.get().getSpeciesCount());
        });
        TestWorldSave serverA;
        try (var world = context.worldBuilder().create()) {
            serverA = world.getWorldSave();
            context.runOnClient(F1ClientTest::verifyCreativeSpecies);
            var originalOakGenome = context.computeOnClient(client -> SpeciesUtil.getTreeSpecies(ForestryTreeSpecies.OAK).getDefaultGenome().getAllelePairs());
            writeConfig(serverA, 11);
            loadConfig(world);
            writePack(serverA, 11);
            reload(context, world, true);
            assertJoined(context, world, 11);
            verifyFailedMutationReload(context, world);
            removeTestSpecies(serverA);
            emptyAlloyTag(serverA);
            reload(context, world, true);
            assertSmelterRecipe(context, world, ItemStack.EMPTY);
            assertMutations(context, world, 0);
            context.runOnClient(client -> {
                require(SpeciesUtil.BEE_TYPE.get().getSpeciesCount() == 69, "Removed datapack species remains registered");
                require(SpeciesUtil.getTreeSpecies(ForestryTreeSpecies.OAK).getDefaultGenome().getAllelePairs().equals(originalOakGenome),
                    "Removed datapack tree genome override remains registered");
                F1ClientTest.verifyCreativeSpecies(client);
                if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("jei")) F1JeiProbe.verifyGeneticIngredients();
            });
            writePack(serverA, 11);
            reload(context, world, true);
            assertJoined(context, world, 11);
            long revision = context.computeOnClient(client -> ForestryDataMapRuntime.clientSnapshot().revision());
            var previous = world.getServer().computeOnServer(ForestryDataMapRuntime::snapshot);
            writePack(serverA, -1);
            emptyAlloyTag(serverA);
            reload(context, world, false);
            require(world.getServer().computeOnServer(ForestryDataMapRuntime::snapshot) == previous, "Failed reload published staged DataMaps");
            context.runOnClient(client -> require(ForestryDataMapRuntime.clientSnapshot().revision() == revision, "Failed reload sent client data"));
            assertSmelterRecipe(context, world, new ItemStack(Items.IRON_INGOT, 4));
            assertMutations(context, world, 11);
            writePack(serverA, 11);
            reload(context, world, true);
            // Observe the recovery on both sides before closing the integrated server.
            context.waitFor(client -> ForestryDataMapRuntime.clientSnapshot().revision() > revision);
            assertSmelterRecipe(context, world, new ItemStack(Items.IRON_INGOT, 4));
            assertMutations(context, world, 11);
            checkSnapshotLimit(context, world);
            context.waitTick();
        }
        assertDisconnected(context);
        try (var world = serverA.open()) {
            assertJoined(context, world, 11);
            assertFullSnapshot(world);
            Forestry.LOGGER.info("FORESTRY_N11_RECONNECT_VERIFIED chars=262000");
        }
        assertDisconnected(context);
        try (var world = context.worldBuilder().create()) {
            writeConfig(world.getWorldSave(), 22);
            loadConfig(world);
            writePack(world.getWorldSave(), 22);
            reload(context, world, true);
            assertJoined(context, world, 22);
        }
        assertDisconnected(context);
        try (var world = serverA.open()) {
            assertJoined(context, world, 11);
            assertFullSnapshot(world);
            Forestry.LOGGER.info("FORESTRY_N11_RECONNECT_VERIFIED chars=262000");
        }
        assertDisconnected(context);
        Forestry.LOGGER.info("FORESTRY_F2_RELOAD_RECONNECT_PASSED A-A-B-A");
    }
    private static void checkSnapshotLimit(ClientGameTestContext context, TestSingleplayerContext world) {
        var root = world.getWorldSave().getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle/data/forestry");
        var species = root.resolve("bee_species/lifecycle_test_bee.json");
        var fertilizer = root.resolve("data_maps/item/farm_fertilizers.json");
        try {
            var serverSide = world.getServer();
            var padding = serverSide.computeOnServer(server -> {
                var current = N11SnapshotTests.snapshot(server);
                var genetics = current.genetics().deepCopy();
                genetics.getAsJsonObject("bee_species").getAsJsonObject("forestry:lifecycle_test_bee").addProperty("padding", "");
                var packet = new PacketPlatformSnapshot(
                    current.revision(), current.maps(), current.config(), genetics);
                return N11SnapshotTests.LIMIT - N11SnapshotTests.length(server, packet);
            });
            var json = com.google.gson.JsonParser.parseString(Files.readString(species)).getAsJsonObject();
            // Unknown fields in species definitions survive transport. Use multi-byte text, not a byte estimate.
            json.addProperty("padding", "林".repeat(padding));
            Files.writeString(species, json.toString());
            reload(context, world, true);
            var maps = serverSide.computeOnServer(ForestryDataMapRuntime::snapshot);
            var definitions = serverSide.computeOnServer(server -> ((DataResourceStore) server).getOrThrow(GeneticDataLoader.KEY));
            context.waitFor(client -> ForestryDataMapRuntime.clientSnapshot().revision() == maps.revision());
            assertFullSnapshot(world);

            // Only the staged DataMap grows. Measuring the previously published maps would miss this overflow.
            String before = Files.readString(fertilizer);
            Files.writeString(fertilizer, before.replace(":11", ":111"));
            var failure = reload(context, world, false);
            require(failure.toString().contains("262001") && failure.toString().contains("262000"),
                "Expected a one-character snapshot overflow: " + failure);
            serverSide.runOnServer(server -> require(ForestryDataMapRuntime.snapshot(server) == maps
                && ((DataResourceStore) server).getOrThrow(GeneticDataLoader.KEY) == definitions, "Published oversized snapshot"));
            var mutations = serverSide.computeOnServer(server -> P33MutationTests.verifyProjection(server.registryAccess()));
            context.runOnClient(client -> require(ForestryDataMapRuntime.clientSnapshot().revision() == maps.revision()
                && mutations.equals(P33MutationTests.verifyProjection(client.level.registryAccess())), "Client changed after overflow"));
            Files.writeString(fertilizer, before);
            reload(context, world, true);
            context.waitFor(client -> ForestryDataMapRuntime.clientSnapshot().revision() > maps.revision());
            assertFullSnapshot(world);
            Forestry.LOGGER.info("FORESTRY_N11_RELOAD_VERIFIED accepted=262000 rejected=262001 restored=262000");
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static void assertFullSnapshot(TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> require(N11SnapshotTests.length(server, N11SnapshotTests.snapshot(server))
            == N11SnapshotTests.LIMIT, "Changed snapshot size on reload or reopen"));
    }

    private void assertDisconnected(ClientGameTestContext context) {
        try { context.waitFor(client -> client.level == null && ForestryDataMapRuntime.clientSnapshot().revision() == 0 && SpeciesUtil.BEE_TYPE.get().getSpeciesCount() == 0 && SpeciesUtil.TREE_TYPE.get().getSpeciesCount() == 0); }
        catch (AssertionError error) { throw new AssertionError(context.computeOnClient(client -> "Disconnect state: level=" + client.level + ", listener=" + client.getConnection() + ", maps=" + ForestryDataMapRuntime.clientSnapshot().revision() + ", bees=" + SpeciesUtil.BEE_TYPE.get().getSpeciesCount() + ", trees=" + SpeciesUtil.TREE_TYPE.get().getSpeciesCount() + ", " + forestry.core.platform.client.ForestryClientNetworking.connectionDiagnostics()), error); }
        require(stoppingSpecies.get() == 70, "Client disconnect cleared integrated server genetics before shutdown");
        require(stoppingTrees.get() == 50, "Client disconnect cleared integrated server tree genetics before shutdown");
        context.runOnClient(client -> require(forestry.api.IForestryApi.INSTANCE.getClimateManager().getTemperature(net.minecraft.world.level.biome.Biomes.JUNGLE) == forestry.api.core.TemperatureType.NORMAL, "Disconnected climate cache was retained"));
    }
    private static void assertJoined(ClientGameTestContext context, TestSingleplayerContext world, int fertilizer) {
        context.waitFor(client -> client.player != null && forestry.core.platform.config.ForestryConfig.SERVER.solarFE.get() == fertilizer && Objects.equals(ForestryDataMapRuntime.clientSnapshot().get(ForestryDataMaps.FARM_FERTILIZERS, APPLE), fertilizer));
        context.runOnClient(client -> {
            require(SpeciesUtil.BEE_TYPE.get().getSpeciesCount() == 70, "Client genome definitions missing");
            require(SpeciesUtil.TREE_TYPE.get().getSpeciesCount() == 50, "Client tree definitions missing");
            if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("forestrybutterflies")) require(SpeciesUtil.BUTTERFLY_TYPE.get().getSpeciesCount() == 35, "Client butterfly definitions missing");
            require(RecipeUtils.getRecipe(Identifier.parse("minecraft:oak_planks")) != null, "Worktable vanilla recipes were not synchronized");
            require(ForestryConfig.SERVER.preferredResultNamespaces.get().equals(preferences(fertilizer)), "Stale smelter namespace priority after synchronization");
            require(!SpeciesUtil.BEE_TYPE.get().getMutations().getMutationsFrom(SpeciesUtil.BEE_TYPE.get().getDefaultSpecies()).isEmpty(), "Client mutation data missing");
            F1ClientTest.verifyCreativeSpecies(client);
            assertClimate(client.level.registryAccess(), fertilizer);
        });
        world.getServer().runOnServer(server -> assertClimate(server.registryAccess(), fertilizer));
        assertMutations(context, world, fertilizer);
        if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("jei")) {
            context.waitFor(client -> F1JeiProbe.isReady());
            context.runOnClient(client -> {
                F1JeiProbe.verifyGeneticIngredients();
                F1JeiProbe.verifyP32MachineLayouts();
            });
        }
        var serverSpecies = world.getServer().computeOnServer(server -> SpeciesUtil.BEE_TYPE.get().getDefaultSpecies());
        require(context.computeOnClient(client -> SpeciesUtil.BEE_TYPE.get().getDefaultSpecies()) != serverSpecies, "Client and server share mutable projected domain objects");
        var expected = new ItemStack(fertilizer == 22 ? BuiltInRegistries.ITEM.getValue(F1RegistrationTests.id("bronze_ingot")) : Items.IRON_INGOT, 4);
        require(!expected.isEmpty(), "Missing smelter result fixture");
        assertSmelterRecipe(context, world, expected);
        assertSmelterMenu(context, world, expected);
    }
    private static void assertMutations(ClientGameTestContext context, TestSingleplayerContext world, int worldValue) {
        var serverRecipes = world.getServer().computeOnServer(server -> P33MutationTests.verifyProjection(server.registryAccess()));
        var extra = serverRecipes.get(Identifier.parse("forestrylifecycletest:bee_mutation/common_1"));
        require(worldValue == 0 ? extra == null : extra != null && extra.get("chance").getAsFloat() == (worldValue == 22 ? 0.25f : 0.125f),
            "Mutation data pack change did not match the current world");
        context.runOnClient(client -> require(serverRecipes.equals(P33MutationTests.verifyProjection(client.level.registryAccess())),
            "Synchronized mutations differ from the server's registry"));
        if (FabricLoader.getInstance().isModLoaded("jei")) {
            context.waitFor(client -> F1JeiProbe.isReady());
            context.runOnClient(client -> {
                F1JeiProbe.verifyMutationLayouts(worldValue);
                F1JeiProbe.verifyProductLayouts();
            });
        }
        if (worldValue != 0) {
            world.getServer().runOnServer(server -> R2MutationTests.checkOffspring(server, worldValue));
            Forestry.LOGGER.info("FORESTRY_R2_OFFSPRING_VERIFIED world={} jei={}", worldValue, FabricLoader.getInstance().isModLoaded("jei"));
        }
        Forestry.LOGGER.info("FORESTRY_P33_MUTATION_SYNC_VERIFIED recipes={} world={}", serverRecipes.size(), worldValue);
    }
    private static void assertSmelterRecipe(ClientGameTestContext context, TestSingleplayerContext world, ItemStack expected) {
        world.getServer().runOnServer(server -> assertSmelterOutput("Server", expected));
        context.runOnClient(client -> assertSmelterOutput("Client", expected));
        if (FabricLoader.getInstance().isModLoaded("jei")) {
            context.waitFor(client -> F1JeiProbe.isReady());
            context.runOnClient(client -> F1JeiProbe.verifySmelterOutput(SMELTER_RECIPE, expected));
        }
        Forestry.LOGGER.info("FORESTRY_P2_SMELTER_SYNC_VERIFIED expected={} jei={}", expected, FabricLoader.getInstance().isModLoaded("jei"));
    }
    private static void assertSmelterOutput(String side, ItemStack expected) {
        var holder = RecipeUtils.getRecipe(SMELTER_RECIPE);
        require(holder != null && holder.value() instanceof ISmelterRecipe recipe && ItemStack.matches(recipe.getOutput(), expected),
            side + " smelter recipe did not resolve to " + expected);
        var map = RecipeUtils.getRecipeMap();
        var smelter = RecipeUtils.getSmelterRecipeHolder(map, null, List.of(new ItemStack(Items.AMETHYST_BLOCK, 2)));
        var press = RecipeUtils.getSqueezerRecipeHolder(map, null, List.of(new ItemStack(Items.NAUTILUS_SHELL)));
        var ferment = RecipeUtils.getFermenterRecipeHolder(map, null, new ItemStack(Items.HEART_OF_THE_SEA),
            forestry.api.core.fluids.FluidVolume.milliBuckets(net.minecraft.world.level.material.Fluids.WATER, 250));
        require(smelter != null && press != null, side + " missing usable recipe after reload");
        if (expected.isEmpty()) {
            require(smelter.id().identifier().equals(Identifier.parse("forestrylifecycletest:zz_n10_alloy"))
                && press.id().identifier().equals(Identifier.parse("forestrylifecycletest:zz_n10_press"))
                && ferment != null && ferment.id().identifier().equals(Identifier.parse("forestrylifecycletest:zz_n10_ferment")),
                side + " failed to select the matching productive alternatives");
        } else {
            require(smelter.id().identifier().equals(SMELTER_RECIPE) && press.id().identifier().equals(R11SqueezerTests.RECIPE)
                && ferment == null, side + " retained a stale alternative or selected a zero-yield recipe");
        }
    }
    private static void assertSmelterMenu(ClientGameTestContext context, TestSingleplayerContext world, ItemStack expected) {
        var pos = world.getServer().computeOnServer(server -> {
            var target = server.getPlayerList().getPlayers().getFirst().blockPosition().east(2);
            var block = BuiltInRegistries.BLOCK.getValue(F1RegistrationTests.id("smelter"));
            server.overworld().setBlockAndUpdate(target, block.defaultBlockState());
            return target;
        });
        context.waitFor(client -> client.level.getBlockEntity(pos) instanceof TileSmelter);
        world.getServer().runOnServer(server -> {
            var machine = (TileSmelter) server.overworld().getBlockEntity(pos);
            machine.setItem(InventorySmelter.SLOT_INPUT_1, new ItemStack(Items.AMETHYST_BLOCK, 2));
            require(machine.checkRecipe() && ItemStack.matches(machine.getCraftPreviewInventory().getItem(0), expected), "Incorrect server smelter preview");
            require(server.getPlayerList().getPlayers().getFirst().openMenu(machine).isPresent(), "Smelter menu did not open");
        });
        context.waitFor(client -> client.player.containerMenu instanceof ContainerSmelter menu
            && ItemStack.matches(menu.getTile().getCraftPreviewInventory().getItem(0), expected));
        world.getServer().runOnServer(server -> {
            var machine = (TileSmelter) server.overworld().getBlockEntity(pos);
            machine.getEnergyManager().setEnergyStored(10000);
            for (int i = 0; i < 2; i++) require(machine.processWorkStep(), "Test alloy failed to smelt");
            require(ItemStack.matches(machine.getItem(InventorySmelter.SLOT_OUTPUT), expected), "Server produced a different alloy than the preview");
        });
        context.waitFor(client -> client.player.containerMenu instanceof ContainerSmelter menu
            && ItemStack.matches(menu.getTile().getItem(InventorySmelter.SLOT_OUTPUT), expected));
        world.getServer().runOnServer(server -> {
            server.getPlayerList().getPlayers().getFirst().closeContainer();
            var machine = (TileSmelter) server.overworld().getBlockEntity(pos);
            machine.setItem(InventorySmelter.SLOT_OUTPUT, ItemStack.EMPTY);
            server.overworld().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
        });
        context.waitFor(client -> client.gui.screen() == null && client.level.getBlockEntity(pos) == null);
    }
    private static void assertClimate(net.minecraft.core.RegistryAccess registries, int value) {
        var key = net.minecraft.world.level.biome.Biomes.JUNGLE;
        var biome = registries.lookupOrThrow(net.minecraft.core.registries.Registries.BIOME).getOrThrow(key);
        var climates = forestry.api.IForestryApi.INSTANCE.getClimateManager();
        var temperature = value == 22 ? forestry.api.core.TemperatureType.COLD : forestry.api.core.TemperatureType.WARM;
        var humidity = value == 22 ? forestry.api.core.HumidityType.ARID : forestry.api.core.HumidityType.DAMP;
        require(climates.getTemperature(biome) == temperature && climates.getTemperature(key) == temperature, "Biome temperature did not follow the current world's tags");
        require(climates.getHumidity(biome) == humidity && climates.getHumidity(key) == humidity, "Biome humidity did not follow the current world's tags");
        require(SpeciesUtil.getBeeSpecies(Identifier.parse("forestry:lifecycle_test_bee")).getDefaultGenome().getActiveValue(forestry.api.core.genetics.alleles.BeeChromosomes.FERTILITY) == (value == 22 ? 4 : 3), "Creative species definition leaked between worlds");
        require(SpeciesUtil.getTreeSpecies(ForestryTreeSpecies.OAK).getDefaultGenome().getActiveValue(TreeChromosomes.MATURATION) == (value == 22 ? 4 : 3),
            "Creative tree species definition leaked between worlds");
    }
    private static List<String> preferences(int value) {
        return value == 22 ? List.of("forestry", "minecraft") : List.of("minecraft", "forestry");
    }
    private static void writeConfig(TestWorldSave save, int value) {
        try {
            var file = save.getSaveDirectory().resolve("serverconfig/forestry-server.json");
            Files.createDirectories(file.getParent());
            Files.writeString(file, new com.google.gson.Gson().toJson(Map.of(
                "solar_engine.solar_fe_per_panel", value, "preferred_result_namespaces", preferences(value))));
        } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }
    private static void emptyAlloyTag(TestWorldSave save) {
        try {
            var root = save.getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle");
            R11SqueezerTests.emptyProductTag(root);
            for (var entry : ALTERNATIVES.entrySet()) {
                Files.writeString(root.resolve("data/forestrylifecycletest/recipe/" + entry.getKey() + ".json"), entry.getValue());
            }
            var file = root.resolve(ALLOY_TAG);
            Files.createDirectories(file.getParent());
            Files.writeString(file, "{\"replace\":true,\"values\":[]}");
        } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }
    private static void removeTestSpecies(TestWorldSave save) {
        try {
            Files.delete(save.getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle").resolve(FLOWER_PATH));
            Files.delete(save.getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle").resolve(MUTATION_PATH));
            Files.delete(save.getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle/data/forestry/bee_species/lifecycle_test_bee.json"));
            Files.delete(save.getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle/data/forestry/tree_species/oak.json"));
        } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }
    private static void loadConfig(TestSingleplayerContext world) {
        world.getServer().runOnServer(server -> {
            try {
                var file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).resolve("serverconfig/forestry-server.json");
                var json = com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                ForestryConfig.SERVER.solarFE.set(json.get("solar_engine.solar_fe_per_panel").getAsDouble());
                ForestryConfig.SERVER.preferredResultNamespaces.set(json.getAsJsonArray("preferred_result_namespaces").asList().stream().map(com.google.gson.JsonElement::getAsString).toList());
            }
            catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
        });
    }
    private static void verifyFailedMutationReload(ClientGameTestContext context, TestSingleplayerContext world) {
        var path = world.getWorldSave().getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle").resolve(MUTATION_PATH);
        var previous = world.getServer().computeOnServer(server -> ((DataResourceStore) server).getOrThrow(GeneticDataLoader.KEY));
        var wire = previous.wire().deepCopy();
        long revision = context.computeOnClient(client -> ForestryDataMapRuntime.clientSnapshot().revision());
        try {
            var original = Files.readString(path);
            var badCondition = original.replace("forestry:cave", "forestrylifecycletest:unknown_condition");
            var badChromosome = original.replace("forestry:fertility", "forestrylifecycletest:unknown_chromosome");
            var duplicate = original.replace("forestry:marshy", "forestry:forest");
            var missing = original.replace("forestrylifecycletest:r2_flower", "forestrylifecycletest:invalid_flower");
            var conflict = original.replace("forestry:flower_type", "forestry:bee_species")
                .replace("forestrylifecycletest:r2_flower", "forestry:forest");
            var noType = com.google.gson.JsonParser.parseString(original).getAsJsonObject();
            noType.remove("type");
            record Invalid(String issue, String json) {}
            var invalidInputs = List.of(
                new Invalid("R1", badCondition), new Invalid("R1", badChromosome),
                new Invalid("R2", duplicate), new Invalid("R2", missing), new Invalid("R2", conflict),
                new Invalid("N1", original.substring(0, original.lastIndexOf('}'))),
                new Invalid("N1", ""), new Invalid("N1", "[]"), new Invalid("N1", noType.toString()),
                new Invalid("N1", original.replace("forestry:bee_mutation", "forestrylifecycletest:misspelled_mutation")));
            for (var invalid : invalidInputs) {
                Files.writeString(path, invalid.json());
                var failure = reload(context, world, false);
                require(failure.toString().contains("forestrylifecycletest:bee_mutation/common_1"),
                    "Reload failed without identifying the broken mutation: " + failure);
                world.getServer().runOnServer(server -> require(previous == ((DataResourceStore) server).getOrThrow(GeneticDataLoader.KEY)
                    && wire.equals(previous.wire()), "Rejected reload changed the server genetic snapshot"));
                context.runOnClient(client -> require(ForestryDataMapRuntime.clientSnapshot().revision() == revision,
                    "Rejected mutation reload sent a client snapshot"));
                assertMutations(context, world, 11);
                Forestry.LOGGER.info("FORESTRY_{}_MUTATION_REJECTED {}", invalid.issue(), failure.getMessage());
            }

            // Fabric may intentionally disable a malformed body. A successful reload must remove this key.
            var disabled = com.google.gson.JsonParser.parseString(badCondition).getAsJsonObject();
            disabled.add("fabric:load_conditions", com.google.gson.JsonParser.parseString("""
                [{"condition":"fabric:all_mods_loaded","values":["forestrylifecycletest_missing_dependency"]}]
                """));
            Files.writeString(path, disabled.toString());
            reload(context, world, true);
            assertMutations(context, world, 0);
            Files.writeString(path, original);
            reload(context, world, true);
            assertMutations(context, world, 11);
            // A successful replacement can legitimately change recipe type at the same key.
            Files.writeString(path, """
                {"type":"minecraft:crafting_shapeless","ingredients":["minecraft:apple"],"result":{"id":"minecraft:stick"}}
                """);
            reload(context, world, true);
            assertMutations(context, world, 0);
            world.getServer().runOnServer(server -> {
                RecipeHolder<?> holder = RecipeUtils.getRecipe(Identifier.parse("forestrylifecycletest:bee_mutation/common_1"));
                require(holder != null && holder.value().getType() == RecipeType.CRAFTING,
                    "A valid ordinary replacement was discarded");
            });
            Files.writeString(path, original);
            reload(context, world, true);
            assertMutations(context, world, 11);
            Forestry.LOGGER.info("FORESTRY_N1_MUTATION_RELOAD_VERIFIED rejected=5 ordinary=1 restored=1");
            Forestry.LOGGER.info("FORESTRY_R1_MUTATION_RELOAD_VERIFIED rejected=2 disabled=1 restored=1");
            Forestry.LOGGER.info("FORESTRY_R2_MUTATION_RELOAD_VERIFIED rejected=3 restored=1");
        } catch (java.io.IOException error) {
            throw new java.io.UncheckedIOException(error);
        }
    }

    private static void writePack(TestWorldSave save, int value) {
        try {
            var root = save.getSaveDirectory().resolve("datapacks/forestry_f2_lifecycle");
            Files.deleteIfExists(root.resolve(ALLOY_TAG));
            Files.deleteIfExists(root.resolve(R11SqueezerTests.TAG_FILE));
            for (var name : ALTERNATIVES.keySet()) Files.deleteIfExists(root.resolve("data/forestrylifecycletest/recipe/" + name + ".json"));
            var file = root.resolve("data/forestry/data_maps/item/farm_fertilizers.json");
            Files.createDirectories(file.getParent());
            var format = net.minecraft.SharedConstants.getCurrentVersion().packVersion(net.minecraft.server.packs.PackType.SERVER_DATA);
            String range = "[" + format.major() + "," + format.minor() + "]";
            Files.writeString(root.resolve("pack.mcmeta"), "{\"pack\":{\"description\":\"Forestry F2 regression\",\"min_format\":" + range + ",\"max_format\":" + range + "}}");
            Files.writeString(file, "{\"values\":{\"minecraft:apple\":" + value + "}}");
            var species = root.resolve("data/forestry/bee_species/lifecycle_test_bee.json");
            Files.createDirectories(species.getParent());
            Files.writeString(species, """
                {"genus":"apis","species":"lifecycle","genome":{"forestry:fertility":{"value":%d}},
                 "products":[{"item":"minecraft:%s","chance":1.0}],
                 "specialties":[{"item":"minecraft:%s","chance":0.25}]}
                """.formatted(value == 22 ? 4 : 3, value == 22 ? "heart_of_the_sea" : "echo_shard",
                    value == 22 ? "nether_star" : "disc_fragment_5"));
            var flower = root.resolve(FLOWER_PATH);
            Files.createDirectories(flower.getParent());
            Files.writeString(flower, """
                {"type":"forestry:tag_flower_type","dominant":%s,"flowers":"forestry:flowers/cave"}
                """.formatted(value == 11));
            var mutation = root.resolve(MUTATION_PATH);
            Files.createDirectories(mutation.getParent());
            Files.writeString(mutation, """
                {"type":"forestry:bee_mutation","first":"forestry:forest","second":"forestry:marshy",
                 "result":"forestry:lifecycle_test_bee","chance":%s,"conditions":[{"type":"forestry:cave"}],
                 "result_alleles":{"forestry:fertility":{"value":%s,"dominant":true},
                     "forestry:flower_type":{"value":"forestrylifecycletest:r2_flower","dominant":%s}}}
                """.formatted(value == 11 ? "0.125" : "0.25", value == 11 ? 4 : 3, value != 11));
            var tree = root.resolve("data/forestry/tree_species/oak.json");
            Files.createDirectories(tree.getParent());
            Files.writeString(tree, "{\"genus\":\"quercus\",\"species\":\"robur\",\"genome\":{\"forestry:maturation\":{\"value\":" + (value == 22 ? 4 : 3) + "}}}");
            for (String tag : List.of("temperature/cold", "humidity/arid")) {
                var climate = root.resolve("data/forestry/tags/worldgen/biome/" + tag + ".json");
                Files.createDirectories(climate.getParent());
                Files.writeString(climate, "{\"values\":[" + (value == 22 ? "\"minecraft:jungle\"" : "") + "]}");
            }
        } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
    }
    private static Throwable reload(ClientGameTestContext context, TestSingleplayerContext world, boolean success) {
        var serverRecipes = world.getServer().computeOnServer(server -> RecipeUtils.getRecipeMap());
        var clientRecipes = context.computeOnClient(client -> RecipeUtils.getRecipeMap());
        CompletableFuture<Void> reload = world.getServer().computeOnServer(server -> {
            server.getPackRepository().reload();
            var selected = new LinkedHashSet<>(server.getPackRepository().getSelectedIds()); selected.add("file/forestry_f2_lifecycle");
            return server.reloadResources(selected);
        });
        context.waitFor(client -> reload.isDone());
        var failure = reload.handle((ignored, error) -> error).join();
        if (success) reload.join();
        else require(failure != null, "Unexpectedly accepted invalid data pack");
        world.getConnection().waitForClientboundPackets();
        world.getServer().runOnServer(server -> require((serverRecipes != RecipeUtils.getRecipeMap()) == success,
            "Server recipe table must be replaced only on a successful reload"));
        context.runOnClient(client -> require((clientRecipes != RecipeUtils.getRecipeMap()) == success,
            "Client recipe table must be replaced only on a successful reload"));
        return failure;
    }
}
