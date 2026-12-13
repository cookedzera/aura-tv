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
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Wi-Fi without leaving Control Center: the radio on or off, the network you're on (OK to
 * disconnect), saved networks first, then everything nearby by signal; new secured networks ask
 * for a password with the TV keyboard. Listens for Wi-Fi changes only while it's open.
 */
final class WifiSheet extends GlassFrame {
    interface Host {
        void hud(int icon, String text);

        void openSettings(Intent intent);

        default void requestPermission(String permission, int code) { }
    }

    private static final int BLUE = 0xFF2F7BFF, GREEN = 0xFF30D158;

    private final Context act;
    private final Host host;
    private final WifiManager wifi;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TextView status, toggleText, showPassText;
    private final Pad toggle, showPassBtn, joinBtn;
    private final LinearLayout list, join;
    private final ScrollView scroll;
    private final EditText password, username;
    private final TextView joinLabel;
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
    private String pendingDisconnectSsid;
    private boolean passwordVisible;
    /** The prompt is for a WPA2/WPA3-Enterprise network (campus, office): a username as well as a password. */
    private boolean joinEnterprise;
    private boolean scanning;
    private boolean listening;

    private final Runnable scanTimeout = () -> {
        if (!scanning) return;
        scanning = false;
        if (isOpen()) rebuild();
    };
    private final Runnable clearDisconnectConfirm = () -> pendingDisconnectSsid = null;

    /**
     * One fresh scan when the sheet opens; after that the system's own periodic results are
     * enough. A scan takes the radio off its channel for a moment, which some TVs (and the
     * hotspots they hang off) don't take kindly to, so it's never repeated on a timer.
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
            if (WifiManager.SCAN_RESULTS_AVAILABLE_ACTION.equals(action)) {
                scanning = false;
                handler.removeCallbacks(scanTimeout);
            } else if (WifiManager.SUPPLICANT_STATE_CHANGED_ACTION.equals(action)) {
                int err = i.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, 0);
                if (err == WifiManager.ERROR_AUTHENTICATING && pendingJoinSsid != null && pendingJoinSecure) {
                    String failedSsid = pendingJoinSsid;
                    int failedId = pendingJoinId;
                    boolean added = pendingJoinAdded;
                    pendingJoinSsid = null;
                    pendingJoinId = -1;
                    pendingJoinAdded = false;
                    pendingJoinSecure = false;
                    if (added && failedId >= 0 && wifi != null) {
                        savedCache = null;
                        try {
                            wifi.removeNetwork(failedId);
                        } catch (RuntimeException ignored) {
                        }
                    }
                    host.hud(R.drawable.ic_info, act.getString(R.string.wifi_wrong_password, failedSsid));
                    openPasswordPrompt(failedSsid, joinEnterprise);
                    return;
                }
            }
            handler.removeCallbacks(settle);
            handler.postDelayed(settle, 150);
        }
    };

    WifiSheet(Context a, Backdrop b, Host h) {
        super(a, b, 26, 0.5f);
        act = a;
        host = h;
        wifi = Compat.svc(a.getApplicationContext(), WifiManager.class);
        scan = this::triggerScan;
        setClipContent(false);

        LinearLayout col = new LinearLayout(a);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(Ui.dp(18), Ui.dp(16), Ui.dp(18), Ui.dp(12));
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.setClickable(true);
        col.setFocusable(false);

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setClipChildren(false);
        LinearLayout titles = new LinearLayout(a);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = Ui.text(a, 21, Ui.heavy, 0xFFFFFFFF);
        title.setIncludeFontPadding(true);
        title.setText(act.getString(R.string.wi_fi));
        titles.addView(title);
        status = Ui.text(a, 11, Ui.regular, 0xB3FFFFFF);
        status.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(status);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        toggle = new Pad(a, null, 15, 0f);
        toggle.setId(View.generateViewId());
        toggle.edgeLight = false;
        toggle.focusScale = 1.08f;
        toggle.setNextFocusLeftId(toggle.getId());
        toggle.setNextFocusRightId(toggle.getId());
        toggle.setNextFocusUpId(toggle.getId());
        toggleText = toggle.tint(Ui.text(a, 11, Ui.bold, 0xFFFFFFFF), 1f);
        toggleText.setGravity(Gravity.CENTER);
        toggle.addView(toggleText, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        toggle.onClick = this::flip;
        head.addView(toggle, new LinearLayout.LayoutParams(Ui.dp(58), Ui.dp(30)));
        col.addView(head);

        // asked only when joining a new secured network
        join = new LinearLayout(a);
        join.setGravity(Gravity.BOTTOM);
        join.setClipChildren(false);
        join.setVisibility(View.GONE);
        LinearLayout jcol = new LinearLayout(a);
        jcol.setOrientation(LinearLayout.VERTICAL);
        joinLabel = Ui.caps(a, 6.5f, 0x99FFFFFF, 0.2f);
        joinLabel.setSingleLine(true);
        joinLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        jcol.addView(joinLabel);
        username = new EditText(a);
        username.setId(View.generateViewId());
        username.setSingleLine(true);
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
        join.addView(jcol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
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
        join.addView(showPassBtn, spl);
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
        join.addView(joinBtn, gl);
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

        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(18));
        // room on every side for a focused row to grow into, so its rounded ends are never sliced off
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        scroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sl.topMargin = Ui.dp(2);
        // the padding above is pulled back out, so the rows stay aligned with the header
        sl.leftMargin = sl.rightMargin = -Ui.dp(10);
        col.setClipChildren(false);
        col.setClipToPadding(false);
        col.addView(scroll, sl);
        addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setVisibility(View.GONE);
        setContentDescription(act.getString(R.string.wi_fi));
        hold = new GlassFrame.Hold(this, () -> (list.getChildCount() > 0 ? list.getChildAt(0) : toggle).requestFocus());
        way = new GlassFrame.Way(this, GlassFrame.sheetAt(this));
    }

    boolean isOpen() {
        return getVisibility() == View.VISIBLE && !closing;
    }

    /** False on a box with no Wi-Fi at all (wired only): Android has no Wi-Fi service to ask. */
    boolean present() {
        return wifi != null;
    }

    void open() {
        // look the name up afresh each time: the TV may have moved networks while the sheet was shut
        knownName = knownLink = null;
        pendingJoinSsid = null;
        pendingJoinId = -1;
        pendingJoinAdded = false;
        pendingJoinSecure = false;
        pendingDisconnectSsid = null;
        savedCache = null;
        closing = false;
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(View.VISIBLE);
        join.setVisibility(View.GONE);
        // asking at runtime arrived in Android 6; before it the manifest's grant is enough
        if (android.os.Build.VERSION.SDK_INT >= 23 && !Compat.granted(act, Manifest.permission.ACCESS_FINE_LOCATION)) {
            host.requestPermission(Manifest.permission.ACCESS_FINE_LOCATION, 7);
        }
        if (!listening) {
            IntentFilter f = new IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
            f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
            f.addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION);
            try {
                act.registerReceiver(changes, f);
                listening = true;
            } catch (RuntimeException ignored) {
            }
        }
        handler.removeCallbacks(scan);
        handler.removeCallbacks(scanTimeout);
        handler.removeCallbacks(clearDisconnectConfirm);
        scanning = wifiEnabled();
        if (scanning) handler.postDelayed(scanTimeout, 8_000L);
        handler.post(scan);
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
        // a cancelled run never reports back, so it is forgotten here, or no test could start again
        if (speed != null) {
            speed.cancel();
            speed = null;
            speedText = "";
        }
        scanning = false;
        pendingJoinSsid = null;
        pendingJoinId = -1;
        pendingJoinAdded = false;
        pendingJoinSecure = false;
        pendingDisconnectSsid = null;
        handler.removeCallbacks(scan);
        handler.removeCallbacks(scanTimeout);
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
        if (speed != null) {
            speed.cancel();
            speed = null;
        }
        handler.removeCallbacksAndMessages(null);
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
        if (join.getVisibility() == View.VISIBLE) {
            String restoreSsid = joinSsid;
            join.setVisibility(View.GONE);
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
        if (wifi == null) return null;
        try {
            if (!wifi.isWifiEnabled()) return null;
            WifiInfo info = wifi.getConnectionInfo();
            String cur = info != null ? unquote(info.getSSID()) : null;
            if (validSsid(cur)) return cur;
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
        if (wifi == null) return;
        try {
            if (!wifi.isWifiEnabled()) return;
            wifi.startScan();
        } catch (RuntimeException ignored) {
            scanning = false;
            handler.removeCallbacks(scanTimeout);
        }
    }

    private void startScanNow() {
        if (!wifiEnabled()) return;
        scanning = true;
        handler.removeCallbacks(scan);
        handler.removeCallbacks(scanTimeout);
        handler.postDelayed(scanTimeout, 8_000L);
        triggerScan();
        if (isOpen()) rebuild();
    }

    // ---- the list ----------------------------------------------------------------------------

    private static final class Net {
        String ssid, caps;
        int level, rssi = Integer.MIN_VALUE, freq, configId = -1;
        boolean connected;

        boolean open() {
            return caps == null || !(caps.contains("WEP") || caps.contains("PSK") || caps.contains("SAE") || caps.contains("EAP"));
        }
    }

    private static boolean validSsid(String s) {
        return s != null && !s.isEmpty() && !"<unknown ssid>".equals(s);
    }

    private static int rssiLevel(int rssi) {
        if (rssi >= -55) return 3;
        if (rssi >= -68) return 2;
        if (rssi >= -80) return 1;
        return 0;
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
        toggle.plainColor = on ? BLUE : 0x26FFFFFF;
        toggleText.setText(on ? act.getString(R.string.on) : act.getString(R.string.off));
        toggle.invalidate();

        WifiInfo info = null;
        if (wifi != null) {
            try {
                info = wifi.getConnectionInfo();
            } catch (RuntimeException ignored) {
            }
        }
        List<WifiConfiguration> saved = null;
        if (on && wifi != null) {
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
        if (!validSsid(current)) current = legacyName(cm);
        if (!validSsid(current)) current = slowName(info, saved);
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
        else if (connected) status.setText(headerDetail != null ? act.getString(R.string.connected_value, headerDetail)
                : named ? act.getString(R.string.connected_to, current) : act.getString(R.string.connected));
        else if (state == SupplicantState.ASSOCIATING || state == SupplicantState.AUTHENTICATING
                || state == SupplicantState.FOUR_WAY_HANDSHAKE || state == SupplicantState.GROUP_HANDSHAKE) status.setText(act.getString(R.string.connecting));
        else if (scanning) status.setText(act.getString(R.string.wifi_scanning));
        else status.setText(act.getString(R.string.not_connected_2));

        Map<String, Net> nets = new HashMap<>();
        if (on && wifi != null) {
            try {
                List<ScanResult> found = wifi.getScanResults();
                // some firmware answers null rather than an empty list while scanning is off
                if (found == null) found = java.util.Collections.emptyList();
                for (ScanResult r : found) {
                    if (r == null || r.SSID == null || r.SSID.isEmpty()) continue;
                    Net n = nets.get(r.SSID);
                    int level = rssiLevel(r.level);
                    if (n == null) {
                        n = new Net();
                        n.ssid = r.SSID;
                        nets.put(r.SSID, n);
                    }
                    if (r.level > n.rssi || (r.level == n.rssi && r.frequency > n.freq)) {
                        n.rssi = r.level;
                        n.level = level;
                        n.caps = r.capabilities;
                        n.freq = r.frequency;
                    }
                }
            } catch (RuntimeException ignored) {
                // no location permission yet: only the current network is known
            }
            if (saved != null) {
                for (WifiConfiguration c : saved) {
                    if (c == null) continue;
                    Net n = nets.get(unquote(c.SSID));
                    if (n != null) n.configId = c.networkId;
                }
            }
            if (connected && named) {
                Net n = nets.get(current);
                if (n == null) {
                    n = new Net();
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
                    n.level = rssiLevel(rssi);
                    n.freq = freq;
                    n.configId = infoNetId;
                    nets.put(current, n);
                } else if (n.configId < 0 && infoNetId >= 0) {
                    n.configId = infoNetId;
                }
                n.connected = true;
            }
        }
        List<Net> sorted = new ArrayList<>(nets.values());
        java.util.Collections.sort(sorted, (x, y) -> {
            if (x.connected != y.connected) return x.connected ? -1 : 1;
            if ((x.configId >= 0) != (y.configId >= 0)) return x.configId >= 0 ? -1 : 1;
            return y.level != x.level ? y.level - x.level : x.ssid.compareToIgnoreCase(y.ssid);
        });

        View focused = list.findFocus();
        String keep = focused != null && focused.getParent() == list ? (String) focused.getTag() : null;
        list.removeAllViews();
        speedLabel = null;
        for (Net n : sorted) list.addView(row(n), rowParams());
        if (on && sorted.isEmpty()) {
            // Android lists nearby networks only while location is on. Without it (some TVs drop
            // Wi-Fi when location is switched on) the essentials still work from here.
            if (connected) {
                final String curLabel = named ? current : act.getString(R.string.disconnect);
                final String targetName = named ? current : act.getString(R.string.wi_fi);
                list.addView(action(curLabel, act.getString(R.string.connected_caps), true, () -> disconnectConfirm(targetName)), rowParams());
            } else {
                list.addView(action(act.getString(R.string.reconnect), "", false, () -> {
                    boolean ok = false;
                    if (wifi != null) {
                        try {
                            ok = wifi.reconnect();
                        } catch (RuntimeException ignored) {
                        }
                    }
                    if (ok) status.setText(act.getString(R.string.connecting));
                    else openWifiSettings();
                }), rowParams());
            }
            Pad locRow = action(act.getString(R.string.wifi_location_needed), "", false, this::recoverLocation);
            locRow.setTag("action:location");
            list.addView(locRow, rowParams());
        }
        if (connected) list.addView(speedRow(), rowParams());
        if (on) {
            Pad scanRow = action(act.getString(R.string.wifi_scan_again),
                    scanning ? act.getString(R.string.wifi_scanning) : "", false, this::startScanNow);
            scanRow.setTag("action:scan");
            list.addView(scanRow, rowParams());
            Pad otherRow = action(act.getString(R.string.other_networks), "", false, this::openWifiSettings);
            otherRow.setTag("action:other");
            list.addView(otherRow, rowParams());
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
            username.setNextFocusUpId(toggle.getId());
            username.setNextFocusDownId(password.getId());
            username.setNextFocusRightId(username.getId());
            password.setNextFocusUpId(joinEnterprise ? username.getId() : toggle.getId());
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

    private static LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(40));
        p.topMargin = Ui.dp(5);
        return p;
    }

    /** One network: signal arcs, its name, and what OK will do. */
    private Pad row(Net n) {
        Pad p = new Pad(act, null, 14, 0f);
        p.plainColor = n.connected ? 0x2630D158 : 0x14FFFFFF;
        p.edgeLight = false;
        p.row = true;
        p.setTag(n.ssid);
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        r.addView(p.tint(new Signal(act, p, n.level, !n.open()), 1f), new LinearLayout.LayoutParams(Ui.dp(22), Ui.dp(16)));
        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(n.ssid);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nl.leftMargin = Ui.dp(10);
        r.addView(name, nl);
        String tag;
        if (n.connected) {
            tag = act.getString(R.string.connected_caps);
        } else if (n.configId >= 0) {
            tag = act.getString(R.string.saved);
        } else {
            // 2.4 GHz is the default, so only the faster bands earn a word on the row
            String band = n.freq >= 4900 ? bandOf(n.freq) : "";
            if (n.open()) tag = band.isEmpty() ? act.getString(R.string.open) : band + "  ·  " + act.getString(R.string.open);
            else tag = band;
        }
        if (!tag.isEmpty()) {
            TextView t = p.tint(Ui.caps(act, 6.5f, 0xFFFFFFFF, 0.2f), n.connected ? 1f : 0.6f);
            t.setShadowLayer(0, 0, 0, 0);
            t.setText(tag);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tl.leftMargin = Ui.dp(8);
            r.addView(t, tl);
        }
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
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
            new SafeThread(() -> {
                String[] found = fromReport();
                handler.post(() -> {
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
        try {
            Object b = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "wifi");
            if (!(b instanceof android.os.IBinder)) return null;
            android.os.ParcelFileDescriptor[] pipe = android.os.ParcelFileDescriptor.createPipe();
            try {
                try {
                    ((android.os.IBinder) b).dumpAsync(pipe[1].getFileDescriptor(), new String[0]);
                } finally {
                    try {
                        pipe[1].close();
                    } catch (Throwable ignored) {
                    }
                }
                try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.InputStreamReader(
                        new android.os.ParcelFileDescriptor.AutoCloseInputStream(pipe[0])))) {
                    for (String line; (line = r.readLine()) != null; ) {
                        java.util.regex.Matcher m = p.matcher(line);
                        if (m.find() && !m.group(1).isEmpty() && !"<unknown ssid>".equals(m.group(1))) {
                            int mhz = Integer.parseInt(m.group(3));
                            String band = bandOf(mhz);
                            String link = Words.get(R.string.mbps_link, m.group(2));
                            return new String[]{m.group(1), band != null ? band + "  ·  " + link : link};
                        }
                    }
                }
            } finally {
                try {
                    pipe[0].close();
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
            // the report isn't readable on this TV: the sheet says "Connected" without a name
        }
        return null;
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
        Pad p = new Pad(act, null, 14, 0f);
        p.plainColor = live ? 0x2630D158 : 0x14FFFFFF;
        p.edgeLight = false;
        p.row = true;
        p.setTag("action:" + label);
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(14), 0, Ui.dp(12), 0);
        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(label);
        name.setEllipsize(TextUtils.TruncateAt.END);
        Ui.shrinkToWidth(name, 10.5f);
        r.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (!tag.isEmpty()) {
            TextView t = p.tint(Ui.caps(act, 6.5f, 0xFFFFFFFF, 0.2f), 1f);
            t.setShadowLayer(0, 0, 0, 0);
            t.setText(tag);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tl.leftMargin = Ui.dp(8);
            r.addView(t, tl);
        }
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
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
        Pad p = new Pad(act, null, 14, 0f);
        p.plainColor = 0x14FFFFFF;
        p.edgeLight = false;
        p.row = true;
        p.setTag("action:speed");
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(14), 0, Ui.dp(12), 0);
        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(act.getString(R.string.test_speed));
        name.setEllipsize(TextUtils.TruncateAt.END);
        Ui.shrinkToWidth(name, 10.5f);
        r.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // a reading, not a label: plain figures at a size that reads from the sofa
        TextView t = p.tint(Ui.text(act, 11.5f, Ui.semibold, 0xFFFFFFFF), 1f);
        t.setTag("speed_val");
        t.setText(speedText.isEmpty() ? " " : speedText);
        t.setEllipsize(TextUtils.TruncateAt.END);
        Ui.shrinkToWidth(t, 9.5f);
        Ui.tabular(t);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.leftMargin = Ui.dp(8);
        r.addView(t, tl);
        speedLabel = t;
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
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

    private void openWifiSettings() {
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

    private void openPasswordPrompt(String ssid, boolean enterprise) {
        // a retry on the same network keeps the username; a new network starts empty
        if (!enterprise || !ssid.equals(joinSsid)) username.setText("");
        joinSsid = ssid;
        joinEnterprise = enterprise;
        username.setVisibility(enterprise ? View.VISIBLE : View.GONE);
        passwordVisible = false;
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setTypeface(Ui.medium);
        showPassText.setText(act.getString(R.string.wifi_show_password));
        joinLabel.setText(act.getString(enterprise ? R.string.wifi_sign_in_to : R.string.password_for, ssid).toUpperCase(Locale.getDefault()));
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
    private void forget(Net n) {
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
        if (wifi == null) return;
        pendingDisconnectSsid = null;
        pendingJoinSsid = null;
        pendingJoinId = -1;
        pendingJoinAdded = false;
        pendingJoinSecure = false;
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
        status.setText(on ? act.getString(R.string.turning_on) : act.getString(R.string.turning_off));
    }

    @SuppressWarnings("deprecation")
    private void choose(Net n) {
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
            openPasswordPrompt(n.ssid, true);
        } else if (n.caps != null && (n.caps.contains("WEP")
                || (n.caps.contains("SAE") && !n.caps.contains("PSK")))) {
            // enterprise, WEP and WPA3-only networks need security modes the legacy WPA_PSK config can't join
            openWifiSettings();
        } else if (n.open()) {
            int id = -1;
            if (wifi != null) {
                try {
                    WifiConfiguration c = new WifiConfiguration();
                    c.SSID = quoteWifi(n.ssid);
                    c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
                    id = wifi.addNetwork(c);
                } catch (RuntimeException ignored) {
                }
            }
            pendingJoinSecure = false;
            connect(id, n.ssid, true);
        } else {
            openPasswordPrompt(n.ssid, false);
        }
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
        String pass = password.getText().toString();
        boolean hex64 = isHexPsk(pass);
        if (joinSsid == null || pass.length() < 8 || (pass.length() > 63 && !hex64)) {
            host.hud(R.drawable.ic_info, act.getString(R.string.wi_fi_passwords_are_at));
            return;
        }
        int id = -1;
        if (wifi != null) {
            try {
                WifiConfiguration c = new WifiConfiguration();
                c.SSID = quoteWifi(joinSsid);
                c.preSharedKey = hex64 ? pass : quoteWifi(pass);
                c.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA_PSK);
                id = wifi.addNetwork(c);
            } catch (RuntimeException ignored) {
            }
        }
        hideKeyboard();
        join.setVisibility(View.GONE);
        wireFocus();
        View restore = list.getChildCount() > 0 ? list.getChildAt(0) : toggle;
        if (restore != null) restore.requestFocus();
        pendingJoinSecure = true;
        connect(id, joinSsid, true);
    }

    /** WPA2/WPA3-Enterprise as campus networks set it up: PEAP, MSCHAPv2 inside, the user's own username and password. */
    @SuppressWarnings("deprecation")
    private void joinEnterprise() {
        String user = username.getText().toString().trim();
        String pass = password.getText().toString();
        if (joinSsid == null || user.isEmpty() || pass.isEmpty()) {
            host.hud(R.drawable.ic_info, act.getString(R.string.wifi_need_username));
            (user.isEmpty() ? username : password).requestFocus();
            return;
        }
        int id = -1;
        if (wifi != null) {
            try {
                WifiConfiguration c = new WifiConfiguration();
                c.SSID = quoteWifi(joinSsid);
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
        if (id < 0) {
            // this TV wouldn't take the network from an app: its own Wi-Fi settings are the last chance
            join.setVisibility(View.GONE);
            host.hud(R.drawable.ic_info, act.getString(R.string.wifi_enterprise_refused));
            openWifiSettings();
            return;
        }
        join.setVisibility(View.GONE);
        wireFocus();
        View restore = list.getChildCount() > 0 ? list.getChildAt(0) : toggle;
        if (restore != null) restore.requestFocus();
        pendingJoinSecure = true;
        connect(id, joinSsid, true);
    }

    @SuppressWarnings("deprecation")
    private void connect(int id, String ssid, boolean added) {
        if (added) savedCache = null;
        boolean enabled = false;
        boolean reconnected = false;
        if (wifi != null && id >= 0) {
            try {
                enabled = wifi.enableNetwork(id, true);
                if (enabled) reconnected = wifi.reconnect();
            } catch (RuntimeException ignored) {
            }
        }
        if (id < 0 || !enabled || !reconnected) {
            if (added && id >= 0 && wifi != null) {
                try {
                    wifi.removeNetwork(id);
                } catch (RuntimeException ignored) {
                }
            }
            pendingJoinSsid = null;
            pendingJoinId = -1;
            pendingJoinAdded = false;
            openWifiSettings();
            return;
        }
        pendingJoinSsid = ssid;
        pendingJoinId = id;
        pendingJoinAdded = added;
        status.setText(act.getString(R.string.connecting_to_ellipsis, ssid));
        host.hud(R.drawable.ic_wifi, act.getString(R.string.joining, ssid));
    }

    private void hideKeyboard() {
        Compat.keyboard(password, false);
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
