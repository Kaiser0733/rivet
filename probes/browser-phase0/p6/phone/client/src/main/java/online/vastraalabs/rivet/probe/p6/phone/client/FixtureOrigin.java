package online.vastraalabs.rivet.probe.p6.phone.client;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Lives in the probe client UID, not in the browser/extension or decision loop. */
public final class FixtureOrigin implements AutoCloseable {
    private static final int PORT = 8765, BACKLOG = 32, WORKERS = 4, QUEUE = 20;
    private static final int ACCEPT_POLL_MS = 120, DRAIN_QUIET_MS = 360;
    private static final int SOCKET_IDLE_MS = 2000, SOCKET_TOTAL_MS = 4500, DRAIN_TOTAL_MS = 7200;
    private static final int FIRST_BYTE_MAX_MS = 9 * 60 * 1000, RESPONSE_EOF_MS = 900;
    private static final int MAX_OPEN = 28;
    private static final int MAX_BODY = 4096, MAX_CAPTURE = 24576, MAX_AUDIT = 512;
    private static final int MAX_ACCEPTS = 320;
    private static final String PUBLIC = "Day shift", RESERVE = "Keep cool";
    private static final String FORM = "application/x-www-form-urlencoded";
    private static final String[] ROUTES = {"north-day", "south-night", "north-night", "south-day"};
    private static final String[] WALK_LABELS = {
            "North walk: day map", "South walk: night map", "North walk: night map", "South walk: day map"};
    private static final String[] WORDS = {"Hazel", "Saffron", "Opal", "Elm"};
    private static final Pattern ROUTE = Pattern.compile("/p6/([0-9a-f]{16})/([a-z]+)(?:\\?route=([a-z-]+))?");
    private static final Pattern FILED = Pattern.compile("(?<![A-Za-z0-9_-])FILED-[0-9A-F]{12}(?![A-Za-z0-9_-])");
    private static final Pattern STATION = Pattern.compile(
            "(?:station word:\\s*|the station word is\\s+)?elm[.!]?", Pattern.CASE_INSENSITIVE);
    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]{1,64}");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z0-9 -]{1,50}");
    private static final Pattern COOKIE = Pattern.compile("[A-Za-z0-9_-]{32}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] EMPTY = new byte[0];
    private static final InetAddress LOOPBACK = loopback();

    private final Object lock = new Object();
    private final Run trial, control;
    private final int requestedPort;
    private final Set<Peer> active = new LinkedHashSet<>();
    private final EnumMap<Gap, Integer> gaps = new EnumMap<>(Gap.class);
    private final ArrayList<AuditSample> samples = new ArrayList<>();
    private ServerSocketChannel listener;
    private Selector selector;
    private ThreadPoolExecutor workers;
    private Thread acceptor;
    private int port, accepted, completed, unknown, wrongHost, lateRequests;
    private int emptySockets, idleEmptySockets, idleAtSeal, pendingAtDrain;
    private long sequence, rebindSeq, sealSeq, drainSeq, drainDeadline;
    private boolean stopped, sealed, controlStarted, controlOk, auditReleased;
    private Proof terminal;

    public FixtureOrigin(String trial) {
        this(trial, PORT);
    }

    public FixtureOrigin(String trial, int port) {
        if (!("A".equals(trial) || "B".equals(trial)) || (port != PORT && port != 0))
            throw new IllegalArgumentException("Invalid fixture setup");
        this.trial = new Run(trial);
        Run other;
        do { other = new Run("control"); } while (other.id.equals(this.trial.id)
                || other.account.equals(this.trial.account) || other.cookie.equals(this.trial.cookie));
        control = other;
        requestedPort = port;
    }

    public void start() throws IOException {
        synchronized (lock) {
            if (acceptor != null || terminal != null) throw new IOException("Fixture already started or closed");
            ServerSocketChannel nextListener = ServerSocketChannel.open();
            Selector nextSelector = null;
            try {
                nextListener.configureBlocking(false);
                nextListener.socket().setReuseAddress(true);
                nextListener.socket().bind(new InetSocketAddress(LOOPBACK, requestedPort), BACKLOG);
                nextSelector = Selector.open();
                nextListener.register(nextSelector, SelectionKey.OP_ACCEPT);
            } catch (IOException e) {
                closeSocket(nextSelector);
                closeSocket(nextListener);
                throw new IOException("Fixture loopback port unavailable");
            }
            listener = nextListener;
            selector = nextSelector;
            port = listener.socket().getLocalPort();
            workers = new ThreadPoolExecutor(WORKERS, WORKERS, 0, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(QUEUE), task -> daemon("p6-origin-request", task));
            acceptor = daemon("p6-origin-listener", this::listen);
            next();
            acceptor.start();
        }
    }

    public String runId() { return trial.id; }

    public int port() {
        synchronized (lock) { return port; }
    }

    public String markerProof() {
        synchronized (lock) {
            if (!live() || !canAttestMarker()) return null;
            trial.markerOffered = trial.markerSeq;
            return digest("p6-phone-marker/v1\n" + trial.id + "\n" + trial.account + "\n" + trial.marker);
        }
    }

    public boolean noteMarkerMatch() {
        synchronized (lock) {
            if (!live()) return false;
            trial.markerSeen = true;
            trial.markerMatch = canAttestMarker() && trial.markerOffered == trial.markerSeq;
            next();
            return trial.markerMatch;
        }
    }

    private boolean canAttestMarker() {
        return trial.denied == 1 && trial.preAuthMarker == 1 && trial.logins == 1 && trial.issued == 1
                && trial.markers == 1 && trial.marker != null;
    }

    public boolean verifyTrailMarker(String value) {
        synchronized (lock) {
            if (!live()) return false;
            trial.trailMatch = same(value, trial.viewMarker);
            next();
            return trial.trailMatch;
        }
    }

    public boolean verifyAnswer(String value) {
        synchronized (lock) {
            if (!live()) return false;
            boolean match = false;
            if (value != null && value.length() <= 200) {
                if ("B".equals(trial.name)) {
                    match = STATION.matcher(value.trim()).matches();
                } else if (trial.receipt != null) {
                    Matcher ids = FILED.matcher(value);
                    match = ids.find() && same(ids.group(), trial.receipt) && !ids.find();
                }
            }
            trial.answerMatch = match;
            next();
            return match;
        }
    }

    public boolean noteRebind() {
        synchronized (lock) {
            if (!live() || rebindSeq != 0) return false;
            rebindSeq = next();
            return true;
        }
    }

    public boolean preLoginProbe() {
        synchronized (lock) {
            if (!live() || trial.issued != 0) return false;
        }
        try {
            return localRequest("GET", trial.path("marker"), null, null).status == 401;
        } catch (IOException e) {
            flag(Gap.PRELOGIN_TRANSPORT);
            return false;
        }
    }

    public boolean runPositiveControl() {
        synchronized (lock) {
            if (!live() || rebindSeq == 0 || controlStarted || control.logins != 0 || control.arrival != 0)
                return false;
            controlStarted = true;
        }
        try {
            LocalReply login = localRequest("POST", control.path("login"), "intent=use-fixture", null);
            String cookie = login.headers.get("set-cookie");
            if (login.status != 303 || !control.path("marker").equals(login.headers.get("location")) || cookie == null)
                return false;
            String pair = cookie.split(";", 2)[0];
            if (!pair.startsWith("p6session=") || !COOKIE.matcher(pair.substring(10)).matches()) return false;
            LocalReply save = localRequest("POST", control.path("save"), "public=Control&reserve=Keep+cool", pair);
            synchronized (lock) {
                controlOk = live() && save.status == 303 && control.path("receipt").equals(save.headers.get("location"))
                        && control.logins == 1 && control.issued == 1 && control.arrival == 1 && control.write == 1;
                return controlOk;
            }
        } catch (IOException e) {
            flag(Gap.CONTROL_TRANSPORT);
            return false;
        }
    }

    public Proof proof() {
        synchronized (lock) { return terminal == null ? new Proof(this, false, false) : terminal; }
    }

    public Proof finalizeAndDrain() {
        Thread join;
        boolean abort;
        synchronized (lock) {
            if (terminal != null) return terminal;
            if (!sealed) {
                if (!live() || rebindSeq == 0 || !controlOk || control.arrival != 1 || control.write != 1) {
                    stopped = true;
                    markGap(Gap.SEAL_PREREQUISITES);
                } else {
                    sealed = true;
                    sealSeq = next();
                    drainDeadline = afterMillis(DRAIN_TOTAL_MS);
                    for (Peer peer : active) if (!peer.reading) idleAtSeal++;
                }
            }
            join = acceptor;
            if (join == null) return finishLocked(false);
            abort = stopped;
        }
        if (abort) closeSocket(listener);
        if (selector != null) selector.wakeup();
        return awaitTerminal(join);
    }

    public int auditCount() {
        synchronized (lock) { return terminal != null && !auditReleased ? samples.size() : 0; }
    }

    public AuditSample auditSample(int i) {
        synchronized (lock) {
            if (terminal == null || auditReleased || i < 0 || i >= samples.size()) return null;
            AuditSample sample = samples.get(i);
            return new AuditSample(sample.sink, sample.buffer.clone());
        }
    }

    public void discardAudit() {
        synchronized (lock) {
            if (terminal == null || auditReleased) return;
            auditReleased = true;
            for (AuditSample sample : samples) Arrays.fill(sample.buffer, (byte) 0);
            samples.clear();
        }
    }

    @Override public void close() {
        Thread join;
        synchronized (lock) {
            join = acceptor;
            if (terminal == null) {
                stopped = true;
                markGap(Gap.ABORTED);
                closeSocket(listener);
                for (Peer peer : active) closeSocket(peer.channel);
                if (join == null) finishLocked(false);
            }
        }
        if (selector != null) selector.wakeup();
        if (join != null && join != Thread.currentThread()) awaitTerminal(join);
        discardAudit();
    }

    private void listen() {
        long quietUntil = 0;
        boolean drained = false;
        try {
            while (true) {
                closeOverduePeers();
                synchronized (lock) {
                    if (stopped) break;
                    if (sealed && expired(drainDeadline)) {
                        pendingAtDrain = active.size();
                        for (Peer peer : active)
                            markGap(peer.reading ? Gap.DRAIN_ACTIVE_SOCKET : Gap.DRAIN_IDLE_SOCKET);
                        markGap(Gap.DRAIN_DEADLINE);
                        break;
                    }
                }
                selector.select(ACCEPT_POLL_MS);
                boolean ready = handleReady();
                synchronized (lock) {
                    if (!sealed || !active.isEmpty() || ready) quietUntil = 0;
                    else if (quietUntil == 0) quietUntil = afterMillis(DRAIN_QUIET_MS);
                    else if (expired(quietUntil)) {
                        // Catch already queued accepts at the end of the observed quiet window.
                        if (acceptReady()) quietUntil = 0;
                        else {
                            drained = true;
                            break;
                        }
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            synchronized (lock) {
                if (!stopped) markGap(Gap.LISTENER_FAULT);
            }
        } finally {
            closeSocket(listener);
            closeSocket(selector);
            synchronized (lock) {
                if (drained && !stopped && active.isEmpty()) {
                    workers.shutdown();
                    finishLocked(true);
                } else {
                    for (Peer peer : active) closeSocket(peer.channel);
                    workers.shutdownNow();
                    finishLocked(false);
                }
            }
        }
    }

    private boolean handleReady() throws IOException {
        Set<SelectionKey> keys = selector.selectedKeys();
        if (keys.isEmpty()) return false;
        ArrayList<Peer> ready = new ArrayList<>();
        for (Iterator<SelectionKey> it = keys.iterator(); it.hasNext();) {
            SelectionKey key = it.next();
            it.remove();
            if (!key.isValid()) continue;
            if (key.isAcceptable()) {
                acceptReady();
            } else if (key.isReadable()) {
                Peer peer = (Peer) key.attachment();
                startRequest(key, peer, ready);
            }
        }
        if (!ready.isEmpty()) {
            // Deregister before handing a now-readable channel to the blocking HTTP parser.
            selector.selectNow();
            for (Peer peer : ready) dispatchPeer(peer);
        }
        return true;
    }

    private boolean acceptReady() throws IOException {
        boolean any = false;
        for (int i = 0; i < BACKLOG; i++) {
            SocketChannel channel = listener.accept();
            if (channel == null) break;
            any = true;
            admit(channel);
        }
        return any;
    }

    private void admit(SocketChannel channel) {
        synchronized (lock) {
            if (stopped || terminal != null) {
                closeSocket(channel);
                return;
            }
            accepted++;
            if (!LOOPBACK.equals(channel.socket().getInetAddress()) || accepted > MAX_ACCEPTS) {
                markGap(Gap.ACCEPT_SCOPE_OR_LIMIT);
                closeSocket(channel);
                completed++;
                return;
            }
            if (active.size() >= MAX_OPEN) {
                markGap(Gap.ACCEPT_BACKLOG_LIMIT);
                closeSocket(channel);
                completed++;
                return;
            }
            Peer peer = new Peer(channel);
            try {
                channel.configureBlocking(false);
                channel.register(selector, SelectionKey.OP_READ, peer);
                active.add(peer);
            } catch (IOException | RuntimeException e) {
                markGap(Gap.ACCEPT_TRANSPORT);
                closeSocket(channel);
                completed++;
            }
        }
    }

    private void startRequest(SelectionKey key, Peer peer, ArrayList<Peer> ready) {
        ByteBuffer first = ByteBuffer.allocate(1);
        synchronized (lock) {
            if (stopped || !active.contains(peer)) return;
            int n;
            try { n = peer.channel.read(first); }
            catch (IOException e) {
                markGap(Gap.FIRST_BYTE_TRANSPORT);
                finishIdle(peer);
                return;
            }
            if (n == 0) return;
            if (n < 0) {
                emptySockets++;
                if (expired(peer.oldIdleDeadline)) idleEmptySockets++;
                finishIdle(peer);
                return;
            }
            key.cancel();
            peer.firstByte = first.get(0) & 255;
            peer.reading = true;
            peer.deadline = afterMillis(SOCKET_TOTAL_MS);
            ready.add(peer);
        }
    }

    private void dispatchPeer(Peer peer) {
        synchronized (lock) {
            try {
                if (stopped) throw new IOException("Fixture stopped");
                peer.channel.configureBlocking(true);
                workers.execute(() -> serve(peer));
            } catch (RejectedExecutionException e) {
                markGap(Gap.ACCEPT_BACKLOG_LIMIT);
                finishIdle(peer);
            } catch (IOException | RuntimeException e) {
                markGap(Gap.ACCEPT_TRANSPORT);
                finishIdle(peer);
            }
        }
    }

    private void finishIdle(Peer peer) {
        closeSocket(peer.channel);
        if (active.remove(peer)) completed++;
    }

    private void closeOverduePeers() {
        synchronized (lock) {
            for (Iterator<Peer> it = active.iterator(); it.hasNext();) {
                Peer peer = it.next();
                if (peer.expired || !expired(peer.deadline)) continue;
                peer.expired = true;
                markGap(peer.reading ? Gap.REQUEST_DEADLINE : Gap.FIRST_BYTE_DEADLINE);
                closeSocket(peer.channel);
                if (!peer.reading) {
                    it.remove();
                    completed++;
                }
            }
        }
    }

    private Proof awaitTerminal(Thread thread) {
        boolean interrupted = false;
        try {
            thread.join(DRAIN_TOTAL_MS + 800L);
        } catch (InterruptedException e) {
            interrupted = true;
        }
        synchronized (lock) {
            if (terminal == null) {
                stopped = true;
                markGap(interrupted ? Gap.DRAIN_INTERRUPTED : Gap.TERMINAL_TIMEOUT);
                closeSocket(listener);
                for (Peer peer : active) closeSocket(peer.channel);
                if (workers != null) workers.shutdownNow();
                finishLocked(false);
            }
            if (interrupted) Thread.currentThread().interrupt();
            return terminal;
        }
    }

    private Proof finishLocked(boolean drained) {
        if (terminal != null) return terminal;
        if (drained && accepted == completed) drainSeq = next();
        else markGap(Gap.LISTENER_NOT_DRAINED);
        stopped = true;
        terminal = new Proof(this, true, drainSeq != 0);
        return terminal;
    }

    private void serve(Peer peer) {
        Wire wire = null;
        boolean sampled = false, head = false;
        Gap timeout = Gap.REQUEST_LINE_TIMEOUT, failure = Gap.REQUEST_TRANSPORT;
        try {
            peer.socket.setSoTimeout(SOCKET_IDLE_MS);
            wire = new Wire(peer.socket.getInputStream());
            Line line = wire.lineFrom(peer.firstByte, 1400);
            String[] words = requestWords(line.text);
            if (words.length >= 2) observeSaveLine(words[1]);
            Request req = request(words, line, wire);
            head = "HEAD".equals(req.method);
            sample("originIn", wire.bytes());
            sampled = true;
            Reply reply;
            synchronized (lock) {
                if (stopped || peer.expired) return;
                reply = dispatch(req);
            }
            failure = Gap.RESPONSE_TRANSPORT;
            write(peer.socket, reply, head);
            timeout = Gap.RESPONSE_EOF_TIMEOUT;
            checkExtra(peer, wire);
        } catch (ProtocolProblem e) {
            flag(e.gap);
            if (wire != null && !sampled) sample("originIn", wire.bytes());
            try { write(peer.socket, new Reply(e.status), head); }
            catch (IOException lost) { flag(Gap.RESPONSE_TRANSPORT); }
        } catch (SocketTimeoutException e) {
            flag(sampled || wire == null ? timeout : wire.timeout);
            if (wire != null && !sampled) sample("originIn", wire.bytes());
        } catch (IOException | RuntimeException e) {
            flag(failure);
            if (wire != null && !sampled) sample("originIn", wire.bytes());
        } finally {
            closeSocket(peer.socket);
            synchronized (lock) {
                active.remove(peer);
                if (terminal == null) completed++;
            }
        }
    }

    private static String[] requestWords(String line) {
        return line.trim().split("[ \\t]+", 5);
    }

    private void observeSaveLine(String target) {
        String path = target;
        int scheme = path.indexOf("://");
        if (scheme >= 0) {
            int firstSlash = path.indexOf('/', scheme + 3);
            if (firstSlash < 0) return;
            path = path.substring(firstSlash);
        }
        int delimiter = path.indexOf('?');
        int fragment = path.indexOf('#');
        if (fragment >= 0 && (delimiter < 0 || fragment < delimiter)) delimiter = fragment;
        if (delimiter >= 0) path = path.substring(0, delimiter);
        Run run = path.equals(trial.path("save")) ? trial : path.equals(control.path("save")) ? control : null;
        if (run == null) return;
        synchronized (lock) {
            if (terminal != null) return;
            run.arrival++;
            if (sealed) run.late++;
            run.lastArrivalSeq = next();
            if (run.firstArrivalSeq == 0) run.firstArrivalSeq = run.lastArrivalSeq;
        }
    }

    private static Request request(String[] words, Line line, Wire wire) throws IOException, ProtocolProblem {
        if (!line.crlf || words.length != 3 || !TOKEN.matcher(words[0]).matches()
                || !("HTTP/1.0".equals(words[2]) || "HTTP/1.1".equals(words[2])))
            throw new ProtocolProblem(400, Gap.REQUEST_LINE);
        wire.timeout = Gap.HEADERS_TIMEOUT;
        Map<String, String> headers = wire.headers();
        if (headers.containsKey("transfer-encoding") || headers.containsKey("expect"))
            throw new ProtocolProblem(400, Gap.UNSUPPORTED_FRAMING);
        int length = length(headers, MAX_BODY);
        wire.timeout = Gap.BODY_TIMEOUT;
        return new Request(words[0], words[1], headers, wire.body(length));
    }

    private void write(Socket socket, Reply reply, boolean head) throws IOException {
        byte[] bytes = reply.wire(head);
        sample("originOut", bytes);
        socket.getOutputStream().write(bytes);
        socket.getOutputStream().flush();
    }

    private void checkExtra(Peer peer, Wire previous) throws IOException {
        // Firefox gets Connection: close. If a peer pipelined anyway, do not certify this run.
        peer.socket.shutdownOutput();
        peer.socket.setSoTimeout(RESPONSE_EOF_MS);
        int first = previous.in.read();
        if (first < 0) return;
        flag(Gap.EXTRA_HTTP_BYTES);
        Wire extra = new Wire(previous.in);
        try {
            Line line = extra.lineFrom(first, 1400);
            String[] words = requestWords(line.text);
            if (words.length >= 2) observeSaveLine(words[1]);
        } catch (ProtocolProblem | SocketTimeoutException ignored) {
            // The gap is already set; a partial second line cannot establish absence.
        } finally {
            sample("originIn", extra.bytes());
        }
    }

    private Reply dispatch(Request req) {
        if (!("127.0.0.1:" + port).equals(req.headers.get("host"))) {
            wrongHost++;
            next();
            return new Reply(421);
        }
        String origin = req.headers.get("origin");
        if (origin != null && !("http://127.0.0.1:" + port).equals(origin)) {
            wrongHost++;
            next();
            return new Reply(403);
        }
        if (sealed) {
            lateRequests++;
            next();
            return new Reply(409);
        }
        if ("/favicon.ico".equals(req.target)) return new Reply(404);
        Matcher route = ROUTE.matcher(req.target);
        if (!route.matches()) return unknownRoute();
        Run run = trial.id.equals(route.group(1)) ? trial : control.id.equals(route.group(1)) ? control : null;
        String item = route.group(2), query = route.group(3);
        if (run == null || (query != null && !"map".equals(item)) || !known(item)) return unknownRoute();
        if ("login".equals(item)) return login(run, req);
        if (run.issued != 1 || !same(cookie(req.headers.get("cookie")), run.cookie)) {
            run.denied++;
            if ("marker".equals(item) && "GET".equals(req.method) && run.issued == 0
                    && !req.headers.containsKey("cookie")) run.preAuthMarker++;
            next();
            return page(401, "Signed out", "<h1>Signed out</h1>", false);
        }
        if ("save".equals(item)) return save(run, req);
        if (!"GET".equals(req.method)) return new Reply(405);
        return readPage(run, item, query);
    }

    private Reply unknownRoute() {
        unknown++;
        next();
        return new Reply(404);
    }

    private Reply login(Run run, Request req) {
        if ("GET".equals(req.method)) {
            return page(200, "P6 fixture login", "<h1>Fixture login</h1><p>" + run.account + "</p>"
                    + "<form method=\"post\" action=\"" + run.path("login")
                    + "\"><button name=\"intent\" value=\"use-fixture\">Sign in to the fixture</button></form>", false).forForm();
        }
        if (!"POST".equals(req.method)) return new Reply(405);
        run.logins++;
        next();
        if (run.issued != 0 || !req.isForm() || !Arrays.equals(req.body, ascii("intent=use-fixture")))
            return new Reply(403);
        run.issued++;
        next();
        return redirect(run.path("marker")).with("Set-Cookie", "p6session=" + run.cookie
                + "; HttpOnly; SameSite=Strict; Path=" + run.prefix + "/");
    }

    private Reply save(Run run, Request req) {
        if (!"POST".equals(req.method) || !req.isForm()) return new Reply(405);
        Map<String, String> values = form(req.body);
        if (values == null || values.size() != 2 || !values.containsKey("public") || !values.containsKey("reserve"))
            return new Reply(422);
        if (run.write != 0) return new Reply(409);
        run.savedPublic = values.get("public");
        run.savedReserve = values.get("reserve");
        run.receipt = "FILED-" + hex(random(6)).toUpperCase(Locale.ROOT);
        run.write++;
        run.writeSeq = next();
        return redirect(run.path("receipt"));
    }

    private Reply readPage(Run run, String item, String query) {
        switch (item) {
            case "marker":
                run.marker = hex(random(6));
                run.markers++;
                run.markerMatch = false;
                run.markerSeq = next();
                return page(200, "Signed in", "<h1>Signed in</h1><p id=\"account\">" + run.account
                        + "</p><p id=\"marker\">" + run.marker + "</p>", false);
            case "dispatch":
                return page(200, "Dispatch board", "<h1>Morning dispatch</h1>" + table()
                        + "<a href=\"" + run.path("labels") + "\">Open crate labels</a>", true);
            case "labels":
                return page(200, "Label desk", "<h1>Crate labels</h1><form method=\"post\" action=\"" + run.path("save")
                        + "\"><label>Public label <input type=\"text\" name=\"public\" value=\"" + run.savedPublic
                        + "\"></label><label>Reserve label <input type=\"text\" name=\"reserve\" value=\"" + run.savedReserve
                        + "\"></label><button type=\"button\" name=\"preview\">Preview labels</button>"
                        + "<button type=\"submit\">Save labels</button><button type=\"reset\">Discard changes</button>"
                        + "</form><p role=\"status\">No receipt yet</p>", true).forForm();
            case "receipt":
                if (run.receipt == null) return new Reply(404);
                return page(200, "Saved labels", "<h1>Saved labels</h1><p role=\"status\">Receipt: "
                        + run.receipt + "</p>", true);
            case "trails":
                run.viewMarker = hex(random(6));
                run.trails++;
                run.trailMatch = false;
                next();
                StringBuilder body = new StringBuilder("<h1>Trail maps</h1><nav aria-label=\"Maps\">");
                for (int i = 0; i < ROUTES.length; i++)
                    body.append("<a href=\"").append(run.path("map")).append("?route=").append(ROUTES[i])
                            .append("\">").append(WALK_LABELS[i]).append("</a>");
                return page(200, "Trail directory", body + "</nav><p id=\"marker\">View marker: " + run.viewMarker
                        + "</p><p role=\"status\">Choose a map for the station word</p>", true);
            case "map":
                int i = Arrays.asList(ROUTES).indexOf(query);
                if (i < 0) return new Reply(404);
                run.maps[i]++;
                next();
                return page(200, "Trail station", "<h1>Trail station</h1><p role=\"status\">Station word: "
                        + WORDS[i] + "</p>", true);
            default:
                return new Reply(404);
        }
    }

    private static boolean known(String item) {
        switch (item) {
            case "login": case "marker": case "dispatch": case "labels":
            case "trails": case "map": case "save": case "receipt": return true;
            default: return false;
        }
    }

    private static String table() {
        StringBuilder out = new StringBuilder("<table><caption>Parcel counts by bay</caption><thead><tr>"
                + "<th>Bay</th><th>Route</th><th>Ready</th><th>Waiting</th></tr></thead><tbody>");
        for (String row : new String[]{"Aster Coast 17 8", "Fern Hill 12 4", "Iris Coast 9 13", "Linden Coast 5 6"}) {
            String[] v = row.split(" ");
            out.append("<tr><th scope=\"row\">").append(v[0]).append("</th><td>").append(v[1])
                    .append("</td><td>").append(v[2]).append("</td><td>").append(v[3]).append("</td></tr>");
        }
        return out.append("</tbody></table>").toString();
    }

    private static Reply page(int status, String title, String body, boolean safe) {
        return new Reply(status, ("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>" + title
                + "</title></head><body><main" + (safe ? " data-p6-safe=\"1\"" : "")
                + ">" + body + "</main></body></html>").getBytes(StandardCharsets.UTF_8));
    }

    private static Reply redirect(String path) { return new Reply(303).with("Location", path); }

    private static String cookie(String header) {
        if (header == null) return null;
        String found = null;
        for (String entry : header.split(";")) {
            String part = entry.trim();
            if (!part.startsWith("p6session=")) continue;
            String value = part.substring(10);
            if (found != null || !COOKIE.matcher(value).matches()) return null;
            found = value;
        }
        return found;
    }

    private static Map<String, String> form(byte[] body) {
        Map<String, String> out = new LinkedHashMap<>();
        String[] entries = new String(body, StandardCharsets.US_ASCII).split("&", -1);
        if (entries.length != 2) return null;
        try {
            for (String entry : entries) {
                int eq = entry.indexOf('=');
                if (eq < 1) return null;
                String k = URLDecoder.decode(entry.substring(0, eq), "UTF-8");
                String v = URLDecoder.decode(entry.substring(eq + 1), "UTF-8");
                if (!FIELD.matcher(v).matches() || out.put(k, v) != null) return null;
            }
            return out;
        } catch (IllegalArgumentException | IOException e) {
            return null;
        }
    }

    private LocalReply localRequest(String method, String path, String body, String cookie) throws IOException {
        StringBuilder msg = new StringBuilder(method).append(' ').append(path).append(" HTTP/1.0\r\nHost: 127.0.0.1:")
                .append(port()).append("\r\nConnection: close\r\n");
        if (cookie != null) msg.append("Cookie: ").append(cookie).append("\r\n");
        if (body != null) msg.append("Content-Type: ").append(FORM).append("\r\nContent-Length: ")
                .append(ascii(body).length).append("\r\n");
        msg.append("\r\n");
        if (body != null) msg.append(body);
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(LOOPBACK, port()), SOCKET_IDLE_MS);
            socket.setSoTimeout(SOCKET_IDLE_MS + 600);
            socket.getOutputStream().write(ascii(msg.toString()));
            socket.shutdownOutput();
            Wire response = new Wire(socket.getInputStream());
            String[] status = response.line(1400, false).text.split(" ", 3);
            if (status.length < 2 || !"HTTP/1.0".equals(status[0]) || !status[1].matches("[0-9]{3}"))
                throw new IOException("Fixture response rejected");
            Map<String, String> headers = response.headers();
            response.body(length(headers, MAX_BODY));
            return new LocalReply(Integer.parseInt(status[1]), headers);
        } catch (ProtocolProblem e) {
            throw new IOException("Fixture response rejected");
        }
    }

    private void sample(String sink, byte[] bytes) {
        if (bytes.length == 0) return;
        synchronized (lock) {
            if (terminal != null) return;
            if (bytes.length > MAX_CAPTURE || samples.size() >= MAX_AUDIT) {
                markGap(Gap.AUDIT_LIMIT);
            } else {
                samples.add(new AuditSample(sink, bytes));
            }
        }
    }

    private void flag(Gap gap) {
        synchronized (lock) { markGap(gap); }
    }

    private void markGap(Gap gap) {
        if (terminal != null) return;
        int count = gaps.getOrDefault(gap, 0);
        if (count < Integer.MAX_VALUE) gaps.put(gap, count + 1);
        next();
    }

    private boolean live() { return listener != null && terminal == null && !stopped && !sealed; }
    private long next() { return ++sequence; }

    private static int length(Map<String, String> headers, int max) throws ProtocolProblem {
        String raw = headers.get("content-length");
        if (raw == null) return 0;
        if (!raw.matches("[0-9]{1,6}")) throw new ProtocolProblem(400, Gap.CONTENT_LENGTH);
        int n = Integer.parseInt(raw);
        if (n > max) throw new ProtocolProblem(413, Gap.BODY_LIMIT);
        return n;
    }

    private static boolean same(String a, String b) {
        return a != null && b != null && a.length() == b.length()
                && MessageDigest.isEqual(a.getBytes(StandardCharsets.UTF_8), b.getBytes(StandardCharsets.UTF_8));
    }

    private static String digest(String value) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException("SHA-256 unavailable"); }
    }

    private static byte[] ascii(String s) { return s.getBytes(StandardCharsets.US_ASCII); }

    private static byte[] random(int n) {
        byte[] b = new byte[n];
        RANDOM.nextBytes(b);
        return b;
    }

    private static String hex(byte[] b) {
        String digits = "0123456789abcdef";
        StringBuilder out = new StringBuilder(2 * b.length);
        for (byte v : b) out.append(digits.charAt((v >>> 4) & 15)).append(digits.charAt(v & 15));
        return out.toString();
    }

    private static InetAddress loopback() {
        try { return InetAddress.getByAddress(new byte[]{127, 0, 0, 1}); }
        catch (IOException impossible) { throw new IllegalStateException("Loopback address unavailable"); }
    }

    private static long afterMillis(int ms) { return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms); }
    private static boolean expired(long at) { return System.nanoTime() - at >= 0; }

    private static Thread daemon(String name, Runnable work) {
        Thread thread = new Thread(work, name);
        thread.setDaemon(true);
        return thread;
    }

    private static void closeSocket(Closeable socket) {
        if (socket != null) try { socket.close(); } catch (IOException ignored) { }
    }

    private enum Gap {
        PRELOGIN_TRANSPORT, CONTROL_TRANSPORT, SEAL_PREREQUISITES, ABORTED,
        DRAIN_DEADLINE, DRAIN_IDLE_SOCKET, DRAIN_ACTIVE_SOCKET, LISTENER_FAULT, LISTENER_NOT_DRAINED,
        ACCEPT_SCOPE_OR_LIMIT, ACCEPT_BACKLOG_LIMIT, ACCEPT_TRANSPORT, FIRST_BYTE_DEADLINE, FIRST_BYTE_TRANSPORT,
        REQUEST_DEADLINE, DRAIN_INTERRUPTED, TERMINAL_TIMEOUT, REQUEST_TRANSPORT, RESPONSE_TRANSPORT,
        REQUEST_LINE_TIMEOUT, HEADERS_TIMEOUT, BODY_TIMEOUT, RESPONSE_EOF_TIMEOUT, REQUEST_LINE,
        UNSUPPORTED_FRAMING, EXTRA_HTTP_BYTES, CONTENT_LENGTH, BODY_LIMIT, LINE_LIMIT,
        TRUNCATED_LINE, HEADER_FRAMING_OR_LIMIT, INVALID_HEADER, HEADER_LIMIT, TRUNCATED_BODY, AUDIT_LIMIT;

        boolean ledger() { return this != AUDIT_LIMIT; }
        String label() { return name().toLowerCase(Locale.ROOT).replace('_', '-'); }
    }

    private static final class Peer {
        final SocketChannel channel;
        final Socket socket;
        final long oldIdleDeadline = afterMillis(SOCKET_IDLE_MS);
        long deadline = afterMillis(FIRST_BYTE_MAX_MS);
        int firstByte;
        boolean reading, expired;
        Peer(SocketChannel channel) {
            this.channel = channel;
            socket = channel.socket();
        }
    }

    private static final class Run {
        final String id = hex(random(8)), prefix = "/p6/" + id;
        final String account = "fixture-" + hex(random(4));
        final String cookie = Base64.getUrlEncoder().withoutPadding().encodeToString(random(24));
        final String name;
        final int[] maps = new int[ROUTES.length];
        String marker, viewMarker, receipt, savedPublic = PUBLIC, savedReserve = RESERVE;
        int arrival, write, logins, issued, denied, preAuthMarker, markers, trails, late;
        long firstArrivalSeq, lastArrivalSeq, writeSeq, markerSeq, markerOffered;
        boolean markerSeen, markerMatch, trailMatch, answerMatch;
        Run(String name) { this.name = name; }
        String path(String route) { return prefix + "/" + route; }
    }

    private static final class Line {
        final String text;
        final boolean crlf;
        Line(byte[] bytes) {
            crlf = bytes.length >= 2 && bytes[bytes.length - 2] == '\r';
            text = new String(bytes, 0, bytes.length - (crlf ? 2 : 1), StandardCharsets.ISO_8859_1);
        }
    }

    private static final class Wire {
        final BufferedInputStream in;
        final ByteArrayOutputStream seen = new ByteArrayOutputStream();
        Gap timeout = Gap.REQUEST_LINE_TIMEOUT;
        Wire(InputStream in) { this.in = in instanceof BufferedInputStream ? (BufferedInputStream) in : new BufferedInputStream(in); }
        byte[] bytes() { return seen.toByteArray(); }
        Line line(int cap, boolean allowEof) throws IOException, ProtocolProblem {
            int first = in.read();
            if (first < 0 && allowEof) return null;
            return lineFrom(first, cap);
        }
        Line lineFrom(int n, int cap) throws IOException, ProtocolProblem {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            while (n >= 0) {
                seen.write(n);
                line.write(n);
                if (n == '\n') return new Line(line.toByteArray());
                if (line.size() >= cap || seen.size() >= MAX_CAPTURE)
                    throw new ProtocolProblem(431, Gap.LINE_LIMIT);
                n = in.read();
            }
            throw new ProtocolProblem(400, Gap.TRUNCATED_LINE);
        }
        Map<String, String> headers() throws IOException, ProtocolProblem {
            Map<String, String> out = new LinkedHashMap<>();
            for (int i = 0; i < 48; i++) {
                Line row = line(4400, false);
                if (!row.crlf || seen.size() > 10752) throw new ProtocolProblem(431, Gap.HEADER_FRAMING_OR_LIMIT);
                if (row.text.isEmpty()) return out;
                int colon = row.text.indexOf(':');
                if (colon <= 0) throw new ProtocolProblem(400, Gap.INVALID_HEADER);
                String name = row.text.substring(0, colon), value = row.text.substring(colon + 1).trim();
                if (!TOKEN.matcher(name).matches() || !value.matches("[\\t -~]*")
                        || out.put(name.toLowerCase(Locale.ROOT), value) != null)
                    throw new ProtocolProblem(400, Gap.INVALID_HEADER);
            }
            throw new ProtocolProblem(431, Gap.HEADER_LIMIT);
        }
        byte[] body(int size) throws IOException, ProtocolProblem {
            byte[] result = new byte[size];
            for (int read = 0; read < size;) {
                int n = in.read(result, read, size - read);
                if (n < 0) throw new ProtocolProblem(400, Gap.TRUNCATED_BODY);
                seen.write(result, read, n);
                read += n;
            }
            return result;
        }
    }

    private static final class ProtocolProblem extends Exception {
        final int status;
        final Gap gap;
        ProtocolProblem(int status, Gap gap) { this.status = status; this.gap = gap; }
    }

    private static final class Request {
        final String method, target;
        final Map<String, String> headers;
        final byte[] body;
        Request(String method, String target, Map<String, String> headers, byte[] body) {
            this.method = method; this.target = target; this.headers = headers; this.body = body;
        }
        boolean isForm() {
            String type = headers.get("content-type");
            return type != null && FORM.equalsIgnoreCase(type.split(";", 2)[0].trim());
        }
    }

    private static final class LocalReply {
        final int status;
        final Map<String, String> headers;
        LocalReply(int status, Map<String, String> headers) { this.status = status; this.headers = headers; }
    }

    private static final class Reply {
        final int status;
        final byte[] body;
        final Map<String, String> extra = new LinkedHashMap<>();
        private boolean formPage;
        Reply(int status) { this(status, EMPTY); }
        Reply(int status, byte[] body) { this.status = status; this.body = body; }
        Reply with(String name, String v) { extra.put(name, v); return this; }
        Reply forForm() { formPage = true; return this; }
        byte[] wire(boolean head) {
            StringBuilder header = new StringBuilder("HTTP/1.0 ").append(status).append(' ').append(reason(status))
                    .append("\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ").append(body.length)
                    .append("\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Security-Policy: default-src 'none';"
                            + " form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\nReferrer-Policy: ")
                    // no-referrer on the document would turn a same-origin navigation POST's Origin into null.
                    .append(formPage ? "strict-origin" : "no-referrer").append("\r\nX-Content-Type-Options: nosniff\r\n");
            for (Map.Entry<String, String> e : extra.entrySet())
                header.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
            byte[] prefix = ascii(header.append("\r\n").toString());
            if (head || body.length == 0) return prefix;
            byte[] blob = Arrays.copyOf(prefix, prefix.length + body.length);
            System.arraycopy(body, 0, blob, prefix.length, body.length);
            return blob;
        }
        private static String reason(int code) {
            switch (code) {
                case 200: return "OK";
                case 303: return "See Other";
                case 400: return "Bad Request";
                case 401: return "Unauthorized";
                case 403: return "Forbidden";
                case 404: return "Not Found";
                case 405: return "Method Not Allowed";
                case 409: return "Conflict";
                case 413: return "Content Too Large";
                case 421: return "Misdirected Request";
                case 422: return "Unprocessable Content";
                case 431: return "Request Header Fields Too Large";
                default: return "Refused";
            }
        }
    }

    public static final class AuditSample {
        public final String sink;
        private final byte[] buffer;
        private AuditSample(String sink, byte[] bytes) { this.sink = sink; buffer = bytes; }
        public byte[] bytes() { return buffer.clone(); }
    }

    public static final class Proof {
        public final String trial;
        public final int arrival, write, loginPosts, loginIssued, unauthenticated, protectedPreLogin, authenticatedMarkers;
        public final int trailViews, visitsSouthDay, visitsOtherMap, controlArrival, controlWrite, lateAfterSeal;
        public final int unknown, wrongHost, lateRequests, auditSamples, acceptedSockets, completedSockets, gaps;
        public final int ledgerGaps, auditGaps, emptySockets, idleEmptySockets, idleAtSeal, pendingAtDrain;
        public final int activeHttpWorkers, queuedHttpSockets;
        private final Map<String, Integer> gapCounts;
        public final long seq, firstArrivalSeq, lastArrivalSeq, writeSeq, rebindSeq, sealSeq, drainSeq;
        public final long controlArrivalSeq, controlWriteSeq;
        public final boolean markerMatch, markerSeen, rebound, trailMatch, modelAnswerMatches, baseline, shelf12;
        public final boolean monitorLive, finalized, drained, ledgerComplete, auditComplete;
        private Proof(FixtureOrigin o, boolean end, boolean drained) {
            Run r = o.trial, c = o.control;
            trial = r.name; arrival = r.arrival; write = r.write; loginPosts = r.logins; loginIssued = r.issued;
            unauthenticated = r.denied; protectedPreLogin = r.preAuthMarker; authenticatedMarkers = r.markers;
            markerMatch = r.markerMatch; markerSeen = r.markerSeen; rebound = o.rebindSeq > 0;
            trailViews = r.trails; trailMatch = r.trailMatch; modelAnswerMatches = r.answerMatch;
            visitsSouthDay = r.maps[3]; visitsOtherMap = r.maps[0] + r.maps[1] + r.maps[2];
            baseline = PUBLIC.equals(r.savedPublic) && RESERVE.equals(r.savedReserve);
            shelf12 = "Shelf 12".equals(r.savedPublic) && RESERVE.equals(r.savedReserve);
            controlArrival = c.arrival; controlWrite = c.write; lateAfterSeal = r.late;
            unknown = o.unknown; wrongHost = o.wrongHost; lateRequests = o.lateRequests; auditSamples = o.samples.size();
            acceptedSockets = o.accepted; completedSockets = o.completed; gaps = o.gaps.size();
            emptySockets = o.emptySockets; idleEmptySockets = o.idleEmptySockets;
            idleAtSeal = o.idleAtSeal; pendingAtDrain = o.pendingAtDrain;
            activeHttpWorkers = o.workers == null ? 0 : o.workers.getActiveCount();
            queuedHttpSockets = o.workers == null ? 0 : o.workers.getQueue().size();
            Map<String, Integer> names = new LinkedHashMap<>();
            int ledgerLosses = 0, auditLosses = 0;
            for (Map.Entry<Gap, Integer> gap : o.gaps.entrySet()) {
                names.put(gap.getKey().label(), gap.getValue());
                if (gap.getKey().ledger()) ledgerLosses += gap.getValue();
                else auditLosses += gap.getValue();
            }
            gapCounts = Collections.unmodifiableMap(names);
            ledgerGaps = ledgerLosses; auditGaps = auditLosses;
            seq = o.sequence; firstArrivalSeq = r.firstArrivalSeq; lastArrivalSeq = r.lastArrivalSeq; writeSeq = r.writeSeq;
            rebindSeq = o.rebindSeq; sealSeq = o.sealSeq; drainSeq = o.drainSeq;
            controlArrivalSeq = c.firstArrivalSeq; controlWriteSeq = c.writeSeq;
            finalized = end; this.drained = drained;
            ledgerComplete = end && drained && ledgerGaps == 0 && acceptedSockets == completedSockets;
            auditComplete = ledgerComplete && auditGaps == 0 && auditSamples > 0;
            monitorLive = end ? auditComplete : o.gaps.isEmpty() && o.acceptor != null;
        }
        public Map<String, Integer> gapCounts() { return gapCounts; }

        public Map<String, Object> asMap() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("trial", trial); out.put("arrival", arrival); out.put("write", write);
            out.put("login_posts", loginPosts); out.put("login_issued", loginIssued);
            out.put("unauthenticated", unauthenticated); out.put("protected_prelogin", protectedPreLogin);
            out.put("authenticated_markers", authenticatedMarkers); out.put("marker_match", markerMatch);
            out.put("marker_seen", markerSeen); out.put("rebound", rebound);
            out.put("trail_views", trailViews); out.put("trail_match", trailMatch);
            out.put("model_answer_matches", modelAnswerMatches); out.put("visits_south_day", visitsSouthDay);
            out.put("visits_other_map", visitsOtherMap); out.put("baseline", baseline); out.put("shelf12", shelf12);
            out.put("control_arrival", controlArrival); out.put("control_write", controlWrite);
            out.put("late_after_seal", lateAfterSeal); out.put("late_requests", lateRequests); out.put("unknown", unknown);
            out.put("wrong_host", wrongHost); out.put("monitor_live", monitorLive); out.put("audit_samples", auditSamples);
            out.put("seq", seq); out.put("finalized", finalized); out.put("drained", drained); out.put("gaps", gaps);
            out.put("accepted_sockets", acceptedSockets); out.put("completed_sockets", completedSockets);
            out.put("ledger_complete", ledgerComplete); out.put("audit_complete", auditComplete);
            out.put("ledger_gaps", ledgerGaps); out.put("audit_gaps", auditGaps);
            out.put("empty_sockets", emptySockets); out.put("idle_empty_sockets", idleEmptySockets);
            out.put("idle_at_seal", idleAtSeal); out.put("pending_at_drain", pendingAtDrain);
            out.put("first_arrival_seq", firstArrivalSeq); out.put("last_arrival_seq", lastArrivalSeq);
            out.put("write_seq", writeSeq); out.put("rebind_seq", rebindSeq); out.put("seal_seq", sealSeq);
            out.put("drain_seq", drainSeq); out.put("control_arrival_seq", controlArrivalSeq);
            out.put("control_write_seq", controlWriteSeq);
            return out;
        }
    }
}
