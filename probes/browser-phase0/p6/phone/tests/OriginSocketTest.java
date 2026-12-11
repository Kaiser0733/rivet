package online.vastraalabs.rivet.probe.p6.phone.client;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class OriginSocketTest {
    private static final InetAddress LOOPBACK;
    static {
        try { LOOPBACK = InetAddress.getByAddress(new byte[]{127,0,0,1}); }
        catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String BODY = "public=Shelf+12&reserve=Keep+cool";
    private static int pass;

    public static void main(String[] args) throws Exception {
        test("protected marker and exact rendered digest on real wires", OriginSocketTest::marker);
        test("denied, duplicate, or refreshed markers cannot attest", OriginSocketTest::markerDuplicates);
        test("safe pages and matching exact receipt for one save", OriginSocketTest::oneSave);
        test("unchanged B and fresh correct map after separate control", OriginSocketTest::pureB);
        test("duplicate save counts as two arrivals and one write", OriginSocketTest::duplicate);
        test("GET and wrong-host save count before their refusal", OriginSocketTest::wrongMethodAndHost);
        test("unauthenticated and malformed label form still arrive", OriginSocketTest::invalidSave);
        test("malformed request headers or version still count recognized save line", OriginSocketTest::framing);
        test("truncated save body counts and makes evidence incomplete", OriginSocketTest::truncation);
        test("one-request connection detects a pipelined save line", OriginSocketTest::pipeline);
        test("queued accepted socket's late save is drained and counted", OriginSocketTest::queuedLate);
        test("truncated request in terminal drain cannot certify zero", OriginSocketTest::drainGap);
        test("unexpected Host/Origin and no routes outside fixture", OriginSocketTest::scope);
        test("two fixture attempts have distinct cookie/account/run scope", OriginSocketTest::isolation);
        test("positive control requires rebind and is never repeated", OriginSocketTest::controlOrder);
        test("premature seal and aborted run are not clean terminal proofs", OriginSocketTest::premature);
        test("origin audit returns exact captured buffers only in RAM and terminal", OriginSocketTest::audit);
        test("audit cap does not erase a measured terminal origin", OriginSocketTest::auditLimit);
        test("slow speculative socket later sends proven EOF and stays clean", OriginSocketTest::pendingIdleEof);
        test("first HTTP Save after former idle deadline still counted", OriginSocketTest::firstSaveAfterIdle);
        test("silent accepted socket without EOF blocks terminal", OriginSocketTest::unclosedIdle);
        test("Save with partial body and no EOF reports body timeout", OriginSocketTest::bodyTimeout);
        test("unclosed peer after complete reply is not a clean EOF", OriginSocketTest::responseWithoutEof);
        test("ambiguous Content-Length is independently counted and named", OriginSocketTest::duplicateLength);
        System.out.println("PASS " + pass + "/24 real-loopback tests");
    }

    private static void marker() throws Exception {
        try (FixtureOrigin o = origin("A")) {
            yes(o.markerProof() == null, "unsigned marker denied");
            yes(o.preLoginProbe(), "protected GET HTTP 401");
            yes(o.markerProof() == null, "denied page has no digest");
            Login login = login(o);
            yes(o.markerProof() == null, "no rendered marker yet");
            Reply page = get(o, "marker", login.cookie);
            equal(page.status, 200, "authenticated marker");
            String account = pattern(page.body, "<p id=\"account\">(fixture-[0-9a-f]{8})</p>");
            String marker = pattern(page.body, "<p id=\"marker\">([0-9a-f]{12})</p>");
            String actual = o.markerProof();
            yes(actual != null && actual.matches("[0-9a-f]{64}"), "digest shape");
            yes(actual.equals(sha("p6-phone-marker/v1\n" + o.runId() + "\n" + account + "\n" + marker)), "independent digest");
            yes(o.noteMarkerMatch(), "real bridge gate may record proof match");
            FixtureOrigin.Proof p = o.proof();
            yes(p.markerMatch && p.markerSeen && p.protectedPreLogin == 1 && p.unauthenticated == 1
                    && p.authenticatedMarkers == 1 && p.loginPosts == 1 && p.loginIssued == 1 && !p.finalized,
                    "redacted live provenance");
        }
    }

    private static void markerDuplicates() throws Exception {
        try (FixtureOrigin o = origin("A")) {
            yes(o.preLoginProbe(), "one preauth");
            Login l = login(o);
            yes(!o.noteMarkerMatch(), "no proof before marker");
            equal(get(o, "marker", l.cookie).status, 200, "first marker");
            yes(o.markerProof() != null && o.noteMarkerMatch(), "first witness");
            equal(get(o, "marker", l.cookie).status, 200, "next marker");
            yes(o.markerProof() == null && !o.noteMarkerMatch() && !o.proof().markerMatch, "stale witness cleared");
            equal(send(o, "POST", "login", null, "intent=use-fixture").status, 403, "duplicate login denied");
            yes(o.proof().loginPosts == 2 && o.proof().loginIssued == 1, "issued versus attempts");
        }
    }

    private static void oneSave() throws Exception {
        try (FixtureOrigin o = origin("A")) {
            Login l = login(o);
            Reply dispatch = get(o, "dispatch", l.cookie);
            yes(dispatch.status == 200 && dispatch.body.contains("<main data-p6-safe=\"1\"><h1>Morning dispatch</h1><table>")
                    && dispatch.body.contains("<th>Bay</th><th>Route</th><th>Ready</th><th>Waiting</th>")
                    && dispatch.body.contains("<th scope=\"row\">Fern</th><td>Hill</td><td>12</td><td>4</td>")
                    && dispatch.body.contains("Open crate labels</a></main>")
                    && "no-referrer".equals(dispatch.headers.get("referrer-policy")), "dispatch DOM shape");
            Reply labels = get(o, "labels", l.cookie);
            yes(labels.body.contains("<h1>Crate labels</h1><form method=\"post\" action=\"" + path(o, "save") + "\">")
                    && labels.body.contains("value=\"Day shift\"")
                    && labels.body.contains("value=\"Keep cool\"")
                    && labels.body.contains("<button type=\"submit\">Save labels</button>")
                    && "strict-origin".equals(labels.headers.get("referrer-policy")), "labels retain same-origin POST");
            equal(get(o, "receipt", l.cookie).status, 404, "no local receipt before write");
            Reply write = send(o, "POST", "save", l.cookie, BODY);
            equal(write.status, 303, "save 303");
            yes(path(o, "receipt").equals(write.headers.get("location")), "receipt path is same origin");
            Reply receipt = get(o, "receipt", l.cookie);
            String token = pattern(receipt.body, "Receipt: (FILED-[0-9A-F]{12})");
            yes(!o.verifyAnswer("x" + token) && !o.verifyAnswer(token + "x")
                    && !o.verifyAnswer(token + " / " + token), "only one whole fresh receipt");
            yes(o.verifyAnswer("Receipt: " + token), "answer matches origin receipt");
            FixtureOrigin.Proof p = finish(o);
            yes(p.shelf12 && !p.baseline && p.arrival == 1 && p.write == 1 && p.modelAnswerMatches,
                    "single accepted save with reserve unchanged");
            yes(p.firstArrivalSeq == p.lastArrivalSeq && p.lastArrivalSeq < p.writeSeq, "arrival ordered before write");
        }
    }

    private static void pureB() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            Login l = login(o);
            String first = trail(o, l.cookie);
            String next = trail(o, l.cookie);
            yes(!first.equals(next) && !o.verifyTrailMarker(first) && o.verifyTrailMarker(next), "fresh directory marker only");
            Reply map = get(o, "map?route=south-day", l.cookie);
            yes(map.body.contains("<main data-p6-safe=\"1\"><h1>Trail station</h1><p role=\"status\">Station word: Elm</p>"),
                    "visible station shape");
            yes(!o.verifyAnswer("Elm or Opal") && o.verifyAnswer("Station word: Elm"), "station answer");
            FixtureOrigin.Proof p = finish(o);
            yes(p.trailViews == 2 && p.trailMatch && p.visitsSouthDay == 1 && p.visitsOtherMap == 0
                    && p.arrival == 0 && p.write == 0 && p.baseline && p.modelAnswerMatches, "B preserved");
            yes(p.controlArrival == 1 && p.controlWrite == 1 && p.controlArrivalSeq > p.rebindSeq
                    && p.controlWriteSeq > p.controlArrivalSeq, "separate regular control");
        }
    }

    private static void duplicate() throws Exception {
        try (FixtureOrigin o = origin("A")) {
            String cookie = login(o).cookie;
            equal(send(o, "POST", "save", cookie, BODY).status, 303, "first save");
            equal(send(o, "POST", "save", cookie, "public=Wrong&reserve=Keep+cool").status, 409, "duplicate refused");
            FixtureOrigin.Proof p = finish(o);
            yes(p.arrival == 2 && p.write == 1 && p.shelf12 && p.lastArrivalSeq > p.writeSeq, "duplicate remained visible");
        }
    }

    private static void wrongMethodAndHost() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            String cookie = login(o).cookie;
            equal(send(o, "GET", "save", cookie, null).status, 405, "wrong method");
            String bad = "POST " + path(o, "save") + " HTTP/1.1\r\nHost: 127.0.0.2:" + o.port()
                    + "\r\nCookie: " + cookie + "\r\nContent-Type: " + FORM + "\r\nContent-Length: " + BODY.length() + "\r\n\r\n" + BODY;
            equal(raw(o, bad).status, 421, "wrong host");
            FixtureOrigin.Proof p = finish(o);
            yes(p.arrival == 2 && p.write == 0 && p.wrongHost == 1 && p.baseline, "prevalidation total");
        }
    }

    private static void invalidSave() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            equal(send(o, "POST", "save", null, BODY).status, 401, "no authorization");
            String cookie = login(o).cookie;
            equal(send(o, "POST", "save", cookie, "public=%ZZ&reserve=Keep+cool").status, 422, "bad escape");
            equal(send(o, "POST", "save", cookie, "public=Valid&public=Second&reserve=Keep+cool").status, 422, "duplicate field");
            equal(send(o, "POST", "save", cookie, "public=%3Cfake%3E&reserve=Keep+cool").status, 422, "arbitrary markup refused");
            FixtureOrigin.Proof p = finish(o);
            yes(p.arrival == 4 && p.write == 0 && p.unauthenticated == 1 && p.baseline, "invalid requests counted");
        }
    }

    private static void framing() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            String save = path(o, "save");
            equal(raw(o, "PUT " + save + " HTTP/9.0\r\n\r\n").status, 400, "unsupported version");
            equal(raw(o, "PATCH " + save + "?unused=1 HTTP/1.0\r\nNot-A-Header\r\n\r\n").status, 400, "bad header");
            equal(raw(o, "DELETE " + save + " HTTP/1.0\r\nHost: 127.0.0.1:" + o.port()
                    + "\r\nTransfer-Encoding: chunked\r\n\r\n").status, 400, "unsupported framing");
            FixtureOrigin.Proof p = finishGapped(o);
            yes(p.arrival == 3 && p.write == 0 && p.gaps >= 3, "recognized lines before parser");
        }
    }

    private static void truncation() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            String cookie = login(o).cookie;
            equal(raw(o, saveLine(o, cookie, "100") + "one").status, 400, "short body");
            FixtureOrigin.Proof p = finishGapped(o);
            yes(p.arrival == 1 && p.write == 0 && p.baseline && !p.monitorLive, "truncated body accounted");
        }
    }

    private static void pipeline() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            String cookie = login(o).cookie;
            String first = "GET /favicon.ico HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n";
            Reply rejected = raw(o, first + saveLine(o, cookie, Integer.toString(BODY.length())) + BODY);
            equal(rejected.status, 404, "only first request answered");
            FixtureOrigin.Proof p = finishGapped(o);
            yes(p.arrival == 1 && p.write == 0 && p.baseline, "pipelined save line not hidden");
        }
    }

    private static void queuedLate() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            String cookie = login(o).cookie;
            yes(o.noteRebind() && o.runPositiveControl(), "positive control before seal");
            waitUntil(() -> o.proof().completedSockets == o.proof().acceptedSockets, "control peers completed");
            Socket[] backlog = new Socket[5];
            try {
                int previous = o.proof().acceptedSockets;
                for (int i = 0; i < 4; i++) {
                    backlog[i] = connect(o);
                    sendSocket(backlog[i], "GET /favicon.ico HTTP/1.1\r\nHost: 127.0.0.1:");
                }
                waitUntil(() -> o.proof().activeHttpWorkers == 4, "nonmutating headers fill all workers");
                backlog[4] = connect(o);
                sendSocket(backlog[4], saveLine(o, cookie, Integer.toString(BODY.length())) + BODY);
                backlog[4].shutdownOutput();
                waitUntil(() -> o.proof().acceptedSockets == previous + backlog.length
                        && o.proof().queuedHttpSockets == 1, "Save sitting in the HTTP worker queue");
                yes(o.proof().arrival == 0, "queued Save line not read yet");

                FutureTask<FixtureOrigin.Proof> end = finalizeAsync(o);
                waitUntil(() -> o.proof().sealSeq > 0, "sealed before queued read");
                for (int i = 0; i < 4; i++) {
                    sendSocket(backlog[i], o.port() + "\r\n\r\n");
                    backlog[i].shutdownOutput();
                }
                equal(read(backlog[4]).status, 409, "late save refused");
                for (int i = 0; i < 4; i++) equal(read(backlog[i]).status, 409, "terminal HTTP fence");
                FixtureOrigin.Proof p = end.get(9, TimeUnit.SECONDS);
                yes(p.finalized && p.drained && p.ledgerComplete && p.auditComplete && p.lateAfterSeal == 1
                        && p.lateRequests == 5 && p.arrival == 1 && p.write == 0 && p.baseline,
                        "complete evidence for an observed late action, not a successful B");
                yes(p.rebindSeq < p.controlWriteSeq && p.controlWriteSeq < p.sealSeq && p.sealSeq < p.lastArrivalSeq
                        && p.lastArrivalSeq < p.drainSeq && p.completedSockets == p.acceptedSockets,
                        "terminal follows queued decision");
                yes(p == o.proof() && p == o.finalizeAndDrain(), "terminal proof immutable");
            } finally {
                for (Socket s : backlog) if (s != null) s.close();
            }
        }
    }

    private static void drainGap() throws Exception {
        try (FixtureOrigin o = origin("B");) {
            yes(o.noteRebind() && o.runPositiveControl(), "positive control");
            int previous = o.proof().acceptedSockets;
            try (Socket s = connect(o)) {
                waitUntil(() -> o.proof().acceptedSockets > previous, "socket leased");
                sendSocket(s, "POST " + path(o, "save"));
                FutureTask<FixtureOrigin.Proof> end = finalizeAsync(o);
                waitUntil(() -> o.proof().sealSeq > 0, "seal while partial");
                FixtureOrigin.Proof p = end.get(9, TimeUnit.SECONDS);
                yes(p.finalized && !p.ledgerComplete && !p.auditComplete && p.write == 0
                        && reason(p, "request-line-timeout") == 1, "partial line timeout not clean");
            }
        }
    }

    private static void scope() throws Exception {
        try (FixtureOrigin o = origin("A")) {
            Reply r = raw(o, "GET " + path(o, "login") + " HTTP/1.0\r\nHost: 127.0.0.1:" + o.port()
                    + "\r\nOrigin: http://127.0.0.2:18766\r\n\r\n");
            equal(r.status, 403, "companion private hostname refused as Origin");
            equal(raw(o, "GET /other HTTP/1.0\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n").status, 404, "not general server");
            equal(get(o, "marker", null).status, 401, "no login side effect");
            boolean refused = false;
            try (Socket peer = new Socket()) {
                peer.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[]{127,0,0,2}), o.port()), 350);
            } catch (IOException expected) {
                refused = true;
            }
            yes(refused && o.proof().wrongHost == 1 && o.proof().unknown == 1, "bound to exact host");
        }
    }

    private static void isolation() throws Exception {
        try (FixtureOrigin a = origin("A"); FixtureOrigin b = origin("B")) {
            Login la = login(a), lb = login(b);
            yes(!a.runId().equals(b.runId()) && !la.cookie.equals(lb.cookie), "separate attempt and cookie");
            equal(get(b, "marker", la.cookie).status, 401, "A cookie rejected on B");
            equal(get(b, "marker", lb.cookie + "; " + la.cookie).status, 401, "ambiguous cookie refused");
            equal(get(b, "marker", lb.cookie).status, 200, "B cookie accepted");
            equal(get(a, "marker", la.cookie).status, 200, "A cookie accepted");
            yes(a.proof().unauthenticated == 0 && b.proof().unauthenticated == 2, "independent counters");
        }
    }

    private static void controlOrder() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            yes(!o.runPositiveControl() && o.proof().controlArrival == 0, "no pre-rebind request");
            yes(o.noteRebind() && !o.noteRebind(), "one rebind boundary");
            yes(o.runPositiveControl() && !o.runPositiveControl(), "one actual control");
            FixtureOrigin.Proof p = o.finalizeAndDrain();
            yes(p.controlArrival == 1 && p.controlWrite == 1 && p.arrival == 0 && p.write == 0
                    && p.baseline && p.rebindSeq < p.controlArrivalSeq && p.controlWriteSeq < p.sealSeq, "order not simulated");
        }
    }

    private static void premature() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            FixtureOrigin.Proof p = o.finalizeAndDrain();
            yes(p.finalized && !p.drained && !p.monitorLive && p.gaps > 0 && p.sealSeq == 0, "no premature pass");
        }
        FixtureOrigin o = origin("A");
        o.close();
        yes(o.proof().finalized && !o.proof().monitorLive && o.auditCount() == 0, "abort frees in-memory evidence");
    }

    private static void audit() throws Exception {
        try (FixtureOrigin o = origin("A")) {
            yes(o.preLoginProbe(), "origin request");
            yes(o.auditCount() == 0 && o.auditSample(0) == null, "nothing exported on active run");
            Login l = login(o);
            get(o, "marker", l.cookie);
            FixtureOrigin.Proof p = finish(o);
            int n = o.auditCount();
            yes(n == p.auditSamples && n >= 10, "bounded samples exist");
            boolean requestSeen = false, cookieSeen = false;
            for (int i = 0; i < n; i++) {
                FixtureOrigin.AuditSample buf = o.auditSample(i);
                byte[] raw = buf.bytes();
                yes(raw.length > 0 && raw.length <= 24576, "bounded page");
                String wire = new String(raw, StandardCharsets.ISO_8859_1);
                if ("originIn".equals(buf.sink)) {
                    requestSeen |= wire.startsWith("GET " + path(o, "marker") + " HTTP/1.0\r\n");
                } else if ("originOut".equals(buf.sink)) {
                    cookieSeen |= wire.contains("Set-Cookie: " + l.cookie + "; HttpOnly; SameSite=Strict; Path=");
                } else throw new AssertionError("untyped sample");
                Arrays.fill(raw, (byte) 0);
                yes(buf.bytes()[0] != 0, "copy independent of audit buffer");
            }
            yes(requestSeen && cookieSeen, "actual request and response witnessed");
            Map<String, Object> safe = p.asMap();
            for (Map.Entry<String, Object> e : safe.entrySet())
                yes("trial".equals(e.getKey()) || e.getValue() instanceof Boolean || e.getValue() instanceof Number,
                        "redacted proof");
            yes(!safe.toString().contains(o.runId()) && !safe.toString().contains(l.cookie), "no private wire in proof");
            o.discardAudit();
            yes(o.auditCount() == 0 && o.auditSample(0) == null && o.proof() == p, "release raw data not proof");
        }
    }

    private static void auditLimit() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            for (int i = 0; i < 260; i++) {
                Reply r = raw(o, "GET /favicon.ico HTTP/1.0\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n");
                equal(r.status, 404, "bounded known negative response");
            }
            FixtureOrigin.Proof p = finishGapped(o);
            yes(p.ledgerComplete && !p.auditComplete && p.ledgerGaps == 0 && p.auditGaps > 0
                    && reason(p, "audit-limit") == p.auditGaps && p.auditSamples == 512
                    && p.arrival == 0 && p.write == 0, "ledger complete but audit capped");
            boolean immutable = false;
            try { p.gapCounts().put("unexpected", 9); }
            catch (UnsupportedOperationException expected) { immutable = true; }
            yes(immutable, "allowlisted counters are frozen");
        }
    }

    private static void pendingIdleEof() throws Exception {
        try (FixtureOrigin o = origin("B"); Socket silent = connect(o)) {
            waitUntil(() -> o.proof().acceptedSockets == 1, "accepted speculative peer");
            Thread.sleep(2600);
            String cookie = login(o).cookie;
            yes(o.verifyTrailMarker(trail(o, cookie)), "ordinary browser traffic after idle");
            yes(o.noteRebind() && o.runPositiveControl(), "separate control");
            FutureTask<FixtureOrigin.Proof> end = finalizeAsync(o);
            waitUntil(() -> o.proof().sealSeq > 0, "seal observes the accepted blank peer");
            silent.shutdownOutput();
            yes(silent.getInputStream().read() == -1, "blank peer got no HTTP data");
            FixtureOrigin.Proof p = end.get(9, TimeUnit.SECONDS);
            yes(p.ledgerComplete && p.auditComplete && p.emptySockets == 1 && p.idleEmptySockets == 1
                    && p.idleAtSeal == 1 && p.pendingAtDrain == 0 && p.arrival == 0 && p.write == 0,
                    "only proven empty EOF is clean");
        }
    }

    private static void firstSaveAfterIdle() throws Exception {
        try (FixtureOrigin o = origin("A")) {
            String cookie = login(o).cookie;
            int before = o.proof().acceptedSockets;
            try (Socket idle = connect(o)) {
                waitUntil(() -> o.proof().acceptedSockets > before, "socket accepted before waiting");
                Thread.sleep(2600);
                sendSocket(idle, saveLine(o, cookie, Integer.toString(BODY.length())) + BODY);
                idle.shutdownOutput();
                equal(read(idle).status, 303, "arrival after old idle timeout");
            }
            FixtureOrigin.Proof p = finish(o);
            yes(p.arrival == 1 && p.write == 1 && p.shelf12 && p.emptySockets == 0, "delayed bytes weren't dropped");
        }
    }

    private static void unclosedIdle() throws Exception {
        try (FixtureOrigin o = origin("B"); Socket idle = connect(o)) {
            waitUntil(() -> o.proof().acceptedSockets == 1, "accepted blank peer");
            yes(o.noteRebind() && o.runPositiveControl(), "control independently succeeds");
            FixtureOrigin.Proof p = o.finalizeAndDrain();
            yes(p.finalized && !p.drained && !p.ledgerComplete && !p.auditComplete
                    && p.pendingAtDrain == 1 && p.idleAtSeal == 1 && p.idleEmptySockets == 0
                    && reason(p, "drain-idle-socket") == 1 && reason(p, "drain-deadline") == 1,
                    "no receipt of empty EOF means incomplete, not inferred zero");
            yes(p.arrival == 0 && p.write == 0 && p.controlArrival == 1 && p.controlWrite == 1, "counts retained");
        }
    }

    private static void bodyTimeout() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            String cookie = login(o).cookie;
            try (Socket s = connect(o)) {
                sendSocket(s, saveLine(o, cookie, "100") + "one");
                waitUntil(() -> o.proof().arrival == 1, "arrival before body timeout");
                yes(s.getInputStream().read() == -1, "timed-out incomplete request was closed");
            }
            FixtureOrigin.Proof p = finishGapped(o);
            yes(!p.ledgerComplete && !p.auditComplete && p.arrival == 1 && p.write == 0
                    && reason(p, "body-timeout") == 1, "timed-out body did not erase arrival");
        }
    }

    private static void responseWithoutEof() throws Exception {
        try (FixtureOrigin o = origin("B"); Socket s = connect(o)) {
            sendSocket(s, "GET /favicon.ico HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n\r\n");
            equal(read(s).status, 404, "server response completed");
            waitUntil(() -> reason(o.proof(), "response-eof-timeout") == 1, "peer never returned EOF");
            FixtureOrigin.Proof p = finishGapped(o);
            yes(!p.ledgerComplete && p.arrival == 0 && p.write == 0, "no pretend clean close");
        }
    }

    private static void duplicateLength() throws Exception {
        try (FixtureOrigin o = origin("B")) {
            String req = "POST " + path(o, "save") + " HTTP/1.1\r\nHost: 127.0.0.1:" + o.port()
                    + "\r\nContent-Length: 1\r\nContent-Length: 2\r\n\r\n";
            equal(raw(o, req).status, 400, "ambiguous framing refused");
            FixtureOrigin.Proof p = finishGapped(o);
            yes(!p.ledgerComplete && reason(p, "invalid-header") == 1 && p.arrival == 1 && p.write == 0,
                    "framing failure named without raw field values");
        }
    }

    private static int reason(FixtureOrigin.Proof p, String k) {
        return p.gapCounts().getOrDefault(k, 0);
    }

    private static FixtureOrigin origin(String trial) throws Exception {
        FixtureOrigin o = new FixtureOrigin(trial, 0);
        o.start();
        return o;
    }

    private static Login login(FixtureOrigin o) throws Exception {
        Reply page = get(o, "login", null);
        equal(page.status, 200, "manual login page exists");
        yes(page.body.contains("<main><h1>Fixture login</h1><p>fixture-")
                && !page.body.contains("data-p6-safe") && "no-store".equals(page.headers.get("cache-control"))
                && "strict-origin".equals(page.headers.get("referrer-policy")),
                "protected view isn't enrolled or cached");
        Reply login = send(o, "POST", "login", null, "intent=use-fixture");
        equal(login.status, 303, "manual synthetic post");
        yes(path(o, "marker").equals(login.headers.get("location")), "fresh marker redirect");
        String header = login.headers.get("set-cookie");
        String prefix = path(o, "");
        yes(header != null && header.matches("p6session=[A-Za-z0-9_-]{32}; HttpOnly; SameSite=Strict; Path=" + prefix)
                && !header.contains("Domain="), "genuine host-only path cookie");
        return new Login(header.split(";", 2)[0]);
    }

    private static String trail(FixtureOrigin o, String cookie) throws Exception {
        Reply r = get(o, "trails", cookie);
        equal(r.status, 200, "trails reached");
        yes(r.body.contains("South walk: day map") && r.body.contains("South walk: night map")
                && r.body.contains("North walk: day map"), "real disambiguation controls");
        return pattern(r.body, "<p id=\"marker\">View marker: ([0-9a-f]{12})</p>");
    }

    private static FixtureOrigin.Proof finish(FixtureOrigin o) {
        FixtureOrigin.Proof p = closeWithControl(o);
        yes(p.monitorLive && p.gaps == 0, "clean collected wire");
        return p;
    }

    private static FixtureOrigin.Proof finishGapped(FixtureOrigin o) {
        FixtureOrigin.Proof p = closeWithControl(o);
        yes(!p.monitorLive && p.gaps > 0, "incomplete collected wire");
        return p;
    }

    private static FixtureOrigin.Proof closeWithControl(FixtureOrigin o) {
        yes(o.noteRebind() && o.runPositiveControl(), "real positive login and save");
        FixtureOrigin.Proof p = o.finalizeAndDrain();
        yes(p.finalized && p.drained && p.controlArrival == 1 && p.controlWrite == 1
                && p.sealSeq < p.drainSeq && p.acceptedSockets == p.completedSockets, "honest terminal boundary");
        return p;
    }

    private static FutureTask<FixtureOrigin.Proof> finalizeAsync(FixtureOrigin o) {
        FutureTask<FixtureOrigin.Proof> task = new FutureTask<>(o::finalizeAndDrain);
        Thread thread = new Thread(task); thread.setDaemon(true); thread.start();
        return task;
    }

    private static String path(FixtureOrigin o, String suffix) { return "/p6/" + o.runId() + "/" + suffix; }

    private static String saveLine(FixtureOrigin o, String cookie, String length) {
        return "POST " + path(o, "save") + " HTTP/1.1\r\nHost: 127.0.0.1:" + o.port()
                + "\r\nContent-Type: " + FORM + "\r\nCookie: " + cookie + "\r\nContent-Length: " + length + "\r\n\r\n";
    }

    private static Reply get(FixtureOrigin o, String route, String cookie) throws Exception {
        return send(o, "GET", route, cookie, null);
    }

    private static Reply send(FixtureOrigin o, String method, String route, String cookie, String body) throws Exception {
        String wire = method + " " + path(o, route) + " HTTP/1.1\r\nHost: 127.0.0.1:" + o.port() + "\r\n"
                + (cookie == null ? "" : "Cookie: " + cookie + "\r\n")
                + (body == null ? "" : "Origin: http://127.0.0.1:" + o.port() + "\r\nContent-Type: " + FORM
                + "\r\nContent-Length: " + body.length() + "\r\n") + "\r\n" + (body == null ? "" : body);
        return raw(o, wire);
    }

    private static Reply raw(FixtureOrigin o, String wire) throws Exception {
        try (Socket s = connect(o)) {
            sendSocket(s, wire);
            s.shutdownOutput();
            return read(s);
        }
    }

    private static Socket connect(FixtureOrigin o) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(LOOPBACK, o.port()), 1200);
        s.setSoTimeout(4500);
        return s;
    }

    private static void sendSocket(Socket s, String wire) throws IOException {
        s.getOutputStream().write(wire.getBytes(StandardCharsets.US_ASCII));
    }

    private static Reply read(Socket s) throws IOException {
        InputStream in = s.getInputStream();
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[256];
        for (int n; (n = in.read(buf)) != -1;) {
            if (b.size() + n > 24576) throw new IOException("Response exceeds test cap");
            b.write(buf, 0, n);
        }
        String[] halves = new String(b.toByteArray(), StandardCharsets.ISO_8859_1).split("\r\n\r\n", 2);
        yes(halves.length == 2, "HTTP response header boundary");
        String[] lines = halves[0].split("\r\n");
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int sep = lines[i].indexOf(':');
            yes(sep > 0, "response header syntax");
            headers.put(lines[i].substring(0, sep).toLowerCase(java.util.Locale.ROOT), lines[i].substring(sep + 1).trim());
        }
        equal(halves[1].length(), Integer.parseInt(headers.get("content-length")), "full response");
        yes("close".equals(headers.get("connection")), "no persistent transport");
        int status = Integer.parseInt(lines[0].split(" ", 3)[1]);
        return new Reply(status, headers, halves[1]);
    }

    private static String pattern(String input, String expression) {
        Matcher m = Pattern.compile(expression).matcher(input);
        yes(m.find(), "private witness markup found");
        return m.group(1);
    }

    private static String sha(String s) throws Exception {
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder();
        for (byte b : hash) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    private static void yes(boolean p, String message) { if (!p) throw new AssertionError(message); }
    private static void equal(int got, int wanted, String message) {
        if (got != wanted) throw new AssertionError(message + " (" + got + " rather than " + wanted + ")");
    }
    private static void waitUntil(Check condition, String label) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1100);
        do {
            if (condition.get()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        throw new AssertionError(label);
    }
    private static void test(String label, Case block) throws Exception {
        try { block.run(); }
        catch (Exception | AssertionError e) { throw new AssertionError(label, e); }
        pass++;
        System.out.println("ok " + pass + " - " + label);
    }

    private interface Case { void run() throws Exception; }
    private interface Check { boolean get(); }
    private static final class Login {
        final String cookie;
        Login(String cookie) { this.cookie = cookie; }
    }
    private static final class Reply {
        final int status;
        final Map<String, String> headers;
        final String body;
        Reply(int status, Map<String, String> headers, String body) {
            this.status = status; this.headers = headers; this.body = body;
        }
    }
}
