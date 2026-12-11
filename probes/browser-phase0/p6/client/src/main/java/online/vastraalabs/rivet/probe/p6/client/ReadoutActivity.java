package online.vastraalabs.rivet.probe.p6.client;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.WindowManager;
import android.widget.ScrollView;
import android.widget.TextView;

public final class ReadoutActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView text;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            text.setText("P6 client receipt\n\n" + ReceiptProvider.read(ReadoutActivity.this));
            handler.postDelayed(this, 1000);
        }
    };
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        text = new TextView(this);
        text.setTextIsSelectable(true);
        text.setPadding(28,28,28,28);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        setContentView(scroll);
    }
    @Override public void onStart(){ super.onStart(); handler.post(tick); }
    @Override public void onStop(){ handler.removeCallbacks(tick); super.onStop(); }
}
