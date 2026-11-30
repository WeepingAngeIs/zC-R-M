package dev.anya.crmp.dev;

import com.google.gson.GsonBuilder;
import dev.anya.crmp.client.ClientRuntime;
import dev.anya.crmp.core.PresetCodec;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Hosted disposable-client probe. This entire package is excluded from the JAR. */
@EventBusSubscriber(modid = "crmp", value = Dist.CLIENT)
public final class ClientSmoke {
    private static final String MODE = System.getProperty("crmp.ciSmoke", "");
    private static final Path OUT = Path.of("../../build/ci").toAbsolutePath().normalize();
    private static final AtomicBoolean RELOADED = new AtomicBoolean();
    private static int ticks, phase, phaseTick, visibleWorldTicks;
    private static final Map<String, String> VISUAL_SCENARIOS = Map.ofEntries(
        Map.entry("online-menu", "Title menu before the first server connection"),
        Map.entry("online-ready", "Connected world after the non-operator apply denial"),
        Map.entry("online-applied", "Connected world after the live preset applies"),
        Map.entry("online-reload", "Connected world after the resource reload completes"),
        Map.entry("invalid-kept", "Connected world while the last good revision is retained"),
        Map.entry("online-rollback", "Connected world after rollback synchronization"),
        Map.entry("cached-audio", "Connected world after cached custom audio activates"),
        Map.entry("cached-rules", "Connected world after the same-audio rule update"),
        Map.entry("failed-audio-kept", "Connected world after the failed audio transfer"),
        Map.entry("explicit-silence", "Connected world while the silence rule is active"),
        Map.entry("late-menu", "Fresh later client's title menu before connection"),
        Map.entry("late-joined", "Fresh later client after receiving the current revision")
    );
    private static String initialDigest, liveDigest;
    private static long cachedReloads, cachedDecodes;
    private static long started = System.nanoTime();

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!MODE.equals("online") && !MODE.equals("late")) return;
        Minecraft mc = Minecraft.getInstance();
        ticks++;
        // Do not label a loading screen or stale menu frame as an in-world capture.
        visibleWorldTicks = mc.level != null && mc.player != null && mc.screen == null
            && mc.getOverlay() == null ? visibleWorldTicks + 1 : 0;
        try {
            if (ticks > 12000) throw new IllegalStateException("Client smoke timed out at phase " + phase);
            if (phase == 0 && mc.screen instanceof TitleScreen && mc.getOverlay() == null
                    && ticks > 80 && ClientRuntime.isVoicePlaying()) {
                if (!"crmp:menu".equals(ClientRuntime.currentSoundId())) throw new IllegalStateException("Title music not independent: " + ClientRuntime.currentSoundId());
                var vanilla = SimpleSoundInstance.forMusic(SoundEvent.createVariableRangeEvent(ResourceLocation.parse("minecraft:music.menu")));
                long before = ((Number) ClientRuntime.diagnostics().getOrDefault("suppressedVanilla", 0L)).longValue();
                mc.getSoundManager().play(vanilla);
                long after = ((Number) ClientRuntime.diagnostics().getOrDefault("suppressedVanilla", 0L)).longValue();
                if (after <= before || mc.getSoundManager().isActive(vanilla)) throw new IllegalStateException("Vanilla music overlap probe failed");
                mark(MODE + "-menu", Map.of("vanillaSuppressed", true));
                phase = 1;
                ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                    new ServerData("CRMP hosted disposable test", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
            } else if (phase == 1 && visibleWorldTicks >= 20 && Boolean.TRUE.equals(ClientRuntime.diagnostics().get("remote"))) {
                if (MODE.equals("late")) {
                    if (!"CI late revision".equals(ClientRuntime.activePreset().name())) return;
                    mark("late-joined", Map.of("lateJoinReceivedCurrentRevision", true));
                    phase = 8; phaseTick = ticks;
                } else {
                    initialDigest = PresetCodec.digest(ClientRuntime.activePreset());
                    mc.player.connection.sendCommand("crmp apply smoke_live.json");
                    phase = 2; phaseTick = ticks;
                }
            } else if (phase == 2 && ticks - phaseTick > 80 && visibleWorldTicks >= 20) {
                if (!initialDigest.equals(PresetCodec.digest(ClientRuntime.activePreset()))) throw new IllegalStateException("Non-admin edited the preset");
                mark("online-ready", Map.of("nonAdminEditDenied", true));
                phase = 3;
            } else if (phase == 3 && visibleWorldTicks >= 20 && "CI live revision".equals(ClientRuntime.activePreset().name())) {
                liveDigest = PresetCodec.digest(ClientRuntime.activePreset());
                mark("online-applied", Map.of("realOnlinePayloadApplied", true));
                mc.reloadResourcePacks().whenComplete((unused, failure) -> {
                    if (failure == null) RELOADED.set(true);
                    else mark("failure", Map.of("error", failure.toString()));
                });
                phase = 4; phaseTick = ticks;
            } else if (phase == 4 && RELOADED.get() && ticks - phaseTick > 100
                    && visibleWorldTicks >= 20 && ClientRuntime.isVoicePlaying()) {
                if (!liveDigest.equals(PresetCodec.digest(ClientRuntime.activePreset()))) throw new IllegalStateException("Resource reload changed revision");
                mark("online-reload", Map.of("resourceReloadRecoveredPlayback", true));
                phase = 5;
            } else if (phase == 5 && Files.exists(OUT.resolve("check-invalid"))) {
                phase = 6; phaseTick = ticks;
            } else if (phase == 6 && ticks - phaseTick > 80 && visibleWorldTicks >= 20) {
                if (!liveDigest.equals(PresetCodec.digest(ClientRuntime.activePreset()))) throw new IllegalStateException("Invalid update replaced good revision");
                mark("invalid-kept", Map.of("invalidUpdateKeptLastGood", true));
                phase = 7;
            } else if (phase == 7 && visibleWorldTicks >= 20 && !"CI live revision".equals(ClientRuntime.activePreset().name())) {
                if (!ClientRuntime.activePreset().name().equals(PresetCodec.defaults().name())) throw new IllegalStateException("Rollback restored wrong revision");
                mark("online-rollback", Map.of("rollbackReceived", true));
                phase = 10;
            } else if (phase == 10 && visibleWorldTicks >= 20 && "CI cached audio".equals(ClientRuntime.activePreset().name())
                    && "crmp_custom:ci".equals(ClientRuntime.currentSoundId()) && ClientRuntime.isVoicePlaying()) {
                var diagnostics = ClientRuntime.diagnostics();
                if (((Number) diagnostics.get("downloads")).longValue() != 0) throw new IllegalStateException("Seeded cache unexpectedly downloaded");
                if (((Number) diagnostics.get("cacheHits")).longValue() < 1) throw new IllegalStateException("Seeded audio cache was not used");
                cachedReloads = ((Number) diagnostics.get("resourceReloads")).longValue();
                cachedDecodes = ((Number) diagnostics.get("decodePasses")).longValue();
                if (cachedReloads < 1 || cachedDecodes < 1) throw new IllegalStateException("Audio did not use real decoder/reload");
                mark("cached-audio", Map.of("realCustomSoundPlaying", true));
                phase = 11;
            } else if (phase == 11 && visibleWorldTicks >= 20 && "CI cached rules".equals(ClientRuntime.activePreset().name())) {
                var diagnostics = ClientRuntime.diagnostics();
                if (((Number) diagnostics.get("resourceReloads")).longValue() != cachedReloads
                        || ((Number) diagnostics.get("decodePasses")).longValue() != cachedDecodes)
                    throw new IllegalStateException("Rule-only revision reloaded/decoded unchanged audio");
                mark("cached-rules", Map.of("sameHashSkippedAudioWork", true));
                phase = 12;
            } else if (phase == 12 && visibleWorldTicks >= 20 && !ClientRuntime.diagnostics().getOrDefault("lastError", "").toString().isEmpty()
                    && Boolean.FALSE.equals(ClientRuntime.diagnostics().get("staging"))) {
                if (!"CI cached rules".equals(ClientRuntime.activePreset().name())) throw new IllegalStateException("Failed transfer replaced playable revision");
                mark("failed-audio-kept", Map.of("failedTransferKeptPrevious", true));
                phase = 13;
            } else if (phase == 13 && visibleWorldTicks >= 20 && "CI silence".equals(ClientRuntime.activePreset().name())
                    && "ci_silence".equals(ClientRuntime.currentRuleId()) && !ClientRuntime.isVoicePlaying()) {
                var vanilla = SimpleSoundInstance.forMusic(SoundEvent.createVariableRangeEvent(ResourceLocation.parse("minecraft:music.game")));
                long before = ((Number) ClientRuntime.diagnostics().get("suppressedVanilla")).longValue();
                mc.getSoundManager().play(vanilla);
                if (((Number) ClientRuntime.diagnostics().get("suppressedVanilla")).longValue() <= before)
                    throw new IllegalStateException("Deliberate silence allowed vanilla music");
                mark("explicit-silence", Map.of("silenceSuppressesVanilla", true));
                phase = 8; phaseTick = ticks;
            } else if (phase == 8 && ticks - phaseTick > 80) {
                mark(MODE + "-finished", Map.of("success", true));
                phase = 9;
                mc.stop();
            }
        } catch (Throwable failure) {
            mark("failure", Map.of("phase", phase, "error", failure.toString()));
            phase = 9;
            mc.stop();
        }
    }

    private static void mark(String name, Map<String, Object> extra) {
        try {
            Files.createDirectories(OUT);
            Map<String, Object> result = new LinkedHashMap<>(ClientRuntime.diagnostics());
            result.putAll(extra); result.put("phase", phase); result.put("ticks", ticks);
            result.put("elapsedSeconds", (System.nanoTime() - started) / 1e9);
            result.put("preset", ClientRuntime.activePreset().name());
            result.put("rule", ClientRuntime.currentRuleId()); result.put("sound", ClientRuntime.currentSoundId());
            result.put("sourceCommit", System.getenv("GITHUB_SHA"));
            result.put("runId", System.getenv("GITHUB_RUN_ID"));
            result.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
            if (VISUAL_SCENARIOS.containsKey(name)) result.put("screenshot", capture(name));
            // The driver advances only after this marker exists. Capture first so
            // a connection/reload/admin update cannot race ahead of the image.
            Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(result));
            System.out.println("CRMP_SMOKE " + name + " " + result);
        } catch (Exception exception) { throw new RuntimeException(exception); }
    }

    private static Map<String, Object> capture(String name) throws Exception {
        if (!"true".equals(System.getenv("GITHUB_ACTIONS")))
            throw new IllegalStateException("Evidence capture is restricted to the hosted workflow");
        Minecraft mc = Minecraft.getInstance();
        Path directory = OUT.resolve("screenshots");
        Files.createDirectories(directory);
        Path png = directory.resolve(name + ".png");
        Map<String, Object> evidence = new LinkedHashMap<>();
        // Original Minecraft framebuffer, with no crop, annotation, or retouch.
        // Synchronous read/save is deliberate CI-only work and adds capture cost
        // to future whole-run runtime timings; it is absent from the shipped JAR.
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(png);
            evidence.put("width", image.getWidth());
            evidence.put("height", image.getHeight());
        }
        evidence.put("path", "build/ci/screenshots/" + png.getFileName());
        evidence.put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(png))));
        evidence.put("scenario", VISUAL_SCENARIOS.get(name));
        evidence.put("capturedAtUtc", Instant.now().toString());
        evidence.put("screen", mc.screen == null ? "in_world" : mc.screen.getClass().getSimpleName());
        evidence.put("source", "Minecraft framebuffer in the same hosted runtime run");
        evidence.put("scope", "Visual context only; audio and server assertions are in the accompanying JSON and logs");
        return evidence;
    }
}
