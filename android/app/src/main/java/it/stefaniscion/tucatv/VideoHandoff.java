package it.stefaniscion.tucatv;

import android.graphics.Bitmap;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;

/** Keeps a short-lived frame over a new video surface while VLC attaches it. */
final class VideoHandoff {

    private final Handler main = new Handler(Looper.getMainLooper());
    private Bitmap frame;
    private long expires;
    private int generation;

    void clear() {
        frame = null;
        expires = 0;
        generation++;
    }

    static SurfaceView surfaceIn(View view) {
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

    static void keepAttachedSurface(View view) {
        SurfaceView surface = surfaceIn(view);
        if (Build.VERSION.SDK_INT >= 34 && surface != null) surface.setSurfaceLifecycle(
            SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT
        );
    }

    void capture(View view, Runnable transition) {
        SurfaceView surface = surfaceIn(view);
        if (Build.VERSION.SDK_INT < 24 || surface == null || !surface.getHolder().getSurface().isValid()) {
            transition.run();
            return;
        }
        Rect bounds = surface.getHolder().getSurfaceFrame();
        if (bounds.isEmpty()) {
            transition.run();
            return;
        }
        double scale = Math.min(1, 640.0 / Math.max(bounds.width(), bounds.height()));
        Bitmap image = Bitmap.createBitmap(
            Math.max(1, (int) (bounds.width() * scale)),
            Math.max(1, (int) (bounds.height() * scale)),
            Bitmap.Config.ARGB_8888
        );
        int request = ++generation;
        boolean[] finished = { false };
        Runnable complete = () -> {
            if (finished[0]) return;
            finished[0] = true;
            transition.run();
        };
        main.postDelayed(complete, 120);
        try {
            PixelCopy.request(
                surface,
                image,
                result -> {
                    if (finished[0]) return;
                    main.removeCallbacks(complete);
                    if (request == generation && result == PixelCopy.SUCCESS) {
                        frame = image;
                        expires = SystemClock.uptimeMillis() + 3000;
                    }
                    complete.run();
                },
                main
            );
        } catch (IllegalArgumentException unavailable) {
            main.removeCallbacks(complete);
            complete.run();
        }
    }

    void show(FrameLayout parent, View video) {
        if (Build.VERSION.SDK_INT < 24 || frame == null || SystemClock.uptimeMillis() >= expires) return;
        SurfaceView surface = surfaceIn(video);
        if (surface == null) return;
        ImageView preview = new ImageView(parent.getContext());
        preview.setImageBitmap(frame);
        preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.setBackgroundColor(android.graphics.Color.BLACK);
        preview.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        parent.addView(preview, Math.min(1, parent.getChildCount()), new FrameLayout.LayoutParams(-1, -1));
        frame = null;
        Bitmap probe = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
        Runnable remove = () -> parent.removeView(preview);
        main.postDelayed(remove, 2300);
        Runnable waitForFrame = new Runnable() {
            @Override
            public void run() {
                if (preview.getParent() != parent || !parent.isAttachedToWindow()) return;
                if (!surface.getHolder().getSurface().isValid()) {
                    main.postDelayed(this, 80);
                    return;
                }
                try {
                    PixelCopy.request(
                        surface,
                        probe,
                        result -> {
                            if (result == PixelCopy.SUCCESS) {
                                main.removeCallbacks(remove);
                                remove.run();
                            } else if (preview.getParent() == parent) main.postDelayed(this, 80);
                        },
                        main
                    );
                } catch (IllegalArgumentException unavailable) {
                    main.postDelayed(this, 80);
                }
            }
        };
        main.postDelayed(waitForFrame, 80);
    }
}
