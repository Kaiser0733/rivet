package online.vastraalabs.rivet.probe.p6.phone.client;

import android.app.Activity;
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

/** The only user entry point. Receipts never contain Gecko content, account data or identifiers. */
public final class HomeActivity extends Activity {
    private final Handler ui=new Handler(Looper.getMainLooper());
    private TextView status, a, b;
    private Button aButton,bButton;
    private boolean resumed, initial=true;
    private String notice="";
    private final Runnable tick=new Runnable(){@Override public void run(){refresh();if(resumed)ui.postDelayed(this,350);}};

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);
        LinearLayout box=new LinearLayout(this);box.setOrientation(LinearLayout.VERTICAL);
        int pad=(int)(20*getResources().getDisplayMetrics().density);
        box.setPadding(pad,pad,pad,pad);
        scroll.addView(box);setContentView(scroll);
        text(box,"P6 Phone Test",26);
        text(box,"Offline · Fake account · Fixed test stub",16);
        status=text(box,"",15);
        a=text(box,"",16);aButton=button(box,"Start Trial A",()->start("A"));
        b=text(box,"",16);bButton=button(box,"Start Trial B",()->start("B"));
        text(box,"This checks the browser bridge only. It does not test a real AI model, providers, Android-wide logs or screen captures.",14);
    }
    private TextView text(LinearLayout box,String value,int size){
        TextView w=new TextView(this);
        w.setText(value);w.setTextSize(size);
        w.setPadding(0,5,0,9);box.addView(w);return w;
    }
    private Button button(LinearLayout box,String label,Runnable action){
        Button w=new Button(this);
        w.setText(label);w.setAllCaps(false);
        w.setOnClickListener(v->action.run());box.addView(w);return w;
    }
    @Override protected void onResume(){super.onResume();resumed=true;initial=true;ui.removeCallbacks(tick);tick.run();}
    @Override protected void onPause(){resumed=false;ui.removeCallbacks(tick);super.onPause();}
    @Override public void onWindowFocusChanged(boolean hasFocus){super.onWindowFocusChanged(hasFocus);if(hasFocus&&resumed)refresh();}
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        PhoneService.Session s=PhoneService.current;
        if(requestCode==6 && resultCode!=RESULT_OK && s!=null && s.launched && !s.terminal && !s.stage.startsWith("Receipt ready")){
            // A genuine Back before completion is an interruption, not a re-dispatch.
            s.aborted="Companion was closed before the final ledger. No action was replayed.";
        }
    }
    private void start(String trial){
        PhoneService.Session s=PhoneService.current;
        if(s!=null&&!s.terminal)return;
        notice="";
        if(!PhoneService.offline(this)){notice="Turn Airplane mode on and Wi-Fi off, then tap Start again.";refresh();return;}
        try {Bridge.verifyPair(this);}
        catch(Exception e){
            notice="Install the matching P6 Browser Companion APK from the same kit first.";
            refresh();return;
        }
        int n=ReceiptStore.begin(this,trial);
        if(n==0){notice="Could not start another attempt; saved receipts were kept.";refresh();return;}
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
                Intent launch=new Intent().setComponent(new ComponentName(Bridge.PEER,Bridge.PEER+".LaunchActivity"));
                launch.putExtra("fixture_run",s.run).putExtra("trial",s.trial);
                startActivityForResult(launch,6);
            } catch(RuntimeException e) {
                s.aborted="The signed companion could not be opened.";
            }
        }
        set(status,running?s.stage:!notice.isEmpty()?notice:!PhoneService.offline(this)
                ?"Before running: Airplane mode ON, Wi-Fi OFF."
                :"Tap Start Trial A, then follow the companion’s buttons. Trial B is separate.");
        int na=ReceiptStore.count(this,"A"), nb=ReceiptStore.count(this,"B");
        if(!running||initial){
            initial=false;set(a,card("A",na));set(b,card("B",nb));
        }
        setButton(aButton,running,na,"A");setButton(bButton,running,nb,"B");
    }
    private String card(String trial,int n){
        String prev=ReceiptStore.previous(this,trial,n);
        return "Trial "+trial+(n>0?" · Attempt "+n:"")+"\n"+ReceiptStore.render(this,trial,n)
                +(prev.isEmpty()?"":"\n"+prev);
    }
    private static void set(TextView w,String s){if(!s.contentEquals(w.getText()))w.setText(s);}
    private static void setButton(Button w,boolean running,int count,String trial){
        w.setVisibility(running?View.GONE:View.VISIBLE);
        w.setEnabled(!running&&count<ReceiptStore.LIMIT);
        set(w,(count==0?"Start":"Run again:")+" Trial "+trial);
    }
}
