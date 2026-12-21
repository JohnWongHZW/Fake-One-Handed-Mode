package com.johnwong.onehandedmode;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Arrays;
import java.util.List;
import io.github.libxposed.service.XposedService;

/**
 * Compact, high-contrast UI unifying One-Handed Mode and Top Window Mode under a single
 * consistent green visual theme with adaptive light/dark palettes.
 */
public final class MainActivity extends Activity implements ModuleApp.ServiceObserver {
    private boolean dark;
    private int bg, cardBg, slotBg, border, divider, ink, sub, muted;
    private int accent, onAccent, accentSoft, accentBorder;
    private int danger, dangerSoft, dangerBorder;
    private int warn, warnSoft, warnBorder;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean resumed;
    private boolean bindingUi;
    private boolean draggingSlider;
    private boolean checkingUpdate;
    private long lastLocalScaleEditAt;

    private volatile boolean sysuiConnected;
    private volatile boolean systemConnected;
    private volatile boolean handActive;
    private volatile boolean handReady;
    private volatile boolean freeformCoexist;
    private volatile boolean keyguardHookReady;
    private volatile boolean topWindowActive;
    private volatile boolean topWindowReady;
    private volatile boolean topWindowPendingAudio;

    private String sysuiDiag = "尚未连接到 SystemUI，请在 LSPosed 启用模块并勾选「系统界面 (com.android.systemui)」后重启手机。";
    private String systemDiag = "尚未连接到 system_server，请在 LSPosed 启用模块并勾选「系统框架 (system)」后重启手机。";
    private String sysuiMsg = "未激活 · 点击上方状态或主按钮查看配置指引";
    private String systemMsg = "未激活 · 请勾选「系统框架 (system)」并重启";

    private View statusDot;
    private TextView statusText, handStatusLine, topWindowStatusLine, scaleBig, sideTag, logView, updatePill;
    private LinearLayout statusPillBox;
    private Button tabHand, tabTopWindow, handToggleBtn, leftBtn, rightBtn, customScaleBtn, topWindowToggleBtn;
    private final Button[] presetBtns = new Button[3];
    private final int[] presets = {60, 70, 80};
    private final Button[] holdBtns = new Button[3];
    private final int[] holdValues = {200, 280, 380};
    private final Button[] exitBtns = new Button[2];
    private final Button[] bgBtns = new Button[2];

    private SeekBar scaleSlider;
    private PillSwitch swSwipeHold, swPullDown, swSideGestures, swKeepNav, swSettingsBtn;
    private ToggleTile tileMute, tileBright, tileWifi, tileBt, tileLoc, tileKeyguard;
    private LinearLayout handSection, topWindowSection, holdSpeedRow;
    private HandPreviewView handPreview;

    private final SharedPreferences.OnSharedPreferenceChangeListener remotePrefListener =
            (prefs, key) -> handler.post(this::reloadUiFromPrefs);

    private SharedPreferences observedPrefs;

    private final Runnable pollRunnable = new Runnable() {
        @Override public void run() {
            if (resumed) {
                pollBothEngines();
                handler.postDelayed(this, 1800);
            }
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;

        // Clean neutral slate base + unified emerald green theme across the entire app
        bg = c(dark ? "#0B0E12" : "#EEF1F5");
        cardBg = c(dark ? "#151A22" : "#FFFFFF");
        slotBg = c(dark ? "#1F2631" : "#EDF1F5");
        border = c(dark ? "#283140" : "#D9E1EB");
        divider = c(dark ? "#202835" : "#ECEFF4");
        ink = c(dark ? "#F3F6FA" : "#111827");
        sub = c(dark ? "#9AA6B8" : "#5B677A");
        muted = c(dark ? "#6B7789" : "#8A95A5");

        accent = c(dark ? "#2DD49F" : "#0E8A5C");
        onAccent = c(dark ? "#04251A" : "#FFFFFF");
        accentSoft = c(dark ? "#123128" : "#E6F7F0");
        accentBorder = c(dark ? "#1E6B4E" : "#9CE0C4");

        danger = c(dark ? "#FF7B7B" : "#D9383A");
        dangerSoft = c(dark ? "#351A1D" : "#FEECEC");
        dangerBorder = c(dark ? "#7A2E33" : "#F5B8B9");

        warn = c(dark ? "#FBBF24" : "#B45309");
        warnSoft = c(dark ? "#342711" : "#FEF5E4");
        warnBorder = c(dark ? "#785719" : "#F2CE84");

        LinearLayout root = vertical();
        root.setBackgroundColor(bg);

        LinearLayout stickyTop = vertical();
        stickyTop.setBackgroundColor(bg);
        stickyTop.setPadding(dp(14), dp(8), dp(14), dp(8));
        stickyTop.addView(buildHeader());
        space(stickyTop, 8);
        stickyTop.addView(buildModeTabs());
        root.addView(stickyTop, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(bg);
        scroll.setClipToPadding(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);

        LinearLayout page = vertical();
        page.setPadding(dp(14), dp(2), dp(14), dp(16));
        scroll.addView(page);

        handSection = buildOneHandedSection();
        topWindowSection = buildTopWindowSection();
        page.addView(handSection);
        page.addView(topWindowSection);

        space(page, 10);
        page.addView(buildToolsCard());
        space(page, 8);
        TextView footer = label("v" + Protocol.VERSION_NAME + " · GNU GPL v3.0 · 流浪本子商人", 11, muted);
        footer.setGravity(Gravity.CENTER);
        page.addView(footer);

        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            stickyTop.setPadding(dp(14) + bars.left, dp(8) + bars.top, dp(14) + bars.right, dp(8));
            page.setPadding(dp(14) + bars.left, dp(2), dp(14) + bars.right, dp(16) + bars.bottom);
            return insets;
        });

        setContentView(root);
        getWindow().getDecorView().setSystemUiVisibility(
                dark ? 0 : (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR));
        root.requestApplyInsets();

        ((ModuleApp) getApplication()).addServiceObserver(this);
        reloadUiFromPrefs();
        renderHandToggleButton();
        renderTopWindowToggleButton();
        updateHeaderPill();
        switchTab(0);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (observedPrefs != null) {
            try { observedPrefs.unregisterOnSharedPreferenceChangeListener(remotePrefListener); } catch (Throwable ignored) {}
        }
        ((ModuleApp) getApplication()).removeServiceObserver(this);
        super.onDestroy();
    }

    @Override public void onServiceChanged(XposedService service) {
        if (observedPrefs != null) {
            try { observedPrefs.unregisterOnSharedPreferenceChangeListener(remotePrefListener); } catch (Throwable ignored) {}
        }
        observedPrefs = ((ModuleApp) getApplication()).getActivePreferences();
        try { observedPrefs.registerOnSharedPreferenceChangeListener(remotePrefListener); } catch (Throwable ignored) {}
        reloadUiFromPrefs();
        updateHeaderPill();
    }

    private View buildHeader() {
        LinearLayout header = row();
        ImageView icon = new ImageView(this);
        icon.setImageResource(res("hand_icon", "drawable"));
        icon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        icon.setBackground(box(cardBg, border, 11, 1));
        icon.setClipToOutline(true);
        header.addView(icon, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout titles = vertical();
        titles.setPadding(dp(10), 0, dp(8), 0);
        TextView title = label("伪单手模式", 18, ink);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        titles.addView(title);
        titles.addView(label("原生等比缩屏", 11, sub));
        header.addView(titles, new LinearLayout.LayoutParams(0, -2, 1));

        statusPillBox = row();
        statusPillBox.setPadding(dp(10), dp(6), dp(11), dp(6));
        statusDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.rightMargin = dp(6);
        statusPillBox.addView(statusDot, dotLp);
        statusText = label("检测中", 12, ink);
        statusText.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        statusPillBox.addView(statusText);
        statusPillBox.setOnClickListener(v -> showEngineStatusDialog());
        header.addView(statusPillBox);
        return header;
    }

    private View buildToolsCard() {
        LinearLayout boxCard = card(14);
        LinearLayout top = row();
        TextView title = label("快捷工具与诊断", 13, sub);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

        updatePill = label("检查更新", 12, accent);
        updatePill.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        updatePill.setPadding(dp(10), dp(4), dp(10), dp(4));
        updatePill.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x1F000000),
                box(accentSoft, accentBorder, 999, 1),
                null));
        updatePill.setOnClickListener(v -> onCheckUpdates());
        LinearLayout.LayoutParams updLp = new LinearLayout.LayoutParams(-2, -2);
        updLp.rightMargin = dp(6);
        top.addView(updatePill, updLp);

        TextView emergency = label("一键恢复", 12, danger);
        emergency.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        emergency.setPadding(dp(10), dp(4), dp(10), dp(4));
        emergency.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x1F000000),
                box(dangerSoft, dangerBorder, 999, 1),
                null));
        emergency.setOnClickListener(v -> emergencyRestore());
        top.addView(emergency);
        boxCard.addView(top);
        space(boxCard, 8);

        ComponentName alias = new ComponentName(this, Protocol.PACKAGE + ".LauncherAlias");
        boolean hidden = getPackageManager().getComponentEnabledSetting(alias)
                == PackageManager.COMPONENT_ENABLED_STATE_DISABLED;

        PillSwitch swHide = addToggleRow(boxCard, "隐藏桌面图标",
                "隐藏后可从 LSPosed 或单手空白区设置按钮打开", accent,
                on -> toggleLauncherIcon(alias, on));
        bindingUi = true;
        swHide.setChecked(hidden, false);
        bindingUi = false;
        space(boxCard, 6);

        LinearLayout row1 = row();
        Button tileBtn = segmentBtn("添加磁贴", this::requestAddTile);
        Button logBtn = segmentBtn("运行日志", this::showLogsDialog);
        Button helpBtn = segmentBtn("教程", this::showHelpDialog);
        Button aboutBtn = segmentBtn("关于", this::showAboutDialog);
        Button[] btns = {tileBtn, logBtn, helpBtn, aboutBtn};
        for (int i = 0; i < btns.length; i++) {
            styleSegment(btns[i], false);
            btns[i].setTextSize(12);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(34), 1);
            if (i < btns.length - 1) lp.rightMargin = dp(6);
            row1.addView(btns[i], lp);
        }
        boxCard.addView(row1);
        return boxCard;
    }

    private void toggleLauncherIcon(ComponentName alias, boolean hide) {
        try {
            getPackageManager().setComponentEnabledSetting(
                    alias,
                    hide ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                            : PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            Toast.makeText(this, hide ? "桌面图标已隐藏，可从 LSPosed 或单手设置按钮打开" : "桌面图标已恢复", Toast.LENGTH_LONG).show();
        } catch (RuntimeException e) {
            Toast.makeText(this, "图标设置失败", Toast.LENGTH_SHORT).show();
        }
    }

    private View buildModeTabs() {
        LinearLayout bar = row();
        bar.setBackground(box(slotBg, border, 14, 1));
        bar.setPadding(dp(3), dp(3), dp(3), dp(3));
        tabHand = tabButton("单手模式", () -> switchTab(0));
        tabTopWindow = tabButton("顶窗模式", () -> switchTab(1));
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(36), 1);
        lp1.rightMargin = dp(3);
        bar.addView(tabHand, lp1);
        bar.addView(tabTopWindow, new LinearLayout.LayoutParams(0, dp(36), 1));
        return bar;
    }

    private LinearLayout buildOneHandedSection() {
        LinearLayout col = vertical();

        // Card 1: Preview + Core Controls + Scale
        LinearLayout hero = card(12);
        LinearLayout top = row();
        top.setGravity(Gravity.CENTER_VERTICAL);

        handPreview = new HandPreviewView(this);
        LinearLayout.LayoutParams prevLp = new LinearLayout.LayoutParams(dp(72), dp(122));
        prevLp.rightMargin = dp(12);
        top.addView(handPreview, prevLp);

        LinearLayout right = vertical();
        LinearLayout numRow = row();
        scaleBig = label("65%", 26, ink);
        scaleBig.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        numRow.addView(scaleBig);
        sideTag = label("贴靠右下", 11, accent);
        sideTag.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        sideTag.setPadding(dp(8), dp(2), dp(8), dp(2));
        sideTag.setBackground(box(accentSoft, accentBorder, 10, 1));
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(-2, -2);
        tagLp.leftMargin = dp(8);
        numRow.addView(sideTag, tagLp);
        right.addView(numRow);
        space(right, 6);

        LinearLayout sideRow = row();
        leftBtn = segmentBtn("左手模式", () -> saveSide(true));
        rightBtn = segmentBtn("右手模式", () -> saveSide(false));
        addPair(sideRow, leftBtn, rightBtn, 34);
        right.addView(sideRow);
        space(right, 6);

        handToggleBtn = actionBtn("开启单手模式", this::onClickHandToggle);
        right.addView(handToggleBtn, new LinearLayout.LayoutParams(-1, dp(40)));

        handStatusLine = label(sysuiMsg, 11, sub);
        handStatusLine.setPadding(dp(2), dp(4), dp(2), 0);
        right.addView(handStatusLine);

        top.addView(right, new LinearLayout.LayoutParams(0, -2, 1));
        hero.addView(top);

        addDivider(hero, 8);

        LinearLayout presetRow = row();
        for (int i = 0; i < presets.length; i++) {
            final int val = presets[i];
            presetBtns[i] = segmentBtn(val + "%", () -> saveScalePercent(val));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(32), 1);
            lp.rightMargin = dp(6);
            presetRow.addView(presetBtns[i], lp);
        }
        customScaleBtn = segmentBtn("自定义", this::showCustomScaleDialog);
        presetRow.addView(customScaleBtn, new LinearLayout.LayoutParams(0, dp(32), 1.15f));
        hero.addView(presetRow);
        space(hero, 4);

        scaleSlider = new SeekBar(this);
        scaleSlider.setMax(Protocol.MAX_PERCENT - Protocol.MIN_PERCENT);
        scaleSlider.setProgressTintList(ColorStateList.valueOf(accent));
        scaleSlider.setThumbTintList(ColorStateList.valueOf(accent));
        scaleSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int p = Protocol.MIN_PERCENT + progress;
                scaleBig.setText(p + "%");
                handPreview.setScalePercent(p);
                if (fromUser) renderScaleButtons(p);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {
                draggingSlider = true;
            }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                draggingSlider = false;
                saveScalePercent(Protocol.MIN_PERCENT + seekBar.getProgress());
            }
        });
        hero.addView(scaleSlider);
        hero.addView(label("40%–85% 等比缩放 · 单手空白侧边上下滑实时调节", 11, sub));
        col.addView(hero);
        space(col, 8);

        // Card 2: Gestures & Appearance
        LinearLayout gCard = card(12);
        TextView gTitle = label("手势与显示", 13, sub);
        gTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        gCard.addView(gTitle);
        space(gCard, 2);

        swSwipeHold = addToggleRow(gCard, "底部横滑停顿呼出",
                "底边左/右滑停顿贴角，快速横滑照常切应用",
                accent, on -> updateBoolPref(Protocol.KEY_GESTURE_SWIPE_HOLD, on, true));

        holdSpeedRow = row();
        holdSpeedRow.setPadding(0, dp(2), 0, dp(4));
        String[] holdNames = {"灵敏 0.2s", "标准 0.28s", "防误触 0.38s"};
        for (int i = 0; i < holdValues.length; i++) {
            final int ms = holdValues[i];
            holdBtns[i] = segmentBtn(holdNames[i], () -> updateIntPref(Protocol.KEY_SWIPE_HOLD_MS, ms));
            holdBtns[i].setTextSize(12);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(30), 1);
            if (i < holdValues.length - 1) lp.rightMargin = dp(6);
            holdSpeedRow.addView(holdBtns[i], lp);
        }
        gCard.addView(holdSpeedRow);

        addDivider(gCard, 1);
        swPullDown = addToggleRow(gCard, "底部下拉呼出",
                "左/右半区下拉分别进左/右手（兼容隐藏小白条）",
                accent, on -> updateBoolPref(Protocol.KEY_GESTURE_PULL_DOWN, on, false));

        addDivider(gCard, 1);
        swSideGestures = addToggleRow(gCard, "侧边调大小与换手",
                "空白侧边上下滑调比例 · 向小屏横滑丝滑换手",
                accent, on -> updateBoolPref(Protocol.KEY_SIDE_GESTURES, on, false));

        addDivider(gCard, 1);
        swKeepNav = addToggleRow(gCard, "保留桌面与多任务手势",
                "单手状态下仍可正常上滑回桌面与进最近任务",
                accent, on -> updateBoolPref(Protocol.KEY_KEEP_NAV_GESTURES, on, false));

        addDivider(gCard, 1);
        swSettingsBtn = addToggleRow(gCard, "空白区悬浮设置按钮",
                "不遮挡小屏，点击即可打开模块设置",
                accent, on -> updateBoolPref(Protocol.KEY_SHOW_SETTINGS_BTN, on, false));

        addDivider(gCard, 5);
        LinearLayout exitBar = row();
        exitBar.addView(label("退出方式", 13, ink), new LinearLayout.LayoutParams(dp(64), -2));
        LinearLayout exitGroup = row();
        exitBtns[0] = segmentBtn("双击空白", () -> updateBoolPref(Protocol.KEY_EXIT_DOUBLE_TAP, true, false));
        exitBtns[1] = segmentBtn("单击空白", () -> updateBoolPref(Protocol.KEY_EXIT_DOUBLE_TAP, false, false));
        addPair(exitGroup, exitBtns[0], exitBtns[1], 30);
        exitBar.addView(exitGroup, new LinearLayout.LayoutParams(0, -2, 1));
        gCard.addView(exitBar);

        space(gCard, 6);
        LinearLayout bgBar = row();
        bgBar.addView(label("空白背景", 13, ink), new LinearLayout.LayoutParams(dp(64), -2));
        LinearLayout bgGroup = row();
        bgBtns[0] = segmentBtn("深邃纯黑", () -> updateIntPref(Protocol.KEY_BG_STYLE, Protocol.BG_BLACK));
        bgBtns[1] = segmentBtn("模糊壁纸", () -> updateIntPref(Protocol.KEY_BG_STYLE, Protocol.BG_BLUR_WALLPAPER));
        addPair(bgGroup, bgBtns[0], bgBtns[1], 30);
        bgBar.addView(bgGroup, new LinearLayout.LayoutParams(0, -2, 1));
        gCard.addView(bgBar);

        col.addView(gCard);
        return col;
    }

    private LinearLayout buildTopWindowSection() {
        LinearLayout col = vertical();

        LinearLayout hero = card(14);
        hero.addView(label("横屏靠摄像头侧 1/3 投屏 · 右侧纯黑 · 熄屏不退出", 12, sub));
        space(hero, 10);

        hero.addView(new TopWindowPreviewView(this), new LinearLayout.LayoutParams(-1, dp(152)));
        space(hero, 12);

        topWindowToggleBtn = actionBtn("开启顶窗模式", this::onClickTopWindowToggle);
        hero.addView(topWindowToggleBtn, new LinearLayout.LayoutParams(-1, dp(46)));

        topWindowStatusLine = label(systemMsg, 11, sub);
        topWindowStatusLine.setPadding(dp(2), dp(6), dp(2), 0);
        hero.addView(topWindowStatusLine);
        col.addView(hero);
        space(col, 10);

        // 2x3 Interactive Tile Grid: all 6 toggles default OFF, unified green theme
        LinearLayout envCard = card(14);
        LinearLayout envHead = row();
        TextView envTitle = label("开启时附加管控", 14, sub);
        envTitle.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        envHead.addView(envTitle, new LinearLayout.LayoutParams(0, -2, 1));
        envHead.addView(label("默认全关 · 退出恢复", 11, accent));
        envCard.addView(envHead);
        space(envCard, 10);

        tileMute = new ToggleTile(this, "媒体静音", "仅静当前通道", accent, accentSoft, accentBorder,
                on -> updateBoolPref(Protocol.KEY_TOP_WINDOW_MUTE_MEDIA, on, false));
        tileBright = new ToggleTile(this, "关自动亮度", "切手动防突变", accent, accentSoft, accentBorder,
                on -> updateBoolPref(Protocol.KEY_TOP_WINDOW_DISABLE_AUTO_BRIGHTNESS, on, false));
        tileWifi = new ToggleTile(this, "关闭 Wi-Fi", "退出恢复连接", accent, accentSoft, accentBorder,
                on -> updateBoolPref(Protocol.KEY_TOP_WINDOW_DISABLE_WIFI, on, false));
        tileBt = new ToggleTile(this, "关闭蓝牙", "退出恢复状态", accent, accentSoft, accentBorder,
                on -> updateBoolPref(Protocol.KEY_TOP_WINDOW_DISABLE_BLUETOOTH, on, false));
        tileLoc = new ToggleTile(this, "关闭定位", "退出恢复定位", accent, accentSoft, accentBorder,
                on -> updateBoolPref(Protocol.KEY_TOP_WINDOW_DISABLE_LOCATION, on, false));
        tileKeyguard = new ToggleTile(this, "屏蔽锁屏验证", "上滑免密直解", accent, accentSoft, accentBorder,
                this::onToggleKeyguardBypass);

        addTilePair(envCard, tileMute, tileBright);
        space(envCard, 8);
        addTilePair(envCard, tileWifi, tileBt);
        space(envCard, 8);
        addTilePair(envCard, tileLoc, tileKeyguard);

        col.addView(envCard);
        return col;
    }

    private void switchTab(int index) {
        handSection.setVisibility(index == 0 ? View.VISIBLE : View.GONE);
        topWindowSection.setVisibility(index == 1 ? View.VISIBLE : View.GONE);
        styleTab(tabHand, index == 0, accent, onAccent);
        styleTab(tabTopWindow, index == 1, accent, onAccent);
    }

    private void onClickHandToggle() {
        if (!handReady) {
            showEngineStatusDialog();
            return;
        }
        boolean wasTopWindow = topWindowActive;
        ModuleConfig cfg = readConfig();
        Intent req = new Intent().putExtra("op", "hand_toggle").putExtras(cfg.toBundle());
        ControlBridge.requestSysUi(this, req, b -> {
            onSysUiReply(b);
            if (wasTopWindow) {
                handler.postDelayed(() -> ControlBridge.requestSystem(this, "status", this::onSystemReply), 250L);
            }
        });
    }

    private void onClickTopWindowToggle() {
        if (!topWindowReady || (!topWindowActive && !handReady)) {
            showEngineStatusDialog();
            return;
        }
        ModuleConfig cfg = readConfig();
        Intent req = new Intent().putExtra("op", "toggle").putExtras(cfg.toBundle());
        ControlBridge.requestSystem(this, req, this::onSystemReply);
    }

    private void onToggleKeyguardBypass(boolean wantEnable) {
        if (!wantEnable) {
            updateBoolPref(Protocol.KEY_TOP_WINDOW_BYPASS_KEYGUARD, false, false);
            return;
        }
        SharedPreferences local = ((ModuleApp) getApplication()).getLocalPreferences();
        if (local.getBoolean(Protocol.KEY_TOP_WINDOW_BYPASS_WARNED, false)) {
            updateBoolPref(Protocol.KEY_TOP_WINDOW_BYPASS_KEYGUARD, true, false);
            return;
        }
        bindingUi = true;
        tileKeyguard.setChecked(false, false);
        bindingUi = false;
        new AlertDialog.Builder(this)
                .setTitle("安全风险提示 · 屏蔽锁屏密码验证")
                .setMessage(
                        "开启后，在「顶窗模式」运行期间，锁屏将临时跳过密码、指纹、人脸及环境信任验证，任何拿到手机的人均可直接上滑解锁。\n\n"
                                + "安全边界：\n"
                                + "• 仅在 SystemUI 内存 Hook 层临时生效，不修改或清除系统锁屏密码；\n"
                                + "• 关闭模式、连按 3 次音量减或重启手机后立即恢复原锁屏保护；\n"
                                + "• 本模块不收集任何用户数据，仅在手动点击「检查更新」时请求 GitHub Releases。\n\n"
                                + "请确认仅在本人可控环境下使用。")
                .setNegativeButton("取消", null)
                .setPositiveButton("我已知晓风险并开启", (d, w) -> {
                    local.edit().putBoolean(Protocol.KEY_TOP_WINDOW_BYPASS_WARNED, true).apply();
                    bindingUi = true;
                    tileKeyguard.setChecked(true, true);
                    bindingUi = false;
                    updateBoolPref(Protocol.KEY_TOP_WINDOW_BYPASS_KEYGUARD, true, false);
                })
                .show();
    }

    private ModuleConfig readConfig() {
        return ModuleConfig.fromPreferences(((ModuleApp) getApplication()).getActivePreferences());
    }

    private void reloadUiFromPrefs() {
        ModuleConfig cfg = readConfig();
        bindingUi = true;
        try {
            scaleSlider.setProgress(cfg.percent - Protocol.MIN_PERCENT);
            scaleBig.setText(cfg.percent + "%");
            sideTag.setText(cfg.left ? "贴靠左下" : "贴靠右下");
            renderSideButtons(cfg.left);
            renderScaleButtons(cfg.percent);
            renderHoldButtons(cfg.swipeHoldMs);
            renderExitButtons(cfg.exitDoubleTap);
            renderBgButtons(cfg.bgStyle);
            handPreview.update(cfg.percent, cfg.left, cfg.bgStyle);

            swSwipeHold.setChecked(cfg.gestureSwipeHold, false);
            holdSpeedRow.setVisibility(cfg.gestureSwipeHold ? View.VISIBLE : View.GONE);
            swPullDown.setChecked(cfg.gesturePullDown, false);
            swSideGestures.setChecked(cfg.sideGestures, false);
            swKeepNav.setChecked(cfg.keepNavGestures, false);
            swSettingsBtn.setChecked(cfg.showSettingsBtn, false);

            tileMute.setChecked(cfg.topWindowMuteMedia, false);
            tileBright.setChecked(cfg.topWindowDisableAutoBrightness, false);
            tileWifi.setChecked(cfg.topWindowDisableWifi, false);
            tileBt.setChecked(cfg.topWindowDisableBluetooth, false);
            tileLoc.setChecked(cfg.topWindowDisableLocation, false);
            tileKeyguard.setChecked(cfg.topWindowBypassKeyguard, false);
        } finally {
            bindingUi = false;
        }
    }

    private void saveSide(boolean left) {
        writeBothPrefs(ed -> ed.putString(Protocol.KEY_SIDE, left ? "left" : "right"));
        reloadUiFromPrefs();
        pushConfigToEngines();
    }

    private void saveScalePercent(int percent) {
        int clamped = Geometry.clampPercent(percent);
        lastLocalScaleEditAt = SystemClock.uptimeMillis();
        ModuleApp app = (ModuleApp) getApplication();
        ModuleConfig.writeScale(this, app.getActivePreferences(), clamped);
        if (app.getLocalPreferences() != app.getActivePreferences()) {
            ModuleConfig.writeScale(this, app.getLocalPreferences(), clamped);
        }
        reloadUiFromPrefs();
        pushConfigToEngines();
    }

    private void updateBoolPref(String key, boolean value, boolean toggleHoldRow) {
        writeBothPrefs(ed -> ed.putBoolean(key, value));
        if (toggleHoldRow) holdSpeedRow.setVisibility(value ? View.VISIBLE : View.GONE);
        reloadUiFromPrefs();
        pushConfigToEngines();
    }

    private void updateIntPref(String key, int value) {
        writeBothPrefs(ed -> ed.putInt(key, value));
        reloadUiFromPrefs();
        pushConfigToEngines();
    }

    private interface PrefEdit {
        void apply(SharedPreferences.Editor ed);
    }

    private void writeBothPrefs(PrefEdit op) {
        ModuleApp app = (ModuleApp) getApplication();
        SharedPreferences active = app.getActivePreferences();
        SharedPreferences local = app.getLocalPreferences();
        try {
            SharedPreferences.Editor ed = active.edit();
            op.apply(ed);
            ed.commit();
        } catch (Throwable ignored) {}
        if (local != active) {
            SharedPreferences.Editor ed2 = local.edit();
            op.apply(ed2);
            ed2.commit();
        }
    }

    private void pushConfigToEngines() {
        Bundle cfgBundle = readConfig().toBundle();
        ControlBridge.requestSysUi(this, new Intent().putExtra("op", "save_config").putExtras(cfgBundle), this::onSysUiReply);
        ControlBridge.requestSystem(this, new Intent().putExtra("op", "save_config").putExtras(cfgBundle), this::onSystemReply);
    }

    private void emergencyRestore() {
        ControlBridge.requestSysUi(this, "hand_stop", this::onSysUiReply);
        ControlBridge.requestSystem(this, "emergency_stop", this::onSystemReply);
        Toast.makeText(this, "已向双引擎发送紧急恢复指令", Toast.LENGTH_SHORT).show();
    }

    private void pollBothEngines() {
        ControlBridge.requestSysUi(this, "status", this::onSysUiReply);
        ControlBridge.requestSystem(this, "status", this::onSystemReply);
    }

    private void onSysUiReply(Bundle b) {
        if (isFinishing() || isDestroyed()) return;
        sysuiConnected = b.getBoolean("sysuiConnected");
        handReady = sysuiConnected && b.getBoolean("handReady");
        handActive = sysuiConnected && b.getBoolean("handActive");
        freeformCoexist = sysuiConnected && b.getBoolean("freeformCoexist");
        keyguardHookReady = sysuiConnected && b.getBoolean("keyguardHookReady");
        sysuiMsg = b.getString("message", sysuiMsg);
        if (b.containsKey("diagnostics")) sysuiDiag = b.getString("diagnostics");

        if (sysuiConnected && !draggingSlider && b.containsKey("percent")
                && (SystemClock.uptimeMillis() - lastLocalScaleEditAt) > 2500L) {
            int remotePct = Geometry.clampPercent(b.getInt("percent", Protocol.DEFAULT_PERCENT));
            int curPct = Protocol.MIN_PERCENT + scaleSlider.getProgress();
            if (remotePct != curPct) {
                bindingUi = true;
                try {
                    scaleSlider.setProgress(remotePct - Protocol.MIN_PERCENT);
                    scaleBig.setText(remotePct + "%");
                    renderScaleButtons(remotePct);
                    handPreview.setScalePercent(remotePct);
                } finally {
                    bindingUi = false;
                }
            }
        }

        renderHandToggleButton();
        renderTopWindowToggleButton();
        updateHandStatusLine();
        updateHeaderPill();
        refreshLogView();
    }

    private void onSystemReply(Bundle b) {
        if (isFinishing() || isDestroyed()) return;
        systemConnected = b.getBoolean("systemConnected");
        topWindowActive = systemConnected && b.getBoolean("active");
        topWindowReady = systemConnected && (b.getBoolean("ready") || topWindowActive);
        topWindowPendingAudio = systemConnected && b.getBoolean("pendingAudio");
        systemMsg = b.getString("message", systemMsg);
        if (b.containsKey("diagnostics")) {
            systemDiag = b.getString("diagnostics") + "\n" + b.getString("runtime", "");
        }

        renderTopWindowToggleButton();
        topWindowStatusLine.setText(systemMsg);
        updateHandStatusLine();
        updateHeaderPill();
        refreshLogView();
    }

    private void updateHandStatusLine() {
        if (topWindowActive) {
            handStatusLine.setText("顶窗模式运行中 · 点击开启将自动退出顶窗并切入单手");
        } else {
            String extra = handReady
                    ? (freeformCoexist ? " · 小窗/分屏兼容就绪" : " · 原生 WMShell 就绪")
                    : "";
            handStatusLine.setText(sysuiMsg + extra);
        }
    }

    private void renderHandToggleButton() {
        if (handActive) {
            handToggleBtn.setText("退出单手模式");
            styleSolid(handToggleBtn, danger, Color.WHITE, 12);
        } else if (handReady) {
            handToggleBtn.setText("开启单手模式");
            styleSolid(handToggleBtn, accent, onAccent, 12);
        } else {
            handToggleBtn.setText("尚未激活 · 查看启用指引");
            styleOutlineColored(handToggleBtn, sub, slotBg, border, 12);
        }
    }

    private void renderTopWindowToggleButton() {
        if (topWindowActive) {
            topWindowToggleBtn.setText("关闭顶窗模式并恢复原状");
            styleSolid(topWindowToggleBtn, danger, Color.WHITE, 12);
        } else if (topWindowReady && handReady) {
            topWindowToggleBtn.setText("开启顶窗模式");
            styleSolid(topWindowToggleBtn, accent, onAccent, 12);
        } else {
            topWindowToggleBtn.setText("双引擎未就绪 · 查看启用指引");
            styleOutlineColored(topWindowToggleBtn, sub, slotBg, border, 12);
        }
    }

    private void updateHeaderPill() {
        if (handActive) {
            setPill("单手运行中", accent, accentSoft, accentBorder, accent);
        } else if (topWindowActive) {
            setPill("顶窗运行中", accent, accentSoft, accentBorder, accent);
        } else if (sysuiConnected && systemConnected) {
            setPill("双引擎就绪", accent, accentSoft, accentBorder, accent);
        } else if (sysuiConnected || systemConnected) {
            setPill("部分作用域", warn, warnSoft, warnBorder, warn);
        } else {
            setPill("未激活", danger, dangerSoft, dangerBorder, danger);
        }
    }

    private void setPill(String text, int fg, int fill, int stroke, int dotColor) {
        statusText.setText(text);
        statusText.setTextColor(fg);
        statusPillBox.setBackground(box(fill, stroke, 16, 1));
        statusDot.setBackground(box(dotColor, dotColor, 4, 0));
    }

    private void showEngineStatusDialog() {
        XposedService svc = ((ModuleApp) getApplication()).getXposedService();
        StringBuilder sb = new StringBuilder();
        sb.append("• SystemUI 单手引擎：").append(sysuiConnected ? "已就绪 (v" + Protocol.VERSION_NAME + ")"
                : "未连接（需勾选 com.android.systemui 并重启）").append('\n');
        sb.append("• 系统框架引擎：").append(systemConnected ? "已就绪 (v" + Protocol.VERSION_NAME + ")"
                : "未连接（需勾选 system 并重启）").append('\n');
        sb.append("• 配置通道：").append(svc != null ? svc.getFrameworkName() + " API " + svc.getApiVersion() : "签名广播同步").append('\n');
        sb.append("• 小米/一加小窗共存：").append(freeformCoexist ? "已启用" : "待连接").append('\n');
        sb.append("• 锁屏密码屏蔽钩子：").append(keyguardHookReady ? "已就绪" : "待连接").append('\n');
        if (topWindowPendingAudio) {
            sb.append("\n检测到待恢复的音频/硬件状态，请点击「一键恢复」。");
        }

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("模块激活与引擎状态")
                .setMessage(sb.toString())
                .setPositiveButton("确定", null);
        if (svc != null && (!sysuiConnected || !systemConnected)) {
            builder.setNeutralButton("请求推荐作用域", (d, w) -> {
                try {
                    List<String> targets = Arrays.asList("system", "com.android.systemui");
                    svc.requestScope(targets, new XposedService.OnScopeEventListener() {
                        @Override public void onScopeRequestApproved(List<String> approved) {
                            handler.post(() -> Toast.makeText(MainActivity.this,
                                    "作用域已批准，请重启手机生效", Toast.LENGTH_LONG).show());
                        }
                        @Override public void onScopeRequestFailed(String msg) {
                            handler.post(() -> Toast.makeText(MainActivity.this,
                                    "作用域请求未通过：" + msg, Toast.LENGTH_LONG).show());
                        }
                    });
                } catch (Throwable t) {
                    Toast.makeText(this, "请在 LSPosed 手动勾选「系统框架」与「系统界面」", Toast.LENGTH_LONG).show();
                }
            });
        }
        builder.show();
    }

    private void showCustomScaleDialog() {
        ModuleConfig cfg = readConfig();
        EditText input = new EditText(this);
        input.setText(Integer.toString(cfg.percent));
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setSelectAllOnFocus(true);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("自定义缩放比例")
                .setMessage("输入 " + Protocol.MIN_PERCENT + "–" + Protocol.MAX_PERCENT + " 的整数百分比。")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("应用", null)
                .create();
        dialog.setOnShowListener(x -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            try {
                int val = Integer.parseInt(input.getText().toString().trim());
                Geometry.percentScale(val);
                saveScalePercent(val);
                dialog.dismiss();
            } catch (RuntimeException e) {
                input.setError("请输入 " + Protocol.MIN_PERCENT + "–" + Protocol.MAX_PERCENT + " 之间的整数");
            }
        }));
        dialog.show();
    }

    private void requestAddTile() {
        String[] items = {"伪单手模式磁贴（一键开关单手模式）", "顶窗模式磁贴（一键横屏顶窗与恢复）"};
        new AlertDialog.Builder(this)
                .setTitle("添加快捷设置磁贴")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        requestAddSingleTile(HandTileService.class, "伪单手模式", "ic_tile_hand");
                    } else {
                        requestAddSingleTile(TopWindowTileService.class, "顶窗模式", "ic_tile_top_window");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void requestAddSingleTile(Class<?> serviceClass, String title, String iconName) {
        StatusBarManager manager = getSystemService(StatusBarManager.class);
        try {
            manager.requestAddTileService(
                    new ComponentName(this, serviceClass),
                    title,
                    Icon.createWithResource(this, res(iconName, "drawable")),
                    getMainExecutor(),
                    result -> Toast.makeText(this, "可在控制中心编辑页面找到「" + title + "」", Toast.LENGTH_LONG).show());
        } catch (RuntimeException e) {
            Toast.makeText(this, "请打开控制中心 → 编辑，手动添加「" + title + "」", Toast.LENGTH_LONG).show();
        }
    }

    private String combinedLogs() {
        return "=== SystemUI 单手引擎 ===\n" + sysuiDiag + "\n\n=== system_server 框架引擎 ===\n" + systemDiag;
    }

    private void refreshLogView() {
        if (logView != null) logView.setText(combinedLogs());
    }

    private void showLogsDialog() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(bg);
        TextView tv = label(combinedLogs(), 11, ink);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(dp(16), dp(12), dp(16), dp(16));
        sv.addView(tv);
        logView = tv;
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("双进程运行日志")
                .setView(sv)
                .setNegativeButton("关闭", null)
                .setNeutralButton("清理日志", null)
                .setPositiveButton("复制全部", (dlg, w) -> {
                    getSystemService(ClipboardManager.class).setPrimaryClip(
                            ClipData.newPlainText("伪单手模式日志", combinedLogs()));
                    Toast.makeText(this, "日志已复制到剪贴板", Toast.LENGTH_SHORT).show();
                })
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            ControlBridge.requestSysUi(this, "clear_logs", this::onSysUiReply);
            ControlBridge.requestSystem(this, "clear_logs", this::onSystemReply);
            Toast.makeText(this, "已清理日志", Toast.LENGTH_SHORT).show();
        }));
        d.setOnDismissListener(x -> { if (logView == tv) logView = null; });
        d.show();
    }

    private void showHelpDialog() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(bg);
        TextView body = label(
                "一、LSPosed 作用域\n"
                        + "在 LSPosed 启用模块并勾选「系统框架 (system)」与「系统界面 (com.android.systemui)」，重启手机生效。\n\n"
                        + "二、底部横滑停顿呼出\n"
                        + "沿屏幕底边向左滑并停顿约 0.28s（轻震）贴左下角；向右滑停顿贴右下角。普通快速横滑照常切应用。\n\n"
                        + "三、底部下拉与空白侧边手势\n"
                        + "• 底部左/右半区下拉进左/右手模式（兼容隐藏小白条）。\n"
                        + "• 空白侧边上下滑实时无级缩放；向小屏横滑丝滑换手。\n"
                        + "• 双击（或单击）空白区退出；点击悬浮齿轮进入设置。\n\n"
                        + "四、顶窗模式\n"
                        + "横屏时在靠摄像头侧 1/3 区域等比显示完整竖屏界面，右侧 2/3 纯黑防误触，熄屏不退出。支持小屏四边手势与顶部左右下拉控制中心/通知栏，以及按需开启的六项硬件/锁屏附加管控（默认全关，退出自动恢复）。\n\n"
                        + "五、全局应急恢复\n"
                        + "任意模式下 2 秒内连按 3 次音量减即可退出并还原全部状态。\n\n"
                        + "六、外部广播（Tasker / 捷径）\n"
                        + "• 开启：com.johnwong.onehandedmode.action.START（extra: side=left|right）\n"
                        + "• 退出：com.johnwong.onehandedmode.action.STOP",
                13, ink);
        body.setPadding(dp(18), dp(12), dp(18), dp(18));
        sv.addView(body);
        new AlertDialog.Builder(this)
                .setTitle("使用教程")
                .setView(sv)
                .setNegativeButton("关闭", null)
                .setPositiveButton("一键恢复", (d, w) -> emergencyRestore())
                .show();
    }

    private void showAboutDialog() {
        new AlertDialog.Builder(this)
                .setTitle("关于 伪单手模式 v" + Protocol.VERSION_NAME)
                .setMessage(
                        "作者：流浪本子商人\n"
                                + "协议：GNU General Public License v3.0 (GPL-3.0)\n"
                                + "包名：" + Protocol.PACKAGE + "\n\n"
                                + "说明：仅在 Redmi K90 Pro Max 实机实测，本项目由 AI 辅助开发，如有问题欢迎附机型与系统版本提交 Issue 或 PR，会尽量跟进修复。\n\n"
                                + "特别致谢与参考项目：\n"
                                + "• https://github.com/wushidia/OnehandedMode 及分支项目 (GPL-3.0)\n"
                                + "• Android Open Source Project (Apache-2.0)\n"
                                + "• libxposed API & Service (Apache-2.0)")
                .setNegativeButton("关闭", null)
                .setNeutralButton("检查更新", (d, w) -> onCheckUpdates())
                .setPositiveButton("项目仓库", (d, w) -> openUrl(Protocol.REPO_URL))
                .show();
    }

    private void onCheckUpdates() {
        if (checkingUpdate) {
            Toast.makeText(this, "正在检查更新，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        checkingUpdate = true;
        if (updatePill != null) {
            updatePill.setText("检测中…");
            updatePill.setEnabled(false);
        }
        UpdateChecker.checkLatest(res -> {
            checkingUpdate = false;
            if (isFinishing() || isDestroyed()) return;
            if (updatePill != null) {
                updatePill.setText("检查更新");
                updatePill.setEnabled(true);
            }
            showUpdateResultDialog(res);
        });
    }

    private void showUpdateResultDialog(UpdateChecker.Result res) {
        if (!res.ok) {
            new AlertDialog.Builder(this)
                    .setTitle("检查更新失败")
                    .setMessage(res.error)
                    .setNegativeButton("关闭", null)
                    .setNeutralButton("重试", (d, w) -> onCheckUpdates())
                    .setPositiveButton("打开 Releases", (d, w) -> openUrl(res.releaseUrl))
                    .show();
            return;
        }
        if (res.noReleaseYet) {
            new AlertDialog.Builder(this)
                    .setTitle("暂无已发布版本")
                    .setMessage("GitHub 仓库当前尚未发布 Release。\n当前本地版本：v" + Protocol.VERSION_NAME)
                    .setNegativeButton("关闭", null)
                    .setPositiveButton("打开仓库", (d, w) -> openUrl(Protocol.REPO_URL))
                    .show();
            return;
        }
        if (!res.hasUpdate) {
            new AlertDialog.Builder(this)
                    .setTitle("已是最新版本")
                    .setMessage("当前版本：v" + Protocol.VERSION_NAME
                            + "\nGitHub 最新版本：v" + res.latestVersion)
                    .setNegativeButton("确定", null)
                    .setPositiveButton("查看 Releases", (d, w) -> openUrl(res.releaseUrl))
                    .show();
            return;
        }

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(bg);
        StringBuilder msg = new StringBuilder();
        msg.append("当前版本：v").append(Protocol.VERSION_NAME)
                .append("  →  最新版本：v").append(res.latestVersion).append('\n');
        if (!res.title.isEmpty()) {
            msg.append("发布标题：").append(res.title).append('\n');
        }
        if (!res.apkName.isEmpty()) {
            msg.append("安装包：").append(res.apkName).append('\n');
        }
        if (!res.notes.isEmpty()) {
            String notes = res.notes.length() > 1600
                    ? res.notes.substring(0, 1600) + "\n…（完整内容请前往 Release 查看）"
                    : res.notes;
            msg.append("\n更新日志：\n").append(notes);
        }
        TextView body = label(msg.toString(), 12, ink);
        body.setPadding(dp(18), dp(12), dp(18), dp(16));
        sv.addView(body);

        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle("发现新版本 v" + res.latestVersion)
                .setView(sv)
                .setNegativeButton("稍后再说", null);
        if (!res.apkUrl.isEmpty()) {
            builder.setNeutralButton("查看 Release", (d, w) -> openUrl(res.releaseUrl))
                    .setPositiveButton("下载 APK", (d, w) -> openUrl(res.apkUrl));
        } else {
            builder.setPositiveButton("前往下载", (d, w) -> openUrl(res.releaseUrl));
        }
        builder.show();
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "未找到可用浏览器", Toast.LENGTH_SHORT).show();
        }
    }

    private void renderSideButtons(boolean left) {
        styleSegment(leftBtn, left);
        styleSegment(rightBtn, !left);
    }

    private void renderScaleButtons(int percent) {
        boolean hit = false;
        for (int i = 0; i < presets.length; i++) {
            boolean sel = percent == presets[i];
            hit |= sel;
            styleSegment(presetBtns[i], sel);
        }
        customScaleBtn.setText(hit ? "自定义" : percent + "%");
        styleSegment(customScaleBtn, !hit);
    }

    private void renderHoldButtons(int holdMs) {
        int best = 1;
        int minDiff = Integer.MAX_VALUE;
        for (int i = 0; i < holdValues.length; i++) {
            int diff = Math.abs(holdValues[i] - holdMs);
            if (diff < minDiff) {
                minDiff = diff;
                best = i;
            }
        }
        for (int i = 0; i < holdBtns.length; i++) {
            styleSegment(holdBtns[i], i == best);
        }
    }

    private void renderExitButtons(boolean doubleTap) {
        styleSegment(exitBtns[0], doubleTap);
        styleSegment(exitBtns[1], !doubleTap);
    }

    private void renderBgButtons(int style) {
        boolean blur = style == Protocol.BG_BLUR_WALLPAPER;
        styleSegment(bgBtns[0], !blur);
        styleSegment(bgBtns[1], blur);
    }

    private PillSwitch addToggleRow(
            LinearLayout parent, String title, String subtitle,
            int activeColor, BoolCallback cb) {
        LinearLayout line = row();
        line.setPadding(0, dp(5), 0, dp(5));
        LinearLayout textCol = vertical();
        TextView t = label(title, 14, ink);
        t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        textCol.addView(t);
        textCol.addView(label(subtitle, 11, sub));
        line.addView(textCol, new LinearLayout.LayoutParams(0, -2, 1));

        PillSwitch sw = new PillSwitch(this, activeColor);
        sw.setOnCheckedChangeListener(checked -> {
            if (!bindingUi) cb.onChanged(checked);
        });
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(46), dp(26));
        swLp.leftMargin = dp(10);
        line.addView(sw, swLp);
        line.setOnClickListener(v -> sw.toggle());
        parent.addView(line);
        return sw;
    }

    private void addTilePair(LinearLayout parent, ToggleTile a, ToggleTile b) {
        LinearLayout r = row();
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, -2, 1);
        lp1.rightMargin = dp(8);
        r.addView(a, lp1);
        r.addView(b, new LinearLayout.LayoutParams(0, -2, 1));
        parent.addView(r);
    }

    private interface BoolCallback {
        void onChanged(boolean value);
    }

    private Button tabButton(String text, Runnable run) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setPadding(0, 0, 0, 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> run.run());
        return b;
    }

    private void styleTab(Button b, boolean selected, int fill, int fg) {
        b.setTextColor(selected ? fg : sub);
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x1F000000),
                selected ? box(fill, fill, 11, 0) : box(Color.TRANSPARENT, Color.TRANSPARENT, 11, 0),
                null));
    }

    private Button actionBtn(String text, Runnable run) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> {
            animateTap(b);
            run.run();
        });
        return b;
    }

    private Button segmentBtn(String text, Runnable run) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setPadding(dp(4), 0, dp(4), 0);
        b.setStateListAnimator(null);
        b.setOnClickListener(v -> {
            animateTap(b);
            run.run();
        });
        return b;
    }

    private void styleSolid(Button b, int fill, int fg, int radiusDp) {
        b.setTextColor(fg);
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x33FFFFFF),
                box(fill, fill, radiusDp, 0),
                null));
    }

    private void styleOutlineColored(Button b, int fg, int fill, int stroke, int radiusDp) {
        b.setTextColor(fg);
        b.setBackground(new RippleDrawable(
                ColorStateList.valueOf(0x1F000000),
                box(fill, stroke, radiusDp, 1),
                null));
    }

    private void styleSegment(Button b, boolean selected) {
        b.setTypeface(Typeface.DEFAULT, selected ? Typeface.BOLD : Typeface.NORMAL);
        if (selected) {
            styleSolid(b, accent, onAccent, 10);
        } else {
            styleOutlineColored(b, ink, slotBg, border, 10);
        }
    }

    private void animateTap(View v) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            v.setScaleX(0.97f);
            v.animate().scaleX(1f).setDuration(190).setInterpolator(new OvershootInterpolator()).start();
        }
    }

    private void addPair(LinearLayout row, View a, View b, int h) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(h), 1);
        lp.rightMargin = dp(6);
        row.addView(a, lp);
        row.addView(b, new LinearLayout.LayoutParams(0, dp(h), 1));
    }

    private void addDivider(LinearLayout parent, int vMarginDp) {
        View line = new View(this);
        line.setBackgroundColor(divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        lp.topMargin = dp(vMarginDp);
        lp.bottomMargin = dp(vMarginDp);
        parent.addView(line, lp);
    }

    private int c(String s) { return Color.parseColor(s); }
    private int dp(int n) { return Math.round(n * getResources().getDisplayMetrics().density); }
    private float dpf(float n) { return n * getResources().getDisplayMetrics().density; }
    private int res(String n, String type) { return getResources().getIdentifier(n, type, getPackageName()); }
    private LinearLayout vertical() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout row() { LinearLayout l = new LinearLayout(this); l.setGravity(Gravity.CENTER_VERTICAL); return l; }

    private GradientDrawable box(int fill, int strokeColor, int radiusDp, int strokeDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor);
        return d;
    }

    private LinearLayout card(int padDp) {
        LinearLayout l = vertical();
        l.setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp));
        l.setBackground(box(cardBg, border, 18, 1));
        l.setElevation(0f);
        return l;
    }

    private TextView label(String s, int sp, int color) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(dp(1), 1f);
        return t;
    }

    private void space(LinearLayout l, int d) {
        l.addView(new View(this), new LinearLayout.LayoutParams(1, dp(d)));
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        getWindow().getDecorView().requestApplyInsets();
        reloadUiFromPrefs();
        handler.post(pollRunnable);
    }

    @Override protected void onPause() {
        resumed = false;
        handler.removeCallbacks(pollRunnable);
        super.onPause();
    }

    /** Custom high-contrast animated capsule switch (zero allocations in onDraw). */
    private final class PillSwitch extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final RectF strokeRect = new RectF();
        private final int activeColor;
        private final int offTrackColor;
        private final int offBorderColor;
        private boolean checked;
        private float progress; // 0f = off, 1f = on
        private ValueAnimator anim;
        private BoolCallback listener;

        PillSwitch(Context ctx, int activeColor) {
            super(ctx);
            this.activeColor = activeColor;
            this.offTrackColor = c(dark ? "#313B49" : "#CBD5E1");
            this.offBorderColor = c(dark ? "#475569" : "#AEBAC8");
            setClickable(true);
            setOnClickListener(v -> toggle());
        }

        void setOnCheckedChangeListener(BoolCallback l) {
            this.listener = l;
        }

        void toggle() {
            setChecked(!checked, true);
            if (listener != null) listener.onChanged(checked);
        }

        void setChecked(boolean value, boolean animate) {
            if (this.checked == value && (!animate || (anim == null))) {
                this.progress = value ? 1f : 0f;
                invalidate();
                return;
            }
            this.checked = value;
            if (anim != null) anim.cancel();
            float target = value ? 1f : 0f;
            if (animate && ValueAnimator.areAnimatorsEnabled()) {
                anim = ValueAnimator.ofFloat(progress, target);
                anim.setDuration(180);
                anim.setInterpolator(new DecelerateInterpolator());
                anim.addUpdateListener(a -> {
                    progress = (Float) a.getAnimatedValue();
                    invalidate();
                });
                anim.start();
            } else {
                progress = target;
                invalidate();
            }
        }

        private int blend(int c1, int c2, float t) {
            int a = (int) (Color.alpha(c1) + (Color.alpha(c2) - Color.alpha(c1)) * t);
            int r = (int) (Color.red(c1) + (Color.red(c2) - Color.red(c1)) * t);
            int g = (int) (Color.green(c1) + (Color.green(c2) - Color.green(c1)) * t);
            int b = (int) (Color.blue(c1) + (Color.blue(c2) - Color.blue(c1)) * t);
            return Color.argb(a, r, g, b);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h / 2f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(blend(offTrackColor, activeColor, progress));
            trackRect.set(0, 0, w, h);
            canvas.drawRoundRect(trackRect, r, r, paint);

            if (progress < 0.99f) {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dpf(1));
                paint.setColor(blend(offBorderColor, activeColor, progress));
                float inset = dpf(0.5f);
                strokeRect.set(inset, inset, w - inset, h - inset);
                canvas.drawRoundRect(strokeRect, r, r, paint);
            }

            float pad = dpf(3);
            float thumbR = (h - pad * 2f) / 2f;
            float cx = pad + thumbR + progress * (w - 2f * (pad + thumbR));
            float cy = h / 2f;

            paint.setStyle(Paint.Style.FILL);
            paint.setColor(0x28000000);
            canvas.drawCircle(cx, cy + dpf(1), thumbR, paint);
            paint.setColor(Color.WHITE);
            canvas.drawCircle(cx, cy, thumbR, paint);
        }
    }

    /** Interactive 2-column control tile for Top Window optional controls. */
    private final class ToggleTile extends LinearLayout {
        private final int onFg, onBg, onStroke;
        private final GradientDrawable bgDrawable;
        private final TextView titleView, subView, stateBadge;
        private final PillSwitch miniSwitch;
        private boolean checked;

        ToggleTile(Context ctx, String title, String subtitle,
                   int onFg, int onBg, int onStroke, BoolCallback cb) {
            super(ctx);
            this.onFg = onFg;
            this.onBg = onBg;
            this.onStroke = onStroke;
            this.bgDrawable = box(slotBg, border, 13, 1);
            setBackground(bgDrawable);
            setOrientation(VERTICAL);
            setPadding(dp(11), dp(10), dp(11), dp(10));

            LinearLayout topRow = row();
            titleView = label(title, 13, ink);
            titleView.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            topRow.addView(titleView, new LayoutParams(0, -2, 1));

            miniSwitch = new PillSwitch(ctx, onFg);
            miniSwitch.setOnCheckedChangeListener(val -> {
                this.checked = val;
                applyStyle();
                if (!bindingUi) cb.onChanged(val);
            });
            topRow.addView(miniSwitch, new LayoutParams(dp(38), dp(22)));
            addView(topRow);

            LinearLayout botRow = row();
            botRow.setPadding(0, dp(4), 0, 0);
            subView = label(subtitle, 11, sub);
            botRow.addView(subView, new LayoutParams(0, -2, 1));
            stateBadge = label("关", 10, muted);
            stateBadge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            botRow.addView(stateBadge);
            addView(botRow);

            setOnClickListener(v -> miniSwitch.toggle());
            applyStyle();
        }

        void setChecked(boolean val, boolean animate) {
            this.checked = val;
            miniSwitch.setChecked(val, animate);
            applyStyle();
        }

        private void applyStyle() {
            bgDrawable.setColor(checked ? onBg : slotBg);
            bgDrawable.setStroke(dp(1), checked ? onStroke : border);
            titleView.setTextColor(checked ? onFg : ink);
            stateBadge.setText(checked ? "开" : "关");
            stateBadge.setTextColor(checked ? onFg : muted);
        }
    }

    private final class HandPreviewView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tmpRect = new RectF();
        private final int bezelColor = c(dark ? "#374151" : "#1F2937");
        private final int screenFill = c("#FAFCFB");
        private final int cardGreen = c("#5ECBA0");
        private final int rowFill = c("#DDE5EC");
        private final int pillFill = c("#64748B");
        private LinearGradient blurShader;
        private float blurW;
        private float blurH;
        private int percent = Protocol.DEFAULT_PERCENT;
        private boolean left;
        private int bgStyle = Protocol.BG_BLACK;

        HandPreviewView(Context c) { super(c); }

        void update(int percent, boolean left, int bgStyle) {
            this.percent = percent;
            this.left = left;
            this.bgStyle = bgStyle;
            invalidate();
        }

        void setScalePercent(int percent) {
            this.percent = percent;
            invalidate();
        }

        private void rect(Canvas c, float l, float t, float r, float b, float rad, int color) {
            p.setColor(color);
            tmpRect.set(l, t, r, b);
            c.drawRoundRect(tmpRect, rad, rad, p);
        }

        @Override protected void onDraw(Canvas canvas) {
            float pad = dpf(3);
            float h = getHeight() - pad * 2;
            float w = Math.min(getWidth() - pad * 2, h * 0.49f);
            float x = (getWidth() - w) / 2f;
            float y = pad;

            rect(canvas, x - dpf(2.5f), y - dpf(2.5f), x + w + dpf(2.5f), y + h + dpf(2.5f), dpf(14), bezelColor);
            if (bgStyle == Protocol.BG_BLUR_WALLPAPER) {
                if (blurShader == null || Math.abs(blurW - w) > 0.5f || Math.abs(blurH - h) > 0.5f) {
                    blurShader = new LinearGradient(x, y, x + w, y + h,
                            new int[] {0xFF47636B, 0xFF6B5B6E, 0xFF334756}, null, Shader.TileMode.CLAMP);
                    blurW = w;
                    blurH = h;
                }
                p.setShader(blurShader);
                tmpRect.set(x, y, x + w, y + h);
                canvas.drawRoundRect(tmpRect, dpf(11.5f), dpf(11.5f), p);
                p.setShader(null);
            } else {
                rect(canvas, x, y, x + w, y + h, dpf(11.5f), 0xFF0B0E12);
            }

            p.setColor(0x66FFFFFF);
            canvas.drawCircle(x + w / 2f, y + dpf(5.5f), dpf(1.6f), p);

            float s = percent / 100f;
            float cw = w * s;
            float ch = h * s;
            float cx = left ? x : x + w - cw;
            float cy = y + h - ch;
            rect(canvas, cx, cy, cx + cw, cy + ch, dpf(11) * s, screenFill);

            float inset = dpf(4) * s;
            rect(canvas, cx + inset, cy + dpf(9) * s, cx + cw - inset, cy + dpf(24) * s, dpf(4.5f) * s, cardGreen);
            float d = getResources().getDisplayMetrics().density;
            for (int j = 0; j < 4; j++) {
                float top = cy + (31 + j * 10) * s * d;
                if (top + 4 * s * d < cy + ch - dpf(6) * s) {
                    rect(canvas, cx + inset, top, cx + cw - inset, top + 3.8f * s * d, dpf(2), rowFill);
                }
            }
            float pillW = cw * 0.36f;
            rect(canvas, cx + (cw - pillW) / 2f, cy + ch - dpf(4) * s, cx + (cw + pillW) / 2f, cy + ch - dpf(2.2f) * s, dpf(1), pillFill);
        }
    }

    private final class TopWindowPreviewView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF tmpRect = new RectF();
        private final int bezelColor = c(dark ? "#374151" : "#1E2530");
        private final int screenFill = c("#FAFCFB");
        private final int statusGreen = c("#BFEAD8");
        private final int cardGreen = c("#5ECBA0");
        private final int rowFill = c("#DDE5EC");
        private final int pillFill = c("#64748B");
        private final int titleLight = c("#E2E8F0");
        private final int subLight = c("#94A3B8");

        TopWindowPreviewView(Context c) { super(c); }

        private void rect(Canvas c, float x, float y, float w, float h, float rad, int color) {
            paint.setColor(color);
            tmpRect.set(x, y, x + w, y + h);
            c.drawRoundRect(tmpRect, rad, rad, paint);
        }

        @Override protected void onDraw(Canvas c) {
            float availW = getWidth() - dpf(4);
            float availH = getHeight() - dpf(4);
            // Exact Redmi K90 Pro Max landscape aspect ratio (2608:1200 ~= 2.173:1)
            float ratio = 2608f / 1200f;
            float pw = Math.min(availW, availH * ratio);
            float ph = pw / ratio;
            float x = (getWidth() - pw) / 2f;
            float y = (getHeight() - ph) / 2f;

            rect(c, x, y, pw, ph, dpf(18), bezelColor);
            float bezel = dpf(4.5f);
            float sx = x + bezel;
            float sy = y + bezel;
            float sw = pw - bezel * 2f;
            float sh = ph - bezel * 2f;
            rect(c, sx, sy, sw, sh, dpf(14), Color.BLACK);

            // Camera-side (left 1/3) proportional portrait viewport matching actual rotation geometry
            float pad = dpf(3f);
            float ch = sh - pad * 2f;
            float cw = Math.min(sw / 3f - pad, ch * (1200f / 2608f));
            float cx = sx + pad;
            float cy = sy + pad;
            rect(c, cx, cy, cw, ch, dpf(10), screenFill);

            float inPad = dpf(4f);
            rect(c, cx + inPad, cy + dpf(6), cw - inPad * 2f, dpf(3.2f), dpf(1.6f), statusGreen);
            rect(c, cx + inPad, cy + dpf(12.5f), cw - inPad * 2f, dpf(17), dpf(4.5f), cardGreen);
            for (int j = 0; j < 4; j++) {
                float rowY = cy + dpf(34.5f + j * 11f);
                if (rowY + dpf(5.5f) < cy + ch - dpf(9)) {
                    rect(c, cx + inPad, rowY, cw - inPad * 2f, dpf(5.5f), dpf(2.2f), rowFill);
                }
            }
            float pillW = cw * 0.38f;
            rect(c, cx + (cw - pillW) / 2f, cy + ch - dpf(4.8f), pillW, dpf(1.8f), dpf(1), pillFill);

            // Front punch-hole camera positioned on the LEFT (camera-side) edge, vertical center
            float camX = sx + dpf(6.2f);
            float camY = sy + sh / 2f;
            paint.setColor(0xFF0F172A);
            c.drawCircle(camX, camY, dpf(3.4f), paint);
            paint.setColor(0x8864748B);
            c.drawCircle(camX, camY, dpf(1.5f), paint);

            // Subtle emerald green divider line at 1/3 boundary
            paint.setColor(0x402DD49F);
            c.drawRect(sx + sw / 3f, sy + dpf(10), sx + sw / 3f + dpf(1), sy + sh - dpf(10), paint);

            float rightCenterX = sx + sw * 0.67f;
            paint.setColor(titleLight);
            paint.setTextSize(dpf(12.5f));
            paint.setTypeface(Typeface.DEFAULT_BOLD);
            paint.setTextAlign(Paint.Align.CENTER);
            c.drawText("右侧 2/3 纯黑防误触", rightCenterX, sy + sh * 0.45f, paint);

            paint.setColor(subLight);
            paint.setTextSize(dpf(10.5f));
            paint.setTypeface(Typeface.DEFAULT);
            c.drawText("靠摄像头侧 1/3 等比投屏", rightCenterX, sy + sh * 0.64f, paint);
        }
    }
}
