package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.content.Context;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import static android.system.OsConstants.*;
import static online.vastraalabs.rivet.probe.p6.phone.companion.Wire.obj;

final class FileEvidence implements AutoCloseable {
    interface MatchPredicate { boolean matches(byte[] fileBytes); }

    private static final String PACKAGE = "online.vastraalabs.rivet.probe.p6.phone.quick.companion";
    private static final long POLL_MS = 1000;
    private static final int MAX_POLLS = 1200, MAX_ENTRIES = 128, MAX_TRACKED = 192;
    private static final int MAX_FILE = 1024 * 1024, MAX_POLL_BYTES = 4 * MAX_FILE;
    private static final long MAX_TOTAL_BYTES = 64L * MAX_FILE;
    private static final int READ = O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC;
    private static final Pattern CRASH = Pattern.compile(
        "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}(?:-[a-z0-9_-]{1,40})?\\.(?:dmp|extra)");
    private static final Pattern CAPTURE = Pattern.compile(
        "(?:screen[-_]?shot|capture|thumbnail)(?:[-_][a-z0-9._-]{1,100})?\\.(?:png|jpe?g|webp|gif|bmp|heic|avif)");

    private enum Scope { TOP, CRASH_DIR, CAPTURE_DIR }

    private final File data;
    private final MatchPredicate matches;
    private final Thread worker;
    private final Counts count = new Counts();
    private volatile boolean closed, ready;
    private volatile String published = obj("polls", 0, "controls", 0, "gaps",
        new JSONArray().put("not_started")).toString();

    FileEvidence(Context context, MatchPredicate matches) {
        File dir = context.getDataDir();
        this.data = PACKAGE.equals(context.getPackageName()) && dir != null
            && PACKAGE.equals(dir.getName()) ? dir : null;
        this.matches = matches;
        worker = new Thread(this::run, "P6-file-census");
        worker.setDaemon(true);
    }

    synchronized void start() {
        if (!closed && worker.getState() == Thread.State.NEW) worker.start();
    }

    boolean ready() { return ready && !closed; }

    JSONObject summary() {
        try { return new JSONObject(published); }
        catch (JSONException impossible) { return obj("gaps", new JSONArray().put("unavailable")); }
    }

    @Override public synchronized void close() {
        closed = true;
        worker.interrupt();
    }

    private void run() {
        try (Dir root = openRoot()) {
            if (!closed && proveControl(root)) count.controls = 1;
            while (!closed && count.polls < MAX_POLLS) {
                count.pollBytes = 0;
                poll(root);
                if (closed) break;
                count.polls++;
                ready = count.controls == 1 && count.checks > count.unreadable;
                publish();
                Thread.sleep(POLL_MS);
            }
            if (!closed) count.bounds++;
        } catch (InterruptedException e) {
            if (!closed) count.unreadable++;
            Thread.currentThread().interrupt();
        } catch (IOException | ErrnoException | RuntimeException e) {
            count.unreadable++;
        } finally {
            ready = false;
            count.finished = true;
            count.recent.clear();
            publish();
        }
    }

    private Dir openRoot() throws IOException, ErrnoException {
        if (data == null) throw new IOException();
        // Android can alias /data/user/0 to /data/data; only this OS-owned parent is resolved.
        File path = new File(data.getParentFile().getCanonicalFile(), PACKAGE);
        return Dir.open(path.getPath(), null);
    }

    private void poll(Dir root) {
        for (String name : new String[]{"files", "cache"}) {
            if (closed) return;
            try (Dir parent = child(root, name)) {
                if (parent == null) continue;
                scan(parent, Scope.TOP, count, matches);
                for (String crash : new String[]{"minidumps", "crash-reports"}) {
                    scanChild(parent, crash, Scope.CRASH_DIR);
                }
                for (String capture : new String[]{"screenshots", "captures"}) {
                    scanChild(parent, capture, Scope.CAPTURE_DIR);
                }
            } catch (IOException | ErrnoException | RuntimeException e) {
                count.unreadable++;
            }
        }
    }

    private Dir child(Dir parent, String name) throws IOException, ErrnoException {
        try {
            Dir child = Dir.open(parent.path(name), parent.stat);
            count.checks++;
            return child;
        } catch (ErrnoException e) {
            if (e.errno != ENOENT) throw e;
            count.checks++;
            count.absent++;
            return null;
        }
    }

    private void scanChild(Dir parent, String name, Scope scope) {
        if (closed) return;
        try (Dir dir = child(parent, name)) {
            if (dir != null) scan(dir, scope, count, matches);
        } catch (IOException | ErrnoException | RuntimeException e) {
            count.unreadable++;
        }
    }

    private boolean proveControl(Dir root) {
        String sandbox = "p6-file-control-" + UUID.randomUUID();
        String sample = UUID.randomUUID() + ".extra";
        byte[] expected = "P6 harmless file-monitor control.".getBytes(StandardCharsets.US_ASCII);
        boolean observed = false, made = false, removed = false;
        try {
            Os.mkdir(root.path(sandbox), 0700);
            made = true;
            try (Dir dir = Dir.open(root.path(sandbox), root.stat)) {
                try {
                    FileDescriptor fd = Os.open(dir.path(sample), O_WRONLY | O_CREAT | O_EXCL
                        | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC, 0600);
                    try {
                        int offset = 0;
                        while (offset < expected.length) {
                            int n = Os.write(fd, expected, offset, expected.length - offset);
                            if (n <= 0) throw new IOException();
                            offset += n;
                        }
                    } finally {
                        Os.close(fd);
                    }
                    Counts probe = new Counts();
                    scan(dir, Scope.CRASH_DIR, probe, b -> Arrays.equals(b, expected) && !matches.matches(b));
                    scan(dir, Scope.CAPTURE_DIR, probe, matches);
                    observed = probe.crashCandidates == 1 && probe.samples == 1 && probe.matches == 1
                        && probe.captureCandidates == 1 && probe.unreadable == 0 && probe.raced == 0;
                } finally {
                    Os.remove(dir.path(sample));
                }
            }
        } catch (IOException | ErrnoException | RuntimeException e) {
            observed = false;
            count.unreadable++;
        } finally {
            Arrays.fill(expected, (byte) 0);
            if (made) {
                try { Os.remove(root.path(sandbox)); removed = true; }
                catch (IOException | ErrnoException e) { count.cleanupFailures++; }
            }
        }
        return observed && removed;
    }

    private void scan(Dir dir, Scope scope, Counts into, MatchPredicate predicate) {
        try (DirectoryStream<Path> files = Files.newDirectoryStream(Paths.get(dir.anchor))) {
            int n = 0;
            for (Path item : files) {
                if (closed) return;
                if (++n > MAX_ENTRIES) { into.bounds++; return; }
                String name = item.getFileName().toString();
                String label = name.toLowerCase(Locale.ROOT);
                boolean capture = scope == Scope.CAPTURE_DIR
                    || (scope == Scope.TOP && CAPTURE.matcher(label).matches());
                boolean crash = !capture && CRASH.matcher(label).matches();
                if (!capture && !crash) {
                    if (scope == Scope.CRASH_DIR) into.unclassified++;
                    continue;
                }
                inspect(dir, name, capture, into, predicate);
            }
        } catch (IOException | DirectoryIteratorException | SecurityException e) {
            into.unreadable++;
        }
    }

    private void inspect(Dir dir, String name, boolean capture, Counts into, MatchPredicate predicate) {
        try {
            StructStat st = Os.lstat(dir.path(name));
            if (!regular(st, dir.stat)) { into.unreadable++; return; }
            String id = (capture ? "c:" : "d:") + st.st_dev + ":" + st.st_ino;
            StructStat old = into.recent.get(id);
            if (old != null && same(old, st)) return;
            if (into.recent.size() >= MAX_TRACKED && old == null) {
                into.bounds++;
                return;
            }
            if (capture) {
                into.captureCandidates++;
            } else {
                into.crashCandidates++;
                if (st.st_size > MAX_FILE) {
                    into.oversize++;
                } else if (st.st_size == 0) {
                    into.empty++;
                } else if (st.st_size < 0 || into.pollBytes + st.st_size > MAX_POLL_BYTES
                    || into.bytes + st.st_size > MAX_TOTAL_BYTES) {
                    into.bounds++;
                    return;
                } else if (!read(dir, name, st, into, predicate)) {
                    into.raced++;
                    return;
                }
            }
            into.recent.put(id, st);
        } catch (ErrnoException e) {
            if (e.errno == ENOENT) into.raced++;
            else into.unreadable++;
        } catch (IOException | RuntimeException e) {
            into.unreadable++;
        }
    }

    private boolean read(Dir dir, String name, StructStat before, Counts into, MatchPredicate predicate)
        throws IOException, ErrnoException {
        FileDescriptor fd = Os.open(dir.path(name), READ, 0);
        byte[] b = null;
        try {
            StructStat opened = Os.fstat(fd);
            if (!regular(opened, dir.stat) || !same(before, opened)) return false;
            b = new byte[(int) before.st_size];
            int offset = 0;
            while (offset < b.length) {
                if (closed) return false;
                int n = Os.read(fd, b, offset, b.length - offset);
                if (n <= 0) return false;
                offset += n;
                into.pollBytes += n;
                into.bytes += n;
            }
            // A positive is evidence even if the writer changed the file during this read.
            if (predicate.matches(b)) into.matches++;
            if (!same(opened, Os.fstat(fd))) return false;
            into.samples++;
            return true;
        } finally {
            if (b != null) Arrays.fill(b, (byte) 0);
            Os.close(fd);
        }
    }

    private static boolean regular(StructStat file, StructStat dir) {
        return S_ISREG(file.st_mode) && file.st_uid == Process.myUid()
            && file.st_dev == dir.st_dev && file.st_nlink == 1;
    }

    private static boolean same(StructStat a, StructStat b) {
        return a.st_dev == b.st_dev && a.st_ino == b.st_ino && a.st_uid == b.st_uid
            && a.st_mode == b.st_mode && a.st_nlink == b.st_nlink && a.st_size == b.st_size
            && a.st_mtim.equals(b.st_mtim) && a.st_ctim.equals(b.st_ctim);
    }

    private static final class Dir implements AutoCloseable {
        final ParcelFileDescriptor handle;
        final StructStat stat;
        final String anchor;
        private Dir(ParcelFileDescriptor handle, StructStat stat) {
            this.handle = handle;
            this.stat = stat;
            anchor = "/proc/self/fd/" + handle.getFd();
        }

        static Dir open(String path, StructStat parent) throws IOException, ErrnoException {
            FileDescriptor fd = Os.open(path, READ, 0);
            try {
                StructStat st = Os.fstat(fd);
                if (!S_ISDIR(st.st_mode) || st.st_uid != Process.myUid()
                    || (parent != null && st.st_dev != parent.st_dev)) throw new IOException();
                return new Dir(ParcelFileDescriptor.dup(fd), st);
            } finally {
                Os.close(fd);
            }
        }

        String path(String name) throws IOException {
            // Pin the parent FD before looking up a single no-follow child name.
            if (name.isEmpty() || name.equals(".") || name.equals("..")
                || name.indexOf('/') >= 0 || name.indexOf('\0') >= 0) throw new IOException();
            return anchor + "/" + name;
        }

        @Override public void close() throws IOException { handle.close(); }
    }

    private static final class Counts {
        final Map<String, StructStat> recent = new LinkedHashMap<>();
        long bytes;
        int polls, checks, absent, controls, crashCandidates, captureCandidates, samples, matches;
        int unreadable, raced, empty, oversize, unclassified, cleanupFailures, bounds, pollBytes;
        boolean finished;
    }

    private void publish() {
        JSONArray gaps = new JSONArray().put("between_polls").put("os_crash_and_capture_outputs")
            .put("persistent_or_private_browser_profiles_and_external_media").put("encoded_and_pixel_content");
        if (count.controls == 0) gaps.put("file_control_missing");
        if (count.unreadable != 0 || count.raced != 0 || count.cleanupFailures != 0) gaps.put("unreadable_or_changed");
        if (count.oversize != 0 || count.bounds != 0 || count.unclassified != 0) gaps.put("scan_limits");
        if (count.captureCandidates != 0) gaps.put("capture_candidate_not_inspected");
        published = obj("method", "bounded_app_private_poll", "finished", count.finished, "polls", count.polls,
            "checks", count.checks, "absent", count.absent, "controls", count.controls,
            "captureControls", count.controls, "crashCandidates", count.crashCandidates,
            "captureCandidates", count.captureCandidates, "samples", count.samples, "bytes", count.bytes,
            "matches", count.matches, "unreadable", count.unreadable, "raced", count.raced, "empty", count.empty,
            "oversize", count.oversize, "unclassified", count.unclassified, "cleanupFailures", count.cleanupFailures,
            "bounds", count.bounds, "gaps", gaps).toString();
    }
}
