package app.aura.home;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * The Smart Stack's leading card, kept on the TV for the next start. After a restart Android takes
 * many seconds to answer what was watched and what is new; home shows this one card meanwhile, as it
 * shows its saved list of apps, and the real cards take over when they are known.
 */
final class KeptCard {
    private static final String DIR = "kept_card";
    private static final Object LOCK = new Object();
    /** What is on disk, so an unchanged card isn't written again. */
    private static String written;

    String profile, kicker, title, sub, label, key, pkg, note, decline;
    int color;
    float progress;
    long dwellMs;
    /** The day it belongs to ("new today", "tonight"), or 0 for something you are partway through. */
    long day;
    boolean fresh;
    Intent intent;
    Bitmap art;

    private KeptCard() {
    }

    /** The card as the stack shows it, or null for one that only means something at this moment. */
    static KeptCard of(SmartStack.Slide s, String profile, long day) {
        if (s == null || s.intent == null || s.action != null || s.title == null || s.key == null) return null;
        // an app's own card isn't a show, whatever picture has been painted for it: see ofApp
        if (s.mark != null || s.art == null && s.programmePackage == null) return null;
        KeptCard k = new KeptCard();
        k.profile = profile;
        k.kicker = s.kicker;
        k.title = s.title;
        k.sub = s.sub;
        k.label = s.label;
        k.key = s.key;
        k.pkg = s.programmePackage;
        k.note = s.note;
        k.decline = s.decline;
        k.color = s.color;
        k.progress = s.progress;
        k.dwellMs = s.dwellMs;
        k.day = day;
        k.fresh = s.fresh;
        k.intent = s.intent;
        k.art = s.art;
        return k;
    }

    /** An app the stack suggested, or null for any other card. */
    static KeptCard ofApp(SmartStack.Slide s, String profile, String kicker) {
        String app = Taste.app("");
        if (s == null || s.key == null || !s.key.startsWith(app) || s.intent == null || s.action != null || s.title == null) return null;
        KeptCard k = new KeptCard();
        k.profile = profile;
        k.kicker = kicker;
        k.title = k.label = s.title;
        k.sub = "";
        k.key = s.key;
        k.pkg = s.key.substring(app.length());
        k.decline = s.decline;
        k.color = s.color;
        k.dwellMs = s.dwellMs;
        k.intent = s.intent;
        return k;
    }

    SmartStack.Slide slide() {
        SmartStack.Slide s = new SmartStack.Slide();
        s.kicker = kicker;
        s.title = title;
        s.sub = sub;
        s.label = label;
        s.key = key;
        s.programmePackage = key.startsWith(Taste.app("")) ? null : pkg;
        s.note = note;
        s.decline = decline;
        s.color = color;
        s.progress = progress;
        s.dwellMs = dwellMs;
        s.fresh = fresh;
        s.intent = intent;
        s.art = art;
        return s;
    }

    private String signature() {
        return profile + '\n' + kicker + '\n' + title + '\n' + sub + '\n' + Math.round(progress * 50) + '\n' + day + '\n'
                + (art != null ? art.getWidth() + "x" + art.getHeight() : "") + '\n'
                + (intent != null ? intent.toUri(Intent.URI_INTENT_SCHEME) : "");
    }

    /** Off the main thread; null forgets the card that was kept. */
    static void save(Context c, KeptCard k) {
        synchronized (LOCK) {
            String sig = k == null ? "" : k.signature();
            if (sig.equals(written)) return;
            File dir = new File(c.getFilesDir(), DIR), json = new File(dir, "card.json"), pic = new File(dir, "art.jpg");
            try {
                // first the words go, so a card is never shown with another one's picture
                if (json.exists() && !json.delete()) return;
                written = null;
                if (k == null) {
                    pic.delete();
                    written = sig;
                    return;
                }
                if (!dir.isDirectory() && !dir.mkdirs()) return;
                Bitmap b = k.art;
                boolean drawn = false;
                if (b != null && !b.isRecycled()) {
                    try (FileOutputStream f = new FileOutputStream(pic)) {
                        drawn = b.compress(Bitmap.CompressFormat.JPEG, 88, f);
                    }
                }
                if (!drawn) {
                    pic.delete();
                    if (k.pkg == null) return;
                }
                JSONObject o = new JSONObject().put("profile", k.profile).put("kicker", k.kicker).put("title", k.title)
                        .put("sub", k.sub).put("label", k.label).put("key", k.key).put("pkg", k.pkg).put("note", k.note)
                        .put("decline", k.decline).put("color", k.color).put("progress", (double) k.progress)
                        .put("dwell", k.dwellMs).put("day", k.day).put("fresh", k.fresh).put("art", drawn)
                        .put("lang", java.util.Locale.getDefault().toString())
                        .put("intent", k.intent.toUri(Intent.URI_INTENT_SCHEME));
                File tmp = new File(dir, "card.tmp");
                try (FileOutputStream f = new FileOutputStream(tmp)) {
                    f.write(o.toString().getBytes("UTF-8"));
                }
                if (tmp.renameTo(json)) written = sig;
            } catch (Exception e) {
                json.delete();
            }
        }
    }

    /** Off the main thread. The kept card if it still holds for this profile, language and day, else null. */
    static KeptCard load(Context c, String profile, long today) {
        synchronized (LOCK) {
            File dir = new File(c.getFilesDir(), DIR), json = new File(dir, "card.json");
            if (!json.isFile() || json.length() > 64_000) return null;
            try (InputStream in = new FileInputStream(json)) {
                ByteArrayOutputStream all = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                for (int n; (n = in.read(buf)) > 0; ) all.write(buf, 0, n);
                JSONObject o = new JSONObject(all.toString("UTF-8"));
                if (!profile.equals(text(o, "profile"))) return null;
                if (!java.util.Locale.getDefault().toString().equals(text(o, "lang"))) return null;
                KeptCard k = new KeptCard();
                k.day = o.optLong("day");
                if (k.day != 0 && k.day != today) return null;
                k.profile = profile;
                k.kicker = text(o, "kicker");
                k.title = text(o, "title");
                k.sub = text(o, "sub");
                k.label = text(o, "label");
                k.key = text(o, "key");
                k.pkg = text(o, "pkg");
                k.note = text(o, "note");
                k.decline = text(o, "decline");
                k.color = o.optInt("color", 0xFF8AA0C0);
                k.progress = (float) o.optDouble("progress", 0);
                k.dwellMs = o.optLong("dwell", 7_000);
                k.fresh = o.optBoolean("fresh");
                k.intent = Continue.parseTvIntent(c, o.getString("intent"), k.pkg);
                if (k.intent == null) return null;
                if (o.optBoolean("art")) {
                    k.art = BitmapFactory.decodeFile(new File(dir, "art.jpg").getPath());
                    if (k.art == null) return null;
                }
                return k.title == null || k.key == null ? null : k;
            } catch (Exception | OutOfMemoryError e) {
                return null;
            }
        }
    }

    private static String text(JSONObject o, String key) {
        return o.isNull(key) ? null : o.optString(key, null);
    }
}
