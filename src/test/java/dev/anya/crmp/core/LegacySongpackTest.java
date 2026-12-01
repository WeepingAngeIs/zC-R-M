package dev.anya.crmp.core;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Metadata and synthetic byte fixtures only; no private recordings are test resources. */
class LegacySongpackTest {
    @TempDir Path temporary;
    private static final String YAML_SHA = "60fc974b5402c7d861fe826709fb55d300037d554a0cbd17d7bf46c473a6d019";

    @Test void exactSourceMetadataHasAll92EntriesAnd32Tracks() throws Exception {
        Fixture fixture = actual();
        assertEquals(YAML_SHA, hash(fixture.yaml().getBytes(StandardCharsets.UTF_8)));
        var playlist = parse(fixture);
        assertEquals("Cobblemon Unyielding", playlist.name());
        assertEquals("2.3.6", playlist.version());
        assertEquals(92, playlist.entries().size());
        assertEquals(32, playlist.trackHashes().size());
        assertEquals("SHORT", playlist.switchSpeed());
        assertEquals("SHORT", playlist.delayLength());
        assertTrue(playlist.entries().stream().allMatch(e -> e.forceStopMusicOnChanged() && e.forceStartMusicOnValid()));
        assertTrue(playlist.preset().tracks().values().stream().allMatch(t -> t.sound().startsWith("crmp_local:")));
    }

    @Test void actualBeachPriorityIsPreservedEvenUnderwaterOrDeepUnderground() throws Exception {
        var playlist = parse(actual());
        MusicContext beach = world("minecraft:overworld", "biomeswevegone:rainbow_beach", false, true, true, true, Set.of());
        assertEquals(List.of("time_gear"), songs(playlist, beach));
        assertEquals(List.of("plains_night"), songs(playlist, night(beach)));
        assertEquals(List.of("pinwheel"), songs(playlist,
                world("twilightforest:twilight_forest", "twilightforest:enchanted_forest", true, true, true, false, Set.of())));
    }

    @Test void actualDesertSavannaNightCaveAndDimensionMappingsStayExact() throws Exception {
        var playlist = parse(actual());
        assertEquals(List.of("route111_desert"), songs(playlist, world("minecraft:desert")));
        assertEquals(List.of("route111_desert"), songs(playlist, world("minecraft:savanna")));
        assertEquals(List.of("plains_night"), songs(playlist, night(world("minecraft:desert"))));
        assertEquals(List.of("mtmoon_frlg", "mtmoon_soulsilver", "meteor_falls", "ruins_alph"),
                songs(playlist, world("minecraft:overworld", "minecraft:desert", false, true, true, false, Set.of())));
        assertEquals(List.of("cave_night"), songs(playlist,
                world("minecraft:overworld", "minecraft:desert", true, true, true, false, Set.of())));
        assertEquals(List.of("nether"), songs(playlist,
                world("minecraft:the_nether", "minecraft:nether_wastes", false, false, false, false, Set.of())));
        assertEquals(List.of("distortion"), songs(playlist,
                world("minecraft:the_end", "minecraft:the_end", false, false, false, false, Set.of())));
    }

    @Test void actualPlainsAndFallbackAreNotRecreatedFromTheBetaExamples() throws Exception {
        var playlist = parse(actual());
        assertEquals(List.of("pewter"), songs(playlist, world("minecraft:plains")));
        assertEquals(List.of("plains_night"), songs(playlist, night(world("minecraft:plains"))));
        // The exact supplied v4 has an unconditional final Overworld pool. Keep
        // this documented source behavior rather than silently inventing a rule.
        assertEquals(List.of("virbank", "driftveil", "pewter", "azalea", "rustboro"),
                songs(playlist, night(world("example:unknown_biome"))));
        assertNull(RuleEngine.select(playlist.preset(), world("minecraft:plains")),
                "The generic matcher must not accidentally flatten ordered boolean expressions");
    }

    @Test void menuAndCreditsAreSeparateFromAmbientWorldRules() throws Exception {
        var playlist = parse(actual());
        MusicContext menu = new MusicContext(true, "", "", Set.of(), false, "clear", false, false, false);
        assertNull(playlist.select(menu, false));
        Preset.Rule credits = playlist.select(menu, true);
        assertEquals(List.of("distortion"), credits.songs().stream().map(Preset.Choice::track).toList());
        assertEquals(List.of("CREDITS"), playlist.entry(credits.id()).events());
        assertEquals(credits, playlist.select(world("biomeswevegone:rainbow_beach"), true));
    }

    @Test void eventsAreAndGroupsOfOrAlternativesAndNamespacedIdsAreExact() throws Exception {
        Fixture fixture = minimal("""
                  - events: ["DIM=OVERWORLD", "BIOME=minecraft:desert || UNDERWATER"]
                    forceStopMusicOnChanged: true
                    forceStartMusicOnValid: false
                    songs:
                      - "first"
                  - events: ["DIM=OVERWORLD", "BIOME=desert"]
                    songs:
                      - "second"
                  - events: ["DIM=NETHER"]
                    songs:
                      - "third"
                """);
        var playlist = parse(fixture);
        assertEquals(List.of("first"), songs(playlist, world("minecraft:desert")));
        assertEquals(List.of("second"), songs(playlist, world("example:desert")));
        assertEquals(List.of("second"), songs(playlist, world("example:lush_desert")));
        assertEquals(List.of("first"), songs(playlist,
                world("minecraft:overworld", "example:blank", false, false, false, true, Set.of())));
        assertEquals(List.of("third"), songs(playlist,
                world("minecraft:the_nether", "minecraft:desert", false, false, false, false, Set.of())));
        assertFalse(playlist.entries().getFirst().forceStartMusicOnValid());
        assertTrue(playlist.entries().getFirst().forceStopMusicOnChanged());
    }

    @Test void legacyCategoryAndNamespacedModdedTagsUseLoadedTagIds() throws Exception {
        var actual = parse(actual());
        assertEquals(List.of("time_gear"), songs(actual,
                world("minecraft:overworld", "example:unusual", false, false, false, false, Set.of("c:is_beach"))));
        Fixture fixture = minimal("""
                  - events: ["BIOMETAG=example:melodic"]
                    songs:
                      - "first"
                """);
        assertEquals(List.of("first"), songs(parse(fixture),
                world("example:world", "example:unusual", false, false, false, false, Set.of("example:melodic"))));
        assertNull(parse(fixture).select(world("example:melodic"), false));
    }

    @Test void duplicateSongChoicesRetainRelativeWeight() throws Exception {
        var playlist = parse(minimal("""
                  - events: ["DIM=OVERWORLD"]
                    songs:
                      - "first"
                      - "first"
                      - "second"
                """));
        Preset.Rule rule = playlist.select(world("minecraft:plains"), false);
        assertEquals(List.of("first", "first", "second"), rule.songs().stream().map(Preset.Choice::track).toList());
        assertEquals(List.of(1, 1, 1), rule.songs().stream().map(Preset.Choice::weight).toList());
    }

    @Test void unsupportedConditionsYamlAndInconsistentMetadataAreRejected() throws Exception {
        Fixture fixture = oneTrack();
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml().replace("DIM=OVERWORLD", "BIOME=desert && NIGHT"), fixture.manifest(), fixture.aliases()));
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml().replace("DIM=OVERWORLD", "BIOMETAG=UNRECOGNIZED"), fixture.manifest(), fixture.aliases()));
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml().replace("DIM=OVERWORLD", "DAY ||"), fixture.manifest(), fixture.aliases()));
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml().replace("  - events:", "  - events: &arbitrary "), fixture.manifest(), fixture.aliases()));
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml(), fixture.manifest().replace("\"entry_count\":1", "\"entry_count\":2"), fixture.aliases()));
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml(), fixture.manifest().replace("\"track_count\":1", "\"track_count\":2"), fixture.aliases()));
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml(), fixture.manifest().replaceFirst("\\{", "{\"name\":\"duplicate\","), fixture.aliases()));
        assertThrows(IOException.class, () -> LegacySongpack.parseMetadata(fixture.yaml(), fixture.manifest(), "../escape.mp3 -> private\n"));
    }

    @Test void localImportValidatesAllHashesAndReusesVerifiedCache() throws Exception {
        Fixture fixture = actual(); Path zip = writeZip(fixture, Map.of()); Path cache = temporary.resolve("cache");
        String sourceHash = hash(Files.readAllBytes(zip));
        var first = LegacySongpack.load(zip, cache, () -> false);
        assertFalse(first.cacheHit()); assertEquals(sourceHash, first.sha256()); assertEquals(32, first.tracks().size());
        assertEquals(List.of("pewter"), songs(first.playlist(), world("minecraft:plains")));
        assertEquals(first.directory().resolve("music/pewter.mp3"), first.tracks().get("pewter"));
        assertFalse(Files.exists(first.directory().resolve("ReactiveMusic.yaml")));
        assertFalse(Files.exists(first.directory().resolve("TRACK_ALIASES.txt")));
        var reused = LegacySongpack.load(zip, cache, () -> false);
        assertTrue(reused.cacheHit()); assertEquals(first.directory(), reused.directory());
        assertEquals(sourceHash, hash(Files.readAllBytes(zip)), "source ZIP must stay untouched");
        try (var paths = Files.list(cache)) { assertEquals(1, paths.count(), "temporary snapshots must be removed"); }
    }

    @Test void tamperedCacheIsRebuiltFromTheUnchangedVerifiedSource() throws Exception {
        Fixture fixture = oneTrack(); Path zip = writeZip(fixture, Map.of()); Path cache = temporary.resolve("cache");
        var first = LegacySongpack.load(zip, cache, () -> false);
        Files.writeString(first.tracks().get("first"), "tampered");
        var repaired = LegacySongpack.load(zip, cache, () -> false);
        assertFalse(repaired.cacheHit());
        assertArrayEquals(fixture.tracks().get("first"), Files.readAllBytes(repaired.tracks().get("first")));
    }

    @Test void badHashMissingMetadataAndUnexpectedFilesNeverPublishACache() throws Exception {
        Fixture fixture = oneTrack();
        JsonObject manifest = com.google.gson.JsonParser.parseString(fixture.manifest()).getAsJsonObject();
        manifest.getAsJsonObject("sha256").addProperty("first.mp3", "0".repeat(64));
        Fixture bad = new Fixture(fixture.yaml(), manifest.toString(), fixture.aliases(), fixture.tracks());
        Path cache = temporary.resolve("cache");
        assertThrows(IOException.class, () -> LegacySongpack.load(writeZip(bad, Map.of()), cache, () -> false));
        assertThrows(IOException.class, () -> LegacySongpack.load(writeZip(fixture, Map.of("../escape.mp3", new byte[]{1})), cache, () -> false));
        assertThrows(IOException.class, () -> LegacySongpack.load(writeZip(fixture, Map.of("run.exe", new byte[]{1})), cache, () -> false));
        Path missing = temporary.resolve("missing.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(missing))) { add(zip, "ReactiveMusic.yaml", fixture.yaml().getBytes(StandardCharsets.UTF_8)); }
        assertThrows(IOException.class, () -> LegacySongpack.load(missing, cache, () -> false));
        try (var paths = Files.list(cache)) { assertEquals(0, paths.count()); }
    }

    @Test void sourceSizeTrackSizeEntryCountAndCancellationAreBounded() throws Exception {
        Path oversized = temporary.resolve("oversized.zip");
        try (var channel = Files.newByteChannel(oversized, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            channel.position(LegacySongpack.MAX_ZIP_BYTES); channel.write(java.nio.ByteBuffer.wrap(new byte[]{0}));
        }
        assertThrows(IOException.class, () -> LegacySongpack.load(oversized, temporary.resolve("too-large"), () -> false));
        Fixture fixture = oneTrack();
        Path largeTrack = temporary.resolve("large-track.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(largeTrack))) {
            addMetadata(zip, fixture);
            zip.putNextEntry(new ZipEntry("music/first.mp3"));
            byte[] block = new byte[65536];
            for (int i = 0; i <= LegacySongpack.MAX_TRACK_BYTES / block.length; i++) zip.write(block);
            zip.closeEntry();
        }
        assertThrows(IOException.class, () -> LegacySongpack.load(largeTrack, temporary.resolve("large-track-cache"), () -> false));
        Map<String, byte[]> many = new LinkedHashMap<>();
        for (int i = 0; i < 513; i++) many.put("CHANGELOG_" + i + ".txt", new byte[]{1});
        assertThrows(IOException.class, () -> LegacySongpack.load(writeZip(fixture, many), temporary.resolve("many-cache"), () -> false));
        AtomicInteger calls = new AtomicInteger(); Path cancelledCache = temporary.resolve("cancelled-cache");
        assertThrows(CancellationException.class, () -> LegacySongpack.load(writeZip(fixture, Map.of()), cancelledCache, () -> calls.incrementAndGet() > 4));
        if (Files.exists(cancelledCache)) try (var paths = Files.list(cancelledCache)) { assertEquals(0, paths.count()); }
    }

    @Test void sourceAndCacheLinksAreRejected() throws Exception {
        Path zip = writeZip(oneTrack(), Map.of()); Path link = temporary.resolve("linked.zip");
        Files.createSymbolicLink(link, zip);
        assertThrows(IOException.class, () -> LegacySongpack.load(link, temporary.resolve("cache"), () -> false));
        Path real = Files.createDirectory(temporary.resolve("real-cache")); Path cacheLink = temporary.resolve("cache-link");
        Files.createSymbolicLink(cacheLink, real);
        assertThrows(IOException.class, () -> LegacySongpack.load(zip, cacheLink, () -> false));
    }

    @Test void pruningProtectsCurrentPreviousAndNeverTraversesLinksOrUnrelatedFiles() throws Exception {
        Path cache = Files.createDirectory(temporary.resolve("prune-cache"));
        String current = "a".repeat(64), previous = "b".repeat(64), old = "c".repeat(64), linked = "d".repeat(64);
        Path currentDir = fakeCached(cache, current, 16, 1);
        Path previousDir = fakeCached(cache, previous, 16, 2);
        Path oldDir = fakeCached(cache, old, 16, 3);
        Path outside = Files.createDirectory(temporary.resolve("outside"));
        Path privateFile = Files.writeString(outside.resolve("private.txt"), "must remain untouched");
        Files.createSymbolicLink(oldDir.resolve("external-link"), outside);
        Files.createSymbolicLink(cache.resolve(linked), outside);
        Path unrelated = Files.writeString(cache.resolve("keep-this-note.txt"), "not a cache artifact");
        var result = LegacySongpack.prune(cache, Set.of(current, previous), 160);
        assertEquals(1, result.removedDirectories()); assertEquals(160, result.retainedBytes()); assertFalse(result.aboveBudget());
        assertTrue(Files.exists(currentDir)); assertTrue(Files.exists(previousDir)); assertFalse(Files.exists(oldDir));
        assertTrue(Files.isSymbolicLink(cache.resolve(linked))); assertTrue(Files.exists(unrelated));
        assertEquals("must remain untouched", Files.readString(privateFile));
        assertFalse(Files.exists(cache.resolve(old + ".decoder-v1.validated")));
    }

    @Test void pruningEvictsOldestUnprotectedRevisionAndOrphanDecoderMarkers() throws Exception {
        Path cache = Files.createDirectory(temporary.resolve("prune-age-cache"));
        String older = "a".repeat(64), newer = "b".repeat(64), orphan = "e".repeat(64);
        Path olderDir = fakeCached(cache, older, 16, 1), newerDir = fakeCached(cache, newer, 16, 2);
        Path orphanStamp = Files.writeString(cache.resolve(orphan + ".decoder-v1.validated"), orphan);
        var result = LegacySongpack.prune(cache, Set.of(), 80);
        assertFalse(Files.exists(olderDir)); assertTrue(Files.exists(newerDir)); assertFalse(Files.exists(orphanStamp));
        assertEquals(80, result.retainedBytes()); assertEquals(1, result.removedDirectories());
    }

    @Test void pruningReportsProtectedOverBudgetAndRejectsLinkedRoots() throws Exception {
        Path cache = Files.createDirectory(temporary.resolve("protected-cache")); String active = "a".repeat(64);
        Path protectedDir = fakeCached(cache, active, 16, 1);
        var result = LegacySongpack.prune(cache, Set.of(active), 1);
        assertTrue(result.aboveBudget()); assertEquals(0, result.removedDirectories()); assertTrue(Files.exists(protectedDir));
        Path link = temporary.resolve("prune-linked-root"); Files.createSymbolicLink(link, cache);
        assertThrows(IOException.class, () -> LegacySongpack.prune(link, Set.of(active)));
        assertThrows(IOException.class, () -> LegacySongpack.prune(cache, Set.of("../outside")));
    }

    private static Path fakeCached(Path root, String hash, int size, long modified) throws IOException {
        Path directory = Files.createDirectory(root.resolve(hash));
        Files.write(directory.resolve("synthetic.mp3"), new byte[size]);
        Files.writeString(root.resolve(hash + ".decoder-v1.validated"), hash);
        Files.setLastModifiedTime(directory, java.nio.file.attribute.FileTime.fromMillis(modified));
        return directory;
    }

    private record Fixture(String yaml, String manifest, String aliases, Map<String, byte[]> tracks) {}
    private static Fixture actual() throws Exception {
        try (var stream = LegacySongpackTest.class.getResourceAsStream("/legacy/unyielding-v4/ReactiveMusic.yaml")) {
            assertNotNull(stream); return fixture(new String(stream.readAllBytes(), StandardCharsets.UTF_8), "Cobblemon Unyielding", "2.3.6");
        }
    }
    private static Fixture oneTrack() throws Exception {
        return minimal("""
                  - events: ["DIM=OVERWORLD"]
                    songs:
                      - "first"
                """);
    }
    private static Fixture minimal(String entries) throws Exception {
        // Java text blocks strip common indentation; restore the source dialect's two-space entry indentation.
        StringBuilder indented = new StringBuilder();
        int common = entries.lines().filter(line -> !line.isBlank())
                .mapToInt(line -> line.length() - line.stripLeading().length()).min().orElse(0);
        for (String line : entries.split("\\R")) if (!line.isBlank()) indented.append("  ").append(line.substring(common)).append('\n');
        return fixture("name: \"Fixture\"\nversion: \"1\"\nmusicSwitchSpeed: SHORT\nmusicDelayLength: SHORT\nentries:\n" + indented, "Fixture", "1");
    }
    private static Fixture fixture(String yaml, String name, String version) throws Exception {
        Map<String, byte[]> tracks = new LinkedHashMap<>();
        var aliases = Pattern.compile("(?m)^      - \"([a-z0-9_]+)\"\\s*$").matcher(yaml);
        while (aliases.find()) tracks.putIfAbsent(aliases.group(1), ("Original synthetic byte fixture: " + aliases.group(1)).getBytes(StandardCharsets.UTF_8));
        JsonObject manifest = new JsonObject(); manifest.addProperty("name", name); manifest.addProperty("version", version);
        manifest.addProperty("track_count", tracks.size());
        manifest.addProperty("entry_count", yaml.lines().filter(line -> line.startsWith("  - events:")).count());
        JsonObject hashes = new JsonObject(); StringBuilder aliasText = new StringBuilder();
        for (var track : tracks.entrySet()) {
            hashes.addProperty(track.getKey() + ".mp3", hash(track.getValue()));
            aliasText.append(track.getKey()).append(".mp3 -> Original CI byte fixture\n");
        }
        manifest.add("sha256", hashes); return new Fixture(yaml, manifest.toString(), aliasText.toString(), tracks);
    }
    private static LegacySongpack.Playlist parse(Fixture fixture) throws IOException {
        return LegacySongpack.parseMetadata(fixture.yaml(), fixture.manifest(), fixture.aliases());
    }
    private Path writeZip(Fixture fixture, Map<String, byte[]> extra) throws IOException {
        Path path = temporary.resolve("fixture-" + java.util.UUID.randomUUID() + ".zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(path))) {
            addMetadata(zip, fixture);
            for (var track : fixture.tracks().entrySet()) add(zip, "music/" + track.getKey() + ".mp3", track.getValue());
            for (var entry : extra.entrySet()) add(zip, entry.getKey(), entry.getValue());
        }
        return path;
    }
    private static void addMetadata(ZipOutputStream zip, Fixture fixture) throws IOException {
        add(zip, "ReactiveMusic.yaml", fixture.yaml().getBytes(StandardCharsets.UTF_8));
        add(zip, "MANIFEST.json", fixture.manifest().getBytes(StandardCharsets.UTF_8));
        add(zip, "TRACK_ALIASES.txt", fixture.aliases().getBytes(StandardCharsets.UTF_8));
    }
    private static void add(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name)); zip.write(bytes); zip.closeEntry();
    }
    private static String hash(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    private static List<String> songs(LegacySongpack.Playlist playlist, MusicContext context) {
        var rule = playlist.select(context, false); assertNotNull(rule);
        return rule.songs().stream().map(Preset.Choice::track).toList();
    }
    private static MusicContext world(String biome) { return world("minecraft:overworld", biome, false, false, false, false, Set.of()); }
    private static MusicContext world(String dimension, String biome, boolean night, boolean underground, boolean deep, boolean underwater, Set<String> tags) {
        return new MusicContext(false, dimension, biome, tags, night, "clear", underground, deep, underwater);
    }
    private static MusicContext night(MusicContext context) {
        return world(context.dimension(), context.biome(), true, context.underground(), context.deepUnderground(), context.underwater(), context.biomeTags());
    }
}
