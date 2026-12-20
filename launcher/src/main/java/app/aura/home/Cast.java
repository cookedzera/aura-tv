package app.aura.home;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.VideoView;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * What a phone or computer sent over DLNA ({@link Renderer}), full screen: a video or a song through
 * Android's own player, or a photograph. The remote works as on any player: OK plays and pauses,
 * left and right skip ten seconds, Back stops. A slim bar shows what it is and how far along, and
 * fades while it plays. The sender's own play bar follows along.
 */
public class Cast extends Activity implements Renderer.Player {
    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(Ui.fit(base));
    }

    private static final long SKIP_MS = 10_000, BAR_MS = 3_500;

    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private VideoView video;
    private ImageView image;
    private LinearLayout bar;
    private TextView kicker, titleText, timeText;
    private HomeActivity.Meter progress;
    private MediaPlayer mp;
    private boolean prepared, photo, playWhenReady;
    /** Which load this is: a photograph still downloading for an earlier one is let go. */
    private int loadGen;
    /** The load the video view was last given: its player's word on anything earlier is let go. */
    private int videoGen;
    /** The video's way in when it's plain http from the home network ({@link LanRelay}); null otherwise. */
    private LanRelay relay;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (prepared && video != null) {
                try {
                    Renderer.posMs = video.getCurrentPosition();
                    Renderer.durMs = Math.max(0, video.getDuration());
                } catch (IllegalStateException ignored) {
                }
                showTime();
            }
            main.postDelayed(this, 500);
        }
    };
    private final Runnable hideBar = () -> bar.animate().alpha(0f).setDuration(400).start();

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_FULLSCREEN);
        Ui.init(this);
        root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        video = new VideoView(this);
        root.addView(video, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setVisibility(View.GONE);
        root.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        buildBar();
        root.setClickable(true);
        root.setOnClickListener(v -> {
            if (photo) {
                if (bar.getAlpha() > 0.5f) {
                    main.removeCallbacks(hideBar);
                    hideBar.run();
                } else {
                    showBar();
                    main.removeCallbacks(hideBar);
                    main.postDelayed(hideBar, BAR_MS);
                }
            } else if (bar.getAlpha() < 0.5f) {
                showBar();
                main.removeCallbacks(hideBar);
                if (isVideoPlaying()) main.postDelayed(hideBar, BAR_MS);
            } else {
                if (isVideoPlaying()) pause();
                else play();
            }
        });
        setContentView(root);
        video.setOnPreparedListener(m -> {
            if (videoGen != loadGen) return;
            mp = m;
            prepared = true;
            int dur = videoDuration();
            Renderer.durMs = dur;
            long seek = Renderer.pendingSeekMs;
            if (seek >= 0) {
                Renderer.pendingSeekMs = -1;
                long to = dur > 0 ? Math.max(0, Math.min(seek, Math.max(0, dur - 1000L))) : Math.min(Integer.MAX_VALUE, Math.max(0, seek));
                try {
                    video.seekTo((int) to);
                } catch (IllegalStateException ignored) {
                }
                Renderer.posMs = to;
            }
            if (playWhenReady) play();
            else Renderer.setState("STOPPED");
        });
        video.setOnCompletionListener(m -> {
            if (videoGen != loadGen) return;
            Renderer.posMs = Renderer.durMs;
            Renderer.setState("STOPPED");
            finish();
        });
        video.setOnErrorListener((m, what, extra) -> {
            if (videoGen != loadGen) return true;
            Trouble.note("CAST", "couldn't play " + Renderer.mime + " (" + what + ", " + extra + ")");
            fail(getString(R.string.this_cant_be_played_here));
            return true;
        });
        Renderer.player = this;
        load(true);
    }

    @Override
    protected void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        Renderer.player = this;
        load(true);
    }

    private void buildBar() {
        bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setPadding(Ui.dp(48), Ui.dp(26), Ui.dp(48), Ui.dp(30));
        GradientDrawable shade = new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, new int[]{0xCC000000, 0x00000000});
        bar.setBackground(shade);
        kicker = Ui.caps(this, 8f, 0xB3FFFFFF, 0.24f);
        bar.addView(kicker);
        titleText = Ui.text(this, 22, Ui.semibold, 0xFFFFFFFF);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = Ui.dp(6);
        bar.addView(titleText, tl);
        progress = new HomeActivity.Meter(this);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(3));
        pl.topMargin = Ui.dp(14);
        bar.addView(progress, pl);
        timeText = Ui.text(this, 10f, Ui.medium, 0xB3FFFFFF);
        LinearLayout.LayoutParams ml = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ml.topMargin = Ui.dp(8);
        bar.addView(timeText, ml);
        root.addView(bar, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
    }

    // ---- Renderer.Player (main thread) -------------------------------------------------------

    @Override
    public void load(boolean play) {
        final int gen = ++loadGen;
        main.removeCallbacks(hideBar);
        playWhenReady = play;
        prepared = false;
        mp = null;
        // what was playing stops now, not once the next is checked and ready to take its place
        try {
            video.stopPlayback();
        } catch (IllegalStateException ignored) {
        }
        closeRelay();
        Renderer.Media media = Renderer.mediaSnapshot();
        String uri = media.uri;
        photo = media.mime.startsWith("image/");
        boolean audio = media.mime.startsWith("audio/");
        kicker.setText(photo ? getString(R.string.photo_from_your_phone) : audio ? getString(R.string.playing_from_your_phone) : getString(R.string.cast_from_your_phone));
        titleText.setText(media.by.isEmpty() ? media.title : media.title + "  ·  " + media.by);
        timeText.setText("");
        progress.set(0f);
        showBar();
        if (photo) {
            video.setVisibility(View.GONE);
            image.setVisibility(View.VISIBLE);
            Renderer.setState("TRANSITIONING");
            final int w = getResources().getDisplayMetrics().widthPixels, h = getResources().getDisplayMetrics().heightPixels;
            new SafeThread(() -> {
                Bitmap b = fetch(uri, w, h);
                runOnUiThread(() -> {
                    if (isDestroyed() || gen != loadGen) return;
                    if (b == null) {
                        fail(getString(R.string.this_photo_couldnt_be_opened));
                        return;
                    }
                    image.setImageBitmap(b);
                    Renderer.setState("PLAYING");
                    main.postDelayed(hideBar, BAR_MS);
                });
            }, "cast-photo").start();
        } else {
            image.setImageDrawable(null);
            image.setVisibility(audio ? View.VISIBLE : View.GONE);
            video.setVisibility(View.VISIBLE);
            Renderer.setState("TRANSITIONING");
            // the same rule as for photos: the stream must come from somewhere other than the TV itself
            new SafeThread(() -> {
                final boolean ok = !pointsAtTv(uri);
                final LanRelay r = ok ? LanRelay.of(uri) : null;
                runOnUiThread(() -> {
                    if (isDestroyed() || gen != loadGen) {
                        if (r != null) r.close();
                        return;
                    }
                    if (ok) {
                        videoGen = gen;
                        relay = r;
                        video.setVideoURI(Uri.parse(r != null ? r.url() : uri));
                    } else {
                        fail(getString(R.string.this_cant_be_played_here));
                    }
                });
            }, "cast-check").start();
        }
    }

    /** Whether a URL uses a non-http(s) scheme or resolves to the TV itself or a link-local address. Off the main thread. */
    private static boolean pointsAtTv(String url) {
        try {
            URL u = new URL(url);
            if (!"http".equalsIgnoreCase(u.getProtocol()) && !"https".equalsIgnoreCase(u.getProtocol())) return true;
            String host = u.getHost();
            if (host == null || host.isEmpty()) return true;
            java.net.InetAddress at = java.net.InetAddress.getByName(host);
            return at.isLoopbackAddress() || at.isLinkLocalAddress() || at.isAnyLocalAddress();
        } catch (IOException | RuntimeException e) {
            return true;
        }
    }

    @Override
    public void play() {
        if (photo) {
            Renderer.setState("PLAYING");
            return;
        }
        if (!prepared) {
            playWhenReady = true;
            return;
        }
        try {
            video.start();
        } catch (IllegalStateException ignored) {
        }
        Renderer.setState("PLAYING");
        showBar();
        main.removeCallbacks(hideBar);
        main.postDelayed(hideBar, BAR_MS);
    }

    @Override
    public void pause() {
        if (isVideoPlaying()) {
            try {
                video.pause();
            } catch (IllegalStateException ignored) {
            }
        }
        playWhenReady = false;
        Renderer.setState("PAUSED_PLAYBACK");
        showBar();
        main.removeCallbacks(hideBar);
    }

    @Override
    public void stop() {
        Renderer.setState("STOPPED");
        finish();
    }

    @Override
    public void seek(long ms) {
        if (!prepared) {
            Renderer.pendingSeekMs = ms;
            Renderer.posMs = Math.max(0, ms);
            showTime();
            return;
        }
        int dur = videoDuration();
        long to = dur > 0 ? Math.max(0, Math.min(ms, Math.max(0, dur - 1000L))) : Math.min(Integer.MAX_VALUE, Math.max(0, ms));
        try {
            video.seekTo((int) to);
        } catch (IllegalStateException ignored) {
        }
        Renderer.posMs = to;
        showTime();
        showBar();
        main.removeCallbacks(hideBar);
        if (isVideoPlaying()) main.postDelayed(hideBar, BAR_MS);
        Renderer.changed();
    }

    private boolean isVideoPlaying() {
        if (!prepared || video == null) return false;
        try {
            return video.isPlaying();
        } catch (IllegalStateException ignored) {
            return false;
        }
    }

    private int videoDuration() {
        if (video == null) return 0;
        try {
            return Math.max(0, video.getDuration());
        } catch (IllegalStateException ignored) {
            return 0;
        }
    }

    private long videoPosition() {
        if (video == null) return Renderer.posMs;
        try {
            return video.getCurrentPosition();
        } catch (IllegalStateException ignored) {
            return Renderer.posMs;
        }
    }

    // ---- the remote --------------------------------------------------------------------------

    @Override
    public boolean onKeyDown(int code, KeyEvent e) {
        switch (code) {
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (isVideoPlaying()) pause();
                else play();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                play();
                return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                pause();
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                if (prepared) seek(videoPosition() - SKIP_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                if (prepared) seek(videoPosition() + SKIP_MS);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
                showBar();
                main.removeCallbacks(hideBar);
                if (isVideoPlaying() || photo) main.postDelayed(hideBar, BAR_MS);
                return true;
            case KeyEvent.KEYCODE_MEDIA_STOP:
                stop();
                return true;
            default:
                return super.onKeyDown(code, e);
        }
    }

    @Override
    public void onBackPressed() {
        stop();
    }

    @Override
    protected void onStart() {
        super.onStart();
        main.post(tick);
    }

    @Override
    protected void onStop() {
        super.onStop();
        main.removeCallbacks(tick);
        // another app took the screen: what was playing stops, as on any TV
        if (!isFinishing()) {
            Renderer.setState("STOPPED");
            finish();
        }
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        try {
            video.stopPlayback();
        } catch (IllegalStateException ignored) {
        }
        closeRelay();
        if (Renderer.player == this) Renderer.player = null;
        if (!"STOPPED".equals(Renderer.state) && !"NO_MEDIA_PRESENT".equals(Renderer.state)) Renderer.setState("STOPPED");
        super.onDestroy();
    }

    // ---- small things ------------------------------------------------------------------------

    private void showBar() {
        bar.animate().cancel();
        bar.setAlpha(1f);
    }

    private void showTime() {
        long pos = Renderer.posMs, dur = Renderer.durMs;
        timeText.setText(dur > 0 ? Renderer.clock(pos) + "  /  " + Renderer.clock(dur) : Renderer.clock(pos));
        progress.set(dur > 0 ? Math.min(1f, pos / (float) dur) : 0f);
    }

    private void closeRelay() {
        if (relay != null) relay.close();
        relay = null;
    }

    private void fail(String why) {
        kicker.setText(getString(R.string.couldnt_play));
        titleText.setText(why);
        showBar();
        Renderer.setState("STOPPED");
        // something new cast in the meantime keeps the screen
        final int gen = loadGen;
        main.postDelayed(() -> {
            if (gen == loadGen) finish();
        }, 4000);
    }

    /** A photograph from the network, decoded no larger than the screen. Off the main thread. */
    private static Bitmap fetch(String url, int w, int h) {
        HttpURLConnection c = null;
        LanRelay relay = null;
        try {
            // a picture from the network, never from the TV itself or a link-local address: a phone
            // could otherwise point the TV at services that only answer the TV
            if (pointsAtTv(url)) return null;
            // plain http from the home network comes through the TV's loopback, where Android allows it
            relay = LanRelay.of(url);
            c = (HttpURLConnection) new URL(relay != null ? relay.url() : url).openConnection();
            // and no redirect onto one
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            byte[] data;
            try (InputStream in = c.getInputStream()) {
                java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[32 * 1024];
                for (int n; (n = in.read(buf)) > 0; ) {
                    b.write(buf, 0, n);
                    if (b.size() > 40 << 20) return null;
                }
                data = b.toByteArray();
            }
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, o);
            int sample = 1;
            if (w > 0 && h > 0 && o.outWidth > 0 && o.outHeight > 0) {
                while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2;
            }
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(data, 0, data.length, o);
        } catch (Exception | OutOfMemoryError e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
            if (relay != null) relay.close();
        }
    }
}
