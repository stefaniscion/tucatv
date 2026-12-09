package it.stefaniscion.tucatv;

import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import com.getcapacitor.BridgeActivity;
import org.videolan.libvlc.util.VLCVideoLayout;

public class MainActivity extends BridgeActivity {

    private VLCVideoLayout mini;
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
        mini = new VLCVideoLayout(this);
        mini.setBackgroundColor(Color.BLACK);
        int width = Math.min(dp(280), getResources().getDisplayMetrics().widthPixels / 3);
        FrameLayout.LayoutParams placement = new FrameLayout.LayoutParams(
            width,
            (width * 9) / 16,
            Gravity.BOTTOM | Gravity.END
        );
        placement.setMargins(dp(12), dp(12), dp(16), dp(16));
        content.addView(mini, placement);
        mini.setOnClickListener(v -> {
            closeMiniPlayer();
            startActivity(new Intent(this, PlayerActivity.class));
        });
        mini.setFocusable(false);
        try {
            service.player.attachViews(mini, null, false, false);
            service.player.setVideoTrackEnabled(true);
            miniService = service;
        } catch (IllegalStateException unavailable) {
            content.removeView(mini);
            mini = null;
        }
    }

    private void closeMiniPlayer() {
        if (miniService != null && miniService.player != null) {
            miniService.player.setVideoTrackEnabled(false);
            miniService.player.detachViews();
        }
        if (mini != null) ((FrameLayout) findViewById(android.R.id.content)).removeView(mini);
        miniService = null;
        mini = null;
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
        View content = findViewById(android.R.id.content);
        content.setBackgroundColor(Color.BLACK);
        if (bridge != null && bridge.getWebView() != null) bridge.getWebView().setBackgroundColor(Color.BLACK);
        ViewCompat.setOnApplyWindowInsetsListener(content, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            Insets keyboard = insets.getInsets(WindowInsetsCompat.Type.ime());
            Insets cutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
            // Keep status/navigation bars and keyboard clear, without a whole column
            // reserved for the side camera cutout in landscape. Insets update on rotation.
            view.setPadding(
                bars.left,
                Math.max(bars.top, cutout.top),
                bars.right,
                Math.max(Math.max(bars.bottom, cutout.bottom), keyboard.bottom)
            );
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(content);
    }
}
