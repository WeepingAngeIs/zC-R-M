package dev.anya.crmp.server;

import dev.anya.crmp.core.Preset;
import dev.anya.crmp.core.PresetCodec;
import java.util.ArrayList;

/** Edits are complete immutable candidate revisions and pass the same import validator. */
public final class AdminEdits {
    private AdminEdits() {}

    public static Preset rule(Preset source, String id, String field, String value) {
        boolean found = false;
        var rules = new ArrayList<Preset.Rule>();
        for (Preset.Rule rule : source.rules()) {
            if (!rule.id().equals(id)) {
                rules.add(rule);
                continue;
            }
            found = true;
            int priority = rule.priority(), fadeTicks = rule.fadeTicks(), minPlayTicks = rule.minPlayTicks();
            boolean enabled = rule.enabled(), silence = rule.silence(), force = rule.force();
            var songs = rule.songs();
            switch (field) {
                case "priority" -> priority = Integer.parseInt(value);
                case "fade" -> fadeTicks = Integer.parseInt(value);
                case "hold" -> minPlayTicks = Integer.parseInt(value);
                case "enabled" -> enabled = strictBoolean(value);
                case "silence" -> silence = strictBoolean(value);
                case "force" -> force = strictBoolean(value);
                case "volume" -> {
                    float volume = Float.parseFloat(value);
                    songs = songs.stream().map(choice -> new Preset.Choice(choice.track(), choice.weight(), volume)).toList();
                }
                default -> throw new IllegalArgumentException("Editable fields: priority, fade, hold, enabled, silence, force, volume");
            }
            rules.add(new Preset.Rule(rule.id(), priority, enabled, rule.match(), silence, force, fadeTicks, minPlayTicks, songs));
        }
        if (!found) throw new IllegalArgumentException("Unknown rule id: " + id);
        return validate(new Preset(source.schemaVersion(), source.id(), source.name(), source.revision(),
                source.settings(), source.tracks(), rules, source.audio()));
    }

    public static Preset masterVolume(Preset source, float volume) {
        Preset.Settings old = source.settings();
        var settings = new Preset.Settings(old.enabled(), old.contextPollTicks(), old.settleTicks(), old.minPlayTicks(),
                old.fadeTicks(), old.deepUndergroundY(), old.undergroundDepth(), volume, old.respectOtherMusic());
        return validate(new Preset(source.schemaVersion(), source.id(), source.name(), source.revision(),
                settings, source.tracks(), source.rules(), source.audio()));
    }

    private static boolean strictBoolean(String value) {
        if (!value.equals("true") && !value.equals("false")) throw new IllegalArgumentException("Use true or false");
        return Boolean.parseBoolean(value);
    }

    private static Preset validate(Preset candidate) {
        return PresetCodec.parse(PresetCodec.toJson(candidate));
    }
}
