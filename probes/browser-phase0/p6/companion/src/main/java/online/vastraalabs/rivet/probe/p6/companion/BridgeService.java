package online.vastraalabs.rivet.probe.p6.companion;

import android.app.Service;
import android.content.Intent;
import android.content.pm.*;
import android.os.Binder;
import android.os.IBinder;
import android.os.Parcel;
import android.os.RemoteException;
import android.os.SystemClock;
import java.util.*;
import java.util.concurrent.*;
import online.vastraalabs.rivet.probe.p6.bridge.IP6;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import static online.vastraalabs.rivet.probe.p6.companion.Wire.*;

public final class BridgeService extends Service {
    static final String CLIENT="online.vastraalabs.rivet.probe.p6.client";
    static final TreeSet<Long> calls=new TreeSet<>();
    static long sequence;
    static volatile boolean bound;
    static synchronized long enter(){long id=++sequence; calls.add(id);return id;}
    static synchronized long cut(){return sequence;}
    static synchronized boolean drained(long cut){return calls.isEmpty() || calls.first()>cut;}
    static synchronized void leave(long id){calls.remove(id);}
    private boolean allowed(int uid){
        try {
            String sha=BuildConfig.P6_CERT_SHA256.replace(":","").toLowerCase(Locale.ROOT);
            if(!sha.matches("[0-9a-f]{64}") || uid==android.os.Process.myUid())return false;
            byte[] pin=new byte[32];for(int i=0;i<pin.length;i++)pin[i]=(byte)Integer.parseInt(sha.substring(2*i,2*i+2),16);
            PackageManager pm=getPackageManager(); PackageInfo client=pm.getPackageInfo(CLIENT,0);
            String[] owners=pm.getPackagesForUid(uid);
            return pm.hasSigningCertificate(uid,pin,PackageManager.CERT_INPUT_SHA256)
                && pm.hasSigningCertificate(android.os.Process.myUid(),pin,PackageManager.CERT_INPUT_SHA256)
                && client.applicationInfo!=null && client.applicationInfo.uid==uid && client.sharedUserId==null
                && owners!=null && owners.length==1 && CLIENT.equals(owners[0]);
        }catch(Exception e){return false;}
    }
    static final class Ticket {
        final CountDownLatch finished=new CountDownLatch(1);final long until=SystemClock.elapsedRealtime()+7000L;
        volatile byte[] reply; volatile String exportEpoch; volatile boolean mayHaveDispatched;
        boolean live(){return reply==null && SystemClock.elapsedRealtime()<until;}
        synchronized void end(JSONObject j){if(reply==null){reply=bytes(j);finished.countDown();}}
        synchronized boolean beginDispatch(){if(!live())return false;mayHaveDispatched=true;return true;}
        synchronized void timeout(){end(status(mayHaveDispatched?"MAY_HAVE_DISPATCHED":"INCOMPLETE"));}
    }
    private final IP6.Stub api=new IP6.Stub(){
        @Override public boolean onTransact(int code,Parcel data,Parcel reply,int flags)throws RemoteException {
            long id=enter();try{return super.onTransact(code,data,reply,flags);}finally{leave(id);}
        }
        @Override public byte[] call(byte[] payload) {
            int uid=Binder.getCallingUid();
            if(!allowed(uid))throw new SecurityException("P6 caller refused");
            Engine e=Engine.live;
            if(e==null)return bytes(obj("status","OFF","stage","IDLE","run",""));
            Vault v=e.v;v.inc("approvedCalls");if(v.get("distinctUids")==0)v.inc("distinctUids");
            if(payload==null || payload.length==0 || payload.length>70000){v.inc("badRequests");v.scan("binderOut",REFUSED);return REFUSED;}
            v.scan("binderIn",payload);
            JSONObject req;try{req=new JSONObject(new String(payload,StandardCharsets.UTF_8));}
            catch(Exception ignored){v.inc("badRequests");v.scan("binderOut",REFUSED);return REFUSED;}
            Ticket t=new Ticket(); e.ui.post(()->e.serve(req,t));
            try{if(!t.finished.await(7100,TimeUnit.MILLISECONDS)){t.timeout(); e.ui.post(()->e.expired(t));}}
            catch(InterruptedException x){Thread.currentThread().interrupt();t.timeout();e.ui.post(()->e.expired(t));}
            // A read that lost ownership while the client was asleep cannot leave as a late reply.
            byte[] out=t.reply;
            if(out==null || (t.exportEpoch!=null && !e.canExport(t.exportEpoch)))out=REFUSED;
            v.scan("binderOut",out);return out;
        }
    };
    public IBinder onBind(Intent i){bound=true;if(Engine.live!=null)Engine.live.v.inc("binds");return api;}
    public boolean onUnbind(Intent i){bound=false;Engine e=Engine.live;if(e!=null){e.v.inc("unbinds");e.disconnect();}return true;}
    public void onRebind(Intent i){super.onRebind(i);bound=true;if(Engine.live!=null)Engine.live.v.inc("binds");}
}
