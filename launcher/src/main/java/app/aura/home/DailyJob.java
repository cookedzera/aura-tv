package app.aura.home;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.os.Handler;
import android.os.Looper;

import java.io.File;

/**
 * Runs the background imports off the main thread whenever the system grants the job: a few new
 * photographs for the wall, then (weekly) the pool of Tonight's picks. On Android 11+ the Home
 * button service is looked at from here too (see {@link #healing}).
 */
public class DailyJob extends JobService {
    /** The space station flyovers' download job, from before the screensaver kept only photographs and quotes. */
    static final int OLD_FLYOVER_JOB = 43;
    static final int HEAL_JOB = 44;
    private static final long LOOK_MS = 15 * 60_000L, BACKUP_MS = 6 * 3_600_000L;
    private static final java.util.concurrent.atomic.AtomicBoolean busy = new java.util.concurrent.atomic.AtomicBoolean();
    private final Handler main = new Handler(Looper.getMainLooper());
    private Thread worker;
    private int workerJobId;
    private Runnable heal;

    @Override
    public boolean onStartJob(JobParameters params) {
        if (params.getJobId() == OLD_FLYOVER_JOB) return false;
        final android.content.Context c = getApplicationContext();
        if (params.getJobId() == HEAL_JOB) {
            // without the secure-settings permission a heal can't switch anything: no use waking Aura for it
            if (!HomeKeys.wanted(c) || !Compat.granted(c, android.Manifest.permission.WRITE_SECURE_SETTINGS)) {
                healing(c, false);
                return false;
            }
            if (HomeKeys.live) return false;
            // after AuraApp's own look, 6 s into a process this job may just have started
            heal = () -> HomeKeys.heal(c, () -> {
                try {
                    jobFinished(params, false);
                } catch (RuntimeException ignored) {
                }
            });
            main.postDelayed(heal, 6_500);
            return true;
        }
        // Wait out the post-boot settling window before downloading photos or checking updates so the
        // home screen and TV services settle first; one-off catch-up asks JobScheduler to retry.
        if (Compat.justBooted()) {
            jobFinished(params, true);
            return true;
        }
        if (small(c) && waits(MediaWatch.now(c))) {
            jobFinished(params, true);
            return true;
        }
        if (!busy.compareAndSet(false, true)) return false;
        workerJobId = params.getJobId();
        worker = new SafeThread(() -> {
            // Android hears the job is done whatever happens below (the steps catch their own trouble)
            boolean complete = false;
            try {
                // downloads and photo resizing, well behind whatever is on screen
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
                complete = true;
                // each step on its own: one that fails (offline, a source that changed its answers)
                // no longer skips the ones after it, and Android always hears the job is done
                // one small request, first: the photo import below spaces its requests and takes minutes
                step("update-check", () -> {
                    Updater.notice(c);
                    return true;
                });
                // Never burn multi-MB background photo/catalogue downloads on a metered hotspot or nearly-full TV.
                if (!metered(c) && !lowStorage(c)) {
                    complete &= step("daily", () -> Daily.run(c));
                    // then a few photographs for the wall, from the sources switched on
                    complete &= step("photos", () -> Gallery.run(c));
                    // switched off for everyone, nothing is asked for it
                    complete &= step("picks", () -> {
                        if (Prefs.picksAnywhere(c)) Picks.refresh(c, false);
                        return true;
                    });
                    complete &= step("new-today", () -> {
                        Fresh.refresh(c);
                        return true;
                    });
                }
            } finally {
                busy.set(false);
                // stopped by Android (onStopJob): it already knows
                if (!Thread.currentThread().isInterrupted()) {
                    // a one-off catch-up that hit a network failure asks to be retried later
                    try {
                        jobFinished(params, !complete && params.getJobId() == Daily.JOB_NOW);
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }, "daily-photos");
        try {
            worker.start();
        } catch (RuntimeException | OutOfMemoryError e) {
            busy.set(false);
            return false;
        }
        return true;
    }

    /** The quarter-hourly look at the Home button service (see {@link #healing}). */
    public static class Look extends BroadcastReceiver {
        @Override
        public void onReceive(android.content.Context context, android.content.Intent i) {
            final android.content.Context c = context.getApplicationContext();
            // the TV's own Settings write it back their way whenever they're used
            TvFreeze.mend(c);
            if (!HomeKeys.wanted(c) || !Compat.granted(c, android.Manifest.permission.WRITE_SECURE_SETTINGS)) {
                healing(c, false);
                return;
            }
            if (HomeKeys.live) return;
            final PendingResult wait = goAsync();
            // after AuraApp's own look, 6 s into a process this alarm may just have started
            new Handler(Looper.getMainLooper()).postDelayed(() -> HomeKeys.heal(c, () -> {
                if (wait != null) wait.finish();
            }), 6_500);
        }
    }

    private static final long MIN_FREE_BYTES = 150L << 20;

    static boolean metered(android.content.Context c) {
        try {
            android.net.ConnectivityManager cm = Compat.svc(c, android.net.ConnectivityManager.class);
            return cm != null && cm.isActiveNetworkMetered();
        } catch (RuntimeException e) {
            return false;
        }
    }

    static boolean lowStorage(android.content.Context c) {
        try {
            File dir = c.getFilesDir();
            long free = dir != null ? dir.getUsableSpace() : Long.MAX_VALUE;
            return free > 0 && free < MIN_FREE_BYTES;
        } catch (RuntimeException e) {
            return false;
        }
    }

    private interface Step {
        boolean run() throws Exception;
    }

    /** One step of the job: false when it couldn't finish. Being offline is normal; anything else is noted. */
    private static boolean step(String name, Step s) {
        if (Thread.currentThread().isInterrupted()) return false;
        try {
            return s.run();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (java.io.IOException e) {
            return false;
        } catch (Throwable e) {
            Trouble.caught("daily job: " + name, e);
            return false;
        }
    }

    /**
     * On a small TV (Light mode, or about 2 GB of memory and less) the downloads and photo resizing
     * wait while something is playing: the memory is the video's. Android tries again later.
     */
    static boolean small(android.content.Context c) {
        return Perf.light(c) || Perf.tightRam(c);
    }

    static boolean waits(MediaWatch.Playing p) {
        return p != null && p.playing;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        if (params.getJobId() == HEAL_JOB) {
            if (heal != null) main.removeCallbacks(heal);
            return false;
        }
        if (worker != null && params.getJobId() == workerJobId) worker.interrupt();
        return params.getJobId() == Daily.JOB_NOW;
    }

    /**
     * On Android 11+ a Home button service whose process died stays dead until it's switched off and
     * on, and nothing of Aura may run to see it: while the service is wanted ({@code on}), an alarm
     * starts Aura every quarter of an hour to heal it. An alarm, not a job: on some TVs (MediaTek's
     * Android 11) each timed job holds the whole system up for two seconds as it comes due. The job
     * stays behind it four times a day, for a firmware that drops alarms or a restart.
     */
    static synchronized void healing(android.content.Context c, boolean on) {
        if (android.os.Build.VERSION.SDK_INT < 30) return;
        JobScheduler js = Compat.svc(c, JobScheduler.class);
        if (js == null) return;
        try {
            boolean look = on && Compat.granted(c, android.Manifest.permission.WRITE_SECURE_SETTINGS);
            AlarmManager am = Compat.svc(c, AlarmManager.class);
            if (am != null) {
                PendingIntent pi = PendingIntent.getBroadcast(c, HEAL_JOB, new android.content.Intent(c, Look.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
                if (look) am.setInexactRepeating(AlarmManager.ELAPSED_REALTIME, android.os.SystemClock.elapsedRealtime() + LOOK_MS, LOOK_MS, pi);
                else am.cancel(pi);
            }
            JobInfo waiting = Daily.waiting(js, HEAL_JOB);
            if (!look) js.cancel(HEAL_JOB);
            else if (waiting == null || waiting.getIntervalMillis() != BACKUP_MS) js.schedule(new JobInfo.Builder(HEAL_JOB, new ComponentName(c, DailyJob.class))
                    .setPeriodic(BACKUP_MS)
                    .setPersisted(true)
                    .build());
        } catch (RuntimeException ignored) {
            // called from the Home button service as it connects, which mustn't go down with it
        }
    }
}
