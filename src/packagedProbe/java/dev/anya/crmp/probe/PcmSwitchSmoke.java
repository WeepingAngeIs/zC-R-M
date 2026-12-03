package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.audio.Channel;
import dev.anya.crmp.client.ClientRuntime;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import dev.anya.crmp.client.PresetScreen;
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
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.PauseScreen;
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
import net.neoforged.neoforge.client.gui.ModListScreen;
import net.neoforged.neoforge.client.gui.widget.ModListWidget;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.openal.AL10;
import org.lwjgl.openal.ALC10;
import org.lwjgl.openal.EnumerateAllExt;

/** Separate hosted probe. The bundled OpenAL backend, not this class, renders the PCM. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class PcmSwitchSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.pcmSwitch");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_PCM_SWITCH_DIR", "build/ci/disabled"));
    private static final Path WAVE = Path.of(System.getenv().getOrDefault("CRMP_PCM_WAVE", "build/generated/disabled.wav"));
    private static final String BEFORE = "crmp_local:pewter", AFTER = "crmp_ci:alternate";
    private static final List<Map<String, Object>> INPUTS = new ArrayList<>();
    private static volatile int choiceTick = -1, firstAlternateTick = -1, oldAfterAlternate;
    private static int afterStartTick = -1;
    private static long afterStartNanos;
    private static Capture pending;
    private static String completed = "";
    private record Capture(String name, String scenario, int phase, int frame) { }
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
    private static Map<String, Object> packagedRuntime;
    private static int phaseTick, worldTicks, loginTick, logins, frames, captureFrame = -1;
    private static boolean finished;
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
            if (armedTick >= 0) {
                String location = sound.getLocation().toString();
                if (!location.equals(BEFORE) && !location.equals(AFTER)) wrong++;
                if (location.equals(AFTER)) {
                    require(choiceTick >= 0 && ticks >= choiceTick, "Alternate source before native choice");
                    if (firstAlternateTick < 0) firstAlternateTick = ticks;
                }
                if (location.equals(BEFORE) && choiceTick >= 0) oldAfterAlternate++;
            }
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
            if (active.stream().anyMatch(a -> !a.get("sound").equals(BEFORE) && !a.get("sound").equals(AFTER))) wrong++;
            if (choiceTick < 0 && active.stream().anyMatch(a -> !a.get("sound").equals(BEFORE))) wrong++;
            if (firstAlternateTick >= 0 && active.stream().anyMatch(a -> a.get("sound").equals(BEFORE))) oldAfterAlternate++;
        }
        var result = new LinkedHashMap<String, Object>();
        result.put("tick", ticks); result.put("phase", phase); result.put("cause", cause);
        result.put("armedTick", armedTick); result.put("mutedTick", mutedTick); result.put("active", active);
        result.put("listenerGain", AL10.alGetListenerf(AL10.AL_GAIN)); result.put("waveBytes", waveBytes());
        result.put("thread", Thread.currentThread().getName()); latest = result;
        require(SAMPLES.size() < 4000, "Bounded PCM observer trace exceeded"); SAMPLES.add(result);
    }
    private static boolean expectedPlaying(String expected) {
        return latest.get("tick") instanceof Number n && ticks - n.intValue() <= 4
                && latest.get("active") instanceof List<?> list && list.size() == 1
                && list.getFirst() instanceof Map<?, ?> a && expected.equals(a.get("sound")) && "playing".equals(a.get("state"))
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
            require(FAILURE.get() == null && overlaps == 0 && wrong == 0 && nonMusicSources == 0 && oldAfterAlternate == 0, "Output isolation/channel failure: " + FAILURE.get());
            if (executor != null && QUEUED.compareAndSet(false, true)) executor.execute(() -> {
                try { sample("client-tick"); } catch (Throwable error) { FAILURE.compareAndSet(null, error.toString()); }
                finally { QUEUED.set(false); }
            });
            boolean gameplay = mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null;
            worldTicks = gameplay ? worldTicks + 1 : 0;
            if (armedTick >= 0) expectedWorld();
            if (pending != null) return;
            switch (phase) {
                case 0 -> {
                    if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && ticks > 60 && ClientRuntime.startupReady()) {
                        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                                new ServerData("CRMP disposable PCM switch", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                        next(1);
                    }
                }
                case 1 -> {
                    if (worldTicks > 20 && !Files.exists(OUT.resolve("connected.json"))) mark("connected", null);
                    if (Files.exists(OUT.resolve("setup-ready")) && gameplay && expectedPlaying(BEFORE) && ticks - phaseTick >= 25) {
                        require(logins == 1, "Expected one new native connection"); expectedWorld();
                        require(waveBytes() > 128 && !deviceInfo.isEmpty(), "No actual mixed output");
                        armedTick = ticks; next(2);
                    }
                }
                case 2 -> {
                    require(expectedPlaying(BEFORE), "Default fixture not playing before switch");
                    if (!captureReady("before-switch", "Actual default local preset in daytime plains before native configuration input")) return;
                    boundary("before-start"); next(3);
                }
                case 3 -> {
                    require(expectedPlaying(BEFORE), "Default fixture lost during before-switch PCM");
                    if (ticks - phaseTick >= 30 && System.nanoTime() - phaseNanos >= 1_650_000_000L) {
                        boundary("before-end"); nativeEscape(); next(4);
                    }
                }
                case 4 -> {
                    if (mc.screen instanceof PauseScreen && ticks - phaseTick >= 4) {
                        click(buttons().stream().filter(b -> b.getMessage().getString().toLowerCase(java.util.Locale.ROOT).contains("mods")).findFirst().orElseThrow()); next(5);
                    }
                }
                case 5 -> {
                    if (mc.screen instanceof ModListScreen && ticks - phaseTick >= 4) {
                        EditBox search = mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).findFirst().orElseThrow();
                        click(search);
                        for (char c : "Reactive".toCharArray()) require(mc.screen.charTyped(c, 0), "Native search rejected input");
                        input("charTyped", "Reactive", true); next(6);
                    }
                }
                case 6 -> {
                    if (mc.screen instanceof ModListScreen && ticks - phaseTick >= 5) {
                        ModListWidget list = mc.screen.children().stream().filter(ModListWidget.class::isInstance).map(ModListWidget.class::cast).findFirst().orElseThrow();
                        require(list.children().size() == 1 && list.children().getFirst().getInfo().getModId().equals("crmp"), "Native search did not isolate CRMP");
                        clickAt(list.getX() + 20, list.getY() + 12, "Native CRMP mod-list row", false); next(7);
                    }
                }
                case 7 -> {
                    if (mc.screen instanceof ModListScreen && ticks - phaseTick >= 4) {
                        Button config = buttons().stream().filter(b -> b.getMessage().getString().toLowerCase(java.util.Locale.ROOT).contains("config")).findFirst().orElseThrow();
                        require(config.active, "Registered configuration unavailable"); click(config); next(8);
                    }
                }
                case 8 -> {
                    if (mc.screen instanceof PresetScreen && ticks - phaseTick >= 5) {
                        require(expectedPlaying(BEFORE), "Default stopped before native alternate choice"); cursor(8, 8);
                        if (!captureReady("switch-control", "Actual native Custom JSON preset control before the only selection click")) return;
                        choiceTick = ticks; boundary("choice"); click(button("Custom JSON")); next(9);
                    }
                }
                case 9 -> {
                    require(ticks - choiceTick <= 100, "Native alternate selection timed out");
                    if (selected("custom") && "custom".equals(ClientRuntime.diagnostics().get("resolvedPreset")) && expectedPlaying(AFTER)) {
                        require(firstAlternateTick >= choiceTick, "Missing actual alternate source");
                        afterStartTick = ticks; afterStartNanos = System.nanoTime(); boundary("after-start");
                        click(button("Done")); next(10);
                    }
                }
                case 10 -> { if (mc.screen instanceof ModListScreen && ticks - phaseTick >= 4) { key(GLFW.GLFW_KEY_ESCAPE); next(11); } }
                case 11 -> { if (mc.screen instanceof PauseScreen && ticks - phaseTick >= 4) { key(GLFW.GLFW_KEY_ESCAPE); next(12); } }
                case 12 -> {
                    require(expectedPlaying(AFTER), "Alternate lost during gameplay return");
                    if (gameplay && worldTicks >= 3) {
                        if (!captureReady("after-switch", "Actual gameplay after one native Custom JSON choice; paired PCM identifies the distinct alternate")) return;
                        next(13);
                    }
                }
                case 13 -> {
                    require(gameplay && expectedPlaying(AFTER) && selected("custom"), "Alternate did not remain exclusive after native return");
                    if (ticks - afterStartTick >= 30 && System.nanoTime() - afterStartNanos >= 1_650_000_000L) {
                        boundary("after-end"); freeze(); writeAudio(true); mark("finished", null); finished = true; mc.stop();
                    }
                }
                default -> throw new IllegalStateException("Unknown PCM switch phase");
            }
        } catch (Throwable error) { fail(error); }
    }
    private static boolean captureReady(String name, String scenario) {
        if (completed.equals(name)) return true;
        if (pending == null) pending = new Capture(name, scenario, phase, frames);
        return false;
    }
    @SubscribeEvent public static void rendered(RenderFrameEvent.Post event) {
        if (!ENABLED || finished) return; frames++;
        Capture capture = pending;
        if (capture == null || frames - capture.frame() < 3 || phase != capture.phase() || Minecraft.getInstance().getOverlay() != null) return;
        try { captureFrame = capture.frame(); mark(capture.name(), capture.scenario()); completed = capture.name(); pending = null; }
        catch (Throwable error) { fail(error); }
    }
    private static void expectedWorld() {
        Minecraft mc = Minecraft.getInstance();
        require(mc.player != null && mc.level != null
                && mc.level.dimension().location().toString().equals("minecraft:overworld")
                && mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString().equals("minecraft:plains")
                && mc.level.getDayTime() % 24000 == 6000, "Not the newly joined eligible daytime plains scene");
        var d = ClientRuntime.diagnostics();
        if (choiceTick < 0) require("auto".equals(d.get("selectedPreset")) && "unyielding".equals(d.get("resolvedPreset")), "Wrong default local preset");
        if (afterStartTick >= 0) require("custom".equals(d.get("selectedPreset")) && "custom".equals(d.get("resolvedPreset")), "Chosen alternate reverted or fell back");
        require(String.valueOf(d.get("lastError")).isEmpty(), "Production preset error: " + d.get("lastError"));
    }
    private static List<Button> buttons() { return Minecraft.getInstance().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList(); }
    private static Button button(String name) { return buttons().stream().filter(b -> b.getMessage().getString().equals(name)).findFirst().orElseThrow(); }
    private static boolean selected(String mode) { var d = ClientRuntime.diagnostics(); return mode.equals(d.get("selectedPreset")) && !Boolean.TRUE.equals(d.get("selectionPending")); }
    private static void click(AbstractWidget widget) throws Exception {
        require(widget.visible && widget.active, "Native input target inactive");
        clickAt(widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0, widget.getMessage().getString(), true);
    }
    private static void clickAt(double x, double y, String name, boolean mustHandle) throws Exception {
        cursor(x, y); Screen screen = Minecraft.getInstance().screen;
        boolean handled = screen.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        screen.mouseReleased(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT); input("native screen mouse press/release", name, handled);
        require(!mustHandle || handled, "Native click rejected: " + name);
    }
    private static void cursor(double x, double y) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        double px = x * mc.getWindow().getWidth() / mc.getWindow().getGuiScaledWidth();
        double py = y * mc.getWindow().getHeight() / mc.getWindow().getGuiScaledHeight();
        GLFW.glfwSetCursorPos(mc.getWindow().getWindow(), px, py);
        Method move = mc.mouseHandler.getClass().getDeclaredMethod("onMove", long.class, double.class, double.class);
        move.setAccessible(true); move.invoke(mc.mouseHandler, mc.getWindow().getWindow(), px, py);
    }
    private static void nativeEscape() throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Method handler = mc.keyboardHandler.getClass().getDeclaredMethod("keyPress", long.class, int.class, int.class, int.class, int.class);
        handler.setAccessible(true);
        handler.invoke(mc.keyboardHandler, mc.getWindow().getWindow(), GLFW.GLFW_KEY_ESCAPE, 0, GLFW.GLFW_PRESS, 0);
        handler.invoke(mc.keyboardHandler, mc.getWindow().getWindow(), GLFW.GLFW_KEY_ESCAPE, 0, GLFW.GLFW_RELEASE, 0);
        input("native KeyboardHandler", "Escape opens pause menu", true);
    }
    private static void key(int key) {
        Screen screen = Minecraft.getInstance().screen; boolean accepted = screen.keyPressed(key, 0, 0); screen.keyReleased(key, 0, 0);
        input("native screen key press/release", Integer.toString(key), accepted);
    }
    private static void input(String type, String value, boolean handled) {
        var screen = Minecraft.getInstance().screen;
        INPUTS.add(Map.of("type", type, "value", value, "handled", handled, "screenAfter", screen == null ? "in_world" : screen.getClass().getName(), "tick", ticks));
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
        result.put("inputs", List.copyOf(INPUTS)); result.put("armedTick", armedTick); result.put("choiceTick", choiceTick);
        result.put("firstAlternateTick", firstAlternateTick); result.put("oldAfterAlternate", oldAfterAlternate);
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
        result.put("inputs", List.copyOf(INPUTS)); result.put("choiceTick", choiceTick); result.put("firstAlternateTick", firstAlternateTick);
        if (mc.screen instanceof PresetScreen) result.put("widgets", buttons().stream().map(b -> Map.of("label", b.getMessage().getString(), "active", b.active)).toList());
        if (scenario != null) {
            Path png = OUT.resolve("screenshots/" + name + ".png"); Files.createDirectories(png.getParent());
            var shot = new LinkedHashMap<String, Object>();
            try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
                image.writeToFile(png); shot.put("width", image.getWidth()); shot.put("height", image.getHeight());
            }
            shot.put("path", "build/ci/pcm-switch/client/screenshots/" + name + ".png"); shot.put("sha256", digest(png));
            shot.put("scenario", scenario); shot.put("capturedAtUtc", Instant.now().toString()); shot.put("screen", result.get("screen"));
            shot.put("completedRenderFramesWaited", captureFrame < 0 ? 0 : frames - captureFrame);
            shot.put("source", "Unmodified original Minecraft framebuffer; visual context only, not proof of sound"); result.put("screenshot", shot);
        }
        Files.createDirectories(OUT); Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(result) + "\n");
        System.out.println("CRMP_PCM_SWITCH " + name + " phase=" + phase + " tick=" + ticks);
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
