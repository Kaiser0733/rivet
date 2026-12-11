package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

public final class LaunchActivity extends Activity {
    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        try {
            if (saved != null || !PairIdentity.allowsLaunch(getPackageManager(), getCallingPackage())) return;
            String run = getIntent().getStringExtra("fixture_run");
            String trial = getIntent().getStringExtra("trial");
            if (Engine.live != null || run == null || !run.matches("[0-9a-f]{16}")
                    || !("A".equals(trial) || "B".equals(trial))) return;
            startActivity(new Intent(this, ProbeActivity.class).addFlags(Intent.FLAG_ACTIVITY_FORWARD_RESULT)
                .putExtra("fixture_run", run).putExtra("trial", trial));
        } finally {
            finish();
        }
    }
}
