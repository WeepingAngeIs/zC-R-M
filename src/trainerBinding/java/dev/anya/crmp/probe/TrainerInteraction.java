package dev.anya.crmp.probe;

import com.cobblemon.mod.common.api.npc.configuration.NPCInteractConfiguration;
import com.cobblemon.mod.common.battles.BattleBuilder;
import com.cobblemon.mod.common.battles.BattleRegistry;
import com.cobblemon.mod.common.battles.SuccessfulBattleStart;
import com.cobblemon.mod.common.entity.npc.NPCEntity;
import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;

/**
 * Disposable, exact-1.8.4 implementation of Cobblemon's public NPC interaction
 * extension point. Compiled only by the explicitly authorized trainer fixture;
 * never included in the delivered CRMP JAR. Normal NPC right-click dispatch is
 * the only entry into the native pvn builder. No battle-end or music hooks here.
 */
@EventBusSubscriber(modid = "crmp_probe", bus = EventBusSubscriber.Bus.MOD)
public final class TrainerInteraction implements NPCInteractConfiguration {
    public static final String TYPE = "crmp_ci:trainer_184";
    private static final boolean ENABLED = Boolean.getBoolean("crmp.trainerBinding");
    private static final Path OUT = Path.of(System.getenv().getOrDefault("CRMP_CASE_OUTPUT", "build/ci/disabled")).toAbsolutePath().normalize();
    private static int invocations;

    @SubscribeEvent
    public static void setup(FMLCommonSetupEvent event) {
        if (!ENABLED) return;
        event.enqueueWork(() -> {
            require("true".equals(System.getenv("GITHUB_ACTIONS")), "Trainer binding is hosted-fixture-only");
            require(Runtime.version().feature() == 21 && version("minecraft").equals("1.21.1")
                    && version("neoforge").equals("21.1.249"), "Wrong trainer fixture baseline");
            require(version("cobblemon").equals("1.8.4") || version("cobblemon").equals("1.8.4+1.21.1"),
                    "This NPC binding is supported only for the exact inspected Cobblemon 1.8.4 API");
            require(version("kotlinforforge").equals("5.13.0"), "Wrong Kotlin for Forge baseline");
            require(!NPCInteractConfiguration.Companion.getTypes().containsKey(TYPE), "Fixture interaction type already registered");
            NPCInteractConfiguration.Companion.register(TYPE, Component.literal("CRMP disposable trainer"), TrainerInteraction.class);
            require(NPCInteractConfiguration.Companion.getTypes().get(TYPE).getClazz() == TrainerInteraction.class,
                    "Core NPC interaction registry did not retain the binding");
            write("trainer-binding-registration", Map.of(
                    "success", true, "type", TYPE, "cobblemon", version("cobblemon"),
                    "registeredOn", System.getenv().getOrDefault("CRMP_CASE_ROLE", "unknown"),
                    "api", "NPCInteractConfiguration.Companion.register(String, MutableComponent, Class)",
                    "battleApi", "BattleBuilder.INSTANCE.pvn(ServerPlayer, NPCEntity)",
                    "scope", "Fixture-owned implementation of the public pinned API; not a built-in restored MoLang function or production feature"));
        });
    }

    @Override public String getType() { return TYPE; }

    @Override
    public boolean interact(NPCEntity npc, ServerPlayer player) {
        require(ENABLED && "true".equals(System.getenv("GITHUB_ACTIONS")), "Trainer binding is disabled");
        require("trainer-forfeit".equals(System.getenv("CRMP_CASE")), "Wrong disposable case");
        require(npc.getNpc().getId().toString().equals("crmp_ci:trainer"), "Not the disposable NPC class");
        require(player.getGameProfile().getName().equals("CRMPBattle"), "Not the synthetic fixture participant");
        require(player.distanceToSqr(npc) < 16, "NPC interaction is out of ordinary reach");
        require(invocations == 0, "Duplicate trainer interaction");
        require(BattleRegistry.getBattleByParticipatingPlayerId(player.getUUID()) == null, "Player already in a battle");
        var stack = Arrays.stream(Thread.currentThread().getStackTrace())
                .filter(frame -> frame.getClassName().startsWith("net.minecraft.")
                        || frame.getClassName().startsWith("com.cobblemon.")
                        || frame.getClassName().equals(TrainerInteraction.class.getName()))
                .limit(32).map(frame -> frame.getClassName() + "." + frame.getMethodName()).toList();
        boolean viaNpc = stack.stream().anyMatch(frame -> frame.equals(NPCEntity.class.getName() + ".mobInteract"));
        boolean viaPacket = stack.stream().anyMatch(frame -> frame.startsWith("net.minecraft.server.network.ServerGamePacketListenerImpl"));
        require(viaNpc && viaPacket, "NPC binding must be reached by normal client interaction packet dispatch");
        invocations++;
        var result = BattleBuilder.INSTANCE.pvn(player, npc);
        require(result instanceof SuccessfulBattleStart, "Native NPC battle builder rejected the disposable party: " + result.getClass().getName());
        var battle = ((SuccessfulBattleStart) result).getBattle();
        require(battle.isPvN() && !battle.isPvP() && !battle.isPvW(), "Builder did not create a genuine player-versus-NPC battle");
        require(BattleRegistry.getBattleByParticipatingPlayerId(player.getUUID()) == battle, "Native registry identity differs");
        write("trainer-binding-invoked", Map.of(
                "success", true, "invocations", invocations, "battleId", battle.getBattleId().toString(),
                "npcEntityId", npc.getId(), "npcClass", npc.getNpc().getId().toString(),
                "npcEntityClass", npc.getClass().getName(), "nativeNpcInteraction", viaNpc,
                "nativeClientPacketDispatch", viaPacket, "dispatchStack", stack,
                "battleType", "PvN"));
        return true;
    }

    // The fixture type has no configurable fields. Both sides register this
    // same public no-argument class before NPC datapack load and network sync.
    @Override public void encode(RegistryFriendlyByteBuf buffer) { }
    @Override public void decode(RegistryFriendlyByteBuf buffer) { }
    @Override public void writeToNBT(CompoundTag tag) { }
    @Override public void readFromNBT(CompoundTag tag) { }
    @Override public boolean isDifferentTo(NPCInteractConfiguration other) { return !(other instanceof TrainerInteraction); }

    private static String version(String id) {
        return ModList.get().getModContainerById(id).orElseThrow().getModInfo().getVersion().toString();
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
    private static void write(String name, Map<String, Object> fields) {
        try {
            var record = new LinkedHashMap<String, Object>(fields);
            record.put("sourceCommit", System.getenv("CRMP_BATTLE_JAR_SOURCE_COMMIT"));
            record.put("jarSha256", System.getenv("CRMP_BATTLE_JAR_SHA256"));
            record.put("harnessCommit", System.getenv("GITHUB_SHA"));
            record.put("runId", System.getenv("GITHUB_RUN_ID"));
            record.put("runAttempt", System.getenv("GITHUB_RUN_ATTEMPT"));
            record.put("screenshot", null);
            record.put("visualScope", "Public API registration/callback and authoritative battle identity; no screenshot");
            Files.createDirectories(OUT);
            Files.writeString(OUT.resolve(name + ".json"), new GsonBuilder().setPrettyPrinting().create().toJson(record) + "\n");
        } catch (Exception failure) { throw new IllegalStateException("Cannot preserve NPC binding evidence", failure); }
    }
}
