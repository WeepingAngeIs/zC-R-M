package dev.anya.crmp.core;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PlayerPresetSelectionTest {
    @TempDir Path directory;
    Path selection() { return directory.resolve("preset-selection.json"); }
    Path client() { return directory.resolve("client.json"); }

    @Test void freshStartUsesAuto() throws Exception {
        assertEquals(PlayerPresetSelection.Mode.AUTO, PlayerPresetSelection.load(selection(), client()).mode());
    }
    @Test void exactUntouchedBeta1MigratesWithoutRewritingIt() throws Exception {
        String original = PlayerPresetSelection.beta1DefaultJson();
        Files.writeString(client(), original);
        var choice = PlayerPresetSelection.load(selection(), client());
        assertEquals(PlayerPresetSelection.Mode.AUTO, choice.mode());
        assertTrue(choice.migratedBeta1());
        PlayerPresetSelection.save(selection(), choice);
        assertEquals(original, Files.readString(client()));
    }
    @Test void editedLegacyFileRemainsCustom() throws Exception {
        Files.writeString(client(), PlayerPresetSelection.beta1DefaultJson().replace("Cobblemon Adventure", "My chosen music"));
        assertEquals(PlayerPresetSelection.Mode.CUSTOM, PlayerPresetSelection.load(selection(), client()).mode());
        Files.writeString(client(), "invalid deliberately edited JSON");
        assertEquals(PlayerPresetSelection.Mode.CUSTOM, PlayerPresetSelection.load(selection(), client()).mode());
    }
    @Test void explicitStandaloneSurvivesUntouchedConfigAndPackAvailability() throws Exception {
        Files.writeString(client(), PlayerPresetSelection.beta1DefaultJson());
        var choice = new PlayerPresetSelection.Selection(PlayerPresetSelection.Mode.STANDALONE, true, false);
        PlayerPresetSelection.save(selection(), choice);
        assertEquals(choice, PlayerPresetSelection.load(selection(), client()));
        Files.delete(client());
        assertEquals(choice, PlayerPresetSelection.load(selection(), client()));
    }
    @Test void explicitUnyieldingSurvivesReloads() throws Exception {
        var choice = new PlayerPresetSelection.Selection(PlayerPresetSelection.Mode.UNYIELDING, true, false);
        PlayerPresetSelection.save(selection(), choice);
        assertEquals(choice, PlayerPresetSelection.read(selection()));
    }
    @Test void corruptSelectionDoesNotSilentlyResetIntent() throws Exception {
        Files.writeString(selection(), "{\"mode\":\"standalone\",");
        assertThrows(java.io.IOException.class, () -> PlayerPresetSelection.load(selection(), client()));
        assertEquals("{\"mode\":\"standalone\",", Files.readString(selection()));
    }
    @Test void intentionalAdminReapplyOfDefaultIsNotTreatedAsUntouched() {
        Preset beta1 = PresetCodec.parse(PlayerPresetSelection.beta1DefaultJson());
        assertTrue(PlayerPresetSelection.untouchedServerDefault(beta1));
        assertFalse(PlayerPresetSelection.untouchedServerDefault(beta1.withRevision(1)));
    }
}
