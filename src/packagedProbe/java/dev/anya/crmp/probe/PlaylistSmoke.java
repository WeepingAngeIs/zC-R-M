package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import dev.anya.crmp.client.ClientRuntime;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.jar.JarInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Separate CI probe: production CRMP is loaded from the exact packaged JAR. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class PlaylistSmoke {
    private static final String MODE = System.getProperty("crmp.playlistSmoke", "");
    private static final Path OUT = Path.of("../../build/ci/playlist").toAbsolutePath().normalize();
    private static final long START = System.nanoTime();
    private static int ticks, phase, phaseTick, worldTicks;
    private static long menuPlaybackBytes, initialValidationPasses;
    private static SimpleSoundInstance externalMusic;
    private static Map<String, Object> packagedRuntime;

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (MODE.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        ticks++;
        worldTicks = mc.level != null && mc.player != null && mc.screen == null && mc.getOverlay() == null
                ? worldTicks + 1 : 0;
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Playlist probe is hosted-only");
            if (packagedRuntime == null) verifyPackagedRuntime();
            if (ticks > 14000) throw new IllegalStateException("Playlist probe timed out: " + MODE + " phase " + phase);
            if (!ClientRuntime.startupReady()) {
                require(!ClientRuntime.isVoicePlaying() || mc.level == null && "crmp:menu".equals(ClientRuntime.currentSoundId()),
                        "A world fallback voice started before first-run selection resolved");
                return;
            }
            if (phase == 0 && mc.screen instanceof TitleScreen && mc.getOverlay() == null
                    && ticks > 80 && ClientRuntime.isVoicePlaying()) {
                require("crmp:menu".equals(ClientRuntime.currentSoundId()), "Local title music is not separate from world playlist");
                checkInitialSelection();
                if (!MODE.equals("cold")) {
                    ClientRuntime.openPresetScreen();
                    phase = 90; phaseTick = ticks;
                    return;
                }
                require(number("mp3PlaybackPcmBytes") == 0, "World MP3 played in the title menu");
                menuPlaybackBytes = number("mp3PlaybackPcmBytes");
                initialValidationPasses = number("mp3ValidationPasses");
                require(initialValidationPasses == 32, "Cold fixture did not validate all 32 original MP3s");
                mark("cold-menu", "Cold start: imported local playlist with separate title-menu music",
                        Map.of("noWorldVoiceBeforeSelection", true, "menuIndependent", true));
                phase = 1;
                ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                        new ServerData("CRMP disposable playlist fixture", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
            } else if (phase == 1 && worldTicks >= 20 && bool("remote")) {
                mark("cold-connected", null, Map.of("receivedServerProfile", true));
                phase = 2;
            } else if (phase == 2 && requested("check-plains") && worldTicks >= 20 && playing("pewter")) {
                checkChoice("auto", "unyielding");
                require(number("mp3PlaybackPcmBytes") > menuPlaybackBytes, "Selected local MP3 supplied no playback PCM");
                mark("cold-plains", "First world selection: source playlist's Pewter slot in daytime plains",
                        Map.of("actualTrack", "pewter", "untouchedServerDefaultYielded", true, "mp3DecoderPlayed", true));
                phase = 3;
            } else if (phase == 3 && requested("check-beach") && worldTicks >= 20 && playing("time_gear")) {
                mark("cold-beach", "Source order selects the dedicated beach slot in a real beach biome",
                        Map.of("actualTrack", "time_gear", "vanillaBeachFixture", true));
                // A real original CRMP sound through the external-music path. This
                // is not a claim of running Cobblemon's battle engine in this fixture.
                externalMusic = SimpleSoundInstance.forMusic(SoundEvent.createVariableRangeEvent(ResourceLocation.parse("crmp:explore")));
                mc.getSoundManager().play(externalMusic);
                require(!ClientRuntime.isVoicePlaying(), "Ambient MP3 did not yield when external music started");
                phase = 4; phaseTick = ticks;
            } else if (phase == 4 && ticks - phaseTick > 15) {
                require(mc.getSoundManager().isActive(externalMusic), "External original-music fixture did not play");
                require(!ClientRuntime.isVoicePlaying(), "Ambient MP3 overlapped external music");
                mark("cold-external-yield", "World view while ambient music yields to a synthetic external music event",
                        Map.of("externalMusicActive", true, "ambientStopped", true, "realCobblemonBattleTest", false));
                mc.getSoundManager().stop(externalMusic);
                phase = 5;
            } else if (phase == 5 && playing("time_gear") && worldTicks >= 20) {
                mark("cold-resumed", "Local MP3 playlist resumes after external music stops", Map.of("mp3Resumed", true));
                phase = 6;
            } else if (phase == 6 && "CI playlist server revision".equals(ClientRuntime.activePreset().name())
                    && ClientRuntime.isVoicePlaying() && worldTicks >= 20) {
                checkChoice("auto", "server");
                mark("cold-server-live", "Automatic mode follows an intentionally applied live server revision",
                        Map.of("configuredServerStillAuthoritativeInAuto", true));
                ClientRuntime.openPresetScreen();
                phase = 7; phaseTick = ticks;
            } else if (phase == 7 && ticks - phaseTick > 20 && mc.getOverlay() == null) {
                require(mc.screen != null, "Preset screen did not open");
                mark("cold-preset-screen", "Actual player-side preset switch screen before selecting local Unyielding", Map.of("actualPresetUi", true));
                press("Unyielding (local ZIP)");
                phase = 8; phaseTick = ticks;
            } else if (phase == 8 && ticks - phaseTick > 20 && choiceIs("unyielding", "unyielding") && playing("time_gear")) {
                require(number("mp3ValidationPasses") == initialValidationPasses,
                        "Reselecting unchanged verified local audio unnecessarily revalidated all MP3s");
                mark("cold-explicit-local", "Deliberate local Unyielding selection overrides the configured server preset",
                        Map.of("explicitLocalSelectionHonored", true, "verifiedMp3CacheReusedWithoutRevalidation", true));
                ClientRuntime.openPresetScreen();
                phase = 9; phaseTick = ticks;
            } else if (phase == 9 && ticks - phaseTick > 20 && mc.getOverlay() == null) {
                press("Standalone fallback");
                phase = 10;
            } else if (phase == 10 && choiceIs("standalone", "standalone") && !bool("selectionPending")) {
                mc.setScreen(null);
                phase = 11;
            } else if (phase == 11 && worldTicks >= 20 && ClientRuntime.isVoicePlaying()
                    && !ClientRuntime.currentSoundId().startsWith("crmp_local:")) {
                mark("cold-switched", "Actual Standalone switch completed and persisted from the in-game screen",
                        Map.of("guiSwitchCompleted", true, "savedForFreshRestart", true));
                finish();
            } else if (phase == 90 && ticks - phaseTick > 20 && mc.getOverlay() == null) {
                require(mc.screen != null, "Preset screen did not open");
                checkInitialSelection();
                mark(MODE + "-preset-screen", switch (MODE) {
                    case "restart" -> "Fresh process preserves the deliberate Standalone player selection";
                    case "migration" -> "Untouched beta.1 configuration migrates to automatic local-songpack selection";
                    case "edited" -> "Edited beta.1 configuration remains the player's Custom JSON selection";
                    case "missing" -> "Missing local songpack clearly resolves to Standalone fallback";
                    case "corrupt" -> "Corrupt local MP3 input is rejected without changing the saved selection";
                    default -> "Playlist selection check";
                }, Map.of("clientEntryPoint", true, "realMusicIncluded", false));
                finish();
            }
        } catch (Throwable failure) {
            mark("failure", null, Map.of("mode", MODE, "phase", phase, "error", failure.toString()));
            phase = 99;
            mc.stop();
        }
    }

    private static void checkInitialSelection() {
        switch (MODE) {
            case "cold", "migration" -> checkChoice("auto", "unyielding");
            case "restart" -> checkChoice("standalone", "standalone");
            case "edited" -> checkChoice("custom", "custom");
            case "missing" -> {
                checkChoice("auto", "standalone");
                require(text("localPackStatus").toLowerCase().contains("missing"), "Missing pack is not clearly reported");
            }
            case "corrupt" -> {
                checkChoice("auto", "standalone");
                require(number("mp3ValidationPasses") > 0, "Corrupt-audio case never reached the production MP3 validator");
                require(!text("lastError").isBlank() || text("localPackStatus").toLowerCase().matches(".*(corrupt|fail|invalid|error).*"),
                        "Corrupt MP3 input has no visible rejection status");
            }
            default -> throw new IllegalStateException("Unexpected hosted playlist mode: " + MODE);
        }
        require(!bool("importPending") && !bool("selectionPending"), "Selection was reported ready while still pending");
    }

    private static boolean playing(String alias) {
        return ClientRuntime.isVoicePlaying() && ClientRuntime.currentSoundId().equals("crmp_local:" + alias);
    }
    private static void verifyPackagedRuntime() throws Exception {
        String expectedHash = System.getenv("CRMP_PLAYLIST_JAR_SHA256");
        require(expectedHash != null && expectedHash.matches("[0-9a-f]{64}"), "Missing exact packaged-JAR hash");
        Path jar = ModList.get().getModFileById("crmp").getFile().getFilePath().toAbsolutePath().normalize();
        require(Files.isRegularFile(jar) && jar.getFileName().toString().endsWith(".jar"),
                "Production CRMP was loaded from development output rather than a packaged JAR: " + jar);
        String actualHash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
        require(expectedHash.equals(actualHash), "Loaded CRMP JAR differs from the deliverable");
        String productCommit;
        try (var archive = new JarInputStream(Files.newInputStream(jar))) {
            require(archive.getManifest() != null, "Production JAR has no manifest");
            productCommit = archive.getManifest().getMainAttributes().getValue("Build-Commit");
        }
        require(productCommit != null && productCommit.matches("[0-9a-f]{40}"), "Production JAR has no source commit");
        require(productCommit.equals(System.getenv("CRMP_PLAYLIST_JAR_SOURCE_COMMIT")),
                "Loaded production JAR source commit differs from its verified input");
        // Force the nested decoder to resolve in every scenario, including a
        // missing local pack. No external JLayer dependency is on this run.
        Class<?> decoder = Class.forName("javazoom.jl.decoder.Decoder", false, ClientRuntime.class.getClassLoader());
        packagedRuntime = new LinkedHashMap<>();
        packagedRuntime.put("jarFile", jar.getFileName().toString());
        packagedRuntime.put("jarSha256", actualHash);
        packagedRuntime.put("jarBytes", Files.size(jar));
        packagedRuntime.put("productCommit", productCommit);
        packagedRuntime.put("harnessCommit", System.getenv("GITHUB_SHA"));
        packagedRuntime.put("clientRuntimeClass", String.valueOf(ClientRuntime.class.getResource("ClientRuntime.class")));
        packagedRuntime.put("decoderClass", String.valueOf(decoder.getResource("Decoder.class")));
        packagedRuntime.put("sourceClassesOnRuntimeClasspath", false);
        packagedRuntime.put("externalJLayerOnRuntimeClasspath", false);
    }
    private static boolean choiceIs(String selected, String resolved) {
        return selected.equals(text("selectedPreset")) && resolved.equals(text("resolvedPreset"));
    }
    private static void checkChoice(String selected, String resolved) {
        require(choiceIs(selected, resolved), "Expected " + selected + " -> " + resolved + ", got "
                + text("selectedPreset") + " -> " + text("resolvedPreset") + "; " + text("lastError"));
    }
    private static String text(String key) { return String.valueOf(ClientRuntime.diagnostics().getOrDefault(key, "")); }
    private static boolean bool(String key) { return Boolean.TRUE.equals(ClientRuntime.diagnostics().get(key)); }
    private static long number(String key) {
        Object value = ClientRuntime.diagnostics().get(key);
        return value instanceof Number n ? n.longValue() : 0;
    }
    private static boolean requested(String name) { return Files.exists(OUT.resolve(name)); }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
    private static void press(String label) {
        var screen = Minecraft.getInstance().screen;
        require(screen != null, "Cannot press a preset button without the actual preset screen");
        for (var child : screen.children()) {
            if (child instanceof Button button && button.getMessage().getString().equals(label)) {
                require(button.active, "Preset button is disabled: " + label);
                button.onPress();
                return;
            }
        }
        throw new IllegalStateException("Actual preset button not found: " + label);
    }
    private static void finish() {
        mark(MODE + "-finished", null, Map.of("success", true));
        phase = 99;
        Minecraft.getInstance().stop();
    }
    private static void mark(String name, String scenario, Map<String, Object> extra) {
        try {
            Files.createDirectories(OUT);
            Map<String, Object> result = new LinkedHashMap<>(ClientRuntime.diagnostics());
            result.putAll(extra);
            result.put("mode", MODE); result.put("phase", phase); result.put("ticks", ticks);
            result.put("elapsedSeconds", (System.nanoTime() - START) / 1e9);
            result.put("sourceCommit", packagedRuntime == null ? System.getenv("CRMP_PLAYLIST_JAR_SOURCE_COMMIT")
                    : packagedRuntime.get("productCommit"));
            result.put("harnessCommit", System.getenv("GITHUB_SHA"));
            result.put("runId", System.getenv("GITHUB_RUN_ID"));
            result.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
            result.put("fixtureAudio", "Original hosted sine-wave MP3s; no private recordings");
            result.put("runtimeSource", "Exact production JAR in disposable client mods directory; separate CI probe only");
            if (packagedRuntime != null) result.put("packagedRuntime", packagedRuntime);
            if (scenario != null) result.put("screenshot", capture(name, scenario));
            Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(result));
            System.out.println("CRMP_PLAYLIST " + name + " " + result);
        } catch (Exception exception) { throw new RuntimeException(exception); }
    }
    private static Map<String, Object> capture(String name, String scenario) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Path directory = OUT.resolve("screenshots"); Files.createDirectories(directory);
        Path png = directory.resolve(name + ".png");
        Map<String, Object> result = new LinkedHashMap<>();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(png);
            result.put("width", image.getWidth()); result.put("height", image.getHeight());
        }
        result.put("path", "build/ci/playlist/screenshots/" + png.getFileName());
        result.put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(png))));
        result.put("scenario", scenario); result.put("capturedAtUtc", Instant.now().toString());
        result.put("screen", mc.screen == null ? "in_world" : mc.screen.getClass().getSimpleName());
        result.put("source", "Unmodified Minecraft framebuffer from this same hosted run");
        result.put("scope", "Visual context and actual preset UI; audio, migration, and server assertions require the paired results");
        return result;
    }
}
