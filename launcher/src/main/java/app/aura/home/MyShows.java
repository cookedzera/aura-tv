package app.aura.home;

import static android.view.ViewGroup.LayoutParams.MATCH_PARENT;
import static android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.*;
import java.util.concurrent.ExecutorService;

/** An on-demand library. Only the items visible on this screen own artwork. */
public final class MyShows extends Activity {
    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Ui.fit(base));
    }

    static final int[] NAMES = {
        R.string.shows_continue,
        R.string.shows_releases,
        R.string.shows_saved,
        R.string.shows_shared,
        R.string.shows_hidden
    };
    private static final int[] EMPTY = {
        R.string.shows_nothing,
        R.string.shows_no_releases,
        R.string.shows_no_saved,
        R.string.shows_no_shared,
        R.string.shows_no_hidden
    };
    private final ExecutorService io =
            Compat.background("shows", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final ExecutorService providers =
            Compat.background("shows-where", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    private final ExecutorService art =
            Compat.background("shows-art", android.os.Process.THREAD_PRIORITY_BACKGROUND);
    final Map<Shows.Entry, Bitmap> pictures = new IdentityHashMap<>();
    private String owner;
    private int generation;
    private volatile int revision;
    int page, at;
    boolean tabs, details;
    private boolean opened, failed, stopped;
    private boolean choosing;
    private Shows.Entry pending;
    private final int[] positions = new int[NAMES.length];
    private Map<String, String> localPosters;
    private Shows library;
    private ShowStage stage;
    private FrameLayout root, overlay;
    private LinearLayout list;
    private final Runnable fill = this::loadPictures;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (Profiles.kids(this)) {
            finish();
            return;
        }
        Ui.init(this);
        owner = Profiles.current(this);
        if (state != null) {
            page = state.getInt("section");
            at = state.getInt("row");
        }
        root = new FrameLayout(this);
        stage = new ShowStage(this);
        root.addView(stage, MATCH_PARENT, MATCH_PARENT);
        FrameLayout.LayoutParams logo = new FrameLayout.LayoutParams(dp(29), dp(29));
        logo.leftMargin = dp(50);
        logo.topMargin = dp(31);
        root.addView(new Horizon.Mark(this), logo);
        setContentView(root);
        Compat.keyboardForText(getWindow(), root);
        stage.requestFocus();
    }

    private int dp(int n) {
        return Ui.dp(n);
    }

    private boolean valid() {
        return !isDestroyed()
                && !isFinishing()
                && owner != null
                && !Profiles.kids(this)
                && owner.equals(Profiles.current(this));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!valid()) {
            finish();
            return;
        }
        stopped = false;
        if (library == null || opened) refresh();
        else update();
        opened = false;
    }

    @Override
    protected void onStop() {
        stopped = true;
        choosing = false;
        revision++;
        if (stage != null) stage.removeCallbacks(fill);
        pictures.clear();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        generation++;
        revision++;
        io.shutdownNow();
        art.shutdownNow();
        providers.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putInt("section", page);
        out.putInt("row", at);
    }

    private void refresh() {
        int g = ++generation;
        dismiss();
        library = null;
        failed = false;
        update();
        io.execute(
                () -> {
                    Shows result;
                    try {
                        result = new Shows(getApplicationContext());
                    } catch (RuntimeException error) {
                        Trouble.caught("My Shows", error);
                        result = null;
                    }
                    Shows ready = result;
                    runOnUiThread(
                            () -> {
                                if (!valid() || generation != g || stopped) return;
                                library = ready;
                                failed = ready == null;
                                at = Math.min(at, Math.max(0, rows().size() - 1));
                                update();
                            });
                });
    }

    List<Shows.Entry> rows() {
        return library == null ? Collections.emptyList() : library.sections.get(page);
    }

    Shows.Entry current() {
        return rows().isEmpty() ? null : rows().get(at);
    }

    String emptyText() {
        return getString(
                failed
                        ? R.string.couldnt_open_that
                        : library == null ? R.string.shows_busy : EMPTY[page]);
    }

    boolean ready() {
        return failed || library != null;
    }

    boolean canOpen() {
        return current() != null && current().open != null;
    }

    String verb() {
        if (page == Shows.HIDDEN) return getString(R.string.shows_restore);
        if (canOpen()) return current().verb;
        return getString(R.string.settings_manage);
    }

    private int alternate() {
        if (page != Shows.NEXT) return Shows.NEXT;
        if (library != null)
            for (int n : new int[] {Shows.SAVED, Shows.NEW, Shows.TOGETHER})
                if (!library.sections.get(n).isEmpty()) return n;
        return -1;
    }

    String emptyAction() {
        int dest = alternate();
        return getString(dest < 0 ? R.string.home_ok_back : NAMES[dest]);
    }

    void section(int dest) {
        if (dest < 0 || dest >= NAMES.length) return;
        positions[page] = at;
        page = dest;
        at = Math.max(0, Math.min(positions[page], rows().size() - 1));
        tabs = true;
        update();
    }

    void move(int delta) {
        int n = rows().size();
        if (n < 2) return;
        tabs = false;
        at = Compat.mod(at + delta, n);
        update();
    }

    private void describe() {
        Shows.Entry e = current();
        stage.setContentDescription(
                getString(NAMES[page])
                        + ", "
                        + (e == null
                                ? emptyText()
                                : e.title
                                        + ", "
                                        + e.subtitle
                                        + ", "
                                        + verb()
                                        + ", "
                                        + getString(R.string.settings_manage)));
        stage.invalidate();
    }

    void update() {
        int r = ++revision;
        pending = null;
        stage.removeCallbacks(fill);
        Shows.Entry item = current();
        describe();
        if (item == null) {
            pictures.clear();
            return;
        }
        if (page != Shows.HIDDEN && item.verb == null) {
            (item.legacy == null ? io : providers)
                    .execute(
                            () -> {
                                if (revision != r) return;
                                Shows.Entry resolved;
                                try {
                                    resolved = Shows.destination(getApplicationContext(), item);
                                } catch (RuntimeException ex) {
                                    resolved = new Shows.Entry(item.title, item.pkg);
                                }
                                Shows.Entry result = resolved;
                                runOnUiThread(
                                        () -> {
                                            if (!valid() || revision != r) return;
                                            pending = result;
                                            publish();
                                        });
                            });
        }
        // Commit the title and the button before any image IO.
        stage.postDelayed(fill, 48);
    }

    // An OK already held belongs to the action the viewer saw at key-down.
    private void publish() {
        Shows.Entry item = current();
        if (item == null || pending == null || choosing || details) return;
        item.verb = pending.verb == null ? getString(R.string.shows_no_app) : pending.verb;
        item.open = pending.open;
        pending = null;
        describe();
    }

    private void loadPictures() {
        int r = revision;
        int count = Math.min(7, rows().size());
        List<Shows.Entry> visible = new ArrayList<>(count);
        List<Shows.Entry> needed = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            Shows.Entry e = rows().get((at + i) % rows().size());
            visible.add(e);
            Bitmap b = pictures.get(e);
            if (b == null || i == 0 && Math.max(b.getHeight(), b.getWidth()) < 250) needed.add(e);
        }
        pictures.keySet().retainAll(visible);
        if (needed.isEmpty()) return;
        boolean weak = Perf.lowEnd(this);
        art.execute(
                () -> {
                    for (Shows.Entry e : needed) {
                        if (revision != r) return;
                        String local = e.localArt;
                        if (local == null && e.posterUri == null) {
                            if (localPosters == null) {
                                localPosters = new HashMap<>();
                                for (Picks.Pick pick : Picks.load(getApplicationContext()))
                                    localPosters.put(Continue.key(pick.name), pick.poster);
                            }
                            local = localPosters.get(Continue.key(e.title));
                        }
                        if (local == null && e.posterUri == null) continue;
                        int edge = e == visible.get(0) ? (weak ? 512 : 720) : (weak ? 172 : 240);
                        Bitmap b =
                                Continue.shelfPicture(
                                        getApplicationContext(), e.posterUri, local, edge);
                        if (b != null && revision == r)
                            runOnUiThread(
                                    () -> {
                                        if (valid() && revision == r) {
                                            pictures.put(e, b);
                                            stage.postInvalidateOnAnimation();
                                        }
                                    });
                    }
                });
    }

    void select() {
        if (!valid() || !ready()) return;
        if (tabs) {
            tabs = false;
            describe();
            return;
        }
        Shows.Entry e = current();
        if (e == null) {
            if (!ready()) return;
            int dest = alternate();
            if (dest < 0) {
                startActivity(
                        new android.content.Intent(this, HomeActivity.class)
                                .addFlags(
                                        android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
                                                | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP));
                finish();
            } else {
                section(dest);
                tabs = false;
                describe();
            }
            return;
        }
        if (page == Shows.HIDDEN) {
            restore(e);
            return;
        }
        if (e.open != null) open(e);
        else options();
    }

    private void restore(Shows.Entry e) {
        Shows.change(this, Shows.HIDE, e, false);
        change(e, Shows.FINISH, false);
    }

    private void open(Shows.Entry e) {
        if (!valid()) {
            finish();
            return;
        }
        try {
            startActivity(e.open);
            opened = true;
            if (e.pkg != null && !e.pkg.isEmpty()) HomeKeys.noteOpened(e.pkg);
        } catch (RuntimeException ex) {
            if ((ex instanceof android.content.ActivityNotFoundException || ex instanceof SecurityException)
                    && e.pkg != null && !e.pkg.isEmpty() && HomeKeys.allowed(this, e.pkg)) {
                android.content.pm.PackageManager pm = getPackageManager();
                android.content.Intent fb = pm.getLeanbackLaunchIntentForPackage(e.pkg);
                if (fb == null) fb = pm.getLaunchIntentForPackage(e.pkg);
                if (fb != null && !fb.filterEquals(e.open)) {
                    try {
                        startActivity(fb.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK));
                        opened = true;
                        HomeKeys.noteOpened(e.pkg);
                        return;
                    } catch (RuntimeException ignored) {
                    }
                }
            }
            Toast.makeText(this, R.string.couldnt_open_that, Toast.LENGTH_SHORT).show();
        }
    }

    private void change(Shows.Entry e, String key, boolean add) {
        if (!valid()) {
            finish();
            return;
        }
        Shows.change(this, key, e, add);
        refresh();
    }

    private static GradientDrawable surface(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(Ui.dpf(radius));
        return shape;
    }

    private void action(int label, Runnable click) {
        action(getString(label), click);
    }

    private void action(String label, Runnable click) {
        TextView v = Ui.text(this, 17, Ui.semibold, 0xffffffff);
        v.setText(label);
        v.setPadding(dp(15), 0, dp(15), 0);
        v.setGravity(Gravity.CENTER_VERTICAL);
        Ui.shrinkToWidth(v, 13);
        v.setFocusable(true);
        v.setOnClickListener(x -> click.run());
        v.setOnFocusChangeListener(
                (x, f) -> {
                    v.setBackground(surface(f ? 0xfff6f8fb : 0x14ffffff, 12));
                    v.setTextColor(f ? 0xff101925 : 0xffffffff);
                });
        v.setBackground(surface(0x14ffffff, 12));
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(MATCH_PARENT, dp(48));
        p.bottomMargin = dp(6);
        list.addView(v, p);
    }

    void options() {
        Shows.Entry e = current();
        if (details || e == null || !valid()) return;
        details = true;
        overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0x9400050d);
        overlay.setOnClickListener(v -> dismiss());
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(19), dp(18), dp(19), dp(18));
        list.setBackground(surface(0xff192332, 24));
        FrameLayout.LayoutParams p =
                new FrameLayout.LayoutParams(
                        dp(406), WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL);
        p.rightMargin = dp(44);
        overlay.addView(list, p);
        TextView title = Ui.text(this, 23, Ui.bold, 0xffffffff);
        title.setText(e.title);
        title.setSingleLine(false);
        title.setMaxLines(2);
        title.setPadding(dp(8), 0, dp(6), dp(18));
        list.addView(title);
        if (page == Shows.HIDDEN) {
            action(R.string.shows_restore, () -> restore(e));
        } else {
            if (e.open != null) action(e.verb, () -> open(e));
            boolean saved = library.saved.containsKey(e.key);
            action(
                    saved ? R.string.shows_remove : R.string.shows_save,
                    () -> {
                        Shows.Entry original = library.saved.get(e.key);
                        if (saved && original.legacy != null)
                            io.execute(
                                    () -> {
                                        if (owner.equals(Profiles.current(this))
                                                && Watch.saved(this, original.legacy))
                                            Watch.toggle(this, original.legacy);
                                    });
                        change(e, Shows.SAVE, !saved);
                    });
            boolean shared = library.together.containsKey(e.key);
            action(
                    shared ? R.string.shows_unshare : R.string.shows_share,
                    () -> change(e, Shows.SHARE, !shared));
            action(R.string.shows_finish, () -> change(e, Shows.FINISH, true));
            action(R.string.shows_hide, () -> change(e, Shows.HIDE, true));
            TextView hint = Ui.text(this, 14, Ui.regular, 0xffbfd0e3);
            hint.setSingleLine(false);
            hint.setPadding(dp(8), dp(7), dp(8), 0);
            hint.setText(e.open == null ? R.string.shows_no_app : R.string.shows_shared_hint);
            list.addView(hint);
        }
        stage.setFocusable(false);
        root.addView(overlay, MATCH_PARENT, MATCH_PARENT);
        list.getChildAt(1).requestFocus();
        stage.invalidate();
    }

    private void dismiss() {
        if (!details) return;
        details = false;
        root.removeView(overlay);
        overlay = null;
        list = null;
        stage.setFocusable(true);
        stage.requestFocus();
        stage.invalidate();
        publish();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int k = event.getKeyCode();
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        if (Pad.isConfirm(k)) {
            choosing = down;
            if (!down) stage.post(this::publish);
        }
        if (details) {
            if (k == KeyEvent.KEYCODE_BACK || k == KeyEvent.KEYCODE_DPAD_LEFT) {
                if (down && event.getRepeatCount() == 0) dismiss();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }
        if (k == KeyEvent.KEYCODE_BACK) {
            if (down && event.getRepeatCount() == 0) {
                if (tabs && current() != null) {
                    tabs = false;
                    describe();
                } else finish();
            }
            return true;
        }
        if (k >= KeyEvent.KEYCODE_DPAD_UP && k <= KeyEvent.KEYCODE_DPAD_RIGHT) {
            if (!down) return true;
            if (k == KeyEvent.KEYCODE_DPAD_DOWN) {
                if (event.getRepeatCount() != 0) return true;
                if (tabs) {
                    tabs = false;
                    describe();
                } else options();
            } else if (k == KeyEvent.KEYCODE_DPAD_UP) {
                tabs = true;
                describe();
            } else {
                int step = k == KeyEvent.KEYCODE_DPAD_RIGHT ? 1 : -1;
                if (tabs || current() == null) section(page + step);
                else move(step);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }
}
