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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundSourceEvent;
import net.neoforged.neoforge.client.event.sound.PlayStreamingSourceEvent;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.EnumerateAllExt;

/** Separate hosted probe. The bundled OpenAL backend, not this class, renders the PCM. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class PcmOutputSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.pcmOutput");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_PCM_OUTPUT_DIR", "build/ci/disabled"));
    private static final Path WAVE = Path.of(System.getenv().getOrDefault("CRMP_PCM_WAVE", "build/generated/disabled.wav"));
    private static final String EXPECTED = "crmp_local:pewter";
    private static final Map<Integer, Owner> OWNERS = new HashMap<>();
    private static final Map<SoundInstance, Boolean> REQUESTS = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final ConcurrentLinkedQueue<Map<String, Object>> EVENTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<Map<String, Object>> SAMPLES = new ConcurrentLinkedQueue<>();
    private static final Map<String, Map<String, Object>> BOUNDARIES = new LinkedHashMap<>();
    private static final AtomicReference<String> FAILURE = new AtomicReference<>();
    private static final AtomicBoolean QUEUED = new AtomicBoolean();
    private static volatile Executor executor;
    private static Field sourceField;
    private static volatile int ticks, phase, serial, armedTick = -1, mutedTick = -1, overlaps, wrong, nonMusicSources;
    private static volatile boolean frozen;
    private static volatile Map<String, Object> latest = Map.of(), deviceInfo = Map.of();
    private static Map<String, Object> packagedRuntime, vanillaControl;
    private static int phaseTick, worldTicks, loginTick, logins, frames, captureFrame = -1;
    private static boolean captured, finished;
    private static long phaseNanos;
    private record Owner(SoundInstance sound, int serial, int tick) { }

    // Only fixture isolation: no music request is cancelled or redirected by
    // the probe. Muting effects also excludes native toast/UI assets from PCM.
    @SubscribeEvent(priority = EventPriority.HIGHEST) public static void isolateEffects(PlaySoundEvent event) {
        if (!ENABLED || frozen || event.getOriginalSound() == null) return;
        var sound = event.getOriginalSound();
        if (sound.getSource() != SoundSource.MUSIC) {
            event.setSound(null);
            EVENTS.add(Map.of("kind", "fixture-nonmusic-muted", "tick", ticks, "sound", sound.getLocation().toString(),
                    "category", sound.getSource().getName()));
        }
    }
    @SubscribeEvent(priority = EventPriority.LOWEST) public static void request(PlaySoundEvent event) {
        if (!ENABLED || frozen || event.getOriginalSound() == null || event.getOriginalSound().getSource() != SoundSource.MUSIC) return;
        var sound = event.getOriginalSound();
        REQUESTS.put(sound, event.getSound() == null);
        EVENTS.add(Map.of("kind", "music-request", "tick", ticks, "sound", sound.getLocation().toString(), "cancelled", event.getSound() == null));
    }
    @SubscribeEvent public static void streaming(PlayStreamingSourceEvent event) { source(event); }
    @SubscribeEvent public static void staticSource(PlaySoundSourceEvent event) { source(event); }
    private static void source(net.neoforged.neoforge.client.event.sound.SoundEvent.SoundSourceEvent event) {
        if (!ENABLED || frozen) return;
        try {
            if (executor == null) {
                executor = (Executor) field(event.getEngine().getClass(), "executor").get(event.getEngine());
                sourceField = field(Channel.class, "source");
            }
            int id = sourceField.getInt(event.getChannel());
            var sound = event.getSound();
            if (sound.getSource() != SoundSource.MUSIC) { nonMusicSources++; OWNERS.remove(id); return; }
            Owner owner = new Owner(sound, ++serial, ticks); OWNERS.put(id, owner);
            EVENTS.add(Map.of("kind", "music-source", "tick", ticks, "phase", phase, "source", id, "ownerSerial", serial,
                    "sound", sound.getLocation().toString(), "resolvedSound", sound.getSound().getLocation().toString()));
            if (armedTick >= 0 && !sound.getLocation().toString().equals(EXPECTED)) wrong++;
            sample("source-start");
        } catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
    }
    private static void sample(String cause) throws Exception {
        if (frozen) return;
        if (deviceInfo.isEmpty()) {
            long device = ALC10.alcGetContextsDevice(ALC10.alcGetCurrentContext());
            require(device != 0, "No actual current OpenAL playback device");
            String driver = ALC10.alcGetString(device, ALC10.ALC_DEVICE_SPECIFIER);
            require(ALC10.alcIsExtensionPresent(device, "ALC_ENUMERATE_ALL_EXT"), "Actual output-name extension unavailable");
            String name = ALC10.alcGetString(device, EnumerateAllExt.ALC_ALL_DEVICES_SPECIFIER);
            require(name != null && name.toLowerCase().contains("wave"), "Mixed PCM backend unavailable: actual device " + name);
            deviceInfo = Map.of("device", name, "alVendor", AL10.alGetString(AL10.AL_VENDOR),
                    "alRenderer", AL10.alGetString(AL10.AL_RENDERER), "alVersion", AL10.alGetString(AL10.AL_VERSION),
                    "requestedDriver", System.getenv("ALSOFT_DRIVERS"), "driverSpecifier", driver,
                    "deviceQuery", "ALC_ALL_DEVICES_SPECIFIER");
        }
        var active = new ArrayList<Map<String, Object>>();
        for (var item : OWNERS.entrySet()) {
            int id = item.getKey(); var owner = item.getValue();
            if (!AL10.alIsSource(id)) continue;
            int state = AL10.alGetSourcei(id, AL10.AL_SOURCE_STATE);
            if (state != AL10.AL_PLAYING && state != AL10.AL_PAUSED) continue;
            active.add(Map.of("source", id, "ownerSerial", owner.serial(), "sourceTick", owner.tick(),
                    "sound", owner.sound().getLocation().toString(), "state", state == AL10.AL_PLAYING ? "playing" : "paused",
                    "gain", AL10.alGetSourcef(id, AL10.AL_GAIN)));
        }
        if (armedTick >= 0) {
            if (active.size() > 1) overlaps++;
            if (active.stream().anyMatch(a -> !a.get("sound").equals(EXPECTED))) wrong++;
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("tick", ticks); result.put("phase", phase); result.put("cause", cause);
        result.put("armedTick", armedTick); result.put("mutedTick", mutedTick); result.put("active", active);
        result.put("listenerGain", AL10.alGetListenerf(AL10.AL_GAIN)); result.put("waveBytes", waveBytes());
        result.put("thread", Thread.currentThread().getName()); latest = result;
        require(SAMPLES.size() < 4000, "Bounded PCM observer trace exceeded"); SAMPLES.add(result);
    }
    private static boolean expectedPlaying() {
        return latest.get("tick") instanceof Number n && ticks - n.intValue() <= 4
                && latest.get("active") instanceof List<?> list && list.size() == 1
                && list.getFirst() instanceof Map<?, ?> a && EXPECTED.equals(a.get("sound")) && "playing".equals(a.get("state"))
                && a.get("gain") instanceof Number gain && gain.floatValue() > .000001f;
    }
    @SubscribeEvent public static void login(ClientPlayerNetworkEvent.LoggingIn event) {
        if (ENABLED && !finished) { logins++; loginTick = ticks; }
    }
    @SubscribeEvent(priority = EventPriority.LOWEST) public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED || finished) return;
        Minecraft mc = Minecraft.getInstance(); ticks++;
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")) && "wave".equals(System.getenv("ALSOFT_DRIVERS")), "Hosted bundled wave sink only");
            if (packagedRuntime == null) verifyRuntime();
            require(ticks < 4000 && ticks - phaseTick < 1800, "PCM capture timed out at phase " + phase);
            require(FAILURE.get() == null && overlaps == 0 && wrong == 0 && nonMusicSources == 0, "Output isolation/channel failure: " + FAILURE.get());
            if (executor != null && QUEUED.compareAndSet(false, true)) executor.execute(() -> {
                try { sample("client-tick"); } catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
                finally { QUEUED.set(false); }
            });
            boolean gameplay = mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null;
            worldTicks = gameplay ? worldTicks + 1 : 0;
            if (armedTick >= 0) expectedWorld();
            switch (phase) {
                case 0 -> {
                    if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && ticks > 60 && ClientRuntime.startupReady()) {
                        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                                new ServerData("CRMP disposable PCM fixture", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                        next(1);
                    }
                }
                case 1 -> {
                    if (worldTicks > 20 && !Files.exists(OUT.resolve("connected.json"))) mark("connected", null);
                    if (Files.exists(OUT.resolve("setup-ready")) && gameplay && expectedPlaying() && ticks - phaseTick >= 25) {
                        require(logins == 1, "Expected exactly one new native connection"); expectedWorld();
                        require(waveBytes() > 128 && !deviceInfo.isEmpty(), "Bundled wave backend produced no mixed output");
                        armedTick = ticks; next(2);
                    }
                }
                case 2 -> {
                    require(expectedPlaying(), "Intended ambient not playing at capture start");
                    if (captureFrame < 0) captureFrame = frames;
                    if (!captured) return;
                    boundary("ambient-start"); next(3);
                }
                case 3 -> {
                    require(expectedPlaying(), "Ambient lost during mixed-output capture");
                    if (ticks - phaseTick >= 30 && System.nanoTime() - phaseNanos >= 1_650_000_000L) {
                        boundary("ambient-end"); vanillaProbe(); boundary("vanilla-start"); next(4);
                    }
                }
                case 4 -> {
                    require(expectedPlaying(), "Intended ambient lost during vanilla control");
                    if (ticks - phaseTick >= 30 && System.nanoTime() - phaseNanos >= 1_650_000_000L) {
                        boundary("vanilla-end");
                        // Calibration only, using Minecraft's native master-volume
                        // option and mixer operation. No CRMP playback state write.
                        mc.options.getSoundSourceOptionInstance(SoundSource.MASTER).set(0.0);
                        mc.getSoundManager().updateSourceVolume(SoundSource.MASTER, 0.0f);
                        mutedTick = ticks;
                        var muteBarrier = new CompletableFuture<Void>();
                        executor.execute(() -> {
                            try { sample("master-mute-barrier");
                                require(AL10.alGetListenerf(AL10.AL_GAIN) == 0.0f, "Native master mute not applied"); muteBarrier.complete(null); }
                            catch (Throwable error) { muteBarrier.completeExceptionally(error); }
                        });
                        muteBarrier.get(5, TimeUnit.SECONDS);
                        boundary("silence-start"); next(5);
                    }
                }
                case 5 -> {
                    if (ticks - phaseTick >= 30 && System.nanoTime() - phaseNanos >= 1_650_000_000L) {
                        boundary("silence-end"); freeze();
                        require(((Number) latest.get("listenerGain")).floatValue() == 0.0f, "Native master mute did not reach actual mixer");
                        writeAudio(true); mark("finished", null); finished = true; mc.stop();
                    }
                }
                default -> throw new IllegalStateException("Unknown PCM phase");
            }
        } catch (Throwable error) { fail(error); }
    }
    @SubscribeEvent public static void rendered(RenderFrameEvent.Post event) {
        if (!ENABLED || finished) return;
        frames++;
        if (phase != 2 || captured || captureFrame < 0 || frames - captureFrame < 3) return;
        if (Minecraft.getInstance().getOverlay() != null || Minecraft.getInstance().screen != null) return;
        try { mark("ambient-output", "Newly joined daytime plains while the approved 374 Hz local fixture plays through the actual mixed-output sink"); captured = true; }
        catch (Throwable error) { fail(error); }
    }
    private static void expectedWorld() {
        Minecraft mc = Minecraft.getInstance();
        require(mc.player != null && mc.level != null && mc.screen == null
                && mc.level.dimension().location().toString().equals("minecraft:overworld")
                && mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString().equals("minecraft:plains")
                && mc.level.getDayTime() % 24000 == 6000, "Not the newly joined eligible daytime plains scene");
        var d = ClientRuntime.diagnostics();
        require("auto".equals(d.get("selectedPreset")) && "unyielding".equals(d.get("resolvedPreset")), "Intended automatic local preset was not selected");
    }
    private static void vanillaProbe() {
        var sound = SimpleSoundInstance.forMusic(SoundEvent.createVariableRangeEvent(ResourceLocation.parse("minecraft:music.game")));
        long before = number("suppressedVanilla"); Minecraft.getInstance().getSoundManager().play(sound);
        require(Boolean.TRUE.equals(REQUESTS.get(sound)) && number("suppressedVanilla") - before == 1
                && !Minecraft.getInstance().getSoundManager().isActive(sound), "Native vanilla control was not cancelled by CRMP");
        vanillaControl = Map.of("tick", ticks, "sound", "minecraft:music.game", "fixtureHz", 1100,
                "cancelledByProduction", true, "suppressionIncrement", 1, "inactive", true);
    }
    private static long waveBytes() throws Exception {
        long size = Files.exists(WAVE) ? Files.size(WAVE) : 0;
        require(size <= 32L * 1024 * 1024, "Bounded disposable capture exceeded 32 MiB"); return size;
    }
    private static void boundary(String name) throws Exception {
        require(!BOUNDARIES.containsKey(name), "Repeated PCM boundary");
        BOUNDARIES.put(name, Map.of("tick", ticks, "waveBytes", waveBytes(), "monotonicNanos", System.nanoTime(),
                "latestChannel", latest, "masterVolume", Minecraft.getInstance().options.getSoundSourceVolume(SoundSource.MASTER)));
    }
    private static void freeze() throws Exception {
        if (executor == null || frozen) return;
        var barrier = new CompletableFuture<Void>();
        executor.execute(() -> {
            try { sample("final"); frozen = true; barrier.complete(null); }
            catch (Throwable error) { frozen = true; barrier.completeExceptionally(error); }
        }); barrier.get(5, TimeUnit.SECONDS);
    }
    private static Map<String, Object> identity() {
        var result = new LinkedHashMap<String, Object>();
        result.put("sourceCommit", System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT")); result.put("harnessCommit", System.getenv("GITHUB_SHA"));
        result.put("runId", System.getenv("GITHUB_RUN_ID")); result.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        result.put("packagedRuntime", packagedRuntime); return result;
    }
    private static void writeAudio(boolean success) throws Exception {
        freeze(); var result = identity(); result.put("success", success); result.put("device", deviceInfo);
        result.put("events", List.copyOf(EVENTS)); result.put("samples", List.copyOf(SAMPLES)); result.put("boundaries", BOUNDARIES);
        result.put("vanillaControl", vanillaControl); result.put("armedTick", armedTick); result.put("mutedTick", mutedTick);
        result.put("overlaps", overlaps); result.put("wrongMusic", wrong); result.put("nonMusicSources", nonMusicSources);
        result.put("error", FAILURE.get()); result.put("screenshot", null);
        result.put("scope", "Actual source state plus file-write boundaries; post-process analysis must prove the independently captured final mixer waveform. No intercepted/replaced decoder buffer.");
        Files.createDirectories(OUT); Files.writeString(OUT.resolve("sound-observations.json"), new GsonBuilder().setPrettyPrinting().create().toJson(result) + "\n");
    }
    private static void mark(String name, String scenario) throws Exception {
        var result = new LinkedHashMap<String, Object>(ClientRuntime.diagnostics()); result.putAll(identity());
        Minecraft mc = Minecraft.getInstance();
        result.put("success", !name.equals("failure")); result.put("tick", ticks); result.put("phase", phase);
        result.put("logins", logins); result.put("loginTick", loginTick); result.put("screen", mc.screen == null ? "in_world" : mc.screen.getClass().getName());
        result.put("biome", mc.level == null || mc.player == null ? "" : mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString());
        result.put("dimension", mc.level == null ? "" : mc.level.dimension().location().toString()); result.put("dayTime", mc.level == null ? -1 : mc.level.getDayTime());
        result.put("device", deviceInfo); result.put("waveBytes", waveBytes()); result.put("latestChannel", latest);
        result.put("masterVolume", mc.options.getSoundSourceVolume(SoundSource.MASTER)); result.put("privateRecordingsUsed", false);
        if (scenario != null) {
            Path png = OUT.resolve("screenshots/" + name + ".png"); Files.createDirectories(png.getParent());
            var shot = new LinkedHashMap<String, Object>();
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                image.writeToFile(png); shot.put("width", image.getWidth()); shot.put("height", image.getHeight());
            }
            shot.put("path", "build/ci/pcm-output/client/screenshots/" + name + ".png"); shot.put("sha256", digest(png));
            shot.put("scenario", scenario); shot.put("capturedAtUtc", Instant.now().toString()); shot.put("screen", result.get("screen"));
            shot.put("completedRenderFramesWaited", captureFrame < 0 ? 0 : frames - captureFrame);
            shot.put("source", "Unmodified original Minecraft framebuffer; visual context only, not proof of sound"); result.put("screenshot", shot);
        }
        Files.createDirectories(OUT); Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(result) + "\n");
        System.out.println("CRMP_PCM " + name + " phase=" + phase + " tick=" + ticks);
    }
    private static void fail(Throwable error) {
        if (finished) return; finished = true;
        try { Files.createDirectories(OUT); Files.writeString(OUT.resolve("error.txt"), error.toString() + "\n"); }
        catch (Exception nested) { error.addSuppressed(nested); }
        try { writeAudio(false); } catch (Exception nested) { error.addSuppressed(nested); }
        try { mark("failure", "Actual framebuffer at mixed-output verification failure"); }
        catch (Exception nested) {
            error.addSuppressed(nested);
            try { Files.writeString(OUT.resolve("failure.json"), new GsonBuilder().create().toJson(Map.of("success", false,
                    "error", error.toString(), "evidenceError", nested.toString(), "phase", phase))); }
            catch (Exception ignored) { }
        }
        error.printStackTrace(); Minecraft.getInstance().stop();
    }
    private static void verifyRuntime() throws Exception {
        require(Runtime.version().feature() == 21 && version("minecraft").equals("1.21.1") && version("neoforge").equals("21.1.249"), "Wrong runtime baseline");
        require(version("cobblemon").equals("1.8.4+1.21.1") || version("cobblemon").equals("1.8.4"), "Wrong Cobblemon");
        require(version("kotlinforforge").equals("5.13.0"), "Wrong KFF");
        Path jar = ModList.get().getModFileById("crmp").getFile().getFilePath().toAbsolutePath().normalize();
        require(Files.isRegularFile(jar) && System.getenv("CRMP_BATTLE_JAR_SHA256").equals(digest(jar))
                && Files.size(jar) == Long.parseLong(System.getenv("CRMP_BATTLE_JAR_BYTES")), "Wrong packaged candidate");
        try (var archive = new JarInputStream(Files.newInputStream(jar))) {
            require(System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT").equals(archive.getManifest().getMainAttributes().getValue("Build-Commit")), "Wrong product commit");
        }
        Class<?> decoder = Class.forName("javazoom.jl.decoder.Decoder", false, ClientRuntime.class.getClassLoader());
        packagedRuntime = new LinkedHashMap<>(); packagedRuntime.put("jarFile", jar.getFileName().toString());
        packagedRuntime.put("jarSha256", digest(jar)); packagedRuntime.put("jarBytes", Files.size(jar));
        packagedRuntime.put("productCommit", System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT"));
        packagedRuntime.put("clientRuntimeClass", String.valueOf(ClientRuntime.class.getResource("ClientRuntime.class")));
        packagedRuntime.put("decoderClass", String.valueOf(decoder.getResource("Decoder.class")));
        packagedRuntime.put("sourceClassesOnRuntimeClasspath", false); packagedRuntime.put("externalJLayerOnRuntimeClasspath", false);
        packagedRuntime.put("minecraft", version("minecraft")); packagedRuntime.put("neoForge", version("neoforge"));
        packagedRuntime.put("java", Runtime.version().toString()); packagedRuntime.put("cobblemon", version("cobblemon")); packagedRuntime.put("kotlinForForge", version("kotlinforforge"));
    }
    private static String version(String id) { return ModList.get().getModContainerById(id).orElseThrow().getModInfo().getVersion().toString(); }
    private static long number(String key) { var value = ClientRuntime.diagnostics().get(key); return value instanceof Number n ? n.longValue() : 0; }
    private static String digest(Path path) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))); }
    private static Field field(Class<?> type, String name) throws Exception {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try { var field = current.getDeclaredField(name); field.setAccessible(true); return field; } catch (NoSuchFieldException ignored) { }
        } throw new NoSuchFieldException(name);
    }
    private static void next(int value) { phase = value; phaseTick = ticks; phaseNanos = System.nanoTime(); }
    private static void require(boolean condition, String reason) { if (!condition) throw new IllegalStateException(reason); }
}
