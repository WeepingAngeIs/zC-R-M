package dev.anya.crmp.core;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static dev.anya.crmp.core.CoreFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

/** Measures real elapsed hosted-runner time; no fabricated timing fixtures. */
class RuleEngineTimingTest {
    @Test
    void reportsObservedSelectionLatencyForDefaultAndLargePreset() {
        Preset defaults = PresetCodec.defaults();
        Preset source = preset();
        List<Preset.Rule> rules = new ArrayList<>();
        for (int i = 0; i < 127; i++) {
            Preset.Match match = new Preset.Match("world", List.of("test:dimension_" + i),
                    List.of(), List.of(), List.of(), "any", "any", "any", null);
            rules.add(rule("miss_" + i, i, match, "a"));
        }
        rules.add(rule("fallback", -1, anyWorld(), "b"));
        Preset large = PresetCodec.parse(PresetCodec.toJson(withRules(source, rules)));
        assertTimeout(Duration.ofSeconds(15), () -> {
            measure("bundled", defaults, world("minecraft:plains", false), "world_day");
            measure("128_rules_last_match", large, world("minecraft:plains", false), "fallback");
        });
    }

    private static void measure(String label, Preset preset, MusicContext context, String expectedId) {
        for (int i = 0; i < 10_000; i++) {
            RuleEngine.select(preset, context);
        }
        int samples = 20_000;
        long[] elapsed = new long[samples];
        long[] buckets = new long[4];
        long totalStart = System.nanoTime();
        for (int i = 0; i < samples; i++) {
            long start = System.nanoTime();
            Preset.Rule selected = RuleEngine.select(preset, context);
            long duration = System.nanoTime() - start;
            elapsed[i] = duration;
            buckets[duration < 10_000 ? 0 : duration < 50_000 ? 1 : duration < 100_000 ? 2 : 3]++;
            assertNotNull(selected);
            assertEquals(expectedId, selected.id());
        }
        long total = System.nanoTime() - totalStart;
        Arrays.sort(elapsed);
        double mean = Arrays.stream(elapsed).average().orElseThrow() / 1_000_000.0;
        System.out.printf("CRMP_TIMING scenario=%s selections=%d mean_ms=%.6f p50_ms=%.6f p95_ms=%.6f p99_ms=%.6f wall_ms=%.3f histogram_lt_10us=%d histogram_10_50us=%d histogram_50_100us=%d histogram_ge_100us=%d%n",
                label, samples, mean, elapsed[samples / 2] / 1_000_000.0,
                elapsed[(int) (samples * 0.95)] / 1_000_000.0,
                elapsed[(int) (samples * 0.99)] / 1_000_000.0,
                total / 1_000_000.0, buckets[0], buckets[1], buckets[2], buckets[3]);
    }
}
