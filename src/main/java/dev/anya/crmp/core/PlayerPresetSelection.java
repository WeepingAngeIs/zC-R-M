package dev.anya.crmp.core;

import com.google.gson.GsonBuilder;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Persistent player intent, separate from temporary import success or server state. */
public final class PlayerPresetSelection {
    public enum Mode {
        AUTO, UNYIELDING, STANDALONE, CUSTOM, SERVER;
        public String key() { return name().toLowerCase(Locale.ROOT); }
        public static Mode parse(String text) {
            try { return valueOf(text.toUpperCase(Locale.ROOT)); }
            catch (RuntimeException error) { throw new IllegalArgumentException("Choose auto, unyielding, standalone, custom, or server"); }
        }
    }
    public record Selection(Mode mode, boolean explicit, boolean migratedBeta1) { }
    private static final String BETA1_JSON = frozenDefault();
    private static final String BETA1_DIGEST = PresetCodec.digest(PresetCodec.parse(BETA1_JSON));
    private PlayerPresetSelection() { }

    public static boolean untouchedServerDefault(Preset preset) {
        // Keep revision in the fingerprint: an intentional admin apply has revision >= 1.
        return preset != null && preset.revision() == 0 && BETA1_DIGEST.equals(PresetCodec.digest(preset));
    }

    public static Selection load(Path selectionFile, Path clientFile) throws IOException {
        if (Files.exists(selectionFile)) return read(selectionFile);
        if (!Files.exists(clientFile)) return new Selection(Mode.AUTO, false, false);
        if (Files.size(clientFile) > PresetCodec.MAX_JSON_CHARS * 3L)
            return new Selection(Mode.CUSTOM, false, false);
        String text = Files.readString(clientFile, StandardCharsets.UTF_8);
        // Compare the entire canonical preset, including revision; field edits remain Custom.
        try {
            if (untouchedServerDefault(PresetCodec.parse(text))) return new Selection(Mode.AUTO, false, true);
        } catch (RuntimeException invalid) { /* Preserve invalid edited input as Custom; report it at load. */ }
        return new Selection(Mode.CUSTOM, false, false);
    }

    public static Selection read(Path file) throws IOException {
        if (Files.isSymbolicLink(file) || Files.size(file) > 4096)
            throw new IOException("Preset selection is a link or exceeds 4 KiB");
        try (JsonReader reader = new JsonReader(new StringReader(Files.readString(file, StandardCharsets.UTF_8)))) {
            reader.setLenient(false);
            Set<String> seen = new HashSet<>();
            Mode mode = null;
            boolean explicit = false, migrated = false;
            int schema = 0;
            reader.beginObject();
            while (reader.hasNext()) {
                String key = reader.nextName();
                if (!seen.add(key)) throw new IOException("Duplicate selection field: " + key);
                switch (key) {
                    case "schemaVersion" -> { if (reader.peek() != JsonToken.NUMBER) throw new IOException("Invalid selection schema"); schema = reader.nextInt(); }
                    case "mode" -> { if (reader.peek() != JsonToken.STRING) throw new IOException("Invalid preset mode"); mode = Mode.parse(reader.nextString()); }
                    case "explicit" -> { if (reader.peek() != JsonToken.BOOLEAN) throw new IOException("Invalid explicit choice flag"); explicit = reader.nextBoolean(); }
                    case "migratedBeta1" -> { if (reader.peek() != JsonToken.BOOLEAN) throw new IOException("Invalid migration flag"); migrated = reader.nextBoolean(); }
                    default -> throw new IOException("Unknown selection field: " + key);
                }
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT || schema != 1 || mode == null)
                throw new IOException("Invalid preset selection; expected schemaVersion 1 and a known mode");
            return new Selection(mode, explicit, migrated);
        } catch (IllegalArgumentException | IllegalStateException error) {
            throw new IOException("Invalid preset selection: " + error.getMessage(), error);
        }
    }

    public static void save(Path file, Selection choice) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        if (Files.isSymbolicLink(file)) throw new IOException("Preset selection must not be a symbolic link");
        String json = new GsonBuilder().setPrettyPrinting().create().toJson(Map.of(
            "schemaVersion", 1, "mode", choice.mode().key(), "explicit", choice.explicit(),
            "migratedBeta1", choice.migratedBeta1())) + "\n";
        Path temporary = Files.createTempFile(file.toAbsolutePath().getParent(), "preset-selection-", ".tmp");
        try {
            Files.writeString(temporary, json, StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    public static String beta1DefaultJson() { return BETA1_JSON; }
    private static String frozenDefault() {
        try (InputStream stream = PlayerPresetSelection.class.getResourceAsStream("/presets/beta1-default.json")) {
            if (stream == null) throw new IllegalStateException("Frozen beta.1 preset is missing");
            return PresetCodec.toJson(PresetCodec.parse(new String(stream.readNBytes(PresetCodec.MAX_JSON_CHARS), StandardCharsets.UTF_8)));
        } catch (IOException error) { throw new IllegalStateException("Cannot read frozen beta.1 preset", error); }
    }
}
