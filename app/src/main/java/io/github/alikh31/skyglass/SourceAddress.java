package io.github.alikh31.skyglass;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;

/**
 * Where a remote source lives: {@code ws://host:port/path?code=1234&name=Title}. Also accepted:
 * {@code skyglass://host:port/...} (QR codes) and a bare {@code host:port}.
 */
final class SourceAddress {
    final URI uri;
    final String code;
    final String name;

    private SourceAddress(URI uri, String code, String name) {
        this.uri = uri;
        this.code = code;
        this.name = name;
    }

    static SourceAddress parse(String text) throws IllegalArgumentException {
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) throw new IllegalArgumentException("empty address");
        if (t.startsWith("skyglass://")) t = "ws://" + t.substring("skyglass://".length());
        else if (!t.contains("://")) t = "ws://" + t;
        URI u;
        try {
            u = new URI(t);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("not a valid address");
        }
        if (!"ws".equals(u.getScheme())) throw new IllegalArgumentException("only ws:// sources are supported");
        if (u.getHost() == null) throw new IllegalArgumentException("address needs a host");
        if (u.getPort() <= 0) throw new IllegalArgumentException("address needs a port, e.g. host:8791");
        String code = "", name = null;
        if (u.getRawQuery() != null) {
            for (String kv : u.getRawQuery().split("&")) {
                int eq = kv.indexOf('=');
                if (eq < 0) continue;
                String k = kv.substring(0, eq), v = decode(kv.substring(eq + 1));
                if (k.equals("code")) code = v;
                else if (k.equals("name")) name = v;
            }
        }
        return new SourceAddress(u, code, name != null && !name.isEmpty() ? name : u.getHost() + ":" + u.getPort());
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (java.io.UnsupportedEncodingException | IllegalArgumentException e) {
            return s;
        }
    }

    /** Same-network addresses only: private IPv4 ranges, link-local, loopback, IPv6 unique-local. */
    static boolean isLocalNetwork(InetAddress a) {
        if (a.isSiteLocalAddress() || a.isLinkLocalAddress() || a.isLoopbackAddress()) return true;
        return a instanceof Inet6Address && (a.getAddress()[0] & 0xfe) == 0xfc;
    }

    /** Two addresses are the same source when host and port match (code and name may change). */
    boolean sameSource(SourceAddress o) {
        return uri.getHost().equalsIgnoreCase(o.uri.getHost()) && uri.getPort() == o.uri.getPort();
    }

    @Override public String toString() { return uri.toString(); }
}
