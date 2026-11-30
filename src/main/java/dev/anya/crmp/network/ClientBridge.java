package dev.anya.crmp.network;

import java.util.Objects;
import java.util.function.BiConsumer;

/** Dedicated-server-safe boundary: this class never links a client class. */
public final class ClientBridge {
    private static volatile BiConsumer<String, String> receiver = (json, digest) -> {};

    private ClientBridge() {}

    public static void setReceiver(BiConsumer<String, String> next) {
        receiver = Objects.requireNonNull(next);
    }

    public static void receive(String json, String digest) {
        receiver.accept(json, digest);
    }
}
