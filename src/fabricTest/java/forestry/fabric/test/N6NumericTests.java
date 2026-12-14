package forestry.fabric.test;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import forestry.api.core.machines.CountedIngredient;
import forestry.apiculture.recipes.HygroregulatorRecipe;
import forestry.core.content.machines.recipes.SmelterRecipe;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;

import java.util.List;

import static forestry.fabric.test.F1RegistrationTests.require;

/** Exercise the actual recipe codecs independently of the converter's JSON fixtures. */
public final class N6NumericTests {
    @GameTest
    public void alloyChecksOriginalTokensBeforeNarrowing(GameTestHelper test) {
        var ops = test.getLevel().registryAccess().createSerializationContext(JsonOps.INSTANCE);
        var codec = SmelterRecipe.SERIALIZER.codec().codec();
        var input = JsonParser.parseString("""
            {"ingredients":[{"ingredient":"minecraft:iron_ingot","count":1}],
             "result":{"ingredient":"minecraft:emerald","count":99},"processing_steps":1}
            """).getAsJsonObject();
        for (String token : List.of("99.9", "1.0000000000000000001", "4294967297", "-4294967295",
                "18446744073709551617", "1e100", "true", "\"1\"", "null")) {
            var number = JsonParser.parseString(token);
            var steps = input.deepCopy();
            steps.add("processing_steps", number);
            require(codec.parse(ops, steps).isError(), "Narrowed processing_steps: " + token);
            var ingredients = input.deepCopy();
            ingredients.getAsJsonArray("ingredients").get(0).getAsJsonObject().add("count", number);
            require(codec.parse(ops, ingredients).isError(), "Narrowed input count: " + token);
            var result = input.deepCopy();
            result.getAsJsonObject("result").add("count", number);
            require(codec.parse(ops, result).isError(), "Narrowed result count: " + token);
        }
        input.add("processing_steps", JsonParser.parseString("1.0e1"));
        var valid = codec.parse(ops, input).getOrThrow();
        require(valid.getProcessingTime() == 10 && valid.getOutput().getCount() == 99,
            "Exact integral notation or the legal maximum changed");
        test.succeed();
    }

    @GameTest
    public void savedNumberWidthsAndSignedClimateStepsRemainExact(GameTestHelper test) {
        var registries = test.getLevel().registryAccess();
        var nbt = registries.createSerializationContext(NbtOps.INSTANCE);
        var counted = CountedIngredient.NESTED_CODEC;
        var input = new CountedIngredient(Ingredient.of(Items.IRON_INGOT), Integer.MAX_VALUE);
        var tag = (CompoundTag) counted.encodeStart(nbt, input).getOrThrow();
        require(tag.get("count") instanceof IntTag && counted.parse(nbt, tag).getOrThrow().count() == Integer.MAX_VALUE,
            "Input count lost its NBT type or range");
        tag.putLong("count", 4294967297L);
        require(counted.parse(nbt, tag).isError(), "Wrapped a long NBT count");
        tag.putDouble("count", 1.5);
        require(counted.parse(nbt, tag).isError(), "Truncated a fractional NBT count");

        var codec = HygroregulatorRecipe.SERIALIZER.codec().codec();
        var recipe = codec.parse(registries.createSerializationContext(JsonOps.INSTANCE), JsonParser.parseString("""
            {"retain_time":0,"humidity_steps":-128,"temperature_steps":127,
             "input_fluid":{"amount":5,"ingredient":{"fluid":"minecraft:water"}}}
            """)).getOrThrow();
        var saved = (CompoundTag) codec.encodeStart(nbt, recipe).getOrThrow();
        require(saved.get("retain_time") instanceof IntTag && saved.get("humidity_steps") instanceof ByteTag
            && saved.get("temperature_steps") instanceof ByteTag, "Climate NBT widths changed");
        var copy = codec.parse(nbt, saved).getOrThrow();
        require(copy.getHumiditySteps() == -128 && copy.getTemperatureSteps() == 127
            && copy.getRetainTime() == 0, "Lost the signed climate bounds or zero duration");
        saved.putInt("humidity_steps", 128);
        require(codec.parse(nbt, saved).isError(), "Wrapped a climate step");
        saved.putByte("humidity_steps", (byte) -128);
        saved.putDouble("temperature_steps", -1.5);
        require(codec.parse(nbt, saved).isError(), "Truncated a negative climate step");
        test.succeed();
    }
}
