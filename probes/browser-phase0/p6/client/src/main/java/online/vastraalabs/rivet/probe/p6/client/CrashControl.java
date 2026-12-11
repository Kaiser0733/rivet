package online.vastraalabs.rivet.probe.p6.client;

import android.app.Activity;
import android.os.Bundle;

/** Only the isolated, empty calibration process crashes; do not load any run state here. */
public final class CrashControl extends Activity {
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        throw new IllegalStateException("p6-calibration-crash-before-login");
    }
}
