package dev.anya.crmp.core;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.GsonBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.LinkedHashMap;

import static dev.anya.crmp.core.CoreFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class PresetCodecTest {
    @Test
    void bundledPresetRoundTripsAndHasStableDigest() {
        Preset preset = PresetCodec.defaults();
        String json = PresetCodec.toJson(preset);
        Preset restored = PresetCodec.parse(json);
        assertEquals(preset, restored);
        assertEquals(PresetCodec.digest(preset), PresetCodec.digest(restored));
        assertEquals(64, PresetCodec.digest(preset).length());
        assertTrue(preset.tracks().values().stream().allMatch(track -> track.sound().startsWith("crmp:")));
    }

    @Test
    void omittedOptionalSettingsAreExplicitAfterRoundTrip() {
        Preset preset = preset();
        assertEquals(0, preset.revision());
        assertEquals(20, preset.settings().contextPollTicks());
        assertEquals(40, preset.rules().getFirst().fadeTicks());
        assertEquals(600, preset.rules().getFirst().minPlayTicks());
        assertEquals("any", preset.rules().getFirst().match().time());
        assertNull(preset.audio());
        assertEquals(preset, PresetCodec.parse(PresetCodec.toJson(preset)));
    }

    @Test
    void unknownFieldsIdentifyTheirExactLocation() {
        JsonObject root = json();
        root.addProperty("typo", true);
        assertInvalid(root.toString(), "$.typo");
        root = json();
        root.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonObject("match")
                .addProperty("biom", "minecraft:plains");
        assertInvalid(root.toString(), "$.rules[0].match.biom");
        root = json();
        root.getAsJsonObject("tracks").getAsJsonObject("a").addProperty("loudness", 1);
        assertInvalid(root.toString(), "$.tracks.a.loudness");
    }

    @Test
    void duplicateKeysAndLenientJsonAreRejected() {
        assertInvalid(MINIMAL.replace("\"schemaVersion\": 1", "\"schemaVersion\": 1, \"schemaVersion\": 1"), "duplicate");
        assertInvalid(MINIMAL.replace("\"name\": \"Test preset\"", "\"name\": 'Test preset'"), "invalid JSON");
        assertInvalid(MINIMAL.replace("\"schemaVersion\"", "schemaVersion"), "invalid JSON");
        assertInvalid(MINIMAL.replace("\"schemaVersion\": 1", "/* comment */ \"schemaVersion\": 1"), "invalid JSON");
        assertInvalid(MINIMAL + " {}", "JSON");
    }

    @Test
    void invalidNumbersAndWrongTypesDoNotCoerce() {
        assertInvalid(MINIMAL.replace("\"schemaVersion\": 1", "\"schemaVersion\": \"1\""), "$.schemaVersion");
        JsonObject root = json();
        root.addProperty("revision", 1.5);
        assertInvalid(root.toString(), "whole number");
        root.add("revision", JsonParser.parseString("9223372036854775808"));
        assertInvalid(root.toString(), "$.revision");
        root = json();
        root.getAsJsonObject("tracks").getAsJsonObject("a").add("volume", JsonParser.parseString("1e400"));
        assertInvalid(root.toString(), "finite");
        assertInvalid(MINIMAL.replace("\"schemaVersion\": 1", "\"schemaVersion\": 2"), "$.schemaVersion");
    }

    @Test
    void missingTracksAndDuplicateRuleIdsHaveActionableErrors() {
        assertInvalid(MINIMAL.replace("\"track\": \"a\"", "\"track\": \"missing\""), "add it to $.tracks");
        JsonObject root = json();
        root.getAsJsonArray("rules").add(root.getAsJsonArray("rules").get(0).deepCopy());
        assertInvalid(root.toString(), "duplicate rule id");
    }

    @Test
    void selectorNamespacesAndMenuIsolationAreRequired() {
        JsonObject root = json();
        JsonObject match = root.getAsJsonArray("rules").get(0).getAsJsonObject().getAsJsonObject("match");
        JsonArray selectors = new JsonArray();
        selectors.add("forest");
        match.add("biomeContains", selectors);
        assertInvalid(root.toString(), "namespace");
        selectors.set(0, JsonParser.parseString("\"mod:forest\""));
        match.addProperty("screen", "menu");
        assertInvalid(root.toString(), "menu rules cannot");
    }

    @Test
    void silenceCanRetainChoicesForReversibleEditing() {
        JsonObject root = json();
        JsonObject rule = root.getAsJsonArray("rules").get(0).getAsJsonObject();
        rule.addProperty("silence", true);
        Preset preset = PresetCodec.parse(root.toString());
        assertTrue(preset.rules().getFirst().silence());
        assertEquals(1, preset.rules().getFirst().songs().size());
        rule.remove("songs");
        assertTrue(PresetCodec.parse(root.toString()).rules().getFirst().songs().isEmpty());
        rule.addProperty("silence", false);
        assertInvalid(root.toString(), "silence=true");
    }

    @Test
    void audioMetadataIsBoundedAndHttpsOnly() {
        JsonObject root = json();
        JsonObject audio = new JsonObject();
        audio.addProperty("url", "https://cdn.example.com/music.zip");
        audio.addProperty("sha256", "a".repeat(64));
        audio.addProperty("bytes", 1024);
        root.add("audio", audio);
        assertEquals(1024, PresetCodec.parse(root.toString()).audio().bytes());
        audio.addProperty("url", "http://cdn.example.com/music.zip");
        assertInvalid(root.toString(), "HTTPS");
        audio.addProperty("url", "https://user:secret@cdn.example.com/music.zip");
        assertInvalid(root.toString(), "credentials");
        audio.addProperty("url", "https://cdn.example.com:8443/music.zip");
        assertInvalid(root.toString(), "443");
        audio.addProperty("url", "https://cdn.example.com/music.zip");
        audio.addProperty("bytes", PresetCodec.MAX_AUDIO_BYTES + 1);
        assertInvalid(root.toString(), "$.audio.bytes");
        audio.addProperty("bytes", 1024);
        audio.addProperty("sha256", "not-a-hash");
        assertInvalid(root.toString(), "SHA-256");
    }

    @Test
    void sizeNestingAndCollectionLimitsRejectBeforePlayback() {
        assertInvalid(" ".repeat(PresetCodec.MAX_JSON_CHARS) + MINIMAL, "exceeds");
        assertInvalid("[".repeat(26) + "0" + "]".repeat(26), "nesting");
        JsonObject root = json();
        JsonArray rules = new JsonArray();
        for (int i = 0; i <= PresetCodec.MAX_RULES; i++) {
            JsonObject rule = root.getAsJsonArray("rules").get(0).getAsJsonObject().deepCopy();
            rule.addProperty("id", "rule_" + i);
            rules.add(rule);
        }
        root.add("rules", rules);
        assertInvalid(root.toString(), "at most " + PresetCodec.MAX_RULES);
        root = json();
        JsonObject rule = root.getAsJsonArray("rules").get(0).getAsJsonObject();
        rule.getAsJsonArray("songs").get(0).getAsJsonObject().addProperty("weight", 0);
        assertInvalid(root.toString(), "weight");
    }

    @Test
    void recordCollectionsAreImmutableAndProgrammaticEditsStillValidate() {
        Preset preset = preset();
        assertThrows(UnsupportedOperationException.class, () -> preset.tracks().clear());
        assertThrows(UnsupportedOperationException.class, () -> preset.rules().clear());
        assertThrows(UnsupportedOperationException.class, () -> preset.rules().getFirst().songs().clear());
        Preset invalid = new Preset(1, "test", "Test", 1, preset.settings(),
                Map.of("a", new Preset.Track("crmp:explore", Float.NaN)), preset.rules(), null);
        assertThrows(IllegalArgumentException.class, () -> PresetCodec.toJson(invalid));
    }

    @Test
    void serializedSizeLimitIncludesTheFinalNewline() {
        Preset source = preset();
        Map<String, Preset.Track> tracks = new LinkedHashMap<>();
        tracks.put("a", new Preset.Track("crmp:x", 1));
        tracks.put("b", new Preset.Track("crmp:x", 1));
        for (int i = 2; i < PresetCodec.MAX_TRACKS; i++) {
            tracks.put("padding_" + i, new Preset.Track("crmp:x", 1));
        }
        var serializer = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();
        Preset candidate = new Preset(1, source.id(), source.name(), 1, source.settings(), tracks, source.rules(), null);
        int remaining = PresetCodec.MAX_JSON_CHARS - serializer.toJson(candidate).length();
        assertTrue(remaining > 0);
        for (String id : new ArrayList<>(tracks.keySet())) {
            int extra = Math.min(250, remaining);
            tracks.put(id, new Preset.Track("crmp:" + "x".repeat(1 + extra), 1));
            remaining -= extra;
        }
        assertEquals(0, remaining);
        Preset boundary = new Preset(1, source.id(), source.name(), 1, source.settings(), tracks, source.rules(), null);
        assertEquals(PresetCodec.MAX_JSON_CHARS, serializer.toJson(boundary).length());
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> PresetCodec.toJson(boundary));
        assertTrue(failure.getMessage().contains("final newline"), failure.getMessage());
    }

    private static void assertInvalid(String json, String expected) {
        IllegalArgumentException failure = assertThrows(IllegalArgumentException.class, () -> PresetCodec.parse(json));
        assertTrue(failure.getMessage().contains(expected), failure.getMessage());
    }
}
