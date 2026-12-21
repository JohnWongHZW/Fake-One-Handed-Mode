package com.johnwong.onehandedmode;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;
import java.lang.reflect.Field;
import java.util.Collections;

/**
 * Transparent surround input windows (top + side blank regions only; never overlaps scaled content)
 * plus an independent floating settings button and live resize percentage badge.
 * Adapted from wushidia/OnehandedMode HandySurround.
 */
final class HandySurround {
    interface Listener {
        void onExit();
        void onSettings();
        void onSwitchSide();
        void onResize(float scale, boolean finished);
    }

    private static final Field PRIVATE_FLAGS_FIELD =
            Reflect.findFieldOrNull(WindowManager.LayoutParams.class, "privateFlags");
    private static final float[] GEAR_COS = new float[8];
    private static final float[] GEAR_SIN = new float[8];

    static {
        for (int i = 0; i < 8; i++) {
            double a = i * Math.PI / 4.0;
            GEAR_COS[i] = (float) Math.cos(a);
            GEAR_SIN[i] = (float) Math.sin(a);
        }
    }

    private final Handler uiHandler;
    private final Handler shellHandler;
    private final Listener listener;
    private final Context windowContext;
    private final WindowManager windowManager;
    private final float density;
    private final int buttonSize;
    private final float edgeSlop;
    private final float touchSlop;
    private final float doubleTapSlopSq;
    private final long doubleTapTimeoutMs;
    private final float switchDistance;

    private final SurroundView topView;
    private final SurroundView sideView;
    private final TextView exitHintText;
    private final FrameLayout buttonHost;
    private final SettingsGearView settingsButton;
    private final FrameLayout badgeHost;
    private final TextView badgeText;

    private final WindowManager.LayoutParams topParams;
    private final WindowManager.LayoutParams sideParams;
    private final WindowManager.LayoutParams settingsParams;
    private final WindowManager.LayoutParams badgeParams;

    private boolean prepared;
    private boolean showing;
    private boolean entryFinished;
    private boolean right = true;
    private int width;
    private int height;
    private float gapWidth;
    private float gapHeight;

    private volatile boolean exitDoubleTap = true;
    private volatile boolean sideGesturesEnabled = true;
    private volatile boolean showSettingsBtn = true;

    private volatile float buttonX;
    private volatile float buttonY;
    private volatile boolean buttonMovePosted;
    private final Runnable moveButtonRunnable = new Runnable() {
        @Override public void run() {
            buttonMovePosted = false;
            if (showing && entryFinished && showSettingsBtn) {
                int x = Math.round(buttonX);
                int y = Math.round(buttonY);
                if (settingsParams.x != x || settingsParams.y != y) {
                    settingsParams.x = x;
                    settingsParams.y = y;
                    try {
                        windowManager.updateViewLayout(buttonHost, settingsParams);
                    } catch (Throwable ignored) {}
                }
            }
        }
    };

    HandySurround(Context context, Handler shellHandler, Listener listener) {
        this.uiHandler = new Handler(context.getMainLooper());
        this.shellHandler = shellHandler;
        this.listener = listener;
        this.windowContext = context.createWindowContext(2024, null);
        this.windowManager = windowContext.getSystemService(WindowManager.class);
        this.density = context.getResources().getDisplayMetrics().density;
        this.buttonSize = Math.round(38f * density);
        this.edgeSlop = 18f * density;
        ViewConfiguration vc = ViewConfiguration.get(context);
        this.touchSlop = vc.getScaledTouchSlop();
        float dSlop = vc.getScaledDoubleTapSlop();
        this.doubleTapSlopSq = dSlop * dSlop;
        this.doubleTapTimeoutMs = ViewConfiguration.getDoubleTapTimeout();
        this.switchDistance = 32f * density;

        this.topView = new SurroundView(false);
        this.sideView = new SurroundView(true);
        this.topParams = makeParams("OneHanded one-handed top");
        this.sideParams = makeParams("OneHanded one-handed side");

        this.exitHintText = new TextView(windowContext);
        this.exitHintText.setTextColor(0xD8FFFFFF);
        this.exitHintText.setTextSize(12.5f);
        this.exitHintText.setGravity(Gravity.CENTER);
        this.exitHintText.setShadowLayer(4f * density, 0f, 1f * density, 0x99000000);
        int hintPadH = Math.round(14f * density);
        int hintPadV = Math.round(6f * density);
        this.exitHintText.setPadding(hintPadH, hintPadV, hintPadH, hintPadV);
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setColor(0x52000000);
        hintBg.setCornerRadius(16f * density);
        hintBg.setStroke(Math.max(1, Math.round(0.8f * density)), 0x2EFFFFFF);
        this.exitHintText.setBackground(hintBg);
        this.exitHintText.setAlpha(0f);
        this.exitHintText.setClickable(false);
        this.exitHintText.setFocusable(false);
        FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        this.topView.addView(exitHintText, hintLp);
        updateExitHintText();

        this.buttonHost = new FrameLayout(windowContext);
        this.settingsButton = new SettingsGearView(windowContext);
        this.settingsButton.setAlpha(0f);
        FrameLayout.LayoutParams btnLp = new FrameLayout.LayoutParams(buttonSize, buttonSize);
        btnLp.gravity = Gravity.TOP | Gravity.LEFT;
        this.buttonHost.addView(settingsButton, btnLp);
        this.settingsParams = makeParams("OneHanded one-handed settings");
        this.settingsParams.width = buttonSize;
        this.settingsParams.height = buttonSize;
        this.settingsParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;

        this.badgeHost = new FrameLayout(windowContext);
        this.badgeText = new TextView(windowContext);
        this.badgeText.setTextColor(Color.WHITE);
        this.badgeText.setTextSize(14f);
        this.badgeText.setTypeface(Typeface.DEFAULT_BOLD);
        this.badgeText.setGravity(Gravity.CENTER);
        int padH = Math.round(14f * density);
        int padV = Math.round(7f * density);
        this.badgeText.setPadding(padH, padV, padH, padV);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(0xCC1E2D24);
        badgeBg.setCornerRadius(20f * density);
        badgeBg.setStroke(Math.max(1, Math.round(1f * density)), 0x6697D7AE);
        this.badgeText.setBackground(badgeBg);
        this.badgeText.setVisibility(View.GONE);
        this.badgeHost.addView(badgeText, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        this.badgeParams = makeParams("OneHanded one-handed scale badge");
        this.badgeParams.width = WindowManager.LayoutParams.WRAP_CONTENT;
        this.badgeParams.height = WindowManager.LayoutParams.WRAP_CONTENT;
        this.badgeParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
    }

    void configure(ModuleConfig config) {
        this.exitDoubleTap = config.exitDoubleTap;
        this.sideGesturesEnabled = config.sideGestures;
        this.showSettingsBtn = config.showSettingsBtn;
        uiHandler.post(() -> {
            updateExitHintText();
            if (showing) {
                settingsButton.setVisibility(showSettingsBtn ? View.VISIBLE : View.GONE);
            }
        });
    }

    boolean isOwnRootView(View v) {
        return v == topView || v == sideView || v == buttonHost || v == badgeHost;
    }

    private void updateExitHintText() {
        exitHintText.setText(exitDoubleTap ? "双击空白处退出单手模式" : "单击空白处退出单手模式");
    }

    void show(ScreenSpec screen, float scale, boolean anchorRight) {
        uiHandler.post(() -> {
            width = screen.width;
            height = screen.height;
            layout(scale, anchorRight);
            topParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            sideParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            entryFinished = false;
            prepared = true;
        });
    }

    void update(float scale, boolean anchorRight) {
        uiHandler.post(() -> {
            layout(scale, anchorRight);
            if (showing) {
                try {
                    windowManager.updateViewLayout(topView, topParams);
                    windowManager.updateViewLayout(sideView, sideParams);
                    updateBadgePosition();
                    windowManager.updateViewLayout(badgeHost, badgeParams);
                } catch (Throwable ignored) {}
            }
        });
    }

    void showScaleBadge(int percent) {
        uiHandler.post(() -> {
            if (!showing) return;
            exitHintText.setVisibility(View.INVISIBLE);
            badgeText.setText(percent + "%");
            if (badgeText.getVisibility() != View.VISIBLE) {
                badgeText.setVisibility(View.VISIBLE);
                badgeText.setAlpha(0f);
                badgeText.animate().alpha(1f).setDuration(100L).start();
            }
            updateBadgePosition();
            try {
                windowManager.updateViewLayout(badgeHost, badgeParams);
            } catch (Throwable ignored) {}
        });
    }

    void hideScaleBadge() {
        uiHandler.post(() -> {
            badgeText.animate().cancel();
            badgeText.setVisibility(View.GONE);
            if (showing && entryFinished) {
                exitHintText.setVisibility(View.VISIBLE);
            }
        });
    }

    private void updateBadgePosition() {
        badgeParams.x = Math.max(0, width / 2 - Math.round(36f * density));
        badgeParams.y = Math.max(Math.round(36f * density), Math.round(gapHeight / 2f - 18f * density));
    }

    private void layout(float scale, boolean anchorRight) {
        right = anchorRight;
        gapHeight = Math.round(height * (1f - scale));
        gapWidth = width * gapHeight / (float) height;
        int top = Math.max(1, (int) gapHeight);
        int side = Math.max(1, Math.round(gapWidth));
        topParams.width = width;
        topParams.height = top;
        sideParams.x = right ? 0 : width - side;
        sideParams.y = top;
        sideParams.width = side;
        sideParams.height = Math.max(1, height - top);

        sideView.setSystemGestureExclusionRects(Collections.singletonList(new Rect(0, 0, side, Math.max(1, height - top))));
        int left = right ? 0 : width - side;
        topView.setSystemGestureExclusionRects(Collections.singletonList(new Rect(left, 0, left + side, top)));
    }

    void onEntryFinished() {
        uiHandler.post(() -> {
            if (!prepared) return;
            prepared = false;
            if (showing) detachWindows();
            settingsButton.setAlpha(0f);
            settingsButton.setVisibility(showSettingsBtn ? View.VISIBLE : View.GONE);
            updateExitHintText();
            exitHintText.setVisibility(View.VISIBLE);
            exitHintText.setAlpha(0f);
            settingsParams.x = Math.round(buttonX);
            settingsParams.y = Math.round(buttonY);
            updateBadgePosition();
            try {
                windowManager.addView(topView, topParams);
                windowManager.addView(sideView, sideParams);
                windowManager.addView(buttonHost, settingsParams);
                windowManager.addView(badgeHost, badgeParams);
                showing = true;
                entryFinished = true;
                exitHintText.animate().alpha(1f).setDuration(180L).start();
                if (showSettingsBtn) {
                    settingsButton.animate().alpha(1f).setDuration(160L).start();
                }
            } catch (Throwable t) {
                Diagnostics.add("空白区浮窗创建失败: " + Diagnostics.concise(t));
                detachWindows();
            }
        });
    }

    void moveSettings(float centerX, float centerY) {
        buttonX = centerX - buttonSize / 2f;
        buttonY = centerY - buttonSize / 2f;
        if (!buttonMovePosted) {
            buttonMovePosted = true;
            uiHandler.post(moveButtonRunnable);
        }
    }

    void onExitStarted() {
        uiHandler.post(() -> {
            if (!showing) return;
            entryFinished = false;
            badgeText.setVisibility(View.GONE);
            topParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            sideParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            try {
                windowManager.updateViewLayout(topView, topParams);
                windowManager.updateViewLayout(sideView, sideParams);
            } catch (Throwable ignored) {}
            settingsButton.animate().cancel();
            exitHintText.animate().cancel();
            exitHintText.animate().alpha(0f).setDuration(90L).start();
            settingsButton.animate().alpha(0f).setDuration(100L).withEndAction(this::detachWindows).start();
        });
    }

    void hide() {
        uiHandler.post(() -> {
            prepared = false;
            if (showing) detachWindows();
        });
    }

    private void detachWindows() {
        entryFinished = false;
        settingsButton.animate().cancel();
        exitHintText.animate().cancel();
        exitHintText.setAlpha(0f);
        badgeText.animate().cancel();
        badgeText.setVisibility(View.GONE);
        safeRemove(topView);
        safeRemove(sideView);
        safeRemove(buttonHost);
        safeRemove(badgeHost);
        showing = false;
    }

    private void safeRemove(View v) {
        try {
            if (v.isAttachedToWindow()) {
                windowManager.removeViewImmediate(v);
            }
        } catch (Throwable ignored) {}
    }

    private WindowManager.LayoutParams makeParams(String title) {
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                1, 1, 2024,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        lp.setFitInsetsTypes(0);
        lp.setTitle(title);
        if (PRIVATE_FLAGS_FIELD != null) {
            try {
                // Exclude blank region from system back gesture & keep trusted overlay behavior
                PRIVATE_FLAGS_FIELD.setInt(lp, PRIVATE_FLAGS_FIELD.getInt(lp) | 0x20000000 | 0x20);
            } catch (Throwable ignored) {}
        }
        return lp;
    }

    private final class SurroundView extends FrameLayout {
        private final boolean isSideStrip;
        private final RectF tmpContentRect = new RectF();
        private boolean multiTouch;
        private float startX;
        private float startY;
        private float startScale;
        private float lastResizeScale;
        private int lastDetentPercent = -1;
        private int gesture; // 0=tap, 1=vertical resize, 2=horizontal switch, 3=top drag
        private boolean sideGesture;
        private long lastTapUpTime = -1L;
        private float lastTapX;
        private float lastTapY;

        SurroundView(boolean isSideStrip) {
            super(windowContext);
            this.isSideStrip = isSideStrip;
        }

        private void emitResize(MotionEvent event, boolean finished) {
            float rawScale = startScale - (event.getRawY() - startY) / (float) height;
            float clamped = Math.max(Protocol.MIN_PERCENT / 100f, Math.min(Protocol.MAX_PERCENT / 100f, rawScale));
            lastResizeScale = clamped;
            int pct = Math.round(clamped * 100f);
            if (!finished) {
                showScaleBadge(pct);
                if (pct != lastDetentPercent
                        && (pct == Protocol.MIN_PERCENT || pct == 60 || pct == 70 || pct == 80 || pct == Protocol.MAX_PERCENT)) {
                    lastDetentPercent = pct;
                    InputKeyInjector.vibrateTick(windowContext);
                }
            } else {
                lastDetentPercent = -1;
                hideScaleBadge();
            }
            shellHandler.post(() -> listener.onResize(clamped, finished));
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    multiTouch = false;
                    startX = event.getRawX();
                    startY = event.getRawY();
                    startScale = 1f - gapHeight / (float) height;
                    lastResizeScale = startScale;
                    lastDetentPercent = Math.round(startScale * 100f);
                    gesture = 0;
                    sideGesture = right ? (startX < gapWidth) : (startX > width - gapWidth);
                    break;

                case MotionEvent.ACTION_POINTER_DOWN:
                    if (gesture == 1) emitResize(event, true);
                    gesture = 0;
                    multiTouch = true;
                    lastTapUpTime = -1L;
                    break;

                case MotionEvent.ACTION_MOVE:
                    if (!multiTouch) {
                        float dx = event.getRawX() - startX;
                        float dy = event.getRawY() - startY;
                        if (gesture == 0 && Math.max(Math.abs(dx), Math.abs(dy)) > touchSlop) {
                            if (!isSideStrip || !sideGesturesEnabled) {
                                gesture = 3;
                            } else {
                                gesture = Math.abs(dy) > Math.abs(dx) ? 1 : 2;
                            }
                            lastTapUpTime = -1L;
                        }
                        if (gesture == 1) {
                            emitResize(event, false);
                        }
                    }
                    break;

                case MotionEvent.ACTION_UP:
                    if (!multiTouch) {
                        if (gesture == 1) {
                            emitResize(event, true);
                            return true;
                        }
                        if (gesture == 2) {
                            float dx = event.getRawX() - startX;
                            if (sideGesture && (right ? dx > switchDistance : dx < -switchDistance)) {
                                InputKeyInjector.vibrateConfirm(windowContext);
                                shellHandler.post(listener::onSwitchSide);
                            }
                            return true;
                        }
                        if (gesture != 0) {
                            return true;
                        }
                        float rx = event.getRawX();
                        float ry = event.getRawY();
                        float hitPad = 6f * density;
                        if (showSettingsBtn
                                && rx >= buttonX - hitPad && rx <= buttonX + buttonSize + hitPad
                                && ry >= buttonY - hitPad && ry <= buttonY + buttonSize + hitPad) {
                            lastTapUpTime = -1L;
                            shellHandler.post(listener::onSettings);
                            return true;
                        }
                        float scale = 1f - gapHeight / (float) height;
                        float left = right ? gapWidth : 0f;
                        tmpContentRect.set(left, gapHeight, left + width * scale, height);
                        tmpContentRect.inset(-edgeSlop * scale, -edgeSlop * scale);
                        if (!tmpContentRect.contains(rx, ry)) {
                            if (!exitDoubleTap) {
                                lastTapUpTime = -1L;
                                shellHandler.post(listener::onExit);
                            } else {
                                long now = event.getEventTime();
                                float ddx = rx - lastTapX;
                                float ddy = ry - lastTapY;
                                if (lastTapUpTime > 0
                                        && (now - lastTapUpTime) >= 0
                                        && (now - lastTapUpTime) <= doubleTapTimeoutMs
                                        && (ddx * ddx + ddy * ddy) <= doubleTapSlopSq) {
                                    lastTapUpTime = -1L;
                                    shellHandler.post(listener::onExit);
                                } else {
                                    lastTapUpTime = now;
                                    lastTapX = rx;
                                    lastTapY = ry;
                                }
                            }
                        }
                    }
                    break;

                case MotionEvent.ACTION_CANCEL:
                    if (gesture == 1) {
                        float finalScale = lastResizeScale;
                        hideScaleBadge();
                        shellHandler.post(() -> listener.onResize(finalScale, true));
                    }
                    break;
                default:
                    break;
            }
            return true;
        }
    }

    /** Crisp translucent circular gear button drawn directly with Canvas (zero external deps). */
    private final class SettingsGearView extends View {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        SettingsGearView(Context c) {
            super(c);
            fillPaint.setColor(0xB8213328);
            strokePaint.setColor(0xE8D4EDDA);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float r = Math.min(cx, cy) - 1.5f * density;
            canvas.drawCircle(cx, cy, r, fillPaint);

            strokePaint.setStrokeWidth(1.2f * density);
            strokePaint.setColor(0x5597D7AE);
            canvas.drawCircle(cx, cy, r, strokePaint);

            strokePaint.setStrokeWidth(1.9f * density);
            strokePaint.setColor(0xFFE5F4E9);
            float gearOuter = 7.2f * density;
            float gearInner = 3.0f * density;
            canvas.drawCircle(cx, cy, gearOuter * 0.72f, strokePaint);
            canvas.drawCircle(cx, cy, gearInner, strokePaint);
            for (int i = 0; i < 8; i++) {
                float cos = GEAR_COS[i];
                float sin = GEAR_SIN[i];
                canvas.drawLine(
                        cx + gearOuter * 0.78f * cos, cy + gearOuter * 0.78f * sin,
                        cx + gearOuter * 1.15f * cos, cy + gearOuter * 1.15f * sin,
                        strokePaint);
            }
        }
    }
}
