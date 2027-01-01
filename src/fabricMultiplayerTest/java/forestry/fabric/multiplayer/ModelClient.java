package forestry.fabric.multiplayer;

import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.api.apiculture.genetics.BeeLifeStage;
import forestry.api.client.IForestryClientApi;
import forestry.api.core.genetics.capability.IIndividualHandlerItem;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackType;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemDisplayContext;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static forestry.fabric.multiplayer.MultiplayerProbe.*;

/** Feed both renderers the same server inventory. Only A changes local resources. */
final class ModelClient {
	private static final Identifier OTHER_FOREST = Identifier.parse("forestry_mp:forest");
	private static final Map<BeeLifeStage, String> ICONS = Map.of(
		BeeLifeStage.DRONE, "diamond", BeeLifeStage.PRINCESS, "emerald",
		BeeLifeStage.QUEEN, "amethyst_shard", BeeLifeStage.LARVAE, "honeycomb");
	private Path pack;
	private CompletableFuture<Void> reload;

	static void queue(MultiplayerClient probe) {
		var test = new ModelClient();
		probe.await("bee inventory", () -> probe.client.gui.screen() == null
			&& probe.client.player.getInventory().getItem(21).is(BeeLifeStage.LARVAE.getItemForm()));
		probe.act("creative honey drops", () -> checkDrops(probe.client));
		checkModels(probe, "builtin", false);
		probe.signal("models-builtin");
		probe.awaitClients("models-builtin");

		test.changePack(probe, true);
		checkModels(probe, "override", ROLE.equals("A"));
		probe.signal("models-override");
		// Keep the pack installed until B has checked and captured its own unchanged models.
		probe.awaitClients("models-override");

		test.changePack(probe, false);
		checkModels(probe, "restored", false);
		probe.signal("models-done");
	}

	private static void checkDrops(Minecraft client) {
		CreativeModeTabs.tryRebuildTabContents(client.level.enabledFeatures(), false, client.level.registryAccess());
		var tabs = BuiltInRegistries.CREATIVE_MODE_TAB;
		var apiculture = tabs.getValue(id("apiculture"));
		check(apiculture != null, "Missing Apiculture tab");
		for (var tab : tabs) {
			if (!tabs.getKey(tab).getNamespace().equals("forestry")) continue;
			for (String name : List.of("honey_drop", "honeydew", "experience_drop", "magmatic_drop")) {
				var drop = item(name);
				long count = tab.getDisplayItems().stream().filter(stack -> stack.is(drop)).count();
				check(count == (tab == apiculture ? 1 : 0), name + " appears " + count + " times in " + tabs.getKey(tab));
			}
		}
		log("HONEY_DROPS count=4 tab=forestry:apiculture");
	}

	private void changePack(MultiplayerClient probe, boolean enable) {
		String key = enable ? "models-enabled" : "models-disabled";
		if (!ROLE.equals("A")) {
			probe.await(key, () -> exists("A-" + key));
			return;
		}
		probe.act(key, () -> {
			var repository = probe.client.getResourcePackRepository();
			if (enable) pack = writePack(probe.client.getResourcePackDirectory());
			String packId = "file/" + pack.getFileName();
			repository.reload();
			check(enable ? repository.addPack(packId) : repository.removePack(packId), "Cannot toggle " + packId);
			reload = probe.client.reloadResourcePacks();
		});
		probe.await("client pack reload", () -> reload.isDone() && probe.client.gui.overlay() == null);
		probe.act("finish " + key, () -> {
			reload.join();
			if (!enable) {
				try {
					Files.delete(pack);
				} catch (IOException e) {
					throw new UncheckedIOException(e);
				}
				probe.client.getResourcePackRepository().reload();
			}
		});
		probe.signal(key);
	}

	private static Path writePack(Path directory) {
		var version = SharedConstants.getCurrentVersion().packVersion(PackType.CLIENT_RESOURCES);
		String format = "[" + version.major() + "," + version.minor() + "]";
		try {
			var file = Files.createTempFile(Files.createDirectories(directory), "forestry-mp-bees-", ".zip");
			try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
				write(zip, "pack.mcmeta", """
					{"pack":{"description":"Forestry multiplayer A","min_format":%s,"max_format":%s}}
					""".formatted(format, format));
				for (var stage : BeeLifeStage.values()) {
					String path = "/models/item/bees/forest/" + stage.getSerializedName() + ".json";
					write(zip, "assets/forestry" + path, model(ICONS.get(stage)));
					write(zip, "assets/" + OTHER_FOREST.getNamespace() + path, model("apple"));
				}
			}
			return file;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static String model(String icon) {
		return """
			{"parent":"minecraft:item/generated","textures":{"layer0":"minecraft:item/%s"}}
			""".formatted(icon);
	}

	private static void write(ZipOutputStream zip, String path, String json) throws IOException {
		zip.putNextEntry(new ZipEntry(path));
		zip.write(json.getBytes(StandardCharsets.UTF_8));
		zip.closeEntry();
	}

	private static void checkModels(MultiplayerClient probe, String phase, boolean enabled) {
		probe.act("verify " + phase, () -> {
			var client = probe.client;
			var manager = IForestryClientApi.INSTANCE.getBeeManager();
			for (var stage : BeeLifeStage.values()) {
				String name = stage.getSerializedName();
				var fallback = id("item/bee_" + name + "_default");
				var outline = id("item/bees/default/" + name + ".outline");
				var forest = id("item/bees/forest/" + name);
				var other = OTHER_FOREST.withPath(forest.getPath());
				check(manager.getModelLocation(stage, OTHER_FOREST).equals(enabled ? other : fallback),
					"Forest namespace collision on " + name);
				check(manager.getAllModelLocations(stage).contains(forest) == enabled
					&& manager.getAllModelLocations(stage).contains(other) == enabled, "Stale model on " + name);
				checkBee(client, 9, ForestryBeeSpecies.FOREST, stage, enabled ? forest : fallback,
					enabled ? Identifier.parse("minecraft:item/" + ICONS.get(stage)) : outline);
				boolean cube = stage != BeeLifeStage.LARVAE;
				checkBee(client, 18, ForestryBeeSpecies.VANILLA, stage,
					cube ? id("item/bees/vanilla/" + name) : fallback, cube ? id("item/bees/cube/" + name + ".outline") : outline);
			}
			log("BEE_MODELS phase=" + phase + " custom=" + enabled + " stacks=8");
			client.gui.toastManager().clear();
			client.gui.setScreen(new InventoryScreen(client.player));
		});
		probe.await("inventory " + phase, () -> probe.client.gui.screen() instanceof InventoryScreen);
		probe.screenshot("models-" + phase);
		probe.closeMenu();
	}

	private static void checkBee(Minecraft client, int row, Identifier species, BeeLifeStage stage, Identifier model, Identifier sprite) {
		var stack = client.player.getInventory().getItem(row + stage.ordinal());
		check(stack.is(stage.getItemForm()) && stack.getCount() == 1
			&& IIndividualHandlerItem.filter(stack, bee -> bee.getSpecies().id().equals(species)), "Unexpected server stack " + stack);
		var actual = IForestryClientApi.INSTANCE.getBeeManager().getModelLocation(stage, species);
		check(model.equals(actual), "Expected " + model + ", got " + actual);
		var state = new CapturedItem();
		client.getItemModelResolver().updateForTopItem(state, stack, ItemDisplayContext.GUI, client.level, client.player, 0);
		var sprites = new HashSet<Identifier>();
		for (var layer : state.layers) {
			for (var quad : layer.prepareQuadList()) sprites.add(quad.materialInfo().sprite().contents().name());
		}
		check(sprites.contains(sprite) && !sprites.contains(MissingTextureAtlasSprite.getLocation()),
			"Expected " + sprite + " in " + model + ", got " + sprites);
	}

	private static final class CapturedItem extends ItemStackRenderState {
		final List<LayerRenderState> layers = new ArrayList<>();

		@Override public LayerRenderState newLayer() {
			var layer = super.newLayer();
			layers.add(layer);
			return layer;
		}
	}
}
