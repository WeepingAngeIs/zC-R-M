package dev.anya.crmp.server;

import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.logging.LogUtils;
import dev.anya.crmp.core.Preset;
import dev.anya.crmp.core.PresetCodec;
import dev.anya.crmp.core.RevisionStore;
import dev.anya.crmp.network.ClientStatusPayload;
import dev.anya.crmp.network.PresetSyncPayload;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.slf4j.Logger;

/** Server-authoritative rule revisions. No audio IO, parsing or filesystem writes occur on ticks. */
public final class ServerPresets {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Map<MinecraftServer, ServerPresets> INSTANCES = Collections.synchronizedMap(new WeakHashMap<>());

    private final MinecraftServer server;
    private final Path root;
    private final Path imports;
    private final RevisionStore store;
    private final ThreadPoolExecutor io;
    // Reports belong to the server thread and carry no authority over revisions.
    private final Map<UUID, Report> reports = new HashMap<>();
    private final Map<UUID, ReportWindow> reportWindows = new HashMap<>();
    private final Map<UUID, Snapshot> pendingSync = new LinkedHashMap<>();
    private volatile Snapshot active = snapshot(PresetCodec.defaults());
    private volatile boolean running = true;
    private volatile boolean loaded;
    private volatile boolean bundledFallback;
    private volatile String lastError = "";
    // Confined to the IO executor; a startup policy error can keep this distinct from the playable fallback.
    private Preset persisted;

    private record Snapshot(Preset preset, String json, String digest) {}
    public record Report(String digest, String state, String detail, long lastReceivedNanos) {}
    private record ReportWindow(long started, int count) {}

    private ServerPresets(MinecraftServer server) {
        this.server = server;
        this.root = FMLPaths.CONFIGDIR.get().resolve("crmp").toAbsolutePath().normalize();
        this.imports = root.resolve("presets");
        this.store = new RevisionStore(root.resolve("server-state"));
        this.io = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), task -> {
            Thread thread = new Thread(task, "crmp-server-io");
            thread.setDaemon(true);
            return thread;
        }, new ThreadPoolExecutor.AbortPolicy());
    }

    public static ServerPresets get(MinecraftServer server) {
        synchronized (INSTANCES) {
            return INSTANCES.computeIfAbsent(server, ServerPresets::new);
        }
    }

    public Preset current() { return active.preset(); }
    public String currentDigest() { return active.digest(); }
    public boolean isLoaded() { return loaded; }
    public String lastError() { return lastError; }
    public int queuedOperations() { return io.getQueue().size(); }

    public static void onStarted(ServerStartedEvent event) {
        ServerPresets service = get(event.getServer());
        service.submit(() -> {
            service.ensureLayout();
            Preset saved = service.store.loadOrDefault();
            service.persisted = saved;
            service.readPolicy().validate(saved.audio());
            service.active = snapshot(saved);
            service.loaded = true;
            service.bundledFallback = false;
            service.lastError = "";
            service.publish(service.active);
            LOGGER.info("CRMP_READY revision={} digest={} name={}", saved.revision(), service.active.digest(), saved.name());
            return saved;
        }).exceptionally(error -> {
            service.lastError = message(error);
            service.loaded = true;
            service.bundledFallback = true;
            LOGGER.error("CRMP startup kept bundled preset: {}", service.lastError);
            return null;
        });
    }

    public static void onStopping(ServerStoppingEvent event) {
        ServerPresets service;
        synchronized (INSTANCES) {
            service = INSTANCES.remove(event.getServer());
        }
        if (service != null) {
            service.running = false;
            service.io.shutdownNow();
            service.reports.clear();
            service.reportWindows.clear();
            service.pendingSync.clear();
        }
    }

    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ServerPresets service = get(player.getServer());
            service.pendingSync.put(player.getUUID(), service.active);
        }
    }

    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            ServerPresets service;
            synchronized (INSTANCES) { service = INSTANCES.get(player.getServer()); }
            if (service == null) return;
            service.reports.remove(player.getUUID());
            service.reportWindows.remove(player.getUUID());
            service.pendingSync.remove(player.getUUID());
        }
    }

    public static void onTick(ServerTickEvent.Post event) {
        ServerPresets service;
        synchronized (INSTANCES) { service = INSTANCES.get(event.getServer()); }
        if (service == null || !service.running || service.pendingSync.isEmpty()) return;
        // One bounded metadata payload per tick prevents a many-player update from monopolizing a tick.
        var iterator = service.pendingSync.entrySet().iterator();
        var next = iterator.next();
        UUID playerId = next.getKey();
        Snapshot revision = next.getValue();
        iterator.remove();
        ServerPlayer player = event.getServer().getPlayerList().getPlayer(playerId);
        if (player != null) service.send(player, service.active.digest().equals(revision.digest()) ? revision : service.active);
    }

    public static void receiveStatus(Player sender, ClientStatusPayload payload) {
        if (!(sender instanceof ServerPlayer player)) return;
        ServerPresets service;
        synchronized (INSTANCES) { service = INSTANCES.get(player.getServer()); }
        if (service == null || !service.running) return;
        // Ignore old/unrelated reports. A bounded window permits staging -> ready without spam.
        if (!payload.digest().equals(service.active.digest())) return;
        long now = System.nanoTime();
        ReportWindow window = service.reportWindows.get(player.getUUID());
        if (window == null || now - window.started() >= 1_000_000_000L) window = new ReportWindow(now, 0);
        if (window.count() >= 4) return;
        service.reportWindows.put(player.getUUID(), new ReportWindow(window.started(), window.count() + 1));
        service.reports.put(player.getUUID(), new Report(payload.digest(), payload.status(), payload.detail(), now));
        if (payload.status().equals("failed")) {
            LOGGER.warn("CRMP_CLIENT_FAILED player={} digest={} detail={}", player.getGameProfile().getName(), payload.digest(), payload.detail());
        } else if (payload.status().equals("ready")) {
            LOGGER.info("CRMP_CLIENT_READY player={} digest={}", player.getGameProfile().getName(), payload.digest());
        }
    }

    private void ensureLayout() throws IOException {
        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(imports) || Files.isSymbolicLink(root.resolve("server-state"))) {
            throw new IOException("CRMP configuration directories must not be symbolic links");
        }
        Files.createDirectories(imports);
        Path example = SafePresetFiles.resolve(imports, "cobblemon.json");
        if (!Files.exists(example)) {
            Files.writeString(example, PresetCodec.toJson(PresetCodec.defaults()), StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        }
        Path policy = root.resolve("allowed-audio-hosts.json");
        if (!Files.exists(policy)) {
            Files.writeString(policy, AudioHostPolicy.DEFAULT_JSON, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW);
        }
    }

    private AudioHostPolicy readPolicy() throws IOException {
        return AudioHostPolicy.parse(SafePresetFiles.readBounded(root.resolve("allowed-audio-hosts.json"), 8192));
    }

    private Preset readCandidate(String filename) throws IOException {
        Preset candidate = PresetCodec.parse(SafePresetFiles.read(imports, filename));
        readPolicy().validate(candidate.audio());
        return candidate;
    }

    /** Trusted server-side API; command callers separately require operator permission level 2. */
    public CompletableFuture<Preset> apply(Preset candidate) {
        return submit(() -> {
            ensureLayout();
            Preset validated = PresetCodec.parse(PresetCodec.toJson(candidate));
            readPolicy().validate(validated.audio());
            return commit(validated, null);
        });
    }

    private Preset commit(Preset candidate, CommandSourceStack source) throws Exception {
        if (persisted == null) {
            // Startup validation may have failed. Do not overwrite an existing unexamined state.
            persisted = store.loadOrDefault();
        }
        if (persisted.revision() == Long.MAX_VALUE) throw new IllegalArgumentException("Revision counter exhausted");
        Preset next = candidate.withRevision(persisted.revision() + 1);
        checkAuthorization(source);
        store.commit(next);
        persisted = next;
        Snapshot nextSnapshot = snapshot(next);
        active = nextSnapshot;
        lastError = "";
        loaded = true;
        bundledFallback = false;
        publish(nextSnapshot);
        LOGGER.info("CRMP_APPLIED revision={} digest={} name={}", next.revision(), nextSnapshot.digest(), next.name());
        return next;
    }

    private CompletableFuture<Preset> applyFile(String filename, CommandSourceStack source) {
        return submit(() -> {
            ensureLayout();
            return commit(readCandidate(filename), source);
        });
    }

    private CompletableFuture<Preset> validateFile(String filename) {
        return submit(() -> {
            ensureLayout();
            return readCandidate(filename);
        });
    }

    private CompletableFuture<Preset> edit(UnaryOperator<Preset> edit, CommandSourceStack source) {
        return submit(() -> {
            ensureLayout();
            Preset candidate = edit.apply(active.preset());
            readPolicy().validate(candidate.audio());
            return commit(candidate, source);
        });
    }

    public CompletableFuture<Preset> rollback() {
        return rollback(null);
    }

    private CompletableFuture<Preset> rollback(CommandSourceStack source) {
        return submit(() -> {
            ensureLayout();
            // Validate both the previous preset and its current host policy before moving disk state.
            Path previousPath = root.resolve("server-state").resolve("previous.json");
            Preset previous = PresetCodec.parse(SafePresetFiles.readBounded(previousPath, PresetCodec.MAX_JSON_CHARS));
            readPolicy().validate(previous.audio());
            // Commit the exact validated bytes as an immutable candidate. Do not reread a file
            // after policy validation, where a simultaneous filesystem edit could change its URL.
            Preset restored = commit(previous, source);
            LOGGER.info("CRMP_ROLLBACK revision={} digest={}", restored.revision(), active.digest());
            return restored;
        });
    }

    private void checkAuthorization(CommandSourceStack source) throws Exception {
        if (!running) throw new IllegalStateException("Server is stopping");
        if (source == null) return; // Trusted server-code API; never called from a client packet.
        CompletableFuture<Boolean> authorized = new CompletableFuture<>();
        server.execute(() -> {
            boolean allowed = running && source.hasPermission(2);
            if (source.getEntity() instanceof ServerPlayer original) {
                ServerPlayer connected = server.getPlayerList().getPlayer(original.getUUID());
                allowed = allowed && connected == original && connected.createCommandSourceStack().hasPermission(2);
            }
            authorized.complete(allowed);
        });
        // Only this IO worker waits; the server tick never waits for disk, DNS or this future.
        if (!authorized.get(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Update cancelled: the administrator disconnected or no longer has permission level 2");
        }
        if (!running) throw new IllegalStateException("Server is stopping");
    }

    private void publish(Snapshot revision) {
        server.execute(() -> {
            if (!running || !active.digest().equals(revision.digest())) return;
            reports.clear();
            for (ServerPlayer player : server.getPlayerList().getPlayers()) pendingSync.put(player.getUUID(), revision);
        });
    }

    private void send(ServerPlayer player, Snapshot revision) {
        if (!running || !player.connection.hasChannel(PresetSyncPayload.TYPE)) return;
        PacketDistributor.sendToPlayer(player, new PresetSyncPayload(revision.json(), revision.digest()));
        reports.put(player.getUUID(), new Report(revision.digest(), "sent", "Awaiting client validation", System.nanoTime()));
    }

    @FunctionalInterface
    private interface IoTask<T> { T run() throws Exception; }

    private <T> CompletableFuture<T> submit(IoTask<T> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (!running) return CompletableFuture.failedFuture(new IllegalStateException("Server is stopping"));
        try {
            io.execute(() -> {
                if (!running) {
                    result.completeExceptionally(new IllegalStateException("Server is stopping"));
                    return;
                }
                try {
                    result.complete(task.run());
                } catch (Exception error) {
                    lastError = message(error);
                    LOGGER.warn("CRMP_REJECTED {}", lastError);
                    result.completeExceptionally(error);
                }
            });
        } catch (RejectedExecutionException error) {
            result.completeExceptionally(new IllegalStateException("CRMP update queue is full; retry after pending updates complete"));
        }
        return result;
    }

    public static void registerCommands(RegisterCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> rootCommand = Commands.literal("crmp")
                .executes(context -> status(context.getSource()))
                .then(Commands.literal("status").executes(context -> status(context.getSource())));

        for (String name : new String[]{"apply", "import", "validate"}) {
            rootCommand.then(Commands.literal(name).requires(source -> source.hasPermission(2))
                    .then(Commands.argument("filename", StringArgumentType.word())
                            .executes(context -> {
                                CommandSourceStack source = context.getSource();
                                ServerPresets service = get(source.getServer());
                                String filename = StringArgumentType.getString(context, "filename");
                                return feedback(source, name, name.equals("validate")
                                        ? service.validateFile(filename) : service.applyFile(filename, source));
                            })));
        }

        rootCommand.then(Commands.literal("rollback").requires(source -> source.hasPermission(2))
                .executes(context -> feedback(context.getSource(), "rollback", get(context.getSource().getServer()).rollback(context.getSource()))));
        rootCommand.then(Commands.literal("volume").requires(source -> source.hasPermission(2))
                .then(Commands.argument("value", FloatArgumentType.floatArg(0.0f, 1.0f))
                        .executes(context -> feedback(context.getSource(), "volume", get(context.getSource().getServer())
                                .edit(preset -> AdminEdits.masterVolume(preset, FloatArgumentType.getFloat(context, "value")), context.getSource())))));
        rootCommand.then(Commands.literal("edit").requires(source -> source.hasPermission(2))
                .then(Commands.argument("rule", StringArgumentType.word())
                        .suggests((context, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(
                                get(context.getSource().getServer()).current().rules().stream().map(Preset.Rule::id), builder))
                        .then(Commands.argument("field", StringArgumentType.word())
                                .suggests((context, builder) -> net.minecraft.commands.SharedSuggestionProvider.suggest(
                                        new String[]{"priority", "fade", "hold", "enabled", "silence", "force", "volume"}, builder))
                                .then(Commands.argument("value", StringArgumentType.word())
                                        .executes(context -> feedback(context.getSource(), "edit", get(context.getSource().getServer())
                                                .edit(preset -> AdminEdits.rule(preset,
                                                        StringArgumentType.getString(context, "rule"),
                                                        StringArgumentType.getString(context, "field"),
                                                        StringArgumentType.getString(context, "value")), context.getSource())))))));
        event.getDispatcher().register(rootCommand);
    }

    private static int status(CommandSourceStack source) {
        ServerPresets service = get(source.getServer());
        Snapshot revision = service.active;
        source.sendSuccess(() -> Component.literal("[CRMP] " + revision.preset().name() + " | revision "
                + revision.preset().revision() + " | " + revision.digest() + " | queued " + service.queuedOperations()
                + (service.loaded ? "" : " | initialization pending")
                + (service.bundledFallback ? " | bundled fallback; inspect last error" : "")), false);
        if (source.hasPermission(2)) {
            if (!service.lastError.isEmpty()) source.sendFailure(Component.literal("[CRMP] Last rejected operation: " + service.lastError));
            for (ServerPlayer player : source.getServer().getPlayerList().getPlayers()) {
                Report report = service.reports.get(player.getUUID());
                String text = report == null ? "no CRMP channel" : report.state() + " " + report.detail();
                source.sendSuccess(() -> Component.literal("[CRMP] " + player.getGameProfile().getName() + ": " + text), false);
            }
        }
        return 1;
    }

    private static int feedback(CommandSourceStack source, String operation, CompletableFuture<Preset> future) {
        source.sendSuccess(() -> Component.literal("[CRMP] " + operation + " queued."), false);
        future.whenComplete((preset, error) -> source.getServer().execute(() -> {
            if (error != null) {
                source.sendFailure(Component.literal("[CRMP] " + operation + " rejected; current revision kept: " + message(error)));
            } else {
                source.sendSuccess(() -> Component.literal("[CRMP] " + operation + " OK: " + preset.name()
                        + " | revision " + preset.revision() + " | " + PresetCodec.digest(preset)), false);
            }
        }));
        return 1;
    }

    private static Snapshot snapshot(Preset preset) {
        return new Snapshot(preset, PresetCodec.toJson(preset), PresetCodec.digest(preset));
    }

    private static String message(Throwable error) {
        while (error.getCause() != null && (error instanceof java.util.concurrent.CompletionException
                || error instanceof java.util.concurrent.ExecutionException)) error = error.getCause();
        String message = error.getMessage();
        if (message == null || message.isBlank()) message = error.getClass().getSimpleName();
        message = message.replaceAll("[\\p{Cntrl}§]", " ");
        return message.length() > 1000 ? message.substring(0, 1000) : message;
    }
}
