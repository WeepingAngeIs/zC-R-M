package dev.anya.crmp.client;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Minimal, bounded HTTPS GET, pinned to the vetted DNS answer. Redirects are never followed. */
final class PinnedHttps {
    private PinnedHttps() {}

    static AudioCache.Body open(URI uri) throws IOException {
        validateUri(uri);
        InetAddress[] addresses = InetAddress.getAllByName(uri.getHost());
        if (addresses.length == 0) throw new IOException("Audio hostname has no address");
        for (InetAddress address : addresses) validateAddress(address);
        Socket raw = new Socket();
        try {
            raw.connect(new InetSocketAddress(addresses[0], 443), 10_000);
            raw.setSoTimeout(15_000);
            SSLSocket tls = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(raw, uri.getHost(), 443, true);
            SSLParameters parameters = tls.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS");
            parameters.setServerNames(List.of(new SNIHostName(uri.getHost())));
            tls.setSSLParameters(parameters);
            tls.setSoTimeout(15_000);
            tls.startHandshake();
            String path = uri.getRawPath();
            if (path == null || path.isEmpty()) path = "/";
            if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
            String request = "GET " + path + " HTTP/1.1\r\nHost: " + uri.getHost()
                    + "\r\nUser-Agent: CRMP/0.1\r\nAccept: application/zip\r\nAccept-Encoding: identity\r\nConnection: close\r\n\r\n";
            tls.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            tls.getOutputStream().flush();
            BufferedInputStream in = new BufferedInputStream(tls.getInputStream(), 8192);
            int[] budget = {32768};
            String status = line(in, budget);
            if (!status.matches("HTTP/1\\.[01] 200(?: .*)?")) throw new IOException("Audio host did not return HTTP 200 (redirects are disabled)");
            Map<String, String> headers = new HashMap<>();
            for (int count = 0; ; count++) {
                if (count > 100) throw new IOException("Too many HTTP headers");
                String row = line(in, budget);
                if (row.isEmpty()) break;
                int split = row.indexOf(':');
                if (split < 1 || Character.isWhitespace(row.charAt(0))) throw new IOException("Malformed HTTP header");
                String key = row.substring(0, split).toLowerCase(Locale.ROOT);
                if (headers.putIfAbsent(key, row.substring(split + 1).trim()) != null)
                    throw new IOException("Duplicate HTTP header: " + key);
            }
            if (headers.containsKey("transfer-encoding")) throw new IOException("Audio host must serve a fixed Content-Length; chunked responses are unsupported");
            if (!headers.getOrDefault("content-encoding", "identity").equalsIgnoreCase("identity"))
                throw new IOException("Compressed HTTP transfer encoding is unsupported");
            long length;
            try { length = Long.parseLong(headers.getOrDefault("content-length", "-1")); }
            catch (NumberFormatException e) { throw new IOException("Invalid audio Content-Length", e); }
            if (length < 1 || length > AudioCache.MAX_DOWNLOAD) throw new IOException("Audio response exceeds size limit or omits Content-Length");
            return new AudioCache.Body(in, length, tls);
        } catch (IOException | RuntimeException failure) {
            try { raw.close(); } catch (IOException ignored) {}
            throw failure;
        }
    }

    static void validateUri(URI uri) throws IOException {
        String host = uri.getHost();
        if (!"https".equalsIgnoreCase(uri.getScheme()) || host == null || host.isBlank()
                || uri.getUserInfo() != null || uri.getFragment() != null || (uri.getPort() != -1 && uri.getPort() != 443)
                || host.contains(":") || host.matches("[0-9.]+") || !host.matches("[A-Za-z0-9.-]+")
                || host.endsWith(".") || host.equalsIgnoreCase("localhost") || host.toLowerCase(Locale.ROOT).endsWith(".localhost"))
            throw new IOException("Audio URL must use a public DNS hostname over HTTPS port 443, without credentials or fragment");
        String lower = host.toLowerCase(Locale.ROOT);
        if (host.length() > 253 || !host.contains(".") || host.contains("..") || lower.endsWith(".local")
                || lower.endsWith(".internal") || lower.endsWith(".test") || lower.endsWith(".invalid"))
            throw new IOException("Audio URL must use an exact public DNS hostname");
        for (String label : host.split("\\.")) {
            if (label.length() > 63 || label.startsWith("-") || label.endsWith("-")) throw new IOException("Malformed audio hostname");
        }
        String raw = uri.toASCIIString();
        if (raw.length() > 2048 || raw.indexOf('\r') >= 0 || raw.indexOf('\n') >= 0)
            throw new IOException("Audio URL is too long or invalid");
    }

    static void validateAddress(InetAddress address) throws IOException {
        byte[] b = address.getAddress();
        boolean forbidden = address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress();
        if (b.length == 4) {
            int a = b[0] & 255, c = b[1] & 255, d = b[2] & 255;
            forbidden |= a == 0 || a >= 224 || a == 127 || a == 10 || (a == 100 && c >= 64 && c <= 127)
                    || (a == 169 && c == 254) || (a == 172 && c >= 16 && c <= 31) || (a == 192 && c == 168)
                    || (a == 192 && c == 0) || (a == 198 && (c == 18 || c == 19))
                    || (a == 198 && c == 51 && d == 100) || (a == 203 && c == 0 && d == 113);
        } else if (b.length == 16) {
            // Only global 2000::/3 unicast; omit documentation 2001:db8::/32.
            forbidden |= (b[0] & 0xe0) != 0x20
                    || ((b[0] & 255) == 0x20 && (b[1] & 255) == 0x01 && (b[2] & 255) == 0x0d && (b[3] & 255) == 0xb8);
        } else forbidden = true;
        if (forbidden) throw new IOException("Audio hostname resolves to a private/reserved address");
    }

    private static String line(InputStream in, int[] budget) throws IOException {
        StringBuilder value = new StringBuilder();
        for (;;) {
            if (--budget[0] < 0) throw new IOException("HTTP header limit exceeded");
            int b = in.read();
            if (b < 0) throw new IOException("Truncated HTTP headers");
            if (b == '\n') {
                int n = value.length();
                if (n == 0 || value.charAt(n - 1) != '\r') throw new IOException("Malformed HTTP line ending");
                return value.substring(0, n - 1);
            }
            if (b > 127 || (b < 32 && b != '\r' && b != '\t')) throw new IOException("Invalid HTTP header character");
            value.append((char) b);
        }
    }
}
