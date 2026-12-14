package forestry.api.core.fluids;

import com.mojang.serialization.Codec;
import forestry.api.core.RecipeCodecs;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidConstants;
import net.fabricmc.fabric.api.transfer.v1.fluid.FluidVariant;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** An exact fluid variant or a live tag and required component patch. Amounts are in droplets. */
public final class FluidIngredient {
    private record Selector(Optional<Fluid> fluid, Optional<TagKey<Fluid>> tag, DataComponentPatch components) {
        private boolean valid() {
            return fluid.isPresent() != tag.isPresent() && fluid.filter(f -> f == Fluids.EMPTY).isEmpty();
        }

        private static final Codec<Selector> CODEC = RecordCodecBuilder.<Selector>create(instance -> instance.group(
            RecipeCodecs.optional("fluid", BuiltInRegistries.FLUID.byNameCodec()).forGetter(Selector::fluid),
            RecipeCodecs.optional("tag", TagKey.codec(Registries.FLUID)).forGetter(Selector::tag),
            RecipeCodecs.optional("components", DataComponentPatch.CODEC, DataComponentPatch.EMPTY).forGetter(Selector::components)
        ).apply(instance, Selector::new)).validate(selector -> selector.valid() ? DataResult.success(selector)
            : DataResult.error(() -> "Expected exactly one of ingredient.fluid or ingredient.tag"));

        private static final StreamCodec<RegistryFriendlyByteBuf, Selector> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.optional(ByteBufCodecs.registry(Registries.FLUID)), Selector::fluid,
            ByteBufCodecs.optional(Identifier.STREAM_CODEC.map(id -> TagKey.create(Registries.FLUID, id), TagKey::location)), Selector::tag,
            DataComponentPatch.STREAM_CODEC, Selector::components, Selector::new
        );
    }

    private record Encoded(int schema, String unit, Optional<Long> amount, Selector ingredient) {
        private DataResult<FluidIngredient> decode() {
            try {
                long droplets;
                // An unsized ingredient requires one bucket in either representation.
                if (schema == 1 && unit.equals("mB")) droplets = FluidUnits.fromMilliBuckets(amount.orElse(1000L));
                else if (schema == 2 && unit.equals("droplet")) droplets = amount.orElse(FluidConstants.BUCKET);
                else return DataResult.error(() -> "Unsupported fluid ingredient schema/unit " + schema + "/" + unit);
                return DataResult.success(new FluidIngredient(ingredient, droplets));
            } catch (IllegalArgumentException | ArithmeticException error) {
                return DataResult.error(() -> "Invalid fluid ingredient amount: " + error.getMessage());
            }
        }
    }

    public static final Codec<FluidIngredient> CODEC = RecordCodecBuilder.<Encoded>create(instance -> instance.group(
        RecipeCodecs.optional("schema", FluidUnits.POSITIVE_INT, 1).forGetter(Encoded::schema),
        RecipeCodecs.optional("unit", Codec.STRING, "mB").forGetter(Encoded::unit),
        RecipeCodecs.optional("amount", FluidUnits.AMOUNT).forGetter(Encoded::amount),
        Selector.CODEC.fieldOf("ingredient").forGetter(Encoded::ingredient)
    ).apply(instance, Encoded::new)).comapFlatMap(Encoded::decode,
        value -> new Encoded(2, "droplet", Optional.of(value.amount), value.selector));

    public static final Codec<FluidIngredient> LEGACY_CODEC = FluidTemplate.CODEC.xmap(FluidIngredient::of,
        value -> FluidTemplate.from(value.representative()));

    public static final StreamCodec<RegistryFriendlyByteBuf, FluidIngredient> STREAM_CODEC = StreamCodec.composite(
        Selector.STREAM_CODEC, ingredient -> ingredient.selector,
        ByteBufCodecs.VAR_LONG, FluidIngredient::amount, FluidIngredient::new
    );

    /** No fluid is required. A tag with no current members is still a required input. */
    public static final FluidIngredient EMPTY = new FluidIngredient();
    private final Selector selector;
    private final long amount;

    private FluidIngredient() {
        selector = new Selector(Optional.empty(), Optional.empty(), DataComponentPatch.EMPTY);
        amount = 0;
    }

    private FluidIngredient(Selector selector, long amount) {
        if (!selector.valid() || amount <= 0) throw new IllegalArgumentException("Invalid fluid selector or non-positive amount");
        this.selector = selector;
        this.amount = amount;
    }

    public static FluidIngredient of(FluidTemplate value) {
        return new FluidIngredient(new Selector(Optional.of(value.fluid()), Optional.empty(), value.components()), value.amount());
    }

    public static FluidIngredient of(FluidVolume value) {
        return value.isEmpty() ? EMPTY : of(FluidTemplate.from(value));
    }

    public long amount() { return amount; }
    public boolean isEmpty() { return amount == 0; }

    private FluidVolume volume(Fluid fluid) {
        return new FluidVolume(FluidVariant.of(fluid, selector.components), amount);
    }

    public List<FluidVolume> candidates() {
        if (isEmpty()) return List.of();
        if (selector.fluid.isPresent()) return List.of(volume(selector.fluid.get()));
        var values = new ArrayList<FluidVolume>();
        for (var holder : BuiltInRegistries.FLUID.getTagOrEmpty(selector.tag.orElseThrow())) {
            if (holder.value() != Fluids.EMPTY) values.add(volume(holder.value()));
        }
        return List.copyOf(values);
    }

    /** Compatibility view for callers that can display only one stack. */
    public FluidVolume representative() {
        return candidates().stream().findFirst().orElse(FluidVolume.EMPTY);
    }

    public boolean matchesVariant(FluidVolume actual) {
        if (isEmpty() || actual.isEmpty()) return false;
        boolean member = selector.fluid.isPresent() ? selector.fluid.get() == actual.getFluid()
            : actual.typeHolder().is(selector.tag.orElseThrow());
        return member && FluidVariant.of(actual.getFluid(), selector.components).equals(actual.variant());
    }

    public boolean test(FluidVolume actual) {
        return actual.amount() >= amount && matchesVariant(actual);
    }

    /** Select the real variant for simulation or extraction. The caller controls batch sizing. */
    public FluidVolume resolve(FluidVolume actual) {
        return matchesVariant(actual) ? actual.withAmount(amount) : FluidVolume.EMPTY;
    }
}
