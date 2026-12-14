package forestry.core.content.machines.recipes;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import forestry.api.core.fluids.FluidIngredient;
import forestry.api.core.fluids.FluidTemplate;
import forestry.api.core.fluids.FluidVolume;
import forestry.api.core.machines.IFabricatorRecipe;
import forestry.api.core.machines.IForestryRecipe;
import forestry.core.content.machines.features.FactoryRecipeTypes;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipe;
import net.minecraft.world.level.Level;

import java.util.Objects;
import java.util.Optional;

public class FabricatorRecipe extends MachineRecipe implements IFabricatorRecipe {
	private static final MapCodec<FabricatorRecipe> CODEC = RecordCodecBuilder.mapCodec(instance -> instance.group(
		LEGACY_ID.forGetter(recipe -> Optional.empty()),
		optionalSlot("plan").forGetter(FabricatorRecipe::getPlan),
		field(FluidIngredient.CODEC, "fluid_ingredient", FluidIngredient.LEGACY_CODEC, "molten").forGetter(FabricatorRecipe::getFluidIngredient),
		NestedCraftingRecipe.FABRICATOR.forGetter(FabricatorRecipe::getCraftingRecipe)
	).apply(instance, FabricatorRecipe::new));
	private static final StreamCodec<RegistryFriendlyByteBuf, FabricatorRecipe> STREAM_CODEC = StreamCodec.composite(
		WIRE_ID, FabricatorRecipe::legacyId,
		Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC, FabricatorRecipe::getPlan,
		FluidIngredient.STREAM_CODEC, FabricatorRecipe::getFluidIngredient,
		NestedCraftingRecipe.GRID_STREAM, FabricatorRecipe::getCraftingRecipe,
		FabricatorRecipe::new
	);

	private final Optional<Ingredient> plan;
	private final FluidIngredient molten;
	private final CraftingRecipe recipe;

	public FabricatorRecipe(Identifier id, Ingredient plan, FluidVolume resultFluid, ShapedRecipe recipe) {
		this(id, plan, FluidTemplate.from(resultFluid), recipe);
	}

	public FabricatorRecipe(Identifier id, Ingredient plan, FluidTemplate resultFluid, ShapedRecipe recipe) {
		this(id, Optional.of(plan), resultFluid, recipe);
	}

	public FabricatorRecipe(Identifier id, Optional<Ingredient> plan, FluidVolume resultFluid, ShapedRecipe recipe) {
		this(id, plan, FluidTemplate.from(resultFluid), recipe);
	}

	public FabricatorRecipe(Identifier id, Optional<Ingredient> plan, FluidTemplate resultFluid, ShapedRecipe recipe) {
		this(Optional.of(id), plan, FluidIngredient.of(resultFluid), recipe);
	}

	private FabricatorRecipe(Optional<Identifier> id, Optional<Ingredient> plan, FluidIngredient molten, CraftingRecipe recipe) {
		super(id);
		this.plan = Objects.requireNonNull(plan);
		this.molten = Objects.requireNonNull(molten);
		this.recipe = Objects.requireNonNull(recipe);
	}

	@Override
	public Optional<Ingredient> getPlan() {
		return this.plan;
	}

	@Override
	public FluidIngredient getFluidIngredient() {
		return this.molten;
	}

	@Override
	public FluidVolume getResultFluid() {
		return this.molten.representative();
	}

	@Override
	public ShapedRecipe getCraftingGridRecipe() {
		if (this.recipe instanceof ShapedRecipe shaped) return shaped;
		throw new UnsupportedOperationException("Shapeless fabricator recipe: use getCraftingRecipe()");
	}

	@Override
	public CraftingRecipe getCraftingRecipe() {
		return this.recipe;
	}

	@Override
	public boolean matches(Level level, FluidVolume liquid, ItemStack stack, Container inventory) {
		return this.molten.test(liquid) && Ingredient.testOptionalIngredient(this.plan, stack)
			&& this.recipe.matches(FakeCraftingInventory.of(inventory), level);
	}

	@Override
	public ItemStack getResultItem(HolderLookup.Provider lookupProvider) {
		return this.recipe.assemble(CraftingInput.EMPTY);
	}

	@Override
	public RecipeSerializer<? extends IForestryRecipe> getSerializer() {
		return FactoryRecipeTypes.FABRICATOR.serializer();
	}

	@Override
	public RecipeType<? extends IForestryRecipe> getType() {
		return FactoryRecipeTypes.FABRICATOR.type();
	}

	public static final RecipeSerializer<FabricatorRecipe> SERIALIZER = new RecipeSerializer<>(CODEC, STREAM_CODEC);
}
