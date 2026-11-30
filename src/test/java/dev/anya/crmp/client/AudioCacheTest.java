package dev.anya.crmp.client;

import dev.anya.crmp.core.Preset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

class AudioCacheTest {
    @TempDir Path temporary;
    private static final String URL = "https://audio.example.org/preset.zip";

    @Test void validatesHashAndCachesWithoutNetworkOnSecondJoin() throws Exception {
        byte[] archive = fixture(Map.of());
        AtomicInteger requests = new AtomicInteger();
        AudioCache cache = cache(archive, requests);
        var manifest = bundle(archive);
        var first = cache.prepare(manifest, () -> false);
        var second = cache.prepare(manifest, () -> false);
        assertFalse(first.cached()); assertTrue(second.cached());
        assertEquals(1, requests.get()); assertEquals(1, cache.downloads()); assertEquals(1, cache.cacheHits());
        assertEquals(first.directory(), second.directory());
        String sounds = Files.readString(first.directory().resolve("assets/crmp_custom/sounds.json"));
        assertTrue(sounds.contains("\"stream\":true"));
        assertEquals(34, com.google.gson.JsonParser.parseString(Files.readString(first.directory().resolve("pack.mcmeta")))
                .getAsJsonObject().getAsJsonObject("pack").get("pack_format").getAsInt());
    }

    @Test void alteredExpandedCacheIsRepairedFromVerifiedArchive() throws Exception {
        byte[] archive = fixture(Map.of());
        AtomicInteger requests = new AtomicInteger();
        AudioCache cache = cache(archive, requests);
        var prepared = cache.prepare(bundle(archive), () -> false);
        Path ogg = prepared.directory().resolve("assets/crmp_custom/sounds/example.ogg");
        Files.writeString(ogg, "broken");
        cache.prepare(bundle(archive), () -> false);
        assertArrayEquals(vorbisHeader(), Files.readAllBytes(ogg));
        assertEquals(1, requests.get());
    }

    @Test void downloadOptOutStillAllowsVerifiedCacheWithoutNetwork() throws Exception {
        byte[] archive = fixture(Map.of());
        AtomicInteger requests = new AtomicInteger();
        AudioCache cache = cache(archive, requests);
        assertThrows(IOException.class, () -> cache.prepare(bundle(archive), () -> false, false));
        assertEquals(0, requests.get());
        cache.prepare(bundle(archive), () -> false);
        assertTrue(cache.prepare(bundle(archive), () -> false, false).cached());
        assertEquals(1, requests.get());
    }

    @Test void unlistedForeignCacheFilesAreRemovedBeforeReuse() throws Exception {
        byte[] archive = fixture(Map.of());
        AtomicInteger requests = new AtomicInteger();
        AudioCache cache = cache(archive, requests);
        var ready = cache.prepare(bundle(archive), () -> false);
        Path foreign = ready.directory().resolve("assets/minecraft/sounds.json");
        Files.createDirectories(foreign.getParent());
        Files.writeString(foreign, "{}");
        cache.prepare(bundle(archive), () -> false);
        assertFalse(Files.exists(foreign));
        assertEquals(1, requests.get());
    }

    @Test void malformedUtf8SoundManifestIsRejected() throws Exception {
        byte[] archive = fixture(Map.of("assets/crmp_custom/sounds.json", new byte[]{(byte) 0xc3, (byte) 0x28}));
        assertThrows(IOException.class, () -> cache(archive, new AtomicInteger()).prepare(bundle(archive), () -> false));
    }

    @Test void wrongHashNeverBecomesACacheRevision() throws Exception {
        byte[] archive = fixture(Map.of());
        var manifest = new Preset.AudioBundle(URL, "0".repeat(64), archive.length);
        assertThrows(IOException.class, () -> cache(archive, new AtomicInteger()).prepare(manifest, () -> false));
        try (var files = Files.list(temporary)) { assertEquals(0, files.count()); }
    }

    @Test void oversizedManifestAndResponseFailBeforeWriting() throws Exception {
        byte[] archive = fixture(Map.of());
        AtomicInteger calls = new AtomicInteger();
        AudioCache cache = cache(archive, calls);
        assertThrows(IOException.class, () -> cache.prepare(new Preset.AudioBundle(URL, "a".repeat(64), AudioCache.MAX_DOWNLOAD + 1), () -> false));
        assertEquals(0, calls.get());
        assertThrows(IOException.class, () -> cache.prepare(new Preset.AudioBundle(URL, hash(archive), archive.length - 1), () -> false));
        assertEquals(0, cache.downloads());
    }

    @Test void failedOrCanceledTransferRetainsPriorCache() throws Exception {
        byte[] archive = fixture(Map.of());
        AudioCache good = cache(archive, new AtomicInteger());
        Path previous = good.prepare(bundle(archive), () -> false).directory();
        byte[] changed = fixture(Map.of("assets/crmp_custom/sounds/second.ogg", vorbisHeader()));
        AudioCache truncated = new AudioCache(temporary, uri -> new AudioCache.Body(new ByteArrayInputStream(new byte[0]), changed.length, () -> {}), Long.MAX_VALUE);
        assertThrows(IOException.class, () -> truncated.prepare(bundle(changed), () -> false));
        assertTrue(Files.exists(previous.resolve("pack.mcmeta")));
        assertThrows(CancellationException.class, () -> good.prepare(bundle(archive), () -> true));
        assertTrue(Files.exists(previous.resolve("pack.mcmeta")));
    }

    @Test void rejectsTraversalExecutablesForeignNamespaceAndMalformedOgg() throws Exception {
        for (String file : new String[]{"../escape", "assets/crmp_custom/sounds/code.exe", "assets/minecraft/sounds/music.ogg"}) {
            byte[] archive = fixture(Map.of(file, vorbisHeader()));
            assertThrows(IOException.class, () -> cache(archive, new AtomicInteger()).prepare(bundle(archive), () -> false), file);
        }
        byte[] archive = fixture(Map.of("assets/crmp_custom/sounds/bad.ogg", new byte[64]));
        assertThrows(IOException.class, () -> cache(archive, new AtomicInteger()).prepare(bundle(archive), () -> false));
    }

    @Test void rejectsZipBombAndMissingSoundReference() throws Exception {
        byte[] bomb = fixture(Map.of("assets/crmp_custom/sounds/large.ogg", new byte[(int) AudioCache.MAX_FILE + 1]));
        assertThrows(IOException.class, () -> cache(bomb, new AtomicInteger()).prepare(bundle(bomb), () -> false));
        byte[] bad = fixture(Map.of("assets/crmp_custom/sounds.json", "{\"example\":{\"sounds\":[\"minecraft:missing\"]}}".getBytes()));
        assertThrows(IOException.class, () -> cache(bad, new AtomicInteger()).prepare(bundle(bad), () -> false));
    }

    @Test void rejectsUnsafeNetworkDestinationsWithoutFetching() throws Exception {
        for (String url : new String[]{"http://audio.example.org/a.zip", "https://127.0.0.1/a.zip", "https://localhost/a.zip", "https://name:password@audio.example.org/a.zip", "https://audio.example.org:8443/a.zip", "https://audio.internal/a.zip", "https://audio..example.org/a.zip"})
            assertThrows(IOException.class, () -> PinnedHttps.validateUri(URI.create(url)), url);
        for (String ip : new String[]{"127.0.0.1", "10.0.0.1", "172.16.0.1", "192.168.1.1", "169.254.169.254", "100.64.0.1", "0.0.0.0", "198.51.100.1", "203.0.113.1", "::1", "fc00::1", "2001:db8::1", "100::1"})
            assertThrows(IOException.class, () -> PinnedHttps.validateAddress(InetAddress.getByName(ip)), ip);
        assertDoesNotThrow(() -> PinnedHttps.validateAddress(InetAddress.getByName("93.184.216.34")));
    }

    @Test void measuresTransferBudgetWithoutBlockingCallingGameThread() throws Exception {
        byte[] noise = new byte[65536];
        new java.util.Random(13).nextBytes(noise);
        System.arraycopy(vorbisHeader(), 0, noise, 0, vorbisHeader().length);
        byte[] archive = fixture(Map.of("assets/crmp_custom/sounds/noise.ogg", noise));
        AudioCache cache = new AudioCache(temporary, uri -> new AudioCache.Body(new ByteArrayInputStream(archive), archive.length, () -> {}), AudioCache.BYTES_PER_SECOND);
        long start = System.nanoTime();
        java.util.concurrent.CompletableFuture<Void> work = java.util.concurrent.CompletableFuture.runAsync(() -> {
            try { cache.prepare(bundle(archive), () -> false); } catch (Exception e) { throw new RuntimeException(e); }
        });
        assertFalse(work.isDone());
        work.get(5, java.util.concurrent.TimeUnit.SECONDS);
        double elapsedMs = (System.nanoTime() - start) / 1_000_000d;
        double budgetMs = archive.length * 1000d / AudioCache.BYTES_PER_SECOND;
        assertTrue(elapsedMs >= budgetMs * .95, "download exceeded configured bandwidth");
        System.out.printf("CRMP_PERF transfer_bytes=%d elapsed_ms=%.3f budget_ms=%.3f%n", archive.length, elapsedMs, budgetMs);
    }

    private AudioCache cache(byte[] bytes, AtomicInteger requests) {
        return new AudioCache(temporary, uri -> { requests.incrementAndGet(); return new AudioCache.Body(new ByteArrayInputStream(bytes), bytes.length, () -> {}); }, Long.MAX_VALUE);
    }
    private static Preset.AudioBundle bundle(byte[] bytes) throws Exception { return new Preset.AudioBundle(URL, hash(bytes), bytes.length); }
    private static String hash(byte[] bytes) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
    private static byte[] vorbisHeader() {
        byte[] bytes = new byte[64];
        System.arraycopy("OggS".getBytes(), 0, bytes, 0, 4);
        System.arraycopy("\u0001vorbis".getBytes(), 0, bytes, 28, 7);
        return bytes;
    }
    private static byte[] fixture(Map<String, byte[]> overrides) throws IOException {
        Map<String, byte[]> entries = new LinkedHashMap<>();
        entries.put("assets/crmp_custom/sounds.json", "{\"example\":{\"sounds\":[\"crmp_custom:example\"]}}".getBytes());
        entries.put("assets/crmp_custom/sounds/example.ogg", vorbisHeader());
        entries.putAll(overrides);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var entry : entries.entrySet()) { zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue()); zip.closeEntry(); }
        }
        return bytes.toByteArray();
    }
}
