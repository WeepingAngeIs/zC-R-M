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
public final class RejoinServerSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.rejoinServer");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_REJOIN_OUTPUT", "build/ci/disabled"));
    private static final ArrayList<Double> DURATIONS = new ArrayList<>();
    private static final List<Map<String, Object>> CONNECTIONS = new ArrayList<>();
    private static final String BOOT = java.util.UUID.randomUUID().toString();
    private static int starts;
    private static long tick, begin;
    private static boolean failed;

    @SubscribeEvent public static void started(ServerStartedEvent event) {
        if (!ENABLED) return;
        try {
            starts++;
            require(starts == 1 && "true".equals(System.getenv("GITHUB_ACTIONS")), "One hosted server process only");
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

    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent event) { connection("login", event); }
    @SubscribeEvent public static void logout(PlayerEvent.PlayerLoggedOutEvent event) { connection("logout", event); }
    private static void connection(String kind, PlayerEvent event) {
        if (!ENABLED || failed) return;
        try {
            require(event.getEntity() instanceof ServerPlayer, "Dedicated server player expected");
            ServerPlayer player = (ServerPlayer) event.getEntity();
            require(player.getGameProfile().getName().equals("CRMPBattle"), "Unexpected non-fixture player");
            CONNECTIONS.add(Map.of("kind", kind, "serverTick", tick, "player", "CRMPBattle",
                    "dimension", player.serverLevel().dimension().location().toString(),
                    "biome", player.serverLevel().getBiome(player.blockPosition()).unwrapKey().orElseThrow().location().toString(),
                    "dayTime", player.serverLevel().getDayTime()));
            write("connections", Map.of("success", true, "events", List.copyOf(CONNECTIONS)));
            if (kind.equals("login") && CONNECTIONS.size() == 3) {
                require(CONNECTIONS.get(0).get("kind").equals("login") && CONNECTIONS.get(1).get("kind").equals("logout"), "Not one normal disconnect/rejoin");
                write("rejoined", Map.of("success", true, "events", List.copyOf(CONNECTIONS)));
            }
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
            write("server-finished", Map.of("success", !failed,
                    "ticks", DURATIONS.size(),
                    "meanMs", DURATIONS.stream().mapToDouble(Double::doubleValue).average().orElse(0),
                    "p95Ms", DURATIONS.isEmpty() ? 0 : DURATIONS.get(Math.min(DURATIONS.size() - 1, (int) (DURATIONS.size() * .95))),
                    "maxMs", DURATIONS.isEmpty() ? 0 : DURATIONS.getLast(),
                    "scope", "One unchanged dedicated server, normal disconnect/rejoin and short fixture timing; no portal/battle or full-pack revalidation"));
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
        data.put("serverBootId", BOOT); data.put("serverStarts", starts);
        data.put("sourceCommit", System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT"));
        data.put("jarSha256", System.getenv("CRMP_BATTLE_JAR_SHA256"));
        data.put("harnessCommit", System.getenv("GITHUB_SHA")); data.put("runId", System.getenv("GITHUB_RUN_ID"));
        data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT")); data.put("screenshot", null);
        data.put("visualScope", "Authoritative server observation; no screenshot");
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        System.out.println("CRMP_REJOIN_SERVER " + name);
    }
}
