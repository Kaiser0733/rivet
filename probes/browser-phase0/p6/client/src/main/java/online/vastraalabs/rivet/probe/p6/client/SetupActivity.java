package online.vastraalabs.rivet.probe.p6.client;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.WindowManager;
import android.widget.TextView;

public final class SetupActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        TextView message = new TextView(this);
        message.setText("P6 client ready. Keep the browser probe in front.");
        setContentView(message);
    }

    @Override public void onPostResume() {
        super.onPostResume();
        awaitSetup(0);
    }
    private void awaitSetup(int tries){
        org.json.JSONObject cfg=ReceiptProvider.takeSetup();
        if(cfg==null && tries<20){
            new android.os.Handler(getMainLooper()).postDelayed(()->awaitSetup(tries+1),100);
            return;
        }
        if(cfg!=null && !isFinishing()){
            startForegroundService(new Intent(this,ProbeService.class)
                    .putExtra("fixture_run",cfg.optString("run")).putExtra("audit_key",cfg.optString("key"))
                    .putExtra("trial",cfg.optString("trial")));
        }
        finish();
    }
}
