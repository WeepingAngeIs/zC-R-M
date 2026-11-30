package dev.anya.crmp.core;

import java.util.Set;

/** A small immutable snapshot: the engine never reads the game world itself. */
public record MusicContext(boolean menu, String dimension, String biome,
                           Set<String> biomeTags, boolean night, String weather,
                           boolean underground, boolean deepUnderground,
                           boolean underwater) {
    public MusicContext {
        dimension = dimension == null ? "" : dimension;
        biome = biome == null ? "" : biome;
        biomeTags = biomeTags == null ? Set.of() : Set.copyOf(biomeTags);
        weather = weather == null ? "clear" : weather;
    }
}
