# Fake One-Handed Mode · 伪单手模式

**中文** | [English](README_EN.md)

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)

面向 Android 13–17 的 **libxposed API 102** 模块：提供经典的**整屏等比缩小单手模式**，并内置横向左侧 1/3 投屏的**顶窗模式**。两者均基于 Android 原生 WMShell 显示区域管线运行，覆盖应用、桌面、壁纸、状态栏、控制中心、最近任务与输入法。

> 作者：[流浪本子商人 (JohnWongHZW)](https://github.com/JohnWongHZW) · 包名：`com.johnwong.onehandedmode` · 协议：**GNU GPL v3.0**
>
> **实测说明**：本项目目前仅在 **Redmi K90 Pro Max**（HyperOS / Android 17）实机测试通过，且由 **AI 辅助开发**。如在其他机型或系统上遇到问题，欢迎携带**机型、系统版本与模块日志**提交 Issue，也非常欢迎直接提 PR。

---

## 主要功能

### 单手模式

- **整屏等比缩放与无级调节**
  - 内置 `60% / 70% / 80%` 常用档位，支持 `40%–85%` 自定义比例，并自动贴合机身物理圆角。
  - 在侧边空白区域上下滑动即可实时无级缩放（经过常用档位与边界时提供轻微触感反馈与百分比提示）；向小屏方向横滑即可切换左右手（左下 ↔ 右下）。
- **多种呼出与退出方式**
  - **底边横滑停顿**：沿屏幕底部边缘向左/右滑动并短暂停顿（三档灵敏度可调）贴靠左下或右下角，普通快速横滑切换应用保持正常。
  - **底边下拉呼出**：在底部左/右半区向下轻拉直接进入对应单手模式，兼容系统隐藏手势提示线（小白条）。
  - **快捷入口**：支持应用内开关、控制中心快捷磁贴与外部自动化广播。
  - **空白处退出**：支持单击或双击空白区退出，并可显示居中退出提示；同时支持保留桌面与多任务上滑手势。
- **完整的小屏交互与背景**
  - 小屏顶部左/右半区下拉分别精准呼出通知栏与控制中心，与全屏下拉分区和手感保持一致。
  - 支持小屏内外双侧边缘侧滑返回，外侧边保留系统原生返回动效。
  - 空白背景支持**纯黑（OLED 省电）**与**模糊壁纸**两种样式，可选空白区悬浮设置按钮。
  - 兼容小米 HyperOS 小窗与分屏，以及一加 / ColorOS 小窗与侧边栏。

### 顶窗模式

- **靠摄像头侧 1/3 横屏等比视图**：横握手机（前置摄像头在左侧）时，将完整竖屏界面等比旋转投射至左侧 1/3 区域，右侧 2/3 保持纯黑并自动屏蔽误触；熄屏或锁屏时不自动退出，不响应空白点击退出。
- **独立小屏触控体验**：支持小屏顶部左右分区跟手下拉通知栏与控制中心、左右边缘内滑返回、底边上滑回桌面、上滑停顿进最近任务，以及面板内滑块拖动与上滑收起。
- **按需附加管控与退出恢复**（以下六项开关**默认全部关闭**，可按需独立开启，并支持独立快捷磁贴）：
  - 媒体音量归零，退出时校验音频输出路由后恢复原音量
  - 关闭自动亮度、Wi-Fi、蓝牙与定位服务，退出时自动恢复原状态
  - 可选**临时屏蔽锁屏验证**（首次开启会弹出风险告知；仅在 SystemUI 内存层生效，不修改系统密码数据，退出或重启后自动失效）

### 安全机制与实用工具

- **全局应急退出**：在任意界面下 **2 秒内连按 3 次音量减**，立即退出当前模式并恢复所有硬件与显示状态；双模式均设有 2 小时自动保护上限。
- **应用图标隐藏、更新检测与日志诊断**：支持隐藏桌面图标（隐藏后可通过 LSPosed 或单手空白区设置按钮进入）；支持手动检查 GitHub Releases 新版本并一键跳转下载（仅手动触发单次只读请求，无后台联网）；内置双进程运行日志查看器，支持一键复制与清理。

---

## 安装与使用

1. 环境要求：**Android 13+** 与支持 **libxposed API 102** 的框架（如 LSPosed 2.x）。
2. 安装 APK 后，在 LSPosed 中启用 **伪单手模式** 并勾选作用域：
   - **系统框架 (`system`)**
   - **系统界面 (`com.android.systemui`)**
   - *(可选)* AOSP/Pixel 桌面（`com.android.launcher3` / `com.google.android.apps.nexuslauncher`）或 ColorOS 侧边栏（`com.coloros.smartsidebar` / `com.oplus.pscanvas`）
3. 重启设备后打开模块，确认顶部状态显示 **双引擎就绪** 即可使用。可在应用「快捷工具」中一键添加「伪单手模式」或「顶窗模式」控制中心磁贴。

### 外部自动化广播（Tasker / 快捷指令）

- 开启单手模式：`com.johnwong.onehandedmode.action.START`（可选 extra：`side=left` 或 `side=right`）
- 退出单手模式：`com.johnwong.onehandedmode.action.STOP`

---

## 从源码构建

完整的 JDK / Android SDK 环境配置见 [BUILDING.md](BUILDING.md)：

```powershell
python setup_tools.py
python build.py
python package_release.py
```

---

## 致谢与开源协议

- **[https://github.com/wushidia/OnehandedMode](https://github.com/wushidia/OnehandedMode) 及分支项目**（GPL-3.0）
- **[Android Open Source Project (AOSP)](https://android.googlesource.com/platform/frameworks/base/)**（Apache-2.0）
- **[libxposed](https://github.com/libxposed/api)**（Apache-2.0）

本项目基于 **[GNU GPL v3.0](LICENSE)** 协议开源，完整第三方说明见 [NOTICE](NOTICE)。
