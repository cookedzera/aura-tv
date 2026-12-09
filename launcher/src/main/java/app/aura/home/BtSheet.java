package app.aura.home;

import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Bluetooth headphones and speakers without leaving Control Center: the radio on or off, your
 * paired audio devices with battery level when they report it, one OK to connect or disconnect,
 * and a shortcut to Android's pairing screen at the foot of the list.
 */
final class BtSheet extends GlassFrame {
    interface Host {
        void hud(int icon, String text);

        void openSettings(Intent intent);

        default void requestPermission(String permission, int code) { }
    }

    private static final int BLUE = 0xFF2F7BFF, AMBER = 0xFFFF9F0A;

    private final Context act;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object btLock = new Object();
    private volatile BluetoothAdapter bt;
    private final TextView status, toggleText;
    private final Pad toggle;
    private final LinearLayout list;
    private final GlassFrame.Hold hold;
    private final GlassFrame.Way way;
    /** Fading out: still on screen for a moment, but no longer open, and nothing in it takes the focus. */
    private volatile boolean closing;
    private final Runnable gone = () -> {
        closing = false;
        setVisibility(View.GONE);
    };
    private volatile BluetoothProfile a2dp;
    private volatile boolean a2dpBound;
    private volatile boolean released;
    private boolean listening;

    private final Runnable settle = this::rebuild;
    private final BroadcastReceiver changes = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            main.removeCallbacks(settle);
            main.postDelayed(settle, 150);
        }
    };

    BtSheet(Context a, Backdrop b, Host h) {
        super(a, b, 26, 0.5f);
        act = a;
        host = h;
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
        title.setText(act.getString(R.string.bluetooth));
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

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);
        scroll.setFadingEdgeLength(Ui.dp(18));
        scroll.setClipToPadding(false);
        scroll.setClipChildren(false);
        scroll.setPadding(Ui.dp(10), Ui.dp(8), Ui.dp(10), Ui.dp(8));
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setClipChildren(false);
        scroll.addView(list, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        sl.topMargin = Ui.dp(2);
        sl.leftMargin = sl.rightMargin = -Ui.dp(10);
        col.addView(scroll, sl);
        addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setVisibility(View.GONE);
        setContentDescription(act.getString(R.string.bluetooth));
        hold = new GlassFrame.Hold(this, () -> (list.getChildCount() > 0 ? list.getChildAt(0) : toggle).requestFocus());
        way = new GlassFrame.Way(this, GlassFrame.sheetAt(this));
    }

    private void ensureBluetooth() {
        if (released) return;
        synchronized (btLock) {
            if (bt == null) {
                try {
                    bt = BluetoothAdapter.getDefaultAdapter();
                } catch (RuntimeException ignored) {
                    return;
                }
            }
        }
        bindA2dp();
    }

    private static final class A2dpListener implements BluetoothProfile.ServiceListener {
        private final java.lang.ref.WeakReference<BtSheet> ref;
        private final BluetoothAdapter adapter;

        A2dpListener(BtSheet sheet, BluetoothAdapter adapter) {
            this.ref = new java.lang.ref.WeakReference<>(sheet);
            this.adapter = adapter;
        }

        @Override
        public void onServiceConnected(int profile, BluetoothProfile proxy) {
            BtSheet s = ref.get();
            if (s == null) {
                closeProxy(adapter, proxy);
                return;
            }
            boolean open;
            synchronized (s.btLock) {
                if (s.released) {
                    closeProxy(adapter, proxy);
                    return;
                }
                s.a2dp = proxy;
                open = s.isOpen();
            }
            if (open) s.main.post(s.settle);
        }

        @Override
        public void onServiceDisconnected(int profile) {
            BtSheet s = ref.get();
            if (s == null) return;
            BluetoothProfile old;
            synchronized (s.btLock) {
                old = s.a2dp;
                s.a2dp = null;
                s.a2dpBound = false;
            }
            closeProxy(adapter, old);
        }

        private static void closeProxy(BluetoothAdapter adapter, BluetoothProfile proxy) {
            if (adapter == null || proxy == null) return;
            try {
                adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void bindA2dp() {
        final BluetoothAdapter adapter;
        synchronized (btLock) {
            adapter = bt;
            if (released || adapter == null || a2dp != null || a2dpBound) return;
            if (Build.VERSION.SDK_INT >= 31 && !Compat.granted(act, "android.permission.BLUETOOTH_CONNECT")) return;
            a2dpBound = true;
        }
        try {
            boolean ok = adapter.getProfileProxy(act.getApplicationContext(), new A2dpListener(this, adapter), BluetoothProfile.A2DP);
            if (!ok) {
                synchronized (btLock) {
                    a2dpBound = false;
                }
            }
        } catch (RuntimeException ignored) {
            synchronized (btLock) {
                a2dpBound = false;
            }
        }
    }

    private boolean btEnabled() {
        BluetoothAdapter adapter = bt;
        if (adapter == null) return false;
        try {
            return adapter.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    boolean isOpen() {
        return getVisibility() == View.VISIBLE && !closing;
    }

    void open() {
        closing = false;
        ensureBluetooth();
        setDescendantFocusability(FOCUS_BEFORE_DESCENDANTS);
        setVisibility(View.VISIBLE);
        if (Build.VERSION.SDK_INT >= 31 && !Compat.granted(act, "android.permission.BLUETOOTH_CONNECT")) {
            host.requestPermission("android.permission.BLUETOOTH_CONNECT", 8);
        }
        if (!listening) {
            IntentFilter f = new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED);
            f.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
            f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
            f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
            f.addAction("android.bluetooth.device.action.BATTERY_LEVEL_CHANGED");
            try {
                act.registerReceiver(changes, f);
                listening = true;
            } catch (RuntimeException ignored) {
            }
        }
        rebuild();
        way.in(Ui.LOW_SHEET_IN, null);
        hold.start();
        announceForAccessibility(getContentDescription());
    }

    /** Bluetooth connect was just allowed: bind A2DP if still unbound, then read paired devices again. */
    void granted() {
        // bindA2dp skips a binding already on its way, so a grant mid-bind can't open a second proxy
        if (a2dp == null) ensureBluetooth();
        if (isOpen()) rebuild();
    }

    void close() {
        main.removeCallbacks(settle);
        if (listening) {
            listening = false;
            try {
                act.unregisterReceiver(changes);
            } catch (RuntimeException ignored) {
            }
        }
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
        main.removeCallbacks(settle);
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

    void release() {
        close();
        BluetoothAdapter adapter;
        BluetoothProfile proxy;
        synchronized (btLock) {
            released = true;
            adapter = bt;
            proxy = a2dp;
            a2dp = null;
            a2dpBound = false;
        }
        main.removeCallbacksAndMessages(null);
        if (adapter != null && proxy != null) {
            try {
                adapter.closeProfileProxy(BluetoothProfile.A2DP, proxy);
            } catch (RuntimeException ignored) {
            }
        }
    }

    /** The connected headphones' name for the Control Center caption, or "Bluetooth" when none is connected. */
    String connectedName() {
        ensureBluetooth();
        BluetoothAdapter adapter = bt;
        if (adapter == null || !btEnabled()) return act.getString(R.string.bluetooth_off);
        try {
            BluetoothProfile proxy = a2dp;
            if (proxy != null) {
                List<BluetoothDevice> connected = proxy.getConnectedDevices();
                if (connected != null) {
                    for (BluetoothDevice d : connected) {
                        if (d == null) continue;
                        String n = d.getName();
                        if (n != null && !n.isEmpty()) return n;
                    }
                }
                return act.getString(R.string.bluetooth);
            }
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded != null) {
                for (BluetoothDevice d : bonded) {
                    if (d != null && isAudio(d) && isConnected(d)) {
                        String n = d.getName();
                        if (n != null && !n.isEmpty()) return n;
                    }
                }
            }
        } catch (RuntimeException ignored) {
        }
        return act.getString(R.string.bluetooth);
    }

    /** Headphones, speakers and receivers; never the TV's own Bluetooth remote, keyboard or gamepad. */
    private static boolean isAudio(BluetoothDevice b) {
        try {
            BluetoothClass bc = b.getBluetoothClass();
            if (bc == null) return false;
            int major = bc.getMajorDeviceClass();
            if (major == BluetoothClass.Device.Major.PERIPHERAL) return false;
            if (major == BluetoothClass.Device.Major.AUDIO_VIDEO) return true;
            if (b.getType() == BluetoothDevice.DEVICE_TYPE_LE) return false;
            return bc.hasService(BluetoothClass.Service.RENDER)
                    || bc.hasService(BluetoothClass.Service.AUDIO);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static final class Dev {
        BluetoothDevice raw;
        String name, addr;
        boolean connected, connecting, audio;
        int battery = -1;
        int deviceClass;
    }

    private void rebuild() {
        boolean needPerm = Build.VERSION.SDK_INT >= 31 && !Compat.granted(act, "android.permission.BLUETOOTH_CONNECT");
        boolean on = btEnabled();
        toggle.plainColor = on ? BLUE : 0x26FFFFFF;
        toggleText.setText(on ? act.getString(R.string.on) : act.getString(R.string.off));
        toggle.invalidate();

        List<Dev> devs = new ArrayList<>();
        Dev active = null;
        BluetoothAdapter adapter = bt;
        if (on && !needPerm && adapter != null) {
            try {
                Set<BluetoothDevice> bonded = adapter.getBondedDevices();
                if (bonded != null) {
                    BluetoothProfile proxy = a2dp;
                    for (BluetoothDevice b : bonded) {
                        if (b == null) continue;
                        int st = proxy != null ? proxy.getConnectionState(b) : BluetoothProfile.STATE_DISCONNECTED;
                        boolean a2dpConn = st == BluetoothProfile.STATE_CONNECTED, a2dpWait = st == BluetoothProfile.STATE_CONNECTING;
                        if (!a2dpConn && !a2dpWait && !isAudio(b)) continue;
                        Dev d = new Dev();
                        d.raw = b;
                        d.addr = b.getAddress();
                        String n = b.getName();
                        d.name = n != null && !n.isEmpty() ? n : (d.addr != null ? d.addr : "");
                        d.connected = proxy != null ? a2dpConn : isConnected(b);
                        d.connecting = a2dpWait;
                        d.audio = true;
                        d.battery = batteryLevel(b);
                        BluetoothClass bc = b.getBluetoothClass();
                        d.deviceClass = bc != null ? bc.getDeviceClass() : 0;
                        if (d.connected && active == null) active = d;
                        devs.add(d);
                    }
                }
            } catch (RuntimeException ignored) {
            }
        }
        Collections.sort(devs, (x, y) -> {
            if (x.connected != y.connected) return x.connected ? -1 : 1;
            if (x.connecting != y.connecting) return x.connecting ? -1 : 1;
            if (x.audio != y.audio) return x.audio ? -1 : 1;
            return x.name.compareToIgnoreCase(y.name);
        });

        if (needPerm) status.setText(act.getString(R.string.bt_permission_needed));
        else if (!on) status.setText(act.getString(R.string.off));
        else if (active != null) status.setText(act.getString(R.string.connected_to, active.name) + (active.battery >= 0 ? "  ·  " + active.battery + "%" : ""));
        else status.setText(devs.isEmpty() ? act.getString(R.string.no_paired_devices) : act.getString(R.string.ready_to_connect));

        View focused = list.findFocus();
        String keep = focused != null && focused.getParent() == list ? (String) focused.getTag() : null;
        list.removeAllViews();
        if (needPerm) {
            Pad allowRow = action(act.getString(R.string.bt_allow), "", false, false,
                    () -> host.requestPermission("android.permission.BLUETOOTH_CONNECT", 8));
            allowRow.setTag("action:bt_allow");
            list.addView(allowRow, rowParams());
        } else {
            for (Dev d : devs) list.addView(row(d), rowParams());
        }
        if (on || needPerm) {
            list.addView(action(act.getString(R.string.pair_new_device), "", false, true, this::openBtSettings), rowParams());
        }

        wireFocus();

        boolean kept = false;
        if (keep != null) {
            for (int i = 0; i < list.getChildCount(); i++) {
                if (keep.equals(list.getChildAt(i).getTag())) kept = list.getChildAt(i).requestFocus();
            }
        }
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
        toggle.setNextFocusLeftId(toggle.getId());
        toggle.setNextFocusRightId(toggle.getId());
        toggle.setNextFocusUpId(toggle.getId());
        toggle.setNextFocusDownId(count > 0 ? list.getChildAt(0).getId() : toggle.getId());
        for (int i = 0; i < count; i++) {
            View v = list.getChildAt(i);
            int self = v.getId();
            v.setNextFocusLeftId(self);
            v.setNextFocusRightId(self);
            v.setNextFocusUpId(i == 0 ? toggle.getId() : list.getChildAt(i - 1).getId());
            v.setNextFocusDownId(i == count - 1 ? self : list.getChildAt(i + 1).getId());
        }
    }

    private void openBtSettings() {
        host.hud(R.drawable.ic_bluetooth, act.getString(R.string.bt_opening_settings));
        host.openSettings(settingsIntent(act));
    }

    /**
     * Bluetooth settings on this TV: Android's standard Bluetooth page, else Android TV's own
     * "Add accessory" screen (many TVs omit ACTION_BLUETOOTH_SETTINGS), else Settings.
     */
    static Intent settingsIntent(Context c) {
        Intent btSettings = new Intent(Settings.ACTION_BLUETOOTH_SETTINGS);
        if (Compat.resolvesAllowed(c, btSettings)) return btSettings;
        Intent addAccessory = new Intent().setClassName("com.android.tv.settings",
                "com.android.tv.settings.accessories.AddAccessoryActivity");
        if (Compat.resolvesAllowed(c, addAccessory)) {
            return addAccessory;
        }
        return new Intent(Settings.ACTION_SETTINGS);
    }

    private static LinearLayout.LayoutParams rowParams() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(40));
        p.topMargin = Ui.dp(5);
        return p;
    }

    private String deviceTag(Dev d) {
        if (d.connected) return act.getString(R.string.connected_caps) + (d.battery >= 0 ? "  ·  " + d.battery + "%" : "");
        if (d.connecting) return act.getString(R.string.connecting_2);
        int dc = d.deviceClass;
        if (dc == BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES
                || dc == BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET
                || dc == BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE) {
            return act.getString(R.string.bt_headphones);
        }
        if (dc == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER
                || dc == BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO
                || dc == BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO
                || dc == BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO) {
            return act.getString(R.string.bt_speaker);
        }
        return act.getString(R.string.bt_ready);
    }

    private Pad row(Dev d) {
        Pad p = new Pad(act, null, 14, 0f);
        p.plainColor = d.connected ? 0x2630D158 : 0x14FFFFFF;
        p.edgeLight = false;
        p.row = true;
        p.setTag(d.addr);
        LinearLayout r = new LinearLayout(act);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(12), 0, Ui.dp(12), 0);
        r.addView(p.tint(ControlCenter.icon(act, R.drawable.ic_bluetooth), d.connected ? 1f : 0.75f),
                new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(16)));
        TextView name = p.tint(Ui.text(act, 13, Ui.semibold, 0xFFFFFFFF), 1f);
        name.setText(d.name);
        name.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nl.leftMargin = Ui.dp(10);
        r.addView(name, nl);

        boolean lowBat = d.battery >= 0 && d.battery <= 20;
        if (d.battery >= 0) {
            BatteryBar bar = p.tint(new BatteryBar(act, p, d.battery, lowBat), 1f);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(Ui.dp(16), Ui.dp(9));
            bl.leftMargin = Ui.dp(8);
            bl.rightMargin = Ui.dp(6);
            r.addView(bar, bl);
        }
        String tag = deviceTag(d);
        TextView t = Ui.caps(act, 6.5f, lowBat ? AMBER : 0xFFFFFFFF, 0.2f);
        t.setShadowLayer(0, 0, 0, 0);
        t.setText(tag);
        if (lowBat) {
            p.fillListener = f -> t.setTextColor(Ui.mix(AMBER, 0xFFB25900, f));
        } else {
            p.tint(t, d.connected ? 1f : 0.6f);
        }
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (d.battery < 0) tl.leftMargin = Ui.dp(8);
        r.addView(t, tl);
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onClick = () -> choose(d);
        return p;
    }

    private Pad action(String label, String tag, boolean live, boolean chevron, Runnable run) {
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
        if (chevron) {
            ImageView chev = p.tint(ControlCenter.icon(act, R.drawable.ic_chevron), 0.55f);
            LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(Ui.dp(14), Ui.dp(14));
            cl.leftMargin = Ui.dp(6);
            r.addView(chev, cl);
        }
        p.addView(r, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        p.onClick = run;
        return p;
    }

    @SuppressWarnings("deprecation")
    private void flip() {
        ensureBluetooth();
        BluetoothAdapter adapter = bt;
        if (adapter == null) return;
        try {
            boolean on = !adapter.isEnabled();
            boolean ok = on ? adapter.enable() : adapter.disable();
            if (!ok) {
                openBtSettings();
                return;
            }
            status.setText(on ? act.getString(R.string.turning_on) : act.getString(R.string.turning_off));
        } catch (RuntimeException e) {
            openBtSettings();
        }
    }

    private void choose(Dev d) {
        BluetoothProfile proxy = a2dp;
        if (proxy != null) {
            try {
                String method = d.connected ? "disconnect" : "connect";
                Object ok = proxy.getClass().getMethod(method, BluetoothDevice.class).invoke(proxy, d.raw);
                if (Boolean.TRUE.equals(ok)) {
                    status.setText(act.getString(d.connected ? R.string.disconnecting_ellipsis : R.string.connecting_to_ellipsis, d.name));
                    host.hud(R.drawable.ic_bluetooth, act.getString(d.connected ? R.string.disconnecting : R.string.connecting_to, d.name));
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        openBtSettings();
    }

    static boolean isConnected(BluetoothDevice d) {
        try {
            Object r = BluetoothDevice.class.getMethod("isConnected").invoke(d);
            return Boolean.TRUE.equals(r);
        } catch (Throwable e) {
            return false;
        }
    }

    /**
     * Connected remotes, controllers and headphones running low (20% or less), as {name, level,
     * address}: Android knows each one's battery (the same reading its own Bluetooth settings show)
     * but no app is told. Off the main thread.
     */
    static java.util.List<String[]> lowBatteries(android.content.Context c) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        try {
            BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
            if (a == null || !a.isEnabled()) return out;
            Set<BluetoothDevice> bonded = a.getBondedDevices();
            if (bonded == null) return out;
            for (BluetoothDevice d : bonded) {
                if (d == null || !isConnected(d)) continue;
                int level = batteryLevel(d);
                if (level <= 0 || level > 20) continue;
                String rawName = d.getName();
                String name = rawName != null && !rawName.trim().isEmpty() ? rawName.trim() : c.getString(R.string.your_remote);
                out.add(new String[]{name, String.valueOf(level), d.getAddress()});
            }
        } catch (RuntimeException ignored) {
            // no Bluetooth to ask, or not allowed to: nothing to say
        }
        return out;
    }

    static int batteryLevel(BluetoothDevice d) {
        try {
            Object r = BluetoothDevice.class.getMethod("getBatteryLevel").invoke(d);
            if (r instanceof Integer) {
                int v = (Integer) r;
                if (v >= 0 && v <= 100) return v;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /** Miniature Canvas vector battery bar: warm amber when <= 20%, row content colour otherwise. */
    private static final class BatteryBar extends View {
        private final Pad host;
        private final int level;
        private final boolean low;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF box = new RectF();

        BatteryBar(Context c, Pad host, int level, boolean low) {
            super(c);
            this.host = host;
            this.level = Math.max(0, Math.min(100, level));
            this.low = low;
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight();
            float sw = Math.max(1f, Ui.dpf(1f));
            float nubW = Ui.dpf(1.6f), gap = Ui.dpf(0.8f);
            float bw = w - nubW - gap;
            int col = low ? Ui.mix(AMBER, 0xFFB25900, host.highlight) : host.content(0.85f);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(sw);
            p.setColor(col);
            float half = sw / 2f;
            box.set(half, half, bw - half, h - half);
            float rad = Ui.dpf(1.8f);
            c.drawRoundRect(box, rad, rad, p);
            p.setStyle(Paint.Style.FILL);
            float nubH = h * 0.44f;
            box.set(bw + gap, (h - nubH) / 2f, w, (h + nubH) / 2f);
            c.drawRoundRect(box, Ui.dpf(0.8f), Ui.dpf(0.8f), p);
            float inset = sw + Ui.dpf(0.9f);
            float innerW = Math.max(0f, bw - inset * 2f);
            float fillW = Math.max(Ui.dpf(1.4f), innerW * (level / 100f));
            box.set(inset, inset, inset + Math.min(innerW, fillW), h - inset);
            c.drawRoundRect(box, Ui.dpf(0.9f), Ui.dpf(0.9f), p);
        }
    }
}
