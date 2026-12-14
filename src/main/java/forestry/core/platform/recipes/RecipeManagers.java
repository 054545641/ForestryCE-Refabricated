package forestry.core.platform.recipes;

import forestry.api.core.machines.IForestryRecipe;
import forestry.core.platform.data.LogicalData;
import forestry.core.platform.registration.FeatureRecipeType;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeType;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Recipes are scoped to the logical side and replaced only after a successful reload/synchronization. */
public final class RecipeManagers {
    private record Snapshot(RecipeMap recipes, Map<Identifier, List<RecipeHolder<?>>> aliases, int revision) {}
    private static final LogicalData<Snapshot> CURRENT = new LogicalData<>(new Snapshot(RecipeMap.EMPTY, Map.of(), 0));
    public static void initialize() {
        ServerLifecycleEvents.SERVER_STARTING.register(server -> replace(RecipeMap.create(server.getRecipeManager().getRecipes())));
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resources, success) -> {
            if (success) replace(RecipeMap.create(server.getRecipeManager().getRecipes()));
        });
    }
    public static RecipeMap getRecipeMap() { return CURRENT.get().recipes(); }
    public static void replace(RecipeMap map) {
        var aliases = new HashMap<Identifier, List<RecipeHolder<?>>>();
        for (var holder : map.values()) {
            if (holder.value() instanceof IForestryRecipe recipe && !holder.id().identifier().equals(recipe.getId())) {
                aliases.computeIfAbsent(recipe.getId(), ignored -> new ArrayList<>()).add(holder);
            }
        }
        CURRENT.set(new Snapshot(map, aliases, getRecipeReloads() + 1));
    }
    public static int getRecipeReloads() { return CURRENT.get().revision(); }
    public static void invalidateCaches() {
        var current = CURRENT.get();
        CURRENT.set(new Snapshot(current.recipes(), current.aliases(), current.revision() + 1));
    }

    /** An old embedded ID may have multiple owners. A saved path must never fall back to an alias. */
    @Nullable
    public static RecipeHolder<?> resolveSaved(String saved, boolean pathKey, RecipeType<?>... types) {
        var id = Identifier.tryParse(saved);
        if (id == null) return null;
        var snapshot = CURRENT.get();
        var match = snapshot.recipes().byKey(ResourceKey.create(Registries.RECIPE, id));
        if (match != null && !accepts(match, types)) return null;
        if (!pathKey) {
            for (var alias : snapshot.aliases().getOrDefault(id, List.of())) {
                if (!accepts(alias, types)) continue;
                if (match != null) return null;
                match = alias;
            }
        }
        return match;
    }

    @Nullable
    @SuppressWarnings("unchecked") // The lookup accepts only holders whose RecipeType is exactly type.type().
    public static <R extends IForestryRecipe> RecipeHolder<R> resolveSaved(String saved, boolean pathKey, FeatureRecipeType<R> type) {
        return (RecipeHolder<R>) resolveSaved(saved, pathKey, type.type());
    }

    private static boolean accepts(RecipeHolder<?> holder, RecipeType<?>[] types) {
        for (var type : types) if (holder.value().getType() == type) return true;
        return false;
    }
}
