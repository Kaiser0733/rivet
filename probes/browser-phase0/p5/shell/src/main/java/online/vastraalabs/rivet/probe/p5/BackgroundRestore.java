package online.vastraalabs.rivet.probe.p5;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Process;

public final class BackgroundRestore extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        String prefix = context.getPackageName();
        boolean start = (prefix + ".COLD_RESTORE").equals(intent.getAction());
        if (!start && !(prefix + ".RESTORE_STATUS").equals(intent.getAction())) return;
        boolean cold = !FixtureTabs.isWarm();
        if (!start && cold) {
            setResultCode(Activity.RESULT_CANCELED);
            setResultData("background process lost");
            return;
        }
        FixtureTabs tabs = FixtureTabs.get(context);
        if (!start) tabs.flush();
        boolean restored = (!start || cold) && tabs.error == null && tabs.tabs.size() == 2;
        setResultCode(restored ? Activity.RESULT_OK : Activity.RESULT_CANCELED);
        setResultData("cold=" + cold + " pid=" + Process.myPid() + " run=" + tabs.run
                + " restore_calls=" + (restored ? 2 : 0) + " gecko_ack=" + tabs.acknowledged()
                + " selected_slot=" + (tabs.selected + 1));
    }
}
