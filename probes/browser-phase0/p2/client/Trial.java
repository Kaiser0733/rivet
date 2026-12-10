package online.vastraalabs.rivet.probe.p2.client;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.os.RemoteException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import online.vastraalabs.rivet.probe.p2.IHeartbeat;

public final class Trial extends Instrumentation {
    private static final String SERVER = "online.vastraalabs.rivet.probe.p2.server";
    private final CountDownLatch connected = new CountDownLatch(1);
    private final Bundle receipt = new Bundle();
    private String nonce;
    private IBinder endpoint;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder service) {
            endpoint = service;
            connected.countDown();
        }
        @Override public void onServiceDisconnected(ComponentName name) { }
        @Override public void onNullBinding(ComponentName name) { connected.countDown(); }
        @Override public void onBindingDied(ComponentName name) { connected.countDown(); }
    };

    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        nonce = args.getString("nonce", "");
        start();
    }

    @Override public void onStart() {
        Context context = getTargetContext();
        receipt.putString("nonce", nonce);
        receipt.putString("package", context.getPackageName());
        receipt.putInt("uid", Process.myUid());
        int permission = context.checkSelfPermission(SERVER + ".BIND");
        receipt.putString("permission", permission == PackageManager.PERMISSION_GRANTED ? "granted" : "denied");
        String outcome = "invalid_nonce";
        if (nonce.matches("[0-9a-f]{32}")) outcome = call(context);
        receipt.putString("outcome", outcome);
        finish(Activity.RESULT_OK, receipt);
    }

    private String call(Context context) {
        Intent intent = new Intent().setComponent(new ComponentName(SERVER, SERVER + ".HeartbeatService"));
        boolean bound;
        try {
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE);
        } catch (SecurityException denied) {
            return "bind_denied";
        }
        if (!bound) return "not_bound";
        try {
            if (!connected.await(25, TimeUnit.SECONDS) || endpoint == null) return "no_endpoint";
            String pong = IHeartbeat.Stub.asInterface(endpoint).heartbeat(nonce);
            receipt.putString("reply", pong);
            return "reply";
        } catch (SecurityException denied) {
            String reason = denied.getMessage();
            if ("p2:signer".equals(reason)) return "signer_denied";
            if ("p2:identity".equals(reason)) return "identity_denied";
            return "unexpected_security_exception";
        } catch (RemoteException e) {
            return "remote_error";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        } finally {
            context.unbindService(connection);
        }
    }
}
