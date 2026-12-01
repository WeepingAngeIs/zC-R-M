package dev.anya.crmp.dev;

import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Measures real disposable dedicated-server ticks. Excluded from delivered JAR. */
@EventBusSubscriber(modid = "crmp")
public final class ServerSmoke {
    private static final boolean ENABLED = "server".equals(System.getProperty("crmp.ciSmoke"));
    private static final ArrayList<Double> TICKS = new ArrayList<>();
    private static long start;
    @SubscribeEvent public static void pre(ServerTickEvent.Pre event) { if (ENABLED) start = System.nanoTime(); }
    @SubscribeEvent public static void post(ServerTickEvent.Post event) {
        if (ENABLED && TICKS.size() < 30000) TICKS.add((System.nanoTime() - start) / 1e6);
    }
    @SubscribeEvent public static void stop(ServerStoppingEvent event) {
        if (!ENABLED || TICKS.isEmpty()) return;
        try {
            Collections.sort(TICKS);
            var result = Map.of("ticks", TICKS.size(), "meanMs", TICKS.stream().mapToDouble(Double::doubleValue).average().orElse(0),
                "p95Ms", TICKS.get((int) (TICKS.size() * .95)), "maxMs", TICKS.getLast(),
                "environment", "GitHub hosted Ubuntu dedicated server; disposable flat world; no full modpack");
            Path out = Path.of(System.getProperty("crmp.ciOutput", "../../build/ci")).resolve("server-timing.json"); Files.createDirectories(out.getParent());
            Files.writeString(out, new GsonBuilder().setPrettyPrinting().create().toJson(result));
            System.out.println("CRMP_SERVER_TIMING " + result);
        } catch (Exception error) { throw new RuntimeException(error); }
    }
}

