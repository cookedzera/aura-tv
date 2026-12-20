package app.aura.home;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.wifi.ScanResult;
import android.net.wifi.SupplicantState;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiEnterpriseConfig;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Wi-Fi without leaving Control Center: the radio on or off, the network you're on (OK to
 * disconnect), saved networks first, then everything nearby by signal; new secured networks ask
 * for a password with the TV keyboard. Listens for Wi-Fi changes only while it's open.
 */
final class WifiSheet extends GlassFrame {
    interface Host {
        void hud(int icon, String text);

        void openSettings(Intent intent);

        default void requestNetwork(String ssid, String pass, Intent fallback) {
            openSettings(fallback);
        }

        default void requestPermission(String permission, int code) { }

        default void back() { }
    }

    private static final long JOIN_MS = 20_000L;
    private static final int BLUE = 0xFF2F7BFF, GREEN = 0xFF30D158;

    private final Context act;
    private final Host host;
    private final WifiManager wifi;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView status, showPassText;
    private SidePane.Switch toggle;
    private Pad showPassBtn, joinBtn;
    private LinearLayout list, join;
    private ScrollView scroll;
    private EditText password, username;
    private TextView joinLabel, joinNote;
    private final GlassFrame.Hold hold;
    private final GlassFrame.Way way;
    /** Fading out: still on screen for a moment, but no longer open, and nothing in it takes the focus. */
    private boolean closing;
    private final Runnable gone = () -> {
        closing = false;
        setVisibility(View.GONE);
    };
    private String joinSsid;
    private String pendingJoinSsid;
    private int pendingJoinId = -1;
    private boolean pendingJoinAdded;
    private boolean pendingJoinSecure;
    private boolean pendingJoinEnterprise;
    private String pendingJoinUser;
    private String pendingDisconnectSsid;
    private boolean passwordVisible;
    /** The prompt is for a WPA2/WPA3-Enterprise network (campus, office): a username as well as a password. */
    private boolean joinEnterprise;
    /** Only the network's name is known, not whether it's locked: an empty password joins it as an open one. */
    private boolean joinUnknown;
    /** Until when the sheet says it's joining, in elapsed time: Android doesn't always tell of a join that came to nothing. */
    private long joiningUntil;
    /** Each opening and closing of the sheet: work begun in one has nothing to say to the next. */
    private volatile int visit;
    /** Whether the networks nearby were hidden (location off) at the last look. */
    private boolean wasBlind;
    private boolean scanning;
    private boolean listening;

    /** The networks heard so far, kept while the sheet is shut too: it opens with a full list. */
    private final WifiNets heard = new WifiNets();
    /** The saved networks by name, from the Wi-Fi report, for when Android won't list them. */
    private volatile Map<String, Integer> reportSaved = new HashMap<>();
    /** Looks still to come by themselves since the sheet opened. */
    private int looksLeft;
    private boolean reading;
    private java.util.concurrent.ExecutorService worker;
    private java.util.concurrent.Future<?> reportTask;

    private synchronized java.util.concurrent.ExecutorService worker() {
        if (worker == null || worker.isShutdown()) {
            worker = Compat.background("wifi-sheet", android.os.Process.THREAD_PRIORITY_BACKGROUND);
        }
        return worker;
    }

    /** Not interrupted: it may be in the middle of a command. It sees the new {@link #visit} and stops. */
    private void cancelReportTask() {
        synchronized (this) {
            if (reportTask != null) {
                reportTask.cancel(false);
                reportTask = null;
            }
        }
        synchronized (nap) {
            nap.notifyAll();
        }
    }

    private final Object nap = new Object();

    synchronized void release() {
        cancelReportTask();
        if (worker != null) {
            worker.shutdownNow();
            worker = null;
        }
    }
    /** Android turned down a scan that was asked for by hand: it allows four in two minutes. */
    private boolean justScanned;
    private final Runnable clearJustScanned = () -> {
        justScanned = false;
        if (isOpen()) rebuild();
    };

    private final Runnable scanTimeout = () -> {
        if (!scanning) return;
        scanning = false;
        looksLeft = 0;
        if (isOpen()) rebuild();
    };
    private final Runnable clearDisconnectConfirm = () -> pendingDisconnectSsid = null;

    /**
     * Three looks when the sheet opens, a few seconds apart, as one scan misses networks; then the
     * system's own periodic results are enough. A scan takes the radio off its channel for a moment,
     * which some TVs (and the hotspots they hang off) don't take kindly to, so it never goes on for
     * longer, and with something playing there's only the one.
     */
    private final Runnable scan;
    /** The list is drawn again a moment after the last word from Android: connecting brings five or ten in a row. */
    private final Runnable settle = this::rebuild;
    /**
     * The saved networks, read again only when the sheet opens, a network is joined, Wi-Fi turns
     * on, or Aura itself adds or removes one: asking on every scan and handshake is a binder call
     * on the main thread each time.
     */
    private List<WifiConfiguration> savedCache;
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            String action = i != null ? i.getAction() : null;
            // a joined network or Wi-Fi coming on can change the saved list; scans and handshakes can't
            if (WifiManager.NETWORK_STATE_CHANGED_ACTION.equals(action) || WifiManager.WIFI_STATE_CHANGED_ACTION.equals(action)) {
                savedCache = null;
            }
            if (WifiManager.WIFI_STATE_CHANGED_ACTION.equals(action) && !isInitialStickyBroadcast()) {
                int now = i.getIntExtra(WifiManager.EXTRA_WIFI_STATE, WifiManager.WIFI_STATE_UNKNOWN);
                if (now == WifiManager.WIFI_STATE_ENABLED && !scanning) startLooks();
                else if (now == WifiManager.WIFI_STATE_DISABLED) stopLooks();
            } else if (LocationManager.MODE_CHANGED_ACTION.equals(action) || LocationManager.PROVIDERS_CHANGED_ACTION.equals(action)) {
                // back from the settings with location on: the networks can be heard now
                if (wasBlind && !blind()) startScanNow();
            }
            if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(action)) {
                looked();
            } else if (WifiManager.SUPPLICANT_STATE_CHANGED_ACTION.equals(action)) {
                int err = i.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, 0);
                if (err == WifiManager.ERROR_AUTHENTICATING && pendingJoinSsid != null && pendingJoinSecure) {
                    String failedSsid = pendingJoinSsid;
                    int failedId = pendingJoinId;
                    boolean added = pendingJoinAdded;
                    boolean wasEnterprise = pendingJoinEnterprise;
                    String wasUser = pendingJoinUser;
                    joiningUntil = 0;
                    pendingJoinSsid = null;
                    pendingJoinId = -1;
                    pendingJoinAdded = false;
                    pendingJoinSecure = false;
                    pendingJoinEnterprise = false;
                    pendingJoinUser = null;
                    if (added && failedId >= 0 && wifi != null) {
                        savedCache = null;
                        try {
                            wifi.removeNetwork(failedId);
                        } catch (RuntimeException ignored) {
                        }
                    }
                    host.hud(R.drawable.ic_info, act.getString(R.string.wifi_wrong_password, failedSsid));
                    openPasswordPrompt(failedSsid, wasEnterprise, wasEnterprise ? wasUser : null);
                    return;
                }
            }
            handler.removeCallbacks(settle);
            handler.postDelayed(settle, 150);
        }
    };

    WifiSheet(Context a, Backdrop b, Host h) {
        super(a, b, SidePane.RADIUS, SidePane.DARK);
        act = a;
        host = h;
        wifi = Compat.svc(a.getApplicationContext(), WifiManager.class);
        scan = this::triggerScan;
        setClipContent(false);

        setVisibility(View.GONE);
        setContentDescription(act.getString(R.string.wi_fi));
        hold = new GlassFrame.Hold(this, () -> (list.getChildCount() > 0 ? list.getChildAt(0) : toggle).requestFocus());
        way = new GlassFrame.Way(this, SidePane.slideAt(this));
    }

    // The board can read the connection without inflating a keyboard, editor and scan list.
    private void ensureContent() {
        if (password != null) return;
        Context a = act;
        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(18), Ui.dp(16), Ui.dp(18), Ui.dp(12));
        col.setClipToPadding(false);
        col.setClickable(true);
        col.setFocusable(false);

        status = SidePane.status(a);
        toggle = new SidePane.Switch(a);
        toggle.onClick = this::flip;
        SidePane.addHead(col, SidePane.head(a, act.getString(R.string.wi_fi), status, toggle, SidePane.Switch.W, SidePane.Switch.H, host::back));

        // asked only when joining a new secured network
        join = new LinearLayout(a);
        join.setOrientation(LinearLayout.VERTICAL);
        join.setClipChildren(false);
        join.setVisibility(View.GONE);
        LinearLayout joinRow = new LinearLayout(a);
        joinRow.setGravity(Gravity.BOTTOM);
        joinRow.setClipChildren(false);
        LinearLayout jcol = new LinearLayout(a);
        jcol.setOrientation(LinearLayout.VERTICAL);
        joinLabel = Ui.text(a, 12, Ui.medium, 0xCCFFFFFF);
        joinLabel.setSingleLine(true);
        joinLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        jcol.addView(joinLabel);
        username = new EditText(a);
        username.setId(View.generateViewId());
        username.setSingleLine(true);
        username.setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 26) username.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        username.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        username.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        username.setTextColor(0xFFFFFFFF);
        username.setHintTextColor(0x66FFFFFF);
        username.setHint(act.getString(R.string.wifi_username));
        username.setTextSize(13);
        username.setTypeface(Ui.medium);
        username.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
        final GradientDrawable userField = new GradientDrawable();
        userField.setColor(0x1FFFFFFF);
        userField.setCornerRadius(Ui.dpf(12));
        userField.setStroke(Math.max(1, Ui.hair()), 0x40FFFFFF);
        username.setBackground(userField);
        username.setOnFocusChangeListener((v, has) -> {
            userField.setStroke(has ? Math.max(2, Ui.dp(1.5f)) : Math.max(1, Ui.hair()), has ? 0xE6FFFFFF : 0x40FFFFFF);
            userField.setColor(has ? 0x2BFFFFFF : 0x1FFFFFFF);
        });
        username.setOnEditorActionListener((v, actionId, e) -> {
            if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
            View next = focusSearch(v, View.FOCUS_DOWN);
            if (next != null) next.requestFocus();
            return true;
        });
        username.setVisibility(View.GONE);
        LinearLayout.LayoutParams ul = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(34));
        ul.topMargin = Ui.dp(4);
        jcol.addView(username, ul);
        password = new EditText(a);
        password.setId(View.generateViewId());
        password.setSingleLine(true);
        password.setSaveEnabled(false);
        if (android.os.Build.VERSION.SDK_INT >= 26) password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setImeOptions(EditorInfo.IME_ACTION_GO);
        password.setTextColor(0xFFFFFFFF);
        password.setHintTextColor(0x66FFFFFF);
        password.setHint(act.getString(R.string.password));
        password.setTextSize(13);
        password.setTypeface(Ui.medium);
        password.setPadding(Ui.dp(12), Ui.dp(6), Ui.dp(12), Ui.dp(6));
        final GradientDrawable field = new GradientDrawable();
        field.setColor(0x1FFFFFFF);
        field.setCornerRadius(Ui.dpf(12));
        field.setStroke(Math.max(1, Ui.hair()), 0x40FFFFFF);
        password.setBackground(field);
        password.setOnFocusChangeListener((v, has) -> {
            field.setStroke(has ? Math.max(2, Ui.dp(1.5f)) : Math.max(1, Ui.hair()), has ? 0xE6FFFFFF : 0x40FFFFFF);
            field.setColor(has ? 0x2BFFFFFF : 0x1FFFFFFF);
        });
        password.setOnEditorActionListener((v, actionId, e) -> {
            if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
            joinWithPassword();
            return true;
        });
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(34));
        pl.topMargin = Ui.dp(4);
        jcol.addView(password, pl);
        joinRow.addView(jcol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        showPassBtn = new Pad(a, null, 15, 0f);
        showPassBtn.setId(View.generateViewId());
        showPassBtn.plainColor = 0x24FFFFFF;
        showPassBtn.edgeLight = false;
        showPassBtn.focusScale = 1.06f;
        showPassText = showPassBtn.tint(Ui.text(a, 10.5f, Ui.bold, 0xFFFFFFFF), 0.9f);
        showPassText.setText(act.getString(R.string.wifi_show_password));
        showPassText.setGravity(Gravity.CENTER);
        showPassText.setPadding(Ui.dp(6), 0, Ui.dp(6), 0);
        Ui.shrinkToWidth(showPassText, 8.5f);
        showPassBtn.addView(showPassText, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showPassBtn.onClick = this::togglePasswordVisibility;
        LinearLayout.LayoutParams spl = new LinearLayout.LayoutParams(Ui.dp(50), Ui.dp(34));
        spl.leftMargin = Ui.dp(8);
        spl.topMargin = 0;
        joinRow.addView(showPassBtn, spl);
        joinBtn = new Pad(a, null, 15, 0f);
        joinBtn.setId(View.generateViewId());
        joinBtn.plainColor = BLUE;
        joinBtn.edgeLight = false;
        TextView gt = joinBtn.tint(Ui.text(a, 11, Ui.bold, 0xFFFFFFFF), 1f);
        gt.setText(act.getString(R.string.join));
        gt.setGravity(Gravity.CENTER);
        Ui.shrinkToWidth(gt, 9f);
        joinBtn.addView(gt, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        joinBtn.onClick = this::joinWithPassword;
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(Ui.dp(54), Ui.dp(34));
        gl.leftMargin = Ui.dp(8);
        gl.topMargin = 0;
        joinRow.addView(joinBtn, gl);
        join.addView(joinRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        joinNote = Ui.text(a, 10f, Ui.regular, 0xB3FFD28A);
        joinNote.setText(act.getString(R.string.wifi_enterprise_no_cert));
        joinNote.setVisibility(View.GONE);
        LinearLayout.LayoutParams jnl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        jnl.topMargin = Ui.dp(6);
        join.addView(joinNote, jnl);
        password.setNextFocusRightId(showPassBtn.getId());
        password.setNextFocusUpId(toggle.getId());
        showPassBtn.setNextFocusLeftId(password.getId());
        showPassBtn.setNextFocusRightId(joinBtn.getId());
        showPassBtn.setNextFocusUpId(toggle.getId());
        joinBtn.setNextFocusLeftId(showPassBtn.getId());
        joinBtn.setNextFocusRightId(joinBtn.getId());
        joinBtn.setNextFocusUpId(toggle.getId());
        LinearLayout.LayoutParams jl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        jl.topMargin = Ui.dp(12);
        col.addView(join, jl);

        scroll = new SidePane.Scroller(a);
        // room on every side for a focused row to grow into, so its rounded ends are never sliced off
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        list = new SidePane.Group(a);
        scroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sl.topMargin = Ui.dp(2);
        // the padding above is pulled back out, so the rows stay aligned with the header
        sl.leftMargin = sl.rightMargin = -Ui.dp(10);
        col.setClipToPadding(false);
        col.addView(scroll, sl);
        addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isOpen() {
        return getVisibility() == View.VISIBLE && !closing;
    }

    /** False on a box with no Wi-Fi at all (wired only): Android has no Wi-Fi service to ask. */
    boolean present() {
        return wifi != null;
    }

    void open() {
        ensureContent();
        visit++;
        cancelReportTask();
        reading = looking = false;
        joiningUntil = 0;
        // look the name up afresh each time: the TV may have moved networks while the sheet was shut
        knownName = knownLink = null;
        pendingJoinSsid = null;
        pendingJoinId = -1;
        pendingJoinAdded = false;
        pendingJoinSecure = false;
        pendingJoinEnterprise = false;
        pendingJoinUser = null;
        pendingDisconnectSsid = null;
        savedCache = null;
        closing = false;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(View.VISIBLE);
        clearJoinPrompt();
        // asking at runtime arrived in Android 6; before it the manifest's grant is enough
        if (android.os.Build.VERSION.SDK_INT >= 23 && !Compat.granted(act, Manifest.permission.ACCESS_FINE_LOCATION)) {
            host.requestPermission(Manifest.permission.ACCESS_FINE_LOCATION, 7);
        }
        if (!listening) {
            IntentFilter f = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
            f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION);
            f.addAction(LocationManager.MODE_CHANGED_ACTION);
            f.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
            try {
                act.registerReceiver(changes, f);
                listening = true;
            } catch (RuntimeException ignored) {
            }
        }
        handler.removeCallbacks(clearDisconnectConfirm);
        handler.removeCallbacks(clearJustScanned);
        justScanned = false;
        wasBlind = blind();
        startLooks();
        list.removeAllViews();
        kinds.clear();
        rebuild();
        way.in(Ui.LOW_SHEET_IN, null);
        hold.start();
        announceForAccessibility(getContentDescription());
    }

    /** Location was just allowed: the scan that came back empty without it is run again now. */
    void granted() {
        if (!isOpen()) return;
        startScanNow();
    }

    void close() {
        if (password == null) return;
        clearJoinPrompt();
        // a cancelled run never reports back, so it is forgotten here, or no test could start again
        if (speed != null) {
            speed.cancel();
            speed = null;
            speedText = "";
        }
        visit++;
        cancelReportTask();
        reading = looking = false;
        stopLooks();
        justScanned = false;
        handler.removeCallbacks(clearJustScanned);
        pendingJoinSsid = null;
        pendingJoinId = -1;
        pendingJoinAdded = false;
        pendingJoinSecure = false;
        pendingJoinEnterprise = false;
        pendingJoinUser = null;
        pendingDisconnectSsid = null;
        handler.removeCallbacks(settle);
        handler.removeCallbacks(clearDisconnectConfirm);
        if (listening) {
            listening = false;
            try {
                act.unregisterReceiver(changes);
            } catch (RuntimeException ignored) {
            }
        }
        hideKeyboard();
        if (getVisibility() != View.VISIBLE) return;
        hold.stop();
        closing = true;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        way.out(gone);
    }

    @Override
    protected void onDetachedFromWindow() {
        hold.stop();
        way.jump(0f);
        if (password != null) password.setText("");
        if (username != null) username.setText("");
        joinSsid = null;
        joinEnterprise = false;
        pendingJoinEnterprise = false;
        pendingJoinUser = null;
        if (speed != null) {
            speed.cancel();
            speed = null;
        }
        handler.removeCallbacksAndMessages(null);
        cancelReportTask();
        if (listening) {
            listening = false;
            try {
                act.unregisterReceiver(changes);
            } catch (RuntimeException ignored) {
            }
        }
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        return hold.down(code) || super.onKeyDown(code, e);
    }

    @Override
    public boolean onKeyUp(int code, KeyEvent e) {
        return hold.up(code) || super.onKeyUp(code, e);
    }

    @Override
    protected void onFocusChanged(boolean gained, int direction, Rect previous) {
        super.onFocusChanged(gained, direction, previous);
        if (!gained) hold.stop();
    }

    /** Back first leaves the password field, then the sheet. */
    boolean back() {
        if (join == null) return false;
        if (join.getVisibility() == View.VISIBLE) {
            String restoreSsid = joinSsid;
            pendingJoinEnterprise = false;
            pendingJoinUser = null;
            clearJoinPrompt();
            hideKeyboard();
            rebuild();
            if (restoreSsid != null) {
                for (int i = 0; i < list.getChildCount(); i++) {
                    View child = list.getChildAt(i);
                    if (restoreSsid.equals(child.getTag())) {
                        child.requestFocus();
                        break;
                    }
                }
            }
            return true;
        }
        return false;
    }

    /** Safe non-blocking SSID for Control Center's Wi-Fi caption. */
    String connectedSsid() {
        return connectedSsid(null);
    }

    /** Optional link details from the same read as the SSID. No scan, IP or throughput estimate. */
    String connectedSsid(StringBuilder link) {
        if (wifi == null) return null;
        try {
            if (!wifi.isWifiEnabled()) return null;
            WifiInfo info = wifi.getConnectionInfo();
            if (link != null && info != null) {
                String band = bandOf(info.getFrequency());
                if (band != null) link.append(band);
                int speed = info.getLinkSpeed();
                if (speed > 0) {
                    if (link.length() > 0) link.append("  ·  ");
                    link.append(act.getString(R.string.mbps_link, String.valueOf(speed)));
                }
            }
            String cur = info != null ? unquote(info.getSSID()) : null;
            if (validSsid(cur)) return cur;
            if (WifiApproval.required(act)) return null;
            ConnectivityManager cm = Compat.svc(act, ConnectivityManager.class);
            String leg = legacyName(cm);
            if (validSsid(leg)) return leg;
            String kn = knownName;
            if (validSsid(kn)) return kn;
        } catch (RuntimeException ignored) {
        }
        return null;
    }

    private boolean wifiEnabled() {
        if (wifi == null) return false;
        try {
            return wifi.isWifiEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private void triggerScan() {
        if (!wifiEnabled()) {
            stopLooks();
            return;
        }
        if (wasBlind = blind()) {
            // reading over the debugging link takes longer than a scan Android hands over itself
            handler.removeCallbacks(scanTimeout);
            handler.postDelayed(scanTimeout, 14_000L);
            readReport();
            return;
        }
        boolean taken = false;
        try {
            taken = wifi.startScan();
        } catch (RuntimeException ignored) {
        }
        if (!taken) refused();
    }

    /** The looks the sheet takes by itself, on opening and when Wi-Fi comes on. */
    private void startLooks() {
        stopLooks();
        if (!wifiEnabled()) return;
        scanning = true;
        looksLeft = playing() ? 0 : 2;
        handler.postDelayed(scanTimeout, 8_000L);
        handler.post(scan);
    }

    /** No more looks: the sheet closed, Wi-Fi went off, or a network is being joined, which a scan would disturb. */
    private void stopLooks() {
        scanning = byHand = false;
        looksLeft = 0;
        handler.removeCallbacks(scan);
        handler.removeCallbacks(scanTimeout);
    }

    /** A look is over: what it brought is drawn, and the next one waits a little. */
    private void looked() {
        handler.removeCallbacks(scanTimeout);
        // the system's own scans land here too, and bring nothing on
        if (!scanning) return;
        byHand = false;
        if (looksLeft > 0 && isOpen() && pendingJoinSsid == null) {
            looksLeft--;
            handler.removeCallbacks(scan);
            handler.postDelayed(scan, 3_500L);
            handler.postDelayed(scanTimeout, 11_500L);
        } else {
            looksLeft = 0;
            scanning = false;
        }
    }

    /** Android said no to a scan: nothing is coming, so nothing is waited for. */
    private void refused() {
        handler.removeCallbacks(scanTimeout);
        scanning = false;
        looksLeft = 0;
        if (byHand) {
            justScanned = true;
            handler.removeCallbacks(clearJustScanned);
            handler.postDelayed(clearJustScanned, 4_000L);
        }
        byHand = false;
        if (isOpen()) rebuild();
    }

    private boolean playing() {
        MediaWatch.Playing p = MediaWatch.now(act);
        return p != null && p.playing;
    }

    /** "Scan again" was pressed, rather than the sheet looking by itself. */
    private boolean byHand;

    private void scanByHand() {
        if (!wifiEnabled()) return;
        byHand = true;
        startScanNow();
    }

    private void startScanNow() {
        if (!wifiEnabled()) return;
        scanning = true;
        justScanned = false;
        handler.removeCallbacks(scan);
        handler.removeCallbacks(scanTimeout);
        handler.postDelayed(scanTimeout, 8_000L);
        if (isOpen()) rebuild();
        triggerScan();
    }

    /** Android keeps the networks nearby from apps while location is off, or not allowed to Aura. */
    private boolean blind() {
        if (android.os.Build.VERSION.SDK_INT < 23) return false;
        if (!Compat.granted(act, Manifest.permission.ACCESS_FINE_LOCATION)) return true;
        return Settings.Secure.getInt(act.getContentResolver(), Settings.Secure.LOCATION_MODE, 1) == 0;
    }

    /**
     * Without location, the networks come from the system's own reports: their names from the Wi-Fi
     * report, and with Aura's debugging link on, their signal and lock too, and a fresh scan.
     */
    private void readReport() {
        if (reading) return;
        boolean report = Reports.allowed(act), link = Adb.on(act);
        if (!report && !link) {
            refused();
            return;
        }
        reading = true;
        final int mine = visit;
        cancelReportTask();
        // two rounds: what the TV knows already, at once, then what a fresh scan adds
        reportTask = worker().submit(() -> {
            try {
                if (mine != visit) return;
                tell(report, link);
                if (mine == visit && link && android.os.Build.VERSION.SDK_INT >= 30 && Adb.run(act, "cmd wifi start-scan") != null) {
                    // a scan takes one second on some TVs and over five on others
                    long asked = android.os.SystemClock.elapsedRealtime(), past = 0;
                    while (past < 9_000L && mine == visit) {
                        try {
                            synchronized (nap) {
                                if (mine == visit) nap.wait(1_500L);
                            }
                        } catch (InterruptedException e) {
                            break;
                        }
                        if (mine != visit) break;
                        float age = tell(false, true);
                        past = android.os.SystemClock.elapsedRealtime() - asked;
                        if (age * 1000f < past) break;
                    }
                }
            } finally {
                handler.post(() -> {
                    // the sheet was closed meanwhile: the next visit does its own reading
                    if (mine != visit) return;
                    reading = false;
                    // the report alone is read in a blink: a press still gets its answer
                    if (byHand && !link) {
                        refused();
                        return;
                    }
                    byHand = false;
                    looked();
                    if (isOpen()) rebuild();
                });
            }
        });
    }

    /** Reads the reports and hands over what they say; returns how fresh that is, in seconds. Off the main thread. */
    private float tell(boolean report, boolean link) {
        WifiNets.Report r = new WifiNets.Report();
        if (report) {
            Reports.read("wifi", new String[0], line -> {
                r.take(line);
                return true;
            });
        }
        List<String> out = link ? Adb.run(act, "dumpsys wifiscanner") : null;
        if (out != null && !out.isEmpty() && out.get(0) != null) for (String line : out.get(0).split("\n")) r.take(line);
        handler.post(() -> {
            if (!r.saved.isEmpty()) reportSaved = r.saved;
            if (!wifiEnabled()) return;
            heard.hear(r, android.os.SystemClock.elapsedRealtime());
            if (isOpen()) rebuild();
        });
        return r.youngest;
    }

    // ---- the list ----------------------------------------------------------------------------

    private static boolean validSsid(String s) {
        return s != null && !s.isEmpty() && !"<unknown ssid>".equals(s);
    }

    private static String bandOf(int mhz) {
        if (mhz <= 0) return null;
        return mhz >= 5900 ? "6 GHz" : mhz >= 4900 ? "5 GHz" : "2.4 GHz";
    }

    private static String formatIp(int ip) {
        if (ip == 0) return null;
        return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "." + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
    }

    private static String unquote(String s) {
        return s != null && s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    @SuppressWarnings("deprecation")
    private void rebuild() {
        boolean on = wifiEnabled();
        toggle.set(on);

        WifiInfo info = null;
        if (wifi != null) {
            try {
                info = wifi.getConnectionInfo();
            } catch (RuntimeException ignored) {
            }
        }
        List<WifiConfiguration> saved = null;
        if (on && wifi != null && !WifiApproval.required(act)) {
            if (savedCache == null) {
                try {
                    savedCache = wifi.getConfiguredNetworks();
                } catch (RuntimeException ignored) {
                    // asked again next time
                }
            }
            saved = savedCache;
        }

        String current = null;
        SupplicantState state = null;
        if (info != null) {
            try {
                current = unquote(info.getSSID());
                state = info.getSupplicantState();
            } catch (RuntimeException ignored) {
            }
        }
        ConnectivityManager cm = Compat.svc(act, ConnectivityManager.class);
        // without location access WifiInfo hides the network's name; the older NetworkInfo still
        // carries it on many Android TV builds, so try that before giving up on the name
        if (!WifiApproval.required(act)) {
            if (!validSsid(current)) current = legacyName(cm);
            if (!validSsid(current)) current = slowName(info, saved);
        }
        boolean named = validSsid(current);
        boolean onWifi = Compat.onWifi(cm, false);
        int infoNetId = -1;
        if (info != null) {
            try {
                infoNetId = info.getNetworkId();
            } catch (RuntimeException ignored) {
            }
        }
        boolean connected = on && (onWifi || (infoNetId != -1 && state == SupplicantState.COMPLETED));
        if (connected && pendingJoinSsid != null && pendingJoinSsid.equals(current)) {
            pendingJoinSsid = null;
            pendingJoinEnterprise = false;
            pendingJoinUser = null;
            pendingJoinId = -1;
            pendingJoinAdded = false;
        }

        String headerDetail = null;
        if (connected) {
            String band = null;
            int speedMbps = -1;
            String ip = null;
            if (info != null) {
                try {
                    band = bandOf(info.getFrequency());
                    speedMbps = info.getLinkSpeed();
                    ip = formatIp(info.getIpAddress());
                } catch (RuntimeException ignored) {
                }
            }
            if (ip == null) {
                String fallbackIp = Drop.address(act);
                if (fallbackIp != null && !fallbackIp.isEmpty()) ip = fallbackIp;
            }
            StringBuilder sb = new StringBuilder();
            if (band != null) sb.append(band);
            if (speedMbps > 0) {
                if (sb.length() > 0) sb.append("  ·  ");
                sb.append(act.getString(R.string.mbps_link, String.valueOf(speedMbps)));
            }
            if (sb.length() == 0 && knownLink != null) sb.append(knownLink);
            if (ip != null) {
                if (sb.length() > 0) sb.append("  ·  ");
                sb.append(ip);
            }
            if (sb.length() > 0) headerDetail = sb.toString();
        }

        if (!on) status.setText(act.getString(R.string.off));
        // the name is on the network's own row below; the header carries the band, link speed and IP
        else if (connected) status.setText(headerDetail != null ? headerDetail
                : named ? act.getString(R.string.connected_to, current) : act.getString(R.string.connected));
        else if (state == SupplicantState.ASSOCIATING || state == SupplicantState.AUTHENTICATING
                || state == SupplicantState.FOUR_WAY_HANDSHAKE || state == SupplicantState.GROUP_HANDSHAKE) status.setText(act.getString(R.string.connecting));
        else if (pendingJoinSsid != null && android.os.SystemClock.elapsedRealtime() < joiningUntil) {
            status.setText(act.getString(R.string.connecting_to_ellipsis, pendingJoinSsid));
        } else if (scanning) status.setText(act.getString(R.string.wifi_scanning));
        else status.setText(act.getString(R.string.not_connected_2));

        Map<String, WifiNets.Net> nets = new HashMap<>();
        if (!on) heard.clear();
        if (on && wifi != null) {
            try {
                List<ScanResult> found = wifi.getScanResults();
                // some firmware answers null rather than an empty list while scanning is off
                if (found != null) heard.hear(found, android.os.SystemClock.elapsedRealtime());
            } catch (RuntimeException ignored) {
                // no location permission yet: the reports may tell
            }
            nets = heard.inReach();
            for (WifiNets.Net n : nets.values()) {
                Integer id = reportSaved.get(n.ssid);
                if (id != null && (saved == null || saved.isEmpty())) n.configId = id;
            }
            if (saved != null) {
                for (WifiConfiguration c : saved) {
                    if (c == null) continue;
                    WifiNets.Net n = nets.get(unquote(c.SSID));
                    if (n != null) n.configId = c.networkId;
                }
            }
            if (connected && named) {
                WifiNets.Net n = nets.get(current);
                if (n == null) {
                    n = new WifiNets.Net();
                    n.ssid = current;
                    int rssi = -55;
                    int freq = 0;
                    if (info != null) {
                        try {
                            rssi = info.getRssi();
                            freq = info.getFrequency();
                        } catch (RuntimeException ignored) {
                        }
                    }
                    n.rssi = rssi;
                    n.level = WifiNets.levelOf(rssi);
                    n.freq = freq;
                    n.configId = infoNetId;
                    nets.put(current, n);
                } else if (n.configId < 0 && infoNetId >= 0) {
                    n.configId = infoNetId;
                }
                n.connected = true;
            }
        }
        List<WifiNets.Net> sorted = WifiNets.sorted(nets);

        View focused = list.findFocus();
        String keep = focused != null && focused.getParent() == list ? (String) focused.getTag() : null;
        List<Slot> want = new ArrayList<>();
        for (int i = 0; i < sorted.size(); i++) {
            WifiNets.Net n = sorted.get(i);
            // the network the TV is on stands apart from the ones it could join
            want.add(new Slot("net " + n.connected + n.configId + n.nameOnly + n.level + bandOf(n.freq) + n.caps + n.ssid,
                    i == 1 && sorted.get(0).connected, () -> row(n)));
        }
        if (on && sorted.isEmpty()) {
            if (connected) {
                final String curLabel = named ? current : act.getString(R.string.disconnect);
                final String targetName = named ? current : act.getString(R.string.wi_fi);
                want.add(new Slot("here " + curLabel, false, () -> action(curLabel, act.getString(R.string.connected), true, () -> disconnectConfirm(targetName))));
            } else {
                want.add(new Slot("reconnect", false, () -> action(act.getString(R.string.reconnect), "", false, () -> {
                    if (WifiApproval.required(act)) { openWifiSettings(); return; }
                    boolean ok = false;
                    if (wifi != null) {
                        try {
                            ok = wifi.reconnect();
                        } catch (RuntimeException ignored) {
                        }
                    }
                    if (ok) status.setText(act.getString(R.string.connecting));
                    else openWifiSettings();
                })));
            }
        }
        // Android tells apps about the networks nearby only while location is on, and some TVs drop
        // Wi-Fi when it's switched on. With no other way to them, the list says why it's short.
        if (on && !scanning && blind() && (sorted.isEmpty() || (sorted.size() == 1 && sorted.get(0).connected))) {
            want.add(new Slot("location", connected, () -> {
                Pad p = action(act.getString(R.string.wifi_location_needed), "", false, this::recoverLocation);
                p.setTag("action:location");
                ((SidePane.Row) p).label.setMaxWidth(Ui.dp(250));
                return p;
            }));
        }
        int networks = want.size();
        if (connected) want.add(new Slot("speed", networks > 0, this::speedRow));
        if (on) {
            String now = scanning ? act.getString(R.string.wifi_scanning) : justScanned ? act.getString(R.string.wifi_just_scanned) : "";
            want.add(new Slot("scan", !connected && networks > 0, () -> {
                Pad p = action(act.getString(R.string.wifi_scan_again), now, false, this::scanByHand);
                p.setTag("action:scan");
                return p;
            }));
            want.add(new Slot("other", false, () -> {
                Pad p = action(act.getString(R.string.other_networks), "", false, this::openWifiSettings);
                p.setTag("action:other");
                return p;
            }));
            lay(want);
            for (int i = 0; i < list.getChildCount(); i++) {
                View v = list.getChildAt(i);
                if ("action:scan".equals(v.getTag())) ((SidePane.Row) v).value(now);
            }
        } else {
            lay(want);
        }

        wireFocus();

        boolean kept = false;
        if (keep != null) {
            for (int i = 0; i < list.getChildCount(); i++) {
                if (keep.equals(list.getChildAt(i).getTag())) kept = list.getChildAt(i).requestFocus();
            }
        }
        // the focused row was replaced (a name arrived, a network vanished, or Wi-Fi turned off): stay focused
        if (!kept && isOpen() && keep != null) {
            (list.getChildCount() > 0 ? list.getChildAt(0) : toggle).requestFocus();
        }
    }

    /** A place in the list: what it shows, told by {@code kind}, and how to make its row. */
    private static final class Slot {
        final String kind;
        final boolean apart;
        final java.util.concurrent.Callable<Pad> make;

        Slot(String kind, boolean apart, java.util.concurrent.Callable<Pad> make) {
            this.kind = kind;
            this.apart = apart;
            this.make = make;
        }
    }

    /** What each row in the list shows now. */
    private final Map<View, String> kinds = new HashMap<>();

    /** Brings the list to {@code want}, leaving every row that still says the same where it is. */
    private void lay(List<Slot> want) {
        boolean grew = list.getChildCount() > 0;
        Set<String> wanted = new HashSet<>();
        for (Slot s : want) wanted.add(s.kind);
        for (int i = list.getChildCount() - 1; i >= 0; i--) {
            View v = list.getChildAt(i);
            if (wanted.contains(kinds.get(v))) continue;
            list.removeViewAt(i);
            kinds.remove(v);
        }
        for (int i = 0; i < want.size(); i++) {
            Slot s = want.get(i);
            View at = null;
            for (int j = i; j < list.getChildCount(); j++) {
                if (s.kind.equals(kinds.get(list.getChildAt(j)))) {
                    at = list.getChildAt(j);
                    break;
                }
            }
            LinearLayout.LayoutParams p = SidePane.Row.size(false, s.apart);
            if (at == null) {
                try {
                    at = s.make.call();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                kinds.put(at, s.kind);
                list.addView(at, i, p);
                if (grew && !Ui.calm()) {
                    at.setAlpha(0f);
                    at.animate().alpha(1f).setDuration(220);
                }
                continue;
            }
            if (list.indexOfChild(at) != i) {
                list.removeView(at);
                list.addView(at, i, p);
            } else if (((LinearLayout.LayoutParams) at.getLayoutParams()).topMargin != p.topMargin) {
                at.setLayoutParams(p);
            }
        }
    }

    private void wireFocus() {
        int count = list.getChildCount();
        for (int i = 0; i < count; i++) {
            View v = list.getChildAt(i);
            if (v.getId() == View.NO_ID) v.setId(View.generateViewId());
        }
        boolean joinShown = join.getVisibility() == View.VISIBLE;
        int firstRowId = count > 0 ? list.getChildAt(0).getId() : View.NO_ID;
        toggle.setNextFocusLeftId(toggle.getId());
        toggle.setNextFocusRightId(toggle.getId());
        toggle.setNextFocusUpId(toggle.getId());
        int firstField = joinEnterprise ? username.getId() : password.getId();
        toggle.setNextFocusDownId(joinShown ? firstField : (firstRowId != View.NO_ID ? firstRowId : toggle.getId()));
        if (joinShown) {
            int upFromPass = joinEnterprise ? username.getId() : toggle.getId();
            username.setNextFocusUpId(toggle.getId());
            username.setNextFocusDownId(password.getId());
            username.setNextFocusLeftId(username.getId());
            username.setNextFocusRightId(username.getId());
            password.setNextFocusUpId(upFromPass);
            showPassBtn.setNextFocusUpId(upFromPass);
            joinBtn.setNextFocusUpId(upFromPass);
            int downTarget = firstRowId != View.NO_ID ? firstRowId : password.getId();
            password.setNextFocusDownId(downTarget);
            showPassBtn.setNextFocusDownId(firstRowId != View.NO_ID ? firstRowId : showPassBtn.getId());
            joinBtn.setNextFocusDownId(firstRowId != View.NO_ID ? firstRowId : joinBtn.getId());
        }
        for (int i = 0; i < count; i++) {
            View v = list.getChildAt(i);
            int self = v.getId();
            v.setNextFocusLeftId(self);
            v.setNextFocusRightId(self);
            v.setNextFocusUpId(i == 0 ? (joinShown ? password.getId() : toggle.getId()) : list.getChildAt(i - 1).getId());
            v.setNextFocusDownId(i == count - 1 ? self : list.getChildAt(i + 1).getId());
        }
    }

    /** One network: signal arcs (a tick for the one the TV is on), its name, and what OK will do. */
    private Pad row(WifiNets.Net n) {
        String tag;
        if (n.connected) {
            tag = act.getString(R.string.connected);
        } else if (n.configId >= 0) {
            tag = act.getString(R.string.saved);
        } else {
            // 2.4 GHz is the default, so only the faster bands earn a word on the row
            String band = n.freq >= 4900 ? bandOf(n.freq) : "";
            if (n.open()) tag = band.isEmpty() ? act.getString(R.string.open) : band + "  ·  " + act.getString(R.string.open);
            else tag = band;
        }
        SidePane.Row p = new SidePane.Row(act, null, n.ssid, null, tag, false);
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(Ui.dp(22), Ui.dp(16));
        gl.rightMargin = Ui.dp(10);
        ((LinearLayout) p.getChildAt(0)).addView(n.connected ? p.tint(ControlCenter.icon(act, R.drawable.ic_check), 1f)
                : n.nameOnly ? p.tint(ControlCenter.icon(act, R.drawable.ic_wifi), .7f)
                : p.tint(new Signal(act, p, n.level, !n.open()), 1f), 0, gl);
        p.label.setMaxWidth(Ui.dp(170));
        p.setTag(n.ssid);
        p.onClick = () -> choose(n);
        // never the network the TV is on: a forget that fails half-way would leave it offline
        if (!n.connected && n.configId >= 0) p.onLongClick = () -> forget(n);
        return p;
    }

    // ---- the network's name without location ------------------------------------------------

    /** The name found by the slower routes, and the band and link speed with it, until the network changes. */
    private volatile String knownName, knownLink;
    private int knownId = Integer.MIN_VALUE;
    private boolean looking;

    /**
     * Android 11 hides the connected network's name from apps unless location services are on,
     * which some TVs can't keep on. Two other routes: the saved network with the same ID, then the
     * Wi-Fi service's own status report (readable with the DUMP permission granted at setup).
     */
    @SuppressWarnings("deprecation")
    private String slowName(WifiInfo info, List<WifiConfiguration> saved) {
        int id = -1;
        if (info != null) {
            try {
                id = info.getNetworkId();
            } catch (RuntimeException ignored) {
            }
        }
        if (knownName != null && id == knownId) return knownName;
        knownName = knownLink = null;
        knownId = id;
        if (id != -1 && saved != null) {
            for (WifiConfiguration c : saved) {
                if (c != null && c.networkId == id) return knownName = unquote(c.SSID);
            }
        }
        if (!looking && Compat.granted(act, "android.permission.DUMP")) {
            looking = true;
            final int mine = visit;
            // its own thread, over in a blink: behind the reports it waited out the whole scan for the name
            new SafeThread(() -> {
                String[] found = fromReport();
                handler.post(() -> {
                    if (mine != visit) return;
                    looking = false;
                    if (found == null) return;
                    knownName = found[0];
                    knownLink = found[1];
                    if (isOpen()) rebuild();
                });
            }, "wifi-name").start();
        }
        return null;
    }

    /** Name, and "5 GHz · 526 Mbps link", from the line the Wi-Fi service writes about the current connection. */
    private static String[] fromReport() {
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "mWifiInfo SSID: \"?(.*?)\"?, BSSID.*?Link speed: (\\d+)Mbps.*?Frequency: (\\d+)MHz");
        String[][] out = {null};
        Reports.read("wifi", new String[0], line -> {
            java.util.regex.Matcher m = p.matcher(line);
            if (!m.find() || m.group(1).isEmpty() || "<unknown ssid>".equals(m.group(1))) return true;
            String band = bandOf(Integer.parseInt(m.group(3)));
            String link = Words.get(R.string.mbps_link, m.group(2));
            out[0] = new String[]{m.group(1), band != null ? band + "  ·  " + link : link};
            return false;
        });
        // null where the report isn't readable: the sheet says "Connected" without a name
        return out[0];
    }

    @SuppressWarnings("deprecation")
    private static String legacyName(ConnectivityManager cm) {
        if (cm == null) return null;
        try {
            android.net.NetworkInfo ni = cm.getActiveNetworkInfo();
            return ni != null && ni.getType() == ConnectivityManager.TYPE_WIFI ? unquote(ni.getExtraInfo()) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** A row that does one thing: the same glass as a network row, a label and an optional tag. */
    private Pad action(String label, String tag, boolean live, Runnable run) {
        Pad p = new SidePane.Row(act, live ? ControlCenter.icon(act, R.drawable.ic_check) : null, label, null, tag, false);
        p.setTag("action:" + label);
        p.onClick = run;
        return p;
    }

    // ---- speed test --------------------------------------------------------------------------

    private SpeedTest speed;
    /** The last result or the live reading, kept across rebuilds of the list. */
    private String speedText = "";
    private TextView speedLabel;

    /** "Test speed", with the live reading on the right: latency, then download, then upload. */
    private Pad speedRow() {
        SidePane.Row p = new SidePane.Row(act, act.getString(R.string.test_speed), false);
        p.setTag("action:speed");
        TextView t = p.value;
        t.setTag("speed_val");
        t.setText(speedText.isEmpty() ? " " : speedText);
        Ui.shrinkToWidth(t, 9.5f);
        Ui.tabular(t);
        speedLabel = t;
        p.onClick = this::runSpeed;
        return p;
    }

    private void runSpeed() {
        if (speed != null) {
            speed.cancel();
            speed = null;
            showSpeed("");
            return;
        }
        speed = new SpeedTest();
        final SpeedTest t = speed;
        showSpeed(act.getString(R.string.measuring));
        new SafeThread(() -> t.run((phase, ping, down, up, done) -> handler.post(() -> {
            if (speed != t) return;
            String p = ping < 0 ? "" : "  ·  " + ping + " ms";
            String text;
            if (done) text = ping < 0 ? act.getString(R.string.no_connection) : "↓ " + mbps(down) + "   ↑ " + act.getString(R.string.mbps_value, mbps(up)) + p;
            else if (phase.equals("ping")) text = ping < 0 ? act.getString(R.string.no_connection) : act.getString(R.string.ping_ms, ping);
            else if (phase.equals("down")) text = "↓ " + act.getString(R.string.mbps_value, mbps(down));
            else text = "↓ " + mbps(down) + "   ↑ " + act.getString(R.string.mbps_value, mbps(up));
            showSpeed(text);
            if (done) speed = null;
        })), "speed-test").start();
    }

    private static String mbps(double v) {
        return v >= 100 ? String.valueOf(Math.round(v)) : String.format(java.util.Locale.ROOT, "%.1f", v);
    }

    /** Updates the row in place: rebuilding the list mid-test would move focus. */
    private void showSpeed(String text) {
        speedText = text;
        if (speedLabel != null) speedLabel.setText(text.isEmpty() ? " " : text);
    }

    // ---- actions -----------------------------------------------------------------------------

    private Intent systemWifiIntent() {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            Intent panel = new Intent("android.settings.panel.action.WIFI");
            if (Compat.resolvesAllowed(act, panel)) return panel;
        }
        return new Intent(Settings.ACTION_WIFI_SETTINGS);
    }

    void openWifiSettings() {
        host.hud(R.drawable.ic_wifi, act.getString(R.string.wifi_opening_settings));
        host.openSettings(systemWifiIntent());
    }

    private void recoverLocation() {
        if (android.os.Build.VERSION.SDK_INT >= 23 && !Compat.granted(act, Manifest.permission.ACCESS_FINE_LOCATION)) {
            host.requestPermission(Manifest.permission.ACCESS_FINE_LOCATION, 7);
            return;
        }
        Intent loc = new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS);
        host.openSettings(Compat.resolvesAllowed(act, loc) ? loc : new Intent(Settings.ACTION_SETTINGS));
    }

    private void togglePasswordVisibility() {
        int sel = password.getSelectionEnd();
        passwordVisible = !passwordVisible;
        password.setInputType(InputType.TYPE_CLASS_TEXT | (passwordVisible
                ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                : InputType.TYPE_TEXT_VARIATION_PASSWORD));
        password.setTypeface(Ui.medium);
        if (sel >= 0 && sel <= password.length()) password.setSelection(sel);
        showPassText.setText(act.getString(passwordVisible ? R.string.wifi_hide_password : R.string.wifi_show_password));
    }

    private void clearJoinPrompt() {
        joinSsid = null;
        joinEnterprise = false;
        if (password != null) password.setText("");
        if (username != null) {
            username.setText("");
            username.setVisibility(View.GONE);
        }
        if (joinNote != null) joinNote.setVisibility(View.GONE);
        if (join != null) join.setVisibility(View.GONE);
    }

    private void openPasswordPrompt(String ssid) {
        openPasswordPrompt(ssid, false, null);
    }

    private void openPasswordPrompt(String ssid, boolean enterprise, String prefillUser) {
        ensureContent();
        joinSsid = ssid;
        joinEnterprise = enterprise;
        joinUnknown = false;
        if (enterprise) joinNote.setText(act.getString(R.string.wifi_enterprise_no_cert));
        username.setText(enterprise && prefillUser != null ? prefillUser : "");
        username.setVisibility(enterprise ? View.VISIBLE : View.GONE);
        joinNote.setVisibility(enterprise ? View.VISIBLE : View.GONE);
        passwordVisible = false;
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setTypeface(Ui.medium);
        showPassText.setText(act.getString(R.string.wifi_show_password));
        joinLabel.setText(act.getString(enterprise ? R.string.wifi_sign_in_to : R.string.password_for, ssid));
        password.setText("");
        join.setVisibility(View.VISIBLE);
        wireFocus();
        final EditText first = enterprise && username.length() == 0 ? username : password;
        first.requestFocus();
        first.post(() -> {
            // closed again before this ran: a keyboard now would take the remote
            if (join.getVisibility() != View.VISIBLE || !first.hasFocus()) return;
            Compat.keyboard(first, true);
        });
    }

    private void disconnectConfirm(String ssid) {
        if (WifiApproval.required(act)) { openWifiSettings(); return; }
        if (!ssid.equals(pendingDisconnectSsid)) {
            pendingDisconnectSsid = ssid;
            handler.removeCallbacks(clearDisconnectConfirm);
            handler.postDelayed(clearDisconnectConfirm, 3_500L);
            host.hud(R.drawable.ic_wifi, act.getString(R.string.wifi_disconnect_again));
            return;
        }
        pendingDisconnectSsid = null;
        handler.removeCallbacks(clearDisconnectConfirm);
        boolean ok = false;
        if (wifi != null) {
            try {
                ok = wifi.disconnect();
            } catch (RuntimeException ignored) {
            }
        }
        if (ok) host.hud(R.drawable.ic_wifi, act.getString(R.string.disconnected_from, ssid));
        else openWifiSettings();
    }

    @SuppressWarnings("deprecation")
    private void forget(WifiNets.Net n) {
        if (wifi == null) return;
        boolean removed = false;
        if (n.configId >= 0) {
            // Android 6+ lets an app remove only networks it added itself, so remove first and
            // drop the link only once that worked; a refusal leaves the TV online and hands over to Settings
            try {
                removed = wifi.removeNetwork(n.configId);
                if (removed) {
                    if (n.connected) wifi.disconnect();
                    wifi.saveConfiguration();
                }
            } catch (RuntimeException ignored) {
            }
        }
        if (removed) {
            savedCache = null;
            pendingDisconnectSsid = null;
            handler.removeCallbacks(clearDisconnectConfirm);
            host.hud(R.drawable.ic_check, act.getString(R.string.wifi_forget, n.ssid));
            rebuild();
        } else {
            openWifiSettings();
        }
    }

    @SuppressWarnings("deprecation")
    private void flip() {
        if (WifiApproval.required(act)) { openWifiSettings(); return; }
        if (wifi == null) return;
        pendingDisconnectSsid = null;
        pendingJoinSsid = null;
        pendingJoinId = -1;
        pendingJoinAdded = false;
        pendingJoinSecure = false;
        pendingJoinEnterprise = false;
        pendingJoinUser = null;
        clearJoinPrompt();
        boolean on = !wifiEnabled();
        boolean ok = false;
        try {
            ok = wifi.setWifiEnabled(on);
        } catch (RuntimeException ignored) {
        }
        if (!ok) {
            openWifiSettings();
            return;
        }
        if (!on) stopLooks();
        status.setText(on ? act.getString(R.string.turning_on) : act.getString(R.string.turning_off));
    }

    @SuppressWarnings("deprecation")
    private void choose(WifiNets.Net n) {
        if (WifiApproval.required(act)) {
            if (n.connected || n.caps == null || n.caps.contains("EAP") || n.caps.contains("WEP")
                    || n.caps.contains("OWE") || n.caps.contains("WAPI")
                    || (n.caps.contains("SAE") && !n.caps.contains("PSK"))
                    || WifiApproval.destination(act) == null) {
                openWifiSettings();
            } else if (n.open()) {
                host.requestNetwork(n.ssid, null, systemWifiIntent());
            } else {
                openPasswordPrompt(n.ssid, false, null);
            }
            return;
        }
        if (n.connected) {
            disconnectConfirm(n.ssid);
            return;
        }
        pendingDisconnectSsid = null;
        handler.removeCallbacks(clearDisconnectConfirm);
        if (n.configId >= 0) {
            connect(n.configId, n.ssid, false);
        } else if (n.caps != null && n.caps.contains("EAP") && !n.caps.contains("WEP")) {
            // campus and office Wi-Fi: PEAP with a username and password, which many TV settings apps can't ask for
            openPasswordPrompt(n.ssid, true, null);
        } else if (n.caps != null && (n.caps.contains("WEP")
                || (n.caps.contains("SAE") && !n.caps.contains("PSK")))) {
            // WEP and WPA3-only networks need security modes the legacy WPA_PSK config can't join
            openWifiSettings();
        } else if (n.open()) {
            joinOpen(n.ssid);
        } else {
            openPasswordPrompt(n.ssid, false, null);
            if (joinUnknown = n.nameOnly) {
                joinNote.setText(act.getString(R.string.wifi_empty_if_open));
                joinNote.setVisibility(View.VISIBLE);
            }
        }
    }

    @SuppressWarnings("deprecation")
    private void joinOpen(String ssid) {
        int id = -1;
        if (wifi != null) {
            try {
                WifiConfiguration c = new WifiConfiguration();
                c.SSID = quoteWifi(ssid);
                c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                id = wifi.addNetwork(c);
            } catch (RuntimeException ignored) {
            }
        }
        pendingJoinSecure = false;
        pendingJoinEnterprise = false;
        pendingJoinUser = null;
        connect(id, ssid, true);
    }

    /** Quoted as Android wants it; nothing inside is escaped, as Android and the supplicant take it literally. */
    private static String quoteWifi(String s) {
        return "\"" + s + "\"";
    }

    private static boolean isHexPsk(String s) {
        if (s.length() != 64) return false;
        for (int i = 0; i < 64; i++) {
            char ch = s.charAt(i);
            if (!((ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F'))) return false;
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private void joinWithPassword() {
        if (joinEnterprise) {
            joinEnterprise();
            return;
        }
        String ssid = joinSsid;
        String pass = password.getText().toString();
        if (joinUnknown && ssid != null && pass.isEmpty()) {
            clearJoinPrompt();
            hideKeyboard();
            wireFocus();
            View first = list.getChildCount() > 0 ? list.getChildAt(0) : toggle;
            if (first != null) first.requestFocus();
            joinOpen(ssid);
            return;
        }
        boolean hex64 = isHexPsk(pass);
        if (ssid == null || pass.length() < 8 || (pass.length() > 63 && !hex64)) {
            host.hud(R.drawable.ic_info, act.getString(R.string.wi_fi_passwords_are_at));
            return;
        }
        clearJoinPrompt();
        if (WifiApproval.required(act)) {
            hideKeyboard();
            wireFocus();
            host.requestNetwork(ssid, pass, systemWifiIntent());
            return;
        }
        int id = -1;
        if (wifi != null) {
            try {
                WifiConfiguration c = new WifiConfiguration();
                c.SSID = quoteWifi(ssid);
                c.preSharedKey = hex64 ? pass : quoteWifi(pass);
                c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                id = wifi.addNetwork(c);
            } catch (RuntimeException ignored) {
            }
        }
        hideKeyboard();
        wireFocus();
        View restore = list.getChildCount() > 0 ? list.getChildAt(0) : toggle;
        if (restore != null) restore.requestFocus();
        pendingJoinSecure = true;
        pendingJoinEnterprise = false;
        pendingJoinUser = null;
        connect(id, ssid, true);
    }

    /** WPA2/WPA3-Enterprise as campus networks set it up: PEAP, MSCHAPv2 inside, username and password. */
    @SuppressWarnings("deprecation")
    private void joinEnterprise() {
        String ssid = joinSsid;
        String user = username.getText().toString().trim();
        String pass = password.getText().toString();
        if (ssid == null || user.isEmpty() || pass.isEmpty()) {
            host.hud(R.drawable.ic_info, act.getString(R.string.wifi_need_username));
            (user.isEmpty() ? username : password).requestFocus();
            return;
        }
        int id = -1;
        if (wifi != null) {
            try {
                WifiConfiguration c = new WifiConfiguration();
                c.SSID = quoteWifi(ssid);
                c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_EAP);
                c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.IEEE8021X);
                WifiEnterpriseConfig ec = new WifiEnterpriseConfig();
                ec.setEapMethod(WifiEnterpriseConfig.Eap.PEAP);
                ec.setPhase2Method(WifiEnterpriseConfig.Phase2.MSCHAPV2);
                ec.setIdentity(user);
                ec.setPassword(pass);
                c.enterpriseConfig = ec;
                id = wifi.addNetwork(c);
            } catch (RuntimeException ignored) {
            }
        }
        hideKeyboard();
        clearJoinPrompt();
        wireFocus();
        if (id < 0) {
            // Android refused the network from an app: fall back to the TV's own Wi-Fi settings
            pendingJoinEnterprise = false;
            pendingJoinUser = null;
            host.hud(R.drawable.ic_info, act.getString(R.string.wifi_enterprise_refused));
            openWifiSettings();
            return;
        }
        View restore = list.getChildCount() > 0 ? list.getChildAt(0) : toggle;
        if (restore != null) restore.requestFocus();
        pendingJoinSecure = true;
        pendingJoinEnterprise = true;
        pendingJoinUser = user;
        connect(id, ssid, true);
    }

    @SuppressWarnings("deprecation")
    private void connect(int id, String ssid, boolean added) {
        if (added) savedCache = null;
        stopLooks();
        boolean enabled = false;
        if (wifi != null && id >= 0) {
            try {
                enabled = wifi.enableNetwork(id, true);
            } catch (RuntimeException ignored) {
            }
        }
        if (enabled) {
            try {
                // enabling it already connects; some TVs then say no to a second ask, and the network still joins
                wifi.reconnect();
            } catch (RuntimeException ignored) {
            }
        }
        if (id < 0 || !enabled) {
            if (added && id >= 0 && wifi != null) {
                try {
                    wifi.removeNetwork(id);
                } catch (RuntimeException ignored) {
                }
            }
            boolean wasEnterprise = pendingJoinEnterprise;
            pendingJoinSsid = null;
            pendingJoinId = -1;
            pendingJoinAdded = false;
            pendingJoinSecure = false;
            pendingJoinEnterprise = false;
            pendingJoinUser = null;
            if (wasEnterprise) host.hud(R.drawable.ic_info, act.getString(R.string.wifi_enterprise_refused));
            openWifiSettings();
            return;
        }
        pendingJoinSsid = ssid;
        pendingJoinId = id;
        pendingJoinAdded = added;
        joiningUntil = android.os.SystemClock.elapsedRealtime() + JOIN_MS;
        handler.postDelayed(settle, JOIN_MS + 100);
        status.setText(act.getString(R.string.connecting_to_ellipsis, ssid));
        host.hud(R.drawable.ic_wifi, act.getString(R.string.joining, ssid));
    }

    private void hideKeyboard() {
        View target = username != null && username.hasFocus() ? username : password;
        if (target != null) Compat.keyboard(target, false);
    }

    /** Wi-Fi strength as three arcs and a dot, with a crisp miniature padlock when secured. */
    static final class Signal extends View {
        private final Pad host;
        private final int level;
        private final boolean secured;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        Signal(Context c, Pad host, int level, boolean secured) {
            super(c);
            this.host = host;
            this.level = level;
            this.secured = secured;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(Ui.dpf(1.5f));
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float cx = secured ? (w - Ui.dpf(3f)) / 2f : w / 2f;
            float base = h - Ui.dpf(2f);
            p.setStrokeWidth(Ui.dpf(1.5f));
            for (int i = 1; i <= 3; i++) {
                float r = (h - Ui.dpf(4.5f)) * (i / 3f);
                box.set(cx - r, base - r, cx + r, base + r);
                p.setStyle(Paint.Style.STROKE);
                p.setColor(host.content(level >= i ? 1f : 0.25f));
                c.drawArc(box, 225, 90, false, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(host.content(1f));
            c.drawCircle(cx, base - Ui.dpf(0.5f), Ui.dpf(1.3f), p);
            if (secured) {
                float lw = Ui.dpf(5.5f), lh = Ui.dpf(4f);
                float lx = w - lw - Ui.dpf(0.5f), ly = h - lh - Ui.dpf(0.5f);
                float sr = Ui.dpf(1.6f);
                float scx = lx + lw / 2f;
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(Ui.dpf(1.05f));
                p.setColor(host.content(0.85f));
                box.set(scx - sr, ly - sr * 1.45f, scx + sr, ly + sr * 0.55f);
                c.drawArc(box, 180, 180, false, p);
                p.setStyle(Paint.Style.FILL);
                p.setColor(host.content(0.92f));
                box.set(lx, ly, lx + lw, ly + lh);
                c.drawRoundRect(box, Ui.dpf(1.1f), Ui.dpf(1.1f), p);
            }
        }
    }
}
