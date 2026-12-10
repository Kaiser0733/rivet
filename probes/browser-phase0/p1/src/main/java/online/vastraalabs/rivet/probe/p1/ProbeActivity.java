package online.vastraalabs.rivet.probe.p1;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.List;
import java.util.UUID;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;

public final class ProbeActivity extends Activity {
    private GeckoSession session;
    private GeckoView view;
    private TextView origin;
    private TextView status;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        LinearLayout buttons = new LinearLayout(this);
        root.addView(buttons);
        button(buttons, "Account", () -> session.loadUri("https://myaccount.google.com/"));
        button(buttons, "Fresh Drive", () -> session.load(new GeckoSession.Loader()
                .uri("https://drive.google.com/drive/u/0/my-drive?rvp1=" + UUID.randomUUID())
                .flags(GeckoSession.LOAD_FLAGS_BYPASS_CACHE)));
        button(buttons, "Fixture", this::fixtureDialog);
        origin = new TextView(this);
        origin.setText("Rivet P1 · No site open");
        root.addView(origin);
        status = new TextView(this);
        root.addView(status);
        view = new GeckoView(this);
        root.addView(view, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        session = new GeckoSession();
        session.setNavigationDelegate(new Navigation());
        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override public void onPageStart(GeckoSession s, String url) {
                status.setText("Loading");
            }
            @Override public void onPageStop(GeckoSession s, boolean success) {
                status.setText(success ? "Page finished" : "Page not loaded");
            }
        });
        session.open(GeckoRuntime.getDefault(getApplicationContext()));
        view.setSession(session);
    }

    private void button(LinearLayout row, String name, Runnable action) {
        Button b = new Button(this);
        b.setText(name);
        b.setAllCaps(false);
        b.setOnClickListener(v -> action.run());
        row.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
    }

    private void fixtureDialog() {
        EditText input = new EditText(this);
        input.setSingleLine();
        input.setHint("http://127.0.0.1:port/path");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this).setTitle("Loopback fixture")
                .setView(input).setNegativeButton("Cancel", null)
                .setPositiveButton("Open", (dialog, which) -> {
                    String url = input.getText().toString().trim();
                    if (ProbeUrls.isLoopback(url)) session.loadUri(url);
                    else status.setText("Use an HTTP fixture on 127.0.0.1 with a port.");
                }).show();
    }

    private final class Navigation implements GeckoSession.NavigationDelegate {
        @Override public void onLocationChange(GeckoSession s, String url,
                List<GeckoSession.PermissionDelegate.ContentPermission> ignored, Boolean gesture) {
            origin.setText("Rivet P1 · " + ProbeUrls.origin(url));
        }
        @Override public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest request) {
            if (ProbeUrls.allowed(request.uri)) return null;
            status.setText("Outside this probe. Stop here.");
            return GeckoResult.deny();
        }
        @Override public GeckoResult<String> onLoadError(GeckoSession s, String uri,
                WebRequestError error) {
            status.setText("Load failed");
            return null;
        }
    }

    @Override public void onDestroy() {
        view.releaseSession();
        session.close();
        super.onDestroy();
    }
}
