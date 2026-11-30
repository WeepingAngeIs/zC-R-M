package dev.anya.crmp.network;

import dev.anya.crmp.core.PresetCodec;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/** Small revision metadata only; audio is never sent over the gameplay connection. */
public record PresetSyncPayload(String json, String digest) implements CustomPacketPayload {
    public static final Type<PresetSyncPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("crmp", "preset"));
    public static final StreamCodec<RegistryFriendlyByteBuf, PresetSyncPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public PresetSyncPayload decode(RegistryFriendlyByteBuf buffer) {
            return new PresetSyncPayload(buffer.readUtf(PresetCodec.MAX_JSON_CHARS), buffer.readUtf(64));
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, PresetSyncPayload payload) {
            buffer.writeUtf(payload.json(), PresetCodec.MAX_JSON_CHARS);
            buffer.writeUtf(payload.digest(), 64);
        }
    };

    public PresetSyncPayload {
        if (json == null || json.length() > PresetCodec.MAX_JSON_CHARS) {
            throw new IllegalArgumentException("Preset payload exceeds the rule size limit");
        }
        if (digest == null || !digest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Preset payload needs a lowercase SHA-256 digest");
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
