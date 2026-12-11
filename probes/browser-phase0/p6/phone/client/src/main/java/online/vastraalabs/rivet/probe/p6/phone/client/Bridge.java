package online.vastraalabs.rivet.probe.p6.phone.client;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.IBinder;
import android.os.RemoteException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import online.vastraalabs.rivet.probe.p6.bridge.IP6;

final class Bridge {
    static final String PEER="online.vastraalabs.rivet.probe.p6.phone.quick.companion";
    static final String PEER_CLASSES="online.vastraalabs.rivet.probe.p6.phone.companion";
    final Context ctx;
    private Link link;
    int exchanges, opens, closes;
    Bridge(Context ctx){ this.ctx=ctx; }

    private static final class Link implements ServiceConnection {
        final CountDownLatch ready=new CountDownLatch(1);
        volatile IP6 bridge;
        volatile boolean lost;
        @Override public void onServiceConnected(ComponentName n,IBinder binder){
            if(lost)return;
            bridge=IP6.Stub.asInterface(binder); ready.countDown();
        }
        @Override public void onServiceDisconnected(ComponentName n){ lost=true; bridge=null; ready.countDown(); }
        @Override public void onBindingDied(ComponentName n){onServiceDisconnected(n);}
        @Override public void onNullBinding(ComponentName n){onServiceDisconnected(n);}
    }

    static void verifyPair(Context ctx) throws PackageManager.NameNotFoundException {
        PackageManager pm=ctx.getPackageManager();
        int own=ctx.getApplicationInfo().uid, other=pm.getApplicationInfo(PEER,0).uid;
        byte[] pin=new byte[32];
        String hex=BuildConfig.P6_CERT_SHA256;
        for(int i=0;i<pin.length;i++)pin[i]=(byte)Integer.parseInt(hex.substring(2*i,2*i+2),16);
        if(own==other || pm.checkSignatures(ctx.getPackageName(),PEER)!=PackageManager.SIGNATURE_MATCH ||
                !pm.hasSigningCertificate(PEER,pin,PackageManager.CERT_INPUT_SHA256) ||
                !pm.hasSigningCertificate(ctx.getPackageName(),pin,PackageManager.CERT_INPUT_SHA256))throw new SecurityException();
    }

    void open() throws Exception {
        if(link!=null)throw new IllegalStateException();
        verifyPair(ctx);
        Link l=new Link();
        Intent i=new Intent().setComponent(new ComponentName(PEER, PEER_CLASSES+".BridgeService"));
        if(!ctx.bindService(i,l,Context.BIND_AUTO_CREATE))throw new SecurityException();
        link=l;
        if(!l.ready.await(10,TimeUnit.SECONDS) || l.bridge==null)throw new RemoteException();
        opens++;
    }

    void close() {
        if(link!=null) { Link l=link;link=null;l.lost=true;ctx.unbindService(l);closes++; }
    }

    JSONObject send(JSONObject msg) throws Exception {
        Link l=link;
        if(l==null || l.lost || l.bridge==null)throw new RemoteException();
        byte[] req=msg.toString().getBytes(StandardCharsets.UTF_8);
        if(req.length>72000)throw new IllegalArgumentException();
        byte[] res=l.bridge.call(req);
        if(res==null || res.length>72000 || l.lost)throw new RemoteException();
        exchanges++;
        return new JSONObject(new String(res, StandardCharsets.UTF_8));
    }
}
