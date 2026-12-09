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
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.BridgeActivity;
import org.videolan.libvlc.util.VLCVideoLayout;

public class MainActivity extends BridgeActivity {

    private FrameLayout mini;
    private View catalogue;
    private int catalogueBottomMargin;
    private boolean keyboardVisible;
    private PlaybackService miniService;
    private boolean catalogueResumed;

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
        FrameLayout content = findViewById(android.R.id.content);
        // VLCVideoLayout changes its own layout parameters to MATCH_PARENT when attached.
        // Keep it inside an app-owned, clipped frame with the desired screen bounds.
        mini = new FrameLayout(this);
        GradientDrawable background = new GradientDrawable();
        background.setColor(Color.BLACK);
        background.setCornerRadius(dp(10));
        mini.setBackground(background);
        mini.setClipToOutline(true);
        mini.setElevation(dp(8));
        VLCVideoLayout video = new VLCVideoLayout(this);
        mini.addView(video, new FrameLayout.LayoutParams(-1, -1));
        content.addView(mini, miniPlacement());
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
        mini.setOnClickListener(v -> {
            closeMiniPlayer();
            startActivity(new Intent(this, PlayerActivity.class));
        });
        mini.setFocusable(false);
        try {
            service.player.attachViews(video, null, false, true);
            service.player.setVideoTrackEnabled(true);
            miniService = service;
            updateMiniPlacement();
        } catch (IllegalStateException unavailable) {
            content.removeView(mini);
            mini = null;
        }
    }

    private FrameLayout.LayoutParams miniPlacement() {
        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        int width = Math.min(dp(248), Math.min((metrics.widthPixels * 2) / 5, (metrics.heightPixels * 2) / 5));
        FrameLayout.LayoutParams placement = new FrameLayout.LayoutParams(
            width,
            (width * 9) / 16,
            Gravity.BOTTOM | Gravity.END
        );
        placement.setMargins(dp(12), dp(12), dp(16), dp(16));
        return placement;
    }

    private void updateMiniPlacement() {
        int dockHeight = 0;
        if (mini != null) {
            FrameLayout.LayoutParams placement = miniPlacement();
            FrameLayout.LayoutParams current = (FrameLayout.LayoutParams) mini.getLayoutParams();
            if (placement.width != current.width || placement.height != current.height) mini.setLayoutParams(placement);
            mini.setVisibility(keyboardVisible ? View.GONE : View.VISIBLE);
            if (!keyboardVisible) dockHeight = placement.height + placement.topMargin + placement.bottomMargin;
        }
        if (catalogue != null && catalogue.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) catalogue.getLayoutParams();
            int bottomMargin = catalogueBottomMargin + dockHeight;
            if (params.bottomMargin != bottomMargin) {
                params.bottomMargin = bottomMargin;
                catalogue.setLayoutParams(params);
            }
        }
    }

    @Override
    public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateMiniPlacement();
    }

    private void closeMiniPlayer() {
        if (miniService != null && miniService.player != null) {
            miniService.player.setVideoTrackEnabled(false);
            miniService.player.detachViews();
        }
        if (mini != null) {
            ((FrameLayout) findViewById(android.R.id.content)).removeView(mini);
            mini = null;
            updateMiniPlacement();
        }
        miniService = null;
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
        catalogue = content.getChildAt(0);
        if (
            catalogue != null && catalogue.getLayoutParams() instanceof FrameLayout.LayoutParams
        ) catalogueBottomMargin = ((FrameLayout.LayoutParams) catalogue.getLayoutParams()).bottomMargin;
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
