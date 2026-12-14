package forestry.core.content.machines.recipes;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidTemplate;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.machines.ICarpenterRecipe;
import forestry.api.core.machines.IForestryRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.Level;

import javax.annotation.Nullable;
import java.util.Objects;
import java.util.Optional;

public class CarpenterRecipe extends MachineRecipe implements ICarpenterRecipe {
	private static final MapCodec<CarpenterRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		field(POSITIVE, "processing_steps", "time").forGetter(CarpenterRecipe::getPackagingTime),
		alias(FluidIngredient.CODEC.optionalFieldOf("fluid_ingredient"), "fluid_ingredient",
			net.minecraft.util.ExtraCodecs.optionalEmptyMap(FluidIngredient.LEGACY_CODEC).optionalFieldOf("liquid", Optional.empty()), "liquid").forGetter(recipe -> recipe.liquid),
		optionalSlot("box").forGetter(CarpenterRecipe::getBox),
		NestedCraftingRecipe.CARPENTER.forGetter(recipe -> recipe.grid)
	).apply(instance, CarpenterRecipe::new));
	private static final StreamCodec<RegistryFriendlyByteBuf, CarpenterRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, CarpenterRecipe::legacyId,
		ByteBufCodecs.VAR_INT, CarpenterRecipe::getPackagingTime,
		ByteBufCodecs.optional(FluidIngredient.STREAM_CODEC), recipe -> recipe.liquid,
		Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC, CarpenterRecipe::getBox,
		NestedCraftingRecipe.CARPENTER_STREAM, recipe -> recipe.grid,
		CarpenterRecipe::new
	);

	private final int packagingTime;
	private final Optional<FluidIngredient> liquid;
	private final Optional<Ingredient> box;
	private final NestedCraftingRecipe grid;

	public CarpenterRecipe(Identifier id, int packagingTime, FluidVolume liquid, Ingredient box, CraftingRecipe recipe, @Nullable ItemStack result) {
		this(id, packagingTime, liquid, Optional.of(box), recipe, result);
	}

	public CarpenterRecipe(Identifier id, int packagingTime, FluidVolume liquid, Optional<Ingredient> box, CraftingRecipe recipe, @Nullable ItemStack result) {
		this(id, packagingTime, liquid.isEmpty() ? Optional.empty() : Optional.of(FluidTemplate.from(liquid)),
			box, recipe, result == null || result.isEmpty() ? Optional.empty() : Optional.of(ItemStackTemplate.fromNonEmptyStack(result)));
	}

	public CarpenterRecipe(Identifier id, int packagingTime, Optional<FluidTemplate> liquid, Optional<Ingredient> box, CraftingRecipe recipe, Optional<ItemStackTemplate> result) {
		this(Optional.of(id), packagingTime, liquid.map(FluidIngredient::of), box, new NestedCraftingRecipe(recipe, result));
	}

	private CarpenterRecipe(Optional<Identifier> id, int packagingTime, Optional<FluidIngredient> liquid, Optional<Ingredient> box, NestedCraftingRecipe grid) {
		super(id);
		this.packagingTime = packagingTime;
		this.liquid = Objects.requireNonNull(liquid);
		this.box = Objects.requireNonNull(box);
		this.grid = Objects.requireNonNull(grid);
	}

	@Override
	public int getPackagingTime() {
		return this.packagingTime;
	}

	@Override
	public Optional<Ingredient> getBox() {
		return this.box;
	}

	@Override
	public FluidIngredient getFluidIngredient() {
		return this.liquid.orElse(FluidIngredient.EMPTY);
	}

	@Override
	public FluidVolume getInputFluid() {
		return getFluidIngredient().representative();
	}

	@Override
	public CraftingRecipe getCraftingGridRecipe() {
		return this.grid.recipe();
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return this.grid.result();
	}

	Optional<ItemStack> getOptionalResult() {
		return this.grid.override().map(ItemStackTemplate::create);
	}

	@Override
	public boolean matches(FluidVolume fluid, ItemStack boxStack, Container craftingInventory, Level level) {
		if (this.liquid.isPresent() && !this.liquid.get().test(fluid)) return false;
		if (this.box.isPresent() && !this.box.get().test(boxStack)) return false;
		return this.grid.recipe().matches(FakeCraftingInventory.of(craftingInventory), level);
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.CARPENTER.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.CARPENTER.type();
	}

	public static final RecipeSerializer<CarpenterRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
