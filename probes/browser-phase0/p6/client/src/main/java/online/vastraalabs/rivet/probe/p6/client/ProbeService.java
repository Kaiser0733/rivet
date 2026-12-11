package online.vastraalabs.rivet.probe.p6.client;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.os.IBinder;
import java.util.concurrent.atomic.AtomicBoolean;

public final class ProbeService extends Service {
    private final AtomicBoolean running=new AtomicBoolean();
    @Override public IBinder onBind(Intent intent){ return null; }

    @Override public int onStartCommand(Intent in,int flags,int startId){
        NotificationManager nm=getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel("trial","P6 local trial",NotificationManager.IMPORTANCE_LOW));
        Notification n=new Notification.Builder(this,"trial").setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("P6 private fixture").setContentText("Local trial running. Keep the probe browser open.").build();
        startForeground(6,n);
        if(in==null){ stopSelf(); return START_NOT_STICKY; }
        if(!running.compareAndSet(false,true))return START_NOT_STICKY;
        String run=in.getStringExtra("fixture_run");
        if(run==null || run.equals(getSharedPreferences("private-run",0).getString("last",""))){
            stopSelf(); return START_NOT_STICKY;
        }
        if(!getSharedPreferences("private-run",0).edit().putString("last",run).commit()){
            stopSelf(); return START_NOT_STICKY;
        }
        Thread t=new Thread(()->{
            try { new Trial(this,run,in.getStringExtra("audit_key"),in.getStringExtra("trial")).execute(); }
            finally { running.set(false); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); }
        },"p6-trial");
        t.start();
        return START_NOT_STICKY;
    }
}
