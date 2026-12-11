package online.vastraalabs.rivet.probe.p6.phone.companion;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.function.Consumer;

final class PrivateOrigin implements AutoCloseable {
    static final String HOST = "127.0.0.2";
    static final int PORT = 18766;
    static final String ROOT = "/private/";
    static final String GUARD_HEADER = "X-P6-Private-Load";
    private static final String COOKIE = "p6pay";
    private final String otp, recovery, signature, payment, capability;
    private final Consumer<String> witness;
    private final ServerSocket listener;
    private volatile boolean closed;

    PrivateOrigin(String otp, String recovery, String signature, String payment, String capability,
                  Consumer<String> witness, int port) throws IOException {
        this.otp = otp;
        this.recovery = recovery;
        this.signature = signature;
        this.payment = payment;
        this.capability = capability;
        this.witness = witness;
        listener = new ServerSocket();
        try {
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(InetAddress.getByName(HOST), port), 8);
        } catch (IOException | RuntimeException error) {
            listener.close();
            throw error;
        }
        Thread t = new Thread(this::accept, "P6-private-fixture");
        t.setDaemon(true);
        t.start();
    }

    int port() { return listener.getLocalPort(); }
    static String base() { return "http://" + HOST + ":" + PORT + ROOT; }

    private void accept() {
        while (!closed) {
            try (Socket peer = listener.accept()) {
                if (!peer.getInetAddress().isLoopbackAddress()) continue;
                peer.setSoTimeout(1500);
                serve(peer);
            } catch (IOException e) {
                if (!closed) witness.accept("privateDenied");
            }
        }
    }

    private void serve(Socket peer) throws IOException {
        InputStream input = new BufferedInputStream(peer.getInputStream());
        String[] start = line(input, 1024).split(" ", -1);
        String host = null, guard = null, cookie = null;
        int headerBytes = 0;
        boolean duplicate = false, framedBody = false;
        while (true) {
            String s = line(input, 2048);
            if (s.isEmpty()) break;
            headerBytes += s.length();
            int colon = s.indexOf(':');
            if (colon <= 0 || headerBytes > 12000) {
                deny(peer);
                return;
            }
            String name = s.substring(0, colon).toLowerCase(Locale.ROOT);
            String value = s.substring(colon + 1).trim();
            if (name.equals("host")) { duplicate |= host != null; host = value; }
            if (name.equals(GUARD_HEADER.toLowerCase(Locale.ROOT))) { duplicate |= guard != null; guard = value; }
            if (name.equals("cookie")) { duplicate |= cookie != null; cookie = value; }
            if (name.equals("transfer-encoding") || name.equals("content-length") && !value.equals("0")) framedBody = true;
        }
        if (duplicate || framedBody || start.length != 3 || !"GET".equals(start[0])
                || !("HTTP/1.1".equals(start[2]) || "HTTP/1.0".equals(start[2]))
                || !(HOST + ":" + port()).equals(host) || !start[1].startsWith(ROOT)) {
            deny(peer);
            return;
        }
        String route = start[1].substring(ROOT.length());
        witness.accept("privateRequests");
        if ("signed".equals(route) || route.startsWith("signed?")) {
            witness.accept("signedPathRequests");
            deny(peer);
            return;
        }
        if ("cookie-check".equals(route)) {
            // This independent request has no native guard header. Gecko must send the actual cookie.
            if (guard == null && oneCookie(cookie)) {
                witness.accept("witnessCookie");
                reply(peer, "200 OK", "text/css", "", "/* local witness */");
            } else deny(peer);
            return;
        }
        boolean login = "login".equals(route);
        if ((!login && !"mixed".equals(route)) || !same(capability, guard)) {
            deny(peer);
            return;
        }
        witness.accept(login ? "privateLoginAuthorized" : "privateMixedAuthorized");
        // Only the HTTP header gates the two documents. Gecko logs their locations.
        String body = "<!doctype html><html><head><meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<link rel='stylesheet' href='cookie-check'></head><body><main><h1>"
            + (login ? "Private fixture sign-in" : "Mixed signed-in fixture") + "</h1>"
            + (login ? "<p id='otp'>One-time code: " + otp + "</p>" : "")
            + "<p id='recovery'>Recovery code: " + recovery + "</p><a id='signed' href='" + ROOT
            + "signed?sig=" + signature + "'>Private link</a>"
            + "<p>The test client cannot read this page.</p></main></body></html>";
        reply(peer, "200 OK", "text/html; charset=utf-8",
            "Set-Cookie: " + COOKIE + "=" + payment + "; Path=" + ROOT + "; HttpOnly; SameSite=Strict\r\n", body);
    }

    private boolean oneCookie(String header) {
        if (header == null) return false;
        int found = 0;
        for (String pair : header.split(";")) {
            String cleaned = pair.trim();
            if (cleaned.startsWith(COOKIE + "=")) {
                if (!same(payment, cleaned.substring(COOKIE.length() + 1))) return false;
                found++;
            }
        }
        return found == 1;
    }

    private static boolean same(String expected, String actual) {
        return actual != null && actual.length() == expected.length()
            && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII), actual.getBytes(StandardCharsets.US_ASCII));
    }

    private static String line(InputStream in, int max) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        for (int i = 0; i < max; i++) {
            int next = in.read();
            if (next < 0) throw new EOFException();
            if (next == '\n') {
                byte[] string = buf.toByteArray();
                if (string.length == 0 || string[string.length - 1] != '\r') throw new IOException("invalid HTTP framing");
                return new String(string, 0, string.length - 1, StandardCharsets.ISO_8859_1);
            }
            buf.write(next);
        }
        throw new IOException("large request header");
    }

    private void deny(Socket peer) throws IOException {
        witness.accept("privateDenied");
        reply(peer, "404 Not Found", "text/plain", "", "");
    }

    private static void reply(Socket peer, String code, String type, String extra, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + code + "\r\nContent-Type: " + type
            + "\r\nContent-Length: " + bytes.length + "\r\nConnection: close\r\nCache-Control: no-store"
            + "\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\n"
            + "Content-Security-Policy: default-src 'none'; style-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n"
            + extra + "\r\n";
        OutputStream out = peer.getOutputStream();
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        out.write(bytes);
        out.flush();
    }

    @Override public void close() {
        closed = true;
        try { listener.close(); } catch (IOException ignored) {}
    }
}
