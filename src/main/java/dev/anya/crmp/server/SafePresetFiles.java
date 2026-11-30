package dev.anya.crmp.server;

import dev.anya.crmp.core.PresetCodec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/** All import paths are server-local files with a bounded UTF-8 read. */
public final class SafePresetFiles {
    private SafePresetFiles() {}

    public static Path resolve(Path directory, String filename) throws IOException {
        if (filename == null || !filename.matches("[A-Za-z0-9][A-Za-z0-9_.-]{0,63}\\.json")
                || filename.contains("..")) {
            throw new IllegalArgumentException("Use a simple .json filename inside config/crmp/presets (no directories)");
        }
        Path root = directory.toAbsolutePath().normalize();
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(root.getParent())) {
            throw new IOException("CRMP preset directory must not be a symbolic link");
        }
        Path result = root.resolve(filename).normalize();
        if (!result.getParent().equals(root) || Files.isSymbolicLink(result)) {
            throw new IOException("Preset path escapes its directory or is a symbolic link");
        }
        return result;
    }

    public static String read(Path directory, String filename) throws IOException {
        return readBounded(resolve(directory, filename), PresetCodec.MAX_JSON_CHARS);
    }

    public static String readBounded(Path file, int maxChars) throws IOException {
        if (Files.isSymbolicLink(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Not a regular file: " + file.getFileName());
        }
        int maxBytes = Math.multiplyExact(maxChars, 4);
        byte[] bytes;
        // NOFOLLOW_LINKS also closes the obvious check/open symlink race.
        try (var input = Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(maxBytes + 1);
        }
        if (bytes.length > maxBytes) {
            throw new IOException("File exceeds the " + maxChars + " character limit");
        }
        String text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString();
        if (text.length() > maxChars) {
            throw new IOException("File exceeds the " + maxChars + " character limit");
        }
        return text;
    }
}
