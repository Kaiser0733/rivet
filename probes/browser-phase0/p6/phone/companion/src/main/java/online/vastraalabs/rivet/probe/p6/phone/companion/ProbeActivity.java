package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import org.mozilla.geckoview.GeckoView;

public final class ProbeActivity extends Activity {
    GeckoView gecko;
    Engine e;
    private String run, trial;
    private FrameLayout pane;
    private TextView status;
    private boolean starting, returning, resumed, scheduled;
    private final Runnable operate = () -> {
        scheduled = false;
        if (!foreground() || returning) return;
        if (e == null) start();
        else if ("finished".equals(e.uiPhase())) scheduleReturn();
        else e.advanceOperator();
        scheduleOperator();
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
        run = getIntent().getStringExtra("fixture_run");
        trial = getIntent().getStringExtra("trial");
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if (Build.VERSION.SDK_INT >= 29) root.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        status = new TextView(this);
        status.setTextSize(17);
        status.setPadding(16, 12, 16, 12);
        root.addView(status);
        pane = new FrameLayout(this);
        root.addView(pane, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        if (saved != null || run == null || !run.matches("[0-9a-f]{16}")
                || !("A".equals(trial) || "B".equals(trial)) || Engine.live != null) {
            stopped("The browser did not receive a fresh test. Nothing was replayed.");
            return;
        }
        status.setText("Trial " + trial + " · Testing the offline fake site …");
    }

    boolean foreground() { return resumed && hasWindowFocus() && !isFinishing() && !isDestroyed(); }

    private void scheduleOperator() {
        if (!foreground() || scheduled || returning) return;
        scheduled = true;
        pane.postDelayed(operate, 120);
    }

    private void stopped(String message) {
        status.setText(message);
        scheduleReturn();
    }

    private void start() {
        if (starting || e != null || !foreground()) return;
        starting = true;
        if (!OfflineFence.ready(this)) {
            stopped("Turn Airplane mode on and Wi-Fi off first.");
            return;
        }
        status.setText("Opening the local fixture …");
        pane.post(() -> {
            if (!foreground()) {
                stopped("The browser went to the background. Nothing was replayed.");
                return;
            }
            try {
                gecko = new GeckoView(this);
                gecko.setFocusable(false);
                gecko.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                pane.addView(gecko, new FrameLayout.LayoutParams(-1, -1));
                View shield = new View(this);
                shield.setBackgroundColor(Color.WHITE);
                shield.setOnTouchListener((v, event) -> true);
                pane.addView(shield, new FrameLayout.LayoutParams(-1, -1));
                e = new Engine(this, run, trial);
                drawState();
            } catch (RuntimeException | IOException problem) {
                Engine partial = Engine.live;
                if (partial != null && partial.view == this) partial.close();
                pane.removeAllViews();
                stopped("Could not open the phone-only browser.");
            }
        });
    }

    void drawState() {
        if (e == null || isFinishing()) return;
        if (!e.hint.contentEquals(status.getText())) status.setText(e.hint);
        if ("finished".equals(e.uiPhase())) scheduleReturn();
        else scheduleOperator();
    }

    private void scheduleReturn() {
        if (returning) return;
        returning = true;
        pane.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            setResult(e != null && e.finished() ? RESULT_OK : RESULT_CANCELED);
            if (e != null) e.close();
            finish();
        }, 300);
    }

    @Override public boolean onCreateThumbnail(Bitmap out, Canvas canvas) { return false; }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        scheduleOperator();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) scheduleOperator();
    }

    @Override protected void onPause() {
        resumed = false;
        pane.removeCallbacks(operate);
        scheduled = false;
        if (e != null) e.suspend();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (e != null) e.close();
        super.onDestroy();
    }
}
