package dev.anya.crmp.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;

import static dev.anya.crmp.core.CoreFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class RevisionStoreTest {
    @TempDir Path directory;

    @Test
    void bootstrapPersistsAndASeparateStoreReadsTheSameRevision() throws IOException {
        Preset initial = new RevisionStore(directory).loadOrDefault();
        assertEquals(0, initial.revision());
        assertTrue(Files.isRegularFile(directory.resolve("active.json")));
        assertFalse(Files.exists(directory.resolve("previous.json")));
        assertEquals(initial, new RevisionStore(directory).loadOrDefault());
    }

    @Test
    void applyRollbackAndUndoRollbackPersistWithIncreasingRevisions() throws IOException {
        RevisionStore store = new RevisionStore(directory);
        Preset initial = store.loadOrDefault();
        Preset edited = renamed(initial, "Edited preset", 1);
        assertEquals(edited, store.commit(edited));
        assertEquals(initial, PresetCodec.parse(Files.readString(directory.resolve("previous.json"))));
        Preset restored = new RevisionStore(directory).rollback();
        assertEquals(initial.withRevision(2), restored);
        assertEquals(restored, new RevisionStore(directory).loadOrDefault());
        Preset redo = store.rollback();
        assertEquals(edited.withRevision(3), redo);
    }

    @Test
    void invalidCandidateCannotChangeEitherPersistedFile() throws IOException {
        RevisionStore store = new RevisionStore(directory);
        Preset initial = store.loadOrDefault();
        Preset active = store.commit(renamed(initial, "Good edit", 1));
        byte[] beforeActive = Files.readAllBytes(directory.resolve("active.json"));
        byte[] beforePrevious = Files.readAllBytes(directory.resolve("previous.json"));
        Map<String, Preset.Track> missingTrack = new LinkedHashMap<>(active.tracks());
        missingTrack.remove("night");
        Preset invalid = new Preset(1, active.id(), active.name(), 2, active.settings(),
                missingTrack, active.rules(), active.audio());
        assertThrows(IllegalArgumentException.class, () -> store.commit(invalid));
        assertArrayEquals(beforeActive, Files.readAllBytes(directory.resolve("active.json")));
        assertArrayEquals(beforePrevious, Files.readAllBytes(directory.resolve("previous.json")));
        assertEquals(active, store.loadOrDefault());
    }

    @Test
    void staleChangesFailAndIdenticalCurrentCommitIsIdempotent() throws IOException {
        RevisionStore store = new RevisionStore(directory);
        Preset initial = store.loadOrDefault();
        Preset current = store.commit(renamed(initial, "Current", 5));
        byte[] previous = Files.readAllBytes(directory.resolve("previous.json"));
        assertEquals(current, store.commit(current));
        assertArrayEquals(previous, Files.readAllBytes(directory.resolve("previous.json")));
        assertThrows(IllegalArgumentException.class, () -> store.commit(initial.withRevision(4)));
        assertThrows(IllegalArgumentException.class, () -> store.commit(renamed(current, "Changed at same revision", 5)));
        assertEquals(current, store.loadOrDefault());
    }

    @Test
    void ioFailureAfterPreviousWriteRestoresBothOriginalFiles() throws IOException {
        RevisionStore initialStore = new RevisionStore(directory);
        Preset active = initialStore.commit(renamed(initialStore.loadOrDefault(), "Current", 1));
        byte[] beforeActive = Files.readAllBytes(directory.resolve("active.json"));
        byte[] beforePrevious = Files.readAllBytes(directory.resolve("previous.json"));
        RevisionStore failing = new RevisionStore(directory, stage -> {
            if (stage == RevisionStore.Stage.BEFORE_ACTIVE_REPLACE) {
                throw new IOException("Injected disk write failure");
            }
        });
        assertThrows(IOException.class, () -> failing.commit(renamed(active, "Failed edit", 2)));
        assertArrayEquals(beforeActive, Files.readAllBytes(directory.resolve("active.json")));
        assertArrayEquals(beforePrevious, Files.readAllBytes(directory.resolve("previous.json")));
        assertFalse(Files.exists(directory.resolve(".revision-transaction")));
        assertEquals(active, new RevisionStore(directory).loadOrDefault());
    }

    @Test
    void interruptedProcessIsRecoveredBeforeAnyRevisionIsExposed() throws IOException {
        RevisionStore initialStore = new RevisionStore(directory);
        Preset active = initialStore.commit(renamed(initialStore.loadOrDefault(), "Current", 1));
        byte[] beforeActive = Files.readAllBytes(directory.resolve("active.json"));
        byte[] beforePrevious = Files.readAllBytes(directory.resolve("previous.json"));
        RevisionStore interrupted = new RevisionStore(directory, stage -> {
            if (stage == RevisionStore.Stage.BEFORE_FINISH) {
                throw new SimulatedProcessExit();
            }
        });
        assertThrows(SimulatedProcessExit.class, () -> interrupted.commit(renamed(active, "Unacknowledged edit", 2)));
        assertTrue(Files.exists(directory.resolve(".revision-transaction")));
        assertEquals(active, new RevisionStore(directory).loadOrDefault());
        assertArrayEquals(beforeActive, Files.readAllBytes(directory.resolve("active.json")));
        assertArrayEquals(beforePrevious, Files.readAllBytes(directory.resolve("previous.json")));
        assertFalse(Files.exists(directory.resolve(".revision-transaction")));
    }

    @Test
    void corruptInputAndCorruptJournalFailClosedWithoutReplacingActive() throws IOException {
        RevisionStore store = new RevisionStore(directory);
        store.loadOrDefault();
        byte[] active = Files.readAllBytes(directory.resolve("active.json"));
        Files.writeString(directory.resolve(".revision-transaction"), "broken journal");
        assertThrows(IOException.class, store::loadOrDefault);
        assertArrayEquals(active, Files.readAllBytes(directory.resolve("active.json")));
        Files.delete(directory.resolve(".revision-transaction"));
        Files.writeString(directory.resolve("active.json"), "{ invalid json }");
        assertThrows(IOException.class, store::loadOrDefault);
        assertEquals("{ invalid json }", Files.readString(directory.resolve("active.json")));
    }

    @Test
    void rollbackRequiresValidPreviousStateAndNeverReusesOldRevision() throws IOException {
        RevisionStore store = new RevisionStore(directory);
        Preset initial = store.loadOrDefault();
        assertThrows(IOException.class, store::rollback);
        Preset current = store.commit(renamed(initial, "Current", 1));
        Files.writeString(directory.resolve("previous.json"), "null");
        assertThrows(IOException.class, store::rollback);
        assertEquals(current, store.loadOrDefault());
    }

    @Test
    void malformedUtf8IsRejectedRatherThanReplacingBytesInAValidName() throws IOException {
        RevisionStore store = new RevisionStore(directory);
        Preset initial = store.loadOrDefault();
        byte[] malformed = PresetCodec.toJson(renamed(initial, "café", 1)).getBytes(StandardCharsets.UTF_8);
        boolean changed = false;
        for (int i = 0; i < malformed.length - 1; i++) {
            if (malformed[i] == (byte) 0xc3 && malformed[i + 1] == (byte) 0xa9) {
                malformed[i + 1] = 0x28;
                changed = true;
                break;
            }
        }
        assertTrue(changed, "Fixture must contain an invalid multibyte UTF-8 sequence");
        Files.write(directory.resolve("active.json"), malformed);
        IOException failure = assertThrows(IOException.class, store::loadOrDefault);
        assertTrue(failure.getMessage().contains("UTF-8"), failure.getMessage());
        assertArrayEquals(malformed, Files.readAllBytes(directory.resolve("active.json")));
    }

    @Test
    void concurrentWritersCannotRevertANewerCommittedRevision() throws Exception {
        RevisionStore store = new RevisionStore(directory);
        Preset initial = store.loadOrDefault();
        try (var workers = Executors.newFixedThreadPool(2)) {
            var one = workers.submit(() -> {
                try {
                    store.commit(renamed(initial, "One", 1));
                } catch (IllegalArgumentException stale) {
                    assertTrue(stale.getMessage().contains("stale"));
                }
                return null;
            });
            var two = workers.submit(() -> store.commit(renamed(initial, "Two", 2)));
            one.get();
            two.get();
        }
        assertEquals(2, new RevisionStore(directory).loadOrDefault().revision());
    }

    private static final class SimulatedProcessExit extends Error { }
}
