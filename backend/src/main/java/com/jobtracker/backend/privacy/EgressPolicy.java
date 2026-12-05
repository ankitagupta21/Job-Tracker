package com.jobtracker.backend.privacy;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Decides which servers the backend may connect to. Every HTTP client in the app asks
 * {@link #check(URI)} before opening a connection, so email contents can only go to:
 * <ul>
 *   <li>Google's Gmail and OAuth APIs, over HTTPS (to read email and refresh tokens);</li>
 *   <li>the configured Ollama server, which must be on this machine or the local network
 *       unless the user explicitly allows a remote one.</li>
 * </ul>
 * Anything else is refused and logged (host only, never content).
 *
 * <p>Limits: this covers the app's own HTTP clients. It cannot stop a library that opens
 * sockets by itself; that would need network-level isolation. NetworkAccessArchTest keeps
 * the app's own network code confined to the classes that use this policy.
 */
@Component
@Slf4j
public class EgressPolicy {

    /** The only Google hosts the backend talks to. accounts.google.com is used by the browser only. */
    static final Set<String> GOOGLE_HOSTS = Set.of("gmail.googleapis.com", "oauth2.googleapis.com");

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    private final URI ollamaOrigin;

    public EgressPolicy(@Value("${ollama.base-url}") String ollamaBaseUrl,
                        @Value("${privacy.allow-remote-ollama:false}") boolean allowRemoteOllama) {
        URI ollama = URI.create(ollamaBaseUrl);
        String scheme = ollama.getScheme() == null ? "" : ollama.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https") || ollama.getHost() == null) {
            throw new IllegalStateException("ollama.base-url must be an http(s) URL, got: " + ollamaBaseUrl);
        }
        if (!isLocalHost(ollama.getHost())) {
            if (!allowRemoteOllama) {
                // Refusing to start is deliberate: silently sending email contents to another
                // server, or silently turning AI off, would both be worse.
                throw new IllegalStateException("ollama.base-url points to a remote server ("
                        + ollama.getHost() + "). Email contents would leave this machine. "
                        + "Set privacy.allow-remote-ollama=true (ALLOW_REMOTE_OLLAMA=true) "
                        + "only if you trust that server.");
            }
            log.warn("Remote Ollama allowed by configuration: email contents will be sent to {}",
                    ollama.getHost());
        }
        this.ollamaOrigin = ollama;
    }

    /** @throws BlockedEgressException if the URL is not on the allowlist. */
    public void check(URI uri) throws BlockedEgressException {
        if (!isAllowed(uri)) {
            String host = uri == null ? null : uri.getHost();
            log.warn("Blocked outgoing connection to {} (not on the allowlist)", host);
            throw new BlockedEgressException("Outgoing connection to " + host
                    + " blocked: not on the privacy allowlist");
        }
    }

    public boolean isAllowed(URI uri) {
        if (uri == null || uri.getHost() == null || uri.getScheme() == null) {
            return false;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        String host = uri.getHost().toLowerCase(Locale.ROOT);

        if (GOOGLE_HOSTS.contains(host)) {
            return scheme.equals("https") && port(uri) == 443;
        }
        return scheme.equals(ollamaOrigin.getScheme().toLowerCase(Locale.ROOT))
                && host.equals(ollamaOrigin.getHost().toLowerCase(Locale.ROOT))
                && port(uri) == port(ollamaOrigin);
    }

    /**
     * True for addresses on this machine or the local network: localhost, Docker's
     * host.docker.internal, single-label names (Docker service names such as "ollama", or
     * LAN machine names), *.local names, and loopback / private / link-local IP addresses.
     * Names are never looked up in DNS here.
     */
    static boolean isLocalHost(String host) {
        String h = host.toLowerCase(Locale.ROOT);
        if (h.startsWith("[") && h.endsWith("]")) {
            h = h.substring(1, h.length() - 1); // IPv6 literal in a URL
        }
        if (h.equals("localhost") || h.equals("host.docker.internal") || h.endsWith(".local")) {
            return true;
        }
        boolean ipLiteral = IPV4.matcher(h).matches() || h.contains(":");
        if (ipLiteral) {
            try {
                InetAddress address = InetAddress.getByName(h); // a literal: no DNS lookup
                return address.isLoopbackAddress() || address.isSiteLocalAddress()
                        || address.isLinkLocalAddress() || isUniqueLocalIpv6(address);
            } catch (UnknownHostException e) {
                return false;
            }
        }
        return !h.contains(".") && !h.isBlank();
    }

    private static boolean isUniqueLocalIpv6(InetAddress address) {
        byte[] bytes = address.getAddress();
        return bytes.length == 16 && (bytes[0] & 0xfe) == 0xfc; // fc00::/7
    }

    private static int port(URI uri) {
        if (uri.getPort() != -1) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
    }
}
