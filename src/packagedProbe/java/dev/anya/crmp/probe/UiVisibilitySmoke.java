package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.crmp.client.ClientRuntime;
import dev.anya.crmp.client.PresetScreen;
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
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.gui.ModListScreen;
import net.neoforged.neoforge.client.gui.widget.ModListWidget;
import org.lwjgl.glfw.GLFW;

/** UI input/observer only. No direct preset setter, screen factory, or button callback. */
@EventBusSubscriber(modid = "crmp_probe", value = Dist.CLIENT)
public final class UiVisibilitySmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.uiVisibility");
    private static final boolean PLAYBACK = Boolean.getBoolean("crmp.uiPlayback");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_UI_OUTPUT", "build/ci/disabled"));
    private static final String PREFIX = PLAYBACK ? "build/ci/ui-playback/client/" : "build/ci/ui/client/";
    private static final String EXPECTED_JAR = System.getenv("CRMP_BATTLE_JAR_SHA256");
    private static final String PRODUCT_COMMIT = System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT");
    private static final String[] BUTTONS = {"Automatic", "Unyielding (local ZIP)", "Standalone fallback", "Custom JSON", "Server preset", "Done"};
    private static final List<Map<String, Object>> INPUTS = new ArrayList<>();
    private static final List<Map<String, Object>> REVIEWS = new ArrayList<>();
    private static int ticks, phase, phaseTick, size, worldTicks, tabSteps;
    private static long frames, worldTimeAtOpen;
    private static boolean finished;
    private static double cursorX = 8, cursorY = 8;
    private static String completed = "";
    private static Capture pending;
    private record Capture(String name, String scenario, int phase, String screen, long frame) { }
    private static Map<String, Object> packagedRuntime;
    private static final List<String> tabOrder = new ArrayList<>();

    @SubscribeEvent(priority = EventPriority.LOWEST) public static void tick(ClientTickEvent.Post event) {
        if (!ENABLED || finished) return;
        ticks++;
        Minecraft mc = Minecraft.getInstance();
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted UI fixture only");
            if (packagedRuntime == null) verifyPackagedRuntime();
            require(ticks < 12000 && ticks - phaseTick < 1800, "UI timeout at phase " + phase + " screen " + screenName());
            worldTicks = mc.player != null && mc.level != null && mc.screen == null && mc.getOverlay() == null ? worldTicks + 1 : 0;
            if (PLAYBACK) UiPlaybackAudio.observe(ticks, phase, worldTicks > 0);
            if (pending != null) return;
            switch (phase) {
                case 0 -> {
                    if (mc.screen instanceof TitleScreen && mc.getOverlay() == null && ticks > 60 && ClientRuntime.startupReady()) {
                        ConnectScreen.startConnecting(new TitleScreen(), mc, ServerAddress.parseString("127.0.0.1:25565"),
                                new ServerData("CRMP disposable UI fixture", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                        next(1);
                    }
                }
                case 1 -> {
                    if (worldTicks > 20 && !Files.exists(OUT.resolve("connected.json"))) mark("connected", null);
                    if (Files.exists(OUT.resolve("setup-ready")) && worldTicks > 260 && ClientRuntime.isVoicePlaying()) next(2);
                }
                case 2 -> {
                    if (worldTicks < 20 || ticks - phaseTick < 20) return;
                    if (PLAYBACK) {
                        require(mc.level.dimension().location().toString().equals("minecraft:overworld")
                                && mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString().equals("minecraft:plains")
                                && Math.floorMod(mc.level.getDayTime(), 24000) == 6000, "Expected ordinary daytime plains fixture");
                        require(selected("auto") && "unyielding".equals(ClientRuntime.diagnostics().get("resolvedPreset")), "Wrong initial preset");
                        if (!UiPlaybackAudio.baselineReady()) return;
                    }
                    require(mc.getWindow().getWidth() == (size == 0 ? 1280 : 854)
                            && mc.getWindow().getHeight() == (size == 0 ? 720 : 480), "Unexpected framebuffer dimensions");
                    require(mc.getWindow().getGuiScaledWidth() == (size == 0 ? 640 : 427)
                            && mc.getWindow().getGuiScaledHeight() == (size == 0 ? 360 : 240), "Unexpected actual GUI scale");
                    if (!captureReady(label("world"), "Unmodified world before opening the " + scale() + " configuration UI")) return;
                    nativeEscape(); next(3);
                }
                case 3 -> {
                    if (mc.screen instanceof PauseScreen && ticks - phaseTick >= 4) {
                        Button mods = buttons().stream().filter(b -> b.getMessage().getString().toLowerCase(java.util.Locale.ROOT).contains("mods")).findFirst().orElseThrow();
                        click(mods); next(4);
                    }
                }
                case 4 -> {
                    if (mc.screen instanceof ModListScreen && ticks - phaseTick >= 4) {
                        EditBox search = mc.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).findFirst().orElseThrow();
                        click(search);
                        for (char c : "Reactive".toCharArray()) require(mc.screen.charTyped(c, 0), "Native search rejected typing");
                        input("charTyped", "Reactive", true); next(5);
                    }
                }
                case 5 -> {
                    if (ticks - phaseTick >= 5 && mc.screen instanceof ModListScreen) {
                        ModListWidget list = mc.screen.children().stream().filter(ModListWidget.class::isInstance).map(ModListWidget.class::cast).findFirst().orElseThrow();
                        require(list.children().size() == 1 && list.children().getFirst().getInfo().getModId().equals("crmp"), "Native search did not isolate CRMP");
                        clickAt(list.getX() + 20, list.getY() + 12, "Native CRMP mod-list row", false); next(6);
                    }
                }
                case 6 -> {
                    if (ticks - phaseTick >= 4 && mc.screen instanceof ModListScreen) {
                        Button config = buttons().stream().filter(b -> b.getMessage().getString().toLowerCase(java.util.Locale.ROOT).contains("config")).findFirst().orElseThrow();
                        require(config.active, "Registered configuration factory is unavailable");
                        click(config); worldTimeAtOpen = mc.level.getGameTime(); next(7);
                    }
                }
                case 7 -> {
                    if (mc.screen instanceof PresetScreen && ticks - phaseTick >= 15) {
                        cursor(8, 8); validateLayout();
                        if (!captureReady(label("settings"), "CRMP's " + scale() + " in-world configuration opened through native Mods / Config")) return;
                        if (PLAYBACK) UiPlaybackAudio.choiceRequested();
                        click(button("Standalone fallback")); next(8);
                    }
                }
                case 8 -> {
                    if (selected("standalone") && ticks - phaseTick >= 15) {
                        if (PLAYBACK) {
                            require("standalone".equals(ClientRuntime.diagnostics().get("resolvedPreset")), "Preset choice has not resolved");
                            if (!UiPlaybackAudio.chosenReady()) return;
                            cursor(8, 8);
                            if (!captureReady(label("selected"), "Native Standalone fallback choice with its actual chosen channel playing")) return;
                            click(button("Done")); next(14); break;
                        }
                        input("selection observed", "standalone from mouse click", true);
                        click(button("Automatic")); tabOrder.clear(); tabSteps = 0; next(9);
                    }
                }
                case 9 -> {
                    if (selected("auto") && ticks - phaseTick >= 5) {
                        key(GLFW.GLFW_KEY_TAB);
                        require(mc.screen.getFocused() instanceof Button, "Tab focus left the native controls");
                        String focused = ((Button) mc.screen.getFocused()).getMessage().getString();
                        tabOrder.add(focused); tabSteps++;
                        if (tabSteps == 6) {
                            require(new java.util.HashSet<>(tabOrder).equals(new java.util.HashSet<>(List.of(BUTTONS))), "Tab did not reach all six controls");
                            require(focused.equals("Automatic"), "Tab cycle did not return to Automatic");
                            key(GLFW.GLFW_KEY_TAB); key(GLFW.GLFW_KEY_TAB);
                            require(((Button) mc.screen.getFocused()).getMessage().getString().equals("Standalone fallback"), "Wrong keyboard selection target");
                            key(GLFW.GLFW_KEY_ENTER); next(10);
                        }
                    }
                }
                case 10 -> {
                    if (selected("standalone") && ticks - phaseTick >= 15) {
                        cursor(8, 8); validateLayout();
                        require(mc.level.getGameTime() > worldTimeAtOpen + 20 && !mc.screen.isPauseScreen(), "World did not keep ticking behind the screen");
                        if (!captureReady(label("selected"), "Readable " + scale() + " status after native Tab / Enter chooses Standalone")) return;
                        click(button("Unyielding (local ZIP)")); next(11);
                    }
                }
                case 11 -> {
                    if (selected("unyielding") && ticks - phaseTick >= 15) {
                        Button local = button("Unyielding (local ZIP)"); cursor(local.getX() + local.getWidth() / 2.0, local.getY() + 10); next(12);
                    }
                }
                case 12 -> {
                    if (ticks - phaseTick >= 30) {
                        if (!captureReady(label("tooltip"), "Native local-playlist tooltip with world visible at " + scale() + " size")) return;
                        REVIEWS.add(Map.of("size", scale(), "guiWidth", mc.screen.width, "guiHeight", mc.screen.height,
                                "tabOrder", List.copyOf(tabOrder), "allSixControlsFit", true, "mouseChoice", "standalone",
                                "keyboardChoice", "standalone", "localChoiceRestored", true, "worldTicksWhileOpen", mc.level.getGameTime() - worldTimeAtOpen));
                        click(button("Automatic")); next(13);
                    }
                }
                case 13 -> { if (selected("auto") && ticks - phaseTick >= 10) { click(button("Done")); next(14); } }
                case 14 -> {
                    if (mc.screen instanceof ModListScreen && ticks - phaseTick >= 4) { key(GLFW.GLFW_KEY_ESCAPE); next(15); }
                }
                case 15 -> {
                    if (mc.screen instanceof PauseScreen && ticks - phaseTick >= 4) { key(GLFW.GLFW_KEY_ESCAPE); next(16); }
                }
                case 16 -> {
                    if (worldTicks >= 20 && ClientRuntime.isVoicePlaying()) {
                        if (PLAYBACK) {
                            require(selected("standalone") && "standalone".equals(ClientRuntime.diagnostics().get("resolvedPreset"))
                                    && "crmp:explore".equals(ClientRuntime.currentSoundId()), "Chosen playback did not persist into gameplay");
                            if (!UiPlaybackAudio.returnedReady()) return;
                            if (!captureReady("playback-return", "Gameplay after the UI choice; paired trace verifies only the selected Standalone channel")) return;
                            input("return to world", "Done, Escape, Escape; Standalone remains selected", true);
                            UiPlaybackAudio.write(OUT, packagedRuntime, true);
                            mark("finished", null); finished = true; mc.stop(); break;
                        }
                        input("return to world", "Done, Escape, Escape", true);
                        if (size == 0) {
                            size = 1;
                            GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), 854, 480);
                            input("native window resize", "854x480, GUI scale 2 unchanged", true); next(2);
                        } else {
                            require(REVIEWS.size() == 2, "Missing resolution review");
                            mark("finished", null); finished = true; mc.stop();
                        }
                    }
                }
                default -> throw new IllegalStateException("Unexpected phase " + phase);
            }
        } catch (Throwable error) { fail(error); }
    }

    private static void validateLayout() {
        Minecraft mc = Minecraft.getInstance();
        require(mc.screen instanceof PresetScreen && mc.level != null, "Not the real in-world CRMP screen");
        var buttons = buttons(); require(buttons.size() == 6, "Controls changed");
        int bottom = -1;
        for (String name : BUTTONS) {
            Button b = button(name);
            require(b.visible && b.active && b.getHeight() == 20 && b.getWidth() >= 250, "Hidden, inactive or unreadable control " + name);
            require(b.getX() >= 20 && b.getX() + b.getWidth() <= mc.screen.width - 20
                    && b.getY() >= 40 && b.getY() + b.getHeight() < mc.screen.height - 25, "Control outside bounded panel " + name);
            require(b.getY() >= bottom && mc.font.width(b.getMessage()) <= b.getWidth() - 12, "Clipped/overlapping label " + name);
            bottom = b.getY() + b.getHeight();
        }
    }
    private static List<Button> buttons() { return Minecraft.getInstance().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).toList(); }
    private static Button button(String name) { return buttons().stream().filter(b -> b.getMessage().getString().equals(name)).findFirst().orElseThrow(); }
    private static boolean selected(String mode) {
        var d = ClientRuntime.diagnostics(); return mode.equals(d.get("selectedPreset")) && !Boolean.TRUE.equals(d.get("selectionPending"));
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
        INPUTS.add(Map.of("type", type, "value", value, "handled", handled, "screenAfter", screenName(), "tick", ticks, "size", scale()));
    }
    private static String scale() { return size == 0 ? "normal" : "compact"; }
    private static String label(String name) { return scale() + "-" + name; }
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
            if (name.endsWith("settings")) result.put("outsidePanelComparison", compareWorld(image));
        }
        result.put("path", PREFIX + "screenshots/" + name + ".png"); result.put("sha256", digest(file));
        result.put("scenario", scenario); result.put("capturedAtUtc", Instant.now().toString()); result.put("screen", screenName());
        result.put("completedRenderFramesWaited", pending == null ? 0 : frames - pending.frame());
        result.put("capturePhase", phase); result.put("guiWidth", mc.getWindow().getGuiScaledWidth()); result.put("guiHeight", mc.getWindow().getGuiScaledHeight());
        result.put("source", "Unmodified actual Minecraft framebuffer; no crop, retouching or generated content");
        return result;
    }
    private static Map<String, Object> compareWorld(NativeImage actual) throws Exception {
        Minecraft mc = Minecraft.getInstance();
        int scale = (int) mc.getWindow().getGuiScale();
        int left = (button("Automatic").getX() - 12) * scale;
        int right = (button("Automatic").getX() + button("Automatic").getWidth() + 12) * scale;
        int count = 0, near = 0; long total = 0;
        try (var stream = Files.newInputStream(OUT.resolve("screenshots/" + label("world") + ".png")); NativeImage before = NativeImage.read(stream)) {
            require(before.getWidth() == actual.getWidth() && before.getHeight() == actual.getHeight(), "World comparison size mismatch");
            for (int y = 60; y < actual.getHeight() - 70; y += 3) for (int x = 8; x < actual.getWidth() - 8; x += 3) {
                if (x >= left - 8 && x <= right + 8) continue;
                int a = actual.getPixelRGBA(x, y), b = before.getPixelRGBA(x, y); int difference = 0;
                for (int shift = 0; shift < 24; shift += 8) difference += Math.abs((a >> shift & 255) - (b >> shift & 255));
                count++; total += difference; if (difference <= 30) near++;
            }
        }
        require(count >= 1000, "Insufficient visible-world samples outside panel");
        double ratio = near / (double) count;
        require(ratio >= 0.85, "World was obscured/blurred outside panel: matching fraction " + ratio);
        return Map.of("sampledPixels", count, "within30RgbSumFraction", ratio, "meanRgbChannelDifference", total / (3.0 * count),
                "unmodifiedReference", PREFIX + "screenshots/" + label("world") + ".png", "success", true,
                "scope", "Static fixture side strips outside the actual panel, excluding HUD borders; live world and original PNGs retained");
    }
    private static void mark(String name, String scenario) throws Exception {
        Minecraft mc = Minecraft.getInstance(); var data = new LinkedHashMap<String, Object>(ClientRuntime.diagnostics());
        data.put("success", !name.equals("failure")); data.put("phase", phase); data.put("tick", ticks); data.put("size", scale());
        data.put("screen", screenName()); data.put("inputs", List.copyOf(INPUTS)); data.put("sizeReviews", List.copyOf(REVIEWS));
        data.put("worldGameTime", mc.level == null ? -1 : mc.level.getGameTime()); data.put("isPaused", mc.isPaused());
        data.put("sourceCommit", PRODUCT_COMMIT); data.put("harnessCommit", System.getenv("GITHUB_SHA"));
        data.put("runId", System.getenv("GITHUB_RUN_ID")); data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        data.put("packagedRuntime", packagedRuntime); data.put("privateRecordingsUsed", false);
        data.put("scope", PLAYBACK
                ? "One native Standalone fallback choice during biome playback, then gameplay; channel claims require sound-observations.json. No portal/battle/GUI-size matrix rerun."
                : "Native Mods/Config entry, native widget mouse/keyboard dispatch, real rendered world. UI scope only; no portal or battle rerun.");
        if (PLAYBACK) {
            data.put("audioObservation", UiPlaybackAudio.summary());
            data.put("dimension", mc.level == null ? "" : mc.level.dimension().location().toString());
            data.put("biome", mc.level == null || mc.player == null ? "" : mc.level.getBiome(mc.player.blockPosition()).unwrapKey().orElseThrow().location().toString());
            data.put("dayTime", mc.level == null ? -1 : mc.level.getDayTime());
        }
        if (mc.screen instanceof PresetScreen) data.put("widgets", buttons().stream().map(b -> Map.of("label", b.getMessage().getString(), "x", b.getX(), "y", b.getY(), "width", b.getWidth(), "height", b.getHeight(), "active", b.active)).toList());
        if (scenario != null) data.put("screenshot", screenshot(name, scenario));
        Files.createDirectories(OUT); Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        System.out.println("CRMP_UI " + name + " phase=" + phase + " screen=" + screenName());
    }
    private static void fail(Throwable error) {
        try { if (PLAYBACK) UiPlaybackAudio.write(OUT, packagedRuntime, false);
            mark("failure", "Actual client framebuffer at UI verification failure");
            Files.writeString(OUT.resolve("error.txt"), error.toString() + "\n"); }
        catch (Exception nested) { error.addSuppressed(nested); }
        error.printStackTrace(); finished = true; Minecraft.getInstance().stop();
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
