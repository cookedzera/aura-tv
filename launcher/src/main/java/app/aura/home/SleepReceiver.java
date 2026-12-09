package app.aura.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Drives the Gentle Sleep timer and Bedtime & Kids auto-schedule alarms. */
public class SleepReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null) return;
        String a = i.getAction();
        if (Power.WARN_5M.equals(a)) Power.warnFiveMinutes(c);
        else if (Power.FADE.equals(a)) Power.fadeStep(c, i.getIntExtra("step", 0));
        else if (Power.RESTORE.equals(a)) Power.restoreVolume(c);
        else if (Power.SLEEP.equals(a)) {
            final PendingResult wait = goAsync();
            Power.sleepNow(c, wait != null ? wait::finish : null);
        }
        else if (Bedtime.WARN_5M.equals(a)) Bedtime.onWarn5m(c);
        else if (Bedtime.TRIGGER.equals(a)) Bedtime.onTrigger(c);
        else if (Bedtime.WAKE.equals(a)) Bedtime.onWake(c);
    }
}
