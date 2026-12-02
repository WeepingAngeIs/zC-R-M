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
public final class BattleCaseSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.battleCases");
    private static final String CASE = System.getenv().getOrDefault("CRMP_CASE", "disabled");
    private static final String ROLE = System.getenv().getOrDefault("CRMP_CASE_ROLE", "primary");
    private static final boolean PEER = ROLE.equals("peer");
    private static final boolean PVP = CASE.equals("pvp-forfeit");
    private static final boolean WILD = CASE.equals("wild-flee");
    private static final boolean TRAINER = CASE.equals("trainer-forfeit");
    private static final InputConstants.Key USE_KEY = InputConstants.Type.MOUSE.getOrCreate(GLFW.GLFW_MOUSE_BUTTON_RIGHT);
    private static boolean heldUse;
    private static long renderedFrames;
    private static CaptureRequest pendingCapture;
    private static String completedCapture = "";
    private record CaptureRequest(String name, String scenario, Map<String, Object> extra, int phase, String screen, long frame) { }
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_CASE_OUTPUT", "../../build/ci/battle-cases/disabled")).toAbsolutePath().normalize();
    private static final String PREFIX = "build/ci/battle-cases/" + CASE + "/" + ROLE + "/";
    private static net.minecraft.world.phys.Vec3 walkFrom;
    private static boolean walking;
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

    private record ChannelOwner(SoundInstance sound, String role, int observedTick) { }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onSound(PlaySoundEvent event) {
        if (!ENABLED || !relevant(event.getOriginalSound())) return;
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
        if (!ENABLED) return;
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
            CHANNELS.put(source, new ChannelOwner(sound, role(sound), ticks));
            if (role(sound).equals("menu") || role(sound).equals("ambient")) crmpSourceObserved = true;
            Map<String, Object> record = soundDescription(sound);
            record.put("kind", event.getClass().getSimpleName());
            record.put("tick", ticks); record.put("phase", phase);
            record.put("battleSourceEventsObserved", actualBattleSourceEvents);
            record.put("crmpSourceObserved", crmpSourceObserved);
            record.put("resolvedSound", sound.getSound().getLocation().toString());
            SOUND_EVENTS.add(record);
            if (role(sound).equals("battle")) {
                actualBattleSourceEvents++;
                if (!sound.getSound().getLocation().getNamespace().equals("crmp_ci"))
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
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted-only battle cases");
            require(WILD || PVP || TRAINER, "Unsupported native case: " + CASE);
            require(!PEER || PVP, "Peer only belongs to the real PvP case");
            if (packagedRuntime == null) verifyPackagedRuntime();
            require(ticks < 12000, "Case timed out at phase " + phase);
            require(AUDIO_FAILURE.get() == null, "Audio observer failed: " + AUDIO_FAILURE.get());
            require(overlapSamples == 0 && vanillaPlayingSamples == 0, "Music overlap or vanilla playback while CRMP owns music");
            require(staleAmbientSourceEvents == 0 && staleAmbientPlayingSamples == 0, "Stale ambient music after battle");
            for (SoundInstance attempted : VANILLA_INSTANCES)
                require(!mc.getSoundManager().isActive(attempted), "Vanilla negative control became active");
            requestAudioSample();
            switch (phase) {
                case 0 -> {
                    // Startup is a prerequisite; the completed menu/cold-start suite is not rerun.
                    if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && ticks > 60
                            && ClientRuntime.startupReady() && ClientRuntime.isVoicePlaying()) {
                        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                            new ServerData("CRMP disposable battle case", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                        next(1);
                    }
                }
                case 1 -> {
                    if (worldTicks >= 20 && Boolean.TRUE.equals(ClientRuntime.diagnostics().get("remote"))) {
                        mark("connected", null, Map.of("realDedicatedConnection", true)); next(2);
                    }
                }
                case 2 -> {
                    if (requested("setup-ready") && mc.screen == null && selectedPartySlot() >= 0 && playing("pewter")
                            && ambientPlayingSamples >= 10 && number("mp3PlaybackPcmBytes") > 0
                            && (!PEER || challengeReceived())) {
                        require(battle() == null, "Battle started without the ordinary client entry point");
                        beforeBattlePcm = number("mp3PlaybackPcmBytes"); beforeBattleStarts = number("starts");
                        aimAtTarget();
                        if (!captureReady("pre-ambient", "Daytime ambient before the " + CASE + " entry point (" + ROLE + ")",
                            Map.of("actualTrack", "pewter", "target", selectedTarget))) return;
                        next(3);
                    }
                }
                case 3 -> {
                    if (ticks - phaseTick >= 3) {
                        if (TRAINER) {
                            require(mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit
                                    && hit.getEntity().getClass().getName().equals("com.cobblemon.mod.common.entity.npc.NPCEntity"),
                                    "The actual crosshair target is not the disposable trainer NPC");
                            KeyMapping.set(USE_KEY, true); KeyMapping.click(USE_KEY); heldUse = true;
                            mark("trainer-input", null, Map.of("input", "Registered right mouse press/release", "nativeNpcTarget", true));
                        } else {
                            KeyMapping.set(SEND_KEY, true); KeyMapping.click(SEND_KEY); heldKey = true;
                        }
                        next(4);
                    }
                }
                case 4 -> {
                    if (ticks - phaseTick >= 2) {
                        releaseInputs(); next(PVP ? 5 : 7);
                    }
                }
                case 5 -> {
                    if (isScreen("InteractWheelGUI") && ticks - phaseTick >= 5) {
                        mark("interaction-wheel", "Actual player interaction wheel opened by R (" + ROLE + ")", Map.of("nativeEntryPoint", true));
                        clickWheelBattle(); next(6);
                    }
                }
                case 6 -> {
                    if (isScreen("BattleConfigureGUI") && ticks - phaseTick >= 5) {
                        requireSingleBattleOption();
                        mark(PEER ? "accept-challenge" : "send-challenge", "Actual PvP " + (PEER ? "accept" : "challenge") + " screen",
                            Map.of("realRequestReceived", !PEER || challengeReceived(), "format", "single"));
                        clickChallengeButton(); next(7);
                    }
                }
                case 7 -> {
                    Object live = battle();
                    if (live != null && isBattleScreen() && rootTile("fight") != null && actualBattleSourceEvents > 0) {
                        actualBattleMusic = (SoundInstance) call(singleton(MUSIC), "getMusic");
                        if (!mc.getSoundManager().isActive(actualBattleMusic) || battlePlayingSamples < 20) return;
                        battleId = String.valueOf(call(live, "getBattleId"));
                        require(!battleId.isBlank() && Boolean.FALSE.equals(call(live, "getSpectating")), "Not an actual participating player");
                        require((call(live, "getWildActor") != null) == WILD, "Unexpected wild/trainer/player battle type");
                        String expected = WILD ? "cobblemon:battle.pvw.default" : TRAINER ? "cobblemon:battle.pvn.default" : "cobblemon:battle.pvp.default";
                        require(actualBattleMusic.getLocation().toString().equals(expected), "Wrong native battle soundtrack: " + actualBattleMusic.getLocation());
                        require(!ClientRuntime.isVoicePlaying(), "Ambient did not yield to actual battle music");
                        battleStartTick = ticks; vanillaProbe("actual-" + CASE, false); next(8);
                    }
                }
                case 8 -> {
                    requireSameBattle();
                    if (ticks - phaseTick >= 30 && isBattleScreen() && rootTile("fight") != null) {
                        require(rootTile(WILD ? "run" : "forfeit") != null, "Native exit action is absent");
                        if (!WILD) require(rootTile("run") == null, "Trainer/PvP unexpectedly exposes wild Run");
                        if (!captureReady("active", "Actual " + CASE + " battle and its native exit controls (" + ROLE + ")",
                            Map.of("nativeExit", WILD ? "Run then walk out of range" : "Forfeit with confirmation", "ambientYielded", true))) return;
                        next(9);
                    }
                }
                case 9 -> {
                    requireSameBattle();
                    if (requested("priority-ready") && nightBeach()) next(10);
                }
                case 10 -> {
                    requireSameBattle(); require(nightBeach(), "Changed nighttime beach context was lost");
                    if (ticks - phaseTick >= 60 && isBattleScreen() && rootTile("fight") != null) {
                        require(!ClientRuntime.isVoicePlaying(), "New ambient context overrode battle");
                        if (!captureReady("priority", "Nighttime beach stays subordinate to actual " + CASE + " music (" + ROLE + ")",
                            Map.of("expectedAfterBattle", "plains_night", "battlePriorityAcrossContextChange", true))) return;
                        next(11);
                    }
                }
                case 11 -> {
                    requireSameBattle();
                    if (PEER) { next(14); return; }
                    if (PVP && !Files.exists(OUT.getParent().resolve("peer/priority.json"))) return;
                    if (WILD) {
                        mark("run-control", "Actual wild Run control before the player walks away", Map.of("teleportOrAdminStop", false));
                        clickRootTile("run"); next(12);
                    } else {
                        clickRootTile("forfeit"); next(12);
                    }
                }
                case 12 -> {
                    requireSameBattle();
                    if (WILD) {
                        if (mc.screen == null && ticks - phaseTick >= 5) {
                            walkFrom = mc.player.position();
                            mc.player.setYRot(180); mc.player.yRotO = 180; mc.player.setXRot(0); mc.player.xRotO = 0;
                            mc.options.keyUp.setDown(true); mc.options.keySprint.setDown(true); walking = true;
                            next(13);
                        }
                    } else if (selection() != null && selection().getClass().getSimpleName().equals("ForfeitConfirmationSelection")
                            && ticks - phaseTick >= 8) {
                        if (!captureReady("forfeit-confirmation", "Actual native Forfeit confirmation in " + CASE, Map.of("runSupported", false))) return;
                        clickWidget(call(selection(), "getAcceptButton")); next(14);
                    }
                }
                case 13 -> {
                    if (walking && mc.player != null) {
                        require(mc.player.getZ() > -64, "Flee fixture exceeded its bounded walking path");
                        if (ticks - phaseTick == 35) mark("walking-away", "Actual forward/sprint input while fleeing the wild battle",
                            Map.of("distanceWalked", mc.player.position().distanceTo(walkFrom), "teleportOrAdminStop", false));
                        if (battle() == null) {
                            double distance = mc.player.position().distanceTo(walkFrom);
                            releaseInputs();
                            require(distance > 24, "Wild flee did not use the actual movement path");
                            mark("fled-distance", null, Map.of("distanceWalked", distance, "input", "Registered forward and sprint keys", "teleportOrAdminStop", false));
                            next(14);
                        }
                    }
                }
                case 14 -> {
                    if (battle() == null) {
                        battleEndTick = ticks; afterBattlePcm = number("mp3PlaybackPcmBytes");
                        mark("ended", null, Map.of("actualClientBattleCleared", true, "nativeExit", WILD ? "FLED" : "FORFEIT")); next(15);
                    }
                }
                case 15 -> {
                    require(battle() == null, "New battle during ambient return");
                    if (playing("plains_night") && number("mp3PlaybackPcmBytes") > afterBattlePcm
                            && !mc.getSoundManager().isActive(actualBattleMusic) && audioRolePlaying("ambient")) stableTicks++;
                    else stableTicks = 0;
                    if (stableTicks >= 25) {
                        require(nightBeach() && "crmp_local:plains_night".equals(firstPostBattleSound), "Wrong first ambient return");
                        if (!TRAINER || VANILLA_TESTS.size() == 1) vanillaProbe("after-" + CASE, true);
                        if (!captureReady("ambient-return", "Current nighttime ambient after native " + CASE + " exit (" + ROLE + ")",
                            Map.of("actualTrack", "plains_night", "oldBattleMusicInactive", true,
                                "firstReturningSound", firstPostBattleSound, "sourceGapAfterBattlePlayingTicks", firstPostBattleSourceTick - lastBattlePlayingTick))) return;
                        next(16);
                    }
                }
                case 16 -> { if (ticks - phaseTick >= 20) finish(); }
                default -> throw new IllegalStateException("Unknown case phase " + phase);
            }
        } catch (Throwable failure) { fail(failure); }
    }

    // New trainer captures wait for completed frames and retain the current
    // phase/input until capture finishes. Historical wild/PvP evidence is not
    // rerun or replaced to repair its two early framebuffer limitations.
    private static boolean captureReady(String name, String scenario, Map<String, Object> extra) throws Exception {
        if (!TRAINER) { mark(name, scenario, extra); return true; }
        if (completedCapture.equals(name)) return true;
        if (pendingCapture == null) pendingCapture = new CaptureRequest(name, scenario, Map.copyOf(extra), phase, screenName(), renderedFrames);
        require(pendingCapture.name().equals(name), "Conflicting pending trainer capture");
        return false;
    }

    private static String screenName() {
        var screen = Minecraft.getInstance().screen;
        return screen == null ? "in_world" : screen.getClass().getName();
    }

    @SubscribeEvent
    public static void rendered(RenderFrameEvent.Post event) {
        if (!ENABLED || !TRAINER || finished) return;
        renderedFrames++;
        CaptureRequest request = pendingCapture;
        if (request == null || renderedFrames - request.frame() < 3) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.getOverlay() != null || phase != request.phase() || !screenName().equals(request.screen())) return;
        try {
            mark(request.name(), request.scenario(), request.extra());
            completedCapture = request.name(); pendingCapture = null;
        } catch (Throwable error) { fail(error); }
    }

    private static void requireSameBattle() throws Exception {
        Object current = battle();
        require(current != null && battleId.equals(String.valueOf(call(current, "getBattleId"))),
                "Native battle ended or changed before the ordinary exit action");
        require(!ClientRuntime.isVoicePlaying(), "Ambient resumed during the actual battle");
        require(Minecraft.getInstance().getSoundManager().isActive(actualBattleMusic),
                "Native battle music became inactive before the ordinary exit action");
    }

    private static void releaseInputs() {
        if (heldKey) { KeyMapping.set(SEND_KEY, false); heldKey = false; }
        if (heldUse) { KeyMapping.set(USE_KEY, false); heldUse = false; }
        if (walking) {
            Minecraft.getInstance().options.keyUp.setDown(false);
            Minecraft.getInstance().options.keySprint.setDown(false); walking = false;
        }
    }

    private static boolean isScreen(String name) {
        return Minecraft.getInstance().screen != null && Minecraft.getInstance().screen.getClass().getSimpleName().equals(name);
    }

    private static boolean challengeReceived() throws Exception {
        Object requests = call(singleton(CLIENT), "getRequests");
        return !((Map<?, ?>) call(requests, "getBattleChallenges")).isEmpty();
    }

    private static void clickWheelBattle() throws Exception {
        for (var child : Minecraft.getInstance().screen.children()) {
            if (!child.getClass().getSimpleName().equals("InteractWheelButton")) continue;
            Object icon = field(child.getClass(), "iconResource").get(child);
            if (icon != null && icon.toString().endsWith("interact_wheel_icon_battle.png")) {
                require(field(child.getClass(), "isEnabled").getBoolean(child), "Battle wheel action is disabled");
                clickWidget(child); return;
            }
        }
        throw new IllegalStateException("Actual player battle wheel action was not found");
    }

    private static void requireSingleBattleOption() throws Exception {
        Object screen = Minecraft.getInstance().screen;
        var options = (List<?>) field(screen.getClass(), "options").get(null);
        int page = field(screen.getClass(), "currentPage").getInt(screen);
        require("SINGLE_BATTLE".equals(String.valueOf(options.get(page))), "PvP fixture requires the actual singles option");
    }

    private static void clickChallengeButton() throws Exception {
        for (var child : Minecraft.getInstance().screen.children()) {
            if (!PEER && child.getClass().getSimpleName().equals("BattleRequestButton")
                    || PEER && child.getClass().getSimpleName().equals("BattleResponseButton")
                    && field(child.getClass(), "accept").getBoolean(child)) {
                clickWidget(child); return;
            }
        }
        throw new IllegalStateException("Native challenge/accept widget is missing");
    }

    private static void clickWidget(Object value) throws Exception {
        var widget = (net.minecraft.client.gui.components.AbstractWidget) value;
        require(widget.active && widget.visible, "Native widget is inactive or hidden");
        double x = widget.getX() + widget.getWidth() / 2.0;
        double y = widget.getY() + widget.getHeight() / 2.0;
        require(Minecraft.getInstance().screen.mouseClicked(x, y, 0), "Native widget rejected its actual center click");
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

    private static void aimAtTarget() throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Entity target = null;
        double nearest = 144;
        for (Entity entity : mc.level.entitiesForRendering()) {
            if (PVP) {
                if (!(entity instanceof net.minecraft.world.entity.player.Player player)
                        || !player.getGameProfile().getName().equals(PEER ? "CRMPBattle" : "CRMPOpponent")) continue;
            } else if (TRAINER) {
                if (!entity.getClass().getName().equals("com.cobblemon.mod.common.entity.npc.NPCEntity")) continue;
            } else {
                if (!entity.getClass().getName().equals("com.cobblemon.mod.common.entity.pokemon.PokemonEntity")
                        || call(entity, "getOwnerUUID") != null) continue;
            }
            if (!entity.isAlive()) continue;
            double distance = mc.player.distanceToSqr(entity);
            if (distance < nearest) { target = entity; nearest = distance; }
        }
        require(target != null, "No actual case target is available");
        var eye = mc.player.getEyePosition();
        var center = target.getBoundingBox().getCenter();
        var delta = center.subtract(eye);
        float yaw = (float) (Math.toDegrees(Math.atan2(delta.z, delta.x)) - 90.0);
        float pitch = (float) -Math.toDegrees(Math.atan2(delta.y, Math.sqrt(delta.x * delta.x + delta.z * delta.z)));
        mc.player.setYRot(yaw); mc.player.setXRot(pitch);
        mc.player.yRotO = yaw; mc.player.xRotO = pitch;
        selectedTarget = Map.of("entityId", target.getId(), "entityType", target.getType().toString(),
                "distance", Math.sqrt(nearest), "cameraYaw", yaw, "cameraPitch", pitch,
                "input", TRAINER ? "Aim then registered right mouse press/release" : "Aim then registered R press/release");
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
        if (executor == null || !SAMPLE_QUEUED.compareAndSet(false, true)) return;
        executor.execute(() -> {
            try { sampleChannels("client-tick"); }
            catch (Throwable error) { AUDIO_FAILURE.compareAndSet(null, error.toString()); }
            finally { SAMPLE_QUEUED.set(false); }
        });
    }

    private static void sampleChannels(String cause) throws Exception {
        List<Map<String, Object>> playing = new ArrayList<>();
        List<Map<String, Object>> paused = new ArrayList<>();
        synchronized (CHANNELS) {
            for (Map.Entry<Integer, ChannelOwner> entry : CHANNELS.entrySet()) {
                int source = entry.getKey();
                if (!AL10.alIsSource(source)) continue;
                int state = AL10.alGetSourcei(source, AL10.AL_SOURCE_STATE);
                float gain = AL10.alGetSourcef(source, AL10.AL_GAIN);
                ChannelOwner owner = entry.getValue();
                if (state != AL10.AL_PLAYING && state != AL10.AL_PAUSED) continue;
                Map<String, Object> item = soundDescription(owner.sound());
                item.put("gain", gain); item.put("sourceEventTick", owner.observedTick());
                if (state == AL10.AL_PLAYING && gain > 0.000001f) playing.add(item);
                else if (state == AL10.AL_PAUSED) paused.add(item);
            }
        }
        Map<String, Object> sample = new LinkedHashMap<>();
        sample.put("tick", ticks); sample.put("phase", phase); sample.put("cause", cause);
        sample.put("battleSourceEventsObserved", actualBattleSourceEvents);
        sample.put("crmpSourceObserved", crmpSourceObserved);
        sample.put("playing", playing); sample.put("paused", paused);
        sample.put("thread", Thread.currentThread().getName());
        if (playing.size() > 1) overlapSamples++;
        for (var item : playing) {
            switch (String.valueOf(item.get("role"))) {
                case "menu" -> menuPlayingSamples++;
                case "ambient" -> {
                    ambientPlayingSamples++;
                    if (actualBattleSourceEvents > 0 && !"crmp_local:plains_night".equals(item.get("sound"))) {
                        staleAmbientPlayingSamples++;
                        AUDIO_FAILURE.compareAndSet(null, "Stale ambient channel played after battle: " + item.get("sound"));
                    }
                }
                case "battle" -> { battlePlayingSamples++; lastBattlePlayingTick = ticks; }
                case "vanilla" -> {
                    // Minecraft can start a menu source before mod sound hooks
                    // and CRMP playback become active during initial loading.
                    // Retain it explicitly. All overlap checks still run, and
                    // vanilla is forbidden from the first CRMP source onward.
                    if (crmpSourceObserved) vanillaPlayingSamples++;
                    else preOwnershipVanillaPlayingSamples++;
                }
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
        result.putAll(extra); result.put("case", CASE); result.put("role", ROLE); result.put("phase", phase); result.put("ticks", ticks);
        result.put("elapsedSeconds", (System.nanoTime() - START) / 1e9);
        result.put("sourceCommit", PRODUCT_COMMIT); result.put("harnessCommit", System.getenv("GITHUB_SHA"));
        result.put("runId", System.getenv("GITHUB_RUN_ID")); result.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        result.put("packagedRuntime", packagedRuntime); result.put("battleId", battleId);
        result.put("battleState", battleState()); result.put("audioObservation", audioSummary());
        result.put("fixtureAudio", "Original hosted CC0 short MP3/Ogg tones; no Anya recordings");
        result.put("runtimeSource", "Exact audited production and Cobblemon JARs with a separate observer/input probe");
        result.put("privateRecordingsUsed", false);
        if (scenario != null) result.put("screenshot", capture(name, scenario));
        Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(result) + "\n");
        System.out.println("CRMP_CASE " + name + " phase=" + phase + " battle=" + battleId + " sound=" + ClientRuntime.currentSoundId());
    }

    private static Map<String, Object> capture(String name, String scenario) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Path directory = OUT.resolve("screenshots"); Files.createDirectories(directory);
        Path png = directory.resolve(name + ".png");
        Map<String, Object> result = new LinkedHashMap<>();
        try (var image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(png); result.put("width", image.getWidth()); result.put("height", image.getHeight());
        }
        result.put("path", PREFIX + "screenshots/" + png.getFileName()); result.put("sha256", digest(png));
        result.put("scenario", scenario); result.put("capturedAtUtc", Instant.now().toString());
        result.put("screen", mc.screen == null ? "in_world" : mc.screen.getClass().getName());
        result.put("source", "Unmodified Minecraft framebuffer from this actual hosted run");
        result.put("renderedFrames", renderedFrames);
        result.put("capturedAfterCompletedRender", TRAINER && pendingCapture != null);
        result.put("capturePhase", phase); result.put("captureTick", ticks);
        result.put("scope", "Visual context/UI; audio and lifecycle assertions require paired engine/channel and server evidence");
        return result;
    }

    private static void finish() throws Exception {
        require(actualBattleSourceEvents > 0 && battlePlayingSamples >= 100, "Insufficient real battle sound coverage");
        require(menuPlayingSamples > 0 && ambientPlayingSamples > 0 && overlapSamples == 0 && vanillaPlayingSamples == 0,
                "Audio exclusivity coverage failed");
        require(VANILLA_TESTS.size() == 2, "Missing native-battle/return vanilla controls");
        require(postBattleAmbientSourceEvents > 0 && "crmp_local:plains_night".equals(firstPostBattleSound)
                && staleAmbientSourceEvents == 0 && staleAmbientPlayingSamples == 0, "Stale ambient regression was not eliminated");
        writeSoundEvidence();
        mark("finished", null, Map.of("success", true, "actualPlayerBattleCompleted", true,
                "battleDurationObservedTicks", battleEndTick - battleStartTick,
                "priorPewterPcmBytes", beforeBattlePcm, "priorStarts", beforeBattleStarts,
                "limitations", List.of("Rights-cleared fixture audio only; Anya's real recordings were not copied, decoded or heard",
                        "OpenAL null driver engine/channel evidence, not human listening", "Minimal dependency fixture, not the full Unyielding/FancyMenu pack",
                        "Only the labelled native battle case and participant role are exercised in this client process")));
        finished = true;
        Minecraft.getInstance().stop();
    }

    private static void writeSoundEvidence() throws Exception {
        Files.createDirectories(OUT);
        Map<String, Object> evidence = new LinkedHashMap<>(audioSummary());
        evidence.put("case", CASE); evidence.put("role", ROLE);
        evidence.put("events", List.copyOf(SOUND_EVENTS)); evidence.put("samples", List.copyOf(AUDIO_SAMPLES));
        evidence.put("sourceCommit", PRODUCT_COMMIT); evidence.put("harnessCommit", System.getenv("GITHUB_SHA"));
        evidence.put("runId", System.getenv("GITHUB_RUN_ID")); evidence.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        evidence.put("packagedRuntime", packagedRuntime); evidence.put("screenshot", "No screenshot proves audio; see original context captures separately");
        Files.writeString(OUT.resolve("sound-observations.json"), new GsonBuilder().setPrettyPrinting().create().toJson(evidence) + "\n");
    }

    private static void fail(Throwable error) {
        releaseInputs();
        try {
            writeSoundEvidence();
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
