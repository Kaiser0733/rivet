package online.vastraalabs.rivet.probe.p6.companion;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.os.Bundle;
import android.graphics.Canvas;
import android.graphics.Bitmap;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import org.mozilla.geckoview.GeckoView;

public final class ProbeActivity extends Activity {
    GeckoView gecko;
    private TextView status;
    private EditText run;
    private Spinner trial;
    private LinearLayout setup,actions;
    private View watch;
    Engine e;

    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE|WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if(Build.VERSION.SDK_INT>=33)setRecentsScreenshotEnabled(false);
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setFitsSystemWindows(true);
        root.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        if(Build.VERSION.SDK_INT>=29)root.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        setup=new LinearLayout(this);run=new EditText(this);run.setSingleLine();run.setHint("16-character fixture run");
        String supplied=getIntent().getStringExtra("fixture_run");if(supplied!=null&&supplied.matches("[0-9a-f]{16}"))run.setText(supplied);
        setup.addView(run,new LinearLayout.LayoutParams(0,-2,1));
        trial=new Spinner(this);ArrayAdapter<String> choices=new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,new String[]{"A","B"});
        trial.setAdapter(choices);if("B".equals(getIntent().getStringExtra("trial")))trial.setSelection(1);setup.addView(trial);root.addView(setup);
        actions=new LinearLayout(this);root.addView(actions);
        status=new TextView(this);status.setTextSize(15);status.setPadding(8,3,8,4);root.addView(status);
        FrameLayout pane=new FrameLayout(this);gecko=new GeckoView(this);gecko.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        pane.addView(gecko);watch=new View(this);watch.setContentDescription("Watching. Tap to take control");
        watch.setOnClickListener(x->{if(e!=null){e.v.inc("manualTake");e.take(false);}});pane.addView(watch);watch.setVisibility(View.GONE);
        root.addView(pane,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        if(state!=null){status.setText("Activity restarted. Stop this attempt; nothing was replayed.");setup.setVisibility(View.GONE);return;}
        drawState();
    }
    void button(String label,Runnable act){
        Button b=new Button(this);b.setText(label);b.setAllCaps(false);b.setOnClickListener(x->act.run());
        actions.addView(b,new LinearLayout.LayoutParams(0,-2,1));
    }
    void start(){
        String id=run.getText().toString().trim();if(!id.matches("[0-9a-f]{16}")){status.setText("Enter the run shown by the private fixture host.");return;}
        try{e=new Engine(this,id,(String)trial.getSelectedItem());drawState();}
        catch(Exception ignored){if(Engine.live!=null)Engine.live.close();e=null;status.setText("The private fixture or Gecko could not start. Stop this attempt.");}
    }
    void drawState(){
        if(status==null||actions==null)return;
        actions.removeAllViews();
        if(e==null){status.setText("P6 only. Use the disposable account and the USB-loopback model.");button("Open fixture login",this::start);return;}
        setup.setVisibility(View.GONE);
        boolean watching=e.mode.equals("AGENT")||e.mode.equals("HELD")||e.mode.equals("REVOKING");
        watch.setVisibility(watching?View.VISIBLE:View.GONE);
        status.setText(e.hint);
        if(e.mode.equals("LOGIN")&&e.doc.equals(e.v.local+"login")&&e.loaded&&e.v.get("witnessOtp")>0)button("Continue to fixture sign-in",e::advanceLogin);
        if(e.mode.equals("LOGIN")&&e.markerSeen)button("Opt in: fixture + local model",()->new AlertDialog.Builder(this)
          .setTitle("Allow this run?")
          .setMessage("Only the approved task pages from this fixture may send text, fields and controls to the offline USB model. Private pages and pixels stay off. Tap the page to take control.")
          .setNegativeButton("Not now",null).setPositiveButton("Allow this run",(d,w)->e.consent()).show());
        if(e.mode.equals("AGENT")&&e.stage.equals("MIXED"))button("Open safe task",e::safe);
        if(watching&&!e.mode.equals("REVOKING"))button("Take control",()->{e.v.inc("manualTake");e.take(false);});
        if(e.mode.equals("HUMAN")&&e.held!=null)button("Release held callback",e::release);
        if(e.mode.equals("HUMAN")&&e.v.get("cancelSeq")!=0&&!e.stage.equals("TRAIL"))button("Open fresh trails",e::trails);
        if(e.mode.equals("HUMAN")&&e.stage.equals("TRAIL"))button("Hand back",e::handback);
    }
    @Override public boolean onCreateThumbnail(Bitmap out, Canvas canvas){return false;}
    @Override public void onPause(){super.onPause();if(e!=null&&(e.mode.equals("AGENT")||e.mode.equals("HELD"))){e.v.inc("lifecycleTake");e.take(true);}}
    @Override public void onDestroy(){if(e!=null)e.close();super.onDestroy();}
}
