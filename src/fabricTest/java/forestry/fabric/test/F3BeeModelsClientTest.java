package forestry.fabric.test;

import forestry.Forestry;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.client.IForestryClientApi;
import forestry.api.client.plugin.IClientRegistration;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static forestry.fabric.test.F1RegistrationTests.id;
import static forestry.fabric.test.F1RegistrationTests.require;

@SuppressWarnings("UnstableApiUsage")
public final class F3BeeModelsClientTest implements FabricClientGameTest, Consumer<IClientRegistration> {
	private static final Identifier TEST = Identifier.parse("forestry_bee_model_test:forest");
	private static final Identifier LEGACY = id("item/bee_queen_default");
	private static final Map<BeeLifeStage, String> ICONS = Map.of(
		BeeLifeStage.DRONE, "diamond", BeeLifeStage.PRINCESS, "emerald", BeeLifeStage.QUEEN, "amethyst_shard", BeeLifeStage.LARVAE, "honeycomb");

	/** Registered by the test mod only. This species only exists in the test world's data pack. */
	@SuppressWarnings("deprecation")
	@Override public void accept(IClientRegistration client) {
		client.setCustomBeeModel(TEST, BeeLifeStage.DRONE, LEGACY);
	}

	@Override public void runTest(ClientGameTestContext context) {
		try (var world = context.worldBuilder().create()) {
			world.getServer().runCommand("gamemode survival @a");
			addTestSpecies(context, world);
			var species = List.of(ForestryBeeSpecies.FOREST, ForestryBeeSpecies.VANILLA, TEST);
			world.getServer().runOnServer(server -> {
				var inventory = server.getPlayerList().getPlayers().getFirst().getInventory();
				inventory.clearContent();
				for (int row = 0; row < species.size(); row++) {
					var bee = SpeciesUtil.getBeeSpecies(species.get(row));
					for (var stage : BeeLifeStage.values()) inventory.setItem(9 + row * 9 + stage.ordinal(), bee.createStack(stage));
				}
			});
			context.waitFor(client -> client.gui.screen() == null && client.player.getInventory().getItem(30).is(BeeLifeStage.LARVAE.getItemForm()));
			checkModels(context, "builtin", false);
			var directory = context.computeOnClient(Minecraft::getResourcePackDirectory);
			var path = Files.createTempFile(Files.createDirectories(directory), "forestry-bee-models-", ".zip");
			var pack = "file/" + path.getFileName();
			try {
				writePack(path);
				reload(context, pack, true);
				checkModels(context, "override", true);
			} finally {
				reload(context, pack, false);
				Files.deleteIfExists(path);
				context.runOnClient(client -> client.getResourcePackRepository().reload());
			}
			checkModels(context, "restored", false);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		Forestry.LOGGER.info("FORESTRY_BEE_MODELS_CLIENT_PASSED");
	}

	private static void addTestSpecies(ClientGameTestContext context, TestSingleplayerContext world) throws IOException {
		var root = world.getWorldSave().getSaveDirectory().resolve("datapacks/forestry_bee_models");
		var file = root.resolve("data/" + TEST.getNamespace() + "/bee_species/forest.json");
		Files.createDirectories(file.getParent());
		Files.writeString(root.resolve("pack.mcmeta"), metadata(PackType.SERVER_DATA));
		Files.writeString(file, """
			{"genus":"apis","species":"modeltest","genome":{"forestry:fertility":{"value":3}},
			 "products":[{"item":"minecraft:apple","chance":1.0}]}
			""");
		var reload = world.getServer().computeOnServer(server -> {
			server.getPackRepository().reload();
			var selected = new LinkedHashSet<>(server.getPackRepository().getSelectedIds());
			selected.add("file/forestry_bee_models");
			return server.reloadResources(selected);
		});
		context.waitFor(client -> reload.isDone(), 1200);
		reload.join();
		world.getConnection().waitForClientboundPackets();
	}

	private static String metadata(PackType type) {
		var format = SharedConstants.getCurrentVersion().packVersion(type);
		String range = "[" + format.major() + "," + format.minor() + "]";
		return """
			{"pack":{"description":"Forestry bee model test","min_format":%s,"max_format":%s}}
			""".formatted(range, range);
	}

	private static void writePack(Path file) throws IOException {
		try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
			write(zip, "pack.mcmeta", metadata(PackType.CLIENT_RESOURCES));
			for (var stage : BeeLifeStage.values()) {
				model(zip, ForestryBeeSpecies.FOREST, stage, ICONS.get(stage));
			}
			model(zip, TEST, BeeLifeStage.DRONE, "apple");
			model(zip, ForestryBeeSpecies.VANILLA, BeeLifeStage.PRINCESS, "gold_ingot");
		}
	}

	private static void model(ZipOutputStream zip, Identifier species, BeeLifeStage stage, String item) throws IOException {
		write(zip, "assets/" + species.getNamespace() + "/models/item/bees/" + species.getPath() + "/" + stage.getSerializedName() + ".json",
			"{\"parent\":\"minecraft:item/generated\",\"textures\":{\"layer0\":\"minecraft:item/" + item + "\"}}");
	}

	private static void write(ZipOutputStream zip, String name, String content) throws IOException {
		zip.putNextEntry(new ZipEntry(name));
		zip.write(content.getBytes(StandardCharsets.UTF_8));
		zip.closeEntry();
	}

	private static void reload(ClientGameTestContext context, String pack, boolean enable) {
		var future = context.computeOnClient(client -> {
			var repository = client.getResourcePackRepository();
			repository.reload();
			if (enable) require(repository.addPack(pack), "Cannot enable " + pack);
			else repository.removePack(pack);
			return client.reloadResourcePacks();
		});
		context.waitFor(client -> future.isDone() && client.gui.overlay() == null, 1200);
		future.join();
	}

	private static void checkModels(ClientGameTestContext context, String label, boolean enabled) {
		context.runOnClient(client -> {
			var manager = IForestryClientApi.INSTANCE.getBeeManager();
			for (var stage : BeeLifeStage.values()) {
				String name = stage.getSerializedName();
				var fallback = id("item/bee_" + name + "_default");
				var outline = id("item/bees/default/" + name + ".outline");
				require(manager.getDefaultModelLocation(stage).equals(fallback), "Default changed for " + stage);
				var forest = id("item/bees/forest/" + name);
				require(manager.getAllModelLocations(stage).contains(forest) == enabled, "Stale forest model for " + stage);
				check(client, ForestryBeeSpecies.FOREST, stage, enabled ? forest : fallback, enabled ? icon(ICONS.get(stage)) : outline);
				boolean cube = stage != BeeLifeStage.LARVAE;
				var bumbleSprite = enabled && stage == BeeLifeStage.PRINCESS ? icon("gold_ingot")
					: cube ? id("item/bees/cube/" + name + ".outline") : outline;
				check(client, ForestryBeeSpecies.VANILLA, stage, cube ? id("item/bees/vanilla/" + name) : fallback, bumbleSprite);
				if (stage == BeeLifeStage.DRONE) {
					require(manager.getAllModelLocations(stage).contains(LEGACY), "Lost legacy model registration");
					check(client, TEST, stage, enabled ? TEST.withPath("item/bees/forest/drone") : LEGACY,
						enabled ? icon("apple") : id("item/bees/default/queen.outline"));
				} else check(client, TEST, stage, fallback, outline);
			}
		});
		context.getInput().pressKey(options -> options.keyInventory);
		context.waitFor(client -> client.gui.screen() instanceof InventoryScreen);
		context.waitTicks(4);
		context.takeScreenshot("bee-models-" + label);
		context.runOnClient(client -> client.player.closeContainer());
		context.waitFor(client -> client.gui.screen() == null);
		Forestry.LOGGER.info("FORESTRY_BEE_MODELS_VERIFIED phase={} species=3 stages=4", label);
	}

	private static Identifier icon(String item) {
		return Identifier.parse("minecraft:item/" + item);
	}

	private static void check(Minecraft client, Identifier species, BeeLifeStage stage, Identifier model, Identifier sprite) {
		var manager = IForestryClientApi.INSTANCE.getBeeManager();
		var actual = manager.getModelLocation(stage, species);
		require(model.equals(actual) && manager.getAllModelLocations(stage).contains(model),
			"Expected " + model + " for " + species + " " + stage + ", got " + actual);
		var stack = SpeciesUtil.getBeeSpecies(species).createStack(stage);
		var sprites = new HashSet<Identifier>();
		for (var layer : GuiItemRenderState.capture(client, stack).captured) {
			for (var quad : layer.prepareQuadList()) sprites.add(quad.materialInfo().sprite().contents().name());
		}
		require(sprites.contains(sprite) && !sprites.contains(MissingTextureAtlasSprite.getLocation()),
			"Expected " + sprite + " for " + species + " " + stage + ", got " + sprites);
	}
}
