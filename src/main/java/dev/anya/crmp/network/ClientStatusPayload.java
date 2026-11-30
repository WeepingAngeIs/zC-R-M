package dev.anya.crmp.network;

import java.util.Set;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Diagnostics only. A client report cannot alter rules, paths, URLs or server state. */
public record ClientStatusPayload(String digest, String status, String detail) implements CustomPacketPayload {
    public static final Type<ClientStatusPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("crmp", "status"));
    public static final StreamCodec<RegistryFriendlyByteBuf, ClientStatusPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public ClientStatusPayload decode(RegistryFriendlyByteBuf buffer) {
            return new ClientStatusPayload(buffer.readUtf(64), buffer.readUtf(16), buffer.readUtf(256));
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, ClientStatusPayload payload) {
            buffer.writeUtf(payload.digest(), 64);
            buffer.writeUtf(payload.status(), 16);
            buffer.writeUtf(payload.detail(), 256);
        }
    };

    public ClientStatusPayload {
        if (digest == null || !digest.matches("[0-9a-f]{64}")
                || !Set.of("ready", "staging", "failed").contains(status)
                || detail == null || detail.length() > 256) {
            throw new IllegalArgumentException("Invalid CRMP status report");
        }
        detail = detail.replaceAll("[\\p{Cntrl}§]", " ");
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
