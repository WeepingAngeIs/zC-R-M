package dev.anya.crmp.probe;

import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.jar.JarInputStream;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Read-only authoritative battle observer, present only in the separate hosted probe. */
@EventBusSubscriber(modid = "crmp_probe")
public final class BattleCaseServerSmoke {
    private static final boolean ENABLED = Boolean.getBoolean("crmp.battleCasesServer");
    private static final String CASE = System.getenv().getOrDefault("CRMP_CASE", "disabled");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_CASE_OUTPUT", "../../build/ci/battle-cases/disabled/server")).toAbsolutePath().normalize();
    private static final String HASH = System.getenv("CRMP_BATTLE_JAR_SHA256");
    private static final String PRODUCT = System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT");
    private static final ArrayList<Double> TICKS = new ArrayList<>();
    private static Object observedBattle;
    private static boolean seenEnd, failed;
    private static long begin, count;

    @SubscribeEvent public static void started(ServerStartedEvent event) {
        if (!ENABLED) return;
        try {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted-only observer");
            require(HASH != null && HASH.matches("[0-9a-f]{64}") && PRODUCT != null && PRODUCT.matches("[0-9a-f]{40}"),
                    "Missing audited packaged-JAR identity");
            Path jar = ModList.get().getModFileById("crmp").getFile().getFilePath();
            require(Files.isRegularFile(jar), "Server CRMP did not load a packaged JAR");
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar)));
            require(HASH.equals(digest), "Server loaded another CRMP JAR");
            try (var archive = new JarInputStream(Files.newInputStream(jar))) {
                require(PRODUCT.equals(archive.getManifest().getMainAttributes().getValue("Build-Commit")), "Server product commit changed");
            }
            String cobblemon = ModList.get().getModContainerById("cobblemon").orElseThrow().getModInfo().getVersion().toString();
            require(cobblemon.equals("1.8.4") || cobblemon.startsWith("1.8.4+"), "Unexpected server Cobblemon version: " + cobblemon);
            write("server-ready", Map.of("success", true, "jarFile", jar.getFileName().toString(), "jarSha256", digest,
                    "cobblemonVersion", cobblemon, "runtimeSource", "Exact production JAR and official pinned dependencies"));
            System.out.println("CRMP_CASE_SERVER_READY");
        } catch (Throwable error) { failure(error); }
    }

    @SubscribeEvent public static void pre(ServerTickEvent.Pre event) { if (ENABLED) begin = System.nanoTime(); }
    @SubscribeEvent public static void post(ServerTickEvent.Post event) {
        if (!ENABLED || failed) return;
        if (TICKS.size() < 30000) TICKS.add((System.nanoTime() - begin) / 1e6);
        count++;
        try {
            var player = event.getServer().getPlayerList().getPlayerByName("CRMPBattle");
            if (player == null) return;
            Class<?> registry = Class.forName("com.cobblemon.mod.common.battles.BattleRegistry");
            Object current = registry.getMethod("getBattleByParticipatingPlayerId", UUID.class).invoke(null, player.getUUID());
            if (current != null && observedBattle == null) {
                require(Boolean.TRUE.equals(call(current, (CASE.equals("wild-flee") || CASE.equals("wild-victory")) ? "isPvW" : CASE.equals("trainer-forfeit") ? "isPvN" : "isPvP")),
                        "The native registry battle type differs from this case");
                if (CASE.equals("pvp-forfeit")) {
                    var peer = event.getServer().getPlayerList().getPlayerByName("CRMPOpponent");
                    require(peer != null, "Second real PvP client is missing");
                    Object peerBattle = registry.getMethod("getBattleByParticipatingPlayerId", UUID.class).invoke(null, peer.getUUID());
                    require(peerBattle == current, "The two real clients are not in the same native battle");
                }
                observedBattle = current;
                write("server-battle-started", describeBattle(current));
            }
            if (CASE.equals("wild-victory") && observedBattle != null && current != null)
                require(current == observedBattle, "More than the one authorized native wild encounter");
            if (observedBattle != null && !seenEnd && Boolean.TRUE.equals(call(observedBattle, "getEnded"))) {
                Map<String, Object> state = describeBattle(observedBattle);
                state.put("registryRemoved", current == null);
                write("server-battle-ended", state);
                seenEnd = true;
            }
        } catch (Throwable error) { failure(error); }
    }

    @SubscribeEvent public static void stop(ServerStoppingEvent event) {
        if (!ENABLED) return;
        try {
            Collections.sort(TICKS);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("ticks", TICKS.size());
            result.put("meanMs", TICKS.stream().mapToDouble(Double::doubleValue).average().orElse(0));
            result.put("p95Ms", TICKS.isEmpty() ? 0 : TICKS.get(Math.min(TICKS.size() - 1, (int) (TICKS.size() * .95))));
            result.put("maxMs", TICKS.isEmpty() ? 0 : TICKS.getLast());
            result.put("battleObserved", observedBattle != null);
            result.put("battleEnded", seenEnd);
            result.put("environment", "Disposable connected clients and actual native Cobblemon battle, GitHub free Ubuntu runner; not the full Unyielding pack");
            write("server-timing", result);
        } catch (Throwable error) { failure(error); }
    }

    private static Map<String, Object> describeBattle(Object battle) throws Exception {
        Map<String, Object> state = new LinkedHashMap<>();
        state.put("battleId", String.valueOf(call(battle, "getBattleId")));
        state.put("started", call(battle, "getStarted"));
        state.put("ended", call(battle, "getEnded"));
        state.put("fled", call(battle, "getFled"));
        state.put("isPvW", call(battle, "isPvW"));
        state.put("isPvN", call(battle, "isPvN"));
        state.put("isPvP", call(battle, "isPvP"));
        state.put("forfeited", call(battle, "getForfeitedBy") != null);
        if (CASE.equals("trainer-forfeit")) {
            var actors = new ArrayList<Map<String, Object>>();
            for (Object actor : (Iterable<?>) call(battle, "getActors")) {
                actors.add(Map.of("type", String.valueOf(call(actor, "getType")), "class", actor.getClass().getName()));
            }
            state.put("nativeActors", actors);
        }
        state.put("endResult", String.valueOf(call(battle, "getEndResult")));
        state.put("scope", "Observed real server BattleRegistry and PokemonBattle; no battle state mutations by this probe");
        return state;
    }
    private static Object call(Object value, String method) throws Exception { return value.getClass().getMethod(method).invoke(value); }
    private static void require(boolean value, String text) { if (!value) throw new IllegalStateException(text); }
    private static void failure(Throwable error) {
        if (failed) return;
        failed = true;
        try { write("server-failure", Map.of("error", error.toString(), "success", false)); }
        catch (Exception nested) { error.addSuppressed(nested); }
        error.printStackTrace();
    }
    private static void write(String name, Map<String, Object> fields) throws Exception {
        Files.createDirectories(OUT);
        Map<String, Object> data = new LinkedHashMap<>(fields);
        data.put("sourceCommit", PRODUCT); data.put("harnessCommit", System.getenv("GITHUB_SHA"));
        data.put("runId", System.getenv("GITHUB_RUN_ID")); data.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
        data.put("case", CASE); data.put("serverTick", count); data.put("screenshot", null);
        data.put("visualScope", "Authoritative server observer; no screenshot");
        Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(data) + "\n");
        System.out.println("CRMP_CASE_SERVER " + name + " " + data);
    }
}
