# Pixel AssistiveTouch（Pixel 輔助觸控）

[English](#english) | [繁體中文](#繁體中文)

---

## English

A lightweight native Kotlin Android AssistiveTouch app (`minSdk 28`), built for Pixel and OLED smartphones.  
All features run inside a **single `AccessibilityService`** using `TYPE_ACCESSIBILITY_OVERLAY` — **no `SYSTEM_ALERT_WINDOW` ("Display over other apps") permission required**, and no screen content is ever read (`canRetrieveWindowContent="false"`).

### Features

#### 1. Translucent Floating Ball with Smooth Edge Snapping
- iOS AssistiveTouch-inspired concentric translucent design that automatically dims when idle.
- **Free Drag & Smooth Snap**: Drag the floating ball freely anywhere on the screen; upon release, it glides smoothly to the nearest safe screen edge (avoiding status bars, display cutouts, and navigation bars) with distance-adaptive deceleration.
- Remembers its last docked position and automatically re-snaps on screen rotation.

#### 2. Pure Black Standby (Pocket / AFK Mode)
- Covers the entire display with a true black (`#000000`) overlay, extending across the status bar, navigation bar, and display cutout (`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`).
- Sets `FLAG_KEEP_SCREEN_ON` so the device stays awake and foreground apps (games, music/video playback, navigation, downloads) keep running uninterrupted while OLED pixels stay off to reduce power consumption and burn-in risk.
- Intercepts all touch input and Back navigation to prevent accidental taps. **Double-tap anywhere on the screen** to exit. If you manually press the power button to turn the screen off, the black overlay is dismissed automatically so the lock screen and biometric unlock are never blocked.

#### 3. One-Tap Sleep / Lock Screen
- Calls `performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)` to immediately lock and put the screen to sleep.
- Behaves identically to pressing the physical power button, **preserving fingerprint and face unlock**.

#### 4. Quick Media Volume Control
- Built-in media volume controls right inside the expanded floating menu (no extra permissions required):
  - **Volume `+` / `-` buttons**: Step-by-step adjustment with native system volume UI feedback while keeping the menu open for repeated taps.
  - **Live `SeekBar` & percentage readout**: Drag directly to any volume level.
  - **One-tap Mute Toggle**: Tap the speaker icon to mute, and tap again to restore the previous volume.
  - Stays in sync if hardware volume keys are pressed while the menu is open.

### Getting Started

1. Launch **Pixel 輔助觸控** — the home screen displays the live status of the Accessibility Service.
2. Tap **前往無障礙設定 (Open Accessibility Settings)** to jump directly to Android Accessibility Settings (`ACTION_ACCESSIBILITY_SETTINGS`).
3. Find **Pixel 輔助觸控** in the list and toggle it on. The floating ball will appear along the screen edge immediately.

> **Android 13+ (Pixel) Sideloading Tip**: If you install the APK directly and encounter *"Restricted setting"* when enabling the Accessibility Service, open **App info → ⋮ (top-right menu) → Allow restricted settings**, authenticate, and then enable the service.

### Tech Stack & Build

| Item | Version / Config |
| --- | --- |
| Language | Kotlin `2.2.10` |
| Minimum SDK | API `28` (Android 9.0) |
| Compile / Target SDK | API `35` (Android 15) |
| Android Gradle Plugin | `9.5.3` |
| Gradle | `9.6.0` |
| JDK | Java `17`+ |

1. Open the project root in **Android Studio** and wait for Gradle Sync to finish.
2. Connect an Android device with USB Debugging enabled and click **Run (▶)**, or build an APK via **Build → Build Bundle(s) / APK(s) → Build APK(s)**.

### Project Structure

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/pixel/assistivetouch/
│   ├── MainActivity.kt               # Onboarding UI and live Accessibility Service status check
│   └── AssistiveTouchService.kt      # Floating ball, edge-snap animation, menu, black standby, lock, and volume control
└── res/
    ├── drawable/                     # Floating ball, menu styles, and vector icons
    ├── layout/                       # Main screen, floating ball, and floating menu layouts
    ├── values/                       # Strings, colors, and themes
    └── xml/
        └── accessibility_service_config.xml
```

---

## 繁體中文

一款以 Kotlin 原生開發的輕量級 Android 輔助觸控 App（`minSdk 28`），專為 Pixel 與 OLED 螢幕手機打造。  
全功能僅透過**單一 `AccessibilityService`** 與 `TYPE_ACCESSIBILITY_OVERLAY` 實作，**無須額外申請 `SYSTEM_ALERT_WINDOW`（顯示在其他應用程式上層）權限**，亦不會讀取螢幕上的任何文字或內容（`canRetrieveWindowContent="false"`）。

### 主要功能

#### 1. 半透明懸浮球與滑順貼邊
- 類似 iOS 輔助觸控的同心圓半透明設計，閒置一段時間後會自動降低透明度，不干擾閱讀與操作。
- **自由拖曳、放開貼邊**：拖曳時可自由移至螢幕任意位置，放開手指後以減速緩動動畫滑順吸附至最接近的安全螢幕邊緣（自動避開狀態列、鏡頭挖孔與導覽列）。
- 自動記憶上次停靠位置，螢幕橫豎切換時也會自動貼齊邊緣。

#### 2. 純黑待機（防誤觸持續運作）
- 在螢幕最上層覆蓋純黑（`#000000`）全螢幕視窗，涵蓋狀態列、導覽列與鏡頭挖孔區（`LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`）。
- 設定 `FLAG_KEEP_SCREEN_ON` 維持手機不休眠，底層前景 App（如手遊掛機、音樂／影片播放、導航、下載等）持續正常運作，同時利用 OLED 螢幕純黑不發光特性降低耗電與烙印風險。
- 攔截所有觸控事件與返回鍵避免誤觸，**雙擊螢幕**即可退出純黑模式；若待機期間手動按實體電源鍵關屏，系統會自動撤除遮罩，不影響下次喚醒與生物辨識解鎖。

#### 3. 一鍵進入休眠
- 透過系統無障礙全域指令 `performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)` 立即鎖定並休眠螢幕。
- 行為等同按下實體電源鍵，**完整保留指紋與人臉辨識解鎖**。

#### 4. 媒體音量快速調整
- 展開的懸浮選單內建媒體音量控制列（不需額外權限）：
  - **＋／－ 微調按鈕**：逐格調整音量並顯示系統音量介面，同時保持選單開啟方便連續操作。
  - **拖曳滑桿（SeekBar）與百分比顯示**：快速滑動至任意音量。
  - **一鍵靜音切換**：點擊左側喇叭圖示即可靜音，再次點擊自動恢復靜音前音量。
  - 選單開啟時若按下實體音量鍵，介面進度也會即時同步。

### 使用方式

1. 開啟 **Pixel 輔助觸控** App，主畫面會即時顯示目前無障礙服務狀態。
2. 點擊「**前往無障礙設定**」按鈕跳轉至系統無障礙設定頁（`ACTION_ACCESSIBILITY_SETTINGS`）。
3. 在清單中找到「**Pixel 輔助觸控**」並啟用，畫面邊緣即會出現懸浮球。

> **Android 13+（Pixel）側載 APK 提示**：若你是直接安裝 APK 檔案，在無障礙設定開啟服務時遇到「受限制的設定」，請前往該 App 的「**應用程式資訊** → 右上角 **⋮** → **允許受限制的設定**」，完成驗證後即可順利啟用。

### 開發與建置環境

| 項目 | 版本 / 設定 |
| --- | --- |
| 語言 | Kotlin `2.2.10` |
| Minimum SDK | API `28`（Android 9.0） |
| Compile / Target SDK | API `35`（Android 15） |
| Android Gradle Plugin | `9.5.3` |
| Gradle | `9.6.0` |
| JDK | Java `17` 以上 |

1. 使用 **Android Studio** 開啟專案根目錄，等待 Gradle Sync 完成。
2. 連接 Android 裝置並開啟 USB 偵錯後點擊 **Run (▶)** 即可編譯並安裝；或透過 **Build → Build Bundle(s) / APK(s) → Build APK(s)** 產生 APK。

### 專案結構

```text
app/src/main/
├── AndroidManifest.xml
├── java/com/pixel/assistivetouch/
│   ├── MainActivity.kt               # 引導頁面與無障礙服務狀態偵測
│   └── AssistiveTouchService.kt      # 懸浮球、貼邊動畫、選單、純黑待機、鎖屏與音量控制
└── res/
    ├── drawable/                     # 懸浮球、選單樣式與向量圖示
    ├── layout/                       # 主頁面、懸浮球與懸浮選單版面
    ├── values/                       # 字串、色彩與主題設定
    └── xml/
        └── accessibility_service_config.xml
```
