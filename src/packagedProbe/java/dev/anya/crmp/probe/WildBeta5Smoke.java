package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.audio.Channel;
import com.mojang.blaze3d.platform.InputConstants;
import dev.anya.crmp.client.ClientRuntime;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarInputStream;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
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
import org.lwjgl.glfw.GLFW;
import org.lwjgl.openal.AL10;

/** Observer and real-input driver only. Production CRMP and Cobblemon are packaged JARs. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class WildBeta5Smoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.wildBeta5");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_WILD_OUTPUT", "../../build/ci/wild-beta5/client")).toAbsolutePath().normalize();
    private static final String EXPECTED_JAR = System.getenv("CRMP_BATTLE_JAR_SHA256");
    private static final String PRODUCT_COMMIT = System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT");
    private static final String CLIENT = "com.cobblemon.mod.common.client.CobblemonClient";
    private static final String MUSIC = "com.cobblemon.mod.common.client.sound.BattleMusicController";
    private static final String BATTLE_GUI = "com.cobblemon.mod.common.client.gui.battle.BattleGUI";
    private static final String BATTLE_SOUND = "com.cobblemon.mod.common.client.sound.instances.BattleMusicInstance";
    private static final InputConstants.Key SEND_KEY = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_R);
    private static final long START = System.nanoTime();
    private static volatile int ticks, phase;
    private static int phaseTick, worldTicks, stableTicks, battleStartTick, battleEndTick;
    private static long beforeBattlePcm, beforeBattleStarts, afterBattlePcm;
    private static String battleId = "";
    private static Map<String, Object> packagedRuntime;
    private static Map<String, Object> selectedTarget;
    private static SoundInstance actualBattleMusic;
    private static boolean heldKey, finished;
    private static volatile boolean audioStopped;
    private static volatile int ownerSerial, duplicateChannels, staleActiveOwners, postBattlePlayingSamples;
    private static int frames;
    private static String completedCapture = "";
    private record Capture(String name, String scenario, Map<String, Object> extra, int phase, String screen, int frame) { }
    private static Capture pendingCapture;
    private static final List<Map<String, Object>> INPUTS = new ArrayList<>();
    private static final Map<SoundInstance, Map<String, Object>> SOUNDS = Collections.synchronizedMap(new IdentityHashMap<>());
    // OpenAL source numbers can be reused for a different Channel object. Update
    // ownership for every source event, including non-music, to avoid stale owners.
    private static final Map<Integer, ChannelOwner> CHANNELS = Collections.synchronizedMap(new HashMap<>());
    private static final ConcurrentLinkedQueue<Map<String, Object>> SOUND_EVENTS = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<Map<String, Object>> AUDIO_SAMPLES = new ConcurrentLinkedQueue<>();
    private static final List<Map<String, Object>> VANILLA_TESTS = new ArrayList<>();
    private static final List<SoundInstance> VANILLA_INSTANCES = new ArrayList<>();
    private static final AtomicBoolean SAMPLE_QUEUED = new AtomicBoolean();
    private static final AtomicInteger SAMPLE_COUNT = new AtomicInteger();
    private static final AtomicReference<String> AUDIO_FAILURE = new AtomicReference<>();
    private static volatile Executor soundExecutor;
    private static volatile int actualBattleSourceEvents, menuPlayingSamples, ambientPlayingSamples, battlePlayingSamples;
    private static volatile int overlapSamples, vanillaPlayingSamples;
    private static volatile int preOwnershipVanillaPlayingSamples;
    private static volatile boolean crmpSourceObserved;
    private static volatile int staleAmbientSourceEvents, staleAmbientPlayingSamples, postBattleAmbientSourceEvents;
    private static volatile int firstPostBattleSourceTick = -1, lastBattlePlayingTick = -1;
    private static volatile String firstPostBattleSound = "";
    private static volatile Map<String, Object> latestAudioSample = Map.of();
    private static Field channelSource;

    private record ChannelOwner(SoundInstance sound, String role, int observedTick, int serial) { }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onSound(PlaySoundEvent event) {
        if (!ENABLED || audioStopped || !relevant(event.getOriginalSound())) return;
        SoundInstance sound = event.getOriginalSound();
        Map<String, Object> record = soundDescription(sound);
        record.put("kind", "PlaySoundEvent after production listeners");
        record.put("tick", ticks); record.put("phase", phase);
        record.put("cancelled", event.getSound() == null);
        SOUNDS.put(sound, record);
        SOUND_EVENTS.add(record);
    }

    @SubscribeEvent public static void onStreaming(PlayStreamingSourceEvent event) { sourceStarted(event); }
    @SubscribeEvent public static void onStatic(PlaySoundSourceEvent event) { sourceStarted(event); }

    private static void sourceStarted(net.neoforged.neoforge.client.event.sound.SoundEvent.SoundSourceEvent event) {
        if (!ENABLED || audioStopped) return;
        try {
            // These events run after Channel.play(), on Minecraft's audio executor.
            // Record actual channels; a null CRMP voice reference alone proves no such thing.
            if (soundExecutor == null) {
                Field executor = field(event.getEngine().getClass(), "executor");
                soundExecutor = (Executor) executor.get(event.getEngine());
                channelSource = field(Channel.class, "source");
            }
            SoundInstance sound = event.getSound();
            int source = channelSource.getInt(event.getChannel());
            if (!relevant(sound)) { CHANNELS.remove(source); return; }
            CHANNELS.put(source, new ChannelOwner(sound, role(sound), ticks, ++ownerSerial));
            if (role(sound).equals("menu") || role(sound).equals("ambient")) crmpSourceObserved = true;
            Map<String, Object> record = soundDescription(sound);
            record.put("kind", event.getClass().getSimpleName());
            record.put("tick", ticks); record.put("phase", phase);
            record.put("source", source); record.put("ownerSerial", ownerSerial);
            record.put("battleSourceEventsObserved", actualBattleSourceEvents);
            record.put("crmpSourceObserved", crmpSourceObserved);
            record.put("resolvedSound", sound.getSound().getLocation().toString());
            SOUND_EVENTS.add(record);
            if (role(sound).equals("battle")) {
                actualBattleSourceEvents++;
                if (!sound.getSound().getLocation().toString().equals("crmp_ci:battle_loop")
                        || !sound.getLocation().toString().equals("cobblemon:battle.pvw.default"))
                    throw new IllegalStateException("Battle audio did not resolve to the original CC0 fixture");
            }
            if (actualBattleSourceEvents > 0 && role(sound).equals("ambient")) {
                postBattleAmbientSourceEvents++;
                if (firstPostBattleSound.isEmpty()) {
                    firstPostBattleSound = sound.getLocation().toString();
                    firstPostBattleSourceTick = ticks;
                }
                if (!sound.getLocation().toString().equals("crmp_local:plains_night")) {
                    staleAmbientSourceEvents++;
                    throw new IllegalStateException("Stale ambient source replayed after battle: " + sound.getLocation());
                }
            }
            sampleChannels("source-start");
        } catch (Throwable error) {
            AUDIO_FAILURE.compareAndSet(null, error.toString());
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED || finished) return;
        Minecraft mc = Minecraft.getInstance();
        ticks++;
        worldTicks = mc.level != null && mc.player != null && mc.getOverlay() == null ? worldTicks + 1 : 0;
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Battle probe is hosted-only");
            if (packagedRuntime == null) verifyPackagedRuntime();
            require(ticks < 18000, "Battle probe timed out at phase " + phase);
            require(AUDIO_FAILURE.get() == null, "Audio observer failed: " + AUDIO_FAILURE.get());
            require(overlapSamples == 0 && duplicateChannels == 0 && staleActiveOwners == 0, "Actual OpenAL music channels overlapped or retained stale owners");
            require(actualBattleSourceEvents <= 1 && postBattleAmbientSourceEvents <= 1, "Battle or return channel started more than once");
            require(vanillaPlayingSamples == 0, "Vanilla music reached a playing channel");
            require(staleAmbientSourceEvents == 0 && staleAmbientPlayingSamples == 0,
                    "Previous ambient track replayed after the real battle started");
            for (SoundInstance attempted : VANILLA_INSTANCES)
                require(!mc.getSoundManager().isActive(attempted), "A vanilla negative-control sound became active");
            requestAudioSample();

            switch (phase) {
                case 0 -> {
                    // Existing title/default checks are retained, not re-exercised.
                    if (mc.screen instanceof TitleScreen && mc.getOverlay() == null
                            && ticks > 60 && ClientRuntime.startupReady()) {
                        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                                new ServerData("CRMP disposable wild encounter", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                        next(2);
                    }
                }
                case 2 -> {
                    if (worldTicks >= 20 && Boolean.TRUE.equals(ClientRuntime.diagnostics().get("remote"))) {
                        mark("battle-connected", null, Map.of("realDedicatedConnection", true));
                        next(3);
                    }
                }
                case 3 -> {
                    if (requested("setup-ready") && mc.screen == null && selectedPartySlot() >= 0
                            && playing("pewter") && ambientPlayingSamples >= 10 && number("mp3PlaybackPcmBytes") > 0) {
                        require(battle() == null, "Fixture already in battle before player input");
                        vanillaProbe("ambient-before-battle", true);
                        next(4);
                    }
                }
                case 4 -> {
                    if (ticks - phaseTick >= 20 && playing("pewter")) {
                        beforeBattlePcm = number("mp3PlaybackPcmBytes");
                        beforeBattleStarts = number("starts");
                        aimAtWildTarget();
                        if (!captureReady("battle-pre-ambient", "Daytime plains and actual wild target before the native R challenge; paired trace identifies the CC0 ambient slot",
                                Map.of("actualTrack", "pewter", "target", selectedTarget))) return;
                        // Normal registered key state is consumed by Cobblemon's own onTick/onRelease.
                        // No battle packet, battle API, or product state is created by this probe.
                        KeyMapping.set(SEND_KEY, true);
                        KeyMapping.click(SEND_KEY);
                        INPUTS.add(Map.of("type", "registered key press", "key", "R", "tick", ticks));
                        heldKey = true;
                        next(5);
                    }
                }
                case 5 -> {
                    if (ticks - phaseTick >= 2) {
                        KeyMapping.set(SEND_KEY, false);
                        heldKey = false;
                        INPUTS.add(Map.of("type", "registered key release", "key", "R", "tick", ticks));
                        next(6);
                    }
                }
                case 6 -> {
                    Object liveBattle = battle();
                    if (liveBattle != null && isBattleScreen() && rootTile("fight") != null && actualBattleSourceEvents > 0) {
                        actualBattleMusic = (SoundInstance) call(singleton(MUSIC), "getMusic");
                        if (!mc.getSoundManager().isActive(actualBattleMusic) || battlePlayingSamples < 20) return;
                        battleId = String.valueOf(call(liveBattle, "getBattleId"));
                        require(!battleId.isBlank(), "Actual battle has no ID");
                        require(Boolean.FALSE.equals(call(liveBattle, "getSpectating")), "Client is only spectating");
                        require(call(liveBattle, "getWildActor") != null, "Actual battle is not player versus wild");
                        require(!ClientRuntime.isVoicePlaying(), "Ambient voice did not yield to real battle music");
                        battleStartTick = ticks;
                        vanillaProbe("actual-battle", false);
                        next(7);
                    }
                }
                case 7 -> {
                    requireSameBattle();
                    if (ticks - phaseTick >= 40 && isBattleScreen() && rootTile("fight") != null) {
                        if (!captureReady("battle-active", "Native wild Cobblemon encounter with Fight/Capture/Run controls",
                                Map.of("entryPoint", "Registered R key press/release through normal client ticks",
                                        "realBattleMusic", true, "ambientYielded", true))) return;
                        next(8);
                    }
                }
                case 8 -> {
                    requireSameBattle();
                    if (requested("priority-ready") && nightBeach()) next(9);
                }
                case 9 -> {
                    requireSameBattle();
                    require(nightBeach(), "Priority fixture left nighttime beach while battle was active");
                    if (ticks - phaseTick >= 60 && isBattleScreen() && rootTile("fight") != null) {
                        require(!ClientRuntime.isVoicePlaying(), "Changed ambient context overrode real battle music");
                        if (!captureReady("battle-priority", "Live wild battle after the fixture changes to nighttime beach",
                                Map.of("expectedAfterBattle", "plains_night", "battlePriorityAcrossContextChange", true))) return;
                        clickRootTile("fight");
                        next(10);
                    }
                }
                case 10 -> {
                    requireSameBattle();
                    if (ticks - phaseTick >= 10 && moveTile("thunderbolt") != null) {
                        if (!captureReady("battle-move-ui", "Native move-selection screen before choosing Thunderbolt",
                                Map.of("entryPoint", "Visible Fight button", "selectedMove", "thunderbolt"))) return;
                        clickMove("thunderbolt");
                        next(11);
                    }
                }
                case 11 -> {
                    if (ticks - phaseTick >= 3) {
                        mark("battle-choice-clicked", null,
                                Map.of("entryPoint", "BattleGUI.mouseClicked at visible Thunderbolt tile center",
                                        "selectedMove", "thunderbolt", "battleStateAfterChoice", battleState()));
                        next(12);
                    }
                }
                case 12 -> {
                    if (battle() == null) {
                        battleEndTick = ticks;
                        afterBattlePcm = number("mp3PlaybackPcmBytes");
                        mark("battle-ended", null, Map.of("actualClientBattleCleared", true,
                                "battleMusicFading", Boolean.TRUE.equals(call(actualBattleMusic, "isFading")),
                                "scope", "Client lifecycle observation; paired server observer records the actual result"));
                        next(13);
                    }
                }
                case 13 -> {
                    require(battle() == null, "Unexpected new battle during ambient return");
                    if (playing("plains_night") && number("mp3PlaybackPcmBytes") > afterBattlePcm
                            && !mc.getSoundManager().isActive(actualBattleMusic) && audioRolePlaying("ambient")) stableTicks++;
                    else stableTicks = 0;
                    if (stableTicks >= 80 && ticks - firstPostBattleSourceTick >= 100 && mc.screen == null) {
                        require(nightBeach(), "Return fixture no longer contains actual nighttime beach");
                        require("crmp_local:plains_night".equals(firstPostBattleSound),
                                "The first returning ambient source was not the current nighttime selection");
                        if (!captureReady("battle-ambient-return", "Gameplay at nighttime beach after native wild victory and battle fade; paired trace checks the current CC0 ambient",
                                Map.of("actualTrack", "plains_night", "oldBattleMusicInactive", true,
                                        "ticksAfterBattleEnd", ticks - battleEndTick,
                                        "firstReturningSound", firstPostBattleSound,
                                        "noStaleAmbientSourceOrPlayingSamples", true,
                                        "sourceGapAfterBattlePlayingTicks", firstPostBattleSourceTick - lastBattlePlayingTick))) return;
                        vanillaProbe("ambient-after-battle", true);
                        next(14);
                    }
                }
                case 14 -> {
                    require(battle() == null && playing("plains_night") && !mc.getSoundManager().isActive(actualBattleMusic),
                            "Current ambient did not remain exclusive after native victory");
                    if (ticks - phaseTick >= 10) finish();
                }
                default -> throw new IllegalStateException("Unknown battle probe phase " + phase);
            }
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private static void requireSameBattle() throws Exception {
        Object value = battle();
        require(value != null && battleId.equals(String.valueOf(call(value, "getBattleId"))), "Actual battle ended or changed prematurely");
        require(!ClientRuntime.isVoicePlaying(), "Ambient playback overlapped the real battle");
        require(Minecraft.getInstance().getSoundManager().isActive(actualBattleMusic), "Real battle music stopped before the actual choice");
    }

    private static void vanillaProbe(String scenario, boolean requireCrmpCounter) {
        SoundInstance probe = SimpleSoundInstance.forMusic(SoundEvent.createVariableRangeEvent(ResourceLocation.parse("minecraft:music.game")));
        long before = number("suppressedVanilla");
        VANILLA_INSTANCES.add(probe);
        Minecraft.getInstance().getSoundManager().play(probe);
        Map<String, Object> event = SOUNDS.get(probe);
        long increment = number("suppressedVanilla") - before;
        require(!requireCrmpCounter || increment == 1 && event != null && Boolean.TRUE.equals(event.get("cancelled")),
                "CRMP did not cancel vanilla music outside battle: " + scenario);
        require(!Minecraft.getInstance().getSoundManager().isActive(probe), "Vanilla music started: " + scenario);
        VANILLA_TESTS.add(Map.of("scenario", scenario, "tick", ticks, "vanillaSound", "minecraft:music.game",
                "crmpSuppressionIncrement", increment, "neoForgeEventObserved", event != null,
                "inactiveImmediately", true, "scope", requireCrmpCounter ? "CRMP cancellation" :
                        "Combined stack: Cobblemon filters MUSIC at SoundManager HEAD before NeoForge while real battle music is active"));
    }

    private static void aimAtWildTarget() throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Entity target = null;
        double nearest = 144;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (!entity.getClass().getName().equals("com.cobblemon.mod.common.entity.pokemon.PokemonEntity")) continue;
            if (call(entity, "getOwnerUUID") != null || !entity.isAlive()) continue;
            double distance = mc.player.distanceToSqr(entity);
            if (distance < nearest) { target = entity; nearest = distance; }
        }
        require(target != null, "No nearby actual wild PokemonEntity to target through R input");
        var eye = mc.player.getEyePosition();
        var center = target.getBoundingBox().getCenter();
        var delta = center.subtract(eye);
        float yaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, Math.sqrt(delta.x * delta.x + delta.z * delta.z)));
        mc.player.setYRot(yaw); mc.player.setXRot(pitch);
        mc.player.yRotO = yaw; mc.player.xRotO = pitch;
        selectedTarget = Map.of("entityId", target.getId(), "entityType", target.getType().toString(),
                "distance", Math.sqrt(nearest), "cameraYaw", yaw, "cameraPitch", pitch,
                "input", "Aim at actual wild entity, then registered R press/release");
    }

    private static Object rootTile(String action) throws Exception {
        Object selection = selection();
        if (selection == null || !selection.getClass().getSimpleName().equals("BattleGeneralActionSelection")) return null;
        for (Object tile : (Iterable<?>) call(selection, "getTiles")) {
            String resource = String.valueOf(call(tile, "getResource"));
            if (resource.endsWith("battle_menu_" + action + ".png")) return tile;
        }
        return null;
    }

    private static void clickRootTile(String action) throws Exception {
        Object tile = rootTile(action);
        require(tile != null, "Actual battle action tile is missing: " + action);
        double x = ((Number) call(tile, "getX")).doubleValue() + 45;
        double y = ((Number) call(tile, "getY")).doubleValue() + 13;
        require(Minecraft.getInstance().screen.mouseClicked(x, y, 0), "Visible " + action + " tile rejected mouse input");
        Minecraft.getInstance().screen.mouseReleased(x, y, 0);
        INPUTS.add(Map.of("type", "native battle tile click/release", "value", action, "tick", ticks, "x", x, "y", y));
    }

    private static Object moveTile(String move) throws Exception {
        Object selection = selection();
        if (selection == null || !selection.getClass().getSimpleName().equals("BattleMoveSelection")) return null;
        for (Object tile : (Iterable<?>) call(selection, "getMoveTiles")) {
            if (move.equals(String.valueOf(call(call(tile, "getMove"), "getId")))) return tile;
        }
        return null;
    }

    private static void clickMove(String move) throws Exception {
        Object tile = moveTile(move);
        require(tile != null && Boolean.TRUE.equals(call(tile, "getSelectable")), "Actual move tile is absent or disabled: " + move);
        double x = ((Number) call(tile, "getX")).doubleValue() + 46;
        double y = ((Number) call(tile, "getY")).doubleValue() + 12;
        require(Minecraft.getInstance().screen.mouseClicked(x, y, 0), "Visible move tile rejected mouse input");
        Minecraft.getInstance().screen.mouseReleased(x, y, 0);
        INPUTS.add(Map.of("type", "native battle tile click/release", "value", move, "tick", ticks, "x", x, "y", y));
    }

    private static Object selection() throws Exception {
        return isBattleScreen() ? call(Minecraft.getInstance().screen, "getCurrentActionSelection") : null;
    }
    private static boolean isBattleScreen() { return Minecraft.getInstance().screen != null && Minecraft.getInstance().screen.getClass().getName().equals(BATTLE_GUI); }
    private static int selectedPartySlot() throws Exception { return ((Number) call(call(singleton(CLIENT), "getStorage"), "getSelectedSlot")).intValue(); }
    private static Object battle() throws Exception { return call(singleton(CLIENT), "getBattle"); }
    private static Object singleton(String className) throws Exception { return Class.forName(className).getField("INSTANCE").get(null); }
    private static Object call(Object value, String method) throws Exception { return value.getClass().getMethod(method).invoke(value); }
    private static Field field(Class<?> type, String name) throws Exception {
        Class<?> cursor = type;
        while (cursor != null) {
            try { Field field = cursor.getDeclaredField(name); field.setAccessible(true); return field; }
            catch (NoSuchFieldException ignored) { cursor = cursor.getSuperclass(); }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    private static boolean nightBeach() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return false;
        String biome = mc.level.getBiome(mc.player.blockPosition()).unwrapKey().map(key -> key.location().toString()).orElse("");
        long time = Math.floorMod(mc.level.getDayTime(), 24000);
        return biome.equals("minecraft:beach") && time >= 13000 && time < 23000;
    }

    private static Map<String, Object> battleState() throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        Object value = battle();
        result.put("active", value != null);
        if (value != null) {
            result.put("battleId", String.valueOf(call(value, "getBattleId")));
            result.put("spectating", call(value, "getSpectating"));
            result.put("mustChoose", call(value, "getMustChoose"));
            result.put("minimised", call(value, "getMinimised"));
            result.put("wildActorPresent", call(value, "getWildActor") != null);
        }
        return result;
    }

    private static boolean relevant(SoundInstance sound) { return sound != null && (sound.getSource() == SoundSource.MUSIC || sound.getLocation().getPath().startsWith("battle.")); }
    private static String role(SoundInstance sound) {
        if (sound.getClass().getName().equals(BATTLE_SOUND)) return "battle";
        if (sound.getLocation().toString().equals("crmp:menu")) return "menu";
        if (sound.getLocation().getNamespace().equals("crmp_local") || sound.getLocation().getNamespace().equals("crmp")) return "ambient";
        if (sound.getLocation().getNamespace().equals("minecraft")) return "vanilla";
        return "external";
    }
    private static Map<String, Object> soundDescription(SoundInstance sound) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sound", sound.getLocation().toString()); result.put("class", sound.getClass().getName());
        result.put("category", sound.getSource().getName()); result.put("role", role(sound));
        return result;
    }

    private static void requestAudioSample() {
        Executor executor = soundExecutor;
        if (audioStopped || executor == null || !SAMPLE_QUEUED.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try { sampleChannels("client-tick"); }
            catch (Throwable error) { AUDIO_FAILURE.compareAndSet(null, error.toString()); }
            finally { SAMPLE_QUEUED.set(false); }
        });
    }

    private static void sampleChannels(String cause) throws Exception {
        if (audioStopped) return;
        int atTick = ticks, atPhase = phase, battles = actualBattleSourceEvents;
        List<Map<String, Object>> playing = new ArrayList<>(), paused = new ArrayList<>();
        List<Map<String, Object>> silent = new ArrayList<>(), observed = new ArrayList<>();
        synchronized (CHANNELS) {
            for (Map.Entry<Integer, ChannelOwner> entry : CHANNELS.entrySet()) {
                int source = entry.getKey(); ChannelOwner owner = entry.getValue();
                boolean exists = AL10.alIsSource(source);
                int state = exists ? AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE) : -1;
                float gain = exists ? AL10.alGetSourcef(source, AL10.AL_GAIN) : 0;
                Map<String, Object> item = soundDescription(owner.sound());
                item.put("gain", gain); item.put("sourceEventTick", owner.observedTick());
                item.put("source", source); item.put("ownerSerial", owner.serial());
                item.put("state", state == AL10.AL_PLAYING ? "playing" : state == AL10.AL_PAUSED ? "paused"
                        : state == AL10.AL_STOPPED ? "stopped" : exists ? "initial" : "deleted");
                observed.add(item);
                if (state == AL10.AL_PLAYING) { if (gain > .000001f) playing.add(item); else silent.add(item); }
                else if (state == AL10.AL_PAUSED) paused.add(item);
            }
        }
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("tick", atTick); sample.put("phase", atPhase); sample.put("cause", cause);
        sample.put("battleSourceEventsObserved", battles); sample.put("crmpSourceObserved", crmpSourceObserved);
        sample.put("playing", playing); sample.put("paused", paused); sample.put("zeroGainPlaying", silent);
        sample.put("observedOwners", observed); sample.put("thread", Thread.currentThread().getName());
        if (playing.size() > 1) overlapSamples++;
        if (playing.size() + silent.size() > 1) duplicateChannels++;
        for (var item : observed) {
            if (!item.get("state").equals("playing") && !item.get("state").equals("paused")) continue;
            String role = String.valueOf(item.get("role"));
            if (crmpSourceObserved && role.equals("vanilla")) vanillaPlayingSamples++;
            if (battles > 0 && role.equals("ambient") && !item.get("sound").equals("crmp_local:plains_night")
                    || battles > 0 && role.equals("menu")
                    || firstPostBattleSourceTick >= 0 && role.equals("battle")) staleActiveOwners++;
        }
        for (var item : playing) {
            switch (String.valueOf(item.get("role"))) {
                case "menu" -> menuPlayingSamples++;
                case "ambient" -> {
                    ambientPlayingSamples++;
                    if (battles > 0) {
                        if (item.get("sound").equals("crmp_local:plains_night")) postBattlePlayingSamples++;
                        else staleAmbientPlayingSamples++;
                    }
                }
                case "battle" -> { battlePlayingSamples++; lastBattlePlayingTick = atTick; }
                case "vanilla" -> { if (!crmpSourceObserved) preOwnershipVanillaPlayingSamples++; }
            }
        }
        latestAudioSample = sample;
        if (SAMPLE_COUNT.incrementAndGet() <= 20000) AUDIO_SAMPLES.add(sample);
        else AUDIO_FAILURE.compareAndSet(null, "Bounded audio observation capacity exceeded");
    }

    private static boolean audioRolePlaying(String role) {
        Object sounds = latestAudioSample.get("playing");
        if (!(sounds instanceof List<?> list)) return false;
        return list.stream().anyMatch(value -> value instanceof Map<?, ?> map && role.equals(map.get("role")));
    }

    private static Map<String, Object> audioSummary() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("actualBattleSourceEvents", actualBattleSourceEvents);
        result.put("duplicateChannels", duplicateChannels); result.put("staleActiveOwners", staleActiveOwners);
        result.put("postBattlePlayingSamples", postBattlePlayingSamples);
        result.put("battleStartTick", battleStartTick); result.put("battleEndTick", battleEndTick);
        result.put("channelSamples", SAMPLE_COUNT.get()); result.put("overlapSamples", overlapSamples);
        result.put("vanillaPlayingSamples", vanillaPlayingSamples);
        result.put("preOwnershipVanillaPlayingSamples", preOwnershipVanillaPlayingSamples);
        result.put("crmpSourceObserved", crmpSourceObserved);
        result.put("menuPlayingSamples", menuPlayingSamples); result.put("ambientPlayingSamples", ambientPlayingSamples);
        result.put("battlePlayingSamples", battlePlayingSamples);
        result.put("staleAmbientSourceEvents", staleAmbientSourceEvents);
        result.put("staleAmbientPlayingSamples", staleAmbientPlayingSamples);
        result.put("postBattleAmbientSourceEvents", postBattleAmbientSourceEvents);
        result.put("firstPostBattleSound", firstPostBattleSound);
        result.put("firstPostBattleSourceTick", firstPostBattleSourceTick);
        result.put("lastBattlePlayingTick", lastBattlePlayingTick);
        result.put("latestChannelSample", latestAudioSample); result.put("vanillaNegativeControls", VANILLA_TESTS);
        result.put("observer", "NeoForge source-start events plus AL_SOURCE_STATE/AL_GAIN sampled on Minecraft audio executor");
        result.put("scope", "Engine/channel evidence with OpenAL null driver; no microphone or human listening test");
        result.put("error", AUDIO_FAILURE.get() == null ? "" : AUDIO_FAILURE.get());
        return result;
    }

    private static void verifyPackagedRuntime() throws Exception {
        require(EXPECTED_JAR != null && EXPECTED_JAR.matches("[0-9a-f]{64}")
                && PRODUCT_COMMIT != null && PRODUCT_COMMIT.matches("[0-9a-f]{40}"), "Missing audited packaged-JAR identity");
        require(Runtime.version().feature() == 21, "Wrong Java baseline");
        require(version("minecraft").equals("1.21.1") && version("neoforge").equals("21.1.249"), "Wrong Minecraft/NeoForge baseline");
        String cobblemon = version("cobblemon");
        require(cobblemon.equals("1.8.4") || cobblemon.equals("1.8.4+1.21.1"), "Wrong Cobblemon version: " + cobblemon);
        require(version("kotlinforforge").equals("5.13.0"), "Wrong Kotlin for Forge version");
        Path jar = ModList.get().getModFileById("crmp").getFile().getFilePath().toAbsolutePath().normalize();
        require(Files.isRegularFile(jar) && jar.getFileName().toString().endsWith(".jar"), "CRMP loaded development classes instead of the packaged JAR");
        String hash = digest(jar);
        require(EXPECTED_JAR.equals(hash) && Files.size(jar) == Long.parseLong(System.getenv("CRMP_BATTLE_JAR_BYTES")),
                "Loaded CRMP is not the exact audited candidate");
        try (var archive = new JarInputStream(Files.newInputStream(jar))) {
            require(archive.getManifest() != null && PRODUCT_COMMIT.equals(archive.getManifest().getMainAttributes().getValue("Build-Commit")),
                    "Packaged product source commit differs");
        }
        Class<?> decoder = Class.forName("javazoom.jl.decoder.Decoder", false, ClientRuntime.class.getClassLoader());
        packagedRuntime = new LinkedHashMap<>();
        packagedRuntime.put("jarFile", jar.getFileName().toString()); packagedRuntime.put("jarSha256", hash);
        packagedRuntime.put("jarBytes", Files.size(jar)); packagedRuntime.put("productCommit", PRODUCT_COMMIT);
        packagedRuntime.put("harnessCommit", System.getenv("GITHUB_SHA"));
        packagedRuntime.put("clientRuntimeClass", String.valueOf(ClientRuntime.class.getResource("ClientRuntime.class")));
        packagedRuntime.put("decoderClass", String.valueOf(decoder.getResource("Decoder.class")));
        packagedRuntime.put("sourceClassesOnRuntimeClasspath", false); packagedRuntime.put("externalJLayerOnRuntimeClasspath", false);
        packagedRuntime.put("minecraft", version("minecraft")); packagedRuntime.put("neoForge", version("neoforge"));
        packagedRuntime.put("java", Runtime.version().toString()); packagedRuntime.put("cobblemon", cobblemon);
        packagedRuntime.put("kotlinForForge", version("kotlinforforge"));
    }

    private static String version(String id) {
        return ModList.get().getMods().stream().filter(info -> info.getModId().equals(id)).findFirst().orElseThrow().getVersion().toString();
    }
    private static String digest(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = new byte[65536]; int count;
            while ((count = input.read(bytes)) >= 0) if (count != 0) digest.update(bytes, 0, count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    private static boolean playing(String alias) { return ClientRuntime.isVoicePlaying() && ClientRuntime.currentSoundId().equals("crmp_local:" + alias); }
    private static String text(String key) { return String.valueOf(ClientRuntime.diagnostics().getOrDefault(key, "")); }
    private static long number(String key) { Object value = ClientRuntime.diagnostics().get(key); return value instanceof Number n ? n.longValue() : 0; }
    private static boolean requested(String name) { return Files.exists(OUT.resolve(name)); }
    private static void next(int next) { phase = next; phaseTick = ticks; stableTicks = 0; }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }

    private static void mark(String name, String scenario, Map<String, Object> extra) throws Exception {
        Files.createDirectories(OUT);
        Map<String, Object> result = new LinkedHashMap<>(ClientRuntime.diagnostics());
        result.putAll(extra); result.put("phase", phase); result.put("ticks", ticks);
        result.put("elapsedSeconds", (System.nanoTime() - START) / 1e9);
        result.put("sourceCommit", PRODUCT_COMMIT); result.put("harnessCommit", System.getenv("GITHUB_SHA"));
        result.put("runId", System.getenv("GITHUB_RUN_ID")); result.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        result.put("packagedRuntime", packagedRuntime); result.put("battleId", battleId);
        result.put("battleState", battleState()); result.put("audioObservation", audioSummary());
        Minecraft mc = Minecraft.getInstance();
        result.put("screen", screenName()); result.put("inputs", List.copyOf(INPUTS));
        result.put("hasWorld", mc.level != null); result.put("hasConnection", mc.getConnection() != null);
        result.put("dimension", mc.level == null ? "" : mc.level.dimension().location().toString());
        result.put("biome", mc.level == null || mc.player == null ? "" : mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString());
        result.put("dayTime", mc.level == null ? -1 : mc.level.getDayTime());
        result.put("fixtureAudio", "Original hosted CC0 short MP3/Ogg tones; no Anya recordings");
        result.put("runtimeSource", "Exact audited production and Cobblemon JARs with a separate observer/input probe");
        result.put("privateRecordingsUsed", false);
        if (scenario != null) result.put("screenshot", capture(name, scenario));
        Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(result) + "\n");
        System.out.println("CRMP_BATTLE " + name + " phase=" + phase + " battle=" + battleId + " sound=" + ClientRuntime.currentSoundId());
    }

    private static String screenName() { var screen = Minecraft.getInstance().screen; return screen == null ? "in_world" : screen.getClass().getName(); }
    private static boolean captureReady(String name, String scenario, Map<String, Object> extra) {
        if (completedCapture.equals(name)) return true;
        if (pendingCapture == null) pendingCapture = new Capture(name, scenario, extra, phase, screenName(), frames);
        return false;
    }
    @SubscribeEvent public static void rendered(RenderFrameEvent.Post event) {
        if (!ENABLED || finished) return;
        frames++;
        Capture capture = pendingCapture;
        if (capture == null || frames - capture.frame() < 3) return;
        if (Minecraft.getInstance().getOverlay() != null || phase != capture.phase() || !screenName().equals(capture.screen())) return;
        try { mark(capture.name(), capture.scenario(), capture.extra()); completedCapture = capture.name(); pendingCapture = null; }
        catch (Throwable error) { fail(error); }
    }

    private static Map<String, Object> capture(String name, String scenario) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Path directory = OUT.resolve("screenshots"); Files.createDirectories(directory);
        Path png = directory.resolve(name + ".png");
        Map<String, Object> result = new LinkedHashMap<>();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(png); result.put("width", image.getWidth()); result.put("height", image.getHeight());
        }
        result.put("path", "build/ci/wild-beta5/client/screenshots/" + png.getFileName()); result.put("sha256", digest(png));
        result.put("scenario", scenario); result.put("capturedAtUtc", Instant.now().toString());
        result.put("screen", screenName());
        result.put("completedRenderFramesWaited", pendingCapture == null ? 0 : frames - pendingCapture.frame());
        result.put("capturePhase", phase); result.put("guiWidth", mc.getWindow().getGuiScaledWidth()); result.put("guiHeight", mc.getWindow().getGuiScaledHeight());
        result.put("source", "Unmodified Minecraft framebuffer from this actual hosted run");
        result.put("scope", "Visual context/UI; audio and lifecycle assertions require paired engine/channel and server evidence");
        return result;
    }

    private static void freezeAudio() throws Exception {
        if (soundExecutor == null || audioStopped) return;
        var barrier = new CompletableFuture<Void>();
        soundExecutor.execute(() -> {
            try { sampleChannels("final"); audioStopped = true; barrier.complete(null); }
            catch (Throwable error) { audioStopped = true; barrier.completeExceptionally(error); }
        });
        barrier.get(5, TimeUnit.SECONDS);
    }
    private static void finish() throws Exception {
        freezeAudio();
        require(AUDIO_FAILURE.get() == null && actualBattleSourceEvents == 1 && battlePlayingSamples >= 100,
                "Expected exactly one actual native battle channel");
        require(ambientPlayingSamples > 0 && overlapSamples == 0 && vanillaPlayingSamples == 0
                && duplicateChannels == 0 && staleActiveOwners == 0, "Actual audio exclusivity failed");
        require(VANILLA_TESTS.size() == 3, "Missing ambient/battle/return vanilla controls");
        require(postBattleAmbientSourceEvents == 1 && postBattlePlayingSamples >= 80
                && ticks - firstPostBattleSourceTick >= 100 && ticks - firstPostBattleSourceTick < 150
                && "crmp_local:plains_night".equals(firstPostBattleSound)
                && staleAmbientSourceEvents == 0 && staleAmbientPlayingSamples == 0,
                "Expected exactly one current ambient return before the eight-second fixture naturally ends");
        writeSoundEvidence(true);
        mark("battle-finished", null, Map.of("success", true, "actualPlayerBattleCompleted", true,
                "battleDurationObservedTicks", battleEndTick - battleStartTick,
                "priorPewterPcmBytes", beforeBattlePcm, "priorStarts", beforeBattleStarts,
                "limitations", List.of("Approved original CC0 synthetic audio only; no private recordings or soundtrack parity claim",
                        "OpenAL null output channel telemetry, not human listening or physical audio proof",
                        "One native wild victory on exact beta.5; earlier trainer/wild-flee/PvP scopes remain on their original candidates",
                        "No default, config switch, portal or disconnect/rejoin matrix rerun")));
        finished = true; Minecraft.getInstance().stop();
    }
    private static void writeSoundEvidence(boolean success) throws Exception {
        freezeAudio(); Files.createDirectories(OUT);
        Map<String, Object> evidence = new LinkedHashMap<>(audioSummary());
        evidence.put("success", success); evidence.put("events", List.copyOf(SOUND_EVENTS)); evidence.put("samples", List.copyOf(AUDIO_SAMPLES));
        evidence.put("sourceCommit", PRODUCT_COMMIT); evidence.put("harnessCommit", System.getenv("GITHUB_SHA"));
        evidence.put("runId", System.getenv("GITHUB_RUN_ID")); evidence.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        evidence.put("packagedRuntime", packagedRuntime); evidence.put("screenshot", null);
        Files.writeString(OUT.resolve("sound-observations.json"), new GsonBuilder().setPrettyPrinting().create().toJson(evidence) + "\n");
    }

    private static void fail(Throwable error) {
        if (heldKey) { KeyMapping.set(SEND_KEY, false); heldKey = false; }
        try {
            writeSoundEvidence(false);
            mark("failure", "Actual client state when the hosted battle check failed", Map.of("success", false, "error", error.toString()));
        } catch (Throwable recordingFailure) {
            try { Files.createDirectories(OUT); Files.writeString(OUT.resolve("failure.json"),
                    new GsonBuilder().setPrettyPrinting().create().toJson(Map.of("success", false, "phase", phase,
                            "error", error.toString(), "evidenceError", recordingFailure.toString()))); }
            catch (Exception ignored) { }
        }
        error.printStackTrace(); finished = true; Minecraft.getInstance().stop();
    }
}
