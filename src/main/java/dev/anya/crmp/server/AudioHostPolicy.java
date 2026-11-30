package dev.anya.crmp.server;

import com.google.gson.JsonParser;
import dev.anya.crmp.core.Preset;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Authorizes server-admin audio manifests; no HTTP requests are made by the server. */
public record AudioHostPolicy(Set<String> allowedAudioHosts) {
    public static final String DEFAULT_JSON = "{\n  \"allowedAudioHosts\": []\n}\n";

    public AudioHostPolicy {
        allowedAudioHosts = Set.copyOf(allowedAudioHosts);
    }

    public static AudioHostPolicy parse(String json) {
        try {
            var object = JsonParser.parseString(json).getAsJsonObject();
            if (!object.keySet().equals(Set.of("allowedAudioHosts"))) {
                throw new IllegalArgumentException("Audio policy must contain only allowedAudioHosts");
            }
            var list = object.getAsJsonArray("allowedAudioHosts");
            if (list.size() > 32) {
                throw new IllegalArgumentException("Audio policy permits at most 32 exact hostnames");
            }
            Set<String> hosts = new HashSet<>();
            for (var value : list) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
                    throw new IllegalArgumentException("allowedAudioHosts entries must be strings");
                }
                String host = value.getAsString().toLowerCase(Locale.ROOT);
                validateHostname(host);
                if (!hosts.add(host)) {
                    throw new IllegalArgumentException("Duplicate audio host: " + host);
                }
            }
            return new AudioHostPolicy(hosts);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid audio host policy: " + e.getMessage(), e);
        }
    }

    public void validate(Preset.AudioBundle bundle) throws IOException {
        if (bundle == null) return;
        URI uri = checkedUri(bundle.url());
        // This method is only called on the bounded IO executor, never a server tick.
        InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
        if (addresses.length == 0) throw new IOException("Audio host has no DNS addresses");
        for (InetAddress address : addresses) {
            if (!isPublicAddress(address)) {
                throw new IllegalArgumentException("Audio host resolves to a local/private/reserved address");
            }
        }
    }

    public URI checkedUri(String value) {
        URI uri;
        try {
            uri = URI.create(value);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Audio URL must be a valid HTTPS URL", e);
        }
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null
                || uri.getRawUserInfo() != null || uri.getFragment() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)) {
            throw new IllegalArgumentException("Audio URL requires HTTPS, port 443, no credentials or fragment");
        }
        host = host.toLowerCase(Locale.ROOT);
        validateHostname(host);
        if (!allowedAudioHosts.contains(host)) {
            throw new IllegalArgumentException("Audio host '" + host
                    + "' is not listed in config/crmp/allowed-audio-hosts.json");
        }
        return uri;
    }

    private static void validateHostname(String host) {
        if (host.length() > 253 || !host.matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?")
                || !host.contains(".") || host.contains("..") || host.matches("[0-9.]+")
                || host.endsWith(".localhost") || host.endsWith(".local")
                || host.endsWith(".internal") || host.endsWith(".test") || host.endsWith(".invalid")) {
            throw new IllegalArgumentException("Use an exact public DNS hostname (no URL, wildcard, or private host): " + host);
        }
        for (String label : host.split("\\.")) {
            if (label.length() > 63 || label.startsWith("-") || label.endsWith("-")) {
                throw new IllegalArgumentException("Malformed audio hostname: " + host);
            }
        }
    }

    public static boolean isPublicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) return false;
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) {
            int a = bytes[0] & 255, b = bytes[1] & 255, c = bytes[2] & 255;
            return !(a == 0 || a == 127 || a >= 224 || (a == 100 && b >= 64 && b <= 127)
                    || (a == 169 && b == 254) || (a == 192 && b == 0)
                    || (a == 192 && b == 0 && c == 2) || (a == 198 && (b == 18 || b == 19))
                    || (a == 198 && b == 51 && c == 100) || (a == 203 && b == 0 && c == 113));
        }
        if (bytes.length == 16) {
            int first = bytes[0] & 255;
            // Only globally routed unicast 2000::/3; also exclude documentation 2001:db8::/32.
            return (first & 0xe0) == 0x20
                    && !((bytes[0] & 255) == 0x20 && (bytes[1] & 255) == 0x01
                    && (bytes[2] & 255) == 0x0d && (bytes[3] & 255) == 0xb8);
        }
        return false;
    }
}
