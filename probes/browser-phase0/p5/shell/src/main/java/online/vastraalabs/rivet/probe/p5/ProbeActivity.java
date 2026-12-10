package online.vastraalabs.rivet.probe.p5;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoView;

public final class ProbeActivity extends Activity {
    private FixtureTabs model;
    private TextView status;
    private EditText run;
    private LinearLayout setup;
    private Button second, firstTab, secondTab, reload;
    private GeckoView web;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        model = FixtureTabs.get(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        status = new TextView(this);
        root.addView(status);
        setup = new LinearLayout(this);
        setup.setOrientation(LinearLayout.VERTICAL);
        run = new EditText(this);
        run.setSingleLine();
        run.setHint("16-character fixture run ID");
        run.setText(getIntent().getStringExtra("fixture_run"));
        setup.addView(run);
        button(setup, "Open fixture login", v -> {
            String id = run.getText().toString().trim();
            if (FixtureTabs.validRun(id)) model.start(id);
            else run.setError("Use the 16-character run ID from the local server.");
        });
        root.addView(setup);
        second = button(root, "Add second tab B", v -> model.addSecond());
        LinearLayout controls = new LinearLayout(this);
        root.addView(controls);
        firstTab = button(controls, "Slot 1", v -> model.select(0));
        secondTab = button(controls, "Slot 2", v -> model.select(1));
        reload = button(controls, "Reload current", v -> model.tabs.get(model.selected).reload());
        web = new GeckoView(this);
        root.addView(web, new LinearLayout.LayoutParams(-1, 0, 1f));
        setContentView(root);
        model.onChange = this::refresh;
        refresh();
    }

    private Button button(LinearLayout parent, String caption, View.OnClickListener click) {
        Button button = new Button(this);
        button.setText(caption);
        button.setOnClickListener(click);
        parent.addView(button);
        return button;
    }

    private void refresh() {
        boolean ok = model.error == null;
        int count = model.tabs.size();
        status.setText(model.status());
        setup.setVisibility(ok && count == 0 ? View.VISIBLE : View.GONE);
        second.setVisibility(ok && count == 1 ? View.VISIBLE : View.GONE);
        firstTab.setEnabled(ok && count > 0 && model.selected != 0);
        secondTab.setEnabled(ok && count > 1 && model.selected != 1);
        reload.setEnabled(ok && count > 0);
        if (!ok || count == 0) return;
        GeckoSession wanted = model.tabs.get(model.selected);
        if (web.getSession() != wanted) {
            if (web.getSession() != null) web.releaseSession();
            web.setSession(wanted);
        }
    }

    @Override protected void onDestroy() {
        model.onChange = null;
        if (web.getSession() != null) web.releaseSession();
        super.onDestroy();
    }
}
