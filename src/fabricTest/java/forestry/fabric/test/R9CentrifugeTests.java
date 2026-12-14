package forestry.fabric.test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import forestry.api.core.ForestryError;
import forestry.api.core.IProduct;
import forestry.api.core.Product;
import forestry.apiculture.bees.genetics.FireworkProduct;
import forestry.core.content.machines.recipes.CentrifugeRecipe;
import forestry.core.content.machines.tiles.TileCentrifuge;
import forestry.core.platform.recipes.RecipeManagers;
import forestry.core.platform.util.ValueIOUtil;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.codec.EncoderException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;
import static forestry.fabric.test.F2MachineTests.abort;
import static forestry.fabric.test.F2MachineTests.machine;

public final class R9CentrifugeTests {
    private static final Identifier KEY = Identifier.parse("forestrylifecycletest:r9_centrifuge");

    private static CentrifugeRecipe recipe(List<IProduct> products) {
        return new CentrifugeRecipe(KEY, 1, Ingredient.of(Items.AMETHYST_SHARD), products);
    }

    private static void install(CentrifugeRecipe recipe) {
        var holder = new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, KEY), recipe);
        RecipeManagers.replace(RecipeMap.create(List.of(holder)));
    }

    private static TileCentrifuge ready(GameTestHelper test, CentrifugeRecipe recipe) {
        install(recipe);
        TileCentrifuge tile = machine(test, "centrifuge", 1);
        tile.setItem(0, new ItemStack(Items.AMETHYST_SHARD, 2));
        tile.getEnergyManager().setEnergyStored(160);
        return tile;
    }

    private static JsonObject json(boolean legacy, int count) {
        var data = new JsonObject();
        if (legacy) data.addProperty("id", KEY.toString());
        data.addProperty(legacy ? "time" : "processing_steps", 1);
        data.addProperty(legacy ? "input" : "ingredient", "minecraft:amethyst_shard");
        var products = new JsonArray();
        for (int i = 0; i < count; i++) {
            var product = new JsonObject();
            product.addProperty("item", "minecraft:diamond");
            product.addProperty("chance", 1.0f);
            products.add(product);
        }
        data.add("products", products);
        return data;
    }

    private static RegistryFriendlyByteBuf buffer(GameTestHelper test) {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
    }

    @GameTest
    public void bothJsonSchemasEnforceProductBoundsAndLegacyWireKeepsFollowingRecipe(GameTestHelper test) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var codec = CentrifugeRecipe.SERIALIZER.codec().codec();
        var stream = CentrifugeRecipe.SERIALIZER.streamCodec();
        for (boolean legacy : List.of(false, true)) {
            for (int count : List.of(0, 1, 9, 10)) {
                boolean valid = count == 1 || count == 9;
                var data = json(legacy, count);
                var decoded = codec.parse(ops, data);
                require(decoded.result().isPresent() == valid, "Invalid JSON product bound for " + data);
                var expected = buffer(test);
                var actual = buffer(test);
                try {
                    // Independent v3 layout, including the optional old embedded id.
                    expected.writeBoolean(legacy);
                    if (legacy) Identifier.STREAM_CODEC.encode(expected, KEY);
                    expected.writeVarInt(1);
                    Ingredient.CONTENTS_STREAM_CODEC.encode(expected, Ingredient.of(Items.AMETHYST_SHARD));
                    IProduct.LIST_STREAM_CODEC.encode(expected, Collections.nCopies(count, Product.of(Items.DIAMOND)));
                    if (valid) {
                        var value = decoded.getOrThrow();
                        require(codec.encodeStart(ops, value).getOrThrow().getAsJsonObject()
                            .getAsJsonArray("products").size() == count, "Wrong number of encoded products");
                        stream.encode(actual, value);
                        require(actual.equals(expected), "Changed v3 product bytes at " + count);
                        var copy = stream.decode(expected);
                        require(!expected.isReadable() && copy.getAllProducts().equals(value.getAllProducts()), "Network copy lost products");
                    } else {
                        stream.encode(expected, recipe(List.of(Product.of(Items.EMERALD))));
                        var invalid = stream.decode(expected);
                        require(invalid.getAllProducts().isEmpty(), "Invalid old declaration became a usable partial recipe");
                        var next = stream.decode(expected);
                        require(!expected.isReadable() && next.getAllProducts().equals(List.of(Product.of(Items.EMERALD))),
                            "Skipping an old recipe consumed the following recipe");
                    }
                } finally {
                    expected.release();
                    actual.release();
                }
            }
        }
        test.succeed();
    }

    @GameTest
    public void legacyWireCannotActivateOversizedRecipesOrBypassTheReadLimit(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        var stream = CentrifugeRecipe.SERIALIZER.streamCodec();
        try {
            for (int count : List.of(0, 10, 256, 257, -1, Integer.MAX_VALUE)) {
                var data = buffer(test);
                try {
                    data.writeBoolean(false);
                    data.writeVarInt(1);
                    Ingredient.CONTENTS_STREAM_CODEC.encode(data, Ingredient.of(Items.AMETHYST_SHARD));
                    data.writeVarInt(count);
                    if (count < 0 || count > 256) {
                        data.writeByte(1);
                        try {
                            stream.decode(data);
                            throw new AssertionError("Accepted invalid legacy declaration count " + count);
                        } catch (DecoderException expected) {
                            require(data.readableBytes() == 1, "Decoded elements before rejecting their declared length");
                        }
                        continue;
                    }
                    for (int i = 0; i < count; i++) IProduct.STREAM_CODEC.encode(data, Product.of(Items.DIAMOND));
                    if (count > 0) {
                        var truncated = new RegistryFriendlyByteBuf(data.slice(0, data.writerIndex() - 1), test.getLevel().registryAccess());
                        try {
                            stream.decode(truncated);
                            throw new AssertionError("Accepted a truncated legacy list");
                        } catch (DecoderException | IndexOutOfBoundsException expected) {
                            // An unframed list cannot skip unparsed bytes.
                        }
                    }
                    var recipe = stream.decode(data);
                    require(!data.isReadable() && recipe.getAllProducts().isEmpty(), "Legacy list not discarded as a unit");
                    var tile = ready(test, recipe);
                    var before = tile.saveCustomOnly(test.getLevel().registryAccess());
                    require(!tile.processWorkStep() && before.equals(tile.saveCustomOnly(test.getLevel().registryAccess())),
                        "A legacy recipe consumed resources");
                } finally {
                    data.release();
                }
            }
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void constructorAndEncodingRejectInvalidDeclarations(GameTestHelper test) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (int count : List.of(0, 10)) {
            List<IProduct> products = Collections.nCopies(count, Product.of(Items.DIAMOND));
            try {
                recipe(products);
                throw new AssertionError("Direct construction accepted " + count + " products");
            } catch (IllegalArgumentException rejected) {
                require(rejected.getMessage().contains("products"), "Missing declaration error");
            }
            var custom = new AddonRecipe();
            custom.declared = products;
            require(CentrifugeRecipe.SERIALIZER.codec().codec().encodeStart(ops, custom).error().isPresent(),
                "An invalid extension recipe was written to JSON");
            var bytes = buffer(test);
            try {
                CentrifugeRecipe.SERIALIZER.streamCodec().encode(bytes, custom);
                throw new AssertionError("An invalid extension recipe was written to the wire");
            } catch (EncoderException rejected) {
                // The machine serializer must reject invalid declarations even if a subclass bypassed construction.
            } finally {
                bytes.release();
            }
        }
        var source = new ArrayList<IProduct>();
        source.add(Product.of(Items.DIAMOND));
        var copy = recipe(source);
        source.clear();
        require(copy.getAllProducts().size() == 1, "Mutating the constructor argument invalidated a recipe");
        test.succeed();
    }

    @GameTest
    public void ninthFullStackUsesLastSlotAndFailureRollsBack(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var tile = ready(test, recipe(Collections.nCopies(9, Product.of(Items.DIAMOND, 64, 1.0f))));
            var registries = test.getLevel().registryAccess();
            tile.setItem(9, new ItemStack(Items.COBBLESTONE, 64));
            var before = tile.saveCustomOnly(registries);
            require(!tile.processWorkStep() && before.equals(tile.saveCustomOnly(registries))
                && tile.getErrorLogic().contains(ForestryError.NO_SPACE_INVENTORY), "A blocked ninth stack spent work or leaked output");
            tile.setItem(9, ItemStack.EMPTY);
            abort(test, tile, () -> require(tile.processWorkStep(), "Could not simulate nine outputs"));
            require(tile.processWorkStep() && tile.getItem(0).getCount() == 1 && tile.getEnergyManager().getEnergyStored() == 0,
                "A full batch must cost exactly one item and 160 FE");
            for (int slot = 1; slot <= 9; slot++) {
                require(tile.getItem(slot).is(Items.DIAMOND) && tile.getItem(slot).getCount() == 64, "Wrong stack in slot " + slot);
            }
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void probabilityMissCompletesOnceAndAdvancesTheSavedSeed(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var random = RandomSource.create(1234L);
            long nextSeed = random.nextLong();
            float chance = random.nextFloat() * 0.5f;
            require(chance > 0 && chance < 1, "The fixture needs a nonzero chance");
            var tile = ready(test, recipe(List.of(Product.of(Items.DIAMOND, 1, chance))));
            var registries = test.getLevel().registryAccess();
            var tag = tile.saveCustomOnly(registries);
            tag.putLong("ProcessingSeed", 1234L);
            ValueIOUtil.readTag(tag, registries, tile::loadCustomOnly);
            abort(test, tile, () -> require(tile.processWorkStep(), "A probability miss should still be reversible"));
            require(tile.processWorkStep() && tile.getItem(0).getCount() == 1 && tile.getEnergyManager().getEnergyStored() == 0
                && tile.saveCustomOnly(registries).getLongOr("ProcessingSeed", 0) == nextSeed, "A valid miss was retried or left unpaid");
            for (int slot = 1; slot <= 9; slot++) require(tile.getItem(slot).isEmpty(), "Unexpected product on a miss");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    @GameTest
    public void dynamicProductSurvivesJsonNetworkAndWork(GameTestHelper test) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var codec = CentrifugeRecipe.SERIALIZER.codec().codec();
        var original = recipe(List.of(new FireworkProduct(1.0f)));
        var parsed = codec.parse(ops, codec.encodeStart(ops, original).getOrThrow()).getOrThrow();
        var bytes = buffer(test);
        var previous = RecipeManagers.getRecipeMap();
        try {
            CentrifugeRecipe.SERIALIZER.streamCodec().encode(bytes, parsed);
            var copy = CentrifugeRecipe.SERIALIZER.streamCodec().decode(bytes);
            require(!bytes.isReadable() && copy.getAllProducts().getFirst() instanceof FireworkProduct, "Dynamic product became static");
            var tile = ready(test, copy);
            abort(test, tile, () -> require(tile.processWorkStep(), "Firework simulation failed"));
            require(tile.processWorkStep() && tile.getItem(0).getCount() == 1 && tile.getItem(1).is(Items.FIREWORK_ROCKET)
                && tile.getItem(1).get(DataComponents.FIREWORKS).explosions().size() == 1, "Dynamic item lost its generated components");
        } finally {
            bytes.release();
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }

    private static final class AddonRecipe extends CentrifugeRecipe {
        List<IProduct> declared = List.of(Product.of(Items.DIAMOND));
        int rolls;
        int oversizeOnRoll;

        AddonRecipe() {
            super(KEY, 1, Ingredient.of(Items.AMETHYST_SHARD), List.of(Product.of(Items.DIAMOND)));
        }

        @Override public List<IProduct> getAllProducts() {
            return this.declared;
        }

        @Override public List<ItemStack> getProducts(RandomSource random, double multiplier) {
            int size = ++this.rolls == this.oversizeOnRoll ? 10 : 1;
            return Collections.nCopies(size, new ItemStack(Items.DIAMOND));
        }
    }

    @GameTest
    public void addonCannotInvalidateCachedDeclarationsOrOverproduceAtCommit(GameTestHelper test) {
        var previous = RecipeManagers.getRecipeMap();
        try {
            var addon = new AddonRecipe();
            var tile = ready(test, addon);
            var registries = test.getLevel().registryAccess();
            require(tile.hasWork() && addon.rolls == 1, "Expected a valid cached preview");
            var before = tile.saveCustomOnly(registries);
            for (int count : List.of(0, 10)) {
                addon.declared = Collections.nCopies(count, Product.of(Items.DIAMOND));
                require(!tile.canSlotAccept(0, tile.getItem(0)) && !tile.workCycle() && !tile.processWorkStep()
                    && addon.rolls == 1 && before.equals(tile.saveCustomOnly(registries))
                    && tile.getErrorLogic().contains(ForestryError.NO_RECIPE), "Invalid extension declaration consumed input or sampled products");
            }
            addon.declared = List.of(Product.of(Items.DIAMOND));
            for (int offset : List.of(1, 2)) {
                addon.oversizeOnRoll = addon.rolls + offset;
                require(!tile.processWorkStep() && addon.rolls == addon.oversizeOnRoll && before.equals(tile.saveCustomOnly(registries)),
                    "Ten mergeable stacks bypassed the output limit during preview or commit");
            }
            require(tile.processWorkStep() && tile.getItem(0).getCount() == 1 && tile.getItem(1).getCount() == 1
                && tile.getEnergyManager().getEnergyStored() == 0, "A repaired declaration should produce exactly once");
        } finally {
            RecipeManagers.replace(previous);
        }
        test.succeed();
    }
}
