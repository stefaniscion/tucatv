package it.stefaniscion.tucatv;

import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.BridgeActivity;
import org.videolan.libvlc.interfaces.IMedia;
import org.videolan.libvlc.interfaces.IVLCVout;

public class MainActivity extends BridgeActivity {

    private FrameLayout mini;
    private PlaybackService miniService;
    private IVLCVout miniOutput;
    private boolean catalogueResumed, keyboardVisible, openingPlayer;
    private float miniAspect = 16f / 9f;
    private float horizontal = 1,
        vertical = 1;

    private final IVLCVout.Callback surfaceCallback = new IVLCVout.Callback() {
        public void onSurfacesCreated(IVLCVout output) {
            FrameLayout frame = mini;
            if (frame == null) return;
            frame.post(() -> {
                if (mini != frame || miniOutput != output || miniService.player == null) return;
                output.setWindowSize(frame.getWidth(), frame.getHeight());
                miniService.player.setVideoTrackEnabled(true);
            });
        }

        public void onSurfacesDestroyed(IVLCVout output) {}
    };

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    void refreshMiniPlayer() {
        PlaybackService service = PlaybackService.current;
        if (!catalogueResumed || service == null || !service.hasSession()) {
            closeMiniPlayer();
            return;
        }
        if (miniService == service) return;
        closeMiniPlayer();
        IVLCVout output = service.player.getVLCVout();
        if (output.areViewsAttached()) return;
        FrameLayout content = findViewById(android.R.id.content);
        mini = new FrameLayout(this);
        mini.setBackgroundColor(Color.BLACK);
        mini.setElevation(dp(6));
        mini.setFocusable(false);
        miniService = service;
        IMedia.VideoTrack track = service.player.getCurrentVideoTrack();
        if (track != null) setAspect(track.width, track.height, track.sarNum, track.sarDen);
        SurfaceView surface = new SurfaceView(this);
        VideoHandoff.keepAttachedSurface(surface);
        mini.addView(surface, new FrameLayout.LayoutParams(-1, -1));
        content.addView(mini, new FrameLayout.LayoutParams(dp(140), dp(79), Gravity.TOP | Gravity.LEFT));
        TextView close = new TextView(this);
        close.setText("×");
        close.setTextColor(Color.WHITE);
        close.setTextSize(20);
        close.setGravity(Gravity.CENTER);
        close.setBackgroundColor(0x99000000);
        close.setContentDescription(I18n.text(this, "Stop playback"));
        close.setOnClickListener(view -> {
            closeMiniPlayer();
            service.stopPlayback();
        });
        close.setFocusable(false);
        mini.addView(close, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.TOP | Gravity.END));
        mini.setClickable(true);
        mini.setOnClickListener(view -> openCurrentPlayer());
        mini.setFocusable(false);
        mini.setOnTouchListener(
            new View.OnTouchListener() {
                private float downX, downY, startX, startY;
                private boolean dragging;

                public boolean onTouch(View view, MotionEvent event) {
                    switch (event.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            downX = event.getRawX();
                            downY = event.getRawY();
                            startX = horizontal * travel(content, true);
                            startY = vertical * travel(content, false);
                            dragging = false;
                            return true;
                        case MotionEvent.ACTION_MOVE:
                            float dx = event.getRawX() - downX,
                                dy = event.getRawY() - downY;
                            if (
                                Math.hypot(dx, dy) > ViewConfiguration.get(MainActivity.this).getScaledTouchSlop()
                            ) dragging = true;
                            if (dragging) {
                                horizontal = fraction(startX + dx, travel(content, true));
                                vertical = fraction(startY + dy, travel(content, false));
                                updateMiniPlacement();
                            }
                            return true;
                        case MotionEvent.ACTION_UP:
                            if (!dragging) view.performClick();
                            return true;
                        default:
                            return true;
                    }
                }
            }
        );
        surface.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (miniOutput != null && right > left && bottom > top) miniOutput.setWindowSize(
                right - left,
                bottom - top
            );
        });
        miniOutput = output;
        try {
            miniOutput.setVideoView(surface);
            miniOutput.addCallback(surfaceCallback);
            miniOutput.attachViews((source, width, height, visibleWidth, visibleHeight, sarNum, sarDen) ->
                runOnUiThread(() -> {
                    if (miniOutput != source) return;
                    setAspect(
                        visibleWidth > 0 ? visibleWidth : width,
                        visibleHeight > 0 ? visibleHeight : height,
                        sarNum,
                        sarDen
                    );
                    updateMiniPlacement();
                })
            );
            updateMiniPlacement();
            service.handoff.show(mini, surface);
        } catch (IllegalStateException unavailable) {
            closeMiniPlayer();
        }
    }

    void openCurrentPlayer() {
        if (openingPlayer) return;
        PlaybackService service = PlaybackService.current;
        FrameLayout frame = mini;
        Runnable open = () -> {
            openingPlayer = false;
            if (!catalogueResumed || isFinishing() || service == null || !service.hasSession()) return;
            closeMiniPlayer();
            startActivity(new Intent(this, PlayerActivity.class));
        };
        openingPlayer = true;
        if (frame != null && service != null) service.handoff.capture(frame, open);
        else open.run();
    }

    private float fraction(float value, int range) {
        return range > 0 ? Math.max(0, Math.min(1, value / range)) : 0;
    }

    private void setAspect(int width, int height, int sarNum, int sarDen) {
        if (width > 0 && height > 0) miniAspect =
            ((float) width / height) * (sarNum > 0 && sarDen > 0 ? (float) sarNum / sarDen : 1);
    }

    private int travel(FrameLayout content, boolean axisX) {
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) mini.getLayoutParams();
        return Math.max(
            0,
            axisX
                ? content.getWidth() - content.getPaddingLeft() - content.getPaddingRight() - params.width - dp(20)
                : content.getHeight() - content.getPaddingTop() - content.getPaddingBottom() - params.height - dp(20)
        );
    }

    private void updateMiniPlacement() {
        if (mini == null) return;
        FrameLayout content = findViewById(android.R.id.content);
        int availableWidth = content.getWidth() - content.getPaddingLeft() - content.getPaddingRight();
        int availableHeight = content.getHeight() - content.getPaddingTop() - content.getPaddingBottom();
        if (availableWidth <= 0 || availableHeight <= 0) return;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) mini.getLayoutParams();
        int width = Math.max(
            1,
            Math.min(Math.min(dp(180), availableWidth / 3), Math.round(availableHeight * .25f * miniAspect))
        );
        int height = Math.max(1, Math.round(width / miniAspect));
        if (params.width != width || params.height != height) {
            params.width = width;
            params.height = height;
            mini.setLayoutParams(params);
        }
        mini.setTranslationX(dp(10) + horizontal * travel(content, true));
        mini.setTranslationY(dp(10) + vertical * travel(content, false));
        mini.setVisibility(keyboardVisible ? View.INVISIBLE : View.VISIBLE);
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (mini != null) mini.post(this::updateMiniPlacement);
    }

    private void closeMiniPlayer() {
        IVLCVout output = miniOutput;
        miniOutput = null;
        if (output != null) {
            output.removeCallback(surfaceCallback);
            if (miniService != null && miniService.player != null) miniService.player.setVideoTrackEnabled(false);
            if (output.areViewsAttached()) output.detachViews();
        }
        if (mini != null) ((FrameLayout) findViewById(android.R.id.content)).removeView(mini);
        mini = null;
        miniService = null;
        miniAspect = 16f / 9f;
    }

    @Override
    public void onResume() {
        super.onResume();
        catalogueResumed = true;
        refreshMiniPlayer();
    }

    @Override
    public void onPause() {
        catalogueResumed = false;
        closeMiniPlayer();
        super.onPause();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_MENU && bridge != null && bridge.getWebView() != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) bridge
                .getWebView()
                .evaluateJavascript(
                    "document.activeElement?.dispatchEvent(new KeyboardEvent('keydown',{key:'ContextMenu',bubbles:true,cancelable:true}))",
                    null
                );
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onCreate(Bundle state) {
        registerPlugin(NativePlayerPlugin.class);
        super.onCreate(state);
        configureWindow();
        getOnBackPressedDispatcher().addCallback(
            this,
            new androidx.activity.OnBackPressedCallback(true) {
                @Override
                public void handleOnBackPressed() {
                    if (bridge != null && bridge.getWebView() != null) bridge
                        .getWebView()
                        .evaluateJavascript("window.dispatchEvent(new Event('tuca-back'))", null);
                    else moveTaskToBack(true);
                }
            }
        );
    }

    private void configureWindow() {
        getWindow().setBackgroundDrawable(new ColorDrawable(Color.BLACK));
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams attributes = getWindow().getAttributes();
            attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(attributes);
        }
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView()).setAppearanceLightStatusBars(false);
        WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView()).setAppearanceLightNavigationBars(
            false
        );
        FrameLayout content = findViewById(android.R.id.content);
        content.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
            updateMiniPlacement()
        );
        content.setBackgroundColor(Color.BLACK);
        if (bridge != null && bridge.getWebView() != null) bridge.getWebView().setBackgroundColor(Color.BLACK);
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
            keyboardVisible = insets.isVisible(WindowInsetsCompat.Type.ime());
            Insets cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            // Keep status/navigation bars and keyboard clear, without a whole column
            // reserved for the side camera cutout in landscape. Insets update on rotation.
            view.setPadding(
                bars.left,
                Math.max(bars.top, cutout.top),
                bars.right,
                Math.max(Math.max(bars.bottom, cutout.bottom), keyboard.bottom)
            );
            updateMiniPlacement();
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(content);
    }
}
