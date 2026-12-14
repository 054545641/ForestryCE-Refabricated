package forestry.fabric.test;

import forestry.api.ForestryRegistries;
import forestry.api.core.FluidProductType;
import forestry.api.core.IFluidProduct;
import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.machines.recipes.SqueezerRecipe;
import forestry.core.content.machines.tiles.TileSqueezer;
import forestry.core.platform.fluids.ForestryFluids;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.util.RecipeUtils;
import forestry.core.platform.util.ValueIOUtil;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class R11SqueezerTests implements ModInitializer {
	static final Identifier RECIPE = Identifier.parse("forestrylifecycletest:r11_squeezer");
	static final String TAG_FILE = "data/forestrylifecycletest/tags/fluid/r11_output.json";

	// This product also travels through the normal server-to-client recipe stream.
	private static final class TaggedProduct implements IFluidProduct {
		private static final FluidProductType<TaggedProduct> TYPE = new FluidProductType<>(
			Identifier.CODEC.fieldOf("tag").xmap(TaggedProduct::new, product -> product.tag),
			StreamCodec.composite(Identifier.STREAM_CODEC, product -> product.tag, TaggedProduct::new));

		private final Identifier tag;
		private boolean unavailable;

		TaggedProduct(Identifier tag) { this.tag = tag; }

		@Override public FluidProductType<?> type() { return TYPE; }

		@Override public FluidVolume createFluidVolume() {
			if (!unavailable) {
				for (var entry : BuiltInRegistries.FLUID.getTagOrEmpty(TagKey.create(Registries.FLUID, tag))) {
					return FluidVolume.milliBuckets(entry.value(), 125);
				}
			}
			return FluidVolume.EMPTY;
		}

		@Override public FluidVolume createRandomFluidVolume(RandomSource random) {
			return random.nextBoolean() ? createFluidVolume() : FluidVolume.EMPTY;
		}
	}

	@Override public void onInitialize() {
		Registry.register(ForestryRegistries.FLUID_PRODUCT_TYPE, Identifier.parse("forestrylifecycletest:r11_tagged_product"), TaggedProduct.TYPE);
	}

	static void emptyProductTag(Path root) throws IOException {
		var file = root.resolve(TAG_FILE);
		Files.createDirectories(file.getParent());
		Files.writeString(file, "{\"replace\":true,\"values\":[]}");
	}

	private static TileSqueezer machine(GameTestHelper test, boolean expectFluid) {
		TileSqueezer tile = F2MachineTests.machine(test, "squeezer", 1);
		var registries = test.getLevel().registryAccess();
		var saved = tile.saveCustomOnly(registries);
		for (long seed = 0; seed < 100; seed++) {
			var random = RandomSource.create(seed);
			random.nextLong(); // TilePowered advances the processing seed before the recipe roll.
			if (random.nextBoolean() == expectFluid) {
				saved.putLong("ProcessingSeed", seed);
				ValueIOUtil.readTag(saved, registries, tile::loadCustomOnly);
				tile.setItem(0, new ItemStack(Items.NAUTILUS_SHELL));
				tile.getEnergyManager().setEnergyStored(400);
				return tile;
			}
		}
		throw new AssertionError("No suitable processing seed");
	}

	@GameTest
	public void missingRepresentativePreservesPaidProgress(GameTestHelper test) {
		var previous = RecipeManagers.getRecipeMap();
		var product = new TaggedProduct(Identifier.parse("forestrylifecycletest:r11_output"));
		var recipe = new SqueezerRecipe(RECIPE, 2, List.of(Ingredient.of(Items.NAUTILUS_SHELL)), product, new ItemStack(Items.DIAMOND), 1);
		var holder = new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, RECIPE), recipe);
		try {
			RecipeManagers.replace(RecipeMap.create(List.of(holder)));
			var tile = machine(test, true);
			var registries = test.getLevel().registryAccess();
			require(tile.processWorkStep() && tile.getWorkCounter() == 1, "Could not start the paid batch");
			var paid = tile.saveCustomOnly(registries);
			product.unavailable = true;
			require(!tile.workCycle() && paid.equals(tile.saveCustomOnly(registries)),
				"The representative vanished after selection but the machine still consumed the input");
			RecipeManagers.replace(RecipeMap.create(List.of(holder)));
			require(!tile.processWorkStep() && paid.equals(tile.saveCustomOnly(registries)),
				"Missing fluid spent energy, changed the roll or lost a paid step");
			RecipeManagers.replace(previous);
			require(tile.processWorkStep() && tile.getEnergyManager().getEnergyStored() == 0
				&& tile.getTankManager().getTank(0).getFluid().equals(ForestryFluids.SHORT_MEAD.getFluid(125))
				&& tile.getItem(0).isEmpty() && tile.getItem(9).is(Items.DIAMOND), "Restored product failed to resume the paid batch");
		} finally {
			RecipeManagers.replace(previous);
		}
		test.succeed();
	}

	@GameTest
	public void emptyRandomRollStillCompletesTheBatch(GameTestHelper test) {
		var holder = RecipeUtils.getRecipe(RECIPE);
		require(holder != null && holder.value() instanceof SqueezerRecipe recipe
			&& recipe.getFluidOutput().createFluidVolume().equals(ForestryFluids.SHORT_MEAD.getFluid(125)), "Missing dynamic test recipe");
		var tile = machine(test, false);
		require(tile.processWorkStep(), "Expected a valid representative");
		F2MachineTests.abort(test, tile, () -> require(tile.processWorkStep(), "The empty roll should be transactional"));
		require(tile.processWorkStep() && tile.getWorkCounter() == 0 && tile.getEnergyManager().getEnergyStored() == 0
			&& tile.getTankManager().getTank(0).isEmpty() && tile.getItem(0).isEmpty()
			&& tile.getItem(9).is(Items.DIAMOND) && tile.getItem(9).getCount() == 1,
			"Expected exactly one remnant after a legitimate empty fluid roll");
		test.succeed();
	}
}
