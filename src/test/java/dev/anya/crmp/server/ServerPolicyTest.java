package dev.anya.crmp.server;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ServerPolicyTest {
    @TempDir Path temporary;

    @Test
    void allowlistRequiresExactExplicitPublicHttpsHost() {
        AudioHostPolicy policy = AudioHostPolicy.parse("{\"allowedAudioHosts\":[\"cdn.example.com\"]}");
        assertEquals("cdn.example.com", policy.checkedUri("https://cdn.example.com/music.zip").getHost());
        assertThrows(IllegalArgumentException.class, () -> policy.checkedUri("https://other.example.com/music.zip"));
        assertThrows(IllegalArgumentException.class, () -> policy.checkedUri("http://cdn.example.com/music.zip"));
        assertThrows(IllegalArgumentException.class, () -> policy.checkedUri("https://user:password@cdn.example.com/music.zip"));
        assertThrows(IllegalArgumentException.class, () -> policy.checkedUri("https://cdn.example.com:8443/music.zip"));
        assertThrows(IllegalArgumentException.class, () -> policy.checkedUri("file:///tmp/music.zip"));
        assertThrows(IllegalArgumentException.class, () -> policy.checkedUri("https://cdn.example.com/music.zip#fragment"));
    }

    @Test
    void policyRejectsWildcardsIpAddressesAndUnknownFields() {
        for (String host : new String[]{"*.example.com", "localhost", "127.0.0.1", "10.1.1.1", "music.local", "https://cdn.example.com"}) {
            assertThrows(IllegalArgumentException.class, () -> AudioHostPolicy.parse("{\"allowedAudioHosts\":[\"" + host + "\"]}"));
        }
        assertThrows(IllegalArgumentException.class, () -> AudioHostPolicy.parse("{\"allowedAudioHosts\":[],\"allowAnything\":true}"));
        assertThrows(IllegalArgumentException.class, () -> AudioHostPolicy.parse("{\"allowedAudioHosts\":[true]}"));
        assertThrows(IllegalArgumentException.class, () -> AudioHostPolicy.parse("{\"allowedAudioHosts\":[\"cdn.example.com\",\"cdn.example.com\"]}"));
    }

    @Test
    void privateLocalAndReservedDnsAnswersAreRejected() throws Exception {
        for (String address : new String[]{"127.0.0.1", "10.0.0.2", "172.16.5.1", "192.168.1.2", "169.254.169.254",
                "100.64.0.1", "0.0.0.0", "224.0.0.1", "198.18.0.2", "192.0.2.1", "203.0.113.1", "::1", "fc00::1", "fe80::1", "2001:db8::1"}) {
            assertFalse(AudioHostPolicy.isPublicAddress(InetAddress.getByName(address)), address);
        }
        assertTrue(AudioHostPolicy.isPublicAddress(InetAddress.getByName("8.8.8.8")));
        assertTrue(AudioHostPolicy.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")));
    }

    @Test
    void importsCannotEscapeTheirDirectory() throws Exception {
        Path directory = Files.createDirectory(temporary.resolve("presets"));
        Files.writeString(directory.resolve("safe.json"), "{}");
        assertEquals("{}", SafePresetFiles.read(directory, "safe.json"));
        for (String name : new String[]{"../secret.json", "/tmp/file.json", "folder/file.json", "a..json", "file.exe", "x\\secret.json"}) {
            assertThrows(IllegalArgumentException.class, () -> SafePresetFiles.read(directory, name), name);
        }
        Path secret = temporary.resolve("secret.json");
        Files.writeString(secret, "hidden");
        Files.createSymbolicLink(directory.resolve("linked.json"), secret);
        assertThrows(java.io.IOException.class, () -> SafePresetFiles.read(directory, "linked.json"));
    }

    @Test
    void readsRejectOversizedAndMalformedUtf8WithoutChangingFiles() throws Exception {
        Path oversized = temporary.resolve("large.json");
        Files.writeString(oversized, "a".repeat(1025));
        assertThrows(java.io.IOException.class, () -> SafePresetFiles.readBounded(oversized, 1024));
        assertEquals(1025, Files.size(oversized));
        Path malformed = temporary.resolve("bad.json");
        Files.write(malformed, new byte[]{(byte) 0xc3, 0x28});
        assertThrows(java.io.IOException.class, () -> SafePresetFiles.readBounded(malformed, 1024));
    }
}
