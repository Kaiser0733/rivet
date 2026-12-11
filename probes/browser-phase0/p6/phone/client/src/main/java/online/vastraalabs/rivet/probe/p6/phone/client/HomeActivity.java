package online.vastraalabs.rivet.probe.p6.phone.client;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** The only user entry point. One consent tap starts each synthetic offline attempt. */
public final class HomeActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private TextView status,a,b;
    private Button aButton,bButton,aCopy,bCopy;
    private boolean resumed;
    private String notice="";
    private final Runnable tick=new Runnable(){@Override public void run(){refresh();if(resumed)ui.postDelayed(this,350);}};

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setFitsSystemWindows(true);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(18*getResources().getDisplayMetrics().density);
        box.setPadding(pad,pad,pad,pad);scroll.addView(box);setContentView(scroll);
        text(box,"P6 Quick Test",24);
        text(box,"One tap allows the automatic fake-site test. No AI, web accounts, screenshots or internet.",15);
        status=text(box,"",15);
        a=text(box,"",16);aButton=button(box,"Run A",()->start("A"));aCopy=button(box,"Copy A",()->copy("A"));
        b=text(box,"",16);bButton=button(box,"Run B",()->start("B"));bCopy=button(box,"Copy B",()->copy("B"));
        text(box,"Results show only test counts. Android-wide privacy and human takeover are not tested.",14);
    }
    private TextView text(LinearLayout box,String value,int size){
        TextView w=new TextView(this);w.setText(value);w.setTextSize(size);w.setPadding(0,5,0,9);box.addView(w);return w;
    }
    private Button button(LinearLayout box,String label,Runnable action){
        Button w=new Button(this);w.setText(label);w.setAllCaps(false);
        w.setOnClickListener(v->action.run());box.addView(w);return w;
    }
    @Override protected void onResume(){super.onResume();resumed=true;ui.removeCallbacks(tick);tick.run();}
    @Override protected void onPause(){resumed=false;ui.removeCallbacks(tick);super.onPause();}
    @Override public void onWindowFocusChanged(boolean hasFocus){super.onWindowFocusChanged(hasFocus);if(hasFocus&&resumed)refresh();}
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        PhoneService.Session s=PhoneService.current;
        if(requestCode==6&&resultCode!=RESULT_OK&&s!=null&&s.launched&&!s.terminal&&!s.resultReady)
            s.aborted="Companion closed before completion. No replay.";
    }
    private void copy(String trial){
        ClipboardManager local=getSystemService(ClipboardManager.class);
        if(local==null)return;
        int n=ReceiptStore.count(this,trial);if(n==0)return;
        local.setPrimaryClip(ClipData.newPlainText("P6 test counts",ReceiptStore.render(this,trial,n)));
        notice="Copied "+trial+" locally.";refresh();
    }
    private void start(String trial){
        PhoneService.Session s=PhoneService.current;
        if(s!=null&&!s.terminal)return;
        notice="";
        if(!PhoneService.offline(this)){notice="Turn Airplane mode on and Wi-Fi off, then run the test.";refresh();return;}
        try {Bridge.verifyPair(this);}
        catch(Exception e){notice="Install the two Quick Test APKs from the same kit.";refresh();return;}
        int n=ReceiptStore.begin(this,trial);
        if(n==0){notice="Could not start another attempt. Saved results were kept.";refresh();return;}
        PhoneService.current=s=new PhoneService.Session(trial,n);
        try {startForegroundService(new Intent(this,PhoneService.class));}
        catch(RuntimeException e){s.stage="Could not start the local test.";s.terminal=true;}
        refresh();
    }
    private void refresh(){
        PhoneService.Session s=PhoneService.current;
        boolean running=s!=null&&!s.terminal;
        if(running&&s.ready&&!s.launched&&resumed&&hasWindowFocus()){
            s.launched=true;
            try {
                Intent launch=new Intent().setComponent(new ComponentName(Bridge.PEER,Bridge.PEER_CLASSES+".LaunchActivity"));
                launch.putExtra("fixture_run",s.run).putExtra("trial",s.trial);startActivityForResult(launch,6);
            } catch(RuntimeException e){s.aborted="The signed companion could not be opened.";}
        }
        set(status,running?s.stage:!notice.isEmpty()?notice:!PhoneService.offline(this)
                ?"Airplane mode ON and Wi-Fi OFF are required.":"Run one test at a time. No pictures needed.");
        int na=ReceiptStore.count(this,"A"),nb=ReceiptStore.count(this,"B");
        set(a,ReceiptStore.render(this,"A",na));set(b,ReceiptStore.render(this,"B",nb));
        setButton(aButton,!running,na<ReceiptStore.LIMIT);setButton(bButton,!running,nb<ReceiptStore.LIMIT);
        setButton(aCopy,!running&&na>0,true);setButton(bCopy,!running&&nb>0,true);
    }
    private static void set(TextView w,String s){if(!s.contentEquals(w.getText()))w.setText(s);}
    private static void setButton(Button w,boolean visible,boolean enabled){
        w.setVisibility(visible?View.VISIBLE:View.GONE);w.setEnabled(enabled);
    }
}
