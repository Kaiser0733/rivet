package online.vastraalabs.rivet.probe.p2.server;

import android.app.Service;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.IBinder;
import android.os.Process;
import android.util.Log;

import online.vastraalabs.rivet.probe.p2.IHeartbeat;

public final class HeartbeatService extends Service {
    private static final String CLIENT = "online.vastraalabs.rivet.probe.p2.client";

    private final IHeartbeat.Stub endpoint = new IHeartbeat.Stub() {
        @Override public String heartbeat(String nonce) {
            int uid = Binder.getCallingUid();
            if (nonce == null || !nonce.matches("[0-9a-f]{32}")) {
                throw new IllegalArgumentException("invalid trial nonce");
            }
            // onBind runs as the service. This method still has the remote Binder identity.
            PackageManager pm = getPackageManager();
            if (!pm.hasSigningCertificate(uid, Pin.CERT, PackageManager.CERT_INPUT_SHA256)) {
                throw denied(nonce, uid, "signer");
            }
            if (uid == Process.myUid() || !isClient(pm, uid)) {
                throw denied(nonce, uid, "identity");
            }
            audit(nonce, uid, "heartbeat");
            return "pong:" + nonce + ":" + uid + ":" + Process.myUid();
        }
    };

    private boolean isClient(PackageManager pm, int uid) {
        try {
            PackageInfo pkg = pm.getPackageInfo(CLIENT, 0);
            return pkg.applicationInfo != null && pkg.applicationInfo.uid == uid
                    && pkg.sharedUserId == null;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private void audit(String nonce, int uid, String stage) {
        Log.i("RivetP2", nonce + " " + uid + " " + Process.myUid() + " " + stage);
    }

    private SecurityException denied(String nonce, int uid, String reason) {
        audit(nonce, uid, reason);
        return new SecurityException("p2:" + reason);
    }

    @Override public IBinder onBind(Intent intent) {
        return endpoint;
    }
}
