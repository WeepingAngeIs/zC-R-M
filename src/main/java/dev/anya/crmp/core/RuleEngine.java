package dev.anya.crmp.core;

import java.util.List;
import java.util.Objects;
import java.util.Random;

/** Deterministic matching; hysteresis and playback remain client responsibilities. */
public final class RuleEngine {
    private RuleEngine() { }

    public static Preset.Rule select(Preset preset, MusicContext context) {
        Objects.requireNonNull(preset, "preset");
        Objects.requireNonNull(context, "context");
        if (!preset.settings().enabled()) {
            return null;
        }
        Preset.Rule selected = null;
        for (Preset.Rule rule : preset.rules()) {
            if (rule.enabled() && matches(rule.match(), context)
                    && (selected == null || rule.priority() > selected.priority())) {
                selected = rule;
            }
        }
        return selected;
    }

    public static Preset.Choice choose(Preset preset, Preset.Rule rule, Random random) {
        Objects.requireNonNull(preset, "preset");
        Objects.requireNonNull(random, "random");
        if (rule == null || rule.silence()) {
            return null;
        }
        int total = 0;
        for (Preset.Choice song : rule.songs()) {
            if (song.weight() <= 0 || !preset.tracks().containsKey(song.track())) {
                throw new IllegalArgumentException("Rule '" + rule.id()
                        + "' has an invalid track or weight; validate the preset before playback.");
            }
            total = Math.addExact(total, song.weight());
        }
        if (total == 0) {
            throw new IllegalArgumentException("Rule '" + rule.id()
                    + "' needs songs or silence=true.");
        }
        int ticket = random.nextInt(total);
        for (Preset.Choice song : rule.songs()) {
            ticket -= song.weight();
            if (ticket < 0) {
                return song;
            }
        }
        throw new IllegalStateException("Weighted choice was not resolved.");
    }

    public static boolean matches(Preset.Match match, MusicContext context) {
        if ("menu".equals(match.screen()) && !context.menu()) {
            return false;
        }
        if ("world".equals(match.screen()) && context.menu()) {
            return false;
        }
        boolean hasBiome = !match.biomes().isEmpty() || !match.biomeContains().isEmpty()
                || !match.biomeTags().isEmpty();
        if (context.menu()) {
            // A menu snapshot never pretends to be in a daytime Overworld biome.
            return match.dimensions().isEmpty() && !hasBiome
                    && "any".equals(match.time()) && "any".equals(match.weather())
                    && "any".equals(match.depth()) && match.underwater() == null;
        }
        if (!anyOrContains(match.dimensions(), context.dimension())) {
            return false;
        }
        if (hasBiome && !matchesBiome(match, context)) {
            return false;
        }
        if ("night".equals(match.time()) && !context.night()
                || "day".equals(match.time()) && context.night()) {
            return false;
        }
        if (!"any".equals(match.weather()) && !match.weather().equals(context.weather())) {
            return false;
        }
        boolean depthMatches = switch (match.depth()) {
            case "any" -> true;
            case "surface" -> !context.underground() && !context.deepUnderground();
            case "underground" -> context.underground() || context.deepUnderground();
            case "deep" -> context.deepUnderground();
            default -> false;
        };
        return depthMatches && (match.underwater() == null
                || match.underwater().booleanValue() == context.underwater());
    }

    private static boolean anyOrContains(List<String> values, String actual) {
        return values.isEmpty() || values.contains(actual);
    }

    private static boolean matchesBiome(Preset.Match match, MusicContext context) {
        if (match.biomes().contains(context.biome())) {
            return true;
        }
        for (String selector : match.biomeContains()) {
            int colon = selector.indexOf(':');
            int actualColon = context.biome().indexOf(':');
            if (colon > 0 && actualColon == colon
                    && selector.regionMatches(0, context.biome(), 0, colon)
                    && context.biome().substring(actualColon + 1)
                    .contains(selector.substring(colon + 1))) {
                return true;
            }
        }
        for (String tag : match.biomeTags()) {
            if (context.biomeTags().contains(tag)) {
                return true;
            }
        }
        return false;
    }
}
