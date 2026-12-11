package online.vastraalabs.rivet.probe.p6.phone.companion;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.wifi.WifiManager;
import android.provider.Settings;

final class OfflineFence {
    static boolean ready(Context ctx) {
        try {
            ConnectivityManager connections = ctx.getSystemService(ConnectivityManager.class);
            WifiManager wifi = ctx.getApplicationContext().getSystemService(WifiManager.class);
            return Settings.Global.getInt(ctx.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0) == 1
                && wifi != null && wifi.getWifiState() == WifiManager.WIFI_STATE_DISABLED
                && connections != null && connections.getAllNetworks().length == 0;
        } catch (RuntimeException denied) {
            return false;
        }
    }
}
