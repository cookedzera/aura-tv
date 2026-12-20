package app.aura.home;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

/**
 * After a restart, on a TV where Aura's Home button service is what makes Aura home (Google TV):
 * some restarts leave the service switched on but never started (Projectivy's users met it), and
 * one in the middle of Aura's own switching it off and on leaves it off. Aura isn't the home
 * Android opens, so nothing of Aura would run to notice: this does, once the TV has started. Taken
 * off the list by anyone else, the service stays off: that was their choice.
 */
public class Boot extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent i) {
        if (i == null) return;
        String act = i.getAction();
        final Context app = c.getApplicationContext();
        if (Intent.ACTION_TIME_CHANGED.equals(act) || Intent.ACTION_TIMEZONE_CHANGED.equals(act)) {
            Bedtime.reschedule(app);
            return;
        }
        if (!Intent.ACTION_BOOT_COMPLETED.equals(act)) return;
        if (android.provider.Settings.Global.getInt(app.getContentResolver(), "boot_count", -1) < 0) {
            android.content.SharedPreferences p = Prefs.device(app);
            p.edit().putInt(HomeRole.BOOTS, p.getInt(HomeRole.BOOTS, 0) + 1).apply();
        }
        Power.restoreVolume(app);
        Bedtime.reschedule(app);
        // the TV went off in the moment the service was being switched off and on again: back on,
        // unless it was switched off for good meanwhile
        boolean healed = false;
        if (Prefs.device(app).getBoolean("keys_healing", false)) {
            if (HomeKeys.wanted(app)) HomeKeys.set(app, true, true);
            Prefs.device(app).edit().putBoolean("keys_healing", false).apply();
            healed = true;
        }
        // a restart wipes the alarms: the look every 15 minutes is set again now, not only six seconds
        // in (see AuraApp), which a TV short of memory may not give Aura. Off the main thread: it's busy
        new SafeThread(() -> DailyJob.healing(app, HomeKeys.wanted(app)), "healing").start();
        if (healed) return;
        if (!HomeKeys.wanted(app) || HomeRole.held(app) || !HomeKeys.takeover(app)) return;
        if (!HomeKeys.on(app)) {
            // back on only where Aura's own switching left it off; taken off by anyone else, it stays off
            HomeKeys.relist(app);
            return;
        }
        // on, yet it may not have started: given a few seconds, then switched off and on again
        final PendingResult wait = goAsync();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!HomeKeys.live) HomeKeys.heal(app, wait::finish);
            else wait.finish();
        }, 4500);
    }
}
