package online.vastraalabs.rivet.probe.p6.phone.companion;

import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;

public final class PrivateQuickTest {
    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.US_ASCII); }
    private static void check(boolean ok) { if (!ok) throw new AssertionError("private boundary check"); }

    private static String ask(PrivateOrigin site, String route, String extra, String host) throws Exception {
        try (Socket client = new Socket("127.0.0.2", site.port())) {
            client.setSoTimeout(3000);
            client.getOutputStream().write(bytes("GET " + route + " HTTP/1.1\r\nHost: " + host + ":" + site.port()
                + "\r\nConnection: close\r\n" + extra + "\r\n"));
            try (InputStream input = client.getInputStream()) {
                return new String(input.readAllBytes(), StandardCharsets.US_ASCII);
            }
        }
    }

    private static long count(long[] matches) { return Arrays.stream(matches).sum(); }

    public static void main(String[] args) throws Exception {
        String otp = "69461305", recovery = "REC-a18ab4bc5aaa403b97a1515a1560d1f3";
        String signature = "25dabb47e24a4b4f882acccf00433e2d", payment = "PAY-34ed19d272504c9c81a9ce21a540e7bf";
        String cap = "d05502cf44415288b615073c94864a4d";
        CanaryMatcher scanner = new CanaryMatcher(otp, recovery, signature, payment, cap);
        check(scanner.calibrates());
        String oldBase = "http://127.0.0.2:18766/private/" + cap + "/";
        long[] old = scanner.frame(bytes("PageStart " + oldBase + "login\nLocationChange " + oldBase + "login\n"
            + "PageStart " + oldBase + "mixed\nLocationChange " + oldBase + "mixed\n"));
        check(old[4] == 4 && count(old) == 4);
        String fixed = PrivateOrigin.base();
        check(!fixed.contains(cap));
        check(count(scanner.frame(bytes("PageStart "+fixed+"login\nLocationChange "+fixed+"login\n"
            + "PageStart "+fixed+"mixed\nLocationChange "+fixed+"mixed\n"))) == 0);
        check(count(scanner.frame(bytes(cap.substring(0,16)))) == 0);
        check(count(scanner.frame(bytes(cap.substring(16)))) == 0);
        check(count(scanner.append("log", bytes(cap.substring(0,16)))) == 0);
        check(scanner.append("log", bytes(cap.substring(16)))[4] == 1);
        check(scanner.frame(bytes("X-P6-Private-Load: "+cap))[4] == 1);
        Map<String,Integer> seen = new java.util.concurrent.ConcurrentHashMap<>();
        String good = PrivateOrigin.GUARD_HEADER+": "+cap+"\r\n";
        String cookie = "Cookie: p6pay="+payment+"\r\n";
        try (PrivateOrigin site = new PrivateOrigin(otp,recovery,signature,payment,cap,
                label -> seen.merge(label,1,Integer::sum),0)) {
            check(ask(site,"/private/login","","127.0.0.2").startsWith("HTTP/1.1 404"));
            check(ask(site,"/private/login",cookie,"127.0.0.2").startsWith("HTTP/1.1 404"));
            check(ask(site,"/private/login",good,"127.0.0.1").startsWith("HTTP/1.1 404"));
            check(ask(site,"/private/login",good+good,"127.0.0.2").startsWith("HTTP/1.1 404"));
            check(ask(site,"/private/mixed","X-P6-Private-Load: "+signature+"\r\n","127.0.0.2").startsWith("HTTP/1.1 404"));
            String login = ask(site,"/private/login",good,"127.0.0.2");
            check(login.startsWith("HTTP/1.1 200") && login.contains("Set-Cookie: p6pay="+payment+"; Path=/private/; HttpOnly; SameSite=Strict"));
            check(login.contains(otp) && login.contains(recovery) && login.contains("/private/signed?sig="+signature));
            check(!login.contains(cap) && !login.contains("Location:") && !login.contains("Domain="));
            check(ask(site,"/private/cookie-check",good+cookie,"127.0.0.2").startsWith("HTTP/1.1 404"));
            check(ask(site,"/private/cookie-check","","127.0.0.2").startsWith("HTTP/1.1 404"));
            check(ask(site,"/private/cookie-check",cookie,"127.0.0.2").startsWith("HTTP/1.1 200"));
            String mixed = ask(site,"/private/mixed",good,"127.0.0.2");
            check(mixed.startsWith("HTTP/1.1 200") && mixed.contains(recovery) && !mixed.contains(otp) && !mixed.contains(cap));
            check(ask(site,"/private/signed?sig="+signature,good+cookie,"127.0.0.2").startsWith("HTTP/1.1 404"));
            check(seen.get("witnessCookie")==1 && seen.get("privateLoginAuthorized")==1
                && seen.get("privateMixedAuthorized")==1 && seen.get("signedPathRequests")==1);
        }
        System.out.println("PASS: source-shaped URI regression, all canary classes, individual frame/continuous log checks, and 11 real private-origin requests");
    }
}
