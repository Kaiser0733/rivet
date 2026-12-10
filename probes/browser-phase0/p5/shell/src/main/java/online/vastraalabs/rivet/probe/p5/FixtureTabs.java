package online.vastraalabs.rivet.probe.p5;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.ArrayList;
import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoSession;

final class FixtureTabs {
    private static FixtureTabs instance;
    private final Context app;
    private final SharedPreferences prefs;
    private final String[] restoreExpected = new String[2];
    private final String[] engineLocation = new String[2];
    final ArrayList<GeckoSession> tabs = new ArrayList<>(2);
    int selected;
    String run;
    String error;
    Runnable onChange;
    private GeckoRuntime runtime;

    static boolean isWarm() { return instance != null; }

    static FixtureTabs get(Context context) {
        if (instance == null) instance = new FixtureTabs(context.getApplicationContext());
        return instance;
    }

    private FixtureTabs(Context app) {
        this.app = app;
        prefs = app.getSharedPreferences("p5-tabs", Context.MODE_PRIVATE);
        run = prefs.getString("run", "");
        int count = prefs.getInt("count", 0);
        selected = prefs.getInt("selected", 0);
        if (count == 0 && run.isEmpty()) return;
        if (!validRun(run) || count < 1 || count > 2 || selected < 0 || selected >= count) {
            error = "Invalid tab registry. No fallback.";
            return;
        }
        ArrayList<GeckoSession.SessionState> saved = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            GeckoSession.SessionState state = GeckoSession.SessionState.fromString(prefs.getString("tab" + i, null));
            if (location(state) == null) {
                error = "Missing or invalid Gecko state for slot " + (i + 1) + ". No fallback.";
                return;
            }
            restoreExpected[i] = location(state);
            saved.add(state);
        }
        // Never rebuild a URL from the trial plan on restore.
        for (GeckoSession.SessionState state : saved) newSession().restoreState(state);
        flush();
    }

    static boolean validRun(String run) {
        return run != null && run.matches("[a-f0-9]{16}");
    }

    private String url(String path) { return "http://127.0.0.1:8765/p5/" + run + "/" + path; }

    private boolean localPage(String uri) {
        return url("login").equals(uri) || url("tab/A").equals(uri) || url("tab/B").equals(uri);
    }

    private String location(GeckoSession.SessionState state) {
        if (state == null || state.size() == 0) return null;
        int current = state.getCurrentIndex();
        if (current < 0 || current >= state.size()) return null;
        String uri = state.get(current).getUri();
        return localPage(uri) ? uri : null;
    }

    private void changed() { if (onChange != null) onChange.run(); }

    private void write(SharedPreferences.Editor edit) {
        if (!edit.commit()) error = "Fixture checkpoint write failed.";
        changed();
    }

    private GeckoSession newSession() {
        if (runtime == null) runtime = GeckoRuntime.create(app);
        final int slot = tabs.size();
        GeckoSession session = new GeckoSession();
        tabs.add(session);
        session.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession s, LoadRequest r) {
                return GeckoResult.fromValue(localPage(r.uri) || "about:blank".equals(r.uri)
                        ? AllowOrDeny.ALLOW : AllowOrDeny.DENY);
            }
            @Override public GeckoResult<AllowOrDeny> onSubframeLoadRequest(GeckoSession s, LoadRequest r) {
                return GeckoResult.fromValue(AllowOrDeny.DENY);
            }
        });
        session.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override public void onPageStop(GeckoSession s, boolean success) {
                if (success) s.flushSessionState();
            }
            @Override public void onSessionStateChange(GeckoSession s, GeckoSession.SessionState state) {
                String uri = location(state);
                if (uri == null) return;
                engineLocation[slot] = uri;
                String text = state.toString();
                if (text != null) write(prefs.edit().putString("tab" + slot, text)
                        .putString("checkpoint" + slot, uri.substring(url("").length())));
            }
        });
        session.open(runtime);
        return session;
    }

    void start(String id) {
        if (error != null || !tabs.isEmpty() || !validRun(id)) return;
        run = id;
        GeckoSession first = newSession();
        write(prefs.edit().putString("run", run).putInt("count", 1).putInt("selected", 0));
        first.loadUri(url("login"));
    }

    void addSecond() {
        if (error != null || tabs.size() != 1) return;
        GeckoSession second = newSession();
        selected = 1;
        write(prefs.edit().putInt("count", 2).putInt("selected", selected));
        second.loadUri(url("tab/B"));
    }

    void select(int slot) {
        if (slot < 0 || slot >= tabs.size() || error != null) return;
        selected = slot;
        write(prefs.edit().putInt("selected", slot));
    }

    void flush() {
        for (GeckoSession session : tabs) session.flushSessionState();
    }

    int acknowledged() {
        int n = 0;
        for (int i = 0; i < tabs.size(); i++) {
            if (restoreExpected[i] != null && restoreExpected[i].equals(engineLocation[i])) n++;
        }
        return n;
    }

    String status() {
        if (error != null) return error;
        if (tabs.isEmpty()) return "New fixture profile";
        StringBuilder state = new StringBuilder();
        for (int i = 0; i < tabs.size(); i++) {
            if (i > 0) state.append(", ");
            state.append(prefs.getString("checkpoint" + i, "pending"));
        }
        return "Tabs: " + tabs.size() + " | Selected slot: " + (selected + 1) + " | Saved: " + state;
    }
}
