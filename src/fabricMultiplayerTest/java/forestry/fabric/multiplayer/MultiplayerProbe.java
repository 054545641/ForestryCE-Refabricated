package forestry.fabric.multiplayer;

import forestry.api.IForestryApi;
import forestry.api.apiculture.ForestryBeeSpecies;
import forestry.apiculture.bees.BeeHousingMenu;
import forestry.core.content.machines.gui.ContainerSmelter;
import forestry.core.content.machines.inventory.InventorySmelter;
import forestry.core.content.worktable.inventory.WorktableInventory;
import forestry.core.content.worktable.screens.WorktableMenu;
import forestry.core.features.CoreTerrain;
import forestry.core.platform.gui.ContainerForestry;
import forestry.core.platform.inventory.InventoryGhostCrafting;
import forestry.core.platform.util.SpeciesUtil;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.List;
import java.util.function.BooleanSupplier;

abstract class MultiplayerProbe {
	static final BlockPos SMELTER = new BlockPos(0, 100, 3);
	static final BlockPos WORKTABLE = new BlockPos(-1, 100, 3);
	static final BlockPos APIARY = new BlockPos(1, 100, 3);
	static final BlockPos CRAFTING_TABLE = new BlockPos(0, 100, -2);
	static final int STOCK = ContainerForestry.PLAYER_INV_SLOTS;
	static final int FIRST_FRAME = STOCK + 2;
	static final int FRAME_INVENTORY_SLOT = 11;
	static final int MATERIALS = 18;
	static final int STEPS = 40;

	static final List<String> ROLES = List.of("A", "B", "C", "D", "E", "F").subList(0, Integer.getInteger("mp.players"));
	static final int ROUNDS = Integer.getInteger("mp.rounds", 1);
	static final int JOIN_TIMEOUT = ROLES.size() == 6 ? 350 : 240;
	static final String ROLE = System.getProperty("mp.role");
	static final int DELAY_MS = Integer.getInteger("mp.delay");
	static final boolean REJOIN = Boolean.getBoolean("mp.rejoin");
	static final boolean FEATURES = Boolean.getBoolean("mp.features");
	private static final Path DIRECTORY = Path.of(System.getProperty("mp.dir"));

	enum Race {
		BRONZE("bronze", STOCK + InventorySmelter.SLOT_INPUT_COUNT + 1, 0),
		TORCHES("torches", STOCK + WorktableInventory.SLOT_INVENTORY_COUNT + InventoryGhostCrafting.SLOT_CRAFTING_RESULT, 1);

		final String key;
		final int output;
		final int destination;

		Race(String key, int output, int destination) {
			this.key = key;
			this.output = output;
			this.destination = destination;
		}

		Item product() {
			return this == BRONZE ? item("bronze_ingot") : Items.TORCH;
		}

		boolean depleted(AbstractContainerMenu menu) {
			return this == BRONZE ? menu instanceof ContainerSmelter && !menu.getSlot(output).hasItem() : worktable(menu, false);
		}

		String key(int round) {
			return round == 1 ? key : key + "-" + round;
		}

		int hotbar(int round) {
			// each click must be followed by a different selected slot on the same connection
			return destination + 1 + (round - 1) % 2;
		}

		int expected(String role, int throughRound) {
			int total = 0;
			for (int round = 1; round <= throughRound; round++) {
				if (read("S-won-" + key(round)).equals(role)) total += 4;
			}
			return total;
		}
	}

	private record Step(String name, BooleanSupplier done) {}

	private final ArrayDeque<Step> steps = new ArrayDeque<>();
	private int ticks;
	private long started;

	static String username(String role) {
		return switch (role) {
			case "A" -> "FceAlpha";
			case "B" -> "FceBeta";
			case "C" -> "FceGamma";
			case "D" -> "FceDelta";
			case "E" -> "FceEcho";
			case "F" -> "FceFoxtrot";
			default -> throw new IllegalArgumentException(role);
		};
	}

	static boolean crafts(String role) {
		return role.equals("A") || role.equals("C");
	}

	static Identifier id(String name) {
		return Identifier.fromNamespaceAndPath("forestry", name);
	}

	static Item item(String name) {
		return BuiltInRegistries.ITEM.getValue(id(name));
	}

	static void check(boolean ok, String message) {
		if (!ok) throw new AssertionError(message);
	}

	static void log(String message) {
		System.out.println("FORESTRY_MP " + ROLE + " " + message);
	}

	static void checkEnvironment() {
		var loader = FabricLoader.getInstance();
		check(!loader.isDevelopmentEnvironment(), "Expected release JARs");
		check(loader.isModLoaded("jei") == ROLE.equals("A"), "Only player A should have JEI");
		check(ROLES.size() == 2 || ROLES.size() == 4 || ROLES.size() == 6, "Expected two, four or six players");
		check(!FEATURES || (ROLES.size() == 2 && REJOIN), "Feature checks require two players and reconnection");
		check(ROUNDS >= 1 && ROUNDS <= 16, "Torch rounds must fit in one stack per player");
		for (String mod : List.of("forestry", "forestryfarms", "forestrybutterflies", "forestrymail")) {
			var paths = loader.getModContainer(mod).orElseThrow().getOrigin().getPaths();
			check(paths.size() == 1 && paths.getFirst().toString().endsWith(".jar"), "Unexpected module origin " + paths);
		}
	}

	static boolean exists(String marker) {
		return Files.exists(DIRECTORY.resolve(marker));
	}

	static String read(String marker) {
		try {
			return Files.readString(DIRECTORY.resolve(marker));
		} catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	static void publish(String name, String value) {
		try {
			// a peer may read the marker as soon as it becomes visible
			Path temp = Files.writeString(DIRECTORY.resolve(ROLE + ".tmp"), value);
			Files.move(temp, DIRECTORY.resolve(name), StandardCopyOption.ATOMIC_MOVE);
			log(name + " " + value);
		} catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	void signal(String key) {
		act("send " + key, () -> publish(ROLE + "-" + key, "ok"));
	}

	void awaitServer(String key) {
		await("server " + key, () -> exists("S-" + key));
	}

	void awaitClients(String key) {
		await("clients " + key, () -> ROLES.stream().allMatch(role -> exists(role + "-" + key)));
	}

	void await(String name, BooleanSupplier done) {
		steps.add(new Step(name, done));
	}

	void act(String name, Runnable action) {
		await(name, () -> {
			action.run();
			return true;
		});
	}

	void delay(int count) {
		await("settle", () -> this.ticks >= count);
	}

	abstract String describe();

	void tick() {
		if (steps.isEmpty() || exists("failed")) return;
		Step step = steps.getFirst();
		try {
			if (ticks++ == 0) {
				started = System.nanoTime();
				log("begin " + step.name);
			}
			if (step.done.getAsBoolean()) {
				steps.removeFirst();
				ticks = 0;
			} else if (System.nanoTime() - started > (step.name.contains("join") ? JOIN_TIMEOUT : 60) * 1_000_000_000L) {
				throw new AssertionError("Timed out " + describe());
			}
		} catch (Throwable error) {
			steps.clear();
			error.printStackTrace();
			publish("failed", ROLE + " " + step.name + " " + error);
		}
	}

	static boolean exact(ItemStack stack, Item item, int count) {
		return count == 0 ? stack.isEmpty() : ItemStack.matches(stack, new ItemStack(item, count));
	}

	static boolean smelter(AbstractContainerMenu menu, int step) {
		if (!(menu instanceof ContainerSmelter smelter)) return false;
		var tile = smelter.getTile();
		boolean done = step == STEPS;
		return tile.getWorkCounter() == step % STEPS && tile.getProgressScaled(50) == step % STEPS * 50 / STEPS
			&& exact(tile.getCraftPreviewInventory().getItem(0), Race.BRONZE.product(), done ? 0 : 4)
			&& exact(menu.getSlot(Race.BRONZE.output).getItem(), Race.BRONZE.product(), done ? 4 : 0)
			&& exact(tile.getItem(0), Items.COPPER_INGOT, done ? 0 : 3)
			&& exact(tile.getItem(1), item("tin_ingot"), done ? 0 : 1);
	}

	static boolean worktable(AbstractContainerMenu menu, boolean full) {
		if (!(menu instanceof WorktableMenu table)) return false;
		var output = table.getSlot(Race.TORCHES.output);
		// the preview persists after the last batch, but hasItem must become false
		return exact(table.getSlot(STOCK).getItem(), Items.COAL, full ? 1 : 0)
			&& exact(table.getSlot(STOCK + 1).getItem(), Items.STICK, full ? 1 : 0)
			&& output.hasItem() == full && exact(output.getItem(), Items.TORCH, 4)
			&& (full || table.getTile().getMemory().getRecipe(0) != null);
	}

	static boolean frames(AbstractContainerMenu menu) {
		if (!(menu instanceof BeeHousingMenu housing) || !menu.getCarried().isEmpty()) return false;
		if (!menu.getSlot(FIRST_FRAME).getItem().is(item("impregnated_frame"))
			|| !menu.getSlot(FIRST_FRAME + 1).getItem().is(item("proven_frame"))) return false;
		var modifier = IForestryApi.INSTANCE.getHiveManager().createBeeHousingModifier(housing.getTile());
		var genome = SpeciesUtil.getBeeSpecies(ForestryBeeSpecies.FOREST).getDefaultGenome();
		float decay = modifier.modifyGeneticDecay(genome, 1f);
		float speed = modifier.modifyProductionSpeed(genome, 1f);
		check(Math.abs(decay - .12f) < 1e-6f && speed == .4f, "Incorrect frame modifiers " + decay + " " + speed);
		return true;
	}

	static Item ingredient(int index) {
		return index == 4 ? Items.WATER_BUCKET : index % 2 == 0 ? Items.DIRT : Items.MUD;
	}

	static boolean grid(AbstractContainerMenu menu, String role, boolean made) {
		if (!(menu instanceof CraftingMenu crafting)) return false;
		boolean maker = crafts(role);
		var slots = crafting.getInputGridSlots();
		for (int i = 0; i < slots.size(); i++) {
			int count = maker && (!made || i == 4) ? 1 : 0;
			if (!exact(slots.get(i).getItem(), made ? Items.BUCKET : ingredient(i), count)) return false;
		}
		return exact(menu.getCarried(), CoreTerrain.BOG_EARTH.item(), maker && made ? 9 : 0)
			&& exact(menu.getSlot(CraftingMenu.RESULT_SLOT).getItem(), CoreTerrain.BOG_EARTH.item(), maker && !made ? 9 : 0);
	}

	static void verifyManual(Player player, int expected) {
		int count = player.getInventory().countItem(item("foresters_manual"));
		check(count == expected, "Expected " + expected + " manuals, got " + count + " " + state(player));
		log("MANUAL " + player.getGameProfile().name() + " count=" + count);
	}

	static void verifyInventory(String role, Player player) {
		var inventory = player.getInventory();
		int batches = crafts(role) ? 1 : 0;
		check(inventory.countItem(CoreTerrain.BOG_EARTH.item()) == 9 * batches && inventory.countItem(Items.BUCKET) == batches,
			"Incorrect earth or bucket count " + role);
		for (Item ingredient : List.of(Items.MUD, Items.DIRT, Items.WATER_BUCKET, item("impregnated_frame"), item("proven_frame"))) {
			check(inventory.countItem(ingredient) == 0, "Unexpected leftover " + ingredient + " " + role);
		}
		for (Race race : Race.values()) {
			int rounds = race == Race.TORCHES ? ROUNDS : 1;
			check(inventory.countItem(race.product()) == race.expected(role, rounds), "Wrong count of " + race.product() + " " + role);
		}
		log("FINAL " + state(player));
	}

	static String state(Player player) {
		if (player == null) return "absent";
		var menu = player.containerMenu;
		var state = new StringBuilder(player.getName().getString()).append(" ").append(menu.getClass().getSimpleName())
			.append(" held=").append(menu.getCarried());
		for (var slot : menu.slots) {
			if (slot.hasItem()) state.append(" ").append(slot.index).append("=").append(slot.getItem());
		}
		if (menu instanceof ContainerSmelter smelter) state.append(" step=").append(smelter.getTile().getWorkCounter());
		return state.toString();
	}
}
