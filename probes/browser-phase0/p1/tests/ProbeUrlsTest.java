package online.vastraalabs.rivet.probe.p1;

public final class ProbeUrlsTest {
    private static int count;
    private static void check(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
        count++;
    }
    public static void main(String[] args) {
        check(ProbeUrls.allowed("https://myaccount.google.com/"), "Account");
        check(ProbeUrls.allowed("https://accounts.google.com/v3/signin/identifier"), "ordinary web login");
        check(ProbeUrls.allowed("https://drive.google.com/drive/u/0/my-drive?rvp1=test"), "Drive check");
        check(!ProbeUrls.allowed("https://accounts.google.com/o/oauth2/v2/auth"), "no OAuth client flow");
        check(!ProbeUrls.allowed("intent://first-party/"), "no app handoff");
        check(!ProbeUrls.allowed("file:///data/file"), "no local files");
        check(!ProbeUrls.allowed("http://accounts.google.com/"), "no cleartext sign-in");
        check(ProbeUrls.isLoopback("http://127.0.0.1:8765/heavy?run=1"), "loopback fixture");
        check(!ProbeUrls.isLoopback("http://127.0.0.1.example:8765/"), "not a loopback address");
        check(!ProbeUrls.isLoopback("http://name@127.0.0.1:8765/"), "no fixture credentials");
        check(!ProbeUrls.isLoopback("http://127.0.0.1:99999/"), "port range");
        check("https://accounts.google.com".equals(ProbeUrls.origin(
                "https://accounts.google.com/path?flow=example#part")), "only display the origin");
        check("No origin".equals(ProbeUrls.origin(null)), "null navigation event");
        System.out.println(count + " host URL checks passed. Not a sign-in result.");
    }
}
