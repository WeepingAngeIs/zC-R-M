package dev.anya.crmp.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable, versioned configuration shared by the server and client. */
public record Preset(int schemaVersion, String id, String name, long revision,
                     Settings settings, Map<String, Track> tracks, List<Rule> rules,
                     AudioBundle audio) {
    public Preset {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(settings, "settings");
        tracks = Collections.unmodifiableMap(new LinkedHashMap<>(tracks));
        rules = List.copyOf(rules);
    }

    public Preset withRevision(long value) {
        return new Preset(schemaVersion, id, name, value, settings, tracks, rules, audio);
    }

    public record Settings(boolean enabled, int contextPollTicks, int settleTicks,
                           int minPlayTicks, int fadeTicks, int deepUndergroundY,
                           int undergroundDepth, float masterVolume,
                           boolean respectOtherMusic) { }

    public record Track(String sound, float volume) { }

    public record Choice(String track, int weight, float volume) { }

    public record Rule(String id, int priority, boolean enabled, Match match,
                       boolean silence, boolean force, int fadeTicks,
                       int minPlayTicks, List<Choice> songs) {
        public Rule {
            Objects.requireNonNull(match, "match");
            songs = List.copyOf(songs);
        }
    }

    public record Match(String screen, List<String> dimensions, List<String> biomes,
                        List<String> biomeContains, List<String> biomeTags,
                        String time, String weather, String depth, Boolean underwater) {
        public Match {
            dimensions = List.copyOf(dimensions);
            biomes = List.copyOf(biomes);
            biomeContains = List.copyOf(biomeContains);
            biomeTags = List.copyOf(biomeTags);
        }
    }

    public record AudioBundle(String url, String sha256, long bytes) { }
}
