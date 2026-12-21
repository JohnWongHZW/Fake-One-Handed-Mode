package com.johnwong.onehandedmode;

import android.app.WallpaperManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.view.Surface;
import android.view.SurfaceControl;
import java.lang.reflect.Method;

/**
 * Static surround background attached to RootDisplayArea (layer = -1).
 * Supports pure black or hardware-blurred wallpaper with safe fallback.
 */
final class HandyBackground {
    private SurfaceControl surface;
    private boolean pending;
    private int width;
    private int height;
    private int bufferWidth;
    private int bufferHeight;
    private boolean blurredWallpaper;
    private float[] color = new float[] {0f, 0f, 0f};
    private float alpha = 1f;

    private final Method colorLayerMethod;
    private final Method setColorMethod;
    private final Method setWindowCropMethod;
    private final Method showMethod;
    private final Method removeMethod;

    HandyBackground() {
        colorLayerMethod = Reflect.findMethodExact(SurfaceControl.Builder.class, "setColorLayer");
        setColorMethod = Reflect.findMethodExact(SurfaceControl.Transaction.class, "setColor", SurfaceControl.class, float[].class);
        setWindowCropMethod = Reflect.findMethodExact(SurfaceControl.Transaction.class, "setWindowCrop", SurfaceControl.class, int.class, int.class);
        showMethod = Reflect.findMethodExact(SurfaceControl.Transaction.class, "show", SurfaceControl.class);
        removeMethod = Reflect.findMethodExact(SurfaceControl.Transaction.class, "remove", SurfaceControl.class);
    }

    void prepare(Context context, ScreenSpec screen, int bgStyle, SurfaceControl parent) {
        hide();
        if (parent == null || !parent.isValid()) return;
        width = screen.width;
        height = screen.height;

        if (bgStyle == Protocol.BG_BLUR_WALLPAPER) {
            if (tryPrepareBlurredWallpaper(context, parent)) {
                blurredWallpaper = true;
                pending = true;
                return;
            }
            // Fallback gracefully to pure black surround if live/unreadable wallpaper.
            Diagnostics.add("模糊壁纸不可用，自动回退纯黑背景");
        }

        blurredWallpaper = false;
        try {
            SurfaceControl.Builder builder = new SurfaceControl.Builder()
                    .setName("OneHanded one-handed background")
                    .setParent(parent)
                    .setOpaque(true);
            colorLayerMethod.invoke(builder);
            surface = builder.build();
            color = new float[] {0f, 0f, 0f};
            alpha = 1f;
            pending = true;
        } catch (Throwable t) {
            Diagnostics.add("背景层创建失败: " + Diagnostics.concise(t));
            surface = null;
            pending = false;
        }
    }

    private boolean tryPrepareBlurredWallpaper(Context context, SurfaceControl parent) {
        SurfaceControl layer = null;
        try {
            Drawable drawable = WallpaperManager.getInstance(context).getDrawable();
            if (drawable == null || drawable.getIntrinsicWidth() <= 0 || drawable.getIntrinsicHeight() <= 0) {
                return false;
            }
            bufferWidth = Math.max(1, (width + 3) / 4);
            bufferHeight = Math.max(1, (height + 3) / 4);
            layer = new SurfaceControl.Builder()
                    .setName("OneHanded one-handed blurred wallpaper")
                    .setParent(parent)
                    .setOpaque(true)
                    .setBufferSize(bufferWidth, bufferHeight)
                    .build();

            float scale = Math.max((float) bufferWidth / drawable.getIntrinsicWidth(),
                    (float) bufferHeight / drawable.getIntrinsicHeight());
            int drawnW = Math.round(drawable.getIntrinsicWidth() * scale);
            int drawnH = Math.round(drawable.getIntrinsicHeight() * scale);
            int left = (bufferWidth - drawnW) / 2;
            int top = (bufferHeight - drawnH) / 2;

            RenderNode node = new RenderNode("OneHandedWallpaperBlur");
            node.setPosition(0, 0, bufferWidth, bufferHeight);
            Canvas rec = node.beginRecording(bufferWidth, bufferHeight);
            drawable.setBounds(left, top, left + drawnW, top + drawnH);
            drawable.draw(rec);
            node.endRecording();

            float radius = 56f * context.getResources().getDisplayMetrics().density;
            node.setRenderEffect(RenderEffect.createBlurEffect(
                    radius * bufferWidth / width,
                    radius * bufferHeight / height,
                    Shader.TileMode.CLAMP));

            Surface producer = new Surface(layer);
            try {
                Canvas canvas = producer.lockHardwareCanvas();
                canvas.drawColor(Color.BLACK);
                canvas.drawRenderNode(node);
                canvas.drawColor(0x38000000); // Subtle dim scrim for better contrast
                producer.unlockCanvasAndPost(canvas);
            } finally {
                producer.release();
            }
            surface = layer;
            return true;
        } catch (Throwable t) {
            if (layer != null) {
                try {
                    layer.release();
                } catch (Throwable ignored) {}
            }
            Diagnostics.add("模糊壁纸渲染异常: " + Diagnostics.concise(t));
            return false;
        }
    }

    void apply(SurfaceControl.Transaction tx) {
        if (!pending || surface == null || !surface.isValid()) return;
        try {
            if (blurredWallpaper) {
                tx.setScale(surface, (float) width / bufferWidth, (float) height / bufferHeight);
                setWindowCropMethod.invoke(tx, surface, bufferWidth, bufferHeight);
            } else {
                setColorMethod.invoke(tx, surface, color);
                tx.setAlpha(surface, alpha);
                setWindowCropMethod.invoke(tx, surface, width, height);
            }
            tx.setLayer(surface, -1);
            showMethod.invoke(tx, surface);
            pending = false;
        } catch (Throwable t) {
            Diagnostics.add("背景层应用失败: " + Diagnostics.concise(t));
            pending = false;
        }
    }

    void hide() {
        SurfaceControl layer = surface;
        surface = null;
        pending = false;
        if (layer != null) {
            try (SurfaceControl.Transaction tx = new SurfaceControl.Transaction()) {
                if (layer.isValid()) {
                    removeMethod.invoke(tx, layer);
                    tx.apply();
                }
            } catch (Throwable ignored) {}
            try {
                layer.release();
            } catch (Throwable ignored) {}
        }
    }
}
