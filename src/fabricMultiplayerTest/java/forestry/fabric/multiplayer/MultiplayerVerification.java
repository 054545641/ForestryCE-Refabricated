package forestry.fabric.multiplayer;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

import javax.imageio.ImageIO;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

public final class MultiplayerVerification {
	private static final List<String> NAMES = List.of("FceAlpha", "FceBeta", "FceGamma", "FceDelta", "FceEcho", "FceFoxtrot");

	public static void main(String[] args) throws IOException {
		Path run = Path.of(args[0]);
		int players = Integer.parseInt(args[1]);
		if (players != 2 && players != 4 && players != 6) throw new IllegalArgumentException("Expected two, four or six players");
		boolean rejoin = Boolean.parseBoolean(args[2]);
		int rounds = args.length > 3 ? Integer.parseInt(args[3]) : 1;
		if (rounds < 1 || rounds > 16) throw new IllegalArgumentException("Expected 1 to 16 torch rounds");
		if (args.length > 4 && Boolean.parseBoolean(args[4])) {
			if (players != 2 || !rejoin) throw new AssertionError("Expected a feature pair with reconnect");
			checkFeatures(run);
			return;
		}
		String bronze = winner(run, "bronze", players);
		List<String> torches = new ArrayList<>();
		for (int round = 1; round <= rounds; round++) {
			torches.add(winner(run, round == 1 ? "torches" : "torches-" + round, players));
		}
		int screenshots = 0;
		for (int i = 0; i < players; i++) {
			String role = Character.toString('A' + i);
			Map<String, Integer> expected = new TreeMap<>();
			if (role.equals(bronze)) expected.put("forestry:bronze_ingot", 4);
			for (String winner : torches) {
				if (role.equals(winner)) expected.merge("minecraft:torch", 4, Integer::sum);
			}
			if (role.equals("A") || role.equals("C")) {
				expected.put("forestry:bog_earth", 9);
				expected.put("minecraft:bucket", 1);
			}
			checkInventory(run, NAMES.get(i), expected);
			Path images = run.resolve(role).resolve("screenshots");
			for (int step : new int[]{0, 20, 39, 40}) {
				checkProgress(images.resolve("smelter-" + step + ".png"), step);
				screenshots++;
			}
			if (rejoin) {
				checkProgress(images.resolve("rejoin-30.png"), 30);
				screenshots++;
			} else if (players == 2 && role.equals("B")) {
				checkProgress(images.resolve("reopen-20.png"), 20);
				screenshots++;
			}
		}
		System.out.printf("FORESTRY_MULTIPLAYER_VERIFIED players=%d bronze=%s torches=%s screenshots=%d samples=%d%n",
			players, bronze, String.join(",", torches), screenshots, screenshots * 6);
	}

	private static String winner(Path run, String race, int players) throws IOException {
		String role = Files.readString(run.resolve("S-won-" + race)).strip();
		if (role.length() != 1 || role.charAt(0) < 'A' || role.charAt(0) >= 'A' + players) {
			throw new AssertionError("Invalid winner for " + race + " [" + role + "]");
		}
		return role;
	}

	private static CompoundTag playerData(Path run, String name) throws IOException {
		UUID uuid = UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
		Path file = run.resolve("server/mp-world/players/data/" + uuid + ".dat");
		return NbtIo.readCompressed(file, NbtAccounter.create(4 * 1024 * 1024));
	}

	private static void checkFeatures(Path run) throws IOException {
		int screenshots = 0;
		for (String role : List.of("A", "B")) {
			boolean ordinary = role.equals("A");
			var player = playerData(run, NAMES.get(ordinary ? 0 : 1));
			var inventory = player.getListOrEmpty("Inventory");
			var equipment = player.getCompoundOrEmpty("equipment");
			var expected = NbtIo.readCompressed(run.resolve("S-analyzer-" + role + ".dat"), NbtAccounter.create(1024 * 1024));
			if (!expected.getStringOr("id", "").equals(ordinary ? "forestry:portable_analyzer" : "forestry:creative_portable_analyzer")) {
				throw new AssertionError("Incorrect pre-disconnect item for " + role);
			}
			CompoundTag actual;
			if (!ordinary && equipment.contains("offhand")) {
				if (!inventory.isEmpty()) throw new AssertionError("Unexpected extra items for B " + inventory);
				actual = equipment.getCompoundOrEmpty("offhand");
			} else {
				if (inventory.size() != 1) throw new AssertionError("Unexpected inventory for " + role + " " + inventory);
				actual = inventory.getCompoundOrEmpty(0).copy();
				if (actual.getByte("Slot").orElseThrow() != (ordinary ? 0 : -106)) throw new AssertionError("Wrong slot " + actual);
				actual.remove("Slot");
			}
			if (!actual.equals(expected)) throw new AssertionError("Changed analyzer " + role + " expected=" + expected + " saved=" + actual);
			var images = new ArrayList<>(List.of("models-builtin", "models-override", "models-restored", "terrain-peat",
				"backpack-tags-error", "backpack-tags-repaired", "analyzer-open", "analyzer-reopen"));
			if (ordinary) images.addAll(List.of("analyzer-jei-recipes", "analyzer-jei-uses"));
			for (String name : images) {
				var image = screenshot(run.resolve(role).resolve("screenshots/" + name + ".png"));
				if (name.equals("analyzer-open") || name.equals("analyzer-reopen")) {
					// At scale two the analyzer starts at GUI coordinate (90, 1).
					int rgb = image.getRGB(201, 27);
					if (((rgb >> 16 & 255) < (rgb >> 8 & 255)) != ordinary) throw new AssertionError("Wrong analyzer background for " + role);
				}
				screenshots++;
			}
			System.out.println("Saved analyzer identical to pre-disconnect stack for " + role);
		}
		System.out.printf("FORESTRY_MULTIPLAYER_VERIFIED players=2 scenario=features saved=2 screenshots=%d%n", screenshots);
	}

	private static void checkInventory(Path run, String name, Map<String, Integer> expected) throws IOException {
		var player = playerData(run, name);
		Map<String, Integer> actual = new TreeMap<>();
		for (var entry : player.getList("Inventory").orElseThrow()) {
			CompoundTag stack = (CompoundTag) entry;
			int count = stack.getInt("count").orElseThrow();
			if (count <= 0) throw new AssertionError("Invalid stack for " + name + " " + stack);
			actual.merge(stack.getString("id").orElseThrow(), count, Math::addExact);
		}
		if (!actual.equals(expected)) throw new AssertionError(name + " expected " + expected + " saved " + actual);
		System.out.printf("Saved %s %s%n", name, actual);
	}

	private static java.awt.image.BufferedImage screenshot(Path file) throws IOException {
		if (!Files.isRegularFile(file)) throw new AssertionError("Missing screenshot " + file);
		var image = ImageIO.read(file.toFile());
		if (image == null || image.getWidth() != 854 || image.getHeight() != 480) {
			throw new AssertionError("Expected an 854x480 screenshot at " + file);
		}
		return image;
	}

	private static void checkProgress(Path file, int step) throws IOException {
		var image = screenshot(file);
		int width = step % 40 * 50 / 40;
		// at GUI scale 2, the centered smelter starts at framebuffer pixel (250, 74)
		for (int x : new int[]{85, 92, 96, 109, 112, 125}) {
			int y = x == 96 || x == 109 ? 39 : 46;
			int shade = image.getRGB(250 + 2 * x + 1, 74 + 2 * y + 1) & 255;
			boolean filled = switch (x) {
				case 92, 112 -> shade < 128;
				case 96, 109 -> shade > 160;
				default -> shade > 200;
			};
			if (filled != (x < 81 + width)) {
				throw new AssertionError(file + " x=" + x + " y=" + y + " shade=" + shade + " width=" + width);
			}
		}
		System.out.printf("Checked %s width=%d%n", file, width);
	}
}
