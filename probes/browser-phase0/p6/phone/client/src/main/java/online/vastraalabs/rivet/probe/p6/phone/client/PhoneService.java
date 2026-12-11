package online.vastraalabs.rivet.probe.p6.phone.client;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.IBinder;
import android.os.SystemClock;
import android.provider.Settings;

public final class PhoneService extends Service {
    private static final String CHANNEL="p6-phone-probe";
    static volatile Session current;

    static final class Session {
        final String trial;
        final int attempt;
        final long deadline=SystemClock.elapsedRealtime()+9*60_000;
        volatile String run, aborted;
        volatile String stage="Starting local test…";
        volatile boolean ready, launchRequested, launched, resultReady, terminal;
        Session(String trial,int attempt){this.trial=trial;this.attempt=attempt;}
    }

    static boolean offline(Context c){
        WifiManager w=c.getApplicationContext().getSystemService(WifiManager.class);
        ConnectivityManager n=c.getSystemService(ConnectivityManager.class);
        try {
            return w!=null && n!=null && Settings.Global.getInt(c.getContentResolver(),Settings.Global.AIRPLANE_MODE_ON,0)==1
                    && !w.isWifiEnabled() && (w.getWifiState()==WifiManager.WIFI_STATE_DISABLED)
                    && n.getAllNetworks().length==0;
        } catch(RuntimeException e){return false;}
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        Session s=current;
        if(s==null || s.terminal){stopSelf(startId);return START_NOT_STICKY;}
        if(s.launchRequested)return START_NOT_STICKY;
        s.launchRequested=true;
        NotificationManager mgr=getSystemService(NotificationManager.class);
        mgr.createNotificationChannel(new NotificationChannel(CHANNEL,"P6 Quick Test",NotificationManager.IMPORTANCE_LOW));
        PendingIntent home=PendingIntent.getActivity(this,0,new Intent(this,HomeActivity.class),
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        Notification notice=new Notification.Builder(this,CHANNEL).setSmallIcon(android.R.drawable.ic_menu_search)
                .setContentTitle("P6 offline test running")
                .setContentText("Keep this local test open until the result appears.")
                .setContentIntent(home).setOngoing(true).setVisibility(Notification.VISIBILITY_SECRET).build();
        try {
            if(Build.VERSION.SDK_INT>=34)startForeground(6,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(6,notice);
        } catch(RuntimeException e) {
            s.stage="Could not start the local test.";
            s.terminal=true;stopSelf(startId);return START_NOT_STICKY;
        }
        new Thread(()->{
            try {new PhoneTrial(getApplicationContext(),s).run();}
            finally {s.terminal=true;stopForeground(STOP_FOREGROUND_REMOVE);stopSelf(startId);}
        },"p6-phone-worker").start();
        return START_NOT_STICKY;
    }
}
