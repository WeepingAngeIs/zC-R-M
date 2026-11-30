package dev.anya.crmp.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackSelectionConfig;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.Pack;
import net.minecraft.server.packs.repository.PackSource;
import net.neoforged.neoforge.event.AddPackFindersEvent;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

final class AudioResourcePacks {
    private static final String ID = "crmp/verified_audio";
    private static volatile Path directory;
    private static long reloads;
    private AudioResourcePacks() {}

    static void register(AddPackFindersEvent event) {
        if (event.getPackType() != PackType.CLIENT_RESOURCES) return;
        event.addRepositorySource(consumer -> {
            Path current = directory;
            if (current == null) return;
            Pack pack = Pack.readMetaAndCreate(
                    new PackLocationInfo(ID, Component.literal("CRMP verified audio"), PackSource.BUILT_IN, Optional.empty()),
                    new PathPackResources.PathResourcesSupplier(current), PackType.CLIENT_RESOURCES,
                    new PackSelectionConfig(true, Pack.Position.TOP, false));
            if (pack != null) consumer.accept(pack);
        });
    }

    static Path directory() { return directory; }
    static long reloads() { return reloads; }

    /** Called on the client thread. The vanilla reload future defines the resource commit boundary. */
    static CompletableFuture<Void> reload(Path candidate) {
        reloads++;
        try {
            Minecraft minecraft = Minecraft.getInstance();
            var repository = minecraft.getResourcePackRepository();
            var selection = new ArrayList<>(repository.getSelectedIds());
            selection.remove(ID);
            directory = candidate;
            repository.reload();
            if (candidate != null) selection.add(ID);
            repository.setSelected(selection);
            return minecraft.reloadResourcePacks();
        } catch (RuntimeException error) {
            return CompletableFuture.failedFuture(error);
        }
    }
}
