package dev.anya.crmp.client;

import com.google.gson.Gson;
import com.mojang.brigadier.arguments.BoolArgumentType;
import dev.anya.crmp.core.MusicContext;
import dev.anya.crmp.core.Preset;
import dev.anya.crmp.core.PresetCodec;
import dev.anya.crmp.core.RuleEngine;
import dev.anya.crmp.core.LegacySongpack;
import dev.anya.crmp.core.PlayerPresetSelection;
import dev.anya.crmp.core.PlayerPresetSelection.Mode;
import dev.anya.crmp.network.ClientBridge;
import dev.anya.crmp.network.ClientStatusPayload;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.JOrbisAudioStream;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

public final class ClientRuntime {
    private static final Logger LOG = LoggerFactory.getLogger("CRMP/Client");
    private static final Path CONFIG = FMLPaths.CONFIGDIR.get().resolve("crmp");
    private static final Path LOCAL_FILE = CONFIG.resolve("client.json");
    private static final Path OPTIONS_FILE = CONFIG.resolve("client-options.json");
    private static final Path SELECTION_FILE = CONFIG.resolve("preset-selection.json");
    private static final Path SONGPACK = FMLPaths.GAMEDIR.get().resolve("resourcepacks/Cobblemon-Unyielding-ReactiveMusic-UwU-v4.zip");
    private static final Path LOCAL_CACHE = FMLPaths.GAMEDIR.get().resolve("crmp-cache/local-songpacks-v1");
    private static final AudioCache CACHE = new AudioCache(FMLPaths.GAMEDIR.get().resolve("crmp-cache/audio-v1"));
    private static final ThreadPoolExecutor IO = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(8), task -> { Thread t = new Thread(task, "CRMP-audio-io"); t.setDaemon(true); return t; },
            new ThreadPoolExecutor.AbortPolicy());
    private static final AtomicLong GENERATION = new AtomicLong();
    private static final AtomicLong LOCAL_GENERATION = new AtomicLong();
    private static final AtomicLong DECODE_PASSES = new AtomicLong();
    private static final TransitionGate GATE = new TransitionGate();
    private static final Random RANDOM = new Random();
    private static final IdentityHashMap<SoundInstance, Long> EXTERNAL = new IdentityHashMap<>();
    private static final Preset STANDALONE = PresetCodec.defaults();
    private static Preset local = STANDALONE;
    private static Preset remote;
    private static Preset offeredRemote;
    private static String offeredDigest = "";
    private static Mode selectedPreset = Mode.AUTO;
    private static String resolvedLocal = "standalone", localPackStatus = "Checking local playlist", localProblem = "";
    private static boolean startupReady, importPending, announcedResolution;
    private static LegacySongpack.Loaded localSongpack;
    private static String latestLocalHash = "", previousLocalHash = "";
    private static LocalChoice localChoice;
    private record LocalChoice(Preset preset, LegacySongpack.Loaded songpack, String resolved, String status) { }
    private static Preset playbackPreset;
    private static net.minecraft.client.multiplayer.ClientLevel playbackLevel;
    private static Preset.Rule rule;
    private static MusicVoice voice;
    private static Preset.Choice choice;
    private static String activeDigest = PresetCodec.digest(local), lastError = "", previousAudioHash = "";
    private static volatile String audioHash = "";
    private static long tick, starts, suppressedVanilla, voiceStarted, nextPoll, lastEvaluationNs, maxEvaluationNs,
            evaluationSamples, totalEvaluationNs;
    private static float gain, targetGain;
    private static int fadeTicks = 20;
    private static boolean fadeOut, resourcesChanging, initialized;
    private static volatile boolean enabled = true, downloadsEnabled = true;
    private static boolean staging;
    private static boolean restoringLocal, recoveringLocal;
    private static Preset menuFallback;
    private static Pending pending;
    private record Pending(Preset preset, String digest, long generation, boolean remote,
                           ClientPacketListener connection, Path path) {}

    private ClientRuntime() {}

    public static void initialize() {
        if (initialized) return;
        initialized = true;
        ClientBridge.setReceiver(ClientRuntime::receive);
        loadLocal();
    }

    /** Receives server-authorized rules only. It accepts no client-originated URL requests. */
    public static void receive(String json, String digest) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) { minecraft.execute(() -> receive(json, digest)); return; }
        ClientPacketListener connection = minecraft.getConnection();
        enqueue(() -> {
            try {
                Preset candidate = PresetCodec.parse(json);
                if (!PresetCodec.digest(candidate).equals(digest)) throw new IOException("Preset digest mismatch");
                minecraft.execute(() -> {
                    if (minecraft.getConnection() != connection) return;
                    offeredRemote = candidate;
                    offeredDigest = digest;
                    if (useServer(candidate)) activateServer(candidate, digest, connection);
                    else {
                        sendStatus(digest, "ready", "Rules received; player's local preset is selected");
                        if (remote != null) { remote = null; activateLocal(); }
                    }
                });
            } catch (Exception error) {
                minecraft.execute(() -> {
                    lastError = concise(error);
                    sendStatus(digest, "failed", lastError);
                });
            }
        });
    }

    private static boolean useServer(Preset candidate) {
        return candidate != null && (selectedPreset == Mode.SERVER
            || selectedPreset == Mode.AUTO && !PlayerPresetSelection.untouchedServerDefault(candidate));
    }

    private static void activateServer(Preset candidate, String digest, ClientPacketListener connection) {
        long generation = GENERATION.incrementAndGet();
        staging = true;
        sendStatus(digest, "staging", "Preparing selected server preset");
        enqueue(() -> {
            try { stage(candidate, digest, generation, true, connection); }
            catch (Exception error) { fail(generation, digest, error); }
        });
    }

    private static void loadLocal() { loadLocal(null); }

    private static void loadLocal(Mode requested) {
        long request = LOCAL_GENERATION.incrementAndGet();
        importPending = true;
        enqueue(() -> {
            PlayerPresetSelection.Selection selection = null;
            try {
                Files.createDirectories(CONFIG);
                if (Files.exists(OPTIONS_FILE)) {
                    if (Files.size(OPTIONS_FILE) > 4096) throw new IOException("client-options.json is oversized");
                    var options = com.google.gson.JsonParser.parseString(Files.readString(OPTIONS_FILE)).getAsJsonObject();
                    boolean newEnabled = !options.has("enabled") || options.get("enabled").getAsBoolean();
                    boolean newDownloads = !options.has("downloads") || options.get("downloads").getAsBoolean();
                    Minecraft.getInstance().execute(() -> { enabled = newEnabled; downloadsEnabled = newDownloads; });
                }
                var resolvedSelection = requested == null ? PlayerPresetSelection.load(SELECTION_FILE, LOCAL_FILE)
                    : new PlayerPresetSelection.Selection(requested, true, false);
                AudioCache.check(() -> LOCAL_GENERATION.get() != request);
                if (requested != null || !Files.exists(SELECTION_FILE)) PlayerPresetSelection.save(SELECTION_FILE, resolvedSelection);
                selection = resolvedSelection; // Change in-memory intent only after persistence succeeds.
                Mode mode = selection.mode();
                LocalChoice prepared;
                if (mode == Mode.AUTO || mode == Mode.UNYIELDING) {
                    if (Files.exists(SONGPACK)) {
                        LegacySongpack.Loaded imported = LegacySongpack.load(SONGPACK, LOCAL_CACHE, () -> LOCAL_GENERATION.get() != request);
                        Path stamp = LOCAL_CACHE.resolve(imported.sha256() + "." + Mp3AudioStream.VALIDATION_CACHE_VERSION + ".validated");
                        if (!imported.cacheHit() || !Files.isRegularFile(stamp, java.nio.file.LinkOption.NOFOLLOW_LINKS)
                                || Files.size(stamp) != 64
                                || !Files.readString(stamp).equals(imported.sha256())) {
                            for (Path track : imported.tracks().values())
                                Mp3AudioStream.validate(track, () -> LOCAL_GENERATION.get() != request);
                            AudioCache.check(() -> LOCAL_GENERATION.get() != request);
                            if (Files.isSymbolicLink(stamp)) throw new IOException("Decoder cache marker must not be a symbolic link");
                            Files.writeString(stamp, imported.sha256());
                        }
                        prepared = new LocalChoice(imported.preset(), imported, "unyielding",
                            "Local Unyielding playlist: " + imported.tracks().size() + " tracks; original source order");
                    } else prepared = new LocalChoice(STANDALONE, null, "standalone",
                        "Local songpack missing; standalone fallback (original example audio)");
                } else if (mode == Mode.CUSTOM) {
                    if (!Files.exists(LOCAL_FILE)) Files.writeString(LOCAL_FILE, PresetCodec.toJson(STANDALONE));
                    if (Files.size(LOCAL_FILE) > PresetCodec.MAX_JSON_CHARS * 3L) throw new IOException("client.json is oversized");
                    prepared = new LocalChoice(PresetCodec.parse(Files.readString(LOCAL_FILE)), null, "custom", "Player's custom JSON preset");
                } else prepared = new LocalChoice(STANDALONE, null, "standalone", mode == Mode.SERVER
                    ? "Server mode selected; local menu stays independent"
                    : "Standalone fallback: original example audio, no Pokémon recordings");
                var saved = selection;
                Minecraft.getInstance().execute(() -> completeLocal(request, saved, prepared, ""));
            } catch (CancellationException ignored) {
                // A newer player choice supersedes this preparation, never its files.
            } catch (Exception error) {
                var saved = selection;
                Minecraft.getInstance().execute(() -> {
                    if (LOCAL_GENERATION.get() != request) return;
                    String problem = concise(error);
                    LocalChoice previous = startupReady
                        ? new LocalChoice(local, localSongpack, resolvedLocal, "Import failed; keeping previous playable preset: " + problem)
                        : new LocalChoice(STANDALONE, null, "standalone", "Import failed; standalone fallback: " + problem);
                    completeLocal(request, saved, previous, problem);
                });
            }
        });
    }

    private static void completeLocal(long request, PlayerPresetSelection.Selection selection, LocalChoice prepared, String problem) {
        if (LOCAL_GENERATION.get() != request) return;
        if (selection != null) selectedPreset = selection.mode();
        importPending = false;
        localChoice = prepared;
        announcedResolution = false;
        localPackStatus = prepared.status();
        localProblem = problem;
        if (useServer(offeredRemote) && Minecraft.getInstance().level != null) {
            // Private MP3s and bundled defaults have no shared resource-pack dependency.
            if (prepared.songpack() != null || prepared.preset() == STANDALONE) {
                local = prepared.preset(); localSongpack = prepared.songpack(); resolvedLocal = prepared.resolved();
                pruneLocalCache(prepared.songpack());
            }
            startupReady = true;
            if (remote != offeredRemote) activateServer(offeredRemote, offeredDigest, Minecraft.getInstance().getConnection());
        } else {
            remote = null;
            activateLocal();
        }
    }

    private static void activateLocal() {
        if (localChoice == null) return;
        long generation = GENERATION.incrementAndGet();
        Preset candidate = localChoice.preset();
        staging = true;
        enqueue(() -> {
            try { stage(candidate, PresetCodec.digest(candidate), generation, false, null); }
            catch (Exception error) { fail(generation, "", error); }
        });
    }

    public static void selectPreset(String mode) {
        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) { minecraft.execute(() -> selectPreset(mode)); return; }
        if (importPending) { message("Playlist preparation is still running"); return; }
        try { loadLocal(Mode.parse(mode)); }
        catch (IllegalArgumentException invalid) { message(invalid.getMessage()); }
    }

    public static void openPresetScreen() {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.setScreen(new PresetScreen(minecraft.screen));
    }
    public static boolean startupReady() { return startupReady; }

    private static String concise(Throwable error) {
        String text = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        text = text.replaceAll("[\\p{Cntrl}§]", " ");
        return text.length() > 220 ? text.substring(0, 220) : text;
    }

    private static void enqueue(Runnable action) {
        try { IO.execute(action); }
        catch (java.util.concurrent.RejectedExecutionException busy) {
            Minecraft.getInstance().execute(() -> {
                importPending = false;
                staging = false;
                lastError = "Music preparation queue is busy; retry the change";
                firstFailureFallback(lastError);
                message(lastError);
            });
        }
    }

    private static void stage(Preset candidate, String digest, long generation, boolean fromServer, ClientPacketListener connection) throws IOException {
        AudioCache.check(() -> GENERATION.get() != generation);
        Path prepared = null;
        if (candidate.audio() != null) {
            if (candidate.audio().sha256().equals(audioHash) && AudioResourcePacks.directory() != null) {
                Path existing = AudioResourcePacks.directory();
                Minecraft.getInstance().execute(() -> applyStaged(candidate, digest, generation, fromServer, connection, existing));
                return; // Rule-only edit: no disk scan, decoding, download or resource reload.
            }
            prepared = CACHE.prepare(candidate.audio(), () -> GENERATION.get() != generation, downloadsEnabled).directory();
            validateDecoding(prepared, generation);
        }
        Path finalPrepared = prepared;
        Minecraft.getInstance().execute(() -> applyStaged(candidate, digest, generation, fromServer, connection, finalPrepared));
    }

    private static void validateDecoding(Path directory, long generation) throws IOException {
        DECODE_PASSES.incrementAndGet();
        try (var paths = Files.walk(directory.resolve("assets/crmp_custom/sounds"))) {
            for (Path path : paths.filter(p -> p.toString().endsWith(".ogg")).toList()) {
                try (JOrbisAudioStream stream = new JOrbisAudioStream(Files.newInputStream(path))) {
                    var format = stream.getFormat();
                    if (format.getChannels() < 1 || format.getChannels() > 2 || !Float.isFinite(format.getSampleRate())
                            || format.getSampleRate() < 8000 || format.getSampleRate() > 192000)
                        throw new IOException("Custom Ogg must be mono/stereo at 8–192 kHz: " + path.getFileName());
                    long[] samples = {0};
                    long maximum = (long) (format.getSampleRate() * format.getChannels() * 300);
                    for (;;) {
                        AudioCache.check(() -> GENERATION.get() != generation);
                        boolean more = stream.readChunk((it.unimi.dsi.fastutil.floats.FloatConsumer) value -> samples[0]++);
                        if (samples[0] > maximum) throw new IOException("Custom track exceeds five minutes: " + path.getFileName());
                        if (!more) break;
                    }
                    if (samples[0] == 0) throw new IOException("Custom track contains no decoded audio: " + path.getFileName());
                }
            }
        }
    }

    private static void applyStaged(Preset candidate, String digest, long generation, boolean fromServer,
                                    ClientPacketListener connection, Path prepared) {
        Minecraft minecraft = Minecraft.getInstance();
        if (GENERATION.get() != generation || (fromServer && minecraft.getConnection() != connection)) return;
        if (resourcesChanging || minecraft.getOverlay() != null || minecraft.getSoundManager() == null) {
            pending = new Pending(candidate, digest, generation, fromServer, connection, prepared);
            return;
        }
        if (!fromServer && Minecraft.getInstance().level != null && useServer(offeredRemote)) {
            // Do not replace last-good local state before its own resources can be verified.
            // The edited file is read again after disconnect.
            staging = false;
            return;
        }
        if (!fromServer && localChoice != null && candidate == localChoice.preset() && localChoice.songpack() != null) {
            // Local MP3 voices supply their own verified stream; no remote Ogg pack is replaced.
            commit(candidate, digest, false);
            return;
        }
        String nextHash = candidate.audio() == null ? "" : candidate.audio().sha256();
        if (Objects.equals(nextHash, audioHash) && !resourcesChanging) {
            try { verifySoundEvents(candidate); commit(candidate, digest, fromServer); }
            catch (Exception error) { fail(generation, digest, error); }
            return;
        }
        Path previous = AudioResourcePacks.directory();
        resourcesChanging = true;
        stopVoice();
        AudioResourcePacks.reload(prepared).whenComplete((ignored, error) -> minecraft.execute(() -> {
            Throwable problem = error;
            if (problem == null) {
                try { verifySoundEvents(candidate); } catch (Exception invalid) { problem = invalid; }
            }
            if (problem != null || GENERATION.get() != generation || (fromServer && minecraft.getConnection() != connection)) {
                Throwable finalProblem = problem;
                AudioResourcePacks.reload(previous).whenComplete((unused, restoreError) -> minecraft.execute(() -> {
                    resourcesChanging = false;
                    GATE.reset();
                    playbackPreset = null;
                    if (finalProblem != null) fail(generation, digest, finalProblem);
                    if (restoreError != null) LOG.error("Could not restore previous resource pack", restoreError);
                }));
                return;
            }
            resourcesChanging = false;
            previousAudioHash = audioHash;
            audioHash = nextHash;
            CACHE.protect(audioHash, previousAudioHash);
            commit(candidate, digest, fromServer);
        }));
    }

    private static void verifySoundEvents(Preset candidate) throws IOException {
        var manager = Minecraft.getInstance().getSoundManager();
        for (var entry : candidate.tracks().entrySet()) {
            if (manager.getSoundEvent(ResourceLocation.parse(entry.getValue().sound())) == null)
                throw new IOException("Track '" + entry.getKey() + "' refers to missing sound event " + entry.getValue().sound());
        }
    }

    private static void commit(Preset candidate, String digest, boolean fromServer) {
        if (fromServer) remote = candidate;
        else {
            local = candidate;
            if (localChoice != null && candidate == localChoice.preset()) {
                localSongpack = localChoice.songpack();
                resolvedLocal = localChoice.resolved();
                pruneLocalCache(localSongpack);
            }
        }
        activeDigest = digest;
        if (!recoveringLocal) lastError = fromServer ? "" : localProblem;
        startupReady = true;
        staging = false;
        restoringLocal = recoveringLocal = false;
        menuFallback = null;
        CACHE.protect(audioHash, previousAudioHash, local.audio() == null ? "" : local.audio().sha256());
        playbackPreset = null;
        GATE.reset();
        nextPoll = 0;
        Minecraft.getInstance().getMusicManager().stopPlaying();
        sendStatus(digest, "ready", "Revision " + candidate.revision() + " ready");
        LOG.info("CRMP revision {} ready; remote={}, audio={}", candidate.revision(), fromServer, audioHash);
    }

    private static void pruneLocalCache(LegacySongpack.Loaded imported) {
        if (imported == null) return;
        if (!imported.sha256().equals(latestLocalHash)) {
            previousLocalHash = latestLocalHash;
            latestLocalHash = imported.sha256();
        }
        var protectedHashes = new java.util.HashSet<String>();
        protectedHashes.add(latestLocalHash);
        if (!previousLocalHash.isEmpty()) protectedHashes.add(previousLocalHash);
        try {
            IO.execute(() -> {
                try { LegacySongpack.prune(LOCAL_CACHE, protectedHashes); }
                catch (IOException error) { LOG.warn("Could not prune inactive local songpack cache", error); }
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            // The current playable revision is more important than optional cleanup;
            // the next successful import retries the bounded-cache maintenance.
            LOG.debug("Local songpack cache cleanup deferred while preparation is busy");
        }
    }

    private static void fail(long generation, String digest, Throwable error) {
        if (error instanceof CancellationException) return;
        Minecraft.getInstance().execute(() -> {
            if (GENERATION.get() != generation) return;
            staging = false;
            lastError = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            if (lastError.length() > 240) lastError = lastError.substring(0, 240);
            LOG.warn("CRMP update rejected; retaining previous playable revision: {}", lastError);
            message("Update rejected: " + lastError);
            sendStatus(digest, "failed", lastError);
            firstFailureFallback(lastError);
            if (restoringLocal) {
                if (!recoveringLocal) {
                    recoveringLocal = true;
                    Preset lastGood = local;
                    enqueue(() -> {
                        try { stage(lastGood, PresetCodec.digest(lastGood), generation, false, null); }
                        catch (Exception restoreError) { fail(generation, "", restoreError); }
                    });
                } else {
                    // External deletion/corruption may make the last local pack unavailable.
                    // Use original bundled menu audio temporarily, preserving the user's local config.
                    restoringLocal = recoveringLocal = false;
                    menuFallback = PresetCodec.defaults();
                    playbackPreset = null;
                    GATE.reset();
                }
            }
        });
    }

    private static void firstFailureFallback(String problem) {
        if (startupReady) return;
        // Preserve the saved choice and source when a first activation fails
        // after parsing, rather than leaving world playback permanently gated.
        local = STANDALONE;
        localSongpack = null;
        resolvedLocal = "standalone";
        localPackStatus = "Selected preset could not activate; standalone fallback: " + problem;
        localChoice = new LocalChoice(STANDALONE, null, "standalone", localPackStatus);
        startupReady = true;
        playbackPreset = null;
        GATE.reset();
        nextPoll = 0;
    }

    static void tick(ClientTickEvent.Post event) {
        Minecraft minecraft = Minecraft.getInstance();
        tick++;
        // A new client world invalidates the old selection even if the preset
        // object is unchanged. Minecraft stops the old world's channels during
        // portal travel; replaying the previous rule before the next poll would
        // briefly restart the outgoing biome's track in the destination.
        if (minecraft.level != playbackLevel) {
            playbackLevel = minecraft.level;
            invalidatePlaybackSelection();
        }
        // Wait for the destination's player, biome chunks and initial time data
        // before selecting music. Keep menu ownership independent when no world
        // exists, and keep ordinary same-world boundary debounce unchanged.
        if (minecraft.level != null && (minecraft.player == null || minecraft.player.level() != minecraft.level
                || minecraft.screen instanceof net.minecraft.client.gui.screens.ReceivingLevelScreen
                || !minecraft.level.hasChunkAt(minecraft.player.blockPosition()))) {
            invalidatePlaybackSelection();
            return;
        }
        if (resourcesChanging || minecraft.getOverlay() != null) return;
        if (pending != null) {
            Pending next = pending;
            pending = null;
            applyStaged(next.preset(), next.digest(), next.generation(), next.remote(), next.connection(), next.path());
            if (resourcesChanging) return;
        }
        if (restoringLocal || minecraft.level != null && !startupReady) { stopVoice(); return; }
        Preset preset = activePreset();
        if (!enabled || !preset.settings().enabled()) { stopVoice(); playbackPreset = null; return; }
        if (minecraft.player != null && startupReady && !announcedResolution) {
            announcedResolution = true;
            if (remote != null && useServer(remote)) message("Music: configured server preset");
            else message("Music: " + localPackStatus);
        }
        if (preset != playbackPreset) {
            stopVoice();
            rule = null;
            choice = null;
            playbackPreset = preset;
            minecraft.getMusicManager().stopPlaying();
            GATE.reset();
            nextPoll = 0;
        }
        boolean otherMusic = checkOtherMusic(preset);
        if (otherMusic) {
            yieldToOtherMusic();
            return;
        }
        if (tick >= nextPoll) {
            long start = System.nanoTime();
            Preset.Rule next = preset == local && localSongpack != null
                ? localSongpack.playlist().select(capture(preset), minecraft.screen instanceof net.minecraft.client.gui.screens.WinScreen)
                : RuleEngine.select(preset, capture(preset));
            int minimum = rule == null ? 0 : (rule.minPlayTicks() >= 0 ? rule.minPlayTicks() : preset.settings().minPlayTicks());
            if (GATE.update(next == null ? null : next.id(), tick, preset.settings().settleTicks(), minimum, next != null && next.force()))
                transition(next, preset);
            nextPoll = tick + preset.settings().contextPollTicks();
            lastEvaluationNs = System.nanoTime() - start;
            maxEvaluationNs = Math.max(maxEvaluationNs, lastEvaluationNs);
            evaluationSamples++;
            totalEvaluationNs += lastEvaluationNs;
        }
        if (voice != null && !voice.streamError().isEmpty()) {
            lastError = voice.streamError();
            localPackStatus = "Private track could not play: " + lastError;
            stopVoice();
            rule = null;
            nextPoll = tick + 100;
        }
        if (voice != null && tick - voiceStarted > 8 && !minecraft.getSoundManager().isActive(voice)) {
            stopVoice();
        }
        if (voice != null) {
            float step = Math.max(0.0001f, targetGain / Math.max(1, fadeTicks));
            if (fadeOut) {
                gain = Math.max(0, gain - step);
                voice.gain(gain);
                if (gain <= 0.0001f) stopVoice();
            } else {
                gain = Math.min(targetGain, gain + step);
                voice.gain(gain);
            }
        }
        if (voice == null && rule != null && !rule.silence()) startVoice(preset);
    }

    private static void transition(Preset.Rule next, Preset preset) {
        rule = next;
        fadeTicks = next == null || next.fadeTicks() < 0 ? preset.settings().fadeTicks() : next.fadeTicks();
        if (voice != null) {
            fadeOut = true;
            if (fadeTicks == 0) stopVoice();
        }
    }

    private static void startVoice(Preset preset) {
        try {
            choice = RuleEngine.choose(preset, rule, RANDOM);
            if (choice == null) return;
            Preset.Track track = preset.tracks().get(choice.track());
            targetGain = track.volume() * choice.volume() * preset.settings().masterVolume();
            if (targetGain <= 0) return;
            Path privateTrack = preset == local && localSongpack != null ? localSongpack.tracks().get(choice.track()) : null;
            voice = privateTrack == null ? new MusicVoice(ResourceLocation.parse(track.sound()))
                : new MusicVoice(ResourceLocation.parse(track.sound()), privateTrack);
            gain = fadeTicks == 0 ? targetGain : 0.0001f;
            voice.gain(gain);
            fadeOut = false;
            voiceStarted = tick;
            starts++;
            Minecraft.getInstance().getSoundManager().play(voice);
        } catch (RuntimeException error) {
            stopVoice();
            LOG.warn("Could not start CRMP track", error);
        }
    }

    private static void stopVoice() {
        if (voice != null) {
            voice.finish();
            Minecraft.getInstance().getSoundManager().stop(voice);
            voice = null;
        }
        gain = 0;
        fadeOut = false;
    }

    private static void yieldToOtherMusic() {
        invalidatePlaybackSelection();
    }

    private static void invalidatePlaybackSelection() {
        stopVoice();
        // The suspended location is no longer a playable selection. On return,
        // evaluate the current context as a fresh start before any voice can play.
        // Subsequent boundary changes still use the normal debounce/minimum hold.
        rule = null;
        choice = null;
        GATE.reset();
        nextPoll = 0;
    }

    private static MusicContext capture(Preset preset) {
        var minecraft = Minecraft.getInstance();
        var level = minecraft.level;
        var player = minecraft.player;
        if (level == null || player == null) return new MusicContext(true, "", "", java.util.Set.of(), false, "clear", false, false, false);
        BlockPos pos = player.blockPosition();
        var biome = level.getBiome(pos);
        String id = biome.unwrapKey().map(key -> key.location().toString()).orElse("minecraft:plains");
        var tags = biome.tags().map(tag -> tag.location().toString()).collect(Collectors.toSet());
        int surface = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos.getX(), pos.getZ());
        // A dimension's permanent roof is not a cave; Nether surface music must remain reachable.
        boolean underground = !level.dimensionType().hasCeiling() && !level.canSeeSky(pos)
                && pos.getY() <= surface - preset.settings().undergroundDepth();
        boolean deep = underground && pos.getY() <= preset.settings().deepUndergroundY();
        String weather = level.isThundering() ? "thunder" : level.isRaining()
                ? (biome.value().getPrecipitationAt(pos) == Biome.Precipitation.SNOW ? "snow" : "rain") : "clear";
        long time = Math.floorMod(level.getDayTime(), 24000);
        return new MusicContext(false, level.dimension().location().toString(), id, tags, time >= 13000 && time < 23000,
                weather, underground, deep, player.isUnderWater());
    }

    static void onSound(PlaySoundEvent event) {
        SoundInstance sound = event.getSound();
        if (sound == null || sound instanceof MusicVoice || !enabled || !activePreset().settings().enabled()) return;
        var location = sound.getLocation();
        if (location.getNamespace().equals("minecraft") && sound.getSource() == SoundSource.MUSIC) {
            event.setSound(null);
            suppressedVanilla++;
            return;
        }
        if (activePreset().settings().respectOtherMusic() && (sound.getSource() == SoundSource.MUSIC
                || location.getPath().startsWith("battle.pv") || sound.getSource() == SoundSource.RECORDS)) {
            if (EXTERNAL.size() >= 128) {
                SoundInstance oldest = EXTERNAL.entrySet().stream().min(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
                EXTERNAL.remove(oldest);
            }
            EXTERNAL.put(sound, tick);
            yieldToOtherMusic();
        }
    }

    private static boolean checkOtherMusic(Preset preset) {
        if (!preset.settings().respectOtherMusic()) { EXTERNAL.clear(); return false; }
        var soundManager = Minecraft.getInstance().getSoundManager();
        EXTERNAL.entrySet().removeIf(entry -> tick - entry.getValue() > 20 && !soundManager.isActive(entry.getKey()));
        return !EXTERNAL.isEmpty();
    }

    static void onDisconnect(ClientPlayerNetworkEvent.LoggingOut event) {
        GENERATION.incrementAndGet();
        remote = null;
        offeredRemote = null;
        offeredDigest = "";
        announcedResolution = false;
        activeDigest = PresetCodec.digest(local);
        EXTERNAL.clear();
        stopVoice();
        GATE.reset();
        playbackPreset = null;
        playbackLevel = null;
        nextPoll = 0;
        staging = false;
        restoringLocal = localSongpack == null && local.audio() != null;
        recoveringLocal = false;
        menuFallback = null;
        // Re-read the local profile: a server join may have superseded a slow startup audio stage.
        loadLocal();
    }

    static void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("crmpclient")
                .then(Commands.literal("status").executes(ctx -> { message(new Gson().toJson(diagnostics())); return 1; }))
                .then(Commands.literal("reload").executes(ctx -> { loadLocal(); message("Reloading the selected local playlist"); return 1; }))
                .then(Commands.literal("preset").executes(ctx -> { openPresetScreen(); return 1; })
                    .then(Commands.argument("mode", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .suggests((ctx, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(
                            java.util.List.of("auto", "unyielding", "standalone", "custom", "server"), builder))
                        .executes(ctx -> { selectPreset(com.mojang.brigadier.arguments.StringArgumentType.getString(ctx, "mode")); return 1; })))
                .then(Commands.literal("enabled").then(Commands.argument("value", BoolArgumentType.bool()).executes(ctx -> {
                    enabled = BoolArgumentType.getBool(ctx, "value"); saveOptions(); message("Music " + (enabled ? "enabled" : "disabled")); return 1;
                })))
                .then(Commands.literal("downloads").then(Commands.argument("value", BoolArgumentType.bool()).executes(ctx -> {
                    downloadsEnabled = BoolArgumentType.getBool(ctx, "value"); saveOptions(); message("Server audio downloads " + (downloadsEnabled ? "enabled" : "disabled")); return 1;
                }))));
    }

    private static void saveOptions() {
        String json = new Gson().toJson(Map.of("enabled", enabled, "downloads", downloadsEnabled));
        enqueue(() -> { try { Files.createDirectories(CONFIG); Files.writeString(OPTIONS_FILE, json); } catch (IOException e) { LOG.warn("Could not save client options", e); } });
    }
    private static void message(String text) {
        var minecraft = Minecraft.getInstance();
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal("[CRMP] " + text), false);
    }
    private static void sendStatus(String digest, String status, String detail) {
        if (digest == null || !digest.matches("[a-f0-9]{64}")) return;
        var connection = Minecraft.getInstance().getConnection();
        if (connection != null && connection.hasChannel(ClientStatusPayload.TYPE))
            PacketDistributor.sendToServer(new ClientStatusPayload(digest, status, detail));
    }

    public static Preset activePreset() {
        var minecraft = Minecraft.getInstance();
        if (minecraft.level != null && remote != null && useServer(remote)) return remote;
        if (localSongpack != null && minecraft.level == null && !(minecraft.screen instanceof net.minecraft.client.gui.screens.WinScreen))
            return STANDALONE; // World songpacks never turn their first location rule into menu music.
        return menuFallback == null ? local : menuFallback;
    }
    public static Preset localProfile() { return local; }
    public static String currentRuleId() { return rule == null ? "" : rule.id(); }
    public static String currentSoundId() { return voice == null ? "" : voice.getLocation().toString(); }
    public static boolean isVoicePlaying() { return voice != null && Minecraft.getInstance().getSoundManager().isActive(voice); }
    public static Map<String, Object> diagnostics() {
        Map<String, Object> result = new HashMap<>();
        result.put("revision", activePreset().revision()); result.put("activeDigest", activeDigest);
        result.put("audioHash", audioHash); result.put("resourceReloads", AudioResourcePacks.reloads());
        result.put("decodePasses", DECODE_PASSES.get()); result.put("resourcesChanging", resourcesChanging);
        result.put("remote", offeredRemote != null); result.put("staging", staging); result.put("lastError", lastError);
        result.put("selectedPreset", selectedPreset.key());
        result.put("resolvedPreset", Minecraft.getInstance().level != null && remote != null && useServer(remote) ? "server" : resolvedLocal);
        result.put("localPackStatus", localPackStatus);
        result.put("localPackSha256", localSongpack == null ? "" : localSongpack.sha256());
        result.put("localTrack", voice != null && voice.getLocation().getNamespace().equals("crmp_local") ? voice.getLocation().getPath() : "");
        result.put("startupReady", startupReady); result.put("importPending", importPending);
        result.put("selectionPending", importPending || resourcesChanging);
        result.putAll(Mp3AudioStream.diagnostics());
        result.put("restoringLocal", restoringLocal); result.put("menuFallback", menuFallback != null);
        result.put("rule", currentRuleId()); result.put("sound", currentSoundId()); result.put("voicePlaying", isVoicePlaying());
        result.put("starts", starts); result.put("suppressedVanilla", suppressedVanilla);
        result.put("downloads", CACHE.downloads()); result.put("cacheHits", CACHE.cacheHits()); result.put("bytesTransferred", CACHE.bytesTransferred());
        result.put("lastEvaluationMicros", lastEvaluationNs / 1000d); result.put("maxEvaluationMicros", maxEvaluationNs / 1000d);
        result.put("evaluationSamples", evaluationSamples); result.put("totalEvaluationMicros", totalEvaluationNs / 1000d);
        result.put("meanEvaluationMicros", evaluationSamples == 0 ? 0d : totalEvaluationNs / (evaluationSamples * 1000d));
        return result;
    }
}

