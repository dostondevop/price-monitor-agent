package uz.pricemonitor.fetch;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Set;

/** SSRF guard: scheme/port checks and rejection of private, loopback, link-local, CGNAT and reserved addresses. */
public final class NetGuard {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(NetGuard.class);

    private NetGuard() {}

    public static class UnsafeUrlException extends Exception {
        public UnsafeUrlException(String msg) { super(msg); }
    }

    /** The host could not be resolved right now: a network problem (retry later), not an unsafe link. */
    public static final class UnresolvedHostException extends UnsafeUrlException {
        public UnresolvedHostException(String host) { super("DNS lookup failed for " + host); }
    }

    /** Validates the URL and every address its host resolves to. */
    public static URI check(String url, Set<Integer> allowedPorts) throws UnsafeUrlException {
        URI u;
        try {
            u = new URI(url);
        } catch (Exception e) {
            throw new UnsafeUrlException("bad url");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) throw new UnsafeUrlException("scheme not allowed: " + scheme);
        if (u.getHost() == null || u.getHost().isBlank()) throw new UnsafeUrlException("no host");
        if (u.getRawUserInfo() != null) throw new UnsafeUrlException("userinfo not allowed");
        int port = u.getPort();
        if (port != -1 && port != 80 && port != 443 && !allowedPorts.contains(port)) {
            throw new UnsafeUrlException("port not allowed: " + port);
        }
        InetAddress[] addrs;
        long t0 = System.nanoTime();
        try {
            addrs = InetAddress.getAllByName(u.getHost());
        } catch (UnknownHostException e) {
            log.warn("DNS lookup failed for {} after {} ms", u.getHost(), (System.nanoTime() - t0) / 1_000_000);
            throw new UnresolvedHostException(u.getHost());
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (ms > 3000) {
            log.warn("Slow DNS: resolving {} took {} ms. This PC's DNS server is slow - consider 1.1.1.1 / 8.8.8.8 in "
                    + "Windows network settings. (Answers are cached for 6 h.)", u.getHost(), ms);
        }
        for (InetAddress a : addrs) {
            if (isUnsafe(a)) throw new UnsafeUrlException("address not allowed");
        }
        return u;
    }

    public static boolean isUnsafe(InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return true;
        byte[] b = a.getAddress();
        if (a instanceof Inet4Address) return unsafeV4(b);
        if (a instanceof Inet6Address) {
            // IPv4-mapped ::ffff:a.b.c.d
            boolean mapped = true;
            for (int i = 0; i < 10; i++) if (b[i] != 0) { mapped = false; break; }
            if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
                return unsafeV4(new byte[]{b[12], b[13], b[14], b[15]});
            }
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
            if ((b0 & 0xfe) == 0xfc) return true;                         // fc00::/7 unique local
            if (b0 == 0xfe && (b1 & 0xc0) == 0x80) return true;           // fe80::/10 link local
            if (b0 == 0xfe && (b1 & 0xc0) == 0xc0) return true;           // fec0::/10 site local (deprecated)
            if (b0 == 0xff) return true;                                  // multicast
            if (b0 == 0x20 && b1 == 0x01 && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8) return true; // 2001:db8::/32
            if (b0 == 0x00 && b1 == 0x64 && (b[2] & 0xff) == 0xff && (b[3] & 0xff) == 0x9b) return true; // 64:ff9b::/96 NAT64
            if (b0 == 0x01 && b1 == 0x00) return true;                    // 100::/64 discard
            boolean allZeroPrefix = true;                                 // ::/96 (compat / unspecified)
            for (int i = 0; i < 12; i++) if (b[i] != 0) { allZeroPrefix = false; break; }
            return allZeroPrefix;
        }
        return true;
    }

    private static boolean unsafeV4(byte[] b) {
        int a0 = b[0] & 0xff, a1 = b[1] & 0xff, a2 = b[2] & 0xff;
        if (a0 == 0 || a0 == 10 || a0 == 127) return true;
        if (a0 == 100 && a1 >= 64 && a1 <= 127) return true;    // 100.64/10 CGNAT
        if (a0 == 169 && a1 == 254) return true;
        if (a0 == 172 && a1 >= 16 && a1 <= 31) return true;
        if (a0 == 192 && a1 == 168) return true;
        if (a0 == 192 && a1 == 0 && (a2 == 0 || a2 == 2)) return true;
        if (a0 == 192 && a1 == 88 && a2 == 99) return true;
        if (a0 == 198 && (a1 == 18 || a1 == 19)) return true;
        if (a0 == 198 && a1 == 51 && a2 == 100) return true;
        if (a0 == 203 && a1 == 0 && a2 == 113) return true;
        return a0 >= 224;                                       // multicast + reserved + broadcast
    }
}
