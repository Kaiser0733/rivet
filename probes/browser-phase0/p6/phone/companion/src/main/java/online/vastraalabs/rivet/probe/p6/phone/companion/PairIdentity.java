package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import java.util.Locale;

final class PairIdentity {
    static final String CLIENT = "online.vastraalabs.rivet.probe.p6.phone.quick.client";

    static boolean allows(PackageManager pm, int uid) {
        try {
            byte[] pin = pin();
            if (pin == null || uid == Process.myUid()) return false;
            PackageInfo client = pm.getPackageInfo(CLIENT, 0);
            String[] owners = pm.getPackagesForUid(uid);
            return client.applicationInfo != null && client.applicationInfo.uid == uid
                && client.sharedUserId == null && owners != null && owners.length == 1
                && CLIENT.equals(owners[0])
                && pm.hasSigningCertificate(uid, pin, PackageManager.CERT_INPUT_SHA256)
                && pm.hasSigningCertificate(Process.myUid(), pin, PackageManager.CERT_INPUT_SHA256);
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    static boolean allowsLaunch(PackageManager pm, String caller) {
        try {
            return CLIENT.equals(caller) && allows(pm, pm.getPackageUid(CLIENT, 0));
        } catch (PackageManager.NameNotFoundException | RuntimeException e) {
            return false;
        }
    }

    private static byte[] pin() {
        String sha = BuildConfig.P6_CERT_SHA256.toLowerCase(Locale.ROOT);
        if (!sha.matches("[0-9a-f]{64}")) return null;
        byte[] bytes = new byte[32];
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] = (byte) Integer.parseInt(sha.substring(2 * i, 2 * i + 2), 16);
        }
        return bytes;
    }
}
