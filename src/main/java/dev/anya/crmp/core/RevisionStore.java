package dev.anya.crmp.core;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Base64;

/**
 * Serialized IO-thread storage with an undo journal for the two-file update.
 * Each replacement is atomic. An interrupted multi-file transaction is rolled back
 * before the next load, so it never exposes a half-committed revision to callers.
 */
public final class RevisionStore {
    private static final int MAX_FILE_BYTES = PresetCodec.MAX_JSON_CHARS * 4;
    private static final int MAX_JOURNAL_BYTES = MAX_FILE_BYTES * 3 + 256;
    private static final String JOURNAL_HEADER = "CRMP-REVISION-TRANSACTION-1";

    private final Path directory;
    private final Path active;
    private final Path previous;
    private final Path journal;
    private final IOObserver observer;

    public RevisionStore(Path directory) {
        this(directory, stage -> { });
    }

    // Failure injection exercises real file operations without mocking persistence.
    RevisionStore(Path directory, IOObserver observer) {
        this.directory = directory.toAbsolutePath().normalize();
        this.active = this.directory.resolve("active.json");
        this.previous = this.directory.resolve("previous.json");
        this.journal = this.directory.resolve(".revision-transaction");
        this.observer = observer;
    }

    public synchronized Preset loadOrDefault() throws IOException {
        ready();
        recoverIfNeeded();
        byte[] bytes = readOptional(active, MAX_FILE_BYTES);
        if (bytes == null) {
            if (Files.exists(previous, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("active.json is missing but previous.json exists in " + directory
                        + "; restore a validated active preset before continuing.");
            }
            Preset defaults = PresetCodec.defaults();
            atomicWrite(active, encode(defaults));
            return defaults;
        }
        return decode(bytes, active);
    }

    public synchronized Preset commit(Preset incoming) throws IOException {
        // Validate the complete candidate before creating directories or changing files.
        String candidateJson = PresetCodec.toJson(incoming);
        Preset candidate = PresetCodec.parse(candidateJson);
        Preset current = loadOrDefault();
        if (candidate.revision() == current.revision()
                && PresetCodec.digest(candidate).equals(PresetCodec.digest(current))) {
            return current;
        }
        if (candidate.revision() <= current.revision()) {
            throw new IllegalArgumentException("Revision " + candidate.revision()
                    + " is stale; use a revision greater than active revision " + current.revision() + ".");
        }
        byte[] oldActive = readOptional(active, MAX_FILE_BYTES);
        byte[] oldPrevious = readOptional(previous, MAX_FILE_BYTES);
        if (oldPrevious != null) {
            decode(oldPrevious, previous);
        }
        atomicWrite(journal, journalBytes(oldActive, oldPrevious));
        try {
            observer.at(Stage.BEFORE_PREVIOUS_REPLACE);
            atomicWrite(previous, oldActive);
            observer.at(Stage.BEFORE_ACTIVE_REPLACE);
            atomicWrite(active, candidateJson.getBytes(StandardCharsets.UTF_8));
            observer.at(Stage.BEFORE_FINISH);
            Files.delete(journal);
            return candidate;
        } catch (IOException | RuntimeException failure) {
            try {
                recoverIfNeeded();
            } catch (IOException recoveryFailure) {
                failure.addSuppressed(recoveryFailure);
            }
            throw failure;
        }
    }

    public synchronized Preset rollback() throws IOException {
        Preset current = loadOrDefault();
        byte[] bytes = readOptional(previous, MAX_FILE_BYTES);
        if (bytes == null) {
            throw new IOException("No previous preset is available; apply a valid preset before using rollback.");
        }
        if (current.revision() == Long.MAX_VALUE) {
            throw new IOException("Revision counter is exhausted; a newer rollback revision cannot be created.");
        }
        Preset restored = decode(bytes, previous).withRevision(current.revision() + 1);
        return commit(restored);
    }

    private void ready() throws IOException {
        Files.createDirectories(directory);
        if (!Files.isDirectory(directory)) {
            throw new IOException("Preset storage is not a directory: " + directory);
        }
    }

    private void recoverIfNeeded() throws IOException {
        byte[] transaction = readOptional(journal, MAX_JOURNAL_BYTES);
        if (transaction == null) {
            return;
        }
        Snapshot snapshot = parseJournal(transaction);
        // Validate both recovery files before writing either one. A corrupt journal
        // stays in place for diagnosis instead of overwriting a good active preset.
        if (snapshot.active() != null) {
            decode(snapshot.active(), active);
        }
        if (snapshot.previous() != null) {
            decode(snapshot.previous(), previous);
        }
        restore(previous, snapshot.previous());
        restore(active, snapshot.active());
        Files.delete(journal);
    }

    private void restore(Path path, byte[] bytes) throws IOException {
        if (bytes == null) {
            Files.deleteIfExists(path);
        } else {
            atomicWrite(path, bytes);
        }
    }

    private void atomicWrite(Path target, byte[] bytes) throws IOException {
        Path temporary = Files.createTempFile(directory, ".crmp-write-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                throw new IOException("Preset storage must support atomic file replacement; use a local filesystem: "
                        + directory, unsupported);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static byte[] readOptional(Path path, int limit) throws IOException {
        if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
            return null;
        }
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a regular preset file, not a link or directory: " + path);
        }
        try (InputStream input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) {
                throw new IOException("Preset file exceeds its " + limit + " byte limit: " + path);
            }
            return bytes;
        }
    }

    private static byte[] encode(Preset preset) {
        return PresetCodec.toJson(preset).getBytes(StandardCharsets.UTF_8);
    }

    private static Preset decode(byte[] bytes, Path path) throws IOException {
        try {
            return PresetCodec.parse(decodeUtf8(bytes, path));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Invalid preset in " + path.getFileName() + ": " + invalid.getMessage(), invalid);
        }
    }

    private static String decodeUtf8(byte[] bytes, Path path) throws IOException {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new IOException("Invalid UTF-8 in " + path.getFileName()
                    + "; save the file as UTF-8 before importing it. Existing files were left untouched.", invalid);
        }
    }

    private static byte[] journalBytes(byte[] active, byte[] previous) {
        String payload = JOURNAL_HEADER + "\n" + base64(active) + "\n" + base64(previous) + "\n";
        return (payload + PresetCodec.sha256(payload.getBytes(StandardCharsets.UTF_8)) + "\n")
                .getBytes(StandardCharsets.UTF_8);
    }

    private static Snapshot parseJournal(byte[] bytes) throws IOException {
        String[] lines = decodeUtf8(bytes, Path.of(".revision-transaction")).split("\n", -1);
        if (lines.length != 5 || !JOURNAL_HEADER.equals(lines[0]) || !lines[4].isEmpty()) {
            throw new IOException("Preset recovery journal is malformed; active files were left untouched.");
        }
        String payload = lines[0] + "\n" + lines[1] + "\n" + lines[2] + "\n";
        if (!PresetCodec.sha256(payload.getBytes(StandardCharsets.UTF_8)).equals(lines[3])) {
            throw new IOException("Preset recovery journal failed its integrity check; active files were left untouched.");
        }
        try {
            byte[] active = unbase64(lines[1]);
            byte[] previous = unbase64(lines[2]);
            if (active != null && active.length > MAX_FILE_BYTES
                    || previous != null && previous.length > MAX_FILE_BYTES) {
                throw new IOException("Preset recovery journal contains an oversized snapshot.");
            }
            return new Snapshot(active, previous);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Preset recovery journal has invalid base64 snapshots.", invalid);
        }
    }

    private static String base64(byte[] value) {
        return value == null ? "-" : Base64.getEncoder().encodeToString(value);
    }

    private static byte[] unbase64(String value) {
        return "-".equals(value) ? null : Base64.getDecoder().decode(value);
    }

    private record Snapshot(byte[] active, byte[] previous) { }

    enum Stage { BEFORE_PREVIOUS_REPLACE, BEFORE_ACTIVE_REPLACE, BEFORE_FINISH }

    @FunctionalInterface
    interface IOObserver {
        void at(Stage stage) throws IOException;
    }
}
