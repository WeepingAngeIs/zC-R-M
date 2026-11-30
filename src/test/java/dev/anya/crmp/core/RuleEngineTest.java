package dev.anya.crmp.core;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static dev.anya.crmp.core.CoreFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class RuleEngineTest {
    @Test
    void bundledDesertSavannaAndBeachMappingsApplyByDay() {
        Preset preset = PresetCodec.defaults();
        for (String biome : List.of("minecraft:desert", "minecraft:savanna", "minecraft:windswept_savanna",
                "biomesoplenty:dry_savanna", "biomeswevegone:atacama_desert")) {
            Preset.Rule selected = RuleEngine.select(preset, world(biome, false));
            assertEquals("desert_savanna_day", selected.id(), biome);
            assertEquals("route_111", RuleEngine.choose(preset, selected, new Random(1)).track());
        }
        Preset.Rule beach = RuleEngine.select(preset, world("minecraft:beach", false));
        assertEquals("beach_day", beach.id());
        assertEquals("rainbow_beach", RuleEngine.choose(preset, beach, new Random(1)).track());
    }

    @Test
    void nightExcludesDaytimeTownAndBiomeTracksAcrossEveryDimension() {
        Preset preset = PresetCodec.defaults();
        for (String dimension : List.of("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end",
                "twilightforest:twilight_forest", "aether:the_aether", "eternal_starlight:starlight", "example:unknown")) {
            for (String biome : List.of("minecraft:desert", "minecraft:beach", "minecraft:plains", "example:town")) {
                Preset.Rule rule = RuleEngine.select(preset, world(dimension, biome, true, false, false, false));
                assertEquals("night", rule.id(), dimension + "/" + biome);
                assertEquals("night", RuleEngine.choose(preset, rule, new Random(7)).track());
            }
        }
    }

    @Test
    void underwaterDeepAndUndergroundTakePriorityOverNightAndDimensions() {
        Preset preset = PresetCodec.defaults();
        assertEquals("underwater", RuleEngine.select(preset,
                world("minecraft:the_end", "minecraft:end_highlands", true, true, true, true)).id());
        assertEquals("deep_underground", RuleEngine.select(preset,
                world("minecraft:the_end", "minecraft:end_highlands", true, true, true, false)).id());
        assertEquals("underground", RuleEngine.select(preset,
                world("minecraft:the_end", "minecraft:end_highlands", true, true, false, false)).id());
        assertEquals("dimension_end", RuleEngine.select(preset,
                world("minecraft:the_end", "minecraft:end_highlands", false, false, false, false)).id());
    }

    @Test
    void fieldsAreAndButExactPartialAndTagSelectorsAreOneOrGroup() {
        Preset.Match match = new Preset.Match("world", List.of("example:world"),
                List.of("example:exact"), List.of("example:forest"), List.of("c:is_forest"),
                "night", "rain", "underground", false);
        for (MusicContext context : List.of(
                new MusicContext(false, "example:world", "example:exact", Set.of(), true, "rain", true, false, false),
                new MusicContext(false, "example:world", "example:redwood_forest", Set.of(), true, "rain", true, false, false),
                new MusicContext(false, "example:world", "another:grove", Set.of("c:is_forest"), true, "rain", false, true, false))) {
            assertTrue(RuleEngine.matches(match, context));
        }
        assertFalse(RuleEngine.matches(match, new MusicContext(false, "different:world", "example:exact", Set.of(), true, "rain", true, false, false)));
        assertFalse(RuleEngine.matches(match, new MusicContext(false, "example:world", "another:redwood_forest", Set.of(), true, "rain", true, false, false)));
        assertFalse(RuleEngine.matches(match, new MusicContext(false, "example:world", "example:exact", Set.of(), false, "rain", true, false, false)));
        assertFalse(RuleEngine.matches(match, new MusicContext(false, "example:world", "example:exact", Set.of(), true, "clear", true, false, false)));
        assertFalse(RuleEngine.matches(match, new MusicContext(false, "example:world", "example:exact", Set.of(), true, "rain", true, false, true)));
    }

    @Test
    void firstRuleWinsEqualPriorityAndDisabledRulesNeverMatch() {
        Preset source = preset();
        Preset.Rule first = rule("first", 100, anyWorld(), "a");
        Preset.Rule second = rule("second", 100, anyWorld(), "b");
        Preset candidate = withRules(source, List.of(first, second));
        assertSame(first, RuleEngine.select(candidate, world("minecraft:plains", false)));
        Preset.Rule disabled = new Preset.Rule("disabled", 1000, false, anyWorld(), false,
                false, 40, 600, second.songs());
        assertSame(second, RuleEngine.select(withRules(source, List.of(disabled, second)), world("minecraft:plains", false)));
    }

    @Test
    void explicitSilenceIsAuthoritativeAndMissingMatchHasNoFallback() {
        Preset source = preset();
        Preset.Rule silent = new Preset.Rule("quiet", 1000, true, anyWorld(), true,
                true, 10, 0, List.of(new Preset.Choice("a", 1, 1)));
        Preset preset = withRules(source, List.of(rule("low", 1, anyWorld(), "a"), silent));
        Preset.Rule selected = RuleEngine.select(preset, world("minecraft:plains", false));
        assertSame(silent, selected);
        assertNull(RuleEngine.choose(preset, selected, new Random(1)));
        assertNull(RuleEngine.select(preset, new MusicContext(true, "", "", Set.of(), false, "clear", false, false, false)));
    }

    @Test
    void menuNeverBorrowsWorldContext() {
        Preset preset = PresetCodec.defaults();
        MusicContext menu = new MusicContext(true, null, null, null, false, null, false, false, false);
        assertEquals("main_menu", RuleEngine.select(preset, menu).id());
        Preset.Match worldSelectorWithoutScreen = new Preset.Match("any", List.of(), List.of(), List.of(),
                List.of(), "day", "any", "any", null);
        assertFalse(RuleEngine.matches(worldSelectorWithoutScreen, menu));
    }

    @Test
    void weightedSelectionUsesConfiguredDistributionAndPreservesGain() {
        Preset source = preset();
        Preset.Rule weighted = new Preset.Rule("weighted", 0, true, anyWorld(), false,
                false, 40, 600, List.of(new Preset.Choice("a", 1, 0.5f), new Preset.Choice("b", 3, 1.5f)));
        Random random = new Random(0xC0BB1E);
        int a = 0;
        int b = 0;
        for (int i = 0; i < 100_000; i++) {
            Preset.Choice choice = RuleEngine.choose(source, weighted, random);
            if (choice.track().equals("a")) {
                a++;
                assertEquals(0.5f, choice.volume());
            } else {
                b++;
                assertEquals(1.5f, choice.volume());
            }
        }
        System.out.printf("CRMP_WEIGHT_HISTOGRAM samples=100000 a=%d b=%d expected_ratio=1:3%n", a, b);
        assertEquals(0.25, a / 100_000.0, 0.01);
        assertEquals(100_000, a + b);
    }
}
