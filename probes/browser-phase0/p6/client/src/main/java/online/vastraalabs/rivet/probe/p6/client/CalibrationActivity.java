package online.vastraalabs.rivet.probe.p6.client;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Bundle;
import android.view.View;

public final class CalibrationActivity extends Activity {
    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        setContentView(new View(this){
            final Paint p=new Paint();
            @Override protected void onDraw(Canvas c){
                c.drawColor(0xff116378);p.setColor(0xffe260a1);
                c.drawRect(getWidth()/2f,0,getWidth(),getHeight(),p);
            }
        });
    }
}
