package forestry.fabric.test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidTemplate;
import forestry.api.core.fluids.FluidVolume;
import forestry.core.content.machines.recipes.StillRecipe;
import forestry.core.platform.fluids.StandardTank;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.material.Fluids;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

public final class R10FluidAmountTests {
    private static final long ABOVE_DOUBLE_PRECISION = 9_007_199_254_740_993L;

    private static JsonObject stack(String amount, boolean input) {
        var json = JsonParser.parseString(input ? """
            {"schema":2,"unit":"droplet","ingredient":{"fluid":"minecraft:water"}}
            """ : """
            {"schema":2,"unit":"droplet","id":"minecraft:water"}
            """).getAsJsonObject();
        json.add("amount", JsonParser.parseString(amount));
        return json;
    }

    @GameTest
    public void jsonNumbersAreValidatedBeforeNarrowing(GameTestHelper test) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        for (String invalid : List.of("1.5", "1e-1", "9007199254740993.1", "-1", "-0.1", "9223372036854775808",
                "18446744073709551617", "-18446744073709551615", "1e100", "\"1\"", "true", "null", "[]", "{}")) {
            require(FluidVolume.CODEC.parse(ops, stack(invalid, false)).error().isPresent(), "Accepted volume " + invalid);
            require(FluidIngredient.CODEC.parse(ops, stack(invalid, true)).error().isPresent(), "Accepted ingredient " + invalid);
        }
        for (String schema : List.of("2.5", "4294967298", "null", "\"2\"")) {
            var data = stack("1", false);
            data.add("schema", JsonParser.parseString(schema));
            require(FluidVolume.CODEC.parse(ops, data).error().isPresent(), "Accepted invalid schema " + schema);
        }
        require(FluidVolume.CODEC.parse(ops, stack("0", false)).getOrThrow().isEmpty(), "Lost empty volume");
        require(FluidIngredient.CODEC.parse(ops, stack("0", true)).error().isPresent(), "Accepted zero input");
        require(FluidTemplate.CODEC.parse(ops, stack("0", false)).error().isPresent(), "Accepted zero product");
        var legacy = JsonParser.parseString("{\"id\":\"minecraft:water\",\"amount\":50}").getAsJsonObject();
        require(FluidVolume.CODEC.parse(ops, legacy).getOrThrow().amount() == 4050, "Changed legacy mB");
        legacy.addProperty("amount", Long.MAX_VALUE / 81);
        require(FluidIngredient.LEGACY_CODEC.parse(ops, legacy).getOrThrow().amount() == (Long.MAX_VALUE / 81) * 81,
            "Lost largest representable mB quantity");
        legacy.addProperty("amount", Long.MAX_VALUE / 81 + 1);
        require(FluidVolume.CODEC.parse(ops, legacy).error().isPresent(), "Overflowed legacy mB");
        test.succeed();
    }

    @GameTest
    public void exactDropletsSurviveJsonNbtAndWire(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var json = registries.createSerializationContext(JsonOps.INSTANCE);
        var nbt = registries.createSerializationContext(NbtOps.INSTANCE);
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
        try {
            for (long amount : new long[]{1, ABOVE_DOUBLE_PRECISION, Long.MAX_VALUE}) {
                var volume = FluidVolume.CODEC.parse(json, stack(Long.toString(amount), false)).getOrThrow();
                var ingredient = FluidIngredient.CODEC.parse(json, stack(Long.toString(amount), true)).getOrThrow();
                require(volume.amount() == amount && ingredient.amount() == amount, "Rounded JSON quantity " + amount);
                var volumeTag = (CompoundTag) FluidVolume.CODEC.encodeStart(nbt, volume).getOrThrow();
                var ingredientTag = FluidIngredient.CODEC.encodeStart(nbt, ingredient).getOrThrow();
                require(volumeTag.get("schema") instanceof IntTag && volumeTag.get("amount") instanceof LongTag,
                    "Changed fluid NBT field types");
                require(FluidVolume.CODEC.parse(nbt, volumeTag).getOrThrow().equals(volume)
                    && FluidIngredient.CODEC.parse(nbt, ingredientTag).getOrThrow().amount() == amount, "Rounded NBT " + amount);
                FluidVolume.STREAM_CODEC.encode(buffer, volume);
                FluidIngredient.STREAM_CODEC.encode(buffer, ingredient);
                require(FluidVolume.STREAM_CODEC.decode(buffer).equals(volume)
                    && FluidIngredient.STREAM_CODEC.decode(buffer).amount() == amount && !buffer.isReadable(), "Rounded wire " + amount);
            }
        } finally {
            buffer.release();
        }
        test.succeed();
    }

    @GameTest
    public void legacyTankCapacityAndContentsRejectFractionalNbtAtomically(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var tag = new CompoundTag();
        tag.putString("id", "minecraft:water");
        tag.putInt("amount", 50);
        tag.putLong("capacity", 1000);
        var tank = StandardTank.variableCapacity(1);
        tank.readFromNBT(registries, tag);
        require(tank.getAmount() == 4050 && tank.getCapacity() == 81000, "Old tank amounts were not mB");
        var saved = tank.writeToNBT(registries, new CompoundTag());
        var copy = StandardTank.variableCapacity(1);
        copy.readFromNBT(registries, saved);
        require(copy.getAmount() == tank.getAmount() && copy.getCapacity() == tank.getCapacity(), "Converted tank drifted");
        for (String field : List.of("amount", "capacity")) {
            for (double invalid : new double[]{1.5, -0.25, Double.NaN, Double.POSITIVE_INFINITY, 0x1.0p63}) {
                var broken = saved.copy();
                broken.putDouble(field, invalid);
                expectRejected(() -> tank.readFromNBT(registries, broken));
                require(tank.getAmount() == 4050 && tank.getCapacity() == 81000, "Invalid tank replaced existing contents");
            }
        }
        var value = saved.copy();
        value.putFloat("amount", 1.25f);
        var ops = registries.createSerializationContext(NbtOps.INSTANCE);
        require(FluidVolume.CODEC.parse(ops, value).error().isPresent(), "Accepted fractional float tag");
        value.putDouble("amount", Math.nextDown(0x1.0p63));
        require(FluidVolume.CODEC.parse(ops, value).getOrThrow().amount() == Long.MAX_VALUE - 1023,
            "Rounded exactly integral NBT double near the signed long limit");
        test.succeed();
    }

    @GameTest
    public void fluidRecipeBatchLimitsApplyBeforeMultiplication(GameTestHelper test) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var still = JsonParser.parseString("{\"type\":\"forestry:still\",\"processing_steps\":2}").getAsJsonObject();
        long limit = Long.MAX_VALUE / 2;
        still.add("fluid_ingredient", stack(Long.toString(limit), true));
        still.add("result_fluid", stack(Long.toString(limit), false));
        var recipe = (StillRecipe) Recipe.CODEC.parse(ops, still).getOrThrow();
        require(recipe.getFluidIngredient().amount() == limit && recipe.getOutput().amount() == limit, "Rounded batch boundary");
        for (var field : List.of("fluid_ingredient", "result_fluid")) {
            var oversized = still.deepCopy();
            oversized.getAsJsonObject(field).addProperty("amount", limit + 1);
            require(Recipe.CODEC.parse(ops, oversized).error().isPresent(), "Accepted overflowing " + field);
        }
        var fermenter = JsonParser.parseString("""
            {"type":"forestry:fermenter","result_amount_multiplier":1.5,"result_fluid":"forestry:biomass",
             "fluid_ingredient":{"ingredient":{"fluid":"minecraft:water"}}}
            """).getAsJsonObject();
        for (String invalid : List.of("1.5", "4294967297", "0", "-1")) {
            still.add("processing_steps", JsonParser.parseString(invalid));
            fermenter.add("fermentation_value", JsonParser.parseString(invalid));
            require(Recipe.CODEC.parse(ops, still).error().isPresent(), "Accepted still steps " + invalid);
            require(Recipe.CODEC.parse(ops, fermenter).error().isPresent(), "Accepted fermentation value " + invalid);
        }
        var huge = FluidVolume.milliBuckets(Fluids.WATER, 1).withAmount(limit + 1);
        expectRejected(() -> new StillRecipe(Identifier.parse("example:overflow"), 2, huge, huge));
        var buffer = new RegistryFriendlyByteBuf(Unpooled.buffer(), test.getLevel().registryAccess());
        try {
            buffer.writeBoolean(false); // absent legacy ID
            buffer.writeVarInt(2);
            FluidIngredient.STREAM_CODEC.encode(buffer, FluidIngredient.of(huge));
            FluidVolume.STREAM_CODEC.encode(buffer, huge);
            expectRejected(() -> StillRecipe.SERIALIZER.streamCodec().decode(buffer));
        } finally {
            buffer.release();
        }
        test.succeed();
    }

    private static void expectRejected(Runnable action) {
        try {
            action.run();
            throw new AssertionError("Accepted an invalid fluid quantity");
        } catch (IllegalArgumentException | IllegalStateException expected) {
            // JSON and NBT decoding surface DataResult errors. Direct construction checks the same bounds.
        }
    }
}
