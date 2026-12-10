package online.vastraalabs.rivet.probe.p1;

import java.net.URI;
import java.util.Locale;

final class ProbeUrls {
    private static URI parse(String value) {
        try {
            return value == null ? null : URI.create(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    static boolean isLoopback(String value) {
        URI uri = parse(value);
        return uri != null && "http".equalsIgnoreCase(uri.getScheme())
                && "127.0.0.1".equals(uri.getHost()) && uri.getUserInfo() == null
                && uri.getPort() > 0 && uri.getPort() <= 65535;
    }

    static boolean allowed(String value) {
        if ("about:blank".equals(value) || isLoopback(value)) return true;
        URI uri = parse(value);
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null || uri.getUserInfo() != null) return false;
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        String path = uri.normalize().getPath().toLowerCase(Locale.ROOT);
        // P1 visits Google's own sites, not an application's OAuth authorization endpoint.
        return !("accounts.google.com".equals(host)
                && (path.startsWith("/o/oauth2") || path.contains("/signin/oauth")));
    }

    static String origin(String value) {
        URI uri = parse(value);
        if (uri == null || uri.getHost() == null || uri.getUserInfo() != null) return "No origin";
        return uri.getScheme() + "://" + uri.getHost()
                + (uri.getPort() < 0 ? "" : ":" + uri.getPort());
    }

    private ProbeUrls() {}
}
