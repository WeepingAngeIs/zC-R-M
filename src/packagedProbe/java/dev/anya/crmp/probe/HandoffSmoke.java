package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.audio.Channel;
import dev.anya.crmp.client.ClientRuntime;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundSourceEvent;
import net.neoforged.neoforge.client.event.sound.PlayStreamingSourceEvent;
import org.lwjgl.openal.AL10;

/** Actual movement input through native portals, plus independent audio observations. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class HandoffSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.handoff");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_HANDOFF_OUTPUT", "build/ci/disabled"));
    private static final String PREFIX = "build/ci/handoff/client/";
    private static final String EXPECTED_JAR = System.getenv("CRMP_BATTLE_JAR_SHA256");
    private static final String PRODUCT_COMMIT = System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT");
    private static final long START = System.nanoTime();
    private static volatile int ticks, phase;
    private static int phaseTick, stable, leftPortalTick, worldTicks;
    private static boolean finished, moving;
    private static long frames;
    private static String completedCapture = "";
    private static CaptureRequest pendingCapture;
    private record CaptureRequest(String name, String scenario, Map<String, Object> extra, int phase, long frame) { }
    private record Context(int sequence, String dimension, int sinceTick) { }
    private static volatile Context context = new Context(0, "menu", 0);
    private static final List<Map<String, Object>> DIMENSIONS = new ArrayList<>();
    private static Map<String, Object> packagedRuntime;
    private static final Map<SoundInstance, Map<String, Object>> REQUESTS = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final Map<Integer, ChannelOwner> CHANNELS = Collections.synchronizedMap(new HashMap<>());
    private record ChannelOwner(SoundInstance sound, int tick) { }
    private static final ConcurrentLinkedQueue<Map<String, Object>> EVENTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<Map<String, Object>> SAMPLES = new ConcurrentLinkedQueue<>();
    private static final Map<Integer, Map<String, Object>> FIRST = new ConcurrentHashMap<>();
    private static final Map<Integer, AtomicInteger> PLAYING = new ConcurrentHashMap<>();
    private static final List<Map<String, Object>> CONTROLS = new ArrayList<>();
    private static final List<SoundInstance> CONTROL_SOUNDS = new ArrayList<>();
    private static final AtomicBoolean SAMPLE_QUEUED = new AtomicBoolean();
    private static final AtomicInteger SAMPLE_COUNT = new AtomicInteger();
    private static final AtomicReference<String> AUDIO_FAILURE = new AtomicReference<>();
    private static volatile int overlaps, vanilla, preOwnershipVanilla, wrongSources, lateOutgoing, menuSourcesAfterJoin;
    private static volatile boolean ownsMusic;
    private static volatile Executor soundExecutor;
    private static volatile Map<String, Object> latestSample = Map.of();
    private static Field sourceField;

    @SubscribeEvent public static void pre(ClientTickEvent.Pre event) {
        if (!ENABLED || finished) return;
        try { observeDimension(); } catch (Throwable error) { fail(error); }
    }

    private static void observeDimension() throws Exception {
        var mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.player.level() != mc.level) return;
        String dim = mc.level.dimension().location().toString();
        if (dim.equals(context.dimension())) return;
        int sequence = context.sequence() + 1;
        require(sequence <= 3 && dim.equals(sequence == 2 ? "minecraft:the_nether" : "minecraft:overworld"), "Unexpected client dimension sequence");
        context = new Context(sequence, dim, ticks);
        worldTicks = 0;
        var record = new LinkedHashMap<String, Object>();
        record.put("sequence", sequence); record.put("dimension", dim); record.put("tick", ticks);
        record.put("expected", expected(sequence)); record.put("position", position()); record.put("pcmBytesAtEntry", number("mp3PlaybackPcmBytes"));
        DIMENSIONS.add(record);
        if (packagedRuntime != null) mark("client-dimension-" + sequence, null, record);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST) public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED || finished) return;
        ticks++;
        var mc = Minecraft.getInstance();
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only");
            if (packagedRuntime == null) verifyPackagedRuntime();
            observeDimension();
            worldTicks = mc.level != null && mc.player != null && mc.getOverlay() == null && mc.screen == null ? worldTicks + 1 : 0;
            require(ticks < 18000, "Dimension handoff timed out at phase " + phase);
            require(AUDIO_FAILURE.get() == null, "Audio observation failed: " + AUDIO_FAILURE.get());
            require(overlaps == 0 && vanilla == 0 && wrongSources == 0 && lateOutgoing == 0 && menuSourcesAfterJoin == 0,
                    "Overlapping, vanilla, stale, or menu music during dimension travel");
            for (var sound : CONTROL_SOUNDS) require(!mc.getSoundManager().isActive(sound), "Vanilla negative control became active");
            requestSample();
            switch (phase) {
                case 0 -> {
                    if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && ticks > 60
                            && ClientRuntime.startupReady() && ClientRuntime.isVoicePlaying()) {
                        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                                new ServerData("CRMP disposable dimension fixture", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                        next(1);
                    }
                }
                case 1 -> {
                    if (worldTicks >= 20 && Boolean.TRUE.equals(ClientRuntime.diagnostics().get("remote")) && !Files.exists(OUT.resolve("connected.json")))
                        mark("connected", null, Map.of("dedicatedConnection", true));
                    if (ready("setup-ready") && worldTicks >= 20 && stableTrack("pewter")) {
                        look(0);
                        if (CONTROLS.isEmpty()) vanillaProbe("before-portal");
                        if (!captureReady("overworld-before", "Daytime Overworld music before ordinary portal movement", Map.of("input", "Registered forward key only"))) return;
                        next(2);
                    }
                }
                case 2 -> {
                    require(context.sequence() == 1 && mc.player != null, "Left Overworld before recording portal entry");
                    if (mc.player.getZ() < 3.2) move(true);
                    else {
                        move(false); require(inPortal(), "Player did not walk into an actual Nether portal block");
                        if (!captureReady("outbound-portal", "Actual native Nether portal charge after walking into the portal", Map.of("actualPortalBlock", true))) return;
                        next(3);
                    }
                }
                case 3 -> {
                    if (context.sequence() == 2 && worldTicks >= 3) { look(0); next(4); }
                }
                case 4 -> {
                    require(context.sequence() == 2 && mc.player != null, "Unexpected dimension while leaving the Nether portal");
                    require(Math.abs(mc.player.getX()) < 7 && Math.abs(mc.player.getZ()) < 8, "Native arrival exceeded the bounded platform");
                    if (mc.player.getZ() < 6.3) move(true);
                    else { move(false); require(!inPortal(), "Player has not left the arrival portal"); leftPortalTick = ticks; next(5); }
                }
                case 5 -> {
                    if (worldTicks >= 20 && stableTrack("nether")) {
                        require(biome().equals("minecraft:nether_wastes"), "Unexpected Nether biome");
                        if (CONTROLS.size() == 1) vanillaProbe("nether-after-handoff");
                        look(180);
                        if (!captureReady("nether-active", "Nether dimension with its current ambient pool after native portal travel", Map.of("expectedTrack", "nether"))) return;
                        next(6);
                    }
                }
                case 6 -> {
                    require(context.sequence() == 2 && !inPortal(), "Portal cooldown must be spent outside the portal");
                    // Vanilla portal cooldown is allowed to elapse normally; no cooldown or dimension state is written.
                    if (ticks - leftPortalTick >= 330 && ready("return-ready")) { look(180); next(7); }
                }
                case 7 -> {
                    require(context.sequence() == 2 && mc.player != null, "Left Nether before recording the return input");
                    if (mc.player.getZ() > 3.7) move(true);
                    else {
                        move(false); require(inPortal(), "Return movement did not enter a real portal block");
                        if (!captureReady("return-portal", "Actual return portal after the ordinary cooldown", Map.of("actualPortalBlock", true, "cooldownTicksOutside", ticks - leftPortalTick))) return;
                        next(8);
                    }
                }
                case 8 -> { if (context.sequence() == 3 && worldTicks >= 3) { look(180); next(9); } }
                case 9 -> {
                    require(context.sequence() == 3 && mc.player != null, "Unexpected return dimension");
                    require(Math.abs(mc.player.getX()) < 7 && Math.abs(mc.player.getZ()) < 8, "Return exceeded the bounded platform");
                    if (mc.player.getZ() > 0.7) move(true);
                    else { move(false); require(!inPortal(), "Return player remained inside portal"); look(0); next(10); }
                }
                case 10 -> {
                    if (worldTicks >= 20 && stableTrack("plains_night")) {
                        long time = Math.floorMod(mc.level.getDayTime(), 24000);
                        require(biome().equals("minecraft:beach") && time >= 13000 && time < 23000, "Return did not use the changed current context");
                        if (CONTROLS.size() == 2) vanillaProbe("overworld-return");
                        if (!captureReady("overworld-return", "Current nighttime beach ambient after the native portal round trip", Map.of("expectedTrack", "plains_night", "previousDayTrack", "pewter"))) return;
                        next(11);
                    }
                }
                case 11 -> { if (ticks - phaseTick >= 60) finish(); }
                default -> throw new IllegalStateException("Unexpected phase " + phase);
            }
        } catch (Throwable error) { fail(error); }
    }

    private static boolean stableTrack(String alias) {
        boolean valid = ClientRuntime.isVoicePlaying() && ClientRuntime.currentSoundId().equals("crmp_local:" + alias)
                && !DIMENSIONS.isEmpty() && number("mp3PlaybackPcmBytes") > ((Number) DIMENSIONS.getLast().get("pcmBytesAtEntry")).longValue()
                && samplePlaying("crmp_local:" + alias);
        stable = valid ? stable + 1 : 0;
        return stable >= 25;
    }
    private static void move(boolean value) { Minecraft.getInstance().options.keyUp.setDown(value); moving = value; }
    private static void look(float yaw) {
        var player = Minecraft.getInstance().player;
        player.setYRot(yaw); player.yRotO = yaw; player.setXRot(0); player.xRotO = 0;
    }
    private static boolean inPortal() { var mc = Minecraft.getInstance(); return mc.level != null && mc.player != null && mc.level.getBlockState(mc.player.blockPosition()).is(Blocks.NETHER_PORTAL); }
    private static String biome() { var mc = Minecraft.getInstance(); return mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString(); }
    private static List<Double> position() { var player = Minecraft.getInstance().player; return player == null ? List.of() : List.of(player.getX(), player.getY(), player.getZ()); }
    private static String expected(int sequence) { return sequence == 1 ? "crmp_local:pewter" : sequence == 2 ? "crmp_local:nether" : sequence == 3 ? "crmp_local:plains_night" : "crmp:menu"; }
    private static boolean ready(String name) { return Files.exists(OUT.resolve(name)); }
    private static long number(String name) { var value = ClientRuntime.diagnostics().get(name); return value instanceof Number n ? n.longValue() : 0; }
    private static void next(int value) { phase = value; phaseTick = ticks; stable = 0; }
    private static void require(boolean value, String message) { if (!value) throw new IllegalStateException(message); }

    @SubscribeEvent(priority = EventPriority.LOWEST) public static void onSound(PlaySoundEvent event) {
        if (!ENABLED || !relevant(event.getOriginalSound())) return;
        var sound = event.getOriginalSound();
        var record = describe(sound); record.put("kind", "PlaySoundEvent"); record.put("cancelled", event.getSound() == null);
        record.put("sequence", context.sequence()); record.put("dimension", context.dimension()); record.put("tick", ticks);
        REQUESTS.put(sound, record); EVENTS.add(record);
    }
    @SubscribeEvent public static void streaming(PlayStreamingSourceEvent event) { source(event); }
    @SubscribeEvent public static void staticSource(PlaySoundSourceEvent event) { source(event); }
    private static void source(net.neoforged.neoforge.client.event.sound.SoundEvent.SoundSourceEvent event) {
        if (!ENABLED) return;
        try {
            if (soundExecutor == null) {
                soundExecutor = (Executor) field(event.getEngine().getClass(), "executor").get(event.getEngine());
                sourceField = field(Channel.class, "source");
            }
            int source = sourceField.getInt(event.getChannel());
            var sound = event.getSound();
            if (!relevant(sound)) { CHANNELS.remove(source); return; }
            CHANNELS.put(source, new ChannelOwner(sound, ticks));
            String role = role(sound);
            if (role.equals("ambient") || role.equals("menu")) ownsMusic = true;
            Context now = context;
            var record = describe(sound);
            record.put("kind", event.getClass().getSimpleName()); record.put("tick", ticks); record.put("phase", phase);
            record.put("sequence", now.sequence()); record.put("dimension", now.dimension()); record.put("contextTick", now.sinceTick());
            record.put("requestedSequence", REQUESTS.getOrDefault(sound, Map.of()).getOrDefault("sequence", -1));
            record.put("resolvedSound", sound.getSound().getLocation().toString());
            EVENTS.add(record);
            if (role.equals("ambient") && now.sequence() > 0) {
                FIRST.putIfAbsent(now.sequence(), record);
                if (!sound.getLocation().toString().equals(expected(now.sequence()))) wrongSources++;
            }
            if (role.equals("menu") && ((Number) record.get("requestedSequence")).intValue() > 0) menuSourcesAfterJoin++;
            sample("source-start");
        } catch (Throwable error) { AUDIO_FAILURE.compareAndSet(null, error.toString()); }
    }
    private static void requestSample() {
        if (soundExecutor == null || !SAMPLE_QUEUED.compareAndSet(false, true)) return;
        soundExecutor.execute(() -> {
            try { sample("client-tick"); } catch (Throwable error) { AUDIO_FAILURE.compareAndSet(null, error.toString()); }
            finally { SAMPLE_QUEUED.set(false); }
        });
    }
    private static void sample(String cause) throws Exception {
        Context now = context;
        var playing = new ArrayList<Map<String, Object>>();
        var paused = new ArrayList<Map<String, Object>>();
        synchronized (CHANNELS) {
            for (var entry : CHANNELS.entrySet()) {
                int source = entry.getKey();
                if (!AL10.alIsSource(source)) continue;
                int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
                float gain = AL10.alGetSourcef(source, AL10.AL_GAIN);
                if (state != AL10.AL_PLAYING && state != AL10.AL_PAUSED) continue;
                var item = describe(entry.getValue().sound());
                item.put("gain", gain); item.put("sourceTick", entry.getValue().tick());
                if (state == AL10.AL_PLAYING && gain > .000001f) playing.add(item);
                else if (state == AL10.AL_PAUSED) paused.add(item);
            }
        }
        if (playing.size() > 1) overlaps++;
        for (var item : playing) {
            if (item.get("role").equals("vanilla")) { if (ownsMusic) vanilla++; else preOwnershipVanilla++; }
            if (item.get("sound").equals(expected(now.sequence()))) PLAYING.computeIfAbsent(now.sequence(), key -> new AtomicInteger()).incrementAndGet();
            if (now.sequence() > 0 && ticks - now.sinceTick() > 100 && !item.get("sound").equals(expected(now.sequence()))) lateOutgoing++;
        }
        var record = new LinkedHashMap<String, Object>();
        record.put("tick", ticks); record.put("phase", phase); record.put("cause", cause);
        record.put("sequence", now.sequence()); record.put("dimension", now.dimension()); record.put("contextTick", now.sinceTick());
        record.put("playing", playing); record.put("paused", paused); record.put("ownsMusic", ownsMusic);
        record.put("thread", Thread.currentThread().getName());
        latestSample = record;
        if (SAMPLE_COUNT.incrementAndGet() <= 30000) SAMPLES.add(record);
        else AUDIO_FAILURE.compareAndSet(null, "Bounded audio trace capacity exceeded");
    }
    private static boolean samplePlaying(String sound) {
        Object value = latestSample.get("playing");
        return value instanceof List<?> list && list.stream().anyMatch(item -> item instanceof Map<?, ?> map && sound.equals(map.get("sound")));
    }
    private static boolean relevant(SoundInstance sound) { return sound != null && (sound.getSource() == SoundSource.MUSIC || sound.getLocation().getPath().startsWith("battle.")); }
    private static String role(SoundInstance sound) {
        if (sound.getLocation().toString().equals("crmp:menu")) return "menu";
        if (sound.getLocation().getNamespace().equals("crmp_local") || sound.getLocation().getNamespace().equals("crmp")) return "ambient";
        if (sound.getLocation().getNamespace().equals("minecraft")) return "vanilla";
        return "external";
    }
    private static Map<String, Object> describe(SoundInstance sound) {
        var record = new LinkedHashMap<String, Object>();
        record.put("sound", sound.getLocation().toString()); record.put("class", sound.getClass().getName());
        record.put("role", role(sound)); record.put("category", sound.getSource().getName());
        return record;
    }
    private static void vanillaProbe(String scenario) {
        var mc = Minecraft.getInstance();
        String id = context.sequence() == 2 ? "minecraft:music.nether.nether_wastes" : "minecraft:music.game";
        require(net.minecraft.core.registries.BuiltInRegistries.SOUND_EVENT.containsKey(ResourceLocation.parse(id)), "Native vanilla music event is absent");
        var probe = SimpleSoundInstance.forMusic(SoundEvent.createVariableRangeEvent(ResourceLocation.parse(id)));
        long before = number("suppressedVanilla");
        CONTROL_SOUNDS.add(probe); mc.getSoundManager().play(probe);
        var request = REQUESTS.get(probe);
        require(number("suppressedVanilla") == before + 1 && request != null && Boolean.TRUE.equals(request.get("cancelled"))
                && !mc.getSoundManager().isActive(probe), "Vanilla music was not cancelled: " + scenario);
        CONTROLS.add(Map.of("scenario", scenario, "tick", ticks, "sequence", context.sequence(), "sound", id, "cancelled", true, "inactive", true));
    }
    private static Field field(Class<?> type, String name) throws Exception {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try { var field = current.getDeclaredField(name); field.setAccessible(true); return field; }
            catch (NoSuchFieldException ignored) { }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private static boolean captureReady(String name, String scenario, Map<String, Object> extra) {
        if (completedCapture.equals(name)) return true;
        if (pendingCapture == null) pendingCapture = new CaptureRequest(name, scenario, extra, phase, frames);
        require(pendingCapture.name().equals(name), "Conflicting pending capture");
        return false;
    }
    @SubscribeEvent public static void rendered(RenderFrameEvent.Post event) {
        if (!ENABLED || finished) return;
        frames++;
        var request = pendingCapture;
        var mc = Minecraft.getInstance();
        if (request == null || frames - request.frame() < 3 || phase != request.phase()
                || mc.level == null || mc.screen != null || mc.getOverlay() != null) return;
        try { mark(request.name(), request.scenario(), request.extra()); completedCapture = request.name(); pendingCapture = null; }
        catch (Throwable error) { fail(error); }
    }
    private static void mark(String name, String scenario, Map<String, Object> extra) throws Exception {
        var data = new LinkedHashMap<String, Object>(ClientRuntime.diagnostics());
        data.putAll(extra); data.put("phase", phase); data.put("tick", ticks); data.put("sequence", context.sequence());
        data.put("dimension", context.dimension()); data.put("contextTick", context.sinceTick()); data.put("position", position());
        data.put("elapsedSeconds", (System.nanoTime() - START) / 1e9); data.put("packagedRuntime", packagedRuntime);
        data.put("sourceCommit", PRODUCT_COMMIT); data.put("harnessCommit", System.getenv("GITHUB_SHA"));
        data.put("runId", System.getenv("GITHUB_RUN_ID")); data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        data.put("privateRecordingsUsed", false); data.put("audioScope", "Original CC0 short fixtures, OpenAL null output; no human listening");
        data.put("screenshot", scenario == null ? null : capture(name, scenario));
        Files.createDirectories(OUT); Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        System.out.println("CRMP_HANDOFF " + name + " phase=" + phase + " dimension=" + context.dimension() + " sound=" + ClientRuntime.currentSoundId());
    }
    private static Map<String, Object> capture(String name, String scenario) throws Exception {
        var mc = Minecraft.getInstance();
        Path path = OUT.resolve("screenshots/" + name + ".png"); Files.createDirectories(path.getParent());
        var record = new LinkedHashMap<String, Object>();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(path); record.put("width", image.getWidth()); record.put("height", image.getHeight());
        }
        record.put("path", PREFIX + "screenshots/" + name + ".png"); record.put("sha256", digest(path));
        record.put("scenario", scenario); record.put("capturedAtUtc", Instant.now().toString());
        record.put("screen", mc.screen == null ? "in_world" : mc.screen.getClass().getName());
        record.put("completedRenderFramesWaited", pendingCapture == null ? 0 : frames - pendingCapture.frame());
        record.put("capturePhase", phase); record.put("source", "Unmodified actual Minecraft framebuffer from this run");
        record.put("scope", "Visual context only; audio and native portal assertions use separate logs/results");
        return record;
    }
    private static void finish() throws Exception {
        require(context.sequence() == 3 && DIMENSIONS.size() == 3 && FIRST.size() == 3 && CONTROLS.size() == 3 && number("mp3Failures") == 0,
                "Incomplete round-trip or PCM decoding coverage");
        for (int sequence = 1; sequence <= 3; sequence++) {
            require(expected(sequence).equals(FIRST.get(sequence).get("sound")), "Wrong first current pool");
            require(PLAYING.getOrDefault(sequence, new AtomicInteger()).get() >= 25, "Insufficient actual current-pool playback");
            require(((Number) FIRST.get(sequence).get("tick")).intValue() - ((Number) FIRST.get(sequence).get("contextTick")).intValue() <= 100,
                    "Current dimension music took more than 100 client ticks");
        }
        writeAudio();
        mark("finished", null, Map.of("success", true, "dimensionSequence", DIMENSIONS, "firstSources", FIRST,
                "currentPoolPlayingSamples", PLAYING, "ordinaryPortalMovement", true, "administrativeDimensionTeleport", false));
        finished = true; move(false); Minecraft.getInstance().stop();
    }
    private static void writeAudio() throws Exception {
        var data = new LinkedHashMap<String, Object>();
        data.put("events", List.copyOf(EVENTS)); data.put("samples", List.copyOf(SAMPLES)); data.put("channelSamples", SAMPLE_COUNT.get());
        data.put("overlapSamples", overlaps); data.put("vanillaAfterOwnership", vanilla); data.put("preOwnershipVanilla", preOwnershipVanilla);
        data.put("wrongAmbientSourceEvents", wrongSources); data.put("lateOutgoingSamples", lateOutgoing); data.put("menuSourcesAfterJoin", menuSourcesAfterJoin);
        data.put("dimensionSequence", DIMENSIONS); data.put("firstSources", FIRST); data.put("negativeControls", CONTROLS);
        data.put("sourceCommit", PRODUCT_COMMIT); data.put("harnessCommit", System.getenv("GITHUB_SHA"));
        data.put("runId", System.getenv("GITHUB_RUN_ID")); data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT")); data.put("packagedRuntime", packagedRuntime);
        data.put("error", AUDIO_FAILURE.get()); data.put("screenshot", null);
        data.put("scope", "Actual source events and OpenAL states/gains on Minecraft's audio executor; no screenshot or human listening");
        Files.createDirectories(OUT); Files.writeString(OUT.resolve("sound-observations.json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
    }
    private static void fail(Throwable error) {
        if (finished) return;
        move(false);
        try { writeAudio(); mark("failure", "Actual client state when dimension verification failed", Map.of("success", false, "error", error.toString())); }
        catch (Throwable nested) {
            try { Files.createDirectories(OUT); Files.writeString(OUT.resolve("failure.json"), new GsonBuilder().create().toJson(Map.of("success", false, "error", error.toString(), "evidenceError", nested.toString()))); }
            catch (Exception ignored) { }
        }
        error.printStackTrace(); finished = true; Minecraft.getInstance().stop();
    }

    // Exact packaged-runtime verification is shared in form with the already
    // passing observer; no production classes or external decoder are loaded.
    private static void verifyPackagedRuntime() throws Exception {
        require(Runtime.version().feature() == 21 && version("minecraft").equals("1.21.1") && version("neoforge").equals("21.1.249"), "Wrong runtime baseline");
        require(version("cobblemon").equals("1.8.4+1.21.1") || version("cobblemon").equals("1.8.4"), "Wrong Cobblemon");
        require(version("kotlinforforge").equals("5.13.0"), "Wrong KFF");
        Path jar = ModList.get().getModFileById("crmp").getFile().getFilePath().toAbsolutePath().normalize();
        require(Files.isRegularFile(jar) && EXPECTED_JAR.equals(digest(jar)) && Files.size(jar) == Long.parseLong(System.getenv("CRMP_BATTLE_JAR_BYTES")), "Wrong packaged candidate");
        try (var archive = new JarInputStream(Files.newInputStream(jar))) {
            require(PRODUCT_COMMIT.equals(archive.getManifest().getMainAttributes().getValue("Build-Commit")), "Wrong packaged product commit");
        }
        Class<?> decoder = Class.forName("javazoom.jl.decoder.Decoder", false, ClientRuntime.class.getClassLoader());
        packagedRuntime = new LinkedHashMap<>();
        packagedRuntime.put("jarFile", jar.getFileName().toString()); packagedRuntime.put("jarSha256", digest(jar)); packagedRuntime.put("jarBytes", Files.size(jar));
        packagedRuntime.put("productCommit", PRODUCT_COMMIT); packagedRuntime.put("harnessCommit", System.getenv("GITHUB_SHA"));
        packagedRuntime.put("clientRuntimeClass", String.valueOf(ClientRuntime.class.getResource("ClientRuntime.class")));
        packagedRuntime.put("decoderClass", String.valueOf(decoder.getResource("Decoder.class")));
        packagedRuntime.put("sourceClassesOnRuntimeClasspath", false); packagedRuntime.put("externalJLayerOnRuntimeClasspath", false);
        packagedRuntime.put("minecraft", version("minecraft")); packagedRuntime.put("neoForge", version("neoforge"));
        packagedRuntime.put("java", Runtime.version().toString()); packagedRuntime.put("cobblemon", version("cobblemon")); packagedRuntime.put("kotlinForForge", version("kotlinforforge"));
    }
    private static String version(String id) { return ModList.get().getModContainerById(id).orElseThrow().getModInfo().getVersion().toString(); }
    private static String digest(Path path) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(path)) { byte[] bytes = new byte[65536]; int size; while ((size = input.read(bytes)) >= 0) if (size > 0) digest.update(bytes, 0, size); }
        return HexFormat.of().formatHex(digest.digest());
    }
}
