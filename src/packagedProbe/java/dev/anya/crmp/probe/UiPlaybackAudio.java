package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.audio.Channel;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.sounds.SoundSource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundSourceEvent;
import net.neoforged.neoforge.client.event.sound.PlayStreamingSourceEvent;
import org.lwjgl.openal.AL10;

/** Read-only native source/channel observer for one user preset change. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class UiPlaybackAudio {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.uiPlayback");
    private static final String BEFORE = "crmp_local:pewter", AFTER = "crmp:explore";
    private record Owner(SoundInstance sound, int tick) { }
    private static final Map<Integer, Owner> CHANNELS = Collections.synchronizedMap(new HashMap<>());
    private static final ConcurrentLinkedQueue<Map<String, Object>> EVENTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<Map<String, Object>> SAMPLES = new ConcurrentLinkedQueue<>();
    private static final AtomicBoolean SAMPLE_QUEUED = new AtomicBoolean();
    private static final AtomicInteger SAMPLE_COUNT = new AtomicInteger();
    private static final AtomicReference<String> FAILURE = new AtomicReference<>();
    private static volatile Executor executor;
    private static Field sourceField;
    private static volatile int tick, phase, armedTick = -1, choiceTick = -1, returnTick = -1;
    private static volatile int firstChosenTick = -1, overlaps, vanilla, preOwnershipVanilla;
    private static volatile int staleRequests, staleSources, staleSamples, wrongSources, menuRestarts;
    private static volatile int baselineSamples, chosenSamples, returnedSamples, returnedTicks;
    private static volatile boolean ownsMusic, inWorld, stopped;
    private static volatile Map<String, Object> latest = Map.of();

    static void observe(int currentTick, int currentPhase, boolean gameplay) {
        if (!ENABLED || stopped) return;
        tick = currentTick; phase = currentPhase; inWorld = gameplay;
        if (returnTick >= 0 && gameplay) returnedTicks++;
        check();
        if (executor != null && SAMPLE_QUEUED.compareAndSet(false, true)) {
            executor.execute(() -> {
                try { sample("client-tick"); }
                catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
                finally { SAMPLE_QUEUED.set(false); }
            });
        }
    }

    static boolean baselineReady() {
        if (!ENABLED) return true;
        if (armedTick < 0) {
            if (!playingOnly(BEFORE)) return false;
            armedTick = tick;
            EVENTS.add(Map.of("kind", "baseline-armed", "tick", tick, "expected", BEFORE));
        }
        return baselineSamples >= 40 && playingOnly(BEFORE);
    }

    static void choiceRequested() {
        require(ENABLED && choiceTick < 0 && baselineSamples >= 40 && playingOnly(BEFORE), "No stable biome channel before the native click");
        choiceTick = tick;
        EVENTS.add(Map.of("kind", "native-choice-requested", "tick", tick, "before", BEFORE,
                "expected", AFTER, "control", "Standalone fallback"));
    }

    static boolean chosenReady() {
        check();
        return firstChosenTick >= 0 && chosenSamples >= 25 && playingOnly(AFTER);
    }

    static boolean returnedReady() {
        if (returnTick < 0) {
            require(choiceTick >= 0 && chosenReady() && inWorld, "Return was not reached with the chosen channel");
            returnTick = tick;
            EVENTS.add(Map.of("kind", "native-return-to-gameplay", "tick", tick, "expected", AFTER));
        }
        check();
        return returnedTicks >= 200 && returnedSamples >= 120 && playingOnly(AFTER);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) public static void request(PlaySoundEvent event) {
        if (!ENABLED || stopped || !relevant(event.getOriginalSound())) return;
        var sound = event.getOriginalSound();
        var record = describe(sound);
        record.put("kind", "PlaySoundEvent"); record.put("tick", tick); record.put("phase", phase);
        record.put("cancelled", event.getSound() == null); record.put("choiceTick", choiceTick);
        EVENTS.add(record);
        if (choiceTick >= 0 && event.getSound() != null && sound.getLocation().toString().equals(BEFORE)) staleRequests++;
    }

    @SubscribeEvent public static void streaming(PlayStreamingSourceEvent event) { source(event); }
    @SubscribeEvent public static void staticSource(PlaySoundSourceEvent event) { source(event); }
    private static void source(net.neoforged.neoforge.client.event.sound.SoundEvent.SoundSourceEvent event) {
        if (!ENABLED || stopped) return;
        try {
            if (executor == null) {
                executor = (Executor) field(event.getEngine().getClass(), "executor").get(event.getEngine());
                sourceField = field(Channel.class, "source");
            }
            int id = sourceField.getInt(event.getChannel());
            var sound = event.getSound();
            // AL source ids can be recycled for non-music. Track every new owner.
            if (!relevant(sound)) { CHANNELS.remove(id); return; }
            CHANNELS.put(id, new Owner(sound, tick));
            String name = sound.getLocation().toString(), role = role(sound);
            if (role.equals("ambient") || role.equals("menu")) ownsMusic = true;
            var record = describe(sound);
            record.put("kind", event.getClass().getSimpleName()); record.put("tick", tick); record.put("phase", phase);
            record.put("choiceTick", choiceTick); record.put("source", id);
            record.put("resolvedSound", sound.getSound().getLocation().toString());
            EVENTS.add(record);
            if (armedTick >= 0 && role.equals("menu")) menuRestarts++;
            if (choiceTick >= 0 && role.equals("ambient")) {
                if (name.equals(AFTER)) { if (firstChosenTick < 0) firstChosenTick = tick; }
                else { wrongSources++; if (name.equals(BEFORE)) staleSources++; }
            }
            sample("source-start");
        } catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
    }

    private static void sample(String cause) {
        if (stopped) return;
        var playing = new ArrayList<Map<String, Object>>();
        var paused = new ArrayList<Map<String, Object>>();
        var silent = new ArrayList<Map<String, Object>>();
        synchronized (CHANNELS) {
            for (var entry : CHANNELS.entrySet()) {
                int id = entry.getKey();
                if (!AL10.alIsSource(id)) continue;
                int state = AL10.alGetSourcei(id, AL10.AL_SOURCE_STATE);
                float gain = AL10.alGetSourcef(id, AL10.AL_GAIN);
                if (state != AL10.AL_PLAYING && state != AL10.AL_PAUSED) continue;
                var item = describe(entry.getValue().sound());
                item.put("source", id); item.put("sourceTick", entry.getValue().tick()); item.put("gain", gain);
                item.put("state", state == AL10.AL_PLAYING ? "playing" : "paused");
                if (state == AL10.AL_PAUSED) paused.add(item);
                else if (gain > .000001f) playing.add(item);
                else silent.add(item);
            }
        }
        if (playing.size() > 1) overlaps++;
        for (var item : playing) {
            String sound = String.valueOf(item.get("sound"));
            if (item.get("role").equals("vanilla")) { if (ownsMusic) vanilla++; else preOwnershipVanilla++; }
            if (armedTick >= 0 && choiceTick < 0 && sound.equals(BEFORE)) baselineSamples++;
            if (choiceTick >= 0 && sound.equals(AFTER)) {
                chosenSamples++;
                if (returnTick >= 0 && inWorld && cause.equals("client-tick")) returnedSamples++;
            }
            // The old voice may be stopping asynchronously before the chosen
            // source starts. It may never coexist with or outlive that handoff.
            if (choiceTick >= 0 && (firstChosenTick >= 0 || tick - choiceTick > 100) && !sound.equals(AFTER)) staleSamples++;
        }
        var record = new LinkedHashMap<String, Object>();
        record.put("tick", tick); record.put("phase", phase); record.put("cause", cause);
        record.put("armedTick", armedTick); record.put("choiceTick", choiceTick); record.put("returnTick", returnTick);
        record.put("firstChosenTick", firstChosenTick); record.put("inWorld", inWorld); record.put("ownsMusic", ownsMusic);
        record.put("playing", playing); record.put("paused", paused); record.put("zeroGainPlaying", silent);
        record.put("thread", Thread.currentThread().getName());
        latest = record;
        if (SAMPLE_COUNT.incrementAndGet() <= 12000) SAMPLES.add(record);
        else FAILURE.compareAndSet(null, "Bounded channel trace capacity exceeded");
    }

    private static boolean playingOnly(String expected) {
        Object value = latest.get("playing");
        return latest.get("tick") instanceof Number n && tick - n.intValue() <= 4
                && value instanceof List<?> list && list.size() == 1
                && list.getFirst() instanceof Map<?, ?> item && expected.equals(item.get("sound"));
    }
    private static void check() {
        require(FAILURE.get() == null, "Channel observer error: " + FAILURE.get());
        require(overlaps == 0 && vanilla == 0 && staleRequests == 0 && staleSources == 0
                && staleSamples == 0 && wrongSources == 0 && menuRestarts == 0,
                "Overlapping, stale, vanilla, unexpected or menu playback during UI handoff");
        require(choiceTick < 0 || firstChosenTick >= 0 || tick - choiceTick <= 100, "Chosen channel did not start within 100 client ticks");
    }
    static Map<String, Object> summary() {
        var data = new LinkedHashMap<String, Object>();
        data.put("baselineSound", BEFORE); data.put("chosenSound", AFTER);
        data.put("armedTick", armedTick); data.put("choiceTick", choiceTick); data.put("firstChosenTick", firstChosenTick); data.put("returnTick", returnTick);
        data.put("baselinePlayingSamples", baselineSamples); data.put("chosenPlayingSamples", chosenSamples);
        data.put("returnedPlayingSamples", returnedSamples); data.put("returnedGameplayTicks", returnedTicks);
        data.put("channelSamples", SAMPLE_COUNT.get()); data.put("overlapSamples", overlaps);
        data.put("vanillaAfterOwnership", vanilla); data.put("preOwnershipVanilla", preOwnershipVanilla);
        data.put("staleRequests", staleRequests); data.put("staleSourceEvents", staleSources); data.put("stalePlayingSamples", staleSamples);
        data.put("wrongSourceEvents", wrongSources); data.put("menuRestarts", menuRestarts); data.put("error", FAILURE.get());
        data.put("latestChannelSample", latest);
        return data;
    }
    static void write(Path out, Map<String, Object> runtime, boolean success) throws Exception {
        if (!ENABLED) return;
        // Freeze the trace on its owning executor after queued observations.
        // This keeps summary counters and raw samples from racing during export.
        if (executor != null && !stopped) {
            var barrier = new CompletableFuture<Void>();
            executor.execute(() -> {
                try { sample("final"); stopped = true; barrier.complete(null); }
                catch (Throwable error) { stopped = true; barrier.completeExceptionally(error); }
            });
            barrier.get(5, TimeUnit.SECONDS);
        }
        if (success) {
            check();
            require(baselineSamples >= 40 && chosenSamples >= 25 && returnedSamples >= 120 && returnedTicks >= 200
                    && firstChosenTick >= choiceTick && firstChosenTick - choiceTick <= 100 && playingOnly(AFTER), "Incomplete actual playback coverage");
        }
        var data = new LinkedHashMap<String, Object>(summary());
        data.put("success", success); data.put("events", List.copyOf(EVENTS)); data.put("samples", List.copyOf(SAMPLES));
        data.put("sourceCommit", System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT")); data.put("harnessCommit", System.getenv("GITHUB_SHA"));
        data.put("runId", System.getenv("GITHUB_RUN_ID")); data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        data.put("packagedRuntime", runtime); data.put("screenshot", null);
        data.put("scope", "Actual sound-source events and OpenAL states/gains on Minecraft's audio executor; original CC0 only, null output, no screenshot or human listening proof");
        Files.createDirectories(out);
        Files.writeString(out.resolve("sound-observations.json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        stopped = true;
    }
    private static boolean relevant(SoundInstance sound) { return sound != null && (sound.getSource() == SoundSource.MUSIC || sound.getLocation().getPath().startsWith("battle.")); }
    private static String role(SoundInstance sound) {
        if (sound.getLocation().toString().equals("crmp:menu")) return "menu";
        if (sound.getLocation().getNamespace().equals("crmp_local") || sound.getLocation().getNamespace().equals("crmp")) return "ambient";
        return sound.getLocation().getNamespace().equals("minecraft") ? "vanilla" : "external";
    }
    private static Map<String, Object> describe(SoundInstance sound) {
        var data = new LinkedHashMap<String, Object>();
        data.put("sound", sound.getLocation().toString()); data.put("role", role(sound)); data.put("category", sound.getSource().getName());
        return data;
    }
    private static Field field(Class<?> type, String name) throws Exception {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try { var result = current.getDeclaredField(name); result.setAccessible(true); return result; }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }
    private static void require(boolean value, String reason) { if (!value) throw new IllegalStateException(reason); }
}
