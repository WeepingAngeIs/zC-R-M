package dev.anya.crmp.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Strict human-editable JSON with path-specific diagnostics and bounded work. */
public final class PresetCodec {
    public static final int MAX_JSON_CHARS = 131072;
    public static final int MAX_RULES = 256;
    public static final int MAX_TRACKS = 512;
    public static final int MAX_CHOICES = 128;
    public static final int MAX_SELECTORS = 128;
    public static final long MAX_AUDIO_BYTES = 32L * 1024 * 1024;

    private static final Pattern ID = Pattern.compile("[a-z0-9][a-z0-9_.-]{0,63}");
    private static final Pattern RESOURCE_ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");
    private static final Gson JSON = new GsonBuilder().setPrettyPrinting()
            .disableHtmlEscaping().serializeNulls().create();
    private static final Preset.Settings DEFAULT_SETTINGS = new Preset.Settings(
            true, 20, 40, 600, 40, 0, 12, 0.65f, true);

    private PresetCodec() { }

    public static Preset parse(String json) {
        if (json == null || json.isBlank()) {
            throw problem("$", "the preset is empty; provide one JSON object");
        }
        if (json.length() > MAX_JSON_CHARS) {
            throw problem("$", "preset exceeds " + MAX_JSON_CHARS + " characters");
        }
        JsonElement parsed;
        try (JsonReader reader = new JsonReader(new StringReader(json))) {
            // JsonParser temporarily enables lenient parsing. Reading the stream ourselves
            // also catches duplicate object keys before Gson could silently overwrite them.
            reader.setLenient(false);
            parsed = readValue(reader, 0, new int[]{0});
            if (reader.peek() != JsonToken.END_DOCUMENT) {
                throw problem("$", "unexpected content after the preset object");
            }
        } catch (IOException | IllegalStateException | NumberFormatException failure) {
            throw problem("$", "invalid JSON: " + failure.getMessage());
        }
        JsonObject root = object(parsed, "$");
        known(root, "$", "schemaVersion", "id", "name", "revision", "settings", "tracks", "rules", "audio");
        int schema = integer(required(root, "schemaVersion", "$"), "$.schemaVersion", 1, 1);
        String id = identifier(required(root, "id", "$"), "$.id");
        String name = string(required(root, "name", "$"), "$.name", 96);
        if (name.isBlank() || name.chars().anyMatch(Character::isISOControl)) {
            throw problem("$.name", "use a non-empty display name without control characters");
        }
        long revision = root.has("revision")
                ? whole(required(root, "revision", "$"), "$.revision", 0, Long.MAX_VALUE) : 0;
        Preset.Settings settings = settings(optionalObject(root, "settings", "$"));

        JsonObject rawTracks = object(required(root, "tracks", "$"), "$.tracks");
        if (rawTracks.size() > MAX_TRACKS) {
            throw problem("$.tracks", "at most " + MAX_TRACKS + " tracks are allowed");
        }
        Map<String, Preset.Track> tracks = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : rawTracks.entrySet()) {
            String path = "$.tracks." + entry.getKey();
            identifier(new JsonPrimitive(entry.getKey()), path);
            JsonObject track = object(entry.getValue(), path);
            known(track, path, "sound", "volume");
            String sound = resource(required(track, "sound", path), path + ".sound");
            float volume = floating(track, "volume", path, 1.0f, 0, 4);
            tracks.put(entry.getKey(), new Preset.Track(sound, volume));
        }

        JsonArray rawRules = array(required(root, "rules", "$"), "$.rules", MAX_RULES);
        if (rawRules.isEmpty()) {
            throw problem("$.rules", "add at least one rule; use silence=true for intentional silence");
        }
        List<Preset.Rule> rules = new ArrayList<>();
        Set<String> ruleIds = new LinkedHashSet<>();
        for (int i = 0; i < rawRules.size(); i++) {
            String path = "$.rules[" + i + "]";
            JsonObject rule = object(rawRules.get(i), path);
            known(rule, path, "id", "priority", "enabled", "match", "silence", "force",
                    "fadeTicks", "minPlayTicks", "songs");
            String ruleId = identifier(required(rule, "id", path), path + ".id");
            if (!ruleIds.add(ruleId)) {
                throw problem(path + ".id", "duplicate rule id '" + ruleId + "'; give every rule its own id");
            }
            int priority = integer(rule, "priority", path, 0, -1_000_000, 1_000_000);
            boolean enabled = bool(rule, "enabled", path, true);
            boolean silence = bool(rule, "silence", path, false);
            boolean force = bool(rule, "force", path, false);
            int fade = integer(rule, "fadeTicks", path, settings.fadeTicks(), 0, 1200);
            int minimum = integer(rule, "minPlayTicks", path, settings.minPlayTicks(), 0, 72000);
            Preset.Match match = match(object(required(rule, "match", path), path + ".match"), path + ".match");
            JsonArray rawSongs = rule.has("songs")
                    ? array(required(rule, "songs", path), path + ".songs", MAX_CHOICES) : new JsonArray();
            if (!silence && rawSongs.isEmpty()) {
                throw problem(path + ".songs", "add at least one track choice or set silence=true");
            }
            List<Preset.Choice> songs = new ArrayList<>();
            for (int j = 0; j < rawSongs.size(); j++) {
                String choicePath = path + ".songs[" + j + "]";
                JsonObject choice = object(rawSongs.get(j), choicePath);
                known(choice, choicePath, "track", "weight", "volume");
                String track = identifier(required(choice, "track", choicePath), choicePath + ".track");
                if (!tracks.containsKey(track)) {
                    throw problem(choicePath + ".track", "unknown track '" + track
                            + "'; add it to $.tracks or correct this reference");
                }
                songs.add(new Preset.Choice(track,
                        integer(choice, "weight", choicePath, 1, 1, 1_000_000),
                        floating(choice, "volume", choicePath, 1.0f, 0, 4)));
            }
            rules.add(new Preset.Rule(ruleId, priority, enabled, match, silence, force, fade, minimum, songs));
        }
        Preset.AudioBundle audio = root.has("audio") && !root.get("audio").isJsonNull()
                ? audio(object(root.get("audio"), "$.audio")) : null;
        return new Preset(schema, id, name, revision, settings, tracks, rules, audio);
    }

    /** Serializing a programmatic edit performs the same validation as a file import. */
    public static String toJson(Preset preset) {
        if (preset == null) {
            throw problem("$", "preset cannot be null");
        }
        String serialized;
        try {
            serialized = JSON.toJson(preset);
        } catch (IllegalArgumentException failure) {
            throw problem("$", "cannot serialize preset: " + failure.getMessage());
        }
        String result = JSON.toJson(parse(serialized)) + "\n";
        if (result.length() > MAX_JSON_CHARS) {
            throw problem("$", "serialized preset exceeds " + MAX_JSON_CHARS
                    + " characters including its final newline; shorten the preset");
        }
        return result;
    }

    public static String digest(Preset preset) {
        return sha256(toJson(preset).getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("Java runtime does not provide SHA-256", impossible);
        }
    }

    public static Preset defaults() {
        try (InputStream input = PresetCodec.class.getResourceAsStream("/presets/cobblemon.json")) {
            if (input == null) {
                throw new IllegalStateException("Bundled preset /presets/cobblemon.json is missing");
            }
            byte[] bytes = input.readNBytes(MAX_JSON_CHARS * 4 + 1);
            if (bytes.length > MAX_JSON_CHARS * 4) {
                throw new IllegalStateException("Bundled preset exceeds the size limit");
            }
            return parse(new String(bytes, StandardCharsets.UTF_8));
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot read bundled Cobblemon preset", failure);
        }
    }

    private static Preset.Settings settings(JsonObject value) {
        String path = "$.settings";
        known(value, path, "enabled", "contextPollTicks", "settleTicks", "minPlayTicks", "fadeTicks",
                "deepUndergroundY", "undergroundDepth", "masterVolume", "respectOtherMusic");
        Preset.Settings d = DEFAULT_SETTINGS;
        return new Preset.Settings(bool(value, "enabled", path, d.enabled()),
                integer(value, "contextPollTicks", path, d.contextPollTicks(), 1, 1200),
                integer(value, "settleTicks", path, d.settleTicks(), 0, 1200),
                integer(value, "minPlayTicks", path, d.minPlayTicks(), 0, 72000),
                integer(value, "fadeTicks", path, d.fadeTicks(), 0, 1200),
                integer(value, "deepUndergroundY", path, d.deepUndergroundY(), -2048, 2048),
                integer(value, "undergroundDepth", path, d.undergroundDepth(), 1, 256),
                floating(value, "masterVolume", path, d.masterVolume(), 0, 1),
                bool(value, "respectOtherMusic", path, d.respectOtherMusic()));
    }

    private static Preset.Match match(JsonObject value, String path) {
        known(value, path, "screen", "dimensions", "biomes", "biomeContains", "biomeTags",
                "time", "weather", "depth", "underwater");
        String screen = enumeration(value, "screen", path, "any", Set.of("any", "world", "menu"));
        List<String> dimensions = resources(value, "dimensions", path);
        List<String> biomes = resources(value, "biomes", path);
        List<String> contains = resources(value, "biomeContains", path);
        List<String> tags = resources(value, "biomeTags", path);
        String time = enumeration(value, "time", path, "any", Set.of("any", "day", "night"));
        String weather = enumeration(value, "weather", path, "any", Set.of("any", "clear", "rain", "thunder", "snow"));
        String depth = enumeration(value, "depth", path, "any", Set.of("any", "surface", "underground", "deep"));
        Boolean underwater = value.has("underwater") && !value.get("underwater").isJsonNull()
                ? bool(value, "underwater", path, false) : null;
        if ("menu".equals(screen) && (!dimensions.isEmpty() || !biomes.isEmpty()
                || !contains.isEmpty() || !tags.isEmpty() || !"any".equals(time)
                || !"any".equals(weather) || !"any".equals(depth) || underwater != null)) {
            throw problem(path, "menu rules cannot use world selectors; use only screen=menu");
        }
        return new Preset.Match(screen, dimensions, biomes, contains, tags, time, weather, depth, underwater);
    }

    private static Preset.AudioBundle audio(JsonObject value) {
        String path = "$.audio";
        known(value, path, "url", "sha256", "bytes");
        String url = string(required(value, "url", path), path + ".url", 2048);
        try {
            URI uri = new URI(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || uri.getFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) {
                throw problem(path + ".url", "use an HTTPS URL with a host, no credentials or fragment, and port 443");
            }
            // Resolved IP checks and allowed-host policy belong immediately before the
            // client's download. The schema parser performs no DNS or network access.
        } catch (URISyntaxException invalid) {
            throw problem(path + ".url", "invalid HTTPS URL: " + invalid.getReason());
        }
        String hash = string(required(value, "sha256", path), path + ".sha256", 64);
        if (!HASH.matcher(hash).matches()) {
            throw problem(path + ".sha256", "use exactly 64 lowercase hexadecimal SHA-256 characters");
        }
        long bytes = whole(required(value, "bytes", path), path + ".bytes", 1, MAX_AUDIO_BYTES);
        return new Preset.AudioBundle(url, hash, bytes);
    }

    private static List<String> resources(JsonObject object, String key, String path) {
        if (!object.has(key)) {
            return List.of();
        }
        JsonArray raw = array(required(object, key, path), path + "." + key, MAX_SELECTORS);
        List<String> values = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < raw.size(); i++) {
            String selector = resource(raw.get(i), path + "." + key + "[" + i + "]");
            if (!seen.add(selector)) {
                throw problem(path + "." + key + "[" + i + "]", "duplicate selector '" + selector + "'");
            }
            values.add(selector);
        }
        return values;
    }

    private static String enumeration(JsonObject object, String key, String path, String fallback, Set<String> allowed) {
        String result = object.has(key) ? string(required(object, key, path), path + "." + key, 32) : fallback;
        if (!allowed.contains(result)) {
            throw problem(path + "." + key, "expected one of " + allowed.stream().sorted().toList());
        }
        return result;
    }

    private static String identifier(JsonElement value, String path) {
        String result = string(value, path, 64);
        if (!ID.matcher(result).matches()) {
            throw problem(path, "use 1–64 lowercase letters, digits, '.', '_' or '-', starting with a letter or digit");
        }
        return result;
    }

    private static String resource(JsonElement value, String path) {
        String result = string(value, path, 256);
        if (!RESOURCE_ID.matcher(result).matches()) {
            throw problem(path, "use a lowercase namespaced identifier such as minecraft:plains; partial biome selectors also need a namespace");
        }
        return result;
    }

    private static String string(JsonElement value, String path, int max) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw problem(path, "expected a JSON string");
        }
        String result = value.getAsString();
        if (result.length() > max) {
            throw problem(path, "must not exceed " + max + " characters");
        }
        return result;
    }

    private static boolean bool(JsonObject object, String key, String path, boolean fallback) {
        if (!object.has(key)) {
            return fallback;
        }
        JsonElement value = required(object, key, path);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) {
            throw problem(path + "." + key, "expected true or false");
        }
        return value.getAsBoolean();
    }

    private static int integer(JsonObject object, String key, String path, int fallback, int min, int max) {
        return object.has(key) ? integer(required(object, key, path), path + "." + key, min, max) : fallback;
    }

    private static int integer(JsonElement value, String path, int min, int max) {
        return (int) whole(value, path, min, max);
    }

    private static long whole(JsonElement value, String path, long min, long max) {
        BigDecimal number = numeric(value, path);
        if (number.compareTo(BigDecimal.valueOf(min)) < 0 || number.compareTo(BigDecimal.valueOf(max)) > 0) {
            throw problem(path, "expected a whole number from " + min + " through " + max);
        }
        try {
            return number.longValueExact();
        } catch (ArithmeticException fractional) {
            throw problem(path, "expected a whole number from " + min + " through " + max);
        }
    }

    private static float floating(JsonObject object, String key, String path, float fallback, float min, float max) {
        if (!object.has(key)) {
            return fallback;
        }
        BigDecimal number = numeric(required(object, key, path), path + "." + key);
        double value = number.doubleValue();
        if (!Double.isFinite(value) || value < min || value > max) {
            throw problem(path + "." + key, "expected a finite number from " + min + " through " + max);
        }
        return (float) value;
    }

    private static BigDecimal numeric(JsonElement value, String path) {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw problem(path, "expected a JSON number, without quotes");
        }
        try {
            return value.getAsBigDecimal();
        } catch (NumberFormatException invalid) {
            throw problem(path, "expected a finite JSON number");
        }
    }

    private static JsonElement required(JsonObject object, String key, String path) {
        if (!object.has(key) || object.get(key).isJsonNull()) {
            throw problem(path + "." + key, "required value is missing or null");
        }
        return object.get(key);
    }

    private static JsonObject optionalObject(JsonObject object, String key, String path) {
        return object.has(key) ? object(required(object, key, path), path + "." + key) : new JsonObject();
    }

    private static JsonObject object(JsonElement value, String path) {
        if (!value.isJsonObject()) {
            throw problem(path, "expected a JSON object");
        }
        return value.getAsJsonObject();
    }

    private static JsonArray array(JsonElement value, String path, int max) {
        if (!value.isJsonArray()) {
            throw problem(path, "expected a JSON array");
        }
        JsonArray result = value.getAsJsonArray();
        if (result.size() > max) {
            throw problem(path, "at most " + max + " entries are allowed");
        }
        return result;
    }

    private static void known(JsonObject object, String path, String... keys) {
        Set<String> allowed = Set.of(keys);
        for (String key : object.keySet()) {
            if (!allowed.contains(key)) {
                throw problem(path + "." + key, "unknown field; supported fields are " + String.join(", ", keys));
            }
        }
    }

    private static JsonElement readValue(JsonReader reader, int depth, int[] count) throws IOException {
        if (depth > 24 || ++count[0] > 32768) {
            throw problem(reader.getPath(), "JSON nesting or element count exceeds the preset limits");
        }
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                JsonObject object = new JsonObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (object.has(name)) {
                        throw problem(reader.getPath(), "duplicate field '" + name + "'; keep only one value");
                    }
                    object.add(name, readValue(reader, depth + 1, count));
                }
                reader.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                JsonArray array = new JsonArray();
                reader.beginArray();
                while (reader.hasNext()) {
                    array.add(readValue(reader, depth + 1, count));
                }
                reader.endArray();
                yield array;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> new JsonPrimitive(new BigDecimal(reader.nextString()));
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> {
                reader.nextNull();
                yield JsonNull.INSTANCE;
            }
            default -> throw problem(reader.getPath(), "expected a JSON value");
        };
    }

    private static IllegalArgumentException problem(String path, String detail) {
        return new IllegalArgumentException(path + ": " + detail);
    }
}
