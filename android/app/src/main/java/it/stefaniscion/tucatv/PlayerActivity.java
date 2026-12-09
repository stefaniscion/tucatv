package it.stefaniscion.tucatv;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.*;
import android.util.Rational;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import org.json.*;
import org.videolan.libvlc.*;
import org.videolan.libvlc.interfaces.IMedia;
import org.videolan.libvlc.util.VLCVideoLayout;

public class PlayerActivity extends Activity {

    private static java.lang.ref.WeakReference<PlayerActivity> current = new java.lang.ref.WeakReference<>(null);

    static void dismissSystemPip() {
        PlayerActivity activity = current.get();
        if (Build.VERSION.SDK_INT >= 26 && activity != null && activity.isInPictureInPictureMode()) activity.finish();
    }

    private String language;

    private String tr(String key) {
        return I18n.text(this, key);
    }

    private PlaybackService service;
    private boolean bound, attached, visible;
    private VLCVideoLayout video;
    private MediaPlayer player;
    private TextView status, title, time;
    private Button pause;
    private SeekBar seek;
    private Button rewind, forward;
    private Button previous, next;
    private LinearLayout overlay;
    private FrameLayout root;
    private boolean seeking, failed, pipSession, returningToCatalogue;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final int orange = Color.rgb(255, 138, 36);

    private int dp(int n) {
        return (int) (n * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable controlShape(int color, boolean focused) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(24));
        if (focused) shape.setStroke(dp(2), orange);
        return shape;
    }

    private void applyImmersiveMode() {
        // The legacy flags are still supported on current Android versions and
        // do not require the DecorView-backed insets API. Some Google TV
        // firmware exposes API 30+ before that controller exists in onCreate.
        getWindow()
            .getDecorView()
            .setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION |
                    View.SYSTEM_UI_FLAG_FULLSCREEN |
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            );
    }

    private void restoreFullscreenLayout() {
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode()) return;
        applyImmersiveMode();
        if (root == null) return;
        root.post(() -> {
            root.requestLayout();
            root.invalidate();
            if (video != null) {
                video.requestLayout();
                video.invalidate();
            }
        });
    }

    private Button button(String label, Runnable action) {
        Button b = new Button(this);
        b.setText(tr(label));
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setAllCaps(false);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setGravity(Gravity.CENTER);
        b.setStateListAnimator(null);
        b.setShadowLayer(dp(3), 0, dp(1), Color.BLACK);
        StateListDrawable outline = new StateListDrawable();
        outline.addState(new int[] { android.R.attr.state_focused }, controlShape(0x492b231b, true));
        outline.addState(new int[] {}, controlShape(Color.TRANSPARENT, false));
        b.setBackground(
            new RippleDrawable(ColorStateList.valueOf(0x44ffffff), outline, controlShape(Color.WHITE, false))
        );
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(48), dp(48));
        lp.setMargins(dp(3), 0, dp(3), 0);
        b.setLayoutParams(lp);
        b.setOnClickListener(v -> {
            action.run();
            wake();
        });
        b.setOnFocusChangeListener((v, focus) -> {
            if (focus) wake();
        });
        return b;
    }

    private final Runnable hide = () -> {
        if (player != null && player.isPlaying() && !seeking && !failed) overlay.setVisibility(View.GONE);
    };

    private void wake() {
        if (Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode()) return;
        overlay.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hide);
        handler.postDelayed(hide, 5000);
    }

    private String stamp(long ms) {
        long sec = Math.max(0, ms / 1000);
        return String.format(java.util.Locale.ROOT, "%d:%02d", sec / 60, sec % 60);
    }

    private final Runnable update = new Runnable() {
        public void run() {
            if (player != null) {
                long length = player.getLength(),
                    position = player.getTime();
                boolean canSeek = length > 0 && position >= 0 && player.isSeekable();
                seek.setVisibility(canSeek ? View.VISIBLE : View.GONE);
                showJump(rewind, canSeek && position > 0);
                showJump(forward, canSeek && position < length);
                if (!seeking && canSeek) seek.setProgress((int) ((1000 * position) / length));
                time.setVisibility(canSeek ? View.VISIBLE : View.GONE);
                if (canSeek) time.setText(stamp(position) + " / " + stamp(length));
                pause.setText(player.isPlaying() ? "Ⅱ" : "▶");
                pause.setContentDescription(tr(player.isPlaying() ? "Pause" : "Play"));
                previous.setVisibility(service != null && service.canChange(-1) ? View.VISIBLE : View.GONE);
                next.setVisibility(service != null && service.canChange(1) ? View.VISIBLE : View.GONE);
                handler.postDelayed(this, 700);
            }
        }
    };

    private void showJump(Button button, boolean available) {
        if (!available && button.hasFocus()) pause.requestFocus();
        button.setVisibility(available ? View.VISIBLE : View.INVISIBLE);
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        current = new java.lang.ref.WeakReference<>(this);
        language = I18n.language(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        applyImmersiveMode();
        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        video = new VLCVideoLayout(this);
        root.addView(video, new FrameLayout.LayoutParams(-1, -1));
        video.setOnClickListener(v -> {
            if (overlay.getVisibility() == View.VISIBLE) overlay.setVisibility(View.GONE);
            else wake();
        });
        overlay = new LinearLayout(this);
        overlay.setOrientation(LinearLayout.VERTICAL);
        overlay.setPadding(dp(16), dp(20), dp(16), dp(20));
        overlay.setBackground(
            new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[] {
                0xdd000000,
                0x00000000,
                0xee000000,
            })
        );
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Button back = button("←", this::returnToCatalogue);
        back.setTextSize(24);
        back.setContentDescription(tr("Back to channels"));
        top.addView(back);
        title = new TextView(this);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        title.setTextSize(19);
        title.setShadowLayer(dp(3), 0, dp(1), Color.BLACK);
        title.setMaxLines(2);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        Button more = button("⋯", () -> showOptions(top.getChildAt(top.getChildCount() - 1)));
        more.setTextSize(25);
        more.setContentDescription(tr("Player settings"));
        top.addView(more);
        overlay.addView(top);
        overlay.addView(new Space(this), new LinearLayout.LayoutParams(1, 0, 1));
        LinearLayout transport = new LinearLayout(this);
        transport.setGravity(Gravity.CENTER);
        rewind = button("↶ 15", () -> jump(-15000));
        rewind.setContentDescription(tr("Back 15 seconds"));
        forward = button("15 ↷", () -> jump(15000));
        forward.setContentDescription(tr("Forward 15 seconds"));
        pause = button("Ⅱ", this::toggle);
        pause.setTextSize(34);
        pause.setContentDescription(tr("Play"));
        rewind.setVisibility(View.INVISIBLE);
        forward.setVisibility(View.INVISIBLE);
        transport.addView(rewind);
        transport.addView(pause);
        transport.addView(forward);
        overlay.addView(transport);
        overlay.addView(new Space(this), new LinearLayout.LayoutParams(1, 0, 1));
        status = new TextView(this);
        status.setTextColor(0xffbbbbbb);
        status.setTextSize(12);
        status.setPadding(0, dp(8), 0, dp(12));
        overlay.addView(status);
        seek = new SeekBar(this);
        seek.setMax(1000);
        seek.setProgressTintList(android.content.res.ColorStateList.valueOf(orange));
        seek.setThumbTintList(android.content.res.ColorStateList.valueOf(orange));
        seek.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
                public void onProgressChanged(SeekBar b, int p, boolean user) {
                    if (user && player != null && player.isSeekable()) player.setPosition(p / 1000f);
                }

                public void onStartTrackingTouch(SeekBar b) {
                    seeking = true;
                    wake();
                }

                public void onStopTrackingTouch(SeekBar b) {
                    seeking = false;
                    wake();
                }
            }
        );
        overlay.addView(seek);
        seek.setVisibility(View.GONE);
        time = new TextView(this);
        time.setTextColor(0xffdedede);
        time.setGravity(Gravity.END);
        time.setVisibility(View.GONE);
        overlay.addView(time);
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        previous = button("|◀", () -> change(-1));
        previous.setContentDescription(tr("Previous channel"));
        previous.setVisibility(View.GONE);
        next = button("▶|", () -> change(1));
        next.setContentDescription(tr("Next channel"));
        next.setVisibility(View.GONE);
        Button audio = button("♪", () -> tracks(false));
        audio.setTextSize(22);
        audio.setContentDescription(tr("Audio track"));
        Button captions = button("CC", () -> tracks(true));
        captions.setContentDescription(tr("Subtitles"));
        controls.addView(previous);
        controls.addView(audio);
        controls.addView(captions);
        controls.addView(next);
        overlay.addView(controls);
        setContentView(root);
        Intent playback = new Intent(this, PlaybackService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(playback);
        else startService(playback);
        bindService(playback, connection, BIND_AUTO_CREATE);
        pause.requestFocus();
    }

    private final ServiceConnection connection = new ServiceConnection() {
        public void onServiceConnected(ComponentName name, IBinder binder) {
            service = ((PlaybackService.LocalBinder) binder).getService();
            bound = true;
            player = service.player;
            attachVideo();
            service.uiListener = event ->
                runOnUiThread(() -> {
                    if (player == null) return;
                    title.setText(service.title);
                    status.setText(tr(service.status));
                    failed = event.type == MediaPlayer.Event.EncounteredError;
                    if (event.type == MediaPlayer.Event.Playing) wake();
                    if (
                        event.type == MediaPlayer.Event.Playing ||
                        event.type == MediaPlayer.Event.Paused ||
                        event.type == MediaPlayer.Event.EndReached ||
                        event.type == MediaPlayer.Event.Vout
                    ) updatePip();
                });
            if (getIntent().hasExtra("url")) {
                service.setSource(
                    getIntent().getStringExtra("queueHandle"),
                    getIntent().getStringExtra("playlistId"),
                    getIntent().getIntExtra("index", 0),
                    getIntent().getBooleanExtra("vod", false),
                    getIntent().getLongExtra("resumeMs", 0)
                );
                getIntent().removeExtra("url");
            }
            title.setText(service.title);
            status.setText(tr(service.status));
            handler.removeCallbacks(update);
            handler.post(update);
            updatePip();
        }

        public void onServiceDisconnected(ComponentName name) {
            player = null;
            service = null;
            bound = false;
            attached = false;
        }
    };

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (service != null && intent.hasExtra("url")) {
            service.setSource(
                intent.getStringExtra("queueHandle"),
                intent.getStringExtra("playlistId"),
                intent.getIntExtra("index", 0),
                intent.getBooleanExtra("vod", false),
                intent.getLongExtra("resumeMs", 0)
            );
            intent.removeExtra("url");
        }
    }

    private static SurfaceView surfaceIn(View view) {
        if (view instanceof SurfaceView) return (SurfaceView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                SurfaceView surface = surfaceIn(group.getChildAt(i));
                if (surface != null) return surface;
            }
        }
        return null;
    }

    private static void keepAttachedSurface(View view) {
        SurfaceView surface = surfaceIn(view);
        if (Build.VERSION.SDK_INT >= 34 && surface != null) surface.setSurfaceLifecycle(
            SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT
        );
    }

    private void attachVideo() {
        if (player != null && !attached && visible) {
            player.attachViews(video, null, false, false);
            attached = true;
            keepAttachedSurface(video);
            player.setVideoTrackEnabled(true);
        }
    }

    private void detachVideo() {
        if (player != null && attached) {
            player.setVideoTrackEnabled(false);
            player.detachViews();
            attached = false;
        }
    }

    private void toggle() {
        if (service != null) {
            service.toggle();
            updatePip();
        }
    }

    private void change(int step) {
        if (service != null) {
            service.change(step);
            title.setText(service.title);
        }
    }

    private void showOptions(View anchor) {
        PopupMenu options = new PopupMenu(this, anchor);
        options.getMenu().add(0, 1, 0, tr("Retry"));
        options.getMenu().add(0, 2, 0, tr("Fit"));
        if (supportsSystemPip()) options.getMenu().add(0, 3, 0, "PiP");
        options.getMenu().add(0, 4, 0, tr("Stop playback"));
        options.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1:
                    open();
                    break;
                case 2:
                    if (player != null) player.setVideoScale(
                        player.getVideoScale() == MediaPlayer.ScaleType.SURFACE_BEST_FIT
                            ? MediaPlayer.ScaleType.SURFACE_FILL
                            : MediaPlayer.ScaleType.SURFACE_BEST_FIT
                    );
                    break;
                case 3:
                    pip();
                    break;
                case 4:
                    if (service != null) service.stopPlayback();
                    finish();
                    break;
                default:
                    return false;
            }
            return true;
        });
        options.show();
    }

    private void open() {
        if (service != null) service.open();
    }

    private boolean supportsSystemPip() {
        if (Build.VERSION.SDK_INT < 26) return false;
        int deviceType = getResources().getConfiguration().uiMode & Configuration.UI_MODE_TYPE_MASK;
        return (
            deviceType != Configuration.UI_MODE_TYPE_TELEVISION &&
            !getPackageManager().hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
            getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        );
    }

    private PictureInPictureParams pipParams() {
        double ratio = 16.0 / 9;
        IMedia.VideoTrack track = player == null ? null : player.getCurrentVideoTrack();
        if (track != null && track.width > 0 && track.height > 0) {
            ratio = (double) track.width / track.height;
            if (track.sarNum > 0 && track.sarDen > 0) ratio *= (double) track.sarNum / track.sarDen;
        }
        // Android constrains regular PiP window aspect ratios.
        Rational aspect =
            ratio <= 1 / 2.39
                ? new Rational(100, 239)
                : ratio >= 2.39
                  ? new Rational(239, 100)
                  : new Rational(Math.max(4185, (int) Math.round(ratio * 10000)), 10000);
        PictureInPictureParams.Builder params = new PictureInPictureParams.Builder().setAspectRatio(aspect);
        Rect bounds = new Rect();
        if (
            !isInPictureInPictureMode() && video != null && video.getGlobalVisibleRect(bounds)
        ) params.setSourceRectHint(bounds);
        if (Build.VERSION.SDK_INT >= 31) params
            .setAutoEnterEnabled(player != null && player.isPlaying())
            .setSeamlessResizeEnabled(true);
        return params.build();
    }

    private void updatePip() {
        if (Build.VERSION.SDK_INT < 26 || !supportsSystemPip()) return;
        try {
            setPictureInPictureParams(pipParams());
        } catch (IllegalStateException | IllegalArgumentException | SecurityException unavailable) {
            android.util.Log.d("TucaTV", "Unable to update system PiP parameters", unavailable);
        }
    }

    private boolean trySystemPip() {
        if (
            Build.VERSION.SDK_INT < 26 || !supportsSystemPip() || !attached || service == null || !service.hasSession()
        ) return false;
        if (isInPictureInPictureMode()) return true;
        try {
            boolean entered = enterPictureInPictureMode(pipParams());
            if (entered) pipSession = true;
            return entered;
        } catch (IllegalStateException | IllegalArgumentException | SecurityException unavailable) {
            return false;
        }
    }

    private void pip() {
        if (!trySystemPip()) status.setText(tr("Picture-in-Picture unavailable: audio continues in the background."));
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT < 31 && player != null && player.isPlaying()) trySystemPip();
    }

    @Override
    public void onPictureInPictureModeChanged(boolean inPip, Configuration config) {
        super.onPictureInPictureModeChanged(inPip, config);
        if (inPip) pipSession = true;
        overlay.setVisibility(inPip ? View.GONE : View.VISIBLE);
        if (!inPip) {
            restoreFullscreenLayout();
            wake();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        restoreFullscreenLayout();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && !(Build.VERSION.SDK_INT >= 26 && isInPictureInPictureMode())) restoreFullscreenLayout();
    }

    private void tracks(boolean subtitles) {
        if (player == null) return;
        MediaPlayer.TrackDescription[] entries = subtitles ? player.getSpuTracks() : player.getAudioTracks();
        if (entries == null || entries.length == 0) {
            status.setText(subtitles ? tr("No subtitles available") : tr("No audio tracks available"));
            return;
        }
        handler.removeCallbacks(hide);
        String[] names = new String[entries.length];
        for (int i = 0; i < entries.length; i++) names[i] = entries[i].name;
        new AlertDialog.Builder(this)
            .setTitle(subtitles ? tr("Subtitles") : tr("Audio track"))
            .setItems(names, (d, n) -> {
                if (subtitles) player.setSpuTrack(entries[n].id);
                else player.setAudioTrack(entries[n].id);
            })
            .setOnDismissListener(d -> wake())
            .show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (
                e.getKeyCode() == KeyEvent.KEYCODE_MEDIA_REWIND || e.getKeyCode() == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            ) {
                jump(e.getKeyCode() == KeyEvent.KEYCODE_MEDIA_REWIND ? -15000 : 15000);
                wake();
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                toggle();
                wake();
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_CHANNEL_UP) {
                change(1);
                return true;
            }
            if (e.getKeyCode() == KeyEvent.KEYCODE_CHANNEL_DOWN) {
                change(-1);
                return true;
            }
            if (e.getKeyCode() >= KeyEvent.KEYCODE_DPAD_UP && e.getKeyCode() <= KeyEvent.KEYCODE_DPAD_CENTER) {
                if (overlay.getVisibility() != View.VISIBLE) {
                    wake();
                    pause.requestFocus();
                    return true;
                }
                wake();
            }
        }
        return super.dispatchKeyEvent(e);
    }

    private void jump(long delta) {
        if (player != null && player.isSeekable() && player.getLength() > 0) player.setTime(
            Math.max(0, Math.min(player.getLength(), player.getTime() + delta))
        );
    }

    private void returnToCatalogue() {
        if (returningToCatalogue) return;
        if (service != null) service.captureProgress();
        if (trySystemPip()) return;
        returningToCatalogue = true;
        detachVideo();
        finish();
    }

    @Override
    public void onBackPressed() {
        returnToCatalogue();
    }

    @Override
    protected void onStart() {
        super.onStart();
        visible = true;
        attachVideo();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(hide);
    }

    @Override
    protected void onStop() {
        visible = false;
        if (!pipSession) detachVideo();
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (Build.VERSION.SDK_INT >= 26 && !isInPictureInPictureMode()) pipSession = false;
        if (!I18n.language(this).equals(language)) {
            recreate();
            return;
        }
        visible = true;
        attachVideo();
        if (service != null) {
            title.setText(service.title);
            status.setText(tr(service.status));
        }
        restoreFullscreenLayout();
        wake();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (current.get() == this) current.clear();
        detachVideo();
        if (service != null) {
            service.uiListener = null;
            if (pipSession && isFinishing() && service.hasSession()) service.stopPlayback();
        }
        if (bound) {
            unbindService(connection);
            bound = false;
        }
        player = null;
        service = null;
        super.onDestroy();
    }
}
