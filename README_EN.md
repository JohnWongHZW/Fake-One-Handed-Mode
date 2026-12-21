# Fake One-Handed Mode (`伪单手模式`)

[中文](README.md) | **English**

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

A **libxposed API 102** module for Android 13–17 that brings back the classic **full-screen proportional shrink One-Handed Mode**, alongside a camera-side left-1/3 landscape **Top Window Mode**. Both run on Android's native WMShell display area pipeline, scaling apps, launcher, wallpaper, status bar, Control Center, Recents, and IME together.

> Author: [流浪本子商人 (JohnWongHZW)](https://github.com/JohnWongHZW) · Package: `com.johnwong.onehandedmode` · License: **GNU GPL v3.0**
>
> **Testing Note**: Currently verified only on a real **Redmi K90 Pro Max** (HyperOS / Android 17), developed with **AI assistance**. If you run into issues on other devices or ROMs, please open an Issue with your **device model, ROM/Android version, and module logs**. Pull Requests are always welcome.

---

## Features

### One-Handed Mode

- **Proportional Shrink & Stepless Resize**
  - Includes `60% / 70% / 80%` presets and `40%–85%` custom scaling, automatically matching physical screen corner radii.
  - Drag vertically along the blank side strip for live stepless resizing (with subtle detent haptics and a live percentage indicator), or swipe horizontally toward the shrunk viewport to switch sides (bottom-left ↔ bottom-right).
- **Multiple Triggers & Exits**
  - **Bottom Swipe-and-Hold**: Swipe left or right along the bottom edge and pause briefly (3 configurable dwell presets) to dock to the bottom-left or bottom-right; regular fast swipes still switch apps normally.
  - **Bottom Pull-Down**: Pull down on the bottom-left or bottom-right half to enter left/right mode, including when the system gesture bar is hidden.
  - **Quick Controls**: In-app toggle, Quick Settings tile, and external automation broadcasts.
  - **Blank-Area Exit**: Single-tap or double-tap the blank area to exit with an optional centered hint, plus optional retention of home/recents swipe-up gestures.
- **Complete Shrunk-Screen Interaction & Backgrounds**
  - Pull down from the shrunk top-left or top-right half to open Notification Shade or Control Center with full-screen accuracy and feel.
  - Supports inward Back swipes on both edges of the shrunk viewport while keeping native system Back animation on the outer edge.
  - Choose between **Pure OLED Black** and **Hardware-Blurred Wallpaper** backgrounds, with an optional floating Settings button.
  - Compatible with Xiaomi HyperOS freeform/split-screen and OnePlus/ColorOS freeform/Smart Sidebar.

### Top Window Mode

- **Camera-Side Left 1/3 Landscape View**: While holding the phone horizontally (front camera on the left), displays the full portrait interface upright in the left 1/3 of the screen while keeping the right 2/3 pure black with automatic touch shielding. Stays active across screen-off/lock and ignores blank-area taps.
- **Compact-Phone Touch Experience**: Supports finger-tracking Notification Shade / Control Center pull-down from the shrunk top edge, left/right inward Back swipes, bottom swipe-up for Home, swipe-up and hold for Recents, panel sliders, and swipe-up dismiss.
- **Optional Environment Controls & Automatic Restore** (all 6 toggles are **OFF by default**, independently configurable, with a dedicated Quick Settings tile):
  - Mute media volume and restore it after verifying the active audio output route
  - Turn off Auto-Brightness, Wi-Fi, Bluetooth, and Location, restoring previous states on exit
  - Optional **Temporary Lockscreen Verification Bypass** (gated by a first-time risk notice; operates in SystemUI memory only without altering system credentials, and clears on exit or reboot)

### Safety & Utilities

- **Global Emergency Exit**: Triple-press **Volume-Down within 2 seconds** from anywhere to exit immediately and restore all display and hardware states; both modes also enforce a 2-hour safety timeout.
- **Hide Launcher Icon, Update Check & Dual-Process Logs**: Hide from launcher (re-open via LSPosed Manager or the blank-area Settings button); check for new GitHub Releases manually with direct APK/release links (user-initiated read-only check only, zero background networking); and inspect, copy, or clear live dual-process logs directly in-app.

---

## Installation & Setup

1. Requirements: **Android 13+** and a **libxposed API 102** framework (such as LSPosed 2.x).
2. Install the APK, enable **Fake One-Handed Mode (`伪单手模式`)** in LSPosed Manager, and select scopes:
   - **System Framework (`system`)**
   - **System UI (`com.android.systemui`)**
   - *(Optional)* AOSP/Pixel Launcher (`com.android.launcher3` / `com.google.android.apps.nexuslauncher`) or ColorOS Sidebar (`com.coloros.smartsidebar` / `com.oplus.pscanvas`)
3. Reboot, open the app, and confirm the status bar shows **双引擎就绪 (Both Engines Ready)**. You can add Quick Settings tiles for both One-Handed Mode and Top Window Mode directly from the in-app Quick Tools section.

### External Automation Broadcasts (Tasker / Shortcuts)

- Start One-Handed Mode: `com.johnwong.onehandedmode.action.START` (optional extra: `side=left` or `side=right`)
- Stop One-Handed Mode: `com.johnwong.onehandedmode.action.STOP`

---

## Building from Source

See [BUILDING.md](BUILDING.md) for JDK / Android SDK setup and build instructions:

```powershell
python setup_tools.py
python build.py
python package_release.py
```

---

## Credits & License

- **[https://github.com/wushidia/OnehandedMode](https://github.com/wushidia/OnehandedMode) and its upstream/fork projects** (GPL-3.0)
- **[Android Open Source Project (AOSP)](https://android.googlesource.com/platform/frameworks/base/)** (Apache-2.0)
- **[libxposed](https://github.com/libxposed/api)** (Apache-2.0)

Released under **[GNU GPL v3.0](LICENSE)**. See [NOTICE](NOTICE) for full third-party attributions.
