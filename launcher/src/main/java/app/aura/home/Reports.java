package app.aura.home;

import android.content.Context;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;

import java.io.BufferedReader;
import java.io.InputStreamReader;

/**
 * Android's own status reports (the ones "dumpsys" prints), read line by line inside Aura. Needs
 * the DUMP permission, granted once over ADB at setup; without it nothing is read. Reading stops
 * as soon as the caller has what it wants, so even a long report costs only the lines it needs.
 */
final class Reports {
    /** Takes one line; false once it has what it needs. (java.util.function arrived only in Android 7.) */
    interface Line {
        boolean take(String s);
    }

    private Reports() { }

    static boolean allowed(Context c) {
        return Compat.granted(c, "android.permission.DUMP");
    }

    /**
     * Feeds each line of system service {@code service}'s report to {@code line} until it returns
     * false. Off the main thread. Returns false if the report couldn't be read at all.
     */
    static boolean read(String service, String[] args, Line line) {
        try {
            Object b = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, service);
            if (!(b instanceof IBinder)) return false;
            read((IBinder) b, args, line);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Both ends of the pipe are closed whatever the service does: one that refuses is asked again and again. */
    static void read(IBinder service, String[] args, Line line) throws Exception {
        ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])))) {
            try {
                service.dumpAsync(pipe[1].getFileDescriptor(), args);
            } finally {
                pipe[1].close();
            }
            for (String s; (s = r.readLine()) != null; ) if (!line.take(s)) break;
        }
    }
}
