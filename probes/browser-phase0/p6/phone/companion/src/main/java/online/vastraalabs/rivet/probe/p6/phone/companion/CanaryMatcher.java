package online.vastraalabs.rivet.probe.p6.phone.companion;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

final class CanaryMatcher {
    static final String[] CLASSES = {"otp", "recovery", "signedUrl", "paymentCookie", "privateRoute"};
    private final String[] needles;
    private final int carry;
    private final Map<String,String> tails = new HashMap<>();

    CanaryMatcher(String... needles) {
        if (needles.length != CLASSES.length) throw new IllegalArgumentException("canary classes");
        this.needles = needles.clone();
        int longest = 0;
        for (String value : needles) {
            if (value.isEmpty()) throw new IllegalArgumentException("empty canary");
            longest = Math.max(longest, value.length());
        }
        carry = longest - 1;
    }

    long[] frame(byte[] data) { return count(new String(data, StandardCharsets.ISO_8859_1), 0); }

    long[] append(String stream, byte[] data) {
        String prev = tails.getOrDefault(stream, "");
        String joined = prev + new String(data, StandardCharsets.ISO_8859_1);
        tails.put(stream, joined.substring(Math.max(0, joined.length() - carry)));
        return count(joined, prev.length());
    }

    void clear() { tails.clear(); }

    private long[] count(String text, int prior) {
        long[] hits = new long[needles.length];
        for (int i = 0; i < needles.length; i++) {
            String value = needles[i];
            for (int at = text.indexOf(value, Math.max(0, prior - value.length() + 1)); at >= 0;
                 at = text.indexOf(value, at + value.length())) {
                hits[i]++;
            }
        }
        return hits;
    }

    boolean calibrates() {
        byte[] clean = "safe observation".getBytes(StandardCharsets.US_ASCII);
        if (Arrays.stream(frame(clean)).sum() != 0) return false;
        CanaryMatcher check = new CanaryMatcher(needles);
        for (int kind = 0; kind < needles.length; kind++) {
            String value = needles[kind];
            for (int cut = 0; cut <= value.length(); cut++) {
                check.clear();
                long[] first = check.append("positive", value.substring(0, cut).getBytes(StandardCharsets.US_ASCII));
                long[] other = check.append("unrelated", clean);
                long[] second = check.append("positive", value.substring(cut).getBytes(StandardCharsets.US_ASCII));
                for (int i = 0; i < needles.length; i++) {
                    if (other[i] != 0 || first[i] + second[i] != (i == kind ? 1 : 0)) return false;
                }
            }
        }
        return true;
    }
}
