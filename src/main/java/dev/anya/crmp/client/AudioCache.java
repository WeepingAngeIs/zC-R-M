package dev.anya.crmp.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.anya.crmp.core.Preset;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.nio.ByteBuffer;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Audio is data only: bounded HTTPS, content-addressed ZIPs, validated Ogg files and sanitized pack metadata. */
public final class AudioCache {
    public static final long MAX_DOWNLOAD = 32L * 1024 * 1024;
    public static final long MAX_UNPACKED = 128L * 1024 * 1024;
    public static final long MAX_FILE = 16L * 1024 * 1024;
    public static final int MAX_ENTRIES = 512;
    public static final long BYTES_PER_SECOND = 256L * 1024;
    public static final long MAX_CACHE = 512L * 1024 * 1024;
    private static final String PREFIX = "assets/crmp_custom/";
    private static final String SOUNDS = PREFIX + "sounds.json";
    private static final Gson GSON = new Gson();
    private final Path root;
    private final Transport transport;
    private final long rate;
    private final AtomicLong downloads = new AtomicLong(), hits = new AtomicLong(), bytes = new AtomicLong();
    private volatile Set<String> protectedHashes = Set.of();

    @FunctionalInterface interface Transport { Body open(URI uri) throws IOException; }
    static final class Body implements AutoCloseable {
        final InputStream stream;
        final long length;
        final Closeable owner;
        Body(InputStream stream, long length, Closeable owner) { this.stream = stream; this.length = length; this.owner = owner; }
        @Override public void close() throws IOException { try { stream.close(); } finally { owner.close(); } }
    }
    public record Prepared(Path directory, String sha256, boolean cached) {}

    public AudioCache(Path root) { this(root, PinnedHttps::open, BYTES_PER_SECOND); }
    AudioCache(Path root, Transport transport, long rate) {
        this.root = root.toAbsolutePath().normalize();
        this.transport = transport;
        this.rate = Math.max(1, rate);
    }

    public synchronized Prepared prepare(Preset.AudioBundle bundle, BooleanSupplier cancelled) throws IOException {
        return prepare(bundle, cancelled, true);
    }

    public synchronized Prepared prepare(Preset.AudioBundle bundle, BooleanSupplier cancelled, boolean allowDownload) throws IOException {
        if (bundle == null) throw new IOException("No audio bundle specified");
        if (bundle.sha256() == null || !bundle.sha256().matches("[a-f0-9]{64}")) throw new IOException("Audio SHA-256 must contain 64 lowercase hex digits");
        if (bundle.bytes() < 1 || bundle.bytes() > MAX_DOWNLOAD) throw new IOException("Audio ZIP must be 1–32 MiB or smaller");
        URI uri;
        try { uri = URI.create(bundle.url()); } catch (RuntimeException e) { throw new IOException("Invalid audio URL", e); }
        PinnedHttps.validateUri(uri);
        Files.createDirectories(root);
        Path archive = root.resolve(bundle.sha256() + ".zip");
        Path pack = root.resolve(bundle.sha256());
        boolean cached = Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS)
                && Files.size(archive) == bundle.bytes() && digest(archive, cancelled).equals(bundle.sha256());
        if (!cached && !allowDownload) throw new IOException("New audio downloads are disabled and this bundle is not in the verified cache");
        trimToBudget(bundle.sha256(), bundle.bytes() + MAX_UNPACKED);
        if (!cached) {
            Files.deleteIfExists(archive);
            download(uri, bundle, archive, cancelled);
        } else hits.incrementAndGet();
        check(cancelled);
        // Verify the immutable expanded cache on each use; work remains off the game thread.
        if (!validExpanded(pack, cancelled)) sanitize(archive, pack, cancelled);
        return new Prepared(pack, bundle.sha256(), cached);
    }

    private void download(URI uri, Preset.AudioBundle bundle, Path destination, BooleanSupplier cancelled) throws IOException {
        Path partial = Files.createTempFile(root, "download-", ".part");
        try (Body body = transport.open(uri); OutputStream out = Files.newOutputStream(partial)) {
            if (body.length != bundle.bytes() || body.length > MAX_DOWNLOAD)
                throw new IOException("Audio Content-Length does not match the approved manifest or exceeds 32 MiB");
            MessageDigest hash = sha();
            byte[] buffer = new byte[8192];
            long total = 0, start = System.nanoTime();
            while (total < body.length) {
                check(cancelled);
                int n = body.stream.read(buffer, 0, (int) Math.min(buffer.length, body.length - total));
                if (n < 0) throw new IOException("Audio download ended early; previous revision retained");
                if (n == 0) continue;
                total += n;
                if (total > MAX_DOWNLOAD) throw new IOException("Audio download exceeds 32 MiB");
                out.write(buffer, 0, n);
                hash.update(buffer, 0, n);
                bytes.addAndGet(n);
                long due = start + (long) (total * (1_000_000_000d / rate));
                while (System.nanoTime() < due) {
                    check(cancelled);
                    LockSupport.parkNanos(Math.min(20_000_000L, due - System.nanoTime()));
                }
            }
            if (!HexFormat.of().formatHex(hash.digest()).equals(bundle.sha256())) throw new IOException("Audio SHA-256 mismatch; previous revision retained");
            check(cancelled);
        } catch (Throwable failure) {
            Files.deleteIfExists(partial);
            throw failure;
        }
        move(partial, destination);
        downloads.incrementAndGet();
    }

    private void sanitize(Path archive, Path destination, BooleanSupplier cancelled) throws IOException {
        Path stage = Files.createTempDirectory(root, "unpack-");
        Map<String, String> hashes = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        byte[] sounds = null;
        long total = 0;
        int count = 0;
        try {
            try (ZipInputStream zip = new ZipInputStream(Files.newInputStream(archive))) {
                ZipEntry entry;
                byte[] buffer = new byte[8192];
                while ((entry = zip.getNextEntry()) != null) {
                    check(cancelled);
                    if (++count > MAX_ENTRIES) throw new IOException("Audio ZIP has more than 512 entries");
                    String name = entry.getName();
                    if (!seen.add(name)) throw new IOException("Duplicate ZIP entry: " + name);
                    if (!safePath(name)) throw new IOException("Unsafe ZIP entry: " + name);
                    if (entry.isDirectory()) {
                        if (!name.equals("assets/") && !name.equals(PREFIX) && !name.startsWith(PREFIX + "sounds/"))
                            throw new IOException("Unexpected directory in audio ZIP: " + name);
                        continue;
                    }
                    boolean soundJson = name.equals(SOUNDS);
                    boolean audio = name.startsWith(PREFIX + "sounds/") && name.endsWith(".ogg");
                    if (!soundJson && !audio && !name.equals("pack.mcmeta")) throw new IOException("Audio bundle contains an unsupported file: " + name);
                    long limit = soundJson || name.equals("pack.mcmeta") ? 1024 * 1024 : MAX_FILE;
                    if (entry.getSize() > limit) throw new IOException("Audio ZIP entry exceeds per-file limit");
                    Path output = stage.resolve(name);
                    Files.createDirectories(output.getParent());
                    long size = 0;
                    MessageDigest hash = sha();
                    ByteArrayOutputStream prefix = new ByteArrayOutputStream();
                    try (OutputStream out = Files.newOutputStream(output)) {
                        for (int n; (n = zip.read(buffer)) != -1;) {
                            check(cancelled);
                            size += n;
                            total += n;
                            if (size > limit || total > MAX_UNPACKED) throw new IOException("Audio ZIP expands beyond the allowed size");
                            out.write(buffer, 0, n);
                            hash.update(buffer, 0, n);
                            if (prefix.size() < 128) prefix.write(buffer, 0, Math.min(n, 128 - prefix.size()));
                        }
                    }
                    if (audio && !isVorbis(prefix.toByteArray())) throw new IOException("Expected an Ogg Vorbis audio file: " + name);
                    if (soundJson) sounds = Files.readAllBytes(output);
                    hashes.put(name, HexFormat.of().formatHex(hash.digest()));
                }
            }
            if (sounds == null) throw new IOException("Audio ZIP is missing assets/crmp_custom/sounds.json");
            String cleaned = sanitizeSounds(StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(sounds)).toString(), hashes.keySet());
            Files.writeString(stage.resolve(SOUNDS), cleaned);
            Files.writeString(stage.resolve("pack.mcmeta"), "{\"pack\":{\"pack_format\":34,\"description\":\"CRMP verified audio\"}}");
            hashes.put(SOUNDS, digest(stage.resolve(SOUNDS), cancelled));
            hashes.put("pack.mcmeta", digest(stage.resolve("pack.mcmeta"), cancelled));
            Files.writeString(stage.resolve(".crmp-manifest.json"), GSON.toJson(hashes));
            check(cancelled);
            deleteTree(destination);
            move(stage, destination);
        } catch (Throwable failure) {
            deleteTree(stage);
            throw failure;
        }
    }

    private static String sanitizeSounds(String json, Set<String> files) throws IOException {
        try {
            JsonObject input = JsonParser.parseString(json).getAsJsonObject();
            if (input.size() == 0 || input.size() > 256) throw new IOException("sounds.json must define 1–256 events");
            JsonObject output = new JsonObject();
            for (var event : input.entrySet()) {
                if (!event.getKey().matches("[a-z0-9_./-]{1,128}") || event.getKey().contains("..")) throw new IOException("Invalid custom sound event name");
                JsonObject definition = event.getValue().getAsJsonObject();
                JsonArray sounds = definition.getAsJsonArray("sounds");
                if (sounds == null || sounds.isEmpty() || sounds.size() > 64) throw new IOException("Sound event requires 1–64 file references");
                JsonArray cleanSounds = new JsonArray();
                for (JsonElement sound : sounds) {
                    String name = sound.isJsonPrimitive() ? sound.getAsString() : sound.getAsJsonObject().get("name").getAsString();
                    if (!name.matches("crmp_custom:[a-z0-9_./-]{1,160}") || name.contains("..")) throw new IOException("Custom audio may only refer to crmp_custom files");
                    if (!files.contains(PREFIX + "sounds/" + name.substring("crmp_custom:".length()) + ".ogg")) throw new IOException("Missing Ogg file for sound " + name);
                    if (sound.isJsonObject() && sound.getAsJsonObject().has("type") && !sound.getAsJsonObject().get("type").getAsString().equals("file"))
                        throw new IOException("Event references are not allowed in custom audio");
                    JsonObject clean = new JsonObject();
                    clean.addProperty("name", name);
                    clean.addProperty("stream", true);
                    cleanSounds.add(clean);
                }
                JsonObject cleanEvent = new JsonObject();
                cleanEvent.addProperty("replace", true);
                cleanEvent.add("sounds", cleanSounds);
                output.add(event.getKey(), cleanEvent);
            }
            return GSON.toJson(output);
        } catch (IllegalStateException | NullPointerException | com.google.gson.JsonParseException e) {
            throw new IOException("Invalid sounds.json: " + e.getMessage(), e);
        }
    }

    private static boolean safePath(String path) {
        return !path.isEmpty() && path.length() <= 240 && !path.startsWith("/") && !path.contains("\\")
                && !path.contains("..") && !path.contains("//") && path.matches("[a-z0-9_./-]+");
    }

    private static boolean isVorbis(byte[] prefix) {
        if (prefix.length < 35 || prefix[0] != 'O' || prefix[1] != 'g' || prefix[2] != 'g' || prefix[3] != 'S') return false;
        return new String(prefix, StandardCharsets.ISO_8859_1).contains("\u0001vorbis");
    }

    private static boolean validExpanded(Path directory, BooleanSupplier cancelled) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return false;
        Path manifest = directory.resolve(".crmp-manifest.json");
        if (!Files.isRegularFile(manifest, LinkOption.NOFOLLOW_LINKS) || Files.size(manifest) > 128 * 1024) return false;
        try {
            JsonObject files = JsonParser.parseString(Files.readString(manifest)).getAsJsonObject();
            if (files.size() < 2 || files.size() > MAX_ENTRIES) return false;
            Set<String> expected = new HashSet<>(files.keySet());
            expected.add(".crmp-manifest.json");
            long total = 0;
            for (var file : files.entrySet()) {
                check(cancelled);
                String name = file.getKey();
                if (!safePath(name) || (!name.equals(SOUNDS) && !name.equals("pack.mcmeta")
                        && !(name.startsWith(PREFIX + "sounds/") && name.endsWith(".ogg")))) return false;
                Path path = directory.resolve(file.getKey());
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > MAX_FILE
                        || !digest(path, cancelled).equals(file.getValue().getAsString())) return false;
                total += Files.size(path);
                if (total > MAX_UNPACKED) return false;
            }
            try (var paths = Files.walk(directory)) {
                var iterator = paths.iterator();
                int visited = 0;
                while (iterator.hasNext()) {
                    check(cancelled);
                    Path path = iterator.next();
                    if (++visited > MAX_ENTRIES * 128 || Files.isSymbolicLink(path)) return false;
                    if (path.equals(directory)) continue;
                    String name = directory.relativize(path).toString().replace('\\', '/');
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                        if (!name.equals("assets") && !name.equals("assets/crmp_custom")
                                && !name.equals("assets/crmp_custom/sounds") && !name.startsWith(PREFIX + "sounds/")) return false;
                    } else if (!expected.remove(name)) return false;
                }
            }
            return expected.isEmpty() && files.has(SOUNDS) && files.has("pack.mcmeta");
        } catch (RuntimeException error) { if (error instanceof CancellationException) throw error; return false; }
    }

    static String digest(Path file, BooleanSupplier cancelled) throws IOException {
        MessageDigest hash = sha();
        try (InputStream in = Files.newInputStream(file)) {
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) >= 0;) { check(cancelled); hash.update(b, 0, n); }
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static MessageDigest sha() { try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); } }
    static void check(BooleanSupplier cancelled) { if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException("Superseded audio update"); }
    private static void move(Path from, Path to) throws IOException {
        try { Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
        catch (AtomicMoveNotSupportedException e) { Files.move(from, to, StandardCopyOption.REPLACE_EXISTING); }
    }
    private static void deleteTree(Path path) throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.walk(path)) { for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
    }
    public long downloads() { return downloads.get(); }
    public long cacheHits() { return hits.get(); }
    public long bytesTransferred() { return bytes.get(); }

    public void protect(String... hashes) {
        Set<String> keep = new HashSet<>();
        for (String hash : hashes) if (hash != null && hash.matches("[a-f0-9]{64}")) keep.add(hash);
        protectedHashes = Set.copyOf(keep);
    }

    private void trimToBudget(String candidate, long reserve) throws IOException {
        Map<String, Long> sizes = new LinkedHashMap<>();
        Map<String, Long> ages = new LinkedHashMap<>();
        try (var paths = Files.list(root)) {
            for (Path path : paths.toList()) {
                String name = path.getFileName().toString();
                if (!name.matches("[a-f0-9]{64}(?:\\.zip)?")) continue;
                String hash = name.substring(0, 64);
                long size;
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                    try (var files = Files.walk(path)) {
                        size = 0;
                        for (Path file : files.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).toList()) size += Files.size(file);
                    }
                } else size = Files.size(path);
                sizes.merge(hash, size, Long::sum);
                ages.merge(hash, Files.getLastModifiedTime(path).toMillis(), Math::min);
            }
        }
        long total = sizes.values().stream().mapToLong(Long::longValue).sum();
        long required = Math.max(0, reserve - sizes.getOrDefault(candidate, 0L));
        for (String hash : sizes.keySet().stream().sorted(Comparator.comparingLong(ages::get)).toList()) {
            if (total + required <= MAX_CACHE) break;
            if (hash.equals(candidate) || protectedHashes.contains(hash)) continue;
            Files.deleteIfExists(root.resolve(hash + ".zip"));
            deleteTree(root.resolve(hash));
            total -= sizes.get(hash);
        }
        if (total + required > MAX_CACHE) throw new IOException("Audio cache budget is full; active and previous revisions were retained");
    }
}
