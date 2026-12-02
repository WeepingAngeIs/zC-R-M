package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.crmp.client.ClientRuntime;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarInputStream;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

/** Native Pause/Disconnect/Direct Connection input and read-only evidence. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class RejoinSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.rejoin");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_REJOIN_OUTPUT", "build/ci/disabled"));
    private static final String PREFIX = "build/ci/rejoin/client/";
    private static final String EXPECTED_JAR = System.getenv("CRMP_BATTLE_JAR_SHA256");
    private static final String PRODUCT_COMMIT = System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT");
    private static final List<Map<String, Object>> INPUTS = new ArrayList<>();
    private static int ticks, phase, phaseTick, worldTicks;
    private static long frames;
    private static boolean finished;
    private static double cursorX = 8, cursorY = 8;
    private static String completed = "";
    private static Capture pending;
    private record Capture(String name, String scenario, int phase, String screen, long frame) { }
    private static Map<String, Object> packagedRuntime;
    private static Object firstLevel, firstConnection;
    private static boolean newLevel, newConnection;

    @SubscribeEvent(priority = EventPriority.LOWEST) public static void login(ClientPlayerNetworkEvent.LoggingIn event) {
        if (!ENABLED || finished) return;
        try { RejoinAudio.loggedIn(); } catch (Throwable error) { fail(error); }
    }
    @SubscribeEvent(priority = EventPriority.LOWEST) public static void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        if (!ENABLED || finished) return;
        Minecraft mc = Minecraft.getInstance();
        try { RejoinAudio.loggedOut(mc.level == null && mc.player == null && mc.getConnection() == null, screenName()); }
        catch (Throwable error) { fail(error); }
    }
    @SubscribeEvent(priority = EventPriority.LOWEST) public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED || finished) return;
        ticks++;
        Minecraft mc = Minecraft.getInstance();
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted rejoin fixture only");
            if (packagedRuntime == null) verifyPackagedRuntime();
            require(ticks < 12000 && ticks - phaseTick < 1800, "Rejoin timeout at phase " + phase + " screen " + screenName());
            boolean gameplay = mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null;
            worldTicks = gameplay ? worldTicks + 1 : 0;
            RejoinAudio.observe(ticks, phase, mc.level != null, gameplay);
            if (pending != null) return;
            switch (phase) {
                case 0 -> {
                    if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && ticks > 60 && ClientRuntime.startupReady()) {
                        // Initial fixture connection uses the existing supported ConnectScreen entry.
                        // The actual rejoin under test below uses native Direct Connection widgets.
                        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                                new ServerData("CRMP disposable rejoin fixture", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                        input("fixture initial ConnectScreen", "127.0.0.1:25565", true); next(1);
                    }
                }
                case 1 -> {
                    if (worldTicks > 20 && !Files.exists(OUT.resolve("connected.json"))) {
                        firstLevel = mc.level; firstConnection = mc.getConnection(); mark("connected", null);
                    }
                    if (Files.exists(OUT.resolve("setup-ready")) && worldTicks >= 80 && RejoinAudio.baselineReady()) next(2);
                }
                case 2 -> {
                    expectedWorld();
                    if (!RejoinAudio.baselineReady()) return;
                    if (!captureReady("before-disconnect", "Same-server daytime plains before one native Disconnect; paired trace establishes the old CC0 voice")) return;
                    nativeEscape(); next(3);
                }
                case 3 -> {
                    if (mc.screen instanceof PauseScreen && ticks - phaseTick >= 5) {
                        Button disconnect = buttonKey("menu.disconnect");
                        require(disconnect.active, "Native Disconnect is disabled"); cursor(8, 8);
                        if (!captureReady("disconnect-control", "Native multiplayer Pause screen with Disconnect control before clicking it")) return;
                        RejoinAudio.disconnectRequested(); click(disconnect); next(4);
                    }
                }
                case 4 -> {
                    if (mc.level == null && mc.player == null && screenName().endsWith(".JoinMultiplayerScreen") && RejoinAudio.disconnectedReady()) {
                        require(mc.getConnection() == null, "Connection remains after normal Disconnect");
                        if (!captureReady("disconnected", "Returned to the empty disposable multiplayer screen; old-world channel release is recorded separately")) return;
                        click(buttonKey("selectServer.direct")); next(5);
                    }
                }
                case 5 -> {
                    if (ticks - phaseTick >= 5 && screenName().endsWith(".DirectJoinServerScreen")) {
                        EditBox address = mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).findFirst().orElseThrow();
                        click(address);
                        key(GLFW.GLFW_KEY_END);
                        int previousLength = address.getValue().length();
                        for (int i = 0; i < previousLength; i++) key(GLFW.GLFW_KEY_BACKSPACE);
                        require(address.getValue().isEmpty(), "Native address clearing failed");
                        for (char c : "127.0.0.1:25565".toCharArray()) require(mc.screen.charTyped(c, 0), "Native address input failed");
                        require(address.getValue().equals("127.0.0.1:25565"), "Wrong rejoin address");
                        input("native address typing", "127.0.0.1:25565", true); next(6);
                    }
                }
                case 6 -> {
                    if (ticks - phaseTick >= 5) {
                        require(mc.level == null && screenName().endsWith(".DirectJoinServerScreen"), "Lost native direct connection form");
                        if (!captureReady("rejoin-control", "Native Direct Connection form with the same loopback server before Join Server")) return;
                        RejoinAudio.rejoinRequested(); click(buttonKey("selectServer.select")); next(7);
                    }
                }
                case 7 -> {
                    if (worldTicks >= 20) {
                        newLevel = firstLevel != mc.level; newConnection = firstConnection != mc.getConnection();
                        require(newLevel && newConnection && mc.getConnection() != null, "Rejoin did not create a new real connection and client world");
                        if (!ClientRuntime.startupReady() || !ClientRuntime.isVoicePlaying()) return;
                        expectedWorld();
                        if (!Files.exists(OUT.resolve("rejoined.json"))) mark("rejoined", null);
                        if (!RejoinAudio.resumedReady()) return;
                        if (!captureReady("after-rejoin", "Same daytime plains after one native same-server rejoin; exactly one fresh CC0 channel is verified in the paired trace")) return;
                        RejoinAudio.write(OUT, packagedRuntime, true);
                        mark("finished", null); finished = true; mc.stop();
                    }
                }
                default -> throw new IllegalStateException("Unexpected phase " + phase);
            }
        } catch (Throwable error) { fail(error); }
    }
    private static void expectedWorld() {
        Minecraft mc = Minecraft.getInstance(); var state = ClientRuntime.diagnostics();
        require(mc.player != null && mc.level != null
                && mc.level.dimension().location().toString().equals("minecraft:overworld")
                && mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString().equals("minecraft:plains")
                && Math.floorMod(mc.level.getDayTime(), 24000) == 6000, "Same daytime plains context required");
        require("auto".equals(state.get("selectedPreset")) && "unyielding".equals(state.get("resolvedPreset"))
                && !Boolean.TRUE.equals(state.get("selectionPending")) && ClientRuntime.currentSoundId().equals("crmp_local:pewter"),
                "Intended synthetic local preset is not current");
    }
    private static Button buttonKey(String key) {
        String label = Component.translatable(key).getString();
        return Minecraft.getInstance().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(b -> b.getMessage().getString().equals(label)).findFirst().orElseThrow(() -> new IllegalStateException("No native button " + key + " on " + screenName()));
    }
    private static void click(AbstractWidget widget) throws Exception {
        require(widget.visible && widget.active, "Native input target is inactive");
        clickAt(widget.getX() + widget.getWidth() / 2.0, widget.getY() + widget.getHeight() / 2.0, widget.getMessage().getString(), true);
    }
    private static void clickAt(double x, double y, String name, boolean mustHandle) throws Exception {
        cursor(x, y); Screen screen = Minecraft.getInstance().screen;
        boolean handled = screen.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        screen.mouseReleased(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        input("native screen mouse press/release", name, handled);
        require(!mustHandle || handled, "Native click rejected: " + name);
    }
    private static void cursor(double x, double y) throws Exception {
        Minecraft mc = Minecraft.getInstance(); cursorX = x; cursorY = y;
        double px = x * mc.getWindow().getWidth() / mc.getWindow().getGuiScaledWidth();
        double py = y * mc.getWindow().getHeight() / mc.getWindow().getGuiScaledHeight();
        GLFW.glfwSetCursorPos(mc.getWindow().getWindow(), px, py);
        Method move = mc.mouseHandler.getClass().getDeclaredMethod("onMove", long.class, double.class, double.class);
        move.setAccessible(true); move.invoke(mc.mouseHandler, mc.getWindow().getWindow(), px, py);
    }
    private static void nativeEscape() throws Exception {
        Minecraft mc = Minecraft.getInstance();
        Method input = mc.keyboardHandler.getClass().getDeclaredMethod("keyPress", long.class, int.class, int.class, int.class, int.class);
        input.setAccessible(true);
        input.invoke(mc.keyboardHandler, mc.getWindow().getWindow(), GLFW.GLFW_KEY_ESCAPE, 0, GLFW.GLFW_PRESS, 0);
        input.invoke(mc.keyboardHandler, mc.getWindow().getWindow(), GLFW.GLFW_KEY_ESCAPE, 0, GLFW.GLFW_RELEASE, 0);
        input("native KeyboardHandler", "Escape opens pause menu", true);
    }
    private static void key(int key) {
        Screen screen = Minecraft.getInstance().screen;
        boolean accepted = screen.keyPressed(key, 0, 0); screen.keyReleased(key, 0, 0);
        input("native screen key press/release", Integer.toString(key), accepted);
    }
    private static void input(String type, String value, boolean handled) {
        INPUTS.add(Map.of("type", type, "value", value, "handled", handled, "screenAfter", screenName(), "tick", ticks));
    }
    private static String screenName() { var s = Minecraft.getInstance().screen; return s == null ? "in_world" : s.getClass().getName(); }
    private static void next(int value) { phase = value; phaseTick = ticks; }
    private static void require(boolean value, String reason) { if (!value) throw new IllegalStateException(reason); }
    private static boolean captureReady(String name, String scenario) {
        if (completed.equals(name)) return true;
        if (pending == null) pending = new Capture(name, scenario, phase, screenName(), frames);
        return false;
    }
    @SubscribeEvent public static void rendered(RenderFrameEvent.Post event) {
        if (!ENABLED || finished) return;
        frames++;
        Capture capture = pending;
        if (capture == null || frames - capture.frame() < 3) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.getOverlay() != null || phase != capture.phase() || !screenName().equals(capture.screen())) return;
        try { mark(capture.name(), capture.scenario()); completed = capture.name(); pending = null; }
        catch (Throwable error) { fail(error); }
    }
    private static Map<String, Object> screenshot(String name, String scenario) throws Exception {
        Minecraft mc = Minecraft.getInstance(); Path file = OUT.resolve("screenshots/" + name + ".png"); Files.createDirectories(file.getParent());
        var result = new LinkedHashMap<String, Object>();
        try (NativeImage image = Screenshot.takeScreenshot(mc.getMainRenderTarget())) {
            image.writeToFile(file); result.put("width", image.getWidth()); result.put("height", image.getHeight());
        }
        result.put("path", PREFIX + "screenshots/" + name + ".png"); result.put("sha256", digest(file));
        result.put("scenario", scenario); result.put("capturedAtUtc", Instant.now().toString()); result.put("screen", screenName());
        result.put("completedRenderFramesWaited", pending == null ? 0 : frames - pending.frame());
        result.put("capturePhase", phase); result.put("guiWidth", mc.getWindow().getGuiScaledWidth()); result.put("guiHeight", mc.getWindow().getGuiScaledHeight());
        result.put("source", "Unmodified actual Minecraft framebuffer; no crop, retouching or generated content"); return result;
    }
    private static void mark(String name, String scenario) throws Exception {
        Minecraft mc = Minecraft.getInstance(); var data = new LinkedHashMap<String, Object>(ClientRuntime.diagnostics());
        data.put("success", !name.equals("failure")); data.put("phase", phase); data.put("tick", ticks);
        data.put("screen", screenName()); data.put("inputs", List.copyOf(INPUTS));
        data.put("hasWorld", mc.level != null); data.put("hasConnection", mc.getConnection() != null);
        data.put("newClientWorld", newLevel); data.put("newConnection", newConnection);
        data.put("dimension", mc.level == null ? "" : mc.level.dimension().location().toString());
        data.put("biome", mc.level == null || mc.player == null ? "" : mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString());
        data.put("dayTime", mc.level == null ? -1 : mc.level.getDayTime());
        data.put("sourceCommit", PRODUCT_COMMIT); data.put("harnessCommit", System.getenv("GITHUB_SHA"));
        data.put("runId", System.getenv("GITHUB_RUN_ID")); data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        data.put("packagedRuntime", packagedRuntime); data.put("privateRecordingsUsed", false);
        data.put("scope", "One normal native Disconnect and Direct Connection to the same server. Audio claims require sound-observations.json; no default/UI/portal/battle matrix rerun.");
        data.put("audioObservation", RejoinAudio.summary());
        if (scenario != null) data.put("screenshot", screenshot(name, scenario));
        Files.createDirectories(OUT); Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        System.out.println("CRMP_REJOIN " + name + " phase=" + phase + " screen=" + screenName());
    }
    private static void fail(Throwable error) {
        if (finished) return;
        finished = true;
        try { RejoinAudio.write(OUT, packagedRuntime, false);
            mark("failure", "Actual client framebuffer at disconnect/rejoin verification failure");
            Files.writeString(OUT.resolve("error.txt"), error.toString() + "\n"); }
        catch (Exception nested) { error.addSuppressed(nested); }
        error.printStackTrace(); Minecraft.getInstance().stop();
    }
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
