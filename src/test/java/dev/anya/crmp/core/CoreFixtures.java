package dev.anya.crmp.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.List;
import java.util.Map;
import java.util.Set;

final class CoreFixtures {
    static final String MINIMAL = """
            {
              "schemaVersion": 1, "id": "test", "name": "Test preset",
              "tracks": {
                "a": { "sound": "crmp:explore" },
                "b": { "sound": "crmp:night" }
              },
              "rules": [
                { "id": "r", "match": { "screen": "world" },
                  "songs": [{ "track": "a" }] }
              ]
            }
            """;

    private CoreFixtures() { }

    static JsonObject json() {
        return JsonParser.parseString(MINIMAL).getAsJsonObject();
    }

    static Preset preset() {
        return PresetCodec.parse(MINIMAL);
    }

    static Preset withRules(Preset source, List<Preset.Rule> rules) {
        return new Preset(source.schemaVersion(), source.id(), source.name(), source.revision(),
                source.settings(), source.tracks(), rules, source.audio());
    }

    static Preset renamed(Preset source, String name, long revision) {
        return new Preset(source.schemaVersion(), source.id(), name, revision,
                source.settings(), source.tracks(), source.rules(), source.audio());
    }

    static Preset.Match anyWorld() {
        return new Preset.Match("world", List.of(), List.of(), List.of(), List.of(),
                "any", "any", "any", null);
    }

    static Preset.Rule rule(String id, int priority, Preset.Match match, String track) {
        return new Preset.Rule(id, priority, true, match, false, false, 40, 600,
                List.of(new Preset.Choice(track, 1, 1.0f)));
    }

    static MusicContext world(String dimension, String biome, boolean night,
                              boolean underground, boolean deep, boolean underwater) {
        return new MusicContext(false, dimension, biome, Set.of(), night, "clear",
                underground, deep, underwater);
    }

    static MusicContext world(String biome, boolean night) {
        return world("minecraft:overworld", biome, night, false, false, false);
    }
}
