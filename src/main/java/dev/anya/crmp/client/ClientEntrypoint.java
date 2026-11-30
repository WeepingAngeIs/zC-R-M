package dev.anya.crmp.client;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

/** This entry point is never loaded on a dedicated server. */
@Mod(value = "crmp", dist = Dist.CLIENT)
public final class ClientEntrypoint {
    public ClientEntrypoint(IEventBus modBus) {
        ClientRuntime.initialize();
        modBus.addListener(AudioResourcePacks::register);
        NeoForge.EVENT_BUS.addListener(ClientRuntime::tick);
        NeoForge.EVENT_BUS.addListener(ClientRuntime::onSound);
        NeoForge.EVENT_BUS.addListener(ClientRuntime::onDisconnect);
        NeoForge.EVENT_BUS.addListener(ClientRuntime::registerCommands);
    }
}
