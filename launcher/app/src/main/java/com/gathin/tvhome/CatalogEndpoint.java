package com.gathin.tvhome;

import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Locale;

/** Redirects stay within the selected public catalog or artwork service. */
final class CatalogEndpoint {
    interface HostResolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    static boolean tmdbApi(URI uri) {
        return "https".equals(uri.getScheme()) && "api.themoviedb.org".equals(uri.getHost())
                && uri.getPort() == -1 && uri.getUserInfo() == null && uri.getRawFragment() == null
                && uri.getPath().matches("/3/(discover/(movie|tv)|(movie|tv)/[1-9][0-9]*)");
    }
    static boolean publicCinemeta(URI uri) {
        return publicHttps(uri)
                && ("v3-cinemeta.strem.io".equals(uri.getHost()) || "cinemeta-catalogs.strem.io".equals(uri.getHost()));
    }

    static boolean publicPoster(URI uri) {
        return publicHttps(uri)
                && ("images.metahub.space".equals(uri.getHost()) || "live.metahub.space".equals(uri.getHost()));
    }

    static boolean addonHttps(URI uri) {
        if (uri == null || !"https".equals(uri.getScheme())) return false;
        String host = uri.getHost();
        if (host == null || host.isEmpty()) return false;
        int port = uri.getPort();
        if (port != -1 && port != 443) return false;
        if (uri.getUserInfo() != null || uri.getRawUserInfo() != null || uri.getRawFragment() != null) return false;
        return isPublicHostSyntax(host);
    }

    static boolean publicAddonHttps(URI uri) {
        return publicAddonHttps(uri, InetAddress::getAllByName);
    }

    static boolean publicAddonHttps(URI uri, HostResolver resolver) {
        if (!addonHttps(uri) || resolver == null) return false;
        String host = stripBrackets(uri.getHost());
        if (host.isEmpty()) return false;
        try {
            InetAddress[] addresses = resolver.resolve(host);
            if (addresses == null || addresses.length == 0) return false;
            for (InetAddress address : addresses) {
                if (!isPublicAddress(address)) return false;
            }
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    static boolean isPublicAddress(InetAddress address) {
        if (address == null) return false;
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        if (bytes == null) return false;
        if (bytes.length == 4) {
            return isPublicIpv4(bytes, 0);
        }
        if (bytes.length == 16) {
            int b0 = bytes[0] & 0xFF;
            int b1 = bytes[1] & 0xFF;
            // Unique local addresses fc00::/7 (RFC 4193)
            if ((b0 & 0xFE) == 0xFC) return false;
            // Link-local fe80::/10 and site-local fec0::/10
            if (b0 == 0xFE && (b1 & 0xC0) != 0) return false;
            // Multicast ff00::/8
            if (b0 == 0xFF) return false;
            // Unspecified/loopback/deprecated IPv4-compatible ::/96
            boolean first12Zero = true;
            for (int i = 0; i < 12; i++) {
                if (bytes[i] != 0) { first12Zero = false; break; }
            }
            if (first12Zero) return false;
            // IPv4-mapped IPv6 ::ffff:0:0/96
            boolean ipv4Mapped = true;
            for (int i = 0; i < 10; i++) {
                if (bytes[i] != 0) { ipv4Mapped = false; break; }
            }
            if (ipv4Mapped && (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF) {
                return isPublicIpv4(bytes, 12);
            }
            // NAT64 64:ff9b::/96 and local-use 64:ff9b:1::/48
            if (b0 == 0x00 && b1 == 0x64 && (bytes[2] & 0xFF) == 0xFF && (bytes[3] & 0xFF) == 0x9B) {
                if ((bytes[4] & 0xFF) == 0x00 && (bytes[5] & 0xFF) == 0x01) return false;
                boolean nat64WellKnown = true;
                for (int i = 4; i < 12; i++) {
                    if (bytes[i] != 0) { nat64WellKnown = false; break; }
                }
                if (nat64WellKnown) return isPublicIpv4(bytes, 12);
            }
            // Discard-only 100::/64
            if (b0 == 0x01 && b1 == 0x00) {
                boolean restZero = true;
                for (int i = 2; i < 8; i++) {
                    if (bytes[i] != 0) { restZero = false; break; }
                }
                if (restZero) return false;
            }
            return true;
        }
        return false;
    }

    private static boolean isPublicIpv4(byte[] bytes, int offset) {
        int b0 = bytes[offset] & 0xFF;
        int b1 = bytes[offset + 1] & 0xFF;
        // 0.0.0.0/8 ("this" network)
        if (b0 == 0) return false;
        // 10.0.0.0/8 (RFC 1918)
        if (b0 == 10) return false;
        // 100.64.0.0/10 (CGNAT / Shared Address Space, RFC 6598)
        if (b0 == 100 && (b1 & 0xC0) == 64) return false;
        // 127.0.0.0/8 (Loopback)
        if (b0 == 127) return false;
        // 169.254.0.0/16 (Link-local)
        if (b0 == 169 && b1 == 254) return false;
        // 172.16.0.0/12 (RFC 1918)
        if (b0 == 172 && (b1 & 0xF0) == 16) return false;
        // 192.168.0.0/16 (RFC 1918)
        if (b0 == 192 && b1 == 168) return false;
        // 224.0.0.0/4 (Multicast) and 240.0.0.0/4 (Reserved / Broadcast)
        if (b0 >= 224) return false;
        return true;
    }

    private static boolean isPublicHostSyntax(String rawHost) {
        if (rawHost.startsWith("[") || rawHost.endsWith("]")) {
            if (!(rawHost.startsWith("[") && rawHost.endsWith("]"))) return false;
            String inner = rawHost.substring(1, rawHost.length() - 1);
            if (inner.isEmpty() || !inner.matches("[0-9A-Fa-f:.]+")) return false;
            try {
                // Bracketed IPv6 literal with validated hex/colon/dot characters never triggers DNS.
                return isPublicAddress(InetAddress.getByName(rawHost));
            } catch (Exception ignored) {
                return false;
            }
        }
        String normalized = rawHost.toLowerCase(Locale.ROOT);
        while (normalized.endsWith(".")) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        if (normalized.isEmpty()) return false;
        if ("localhost".equals(normalized) || normalized.endsWith(".localhost")
                || normalized.endsWith(".local") || normalized.endsWith(".internal")
                || normalized.endsWith(".home.arpa")) {
            return false;
        }
        String[] labels = normalized.split("\\.", -1);
        boolean allNumeric = true;
        for (String label : labels) {
            if (label.isEmpty()) return false;
            if (!isNumericIpv4Label(label)) {
                allNumeric = false;
                break;
            }
        }
        if (allNumeric) {
            if (labels.length != 4) return false;
            byte[] ipv4 = new byte[4];
            for (int i = 0; i < 4; i++) {
                String label = labels[i];
                if (!label.matches("[0-9]+") || (label.length() > 1 && label.startsWith("0"))) return false;
                int octet = Integer.parseInt(label);
                if (octet < 0 || octet > 255) return false;
                ipv4[i] = (byte) octet;
            }
            try {
                return isPublicAddress(InetAddress.getByAddress(ipv4));
            } catch (Exception ignored) {
                return false;
            }
        }
        return true;
    }

    private static boolean isNumericIpv4Label(String label) {
        if (label.matches("[0-9]+")) return true;
        return label.startsWith("0x") && label.length() > 2 && label.substring(2).matches("[0-9a-f]+");
    }

    private static String stripBrackets(String host) {
        if (host == null) return "";
        if (host.startsWith("[") && host.endsWith("]") && host.length() > 2) {
            return host.substring(1, host.length() - 1);
        }
        return host;
    }

    private static boolean publicHttps(URI uri) {
        return "https".equals(uri.getScheme()) && uri.getPort() == -1 && uri.getUserInfo() == null
                && uri.getRawQuery() == null && uri.getRawFragment() == null
                && uri.getHost() != null;
    }
}
