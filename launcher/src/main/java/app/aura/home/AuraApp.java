package app.aura.home;

import android.app.Application;

/**
 * Aura's process, before any of its parts: the problem log and the crash watch go in first, so a
 * crash in the Home button service, the screensaver, the media listener or a background job is
 * kept too, not only one on the home screen.
 */
public class AuraApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        // Light mode known from the process's start, for whatever runs before the home screen does
        // (a job, the screensaver, Control Center's tiles): the home screen applies it again as it opens
        Ui.light = Perf.light(this);
        Words.init(this);
        Ui.syncPrefs(this);
        Backdrop.calm = Ui.light || Ui.reduceMotion;
        Trouble.init(this);
        Safety.watch(this);
        // phones and computers can play on the TV whenever Aura's process runs (the Home button
        // service keeps it running), not only while home is on screen; wait until startup settles
        // so DLNA's sockets and multicast lock don't compete with Home's first frame
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.postDelayed(() -> new SafeThread(() -> Renderer.apply(this), "dlna-apply").start(), 5000);
        AuraLink.apply(this);
        HomeKeys.watchList(this);
        new SafeThread(() -> {
            MediaTek.recover(this);
            TvFreeze.mend(this);
            // a force-stop (some firmware does one in standby) takes the alarms with it, and home may not open again before bedtime
            Bedtime.reschedule(this);
        }, "tv-own").start();
        // the process is back (a job, a cast, a remote command) after Android ended it for memory:
        // on Android 11+ that put the Home button service on a "crashed" list, where only a switch
        // off and on brings it back, and waiting for someone to open Aura's home screen could mean
        // a Home button that does nothing for hours. A force-stop (firmware does that in standby)
        // takes the service off the list instead
        if (HomeKeys.wanted(this)) {
            h.postDelayed(() -> {
                if (!HomeKeys.on(this)) HomeKeys.revive(this);
                if (android.os.Build.VERSION.SDK_INT >= 30 && !HomeKeys.live && HomeKeys.wanted(this) && HomeKeys.takeover(this)) {
                    long wait = HomeKeys.healWaitMs();
                    if (wait > 0) {
                        h.postDelayed(() -> {
                            if (!HomeKeys.live && HomeKeys.wanted(this) && HomeKeys.takeover(this)) HomeKeys.heal(this);
                        }, wait + 250);
                    } else {
                        HomeKeys.heal(this);
                    }
                }
                new SafeThread(() -> DailyJob.healing(this, HomeKeys.wanted(this)), "healing").start();
            }, 6000);
        }
    }
}
