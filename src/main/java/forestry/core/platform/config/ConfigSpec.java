package forestry.core.platform.config;

import com.google.gson.*;
import net.minecraft.resources.Identifier;
import org.apache.commons.lang3.tuple.Pair;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/** Typed Forestry configuration with atomic validation and a separate, temporary server override. */
public final class ConfigSpec {
    private final Map<String, Value<?>> definitions;
    private final AtomicReference<Map<String, Object>> local;
    private volatile Map<String, Object> remote;
    private ConfigSpec(Map<String, Value<?>> definitions) {
        this.definitions = Map.copyOf(definitions);
        var defaults = new LinkedHashMap<String, Object>();
        definitions.forEach((key, value) -> { value.owner = this; defaults.put(key, value.fallback); });
        this.local = new AtomicReference<>(Map.copyOf(defaults));
    }
    public static abstract class Value<T> {
        private ConfigSpec owner;
        protected final String key;
        private final T fallback;
        private Value(String key, T fallback) { this.key = key; this.fallback = fallback; }
        @SuppressWarnings("unchecked") public T get() {
            var current = forestry.core.platform.data.LogicalData.isServer() ? null : owner.remote;
            return (T) (current == null ? owner.local.get() : current).get(key);
        }
        public void set(T value) {
            T checked = decode(new Gson().toJsonTree(value));
            owner.local.updateAndGet(before -> { var next = new LinkedHashMap<>(before); next.put(key, checked); return Map.copyOf(next); });
        }
        protected abstract T decode(JsonElement json);
    }
    public static final class BooleanValue extends Value<Boolean> {
        private BooleanValue(String key, boolean fallback) { super(key, fallback); }
        @Override protected Boolean decode(JsonElement json) {
            if (!json.isJsonPrimitive() || !json.getAsJsonPrimitive().isBoolean()) throw new IllegalArgumentException("Expected a boolean config value");
            return json.getAsBoolean();
        }
    }
    public static final class IntValue extends Value<Integer> {
        private final int min, max;
        private IntValue(String key, int fallback, int min, int max) { super(key, fallback); this.min = min; this.max = max; }
        @Override protected Integer decode(JsonElement json) {
            if (!json.isJsonPrimitive() || !json.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Expected an integer config value");
            int value = json.getAsBigDecimal().intValueExact();
            if (value < min || value > max) throw new IllegalArgumentException("Config value outside " + min + ".." + max);
            return value;
        }
    }
    public static final class DoubleValue extends Value<Double> {
        private final double min, max;
        private DoubleValue(String key, double fallback, double min, double max) { super(key, fallback); this.min = min; this.max = max; }
        @Override protected Double decode(JsonElement json) {
            if (!json.isJsonPrimitive() || !json.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException("Expected a numeric config value");
            double value = json.getAsDouble();
            if (!Double.isFinite(value) || value < min || value > max) throw new IllegalArgumentException("Config value outside " + min + ".." + max);
            return value;
        }
    }
    public static final class NamespaceListValue extends Value<List<String>> {
        private NamespaceListValue(String key, List<String> fallback) { super(key, List.copyOf(fallback)); }
        @Override protected List<String> decode(JsonElement json) {
            if (!json.isJsonArray()) throw new IllegalArgumentException("Expected a namespace array for " + key);
            var result = new LinkedHashSet<String>();
            var entries = json.getAsJsonArray();
            for (int i = 0; i < entries.size(); i++) {
                var entry = entries.get(i);
                if (!entry.isJsonPrimitive() || !entry.getAsJsonPrimitive().isString()
                        || entry.getAsString().isEmpty() || !Identifier.isValidNamespace(entry.getAsString())) {
                    throw new IllegalArgumentException("Invalid namespace at " + key + "[" + i + "]");
                }
                result.add(entry.getAsString());
            }
            return List.copyOf(result);
        }
    }
    public static final class Builder {
        private final Map<String, Value<?>> definitions = new LinkedHashMap<>();
        private final Deque<String> path = new ArrayDeque<>();
        public Builder push(String key) { path.addLast(key); return this; }
        public Builder pop() { path.removeLast(); return this; }
        public Builder comment(String... description) { return this; }
        private String key(String key) { return path.isEmpty() ? key : String.join(".", path) + "." + key; }
        private <T extends Value<?>> T add(String key, T value) {
            if (definitions.putIfAbsent(key(key), value) != null) throw new IllegalArgumentException("Duplicate config key: " + key);
            return value;
        }
        public BooleanValue define(String key, boolean fallback) { return add(key, new BooleanValue(key(key), fallback)); }
        public NamespaceListValue defineNamespaces(String key, List<String> fallback) { return add(key, new NamespaceListValue(key(key), fallback)); }
        public IntValue defineInRange(String key, int fallback, int min, int max) { return add(key, new IntValue(key(key), fallback, min, max)); }
        public DoubleValue defineInRange(String key, double fallback, double min, double max) { return add(key, new DoubleValue(key(key), fallback, min, max)); }
        public <T> Pair<T, ConfigSpec> configure(Function<Builder, T> factory) {
            T result = factory.apply(this);
            if (!path.isEmpty()) throw new IllegalStateException("Unclosed config section");
            return Pair.of(result, new ConfigSpec(definitions));
        }
    }
    public Map<String, Object> validate(JsonObject json, boolean requireAll) {
        if (requireAll && json.size() != definitions.size()) throw new IllegalArgumentException("Incomplete server config snapshot");
        var result = new LinkedHashMap<String, Object>();
        definitions.forEach((key, definition) -> result.put(key, definition.fallback));
        for (var entry : json.entrySet()) {
            var definition = definitions.get(entry.getKey());
            if (definition == null) throw new IllegalArgumentException("Unknown config key: " + entry.getKey());
            result.put(entry.getKey(), definition.decode(entry.getValue()));
        }
        return Map.copyOf(result);
    }
    /** Parse the scalar settings and namespace arrays written by Forestry's legacy TOML generator. */
    public JsonObject convertLegacyToml(String source) {
        JsonObject converted = new JsonObject();
        String section = "";
        var lines = source.lines().map(raw -> raw.replaceFirst("#.*$", "").trim()).iterator();
        while (lines.hasNext()) {
            String line = lines.next();
            if (line.isEmpty()) continue;
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).replace("\"", "").trim();
                continue;
            }
            int equals = line.indexOf('=');
            if (equals < 1) throw new IllegalArgumentException("Unsupported Forestry TOML line: " + line);
            String key = line.substring(0, equals).replace("\"", "").trim();
            if (!section.isEmpty()) key = section + "." + key;
            if (converted.has(key)) throw new IllegalArgumentException("Duplicate legacy configuration key: " + key);
            String value = line.substring(equals + 1).trim();
            if (definitions.get(key) instanceof NamespaceListValue) {
                converted.add(key, parseNamespaces(key, value, lines));
                continue;
            }
            value = value.replace("_", "");
            if (!value.equals("true") && !value.equals("false") && !value.matches("[-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?"))
                throw new IllegalArgumentException("Unsupported legacy configuration value for " + key);
            converted.add(key, JsonParser.parseString(value));
        }
        return new Gson().toJsonTree(validate(converted, false)).getAsJsonObject();
    }
    private static JsonArray parseNamespaces(String key, String value, Iterator<String> lines) {
        if (!value.startsWith("[")) throw new IllegalArgumentException("Expected a namespace array for " + key);
        var array = new StringBuilder(value);
        while (!value.endsWith("]")) {
            if (!lines.hasNext()) throw new IllegalArgumentException("Unclosed namespace array for " + key);
            value = lines.next();
            array.append(' ').append(value);
        }
        var result = new JsonArray();
        String entries = array.substring(1, array.length() - 1).trim();
        if (entries.isEmpty()) return result;
        // Namespace characters exclude commas and quotes. TOML also allows a trailing comma.
        if (entries.endsWith(",")) entries = entries.substring(0, entries.length() - 1);
        for (var token : entries.split(",", -1)) {
            String item = token.trim();
            if (item.length() < 2 || (item.charAt(0) != '"' && item.charAt(0) != '\'') || item.charAt(0) != item.charAt(item.length() - 1)) {
                throw new IllegalArgumentException("Expected a quoted namespace at " + key + "[" + result.size() + "]");
            }
            result.add(item.substring(1, item.length() - 1));
        }
        return result;
    }
    private Map<String, Object> readOrCreate(Path json, Path legacyToml, Map<String, Object> initial) throws IOException {
        if (Files.exists(json)) {
            return validate(JsonParser.parseString(Files.readString(json, StandardCharsets.UTF_8)).getAsJsonObject(), false);
        }
        if (legacyToml != null && Files.exists(legacyToml)) {
            initial = validate(convertLegacyToml(Files.readString(legacyToml, StandardCharsets.UTF_8)), true);
        }
        Files.createDirectories(json.getParent());
        Files.writeString(json, new GsonBuilder().setPrettyPrinting().create().toJson(initial) + "\n", StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        return initial;
    }
    public void load(Path file) throws IOException { load(file, null); }
    public void load(Path json, Path legacyToml) throws IOException {
        local.set(readOrCreate(json, legacyToml, local.get()));
    }
    public void loadWorld(Path template, Path json, Path legacyToml) throws IOException {
        // Seed a new world from the installation, never from the previously running world.
        var seed = readOrCreate(template, null, validate(new JsonObject(), false));
        local.set(readOrCreate(json, legacyToml, seed));
    }
    public JsonObject snapshot() { return new Gson().toJsonTree(local.get()).getAsJsonObject(); }
    public void applyRemote(JsonObject values) { remote = validate(values, true); }
    public void clearRemote() { remote = null; }
}
