package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.jar.JarInputStream;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Read-only authoritative observer. No teleport, music, or player-state writes. */
@EventBusSubscriber(modid = "crmp_probe")
public final class HandoffServerSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.handoffServer");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_HANDOFF_OUTPUT", "build/ci/disabled"));
    private static final List<Map<String, Object>> TRANSITIONS = new ArrayList<>();
    private static final ArrayList<Double> DURATIONS = new ArrayList<>();
    private static long tick, begin;
    private static boolean failed;

    @SubscribeEvent public static void started(ServerStartedEvent event) {
        if (!ENABLED) return;
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only");
            require(Runtime.version().feature() == 21 && version("minecraft").equals("1.21.1")
                    && version("neoforge").equals("21.1.249") && version("kotlinforforge").equals("5.13.0"), "Wrong server baseline");
            require(version("cobblemon").equals("1.8.4+1.21.1") || version("cobblemon").equals("1.8.4"), "Wrong Cobblemon");
            Path jar = ModList.get().getModFileById("crmp").getFile().getFilePath();
            require(Files.isRegularFile(jar), "Server must load the packaged candidate");
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
            require(hash.equals(System.getenv("CRMP_BATTLE_JAR_SHA256"))
                    && Files.size(jar) == Long.parseLong(System.getenv("CRMP_BATTLE_JAR_BYTES")), "Wrong packaged server JAR");
            try (var archive = new JarInputStream(Files.newInputStream(jar))) {
                require(System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT").equals(archive.getManifest().getMainAttributes().getValue("Build-Commit")), "Wrong product commit");
            }
            write("server-ready", Map.of("success", true, "jarSha256", hash, "jarBytes", Files.size(jar),
                    "minecraft", version("minecraft"), "neoForge", version("neoforge"), "java", Runtime.version().toString(),
                    "cobblemon", version("cobblemon"), "kotlinForForge", version("kotlinforforge")));
        } catch (Throwable error) { fail(error); }
    }

    @SubscribeEvent public static void changed(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (!ENABLED || failed || !(event.getEntity() instanceof ServerPlayer player)
                || !player.getGameProfile().getName().equals("CRMPBattle")) return;
        try {
            String from = event.getFrom().location().toString(), to = event.getTo().location().toString();
            int leg = TRANSITIONS.size() + 1;
            require(leg <= 2, "Unexpected extra dimension transition");
            require(from.equals(leg == 1 ? "minecraft:overworld" : "minecraft:the_nether")
                    && to.equals(leg == 1 ? "minecraft:the_nether" : "minecraft:overworld"), "Unexpected native dimension path");
            var stack = Arrays.stream(Thread.currentThread().getStackTrace())
                    .filter(frame -> frame.getClassName().startsWith("net.minecraft."))
                    .limit(40).map(frame -> frame.getClassName() + "." + frame.getMethodName()).toList();
            require(stack.stream().noneMatch(frame -> frame.contains("TeleportCommand")), "Administrative teleport cannot satisfy the portal test");
            var record = new LinkedHashMap<String, Object>();
            record.put("leg", leg); record.put("from", from); record.put("to", to); record.put("serverTick", tick);
            record.put("nativeEvent", event.getClass().getName()); record.put("dispatchStack", stack);
            record.put("portalFrameInStack", stack.stream().anyMatch(frame -> frame.toLowerCase(java.util.Locale.ROOT).contains("portal")));
            record.put("position", List.of(player.getX(), player.getY(), player.getZ()));
            record.put("dimensionMatchesPlayer", player.serverLevel().dimension().equals(event.getTo()));
            require(Boolean.TRUE.equals(record.get("dimensionMatchesPlayer")), "Event and actual player dimension differ");
            TRANSITIONS.add(record);
            write("server-dimension-" + leg, record);
        } catch (Throwable error) { fail(error); }
    }

    @SubscribeEvent public static void pre(ServerTickEvent.Pre event) { if (ENABLED) begin = System.nanoTime(); }
    @SubscribeEvent public static void post(ServerTickEvent.Post event) {
        if (!ENABLED || failed) return;
        tick++;
        if (DURATIONS.size() < 30000) DURATIONS.add((System.nanoTime() - begin) / 1e6);
    }
    @SubscribeEvent public static void stop(ServerStoppingEvent event) {
        if (!ENABLED) return;
        try {
            Collections.sort(DURATIONS);
            write("server-finished", Map.of("success", !failed && TRANSITIONS.size() == 2,
                    "transitions", TRANSITIONS, "ticks", DURATIONS.size(),
                    "meanMs", DURATIONS.stream().mapToDouble(Double::doubleValue).average().orElse(0),
                    "p95Ms", DURATIONS.isEmpty() ? 0 : DURATIONS.get(Math.min(DURATIONS.size() - 1, (int) (DURATIONS.size() * .95))),
                    "maxMs", DURATIONS.isEmpty() ? 0 : DURATIONS.getLast(),
                    "scope", "Native dedicated-server portal events and short fixture timing; no full-pack load guarantee"));
        } catch (Throwable error) { fail(error); }
    }
    private static String version(String id) { return ModList.get().getModContainerById(id).orElseThrow().getModInfo().getVersion().toString(); }
    private static void require(boolean value, String message) { if (!value) throw new IllegalStateException(message); }
    private static void fail(Throwable error) {
        failed = true;
        try { write("server-failure", Map.of("success", false, "error", error.toString())); }
        catch (Exception nested) { error.addSuppressed(nested); }
        error.printStackTrace();
    }
    private static void write(String name, Map<String, Object> values) throws Exception {
        var data = new LinkedHashMap<String, Object>(values);
        data.put("sourceCommit", System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT"));
        data.put("jarSha256", System.getenv("CRMP_BATTLE_JAR_SHA256"));
        data.put("harnessCommit", System.getenv("GITHUB_SHA")); data.put("runId", System.getenv("GITHUB_RUN_ID"));
        data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT")); data.put("screenshot", null);
        data.put("visualScope", "Authoritative server observation; no screenshot");
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        System.out.println("CRMP_HANDOFF_SERVER " + name);
    }
}
