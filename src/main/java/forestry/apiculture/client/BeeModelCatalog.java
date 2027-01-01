package forestry.apiculture.client;

import forestry.api.core.genetics.ILifeStage;
import forestry.apiculture.models.ModelBee;
import net.fabricmc.fabric.api.client.model.loading.v1.ExtraModelKey;
import net.fabricmc.fabric.api.client.model.loading.v1.FabricModelManager;
import net.fabricmc.fabric.api.client.model.loading.v1.PreparableModelLoadingPlugin;
import net.fabricmc.fabric.api.client.model.loading.v1.UnbakedExtraModel;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Each reload owns its own model index, independent of the species currently loaded by the server. */
public final class BeeModelCatalog implements UnbakedExtraModel<BeeModelCatalog> {
    private static final FileToIdConverter FILES = FileToIdConverter.json("models/item/bees");
    private static final ExtraModelKey<BeeModelCatalog> KEY = ExtraModelKey.create(() -> "Forestry bee item models");

    private final Map<ILifeStage, Identifier> defaults;
    private final Map<ILifeStage, Map<Identifier, Identifier>> custom;
    private final Map<ILifeStage, Map<Identifier, Identifier>> overrides = new IdentityHashMap<>();

    BeeModelCatalog(Map<ILifeStage, Identifier> defaults, Map<ILifeStage, Map<Identifier, Identifier>> custom) {
        this.defaults = new IdentityHashMap<>(defaults);
        this.custom = new IdentityHashMap<>();
        custom.forEach((stage, models) -> this.custom.put(stage, Map.copyOf(models)));
    }

    public void register() {
        PreparableModelLoadingPlugin.register(
            (state, executor) -> CompletableFuture.supplyAsync(() -> discover(state.resourceManager()), executor),
            (catalog, context) -> {
                // Extra models contribute dependencies before item baking and are published only on successful apply.
                context.addModel(KEY, catalog);
                context.modifyItemModelBeforeBake().register((model, bake) ->
                    model instanceof ModelBee bee ? new ModelBee(bee.stage(), catalog) : model);
            });
    }

    private BeeModelCatalog discover(ResourceManager resources) {
        var catalog = new BeeModelCatalog(defaults, custom);
        for (Identifier file : FILES.listMatchingResources(resources).keySet()) {
            Identifier id = FILES.fileToId(file);
            String path = id.getPath();
            int separator = path.lastIndexOf('/');
            if (separator <= 0) continue;
            String stageName = path.substring(separator + 1);
            for (var stage : defaults.keySet()) {
                if (stage.getSerializedName().equals(stageName)) {
                    Identifier species = id.withPath(path.substring(0, separator));
                    catalog.overrides.computeIfAbsent(stage, ignored -> new HashMap<>()).put(species, id.withPrefix("item/bees/"));
                }
            }
        }
        return catalog;
    }

    BeeModelCatalog active() {
        var client = Minecraft.getInstance();
        if (client == null) return this;
        var manager = (FabricModelManager) client.getModelManager();
        var catalog = manager == null ? null : manager.getModel(KEY);
        return catalog == null ? this : catalog;
    }

    @Override public void resolveDependencies(Resolver resolver) {
        for (var stage : defaults.keySet()) getAllModelLocations(stage).forEach(resolver::markDependency);
    }

    @Override public BeeModelCatalog bake(ModelBaker baker) { return this; }

    public Identifier getDefaultModelLocation(ILifeStage stage) {
        return Objects.requireNonNull(defaults.get(stage), () -> "Missing bee model for stage " + stage.getSerializedName());
    }

    public Identifier getModelLocation(ILifeStage stage, Identifier species) {
        var pack = overrides.getOrDefault(stage, Map.of()).get(species);
        if (pack != null) return pack;
        var registered = custom.getOrDefault(stage, Map.of()).get(species);
        return registered != null ? registered : getDefaultModelLocation(stage);
    }

    public Set<Identifier> getAllModelLocations(ILifeStage stage) {
        var result = new LinkedHashSet<Identifier>();
        if (defaults.containsKey(stage)) result.add(defaults.get(stage));
        result.addAll(custom.getOrDefault(stage, Map.of()).values());
        result.addAll(overrides.getOrDefault(stage, Map.of()).values());
        return result;
    }
}
