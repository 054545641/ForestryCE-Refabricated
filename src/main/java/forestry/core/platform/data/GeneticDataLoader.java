package forestry.core.platform.data;

import com.google.gson.*;
import com.mojang.serialization.Codec;
import com.mojang.serialization.JsonOps;
import forestry.api.IForestryApi;
import forestry.api.apiculture.*;
import forestry.api.apiculture.genetics.IBeeEffect;
import forestry.apiimpl.GeneticManager;
import forestry.apiculture.bees.genetics.*;
import forestry.core.engine.genetics.*;
import forestry.core.engine.genetics.mutations.MutationRecipe;
import forestry.core.features.GeneticsRecipeTypes;
import forestry.core.platform.network.packets.PacketPlatformSnapshot;
import net.fabricmc.fabric.api.resource.v1.*;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeMap;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Stages definitions in the reload-owned store; runtime publication only happens after a successful reload. */
public final class GeneticDataLoader implements PreparableReloadListener {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("forestry", "genetic_data");
    public static final DataResourceStore.Key<Definitions> KEY = new DataResourceStore.Key<>();
    public static final List<String> FOLDERS = List.of("taxon", "flower_type", "bee_effect", "bee_jubilance", "bee_species", "tree_species", "mutations");
    private static final Map<String, Extension<?>> EXTENSIONS = new LinkedHashMap<>();
    private static final List<Runnable> AFTER_PROJECTION = new ArrayList<>();
    public static void afterProjection(Runnable builder) { AFTER_PROJECTION.add(Objects.requireNonNull(builder)); }
    private static final List<Runnable> AFTER_APPLY = new ArrayList<>();
    public static void afterApply(Runnable listener) { AFTER_APPLY.add(Objects.requireNonNull(listener)); }
    public record Extension<T>(java.util.function.Supplier<Codec<T>> codec, java.util.function.Consumer<Map<Identifier, T>> publish) {}
    public record ExtensionValues<T>(Extension<T> extension, Map<Identifier, T> values) { void apply() { extension.publish.accept(values); } }
    public static <T> void registerFolder(String folder, java.util.function.Supplier<Codec<T>> codec, java.util.function.Consumer<Map<Identifier, T>> publish) {
        if (FOLDERS.contains(folder) || EXTENSIONS.putIfAbsent(folder, new Extension<>(codec, publish)) != null) throw new IllegalArgumentException("Duplicate genetic folder " + folder);
    }
    private static List<String> folders() { var folders = new ArrayList<>(FOLDERS); folders.addAll(EXTENSIONS.keySet()); return List.copyOf(folders); }
    public record Definitions(Map<Identifier, TaxonDefinition> taxa, Map<Identifier, IFlowerType> flowers,
            Map<Identifier, IBeeEffect> effects, Map<Identifier, IBeeJubilance> jubilances, Map<Identifier, BeeSpeciesDefinition> bees,
            Map<Identifier, forestry.arboriculture.trees.genetics.TreeSpeciesDefinition> trees,
            Map<Identifier, MutationRecipe> mutations, List<ExtensionValues<?>> extensions, JsonObject wire, LogicalData.Update prepared) {
        Definitions withPrepared(LogicalData.Update update) { return new Definitions(taxa, flowers, effects, jubilances, bees, trees, mutations, extensions, wire, update); }
    }
    @Override public CompletableFuture<Void> reload(SharedState state, Executor prepare, PreparationBarrier barrier, Executor apply) {
        return CompletableFuture.supplyAsync(() -> {
            JsonObject root = new JsonObject();
            for (String folder : folders()) {
                // The ordered recipe listener already handled pack overrides and Fabric load conditions.
                if (folder.equals("mutations")) continue;
                JsonObject definitions = new JsonObject();
                state.resourceManager().listResources(folder, path -> path.getPath().endsWith(".json")).entrySet().stream()
                    .sorted(Map.Entry.comparingByKey()).forEach(entry -> {
                        try (var input = entry.getValue().open()) {
                            byte[] bytes = input.readNBytes(DataMapLoader.MAX_DOCUMENT_BYTES + 1);
                            if (bytes.length > DataMapLoader.MAX_DOCUMENT_BYTES) throw new IllegalArgumentException("Genetic definition is too large");
                            var file = entry.getKey();
                            var id = file.withPath(file.getPath().substring(folder.length() + 1, file.getPath().length() - 5));
                            JsonObject json = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
                            definitions.add(id.toString(), json);
                        } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                    });
                root.add(folder, definitions);
            }
            return root;
        }, prepare).thenCompose(barrier::wait).thenAcceptAsync(root -> {
            var lookup = state.get(ResourceLoader.REGISTRY_LOOKUP_KEY);
            var mutations = loadedMutations(state.get(DataResourceLoader.RECIPE_MANAGER_KEY));
            root.add("mutations", new JsonObject());
            var store = state.get(DataResourceLoader.DATA_RESOURCE_STORE_KEY);
            var definitions = decode(root, lookup, true, mutations);
            // Use this reload's maps, not the ones still published on the running server.
            // Initial loading has no world config yet. Never borrow the last integrated world's settings.
            var maps = store.getOrThrow(DataMapLoader.KEY);
            if (LogicalData.server() == null) {
                new PacketPlatformSnapshot(maps.revision(), DataMapSync.encode(maps, lookup), new JsonObject(), definitions.wire()).validateSize();
            } else {
                PacketPlatformSnapshot.create(maps, definitions, lookup).validateSize();
            }
            store.put(KEY, definitions);
        }, apply);
    }
    public static Definitions decode(JsonObject root, HolderLookup.Provider lookup) {
        return decode(root, lookup, LogicalData.isServer(), parseMutations(root, lookup));
    }
    private static Definitions decode(JsonObject root, HolderLookup.Provider lookup, boolean serverSide, Map<Identifier, MutationRecipe> mutations) {
        if (!root.keySet().equals(new HashSet<>(folders()))) throw new IllegalArgumentException("Incompatible genetic definition set");
        var wire = root.deepCopy();
        var encoded = new JsonObject();
        var ops = lookup.createSerializationContext(JsonOps.INSTANCE);
        for (var entry : mutations.entrySet()) {
            var recipe = entry.getValue();
            recipe.bindHolder(entry.getKey());
            var json = Recipe.CODEC.encodeStart(ops, recipe).getOrThrow(error ->
                new IllegalArgumentException("Cannot serialize mutation " + entry.getKey() + ": " + error)).getAsJsonObject();
            // The P3.2 snapshot reader requires this field. Never add it to the canonical data pack.
            json.addProperty("id", recipe.getId().toString());
            encoded.add(entry.getKey().toString(), json);
        }
        wire.add("mutations", encoded);
        var definitions = new Definitions(parse(root, "taxon", TaxonDefinition.CODEC, lookup), parse(root, "flower_type", IFlowerType.CODEC, lookup),
            parse(root, "bee_effect", IBeeEffect.CODEC, lookup), parse(root, "bee_jubilance", IBeeJubilance.CODEC, lookup),
            parse(root, "bee_species", BeeSpeciesDefinition.codec(), lookup),
            parse(root, "tree_species", forestry.arboriculture.trees.genetics.TreeSpeciesDefinition.codec(), lookup),
            mutations, EXTENSIONS.entrySet().stream().<ExtensionValues<?>>map(entry -> decodeExtension(root, entry.getKey(), entry.getValue(), lookup)).toList(), wire, null);
        return definitions.withPrepared(LogicalData.prepare(serverSide, () -> project(definitions)));
    }
    private static <T> ExtensionValues<?> decodeExtension(JsonObject root, String folder, Extension<T> extension, HolderLookup.Provider lookup) {
        return new ExtensionValues<>(extension, parse(root, folder, extension.codec.get(), lookup));
    }
    private static Map<Identifier, MutationRecipe> loadedMutations(RecipeManager manager) {
        Map<Identifier, MutationRecipe> result = new TreeMap<>();
        for (var holder : manager.getRecipes()) {
            if (!(holder.value() instanceof MutationRecipe recipe)) continue;
            if (IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypeSafe(recipe.getSpeciesTypeId()) == null) continue;
            var key = holder.id().identifier();
            if (result.putIfAbsent(key, recipe) != null) throw new IllegalArgumentException("Duplicate mutation " + key);
        }
        if (result.size() > 16_384) throw new IllegalArgumentException("Too many mutations");
        return Collections.unmodifiableMap(result);
    }
    private static Identifier mutationSpeciesType(String type) {
        return switch (type) {
            case "forestry:bee_mutation" -> forestry.api.core.genetics.ForestrySpeciesTypes.BEE;
            case "forestry:tree_mutation" -> forestry.api.core.genetics.ForestrySpeciesTypes.TREE;
            case "forestry:butterfly_mutation" -> forestry.api.core.genetics.ForestrySpeciesTypes.BUTTERFLY;
            default -> null;
        };
    }

    /** Scan workers can run on either logical side. Only the active server owns the preceding reload. */
    public static boolean wasLoadedMutation(Identifier id) {
        var server = LogicalData.server();
        return server != null && ((DataResourceStore) server).getOrThrow(KEY).mutations().containsKey(id);
    }

    /** Optional species types may have a registered recipe serializer even when their module is absent. */
    public static boolean isEnabledMutation(JsonObject recipe) {
        if (!(recipe.get("type") instanceof JsonPrimitive type) || !type.isString()) return false;
        var species = mutationSpeciesType(type.getAsString());
        return species != null && IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypeSafe(species) != null;
    }

    private static Map<Identifier, MutationRecipe> parseMutations(JsonObject root, HolderLookup.Provider lookup) {
        var definitions = root.getAsJsonObject("mutations");
        if (definitions == null || definitions.size() > 16_384) throw new IllegalArgumentException("Invalid mutations");
        Map<Identifier, MutationRecipe> result = new TreeMap<>();
        definitions.entrySet().forEach(entry -> {
            String type = entry.getValue().getAsJsonObject().get("type").getAsString();
            Identifier speciesType = mutationSpeciesType(type);
            if (speciesType == null) throw new IllegalArgumentException("Unknown mutation type " + type);
            if (IForestryApi.INSTANCE.getGeneticManager().getSpeciesTypeSafe(speciesType) == null) return;
            var key = Identifier.parse(entry.getKey());
            var codec = Objects.requireNonNull(GeneticsRecipeTypes.forType(speciesType)).serializer().codec().codec();
            var recipe = codec.parse(lookup.createSerializationContext(JsonOps.INSTANCE), entry.getValue()).getOrThrow(error ->
                new IllegalArgumentException("Invalid mutation " + key + ": " + error));
            if (result.putIfAbsent(key, recipe) != null) throw new IllegalArgumentException("Duplicate mutation " + key);
        });
        return Collections.unmodifiableMap(result);
    }
    private static <T> Map<Identifier, T> parse(JsonObject root, String folder, Codec<T> codec, HolderLookup.Provider lookup) {
        var definitions = root.getAsJsonObject(folder);
        if (definitions == null || definitions.size() > 16_384) throw new IllegalArgumentException("Invalid genetic definitions: " + folder);
        Map<Identifier, T> result = new TreeMap<>();
        definitions.entrySet().forEach(entry -> result.put(Identifier.parse(entry.getKey()),
            codec.parse(lookup.createSerializationContext(JsonOps.INSTANCE), entry.getValue()).getOrThrow()));
        return Map.copyOf(result);
    }
    public static void apply(Definitions definitions) {
        // Native item components are bound after the resource-loader phase. Farm icons/soil stacks
        // can therefore only be constructed now, still inside the unpublished candidate.
        definitions.prepared().complete(() -> AFTER_PROJECTION.forEach(Runnable::run)).publish();
        AFTER_APPLY.forEach(Runnable::run);
    }
    private static void project(Definitions definitions) {
        ((GeneticManager) IForestryApi.INSTANCE.getGeneticManager()).applyDatapackTaxa(definitions.taxa().values());
        ((ForestryFlowerTypeManager) IForestryApi.INSTANCE.getFlowerTypeManager()).rebuild(definitions.flowers());
        ApicultureReloadHandler.rebuildBeeEffects(definitions.effects());
        ApicultureReloadHandler.rebuildJubilances(definitions.jubilances());
        ApicultureReloadHandler.rebuildSpecies(definitions.bees());
        forestry.arboriculture.trees.genetics.ArboricultureReloadHandler.rebuildTreeSpecies(definitions.trees());
        definitions.extensions().forEach(ExtensionValues::apply);
        var recipes = definitions.mutations().entrySet().stream().<RecipeHolder<?>>map(entry ->
            new RecipeHolder<>(ResourceKey.create(Registries.RECIPE, entry.getKey()), entry.getValue())).toList();
        GeneticsReloadHandler.rebuildMutations(RecipeMap.create(recipes));
    }
    public static void clearClient() {
        LogicalData.prepare(false, GeneticDataLoader::clearDomains).publish();
        AFTER_APPLY.forEach(Runnable::run);
    }
    private static void clearDomains() {
        ((GeneticManager) IForestryApi.INSTANCE.getGeneticManager()).applyDatapackTaxa(List.of());
        ((ForestryFlowerTypeManager) IForestryApi.INSTANCE.getFlowerTypeManager()).rebuild(Map.of());
        ApicultureReloadHandler.rebuildBeeEffects(Map.of());
        ApicultureReloadHandler.rebuildJubilances(Map.of());
        ApicultureReloadHandler.rebuildSpecies(Map.of());
        forestry.arboriculture.trees.genetics.ArboricultureReloadHandler.rebuildTreeSpecies(Map.of());
        EXTENSIONS.values().forEach(extension -> extension.publish.accept(Map.of()));
        GeneticsReloadHandler.rebuildMutations(RecipeMap.EMPTY);
        ((forestry.apiimpl.ForestryApiImpl) IForestryApi.INSTANCE).setFarmingManager(forestry.apiimpl.fake.FakeFarmingManager.INSTANCE);
    }
}
