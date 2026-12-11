package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

final class Diagnostics implements AutoCloseable {
    private static final String TAG = "P6Probe";
    private final Vault vault;
    private volatile boolean closed;
    private volatile Process log;

    Diagnostics(Vault vault) {
        this.vault = vault;
        Thread t = new Thread(this::read, "P6-own-diagnostics");
        t.setDaemon(true);
        t.start();
    }

    private void read() {
        try {
            log = new ProcessBuilder("/system/bin/logcat", "--pid=" + android.os.Process.myPid(),
                "-b", "main", "-b", "crash", "-T", "1", "-v", "brief").redirectErrorStream(true).start();
            Handler handler = new Handler(Looper.getMainLooper());
            for (int i = 1; i <= 5; i++) handler.postDelayed(() -> {
                if (!closed && vault.get("companionLogLive") == 0) {
                    vault.inc("loggedControl");
                    Log.i(TAG, vault.startLog);
                }
            }, i * 500L);
            InputStream in = log.getInputStream();
            byte[] buffer = new byte[4096];
            String tail = "";
            for (int n; !closed && (n = in.read(buffer)) >= 0;) {
                byte[] exact = Arrays.copyOf(buffer, n);
                vault.scanLog(exact);
                String text = tail + new String(exact, StandardCharsets.ISO_8859_1);
                if (text.contains(vault.startLog) && vault.get("companionLogLive") == 0) vault.inc("companionLogLive");
                if (text.contains(vault.endLog) && vault.get("companionLogSealed") == 0) vault.inc("companionLogSealed");
                tail = text.substring(Math.max(0, text.length() - 64));
                Arrays.fill(exact, (byte)0);
            }
            if (!closed) vault.inc("diagLost");
        } catch (Exception e) {
            if (!closed) vault.inc("diagLost");
        }
    }

    void fence() {
        if (!closed) Log.i(TAG, vault.endLog);
    }

    @Override public void close() {
        closed = true;
        Process p = log;
        if (p != null) p.destroy();
    }
}
