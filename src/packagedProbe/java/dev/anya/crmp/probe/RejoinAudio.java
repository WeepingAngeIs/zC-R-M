package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.audio.Channel;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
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

/** Read-only source ownership and actual OpenAL state across one native rejoin. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class RejoinAudio {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.rejoin");
    private static final String EXPECTED = "crmp_local:pewter";
    private record View(int tick, int phase, boolean world, boolean gameplay) { }
    private record Request(int session, int tick) { }
    private record Owner(SoundInstance sound, int session, int requestTick, int sourceTick, int serial) { }
    private static final Map<SoundInstance, Request> REQUESTS = Collections.synchronizedMap(new IdentityHashMap<>());
    // Source IDs are reusable. A unique owner serial distinguishes an old voice
    // from a new same-track voice even when OpenAL recycles the same numeric ID.
    private static final Map<Integer, Owner> CHANNELS = new HashMap<>();
    private static final ConcurrentLinkedQueue<Map<String, Object>> EVENTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<Map<String, Object>> SAMPLES = new ConcurrentLinkedQueue<>();
    private static final AtomicReference<String> FAILURE = new AtomicReference<>();
    private static final AtomicBoolean QUEUED = new AtomicBoolean();
    private static final AtomicInteger SAMPLE_COUNT = new AtomicInteger();
    private static volatile Executor executor;
    private static Field sourceField;
    private static volatile View view = new View(0, 0, false, false);
    private static volatile int session, logins, logouts, armedTick = -1, disconnectTick = -1, logoutTick = -1;
    private static volatile int absentTick = -1, rejoinTick = -1, secondLoginTick = -1, resumedTick = -1;
    private static volatile int baselineSamples, disconnectedSamples, resumedSamples, resumedGameplaySamples;
    private static volatile int overlaps, duplicateChannels, vanilla, staleOwners, wrongSources, resumedSources;
    private static volatile int serial, logoutBarrierTick = -1;
    private static volatile boolean owned, stopped, releaseBoundary;
    private static volatile Map<String, Object> latest = Map.of();

    static void observe(int tick, int phase, boolean world, boolean gameplay) {
        if (!ENABLED || stopped) return;
        view = new View(tick, phase, world, gameplay);
        if (logoutTick >= 0 && absentTick < 0 && !world) {
            absentTick = tick;
            EVENTS.add(Map.of("kind", "world-absent", "tick", tick));
        }
        check();
        if (executor != null && QUEUED.compareAndSet(false, true)) {
            executor.execute(() -> {
                try { sample("client-tick"); }
                catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
                finally { QUEUED.set(false); }
            });
        }
    }

    static void loggedIn() {
        if (!ENABLED || stopped) return;
        session = ++logins;
        require(logins <= 2, "More than the one authorized rejoin");
        if (session == 2) { require(rejoinTick >= 0 && logouts == 1, "Second login without native rejoin"); secondLoginTick = view.tick(); }
        EVENTS.add(Map.of("kind", "client-logging-in", "tick", view.tick(), "session", session));
    }
    static void loggedOut(boolean empty, String screen) {
        if (!ENABLED || stopped) return;
        // NeoForge also emits LoggingOut during ConnectScreen pre-connection cleanup when
        // there is no player/world/connection to disconnect. Keep those native
        // cleanup events visible, but never count them as a live-session exit.
        if (empty && session == 0 && (logins == 0 && disconnectTick < 0
                || logins == 1 && logouts == 1 && rejoinTick >= 0)) {
            EVENTS.add(Map.of("kind", "empty-session-cleanup", "tick", view.tick(), "session", session,
                    "screen", screen, "hasWorld", false, "hasPlayer", false, "hasConnection", false));
            return;
        }
        require(disconnectTick >= 0 && logins == 1 && logouts == 0, "Unexpected disconnect");
        logouts++; session = 0; logoutTick = view.tick();
        EVENTS.add(Map.of("kind", "client-logging-out", "tick", logoutTick));
        require(executor != null, "No actual audio executor before disconnect");
        // The LOWEST-priority logout listener queues behind the production
        // stop operations on the owning sound executor, not a guessed sleep.
        executor.execute(() -> {
            try { releaseBoundary = true; logoutBarrierTick = view.tick(); sample("logout-barrier"); }
            catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
        });
    }
    static boolean baselineReady() {
        if (armedTick < 0 && session == 1 && playingOnly(EXPECTED, 1)) {
            armedTick = view.tick(); EVENTS.add(Map.of("kind", "baseline-armed", "tick", armedTick));
        }
        return baselineSamples >= 40 && playingOnly(EXPECTED, 1);
    }
    static void disconnectRequested() {
        require(disconnectTick < 0 && baselineReady(), "No actual old-world channel at native Disconnect");
        disconnectTick = view.tick();
        EVENTS.add(Map.of("kind", "native-disconnect", "tick", disconnectTick, "oldPlaying", latest.get("playing")));
    }
    static boolean disconnectedReady() {
        check();
        return logoutBarrierTick >= 0 && absentTick >= 0 && view.tick() - absentTick >= 60
                && disconnectedSamples >= 40 && !view.world() && session == 0;
    }
    static void rejoinRequested() {
        require(rejoinTick < 0 && disconnectedReady(), "Old world did not release before rejoin");
        rejoinTick = view.tick(); EVENTS.add(Map.of("kind", "native-rejoin", "tick", rejoinTick));
    }
    static boolean resumedReady() {
        check();
        // Eight-second CC0 fixtures: observe five seconds of this single new
        // voice, before its natural end, so an ordinary later loop is not
        // confused with a duplicate resume.
        return resumedTick >= 0 && view.tick() - resumedTick >= 100 && resumedSources == 1
                && resumedGameplaySamples >= 80 && playingOnly(EXPECTED, 2);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) public static void request(PlaySoundEvent event) {
        if (!ENABLED || stopped || !relevant(event.getOriginalSound())) return;
        var sound = event.getOriginalSound(); View at = view;
        REQUESTS.put(sound, new Request(session, at.tick()));
        var record = describe(sound);
        record.put("kind", "PlaySoundEvent"); record.put("tick", at.tick()); record.put("phase", at.phase());
        record.put("session", session); record.put("cancelled", event.getSound() == null);
        EVENTS.add(record);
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
            if (!relevant(sound)) { CHANNELS.remove(id); return; }
            Request requested = REQUESTS.get(sound);
            require(requested != null, "Unobserved music request");
            View at = view;
            Owner owner = new Owner(sound, requested.session(), requested.tick(), at.tick(), ++serial);
            CHANNELS.put(id, owner);
            String role = role(sound), name = sound.getLocation().toString();
            if (role.equals("ambient") || role.equals("menu")) owned = true;
            var record = describe(sound);
            record.put("kind", event.getClass().getSimpleName()); record.put("tick", at.tick()); record.put("phase", at.phase());
            record.put("session", owner.session()); record.put("source", id); record.put("ownerSerial", owner.serial());
            record.put("releaseBoundary", releaseBoundary);
            record.put("requestTick", owner.requestTick()); record.put("resolvedSound", sound.getSound().getLocation().toString());
            EVENTS.add(record);
            if (role.equals("ambient")) {
                if (!name.equals(EXPECTED) || owner.session() == 0 || (releaseBoundary && owner.session() == 1)) wrongSources++;
                if (owner.session() == 2) { resumedSources++; if (resumedTick < 0) resumedTick = at.tick(); }
            }
            sample("source-start");
        } catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
    }
    private static void sample(String cause) {
        if (stopped) return;
        View at = view;
        int armed = armedTick, disconnected = disconnectTick, logout = logoutTick, absent = absentTick;
        int rejoin = rejoinTick, resumed = resumedTick, currentSession = session;
        boolean released = releaseBoundary;
        var playing = new ArrayList<Map<String, Object>>();
        var paused = new ArrayList<Map<String, Object>>();
        var silent = new ArrayList<Map<String, Object>>();
        var observed = new ArrayList<Map<String, Object>>();
        for (var entry : CHANNELS.entrySet()) {
            int id = entry.getKey(); Owner owner = entry.getValue();
            boolean exists = AL10.alIsSource(id);
            int state = exists ? AL10.alGetSourcei(id, AL10.AL_SOURCE_STATE) : -1;
            float gain = exists ? AL10.alGetSourcef(id, AL10.AL_GAIN) : 0;
            var item = describe(owner.sound());
            item.put("source", id); item.put("ownerSerial", owner.serial()); item.put("session", owner.session());
            item.put("sourceTick", owner.sourceTick()); item.put("requestTick", owner.requestTick()); item.put("gain", gain);
            item.put("state", state == AL10.AL_PLAYING ? "playing" : state == AL10.AL_PAUSED ? "paused" : state == AL10.AL_STOPPED ? "stopped" : exists ? "initial" : "deleted");
            observed.add(item);
            if (state == AL10.AL_PAUSED) paused.add(item);
            else if (state == AL10.AL_PLAYING) { if (gain > .000001f) playing.add(item); else silent.add(item); }
        }
        if (playing.size() > 1) overlaps++;
        if (playing.size() + silent.size() > 1) duplicateChannels++;
        boolean oldAlive = false, wrongAlive = false;
        for (var item : observed) {
            boolean active = item.get("state").equals("playing") || item.get("state").equals("paused");
            if (!active) continue;
            if (owned && item.get("role").equals("vanilla")) vanilla++;
            if (released && item.get("role").equals("ambient") && ((Number) item.get("session")).intValue() == 1) oldAlive = true;
            if (resumed >= 0 && (!item.get("sound").equals(EXPECTED) || ((Number) item.get("session")).intValue() != 2)) wrongAlive = true;
        }
        if (oldAlive || wrongAlive) staleOwners++;
        if (armed >= 0 && disconnected < 0 && only(playing, EXPECTED, 1)) baselineSamples++;
        if (released && absent >= 0 && rejoin < 0 && !at.world() && !oldAlive) disconnectedSamples++;
        if (resumed >= 0 && only(playing, EXPECTED, 2)) {
            resumedSamples++;
            if (at.gameplay() && cause.equals("client-tick")) resumedGameplaySamples++;
        }
        var record = new LinkedHashMap<String, Object>();
        record.put("tick", at.tick()); record.put("phase", at.phase()); record.put("cause", cause); record.put("session", currentSession);
        record.put("hasWorld", at.world()); record.put("gameplay", at.gameplay()); record.put("ownsMusic", owned);
        record.put("releaseBoundary", released);
        record.put("armedTick", armed); record.put("disconnectTick", disconnected); record.put("logoutTick", logout);
        record.put("worldAbsentTick", absent); record.put("rejoinTick", rejoin); record.put("resumedTick", resumed);
        record.put("playing", playing); record.put("paused", paused); record.put("zeroGainPlaying", silent); record.put("observedOwners", observed);
        record.put("thread", Thread.currentThread().getName()); latest = record;
        if (SAMPLE_COUNT.incrementAndGet() <= 12000) SAMPLES.add(record);
        else FAILURE.compareAndSet(null, "Bounded channel trace capacity exceeded");
    }
    private static boolean only(List<?> list, String sound, int expectedSession) {
        return list.size() == 1 && list.getFirst() instanceof Map<?, ?> item && sound.equals(item.get("sound"))
                && item.get("session") instanceof Number number && number.intValue() == expectedSession;
    }
    private static boolean playingOnly(String sound, int expectedSession) {
        return latest.get("tick") instanceof Number number && view.tick() - number.intValue() <= 4
                && latest.get("playing") instanceof List<?> list && only(list, sound, expectedSession);
    }
    private static void check() {
        require(FAILURE.get() == null, "Channel observer error: " + FAILURE.get());
        require(overlaps == 0 && duplicateChannels == 0 && vanilla == 0 && staleOwners == 0 && wrongSources == 0 && resumedSources <= 1,
                "Overlap, stale/duplicate/vanilla channel or repeated resume across disconnect/rejoin");
    }
    static Map<String, Object> summary() {
        var data = new LinkedHashMap<String, Object>();
        data.put("expectedSound", EXPECTED); data.put("armedTick", armedTick); data.put("disconnectTick", disconnectTick);
        data.put("logoutTick", logoutTick); data.put("logoutBarrierTick", logoutBarrierTick); data.put("worldAbsentTick", absentTick);
        data.put("rejoinTick", rejoinTick); data.put("secondLoginTick", secondLoginTick); data.put("firstResumedTick", resumedTick);
        data.put("logins", logins); data.put("logoutsBeforeCompletion", logouts); data.put("resumedSourceEvents", resumedSources);
        data.put("baselinePlayingSamples", baselineSamples); data.put("disconnectedSamples", disconnectedSamples);
        data.put("resumedPlayingSamples", resumedSamples); data.put("resumedGameplayPlayingSamples", resumedGameplaySamples);
        data.put("channelSamples", SAMPLE_COUNT.get()); data.put("overlapSamples", overlaps); data.put("duplicateChannels", duplicateChannels);
        data.put("vanillaAfterOwnership", vanilla); data.put("staleOwnerSamples", staleOwners); data.put("wrongSourceEvents", wrongSources);
        data.put("error", FAILURE.get()); data.put("latestChannelSample", latest);
        return data;
    }
    static void write(Path out, Map<String, Object> runtime, boolean success) throws Exception {
        if (executor != null && !stopped) {
            var barrier = new CompletableFuture<Void>();
            executor.execute(() -> {
                try { sample("final"); stopped = true; barrier.complete(null); }
                catch (Throwable error) { stopped = true; barrier.completeExceptionally(error); }
            });
            barrier.get(5, TimeUnit.SECONDS);
        }
        if (success) {
            check(); require(logins == 2 && logouts == 1 && baselineSamples >= 40 && disconnectedSamples >= 40
                    && logoutBarrierTick >= 0 && resumedReady(), "Incomplete native disconnect/rejoin audio coverage");
        }
        var data = new LinkedHashMap<String, Object>(summary());
        data.put("success", success); data.put("events", List.copyOf(EVENTS)); data.put("samples", List.copyOf(SAMPLES));
        data.put("sourceCommit", System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT")); data.put("harnessCommit", System.getenv("GITHUB_SHA"));
        data.put("runId", System.getenv("GITHUB_RUN_ID")); data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        data.put("packagedRuntime", runtime); data.put("screenshot", null);
        data.put("scope", "Actual source identity and OpenAL state/gain on the sound executor. CC0 fixtures, null output; no screenshot, private soundtrack or human listening proof.");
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
        data.put("sound", sound.getLocation().toString()); data.put("role", role(sound)); data.put("category", sound.getSource().getName()); return data;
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
