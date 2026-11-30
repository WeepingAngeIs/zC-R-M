package dev.anya.crmp;

import dev.anya.crmp.network.ClientBridge;
import dev.anya.crmp.network.ClientStatusPayload;
import dev.anya.crmp.network.PresetSyncPayload;
import dev.anya.crmp.server.ServerPresets;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

@Mod(Crmp.MOD_ID)
public final class Crmp {
    public static final String MOD_ID = "crmp";

    public Crmp(IEventBus modBus) {
        modBus.addListener(Crmp::registerPayloads);
        NeoForge.EVENT_BUS.addListener(ServerPresets::onStarted);
        NeoForge.EVENT_BUS.addListener(ServerPresets::onStopping);
        NeoForge.EVENT_BUS.addListener(ServerPresets::onLogin);
        NeoForge.EVENT_BUS.addListener(ServerPresets::onLogout);
        NeoForge.EVENT_BUS.addListener(ServerPresets::onTick);
        NeoForge.EVENT_BUS.addListener(ServerPresets::registerCommands);
    }

    private static void registerPayloads(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
        registrar.playToClient(PresetSyncPayload.TYPE, PresetSyncPayload.STREAM_CODEC,
                (payload, context) -> ClientBridge.receive(payload.json(), payload.digest()));
        registrar.playToServer(ClientStatusPayload.TYPE, ClientStatusPayload.STREAM_CODEC,
                (payload, context) -> ServerPresets.receiveStatus(context.player(), payload));
    }
}
