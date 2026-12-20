package app.aura.home;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowLooper;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/**
 * Settings: a "Press OK again" doesn't outlive a trip through From your phone, what a rebuild
 * reads (the phone photos' index, whether a category row is empty) is kept yet follows each
 * change, and the Photos page keeps only forty small thumbnails.
 */
@RunWith(RobolectricTestRunner.class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = 30, application = AuraApp.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SettingsFixesTest {
    private Context c;
    private final List<ActivityController<?>> controllers = new ArrayList<>();

    private static void run(long ms) {
        for (long t = 0; t < ms; t += 100) ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS);
    }

    private static Object call(Object o, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = o.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(o, args);
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    private static void set(Object o, String name, Object v) throws Exception {
        Field f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, v);
    }

    /** Everything a Settings row says: its name and its value. */
    private static String row(Object settings, String tag) throws Exception {
        ViewGroup rows = field(settings, "rows");
        View r = rows.findViewWithTag(tag);
        assertNotNull(tag, r);
        return lines(r);
    }

    private static String lines(View v) {
        if (v instanceof TextView) return ((TextView) v).getText() + "\n";
        StringBuilder s = new StringBuilder();
        if (v instanceof ViewGroup) {
            for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) s.append(lines(((ViewGroup) v).getChildAt(i)));
        }
        return s.toString();
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xhdpi")
    public void widgetLayoutActionCanRestorePagingWithoutChangingVisibility() throws Exception {
        android.content.SharedPreferences p = Prefs.of(c);
        p.edit().putBoolean(Prefs.GRID_PAGES, true).commit();
        Prefs.hideWidget(c, "sky", true);
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettingsNow", new Class<?>[]{String.class}, "widgets");
        run(300);
        ViewGroup rows = field(s, "rows");
        assertTrue(rows.findViewWithTag("w:layout").performClick());
        assertFalse(p.contains(Prefs.SKY_AT));
        assertTrue(p.contains(HomeArrangement.POSITION[1]));
        // a new home shows Quick Hub and keeps Today hidden: only what's shown moves
        assertTrue(p.contains(HomeArrangement.POSITION[3]));
        assertFalse(p.contains(HomeArrangement.POSITION[2]));
        assertFalse(p.getBoolean(Prefs.GRID_PAGES, true));
        HomeArrangement.Undo undo = field(a, "layoutUndo");
        assertTrue(undo.valid(p));
        undo.restore();
        assertFalse(HomeArrangement.any(p));
        assertTrue(p.getBoolean(Prefs.GRID_PAGES, false));
        assertTrue(Prefs.hiddenWidgets(c).contains("sky"));
    }

    @Test
    public void focusedTileResizedBeforeLayoutStaysInsideItsGap() throws Exception {
        Card card = new Card(c, (canvas, w, h) -> {}, 0xff334455, 14);
        card.setGrowRoom(9);
        set(card, "risen", 1f);
        card.layout(0, 0, 640, 420);
        assertEquals(card.focusedScale(), card.getScaleX(), .0001f);
        assertEquals(card.getScaleX(), card.getScaleY(), .0001f);
        assertTrue((card.getScaleX() - 1f) * 320 < Ui.dpf(9));
    }

    @Test
    public void cachedStackArtChangesTheSnapshotAndCanBeDiscarded() {
        android.graphics.Bitmap art = android.graphics.Bitmap.createBitmap(40, 30, android.graphics.Bitmap.Config.ARGB_8888);
        art.eraseColor(0xff00ff00);
        LiveTile tile = new LiveTile(null, "Film", "Sample", "", 0xff559911, .25f, art);
        assertTrue(tile.sameAs(new LiveTile(null, "Film", "Sample", "", 0xff559911, .25f, art)));
        assertFalse(tile.sameAs(new LiveTile(null, "Film", "Sample", "", 0xff559911, .25f)));
        android.graphics.Bitmap dst = android.graphics.Bitmap.createBitmap(300, 200, android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(dst);
        tile.paint(canvas, 300, 200);
        int pixel = dst.getPixel(280, 10);
        assertTrue(android.graphics.Color.green(pixel) > 100);
        art.recycle();
        tile.paint(canvas, 300, 200);
        assertNotEquals(pixel, dst.getPixel(280, 10));
    }

    @Test
    public void clearingStackForProfileChangeDropsActionAndSpokenTitle() {
        SmartStack stack = new SmartStack(c, 26);
        SmartStack.Slide s = new SmartStack.Slide();
        s.kicker = "Watch";
        s.title = "Previous profile";
        s.sub = "Continue";
        stack.setSlides(java.util.Collections.singletonList(s));
        assertSame(s, stack.current());
        stack.setSlides(java.util.Collections.emptyList());
        assertNull(stack.current());
        assertNull(stack.getContentDescription());
        assertFalse(stack.coversOpaque());
        stack.setSlides(java.util.Collections.singletonList(s));
        assertTrue(stack.getContentDescription().toString().contains(s.title));
    }

    @Test
    public void stylePreviewFollowsFocusAndUpdatesWhenStyleChanges() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettingsNow", new Class<?>[]{String.class}, "home");
        run(300);
        ViewGroup rows = field(s, "rows");
        View layout = rows.findViewWithTag("layout");
        View tiles = rows.findViewWithTag("tiles");
        View preview = field(s, "stylePreview");
        TextView help = field(s, "help");
        layout.setFocusableInTouchMode(true);
        tiles.setFocusableInTouchMode(true);

        assertTrue(layout.requestFocus());
        assertTrue(tiles.requestFocus());
        assertTrue(layout.requestFocus());
        run(300);
        assertEquals(View.VISIBLE, preview.getVisibility());
        assertEquals(a.getString(R.string.settings_style_remote_hint), help.getText().toString());

        assertTrue(layout.performClick());
        assertTrue(Prefs.tvos(a));
        View newLayout = rows.findViewWithTag("layout");
        newLayout.setFocusableInTouchMode(true);
        assertTrue(newLayout.requestFocus());
        assertEquals(Boolean.TRUE, field(preview, "dock"));
        View newTiles = rows.findViewWithTag("tiles");
        newTiles.setFocusableInTouchMode(true);
        assertTrue(newTiles.requestFocus());
        assertEquals(View.GONE, preview.getVisibility());
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xhdpi")
    public void railEntersRemembersAndReturnsToTheSameOption() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettingsNow", new Class<?>[]{String.class}, (Object) null);
        run(300);
        SettingsRail rail = field(s, "categories");
        ViewGroup rows = field(s, "rows");
        View home = rail.findViewWithTag(SettingsRail.Group.HOME);
        View apps = rail.findViewWithTag(SettingsRail.Group.APPS);
        home.setFocusableInTouchMode(true);
        apps.setFocusableInTouchMode(true);
        assertTrue(home.requestFocus());
        assertNotNull(rows.findViewWithTag("layout"));
        assertNull(rows.findViewWithTag("remove"));
        assertTrue(s.panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
        assertTrue(apps.isFocused());
        assertNull(rows.findViewWithTag("layout"));
        View widgets = rows.findViewWithTag("widgets");
        View cats = rows.findViewWithTag("cats");
        widgets.setFocusableInTouchMode(true);
        cats.setFocusableInTouchMode(true);
        assertTrue(s.panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
        assertTrue(widgets.isFocused());
        assertTrue(s.panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)));
        assertTrue(cats.isFocused());
        assertTrue(s.back());
        assertTrue(apps.isFocused());
        assertTrue(apps.performClick());
        assertTrue(cats.isFocused());
        assertTrue(s.back());
        assertFalse(s.back());
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xhdpi")
    public void homeOptionsFitAndLongDetailTitlesWrapWithoutLosingFocus() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettingsNow", new Class<?>[]{String.class}, (Object) null);
        run(300);
        ViewGroup rows = field(s, "rows");
        View last = rows.findViewWithTag("names");
        assertEquals("App names is a usable option, not a faded hint", 1f, last.getAlpha(), 0f);
        assertFalse(((View) field(s, "scroll")).canScrollVertically(1));
        s.select(SettingsRail.Group.DISPLAY);
        View parallax = rows.findViewWithTag(Prefs.PARALLAX);
        boolean previous = Prefs.on(a, Prefs.PARALLAX);
        assertTrue(parallax.performClick());
        assertSame(parallax, rows.findViewWithTag(Prefs.PARALLAX));
        assertEquals(!previous, parallax.createAccessibilityNodeInfo().isChecked());
        assertTrue(rows.findViewWithTag("a11y").performClick());
        run(400);
        TextView title = field(s, "heading");
        assertEquals(View.VISIBLE, title.getVisibility());
        android.text.Layout text = title.getLayout();
        assertNotNull(text);
        assertTrue(text.getLineCount() <= 2);
        for (int i = 0; i < text.getLineCount(); i++) {
            assertEquals(0, text.getEllipsisCount(i));
            assertTrue(text.getLineWidth(i) <= title.getWidth() + 1);
        }
        assertTrue(s.back());
        assertEquals(SettingsRail.Group.DISPLAY, field(s, "group"));
        assertNotNull(rows.findViewWithTag("a11y"));
    }

    @Test
    @Config(qualifiers = "w960dp-h540dp-xhdpi")
    public void tilePreviewIsLocalUntilConfirmedAndNeverRunsAheadOnAHold() throws Exception {
        Prefs.of(c).edit().putString(Prefs.TILE_STYLE, "original").commit();
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettingsNow", new Class<?>[]{String.class}, "home");
        run(300);
        ViewGroup rows = field(s, "rows");
        View tiles = rows.findViewWithTag("tiles");
        tiles.setFocusableInTouchMode(true);
        assertTrue(tiles.requestFocus());
        KeyEvent right = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT);
        assertTrue(s.panel.dispatchKeyEvent(right));
        assertTrue(s.panel.dispatchKeyEvent(KeyEvent.changeTimeRepeat(right, right.getEventTime() + 120, 1)));
        assertTrue(row(s, "tiles").contains(a.getString(R.string.tile_apple_tv)));
        assertEquals("original", Prefs.tileStyle(a));
        assertTrue(s.back());
        assertTrue(tiles.isFocused());
        assertTrue(row(s, "tiles").contains(a.getString(R.string.tile_original)));
        assertTrue(s.panel.dispatchKeyEvent(right));
        View wallpaper = rows.findViewWithTag("wallpaper");
        wallpaper.setFocusableInTouchMode(true);
        assertTrue(wallpaper.requestFocus());
        assertTrue(tiles.requestFocus());
        assertTrue(row(s, "tiles").contains(a.getString(R.string.tile_original)));
        assertTrue(s.panel.dispatchKeyEvent(right));
        assertTrue(tiles.performClick());
        assertEquals("tvos", Prefs.tileStyle(a));
        assertTrue(tiles.isFocused());
        assertFalse("deep link returns to its caller", s.back());
    }

    @Test
    public void ownerReportsThePhysicalHomeResultAndCanClearIt() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        shadowOf(a.getApplication()).grantPermissions(android.Manifest.permission.WRITE_SECURE_SETTINGS);
        assertTrue(HomeRole.enableRedirect(a));
        HomeKeys.live = true;
        try {
            SettingsPanel s = field(a, "settings");
            call(a, "openSettingsNow", new Class<?>[]{String.class}, (Object) null);
            run(300);
            s.select(SettingsRail.Group.TV);
            ViewGroup list = field(s, "rows");
            assertTrue(list.findViewWithTag("role").performClick());
            assertTrue(list.findViewWithTag("role:refresh").performClick());
            assertFalse(HomeRole.confirmed(a, HomeRole.route(a)));
            assertTrue(list.findViewWithTag("role:yes").performClick());
            assertTrue(row(s, "role").contains(a.getString(R.string.home_confirmed)));
            assertTrue(list.findViewWithTag("role").performClick());
            assertTrue(list.findViewWithTag("role:no").performClick());
            assertFalse(HomeRole.confirmed(a, HomeRole.route(a)));
        } finally {
            HomeKeys.live = false;
        }
    }

    @Test
    public void closingSettingsClearsItsEditor() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettingsNow", new Class<?>[]{String.class}, (Object) null);
        call(s, "askCity", new Class<?>[]{});
        android.widget.EditText editor = field(s, "city");
        editor.setText("London");
        assertEquals(View.VISIBLE, editor.getVisibility());

        s.close();
        s.open();
        assertEquals(View.GONE, editor.getVisibility());
        assertEquals(0, editor.length());
    }

    @Test
    public void homeAppearanceCyclesFromTheSettingsRow() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettingsNow", new Class<?>[]{String.class}, "home");
        run(300);
        ViewGroup rows = field(s, "rows");

        assertTrue(row(s, Prefs.HOME_APPEARANCE).contains(a.getString(R.string.home_appearance_dark)));
        assertTrue(rows.findViewWithTag(Prefs.HOME_APPEARANCE).performClick());
        assertTrue(Prefs.lightHomeGlass(a));
        assertTrue(row(s, Prefs.HOME_APPEARANCE).contains(a.getString(R.string.home_appearance_light)));

        View appearance = rows.findViewWithTag(Prefs.HOME_APPEARANCE);
        appearance.setFocusableInTouchMode(true);
        assertTrue(appearance.requestFocus());
        assertTrue(s.panel.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)));
        assertFalse(Prefs.lightHomeGlass(a));
        assertTrue(row(s, Prefs.HOME_APPEARANCE).contains(a.getString(R.string.home_appearance_dark)));
    }

    @Before
    public void setUp() throws Exception {
        c = RuntimeEnvironment.getApplication();
        Profiles.forget();
        Prefs.device(c).edit().clear().putBoolean("welcomed", true).putString("set_light", "on").commit();
        Prefs.of(c).edit().clear().putString(Prefs.LAYOUT, "aura").commit();
        org.robolectric.shadows.ShadowChoreographer.setPaused(true);
        org.robolectric.shadows.ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
        Field w = HomeActivity.class.getDeclaredField("warm");
        w.setAccessible(true);
        w.setBoolean(null, true);
        // the apps a test fills in place are the process's cache too: each test starts with none
        HomeTestSupport.resetHomeCache();
    }

    @After
    public void tearDown() {
        for (ActivityController<?> ac : controllers) HomeTestSupport.destroyQuietly(ac);
        controllers.clear();
    }

    /** The photo index is read once and kept, and every change to it is seen at once. */
    @Test
    public void photoCountFollowsEveryChangeToTheIndex() throws Exception {
        JSONArray index = new JSONArray();
        for (int i = 0; i < 3; i++) index.put(new JSONObject().put("id", "p" + i).put("path", "/nowhere/" + i).put("place", "Photo " + i));
        Method write = Mine.class.getDeclaredMethod("write", Context.class, JSONArray.class);
        write.setAccessible(true);
        write.invoke(null, c, index);
        assertEquals(3, Mine.count(c));
        assertEquals(3, Mine.list(c).length());
        assertTrue(Mine.remove(c, "p1"));
        assertEquals(2, Mine.count(c));
        assertEquals("p2", Mine.list(c).getJSONObject(1).getString("id"));
        Mine.clear(c);
        assertEquals(0, Mine.count(c));
        // the file changed behind Mine's back (it carries a newer time): read again
        File f = new File(new File(c.getFilesDir(), "mine"), "index.json");
        long was = f.lastModified();
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write("[{\"id\":\"x\",\"place\":\"\"}]".getBytes(StandardCharsets.UTF_8));
        }
        assertTrue(f.setLastModified(was + 2000));
        assertEquals(1, Mine.count(c));
    }

    /** Remove Aura pressed once, then From your phone and Back: one more press only asks again. */
    @Test
    public void removeAuraArmedBeforeFromYourPhoneIsForgotten() throws Exception {
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        SettingsPanel s = field(a, "settings");
        call(a, "openSettings", new Class<?>[]{});
        run(800);
        s.select(SettingsRail.Group.AURA);
        // the sentence beside the list ends in an ellipsis rather than mid-word
        TextView help = field(s, "help");
        assertEquals(TextUtils.TruncateAt.END, help.getEllipsize());
        String again = a.getString(R.string.press_ok_again);
        call(s, "removeAura", new Class<?>[]{});
        boolean armed = field(s, "confirmRemove");
        assertTrue("one OK arms Remove Aura", armed);
        assertTrue(row(s, "remove").contains(again));

        call(s, "openDrop", new Class<?>[]{});
        run(500);
        assertEquals("drop", field(s, "page"));
        armed = field(s, "confirmRemove");
        assertFalse("From your phone forgets it", armed);
        // and Back from a page forgets anything still armed
        set(s, "confirmRemove", true);
        assertTrue((Boolean) call(s, "back", new Class<?>[]{}));
        run(500);
        assertEquals("", field(s, "page"));
        armed = field(s, "confirmRemove");
        assertFalse(armed);
        assertFalse(row(s, "remove").contains(again));

        call(s, "removeAura", new Class<?>[]{});
        armed = field(s, "confirmRemove");
        assertTrue("a single OK only asks again", armed);
        ac.pause().stop().destroy();
    }

    /** The Photos page's thumbnails are read at the size they're shown, and only the forty last shown are kept. */
    @Test
    public void photoThumbnailsAreReadAtTheirShownSizeAndFortyAtMostAreKept() throws Exception {
        File stored = Mine.thumb(c, "p1");
        assertTrue(stored.getParentFile().isDirectory() || stored.getParentFile().mkdirs());
        Bitmap big = Bitmap.createBitmap(320, 180, Bitmap.Config.ARGB_8888);
        big.eraseColor(0xFF336699);
        try (FileOutputStream out = new FileOutputStream(stored)) {
            assertTrue(big.compress(Bitmap.CompressFormat.JPEG, 82, out));
        }
        Bitmap small = Mine.smallThumb(c, "p1");
        assertNotNull(small);
        assertEquals(160, small.getWidth());
        assertEquals(90, small.getHeight());
        assertEquals(Bitmap.Config.RGB_565, small.getConfig());

        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        Object s = field(a, "settings");
        call(a, "openSettings", new Class<?>[]{});
        run(800);
        Map<String, Bitmap> thumbs = field(s, "thumbs");
        for (int i = 0; i < 50; i++) thumbs.put("t" + i, small);
        assertEquals(40, thumbs.size());
        assertFalse("the least recently shown go first", thumbs.containsKey("t0"));
        assertTrue(thumbs.containsKey("t49"));
        ac.pause().stop().destroy();
    }

    /** Whether a category row is empty is worked out once a visit, and again once something changed it. */
    @Test
    public void emptyCategoryRowFollowsHiddenApps() throws Exception {
        String pkg = "com.example.fixes.video";
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = pkg;
        ai.name = "Video";
        ai.nonLocalizedLabel = "Video";
        ai.category = ApplicationInfo.CATEGORY_VIDEO;
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        pi.applicationInfo = ai;
        shadowOf(c.getPackageManager()).installPackage(pi);
        ActivityController<HomeActivity> ac = Robolectric.buildActivity(HomeActivity.class).setup();
        controllers.add(ac);
        HomeActivity a = ac.get();
        run(1500);
        HomeTestSupport.awaitAppsRead(a);
        AppRepo.App app = new AppRepo.App();
        app.pkg = pkg;
        app.label = "Video";
        app.icon = new ColorDrawable(0xFF335577);
        app.color = 0xFF335577;
        List<AppRepo.App> apps = field(a, "apps");
        apps.clear();
        apps.add(app);
        call(a, "populate", new Class<?>[]{});
        run(500);

        Object s = field(a, "settings");
        call(a, "openSettings", new Class<?>[]{String.class}, "cats");
        run(800);
        String empty = a.getString(R.string.empty_not_shown);
        assertFalse(row(s, "cat:video").contains(empty));
        Map<String, Boolean> known = field(s, "catsEmpty");
        assertEquals(Boolean.FALSE, known.get("video"));

        // its only app hidden while Settings is open, then Settings told something changed
        Prefs.hide(c, pkg, true);
        call(s, "refresh", new Class<?>[]{});
        assertTrue(row(s, "cat:video").contains(empty));

        // shown again, and the page visited afresh
        Prefs.hide(c, pkg, false);
        call(s, "go", new Class<?>[]{String.class}, "home");
        call(s, "go", new Class<?>[]{String.class}, "cats");
        assertFalse(row(s, "cat:video").contains(empty));
        ac.pause().stop().destroy();
    }
}
