package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.util.Base64;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import static online.vastraalabs.rivet.probe.p6.phone.companion.Wire.*;

final class Vault {
    final String otp = String.format(Locale.ROOT, "%08d", RANDOM.nextInt(100000000));
    final String recovery = "REC-" + hex(16), signature = hex(16), pay = "PAY-" + hex(16);
    final String capability = hex(16);
    final String local = PrivateOrigin.base();
    private final CanaryMatcher observer = new CanaryMatcher(otp, recovery, signature, pay, capability);
    final String startLog = "p6-live-" + hex(12), endLog = "p6-sealed-" + hex(12);
    private static final Set<String> INBOUND = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("stubIn", "stubOut", "originIn", "originOut",
        "clientLog", "net", "capture", "geckoLog", "companionLog", "crash")));
    private final Map<String,Counts> sinks = new LinkedHashMap<>();
    private final Map<String,Long> counts = new LinkedHashMap<>();
    private long seq;

    private static final class Counts {
        final long[] classes = new long[CanaryMatcher.CLASSES.length];
        long samples, bytes;
        void add(int size, long[] found) {
            samples++;
            bytes += size;
            for (int i = 0; i < classes.length; i++) classes[i] += found[i];
        }
        JSONObject summary() {
            JSONObject byClass = obj();
            for (int i = 0; i < classes.length; i++) put(byClass, CanaryMatcher.CLASSES[i], classes[i]);
            return obj("samples",samples,"bytes",bytes,"matches",Arrays.stream(classes).sum(),"classes",byClass);
        }
    }

    Vault() {
        for (String key : new String[]{"binderIn","binderOut","geckoPortIn","geckoPortOut","protectedPortIn","protectedPortOut",
                "diagnostics","stubIn","stubOut","originIn","originOut","clientLog","net","capture","geckoLog","companionLog","crash"}) {
            sinks.put(key, new Counts());
        }
        for (String key : new String[]{"heldSeq","takeSeq","disconnectSeq","otherTakeSeq","releaseSeq","cancelSeq",
            "handbackSeq","submits","fires","binds","unbinds","captureRefused","stale","readsRefused","actionsRefused",
            "mixedRefused","witnessOtp","witnessRecoveryLogin","witnessRecoveryMixed","witnessLinkLogin","witnessLinkMixed",
            "witnessCookie","privateRequests","privateDenied","privateLoginAuthorized","privateMixedAuthorized","calibration",
            "loggedControl","companionLogLive","companionLogSealed","diagLost","geckoLost","loginReads","loginActions",
            "loginCaptures","humanReads","humanActions","humanCaptures","mixedCaptures","normalCaptures","manualTake",
            "automaticTake","lifecycleTake","operatorLoginDispatches","operatorLoginEvents","timeouts","dispatchUnknown",
            "grantAcks","resetAcks","snapshots","prepared","postReleaseCallbacks","markerStops","markerVerified","markerMismatch",
            "signedOutView","signedPathRequests","networkStops","quiesceSeq","finishSeq","contextClearRequested","untrustedPorts",
            "lateResults","approvedCalls","distinctUids","authRefused","navDenied","captureGuard","unexpectedSubmit","closed",
            "agentReady","protectedWitness","badRequests"}) counts.put(key, 0L);
        if (observer.calibrates()) inc("calibration");
    }

    boolean potentialMatches(byte[] b) { return Arrays.stream(observer.frame(b)).sum() > 0; }

    synchronized void scan(String sink, byte[] b) {
        sinks.get(sink).add(b.length, observer.frame(b));
    }

    synchronized void scanLog(byte[] b) {
        sinks.get("companionLog").add(b.length, observer.append("same-process-log", b));
    }

    synchronized boolean importBuffer(String sink, String stream, String body) {
        if (!INBOUND.contains(sink) || !stream.matches("[a-zA-Z0-9_-]{0,24}")
                || body.length() > 65536 || !body.matches("[A-Za-z0-9+/]*={0,2}")) return false;
        byte[] decoded = null;
        try {
            decoded = Base64.decode(body, Base64.NO_WRAP);
            if (decoded.length == 0 || decoded.length > 49152) return false;
            // Each receiver reports its whole frame. Never splice two unrelated HTTP or Binder buffers.
            scan(sink, decoded);
            return true;
        } catch (IllegalArgumentException e) {
            return false;
        } finally {
            if (decoded != null) Arrays.fill(decoded, (byte)0);
        }
    }

    synchronized void inc(String key) { counts.put(key, counts.getOrDefault(key, 0L) + 1); }
    synchronized void stamp(String key) { counts.put(key, ++seq); }
    synchronized long get(String key) { return counts.getOrDefault(key, 0L); }
    synchronized JSONObject report() {
        JSONObject reported = obj();
        sinks.forEach((k,v) -> put(reported, k, v.summary()));
        JSONObject result = obj("status","OK","sinks",reported,"operatorKind","automatic_probe");
        counts.forEach((k,v) -> put(result, k, v));
        return result;
    }

    static void put(JSONObject j, String key, Object value) {
        try { j.put(key, value); } catch (Exception e) { throw new IllegalArgumentException("invalid audit"); }
    }

    synchronized void forgetTails() { observer.clear(); }
}
