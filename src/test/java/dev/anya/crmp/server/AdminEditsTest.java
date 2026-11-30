package dev.anya.crmp.server;

import static org.junit.jupiter.api.Assertions.*;

import dev.anya.crmp.core.PresetCodec;
import org.junit.jupiter.api.Test;

class AdminEditsTest {
    @Test
    void editsCreateValidatedCandidatesAndNeverMutateCurrentPreset() {
        var initial = PresetCodec.defaults();
        var target = initial.rules().stream().filter(rule -> !rule.songs().isEmpty()).findFirst().orElseThrow();
        var edited = AdminEdits.rule(initial, target.id(), "priority", "999");
        assertEquals(target.priority(), initial.rules().stream().filter(rule -> rule.id().equals(target.id())).findFirst().orElseThrow().priority());
        assertEquals(999, edited.rules().stream().filter(rule -> rule.id().equals(target.id())).findFirst().orElseThrow().priority());
        assertEquals(initial.revision(), edited.revision());
        assertEquals(initial.audio(), edited.audio());
    }

    @Test
    void deliberateSilenceCanBeReversedWithoutLosingPool() {
        var initial = PresetCodec.defaults();
        var target = initial.rules().stream().filter(rule -> !rule.songs().isEmpty()).findFirst().orElseThrow();
        var silent = AdminEdits.rule(initial, target.id(), "silence", "true");
        var restored = AdminEdits.rule(silent, target.id(), "silence", "false");
        assertEquals(target.songs(), restored.rules().stream().filter(rule -> rule.id().equals(target.id())).findFirst().orElseThrow().songs());
    }

    @Test
    void invalidCommandsCannotCreateBrokenRulesOrInventUrls() {
        var initial = PresetCodec.defaults();
        String id = initial.rules().getFirst().id();
        assertThrows(IllegalArgumentException.class, () -> AdminEdits.rule(initial, "does_not_exist", "priority", "10"));
        assertThrows(IllegalArgumentException.class, () -> AdminEdits.rule(initial, id, "url", "https://attacker.example/a.zip"));
        assertThrows(IllegalArgumentException.class, () -> AdminEdits.rule(initial, id, "enabled", "maybe"));
        assertThrows(IllegalArgumentException.class, () -> AdminEdits.masterVolume(initial, Float.NaN));
        assertThrows(IllegalArgumentException.class, () -> AdminEdits.masterVolume(initial, -1.0f));
        assertEquals(0.5f, AdminEdits.masterVolume(initial, 0.5f).settings().masterVolume());
    }
}
