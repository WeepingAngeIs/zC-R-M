package dev.anya.crmp.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Bounded local-only importer for the observed Unyielding ReactiveMusic YAML
 * dialect. This is a songpack, not a Minecraft resource pack. No URL is accepted,
 * no source file is modified, and only verified MP3 bytes enter the local cache.
 *
 * The source's ordered AND-of-OR conditions cannot be represented losslessly by
 * Preset.Match. Always select imported rules with Playlist.select(), then use
 * the returned Preset.Rule with the ordinary weighted-choice/playback machinery.
 */
public final class LegacySongpack {
    public static final String DEFAULT_FILENAME = "Cobblemon-Unyielding-ReactiveMusic-UwU-v4.zip";
    public static final long MAX_ZIP_BYTES = 256L * 1024 * 1024;
    public static final long MAX_EXPANDED_BYTES = 512L * 1024 * 1024;
    public static final long MAX_TRACK_BYTES = 32L * 1024 * 1024;
    public static final long CACHE_BUDGET_BYTES = 1536L * 1024 * 1024;
    public static final int MAX_ENTRIES = 512;
    public static final int MAX_METADATA_BYTES = 1024 * 1024;
    private static final int MAX_YAML_CHARS = 262144;
    private static final int MAX_RULES = 256;
    private static final int MAX_TRACKS = 256;
    private static final int MAX_EVENTS = 32;
    private static final int MAX_ALTERNATIVES = 128;
    private static final Pattern ALIAS = Pattern.compile("[a-z0-9][a-z0-9_]{0,63}");
    private static final Pattern RESOURCE = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");
    private static final Pattern HASH = Pattern.compile("[a-f0-9]{64}");
    private static final Set<String> HEADERS = Set.of("name", "version", "author", "description", "credits",
            "musicSwitchSpeed", "musicDelayLength");
    private static final Set<String> REPORTS = Set.of("DURATION_REPORT.txt", "LOUDNESS_REPORT.txt",
            "README_INSTALL.txt", "NIGHT_AUDIO_REPORT.json");
    private static final Map<String, Set<String>> CATEGORY_TAGS = Map.of(
            "BEACH", Set.of("minecraft:is_beach", "c:is_beach", "forge:is_beach"),
            "DESERT", Set.of("c:is_desert", "forge:is_desert"),
            "FLORAL", Set.of("c:is_floral", "forge:is_floral"),
            "SWAMP", Set.of("c:is_swamp", "forge:is_swamp"),
            "MOUNTAIN", Set.of("minecraft:is_mountain", "c:is_mountain", "forge:is_mountain"),
            "FOREST", Set.of("minecraft:is_forest", "c:is_forest", "forge:is_forest"));

    private LegacySongpack() {}

    public record Entry(int index, int sourceLine, List<String> events, List<String> songs,
                        boolean forceStopMusicOnChanged, boolean forceStartMusicOnValid,
                        Preset.Rule rule) {
        public Entry { events = List.copyOf(events); songs = List.copyOf(songs); }
    }

    public record Loaded(Playlist playlist, Path directory, String sha256, long bytes,
                         Map<String, Path> tracks, boolean cacheHit) {
        public Loaded { tracks = Collections.unmodifiableMap(new LinkedHashMap<>(tracks)); }
        public Preset preset() { return playlist.preset(); }
    }

    public record PruneResult(long retainedBytes, int removedDirectories, boolean aboveBudget) {}
    private record CacheDirectory(Path path, String hash, long bytes, long modified) {}

    /** Retain current/previous playable hashes; evict older unprotected derived audio on the IO worker. */
    public static synchronized PruneResult prune(Path cacheRoot, Set<String> protectedHashes) throws IOException {
        return prune(cacheRoot, protectedHashes, CACHE_BUDGET_BYTES);
    }

    /** A budget overload permits small deterministic hosted fixtures without creating gigabytes of test data. */
    public static synchronized PruneResult prune(Path cacheRoot, Set<String> protectedHashes, long budgetBytes) throws IOException {
        Objects.requireNonNull(cacheRoot, "cacheRoot"); Objects.requireNonNull(protectedHashes, "protectedHashes");
        if (budgetBytes < 0) throw problem("cache", "budget must not be negative");
        Set<String> keep = Set.copyOf(protectedHashes);
        for (String hash : keep) if (!HASH.matcher(hash).matches()) throw problem("cache", "invalid protected SHA-256");
        Path root = cacheRoot.toAbsolutePath().normalize();
        if (Files.notExists(root, LinkOption.NOFOLLOW_LINKS)) return new PruneResult(0, 0, false);
        safeDirectory(root);
        List<CacheDirectory> directories = new ArrayList<>();
        Map<String, List<Path>> markers = new LinkedHashMap<>();
        long retained = 0; int children = 0;
        try (var paths = Files.list(root)) {
            var iterator = paths.iterator();
            while (iterator.hasNext()) {
                Path child = iterator.next();
                if (++children > 8192) throw problem("cache", "too many cache entries to prune safely");
                String name = child.getFileName().toString();
                if (Files.isSymbolicLink(child)) continue; // Never traverse a direct-child link.
                if (HASH.matcher(name).matches() && Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)) {
                    long bytes = treeBytesWithoutLinks(child);
                    retained = Math.addExact(retained, bytes);
                    directories.add(new CacheDirectory(child, name, bytes,
                            Files.getLastModifiedTime(child, LinkOption.NOFOLLOW_LINKS).toMillis()));
                } else if (name.matches("[a-f0-9]{64}\\.[a-z0-9][a-z0-9._-]{0,100}\\.validated")
                        && Files.isRegularFile(child, LinkOption.NOFOLLOW_LINKS) && Files.size(child) <= 4096) {
                    markers.computeIfAbsent(name.substring(0, 64), ignored -> new ArrayList<>()).add(child);
                    retained = Math.addExact(retained, Files.size(child));
                }
                // Unrelated files, staging directories, or unknown structures are never deleted here.
            }
        }
        // Failed/crashed older imports can leave a tiny decoder marker after their directory disappeared.
        for (var group : markers.entrySet()) {
            if (!keep.contains(group.getKey()) && Files.notExists(root.resolve(group.getKey()), LinkOption.NOFOLLOW_LINKS))
                retained -= deleteMarkers(group.getValue());
        }
        directories.sort(Comparator.comparingLong(CacheDirectory::modified).thenComparing(CacheDirectory::hash));
        int removed = 0;
        for (CacheDirectory directory : directories) {
            if (retained <= budgetBytes) break;
            if (keep.contains(directory.hash())) continue;
            // Recheck the direct child immediately before deletion. WalkFileTree does not follow nested links.
            if (!directory.path().getParent().equals(root) || Files.isSymbolicLink(directory.path())
                    || !Files.isDirectory(directory.path(), LinkOption.NOFOLLOW_LINKS))
                throw problem("cache", "cache entry changed during pruning; active files were not selected");
            deleteTree(directory.path());
            retained -= directory.bytes();
            retained -= deleteMarkers(markers.getOrDefault(directory.hash(), List.of()));
            removed++;
        }
        // Protected bytes win over a caller-supplied smaller budget; never evict active music to satisfy it.
        return new PruneResult(retained, removed, retained > budgetBytes);
    }

    private static long treeBytesWithoutLinks(Path directory) throws IOException {
        long total = 0; int count = 0;
        try (var paths = Files.walk(directory)) {
            var iterator = paths.iterator();
            while (iterator.hasNext()) {
                Path item = iterator.next();
                if (++count > 2048) throw problem("cache", "derived cache tree exceeds the safe traversal bound");
                var attributes = Files.readAttributes(item, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (attributes.isRegularFile()) total = Math.addExact(total, attributes.size());
            }
        }
        return total;
    }

    private static long deleteMarkers(List<Path> markers) throws IOException {
        long removed = 0;
        for (Path marker : markers) {
            if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(marker)) continue;
            long size = Files.size(marker);
            if (size > 4096) continue;
            if (Files.deleteIfExists(marker)) removed += size;
        }
        return removed;
    }

    public static final class Playlist {
        private final String name, version, switchSpeed, delayLength;
        private final Map<String, String> trackHashes;
        private final List<Entry> entries;
        private final List<List<List<Atom>>> conditions;
        private final Map<String, Entry> byRule;
        private final Preset preset;

        private Playlist(String name, String version, String switchSpeed, String delayLength,
                         Map<String, String> trackHashes, List<Entry> entries,
                         List<List<List<Atom>>> conditions, Preset preset) {
            this.name = name; this.version = version; this.switchSpeed = switchSpeed; this.delayLength = delayLength;
            this.trackHashes = Collections.unmodifiableMap(new LinkedHashMap<>(trackHashes));
            this.entries = List.copyOf(entries); this.conditions = List.copyOf(conditions); this.preset = preset;
            Map<String, Entry> indexed = new LinkedHashMap<>();
            entries.forEach(entry -> indexed.put(entry.rule().id(), entry));
            this.byRule = Collections.unmodifiableMap(indexed);
        }
        public String name() { return name; }
        public String version() { return version; }
        public String switchSpeed() { return switchSpeed; }
        public String delayLength() { return delayLength; }
        public Map<String, String> trackHashes() { return trackHashes; }
        public List<Entry> entries() { return entries; }
        public Entry entry(String ruleId) { return byRule.get(ruleId); }
        public Preset preset() { return preset; }

        /** Source order wins. Every event string must match at least one of its || alternatives. */
        public Preset.Rule select(MusicContext context, boolean credits) {
            Objects.requireNonNull(context, "context");
            if (context.menu() && !credits) return null; // Menu music is independently owned by the client.
            for (int i = 0; i < entries.size(); i++) {
                boolean all = true;
                for (List<Atom> alternatives : conditions.get(i)) {
                    boolean any = false;
                    for (Atom atom : alternatives) if (atom.matches(context, credits)) { any = true; break; }
                    if (!any) { all = false; break; }
                }
                if (all) return entries.get(i).rule();
            }
            return null;
        }
    }

    private enum Kind { DAY, NIGHT, UNDERGROUND, DEEP_UNDERGROUND, UNDERWATER, CREDITS,
                        DIMENSION, BIOME_EXACT, BIOME_CONTAINS, BIOME_TAG, BIOME_CATEGORY }
    private record Atom(Kind kind, String value) {
        boolean matches(MusicContext context, boolean credits) {
            if (kind == Kind.CREDITS) return credits;
            if (credits || context.menu()) return false;
            return switch (kind) {
                case DAY -> !context.night();
                case NIGHT -> context.night();
                case UNDERGROUND -> context.underground() || context.deepUnderground();
                case DEEP_UNDERGROUND -> context.deepUnderground();
                case UNDERWATER -> context.underwater();
                case DIMENSION -> value.equals(context.dimension());
                case BIOME_EXACT -> value.equals(context.biome());
                case BIOME_CONTAINS -> context.biome().substring(context.biome().indexOf(':') + 1).contains(value);
                case BIOME_TAG -> context.biomeTags().contains(value);
                case BIOME_CATEGORY -> CATEGORY_TAGS.get(value).stream().anyMatch(context.biomeTags()::contains);
                case CREDITS -> false;
            };
        }
    }

    /** Parse only the supported, observed dialect; unknown YAML/event syntax is an error, not a guessed rule. */
    public static Playlist parseMetadata(String yaml, String manifestJson, String aliases) throws IOException {
        if (yaml == null || yaml.length() > MAX_YAML_CHARS) throw problem("ReactiveMusic.yaml", "missing or oversized");
        if (yaml.startsWith("\ufeff")) yaml = yaml.substring(1);
        Map<String, String> header = new LinkedHashMap<>();
        List<RawEntry> rawEntries = new ArrayList<>();
        boolean inEntries = false, inSongs = false;
        RawEntry current = null;
        String[] lines = yaml.split("\\R", -1);
        for (int number = 1; number <= lines.length; number++) {
            String line = lines[number - 1];
            if (line.indexOf('\t') >= 0 || line.indexOf('\0') >= 0) throw problem("YAML line " + number, "tabs/NUL are not supported");
            String value = line.strip();
            if (value.isEmpty() || value.startsWith("#")) continue;
            int indent = line.length() - line.stripLeading().length();
            if (!inEntries) {
                if (indent != 0) throw problem("YAML line " + number, "expected a top-level property");
                int colon = value.indexOf(':');
                if (colon < 1) throw problem("YAML line " + number, "expected key: value");
                String key = value.substring(0, colon), scalar = value.substring(colon + 1).strip();
                if (key.equals("entries")) {
                    if (!scalar.isEmpty()) throw problem("YAML line " + number, "entries must be a block list");
                    inEntries = true; continue;
                }
                if (!HEADERS.contains(key) || header.containsKey(key)) throw problem("YAML line " + number, "unknown or duplicate header " + key);
                if (key.equals("musicSwitchSpeed") || key.equals("musicDelayLength")) {
                    if (!scalar.equals("SHORT")) throw problem(key, "this importer supports the supplied pack's SHORT setting only");
                    header.put(key, scalar);
                } else header.put(key, jsonString(scalar, "YAML line " + number));
            } else if (indent == 2 && value.startsWith("- events:")) {
                if (rawEntries.size() >= MAX_RULES) throw problem("entries", "too many rules");
                current = new RawEntry(number, stringArray(value.substring(9).strip(), "YAML line " + number));
                rawEntries.add(current); inSongs = false;
            } else if (indent == 4 && current != null) {
                inSongs = false;
                if (value.equals("songs:")) {
                    if (current.songsSeen) throw problem("YAML line " + number, "duplicate songs property");
                    current.songsSeen = true; inSongs = true;
                } else {
                    int colon = value.indexOf(':');
                    if (colon < 1) throw problem("YAML line " + number, "unsupported rule property");
                    String key = value.substring(0, colon), bool = value.substring(colon + 1).strip();
                    if (!bool.equals("true") && !bool.equals("false")) throw problem("YAML line " + number, "expected true or false");
                    if (!Set.of("forceStopMusicOnChanged", "forceStartMusicOnValid").contains(key) || !current.properties.add(key))
                        throw problem("YAML line " + number, "unknown or duplicate property " + key);
                    if (key.equals("forceStopMusicOnChanged")) current.stop = Boolean.parseBoolean(bool);
                    else current.start = Boolean.parseBoolean(bool);
                }
            } else if (indent == 6 && inSongs && current != null && value.startsWith("- ")) {
                if (current.songs.size() >= 128) throw problem("YAML line " + number, "too many song choices");
                String alias = jsonString(value.substring(2).strip(), "YAML line " + number);
                if (!ALIAS.matcher(alias).matches()) throw problem("YAML line " + number, "song must be a safe internal alias without a path or extension");
                current.songs.add(alias); // Repeated aliases intentionally retain their extra weighting.
            } else throw problem("YAML line " + number, "unsupported YAML structure; no rule was approximated");
        }
        if (!inEntries || rawEntries.isEmpty()) throw problem("entries", "at least one ordered entry is required");
        String name = requiredHeader(header, "name"), version = requiredHeader(header, "version");
        if (name.length() > 96 || version.length() > 64) throw problem("header", "name/version exceeds the limit");
        JsonElement manifestValue = strictJson(manifestJson, "MANIFEST.json");
        if (!manifestValue.isJsonObject()) throw problem("MANIFEST.json", "expected an object");
        JsonObject manifest = manifestValue.getAsJsonObject();
        if (!name.equals(manifestString(manifest, "name")) || !version.equals(manifestString(manifest, "version")))
            throw problem("MANIFEST.json", "name/version differs from ReactiveMusic.yaml");
        if (manifestInteger(manifest, "entry_count", 1, MAX_RULES) != rawEntries.size())
            throw problem("MANIFEST.json.entry_count", "does not equal the actual ordered rule count");
        JsonElement hashesValue = manifest.get("sha256");
        if (hashesValue == null || !hashesValue.isJsonObject()) throw problem("MANIFEST.json.sha256", "expected an object");
        Map<String, String> hashes = new LinkedHashMap<>();
        for (var pair : hashesValue.getAsJsonObject().entrySet()) {
            String filename = pair.getKey();
            if (!filename.endsWith(".mp3") || !ALIAS.matcher(filename.substring(0, filename.length() - 4)).matches())
                throw problem("MANIFEST.json.sha256", "unsafe MP3 filename");
            if (!pair.getValue().isJsonPrimitive() || !pair.getValue().getAsJsonPrimitive().isString()
                    || !HASH.matcher(pair.getValue().getAsString()).matches()) throw problem("MANIFEST.json.sha256", "expected lowercase SHA-256 values");
            hashes.put(filename.substring(0, filename.length() - 4), pair.getValue().getAsString());
        }
        if (hashes.isEmpty() || hashes.size() > MAX_TRACKS || manifestInteger(manifest, "track_count", 1, MAX_TRACKS) != hashes.size())
            throw problem("MANIFEST.json.track_count", "does not equal the declared track hash count");
        validateAliases(aliases, hashes.keySet());
        Map<String, Preset.Track> tracks = new LinkedHashMap<>();
        hashes.keySet().forEach(alias -> tracks.put(alias, new Preset.Track("crmp_local:" + alias, 1.0f)));
        List<Entry> entries = new ArrayList<>();
        List<List<List<Atom>>> conditions = new ArrayList<>();
        for (int i = 0; i < rawEntries.size(); i++) {
            RawEntry raw = rawEntries.get(i);
            if (raw.songs.isEmpty()) throw problem("YAML line " + raw.line, "missing song choices");
            List<Preset.Choice> choices = new ArrayList<>();
            for (String alias : raw.songs) {
                if (!hashes.containsKey(alias)) throw problem("YAML line " + raw.line, "song alias absent from manifest: " + alias);
                choices.add(new Preset.Choice(alias, 1, 1.0f));
            }
            List<List<Atom>> groups = new ArrayList<>();
            for (String expression : raw.events) {
                String[] pieces = expression.split("\\|\\|", -1);
                if (pieces.length > MAX_ALTERNATIVES) throw problem("YAML line " + raw.line, "too many OR alternatives");
                List<Atom> alternatives = new ArrayList<>();
                for (String piece : pieces) alternatives.add(atom(piece.strip(), raw.line));
                groups.add(List.copyOf(alternatives));
            }
            // Match is deliberately nonmatching in the generic engine: custom boolean
            // expressions must never silently become an unconditional world fallback.
            Preset.Match match = new Preset.Match("world", List.of("crmp_local:ordered_evaluator_required"),
                    List.of(), List.of(), List.of(), "any", "any", "any", null);
            Preset.Rule rule = new Preset.Rule("unyielding_" + String.format(java.util.Locale.ROOT, "%03d", i),
                    MAX_RULES - i, true, match, false, raw.stop || raw.start, 20, 0, choices);
            entries.add(new Entry(i, raw.line, raw.events, raw.songs, raw.stop, raw.start, rule));
            conditions.add(List.copyOf(groups));
        }
        Preset.Settings settings = new Preset.Settings(true, 20, 20, 0, 20, 0, 12, 1.0f, true);
        Preset preset = new Preset(1, "unyielding-local", name, 0, settings, tracks,
                entries.stream().map(Entry::rule).toList(), null);
        return new Playlist(name, version, header.getOrDefault("musicSwitchSpeed", "SHORT"),
                header.getOrDefault("musicDelayLength", "SHORT"), hashes, entries, conditions, preset);
    }

    private static final class RawEntry {
        final int line; final List<String> events; final List<String> songs = new ArrayList<>();
        final Set<String> properties = new LinkedHashSet<>();
        boolean stop, start, songsSeen;
        RawEntry(int line, List<String> events) { this.line = line; this.events = events; }
    }

    private static Atom atom(String text, int line) throws IOException {
        for (Kind kind : List.of(Kind.DAY, Kind.NIGHT, Kind.UNDERGROUND, Kind.DEEP_UNDERGROUND, Kind.UNDERWATER, Kind.CREDITS))
            if (text.equals(kind.name())) return new Atom(kind, "");
        int equals = text.indexOf('=');
        if (equals < 1) throw problem("YAML line " + line, "unsupported event: " + text);
        String key = text.substring(0, equals), value = text.substring(equals + 1);
        if (key.equals("DIM")) {
            value = switch (value) {
                case "OVERWORLD" -> "minecraft:overworld";
                case "NETHER" -> "minecraft:the_nether";
                case "END" -> "minecraft:the_end";
                default -> value;
            };
            if (RESOURCE.matcher(value).matches()) return new Atom(Kind.DIMENSION, value);
        } else if (key.equals("BIOME")) {
            if (RESOURCE.matcher(value).matches()) return new Atom(Kind.BIOME_EXACT, value);
            if (ALIAS.matcher(value).matches()) return new Atom(Kind.BIOME_CONTAINS, value);
        } else if (key.equals("BIOMETAG")) {
            if (RESOURCE.matcher(value).matches()) return new Atom(Kind.BIOME_TAG, value);
            if (CATEGORY_TAGS.containsKey(value)) return new Atom(Kind.BIOME_CATEGORY, value);
        }
        throw problem("YAML line " + line, "unsupported event selector: " + text);
    }

    /** Local source snapshot, strict ZIP/manifest validation, and verified hash-addressed MP3 cache. */
    public static synchronized Loaded load(Path source, Path cacheRoot, BooleanSupplier cancelled) throws IOException {
        Objects.requireNonNull(source, "source"); Objects.requireNonNull(cacheRoot, "cacheRoot"); Objects.requireNonNull(cancelled, "cancelled");
        check(cancelled);
        source = source.toAbsolutePath().normalize(); cacheRoot = cacheRoot.toAbsolutePath().normalize();
        if (!Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) throw problem("songpack", "expected a local regular ZIP file, not a link or directory");
        long declaredBytes = Files.size(source);
        if (declaredBytes < 1 || declaredBytes > MAX_ZIP_BYTES) throw problem("songpack", "ZIP exceeds the 256 MiB limit or is empty");
        safeDirectory(cacheRoot);
        Path snapshot = Files.createTempFile(cacheRoot, ".source-snapshot-", ".zip");
        Path staged = null;
        try {
            String hash;
            try (InputStream in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
                 var output = Files.newOutputStream(snapshot)) {
                MessageDigest digest = sha(); byte[] buffer = new byte[65536]; long copied = 0;
                for (int count; (count = in.read(buffer)) != -1;) {
                    check(cancelled); copied += count;
                    if (copied > MAX_ZIP_BYTES) throw problem("songpack", "ZIP grew beyond the size limit");
                    output.write(buffer, 0, count); digest.update(buffer, 0, count);
                }
                if (copied != declaredBytes) throw problem("songpack", "source changed during import; retry once it is stable");
                hash = HexFormat.of().formatHex(digest.digest());
            }
            try (ZipFile archive = new ZipFile(snapshot.toFile(), StandardCharsets.UTF_8)) {
                Map<String, ZipEntry> files = validateZip(archive, cancelled);
                String yaml = utf8(readEntry(archive, requiredFile(files, "ReactiveMusic.yaml"), MAX_METADATA_BYTES, cancelled));
                String manifest = utf8(readEntry(archive, requiredFile(files, "MANIFEST.json"), MAX_METADATA_BYTES, cancelled));
                String aliases = utf8(readEntry(archive, requiredFile(files, "TRACK_ALIASES.txt"), MAX_METADATA_BYTES, cancelled));
                Playlist playlist = parseMetadata(yaml, manifest, aliases);
                Set<String> expected = new LinkedHashSet<>();
                playlist.trackHashes().keySet().forEach(alias -> expected.add("music/" + alias + ".mp3"));
                Set<String> actual = new LinkedHashSet<>();
                files.keySet().stream().filter(name -> name.startsWith("music/")).forEach(actual::add);
                if (!actual.equals(expected)) throw problem("songpack", "ZIP music files differ from the manifest track list");
                String index = cacheIndex(hash, yaml, manifest, aliases);
                Path destination = cacheRoot.resolve(hash);
                if (verifiedCache(destination, index, playlist, cancelled))
                    return new Loaded(playlist, destination, hash, declaredBytes, trackPaths(destination, playlist), true);
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(destination, LinkOption.NOFOLLOW_LINKS))
                    throw problem("cache", "existing cache slot is not a regular directory");
                staged = Files.createTempDirectory(cacheRoot, ".staging-" + hash.substring(0, 12) + "-");
                Files.createDirectory(staged.resolve("music"));
                long total = 0;
                for (var track : playlist.trackHashes().entrySet()) {
                    check(cancelled);
                    String name = "music/" + track.getKey() + ".mp3";
                    Path target = staged.resolve(name);
                    MessageDigest digest = sha(); long count = 0;
                    try (InputStream in = archive.getInputStream(files.get(name)); var output = Files.newOutputStream(target)) {
                        byte[] buffer = new byte[65536];
                        for (int read; (read = in.read(buffer)) != -1;) {
                            check(cancelled); count += read; total += read;
                            if (count > MAX_TRACK_BYTES || total > MAX_EXPANDED_BYTES) throw problem("songpack", "expanded audio exceeds its size limit");
                            output.write(buffer, 0, read); digest.update(buffer, 0, read);
                        }
                    }
                    if (count < 1 || count != files.get(name).getSize()
                            || !HexFormat.of().formatHex(digest.digest()).equals(track.getValue()))
                        throw problem("songpack", "MP3 size or SHA-256 mismatch: " + track.getKey());
                }
                Files.writeString(staged.resolve("cache-index.json"), index, StandardCharsets.UTF_8);
                check(cancelled);
                Path old = null;
                if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                    old = cacheRoot.resolve(".replaced-" + java.util.UUID.randomUUID());
                    Files.move(destination, old, StandardCopyOption.ATOMIC_MOVE);
                }
                try { Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE); staged = null; }
                catch (IOException failure) {
                    if (old != null) Files.move(old, destination, StandardCopyOption.ATOMIC_MOVE);
                    throw failure;
                }
                if (old != null) deleteTree(old);
                return new Loaded(playlist, destination, hash, declaredBytes, trackPaths(destination, playlist), false);
            }
        } finally {
            Files.deleteIfExists(snapshot);
            if (staged != null) deleteTree(staged);
        }
    }

    private static Map<String, ZipEntry> validateZip(ZipFile archive, BooleanSupplier cancelled) throws IOException {
        Map<String, ZipEntry> files = new LinkedHashMap<>(); Set<String> names = new LinkedHashSet<>();
        long expanded = 0; int count = 0;
        for (var iterator = archive.entries(); iterator.hasMoreElements();) {
            check(cancelled); ZipEntry entry = iterator.nextElement(); String name = entry.getName();
            if (++count > MAX_ENTRIES || !names.add(name)) throw problem("songpack", "too many or duplicate ZIP entries");
            if (name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf('\0') >= 0
                    || name.contains("../") || name.contains("//") || name.equals("..")) throw problem("songpack", "unsafe ZIP path");
            if (entry.isDirectory()) {
                if (!name.equals("music/")) throw problem("songpack", "unsupported directory in ZIP");
                continue;
            }
            boolean mp3 = name.startsWith("music/") && name.endsWith(".mp3")
                    && ALIAS.matcher(name.substring(6, name.length() - 4)).matches();
            boolean metadata = Set.of("ReactiveMusic.yaml", "MANIFEST.json", "TRACK_ALIASES.txt").contains(name)
                    || REPORTS.contains(name) || name.matches("CHANGELOG_[0-9]+(?:\\.[0-9]+)*\\.txt");
            if (!mp3 && !metadata) throw problem("songpack", "unsupported file in ZIP; only named metadata and music/<alias>.mp3 are accepted");
            long limit = mp3 ? MAX_TRACK_BYTES : MAX_METADATA_BYTES;
            if (entry.getSize() < 0 || entry.getSize() > limit || entry.getCompressedSize() < 0
                    || (entry.getMethod() != ZipEntry.STORED && entry.getMethod() != ZipEntry.DEFLATED))
                throw problem("songpack", "invalid entry size or compression method");
            expanded += entry.getSize();
            if (expanded > MAX_EXPANDED_BYTES) throw problem("songpack", "expanded ZIP exceeds 512 MiB");
            files.put(name, entry);
        }
        return files;
    }

    private static boolean verifiedCache(Path directory, String index, Playlist playlist, BooleanSupplier cancelled) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return false;
        try {
            Path marker = directory.resolve("cache-index.json");
            if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS) || Files.size(marker) > 4096
                    || !Files.readString(marker, StandardCharsets.UTF_8).equals(index)) return false;
            Set<Path> expected = new LinkedHashSet<>(trackPaths(directory, playlist).values());
            expected.add(marker); expected.add(directory); expected.add(directory.resolve("music"));
            try (var paths = Files.walk(directory)) {
                for (Path path : paths.toList()) if (Files.isSymbolicLink(path) || !expected.remove(path)) return false;
            }
            if (!expected.isEmpty()) return false;
            for (var track : playlist.trackHashes().entrySet()) {
                Path file = directory.resolve("music/" + track.getKey() + ".mp3");
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) > MAX_TRACK_BYTES) return false;
                if (!hashFile(file, cancelled).equals(track.getValue())) return false;
            }
            return true;
        } catch (IOException invalid) { return false; }
    }

    private static Map<String, Path> trackPaths(Path directory, Playlist playlist) {
        Map<String, Path> paths = new LinkedHashMap<>();
        playlist.trackHashes().keySet().forEach(alias -> paths.put(alias, directory.resolve("music/" + alias + ".mp3")));
        return paths;
    }
    private static String cacheIndex(String source, String yaml, String manifest, String aliases) {
        JsonObject index = new JsonObject(); index.addProperty("format", 1); index.addProperty("sourceSha256", source);
        index.addProperty("yamlSha256", hash(yaml)); index.addProperty("manifestSha256", hash(manifest));
        index.addProperty("aliasesSha256", hash(aliases)); return index + "\n";
    }
    private static String hash(String value) { return HexFormat.of().formatHex(sha().digest(value.getBytes(StandardCharsets.UTF_8))); }
    private static String hashFile(Path path, BooleanSupplier cancelled) throws IOException {
        MessageDigest digest = sha(); long size = 0;
        try (InputStream in = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] buffer = new byte[65536];
            for (int count; (count = in.read(buffer)) != -1;) {
                check(cancelled); size += count;
                if (size > MAX_TRACK_BYTES) throw problem("cache", "track exceeds the size limit");
                digest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private static void safeDirectory(Path path) throws IOException {
        Path parent = path.getParent();
        if (parent != null) safeDirectory(parent);
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw problem("cache", "directory is a link or non-directory");
        } else Files.createDirectory(path);
    }
    private static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        Files.walkFileTree(path, new java.nio.file.SimpleFileVisitor<>() {
            @Override public java.nio.file.FileVisitResult visitFile(Path file, java.nio.file.attribute.BasicFileAttributes attributes) throws IOException {
                Files.deleteIfExists(file); return java.nio.file.FileVisitResult.CONTINUE;
            }
            @Override public java.nio.file.FileVisitResult postVisitDirectory(Path directory, IOException error) throws IOException {
                if (error != null) throw error;
                Files.deleteIfExists(directory); return java.nio.file.FileVisitResult.CONTINUE;
            }
        });
    }
    private static ZipEntry requiredFile(Map<String, ZipEntry> entries, String name) throws IOException {
        ZipEntry entry = entries.get(name);
        if (entry == null) throw problem("songpack", "missing " + name);
        return entry;
    }
    private static byte[] readEntry(ZipFile archive, ZipEntry entry, int maximum, BooleanSupplier cancelled) throws IOException {
        check(cancelled);
        try (InputStream input = archive.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(maximum + 1); check(cancelled);
            if (bytes.length > maximum || bytes.length != entry.getSize()) throw problem(entry.getName(), "metadata is oversized or truncated");
            return bytes;
        }
    }
    private static String utf8(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
    }
    private static void check(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException("Local songpack import cancelled");
    }
    private static MessageDigest sha() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    private static String requiredHeader(Map<String, String> header, String key) throws IOException {
        String value = header.get(key);
        if (value == null || value.isBlank()) throw problem("ReactiveMusic.yaml", "missing " + key);
        return value;
    }
    private static String jsonString(String value, String context) throws IOException {
        JsonElement parsed = strictJson(value, context);
        if (!parsed.isJsonPrimitive() || !parsed.getAsJsonPrimitive().isString()) throw problem(context, "expected a double-quoted string");
        String text = parsed.getAsString();
        if (text.length() > 32768 || text.chars().anyMatch(Character::isISOControl)) throw problem(context, "string is oversized or contains controls");
        return text;
    }
    private static List<String> stringArray(String value, String context) throws IOException {
        JsonElement parsed = strictJson(value, context);
        if (!parsed.isJsonArray() || parsed.getAsJsonArray().isEmpty() || parsed.getAsJsonArray().size() > MAX_EVENTS)
            throw problem(context, "events must be a nonempty inline list with at most " + MAX_EVENTS + " strings");
        List<String> values = new ArrayList<>();
        for (JsonElement element : parsed.getAsJsonArray()) {
            if (!element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) throw problem(context, "events must be strings");
            String text = element.getAsString();
            if (text.length() > 32768 || text.chars().anyMatch(Character::isISOControl)) throw problem(context, "invalid event string");
            values.add(text);
        }
        return List.copyOf(values);
    }
    private static JsonElement strictJson(String value, String context) throws IOException {
        if (value == null || value.length() > MAX_METADATA_BYTES) throw problem(context, "missing or oversized JSON");
        try (JsonReader reader = new JsonReader(new StringReader(value))) {
            reader.setLenient(false);
            JsonElement result = readJsonValue(reader, 0, new int[]{0});
            if (reader.peek() != JsonToken.END_DOCUMENT) throw problem(context, "trailing JSON data");
            return result;
        } catch (IllegalStateException | NumberFormatException error) { throw problem(context, "invalid JSON: " + error.getMessage()); }
    }
    private static JsonElement readJsonValue(JsonReader reader, int depth, int[] nodes) throws IOException {
        if (depth > 20 || ++nodes[0] > 16384) throw problem("metadata", "JSON nesting/element limit exceeded");
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                JsonObject object = new JsonObject(); reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    if (object.has(key)) throw problem("metadata", "duplicate JSON field " + key);
                    object.add(key, readJsonValue(reader, depth + 1, nodes));
                }
                reader.endObject(); yield object;
            }
            case BEGIN_ARRAY -> {
                JsonArray array = new JsonArray(); reader.beginArray();
                while (reader.hasNext()) array.add(readJsonValue(reader, depth + 1, nodes));
                reader.endArray(); yield array;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> { reader.nextNull(); yield com.google.gson.JsonNull.INSTANCE; }
            default -> throw problem("metadata", "expected a JSON value");
        };
    }
    private static String manifestString(JsonObject object, String key) throws IOException {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) throw problem("MANIFEST.json", "missing/string expected: " + key);
        return value.getAsString();
    }
    private static int manifestInteger(JsonObject object, String key, int minimum, int maximum) throws IOException {
        JsonElement value = object.get(key);
        try {
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new ArithmeticException();
            int number = value.getAsBigDecimal().intValueExact();
            if (number < minimum || number > maximum) throw new ArithmeticException();
            return number;
        } catch (ArithmeticException | NumberFormatException invalid) { throw problem("MANIFEST.json", "invalid bounded integer: " + key); }
    }
    private static void validateAliases(String aliases, Set<String> tracks) throws IOException {
        if (aliases == null || aliases.isBlank() || aliases.length() > 65536 || aliases.indexOf('\0') >= 0)
            throw problem("TRACK_ALIASES.txt", "missing, oversized, or invalid alias documentation");
        int mappings = 0;
        for (String line : aliases.split("\\R")) {
            int separator = line.indexOf(" -> ");
            if (separator < 0) continue; // Observed file contains explanatory and superseded-version headings.
            String filename = line.substring(0, separator).strip();
            if (filename.equals("Safe internal filename")) continue;
            if (!filename.endsWith(".mp3") || !tracks.contains(filename.substring(0, filename.length() - 4))
                    || line.substring(separator + 4).isBlank() || line.length() > 2048)
                throw problem("TRACK_ALIASES.txt", "alias documentation references an unknown or unsafe track");
            mappings++;
        }
        if (mappings == 0) throw problem("TRACK_ALIASES.txt", "no track mappings were found");
    }
    private static IOException problem(String location, String message) { return new IOException(location + ": " + message); }
}
