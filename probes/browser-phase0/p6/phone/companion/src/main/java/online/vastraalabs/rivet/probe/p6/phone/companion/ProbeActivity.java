package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.mozilla.geckoview.GeckoView;

public final class ProbeActivity extends Activity {
    GeckoView gecko;
    Engine e;
    private String run, trial, lastUi = "";
    private FrameLayout pane;
    private View watch;
    private LinearLayout actions;
    private TextView status;
    private boolean starting;
    private boolean paused;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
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
        status.setTextSize(16);
        status.setPadding(12, 8, 12, 8);
        root.addView(status);
        actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        root.addView(actions);
        pane = new FrameLayout(this);
        root.addView(pane, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        if (state != null || run == null || !run.matches("[0-9a-f]{16}")
                || !("A".equals(trial) || "B".equals(trial)) || Engine.live != null) {
            showStopped("This browser did not receive a new run. Return to P6 Runner; nothing was replayed.");
            return;
        }
        status.setText("Trial " + trial + " · This browser only uses fake data on this phone.");
        button("Open fixture login", this::start);
        button("Back to P6 Runner", this::returnToRunner);
    }

    private void button(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        actions.addView(b, new LinearLayout.LayoutParams(-1, -2));
    }

    private void showStopped(String note) {
        starting = false;
        actions.removeAllViews();
        status.setText(note);
        button("Back to P6 Runner", this::returnToRunner);
    }

    private void start() {
        if (starting || e != null || paused) return;
        if (!OfflineFence.ready(this)) {
            status.setText("Turn airplane mode on and Wi-Fi off, then tap Open fixture login.");
            return;
        }
        starting = true;
        actions.removeAllViews();
        status.setText("Opening the local fixture …");
        pane.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (paused) { showStopped("The browser went to the background. This attempt stopped."); return; }
            try {
                gecko = new GeckoView(this);
                gecko.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                pane.addView(gecko, new FrameLayout.LayoutParams(-1, -1));
                watch = new View(this);
                watch.setContentDescription("Browser protected. Use the controls above.");
                watch.setOnClickListener(v -> { if (e != null && e.takeAvailable()) e.manualTake(); });
                pane.addView(watch, new FrameLayout.LayoutParams(-1, -1));
                e = new Engine(this, run, trial);
                drawState();
            } catch (RuntimeException | java.io.IOException problem) {
                Engine partial = Engine.live;
                if (partial != null && partial.view == this) partial.close();
                pane.removeAllViews();
                showStopped("Could not open the phone-only browser. Return to P6 Runner.");
            }
        });
    }

    void drawState() {
        if (e == null || watch == null || isFinishing()) return;
        boolean cover = e.coverPage();
        watch.setVisibility(cover ? View.VISIBLE : View.GONE);
        String phase = e.uiPhase();
        String display = phase + "\n" + e.hint;
        if (lastUi.equals(display)) return;
        lastUi = display;
        status.setText(e.hint);
        actions.removeAllViews();
        switch (phase) {
            case "continue": button("Continue to fixture sign-in", e::advanceLogin); break;
            case "consent": button("Allow this offline trial", e::consent); break;
            case "safe": button("Open safe task", e::safe); break;
            case "take": button("Take control", e::manualTake); break;
            case "release": button("Release held callback", e::release); break;
            case "trails": button("Open fresh trails", e::trails); break;
            case "handback": button("Hand back", e::handback); break;
            case "finished": button("Open P6 receipt", this::returnToRunner); break;
            case "stopped": button("Back to P6 Runner", this::returnToRunner); break;
        }
    }

    private void returnToRunner() {
        setResult(e != null && e.finished() ? RESULT_OK : RESULT_CANCELED);
        if (e != null) e.close();
        finish();
    }

    @Override public boolean onCreateThumbnail(Bitmap out, Canvas canvas) { return false; }

    @Override protected void onResume() {
        super.onResume();
        paused = false;
    }

    @Override protected void onPause() {
        paused = true;
        if (e != null) e.suspend();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (e != null) e.close();
        super.onDestroy();
    }
}
