# PixelTweaks

<p align="center">
  <img src="https://img.shields.io/badge/Android-17%20CP3A%2FCP4A%20(API%2037)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white" alt="Compose" />
  <img src="https://img.shields.io/badge/Architecture-Core%20%2B%20Features%20%2B%20MVVM-FF6F00?style=for-the-badge&logo=android&logoColor=white" alt="Architecture" />
  <img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg?style=for-the-badge" alt="License" />
</p>

**Version:** v1.4.9  
**Target:** Android 17 `CP3A` / `CP4A` (Pixel), `libxposed` API 102 (LSPosed & Vector)

**Language:** **English** | [繁體中文 (Traditional Chinese)](README_ZHT.md)

A professional, high-performance Xposed module tailored specifically for Google Pixel devices.

## 📸 Preview

<p align="center">
  <a href="art/screenshot1.png" target="_blank"><img src="art/screenshot1.png" alt="Screenshot Part 1" width="200" /></a>
  &nbsp;&nbsp;
  <a href="art/screenshot2.png" target="_blank"><img src="art/screenshot2.png" alt="Screenshot Part 2" width="200" /></a>
  &nbsp;&nbsp;
  <a href="art/screenshot3.png" target="_blank"><img src="art/screenshot3.png" alt="Screenshot Part 3" width="200" /></a>
</p>
<p align="center">
  <em>(Click any image to view full size)</em>
</p>

## ✨ Features (v1.4.9)

### 📶 Status Bar
- **Status Bar Battery Percent**: Displays clean text battery percentage (e.g. `100%`) at the far-right of the status bar, suppressing stock Android 17 Compose status bar battery icons (`UnifiedBatteryKt`) while preserving the Quick Settings Shade Header battery and matching Clock typography, tint, feature-gated charging pulse, and cached SystemUI styling.
- **Camera Hole Energy Ring**: Hardware-accelerated battery energy ring rendered around the front camera cutout (`DisplayCutout` cached from `onApplyWindowInsets`) featuring threshold colors, 3s unlock neon glow surge, <10% per-minute breathing pulse, 3s charging HSV rainbow gradient, Battery Saver orange (`#FF9500`), unified 33 ms LTPO frame-rate pacer, offset & stroke sliders, "Show Only While Charging", lazy overlay mounting only while enabled with clean detach on disable, screen-off pause, and automatic landscape hiding.
- **Network Traffic Indicator**: Real-time upload/download speed monitor (`B`, `K`, `M`, `G`) in the status bar with automatic tint syncing, `tnum` width caching (zero per-second `requestLayout()`), `ConnectivityManager` offline pause, `Keyguard` sleep pause with instant `USER_PRESENT` resume, and configurable interval, font size, and auto-hide threshold.
- **Hide VPN Icon**: Suppresses the persistent system VPN key icon natively across Android 17 Compose (`SystemStatusIconsViewModelImpl` + `VpnIconViewModel` with cached slot extractors and instant `ComposeRecompositionBridge` updates) while strictly excluding third-party app notifications (such as AdGuard).

### 🧩 Interface & Quick Settings
- **Clear All Button**: Adds a native-style "Clear all" button (or floating tablet pill) across Pixel Launcher Recents views (`WeakReference` multi-instance tracking with cached Launcher resources).
- **Force Wi-Fi Off**: Bypasses "Pause Wi-Fi" behavior, forcing an immediate complete shutdown (`setWifiEnabled(false)`) when toggled off.
- **Brightness Slider in First Pull-Down (QQS)**: Shows the native Android 17 brightness slider directly above the first two rows of Quick Tiles across both `QSFragmentCompose` and `SceneContainer` (`ShadeSceneKt`) pipelines, seamlessly sharing the slider element into expanded QS, supporting live Compose recomposition with clean slot unwrapping on disable, and yielding automatically in Split Shade / Tablet Mode.
- **Auto-Brightness Button**: Adds a Material 3 morphing adaptive-brightness toggle beside the brightness slider (tap to toggle, long-press to open Display Settings, programmatic vector icon with zero module-resource dependency, auto-hidden on mirrored drag overlays).
- **Pin Ongoing Notifications**: Evaluates ongoing notification dismissibility live at swipe/query time (`ExpandableNotificationRow` and `NotificationDismissibilityProviderImpl` under an isolated provider circuit, falling back to `StatusBarNotification#isNonDismissable()` only when live hooks are absent) so toggling ON/OFF applies immediately with zero delay across individual notifications, groups, and bundles.
- **Lockscreen Charging Details**: Appends live wattage, voltage, current (in Amps), and temperature (`W • V • A • °C`) directly beneath the native bottom lockscreen charging indication text without requiring Root or background polling, automatically relaxing `TextView.maxLines` while active and restoring stock limits when disabled.
- **Tablet Mode**: Dynamically calculates (`maximumWindowMetrics`, safely clamped to `[120, 640]` DPI) and applies target display density (`sw >= 600dp`) via `system_server` `IWindowManager` with an independent `Settings.Secure` fallback.

### 🎨 Gestures & Interactions
- **Double Tap Launcher**: Double-tap workspace empty space via widget-safe `onTouchEvent` with tap-timeout guards to sleep (cancels on drag/multi-touch).
- **Double Tap Lockscreen**: Double-tap lockscreen area to sleep (with full Bouncer hide/reset tracking, typing guard, and wake guard).
- **Double Tap Status Bar**: Double-tap status bar to sleep (with drag-slop & wake guards).

### 🛡️ System & Security
- **Unrestricted Screenshots**: Bypasses `FLAG_SECURE`, Android 14+ screenshot detection delivery (`ScreenCaptureObserver#onScreenCaptured` / `notifyScreenshotListeners`), and Android 15+ screen-recording visibility callbacks (`WindowManagerImpl#addScreenRecordingCallback`, `ScreenRecordingCallbacks#notifyCallbacks`, and `ScreenRecordingCallbackController`) across apps (`SurfaceControl.Builder`) and `system_server` (`WindowManagerService` / short-circuited `WindowState#isSecureLocked`).
- **Easy Unlock**: Automatically confirms PIN entry once learned PIN length matches (`isPin()` verified, consistent Compose Bouncer / Keyguard PIN-length spoofing across wrong-PIN retries relying on AOSP native lockout Enter fallback when PIN length changes, primary-user scoping, verified-SystemUI DE storage backed with async IPC saves, and cross-process key/range protection), plus optional immediate post-boot bypass.
- **Allow App Downgrade**: Install older APKs over newer versions without losing data (monotonic 3-minute auto-reset).
- **Bypass Signature Verification**: Zero-overhead-idle, session-scoped signature verification bypass using monotonic 3-minute timeout tracking, active timestamp preservation, and fail-closed suspend guarding to switch cleanly between differently signed builds.

### 🔋 Battery Info
- **Show Battery Info**: Displays 18 hardware and real-time sysfs battery metrics (power, voltage, current, charge cycles, rated/estimated capacity health, temperature incl. `<= 0°C`, internal resistance, manufacture date & age, serial number, and max charging limits) polled foreground-only every 2s into an isolated `batteryData` `StateFlow` via a stderr-discarding, exit/delimiter-verified, cancellable zero-fork root shell loop (**requires Root**).

### 🐞 Debug Logging (Debug Builds Only)
- **Master Logging & Category Filters**: Standardized `PXTK_` lazy-lambda logging system with zero string allocation overhead when disabled and independent filters for `Security`, `Interface`, `Gestures`, and `QuickSettings`.

### 🌐 Others
- **Per-App Language Selection**: Native Android 13+ language switcher supporting 18 Pixel market languages.
- **System Build Number**: Displays current firmware `Build.DISPLAY`.
- **Hook Health**: Pulls live per-process `FeatureHealthGuard` circuit breaker status and bounded last-error summaries on demand via trusted broadcasts (available in both Debug and Release builds) to spot tripped hooks immediately after OS updates.

## 🏗️ Architecture (v1.4.9)

PixelTweaks uses a clean three-layer package design under `io.github.hohojia886.pixeltweaks`:
- **`core/`**: Single-shot Xposed module entry ([`XposedEntry`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/XposedEntry.kt) via `onPackageReady`), per-feature runtime circuit breaker ([`FeatureHealthGuard`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/FeatureHealthGuard.kt) & immutable-safe guarded hook DSL in [`HookExtensions`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/HookExtensions.kt) including `hookAfterTransformGuarded`), multi-anchor context & scoped DE-retry runtime ([`ProcessRuntime`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/ProcessRuntime.kt)), shared SystemUI broadcast multiplexer ([`SystemUiEventHub`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/system/SystemUiEventHub.kt)), unified 3-channel [`ModuleSettings`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/ModuleSettings.kt) (`RemotePreferences` listener + targeted broadcasts + monotonic-guarded DE reconciliation), `FLAG_SYSTEM`-verified [`IpcContract`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/IpcContract.kt), [`BroadcastSender`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/BroadcastSender.kt) & [`HookHealthReport`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/HookHealthReport.kt), lazy [`Logger`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/logging/Logger.kt), lock-free [`ComposeRecompositionBridge`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ui/ComposeRecompositionBridge.kt), and shared UI/Battery utilities (`core/ui/`).
- **`features/`**: Isolated `FeatureHook` implementations organized by domain (`battery/` incl. `LockscreenChargingHook`, `statusbar/`, `launcher/`, `gestures/`, `quicksettings/` incl. `QsBrightnessHook`, `AutoBrightnessToggleView` & `OngoingNotificationPinHook`, `security/`).
- **`app/`**: Companion UI & IPC host (`PixelTweaksApp`, singleton [`XposedServiceHolder`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/XposedServiceHolder.kt), single-source DE [`SettingsRepository`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/SettingsRepository.kt) with one-time CE→DE migration & async saves, Direct-Boot role-restricted [`RemotePrefProvider`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/RemotePrefProvider.kt), non-exported `BOOT_COUNT`-gated [`BootReceiver`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/BootReceiver.kt), MVVM+UDF `presentation/`, and lean Material 3 Compose `ui/` using `material-icons-core` + in-repo `AppIcons` with minimal R8 `XposedEntry` shrinking).

### 🔄 LSPosed vs. Vector: Settings Synchronization & Lifecycle Differences

Although both LSPosed and Vector implement `libxposed` API 102, their internal preference IPC and package hook lifecycles behave differently across reboots:
- **Vector (`JingMatrix/Vector`)**: Uses a daemon-hosted JSON `PreferenceStore` that proactively broadcasts `RemotePreferences` changes across hooked processes and persists reliably across reboots. However, Vector's `LoadedApkCreateCLHooker` can re-dispatch `onPackageReady` (`isFirstPackage = true`) multiple times during Split-APK / `ClassLoader` updates, which caused duplicate hook callbacks (fixed by single-shot guards in `v1.4.4`).
- **LSPosed**: `LSPosedRemotePreferences` depends on Binder IPC to `lspd` and its `XposedService` binding lifecycle. Immediately after a cold reboot or when switching between LSPosed and Vector, early `onPackageReady` / `Application#attach` queries can return empty or stale values until `XposedService` attaches, and Android 14+ target-process visibility requires explicit `<queries>` entries.
- **PixelTweaks `v1.4.4+` Multi-Channel Sync**: Combines live `RemotePreferences` listeners, explicit package-targeted broadcasts (`RECEIVER_EXPORTED` system event hub + `<queries>` manifest declarations), and Direct-Boot `RemotePrefProvider` DE reconciliation (`deRev >= currentRevision`) backed by automatic scheduled (`1.5s` / `5s` / `12s`), `Application#onCreate`, and `ACTION_USER_PRESENT` unlock retries inside `ProcessRuntime`, plus an immediate full-settings broadcast when `XposedService` binds.
- **User Recommendation**: Especially when running **LSPosed** (or after switching frameworks between LSPosed and Vector), open **PixelTweaks** once after installing or updating to clear Android `STOPPED` state and synchronize both DE storage and `RemotePreferences` before rebooting.

## 📝 Changelog

- Changelog: [ChangeLogs.md](ChangeLogs.md) ([繁體中文](CHANGELOG_ZHT.md))

## 🛠️ Requirements & Installation

- **Root + LSPosed v2.x or Vector** (any framework implementing `libxposed` API 102).
- **Android 17 (API 37)** `CP3A` / `CP4A` or newer.
- **Static Scope**: `android` (System Framework), `com.android.systemui`, and Pixel Launcher.

### Install
1. Build locally or trigger the manual GitHub Actions workflow (**Actions -> Build PixelTweaks APKs -> Run workflow**) to publish/download `pixel-tweaks-v1.4.9-debug.apk` or `pixel-tweaks-v1.4.9-release.apk`.
2. Install the APK and enable PixelTweaks in your Xposed manager.
3. Open **PixelTweaks** once (especially on **LSPosed** or after switching frameworks) to clear Android `STOPPED` state and synchronize both DE settings and `RemotePreferences`.
4. Reboot your device.

## 📦 Build & Signing Instructions

### 1. Building Locally or via GitHub Actions
- **GitHub Actions (Manual + Auto Release)**: Navigate to **Actions -> Build PixelTweaks APKs** and click **Run workflow**. Both `debug` and `release` APKs are compiled, tested, signed with the repository's shared [`debug.keystore`](debug.keystore) so both variants share an identical certificate for seamless switching, uploaded as workflow artifacts, and automatically attached to a GitHub Release (`v<version>`) with English notes parsed from [ChangeLogs.md](ChangeLogs.md).
- **Windows Batch Script**: Double-click **`Build_APKs.bat`**.
- **Terminal**:
  ```bash
  ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
  ```
  Outputs are written to `app/build/outputs/apk/`.

### 2. Local Personal Signing Override (Never Committed)
Both `app/keystore/` and `local.properties` are strictly excluded by `.gitignore`.
1. Place your personal keystore at **`app/keystore/release.jks`** (or configure a custom relative path via `keystore.file=...`).
2. Add credentials to **`local.properties`**:
   ```properties
   keystore.storePassword=your_store_password
   keystore.keyAlias=your_key_alias
   keystore.keyPassword=your_key_password
   # Optional: set to false if debug builds should stay signed with project debug.keystore
   keystore.signDebug=true
   ```
3. When local personal signing credentials exist, Gradle automatically signs **both `release` and `debug`** locally with your personal key; otherwise both fall back to the shared [`debug.keystore`](debug.keystore).

## 📄 License

This project is licensed under the **GNU General Public License v3.0 (GPL-3.0)**. See [LICENSE](./LICENSE).

## 📚 Credits & Acknowledgments

- **Inspiration**: Initial concept inspiration from [PixelXpert](https://github.com/siavash79/PixelXpert).
- **Architecture & Feature References**:
  - Per-feature runtime fault-isolation concept for `FeatureHealthGuard` (`CrashGuard`), Compose brightness mirror-skip / restart-bit handling (`AutoBrightness`), ongoing notification pinning (`OngoingNoDismiss`), and lockscreen charging telemetry indication (`ChargingDetails`) inspired by [PixelInjector](https://github.com/hxreborn/PixelInjector).
  - Compose QQS brightness slider slot reordering & `SceneContainer` `BrightnessSliderContainer` replay concepts referenced from [Iconify](https://github.com/Mahmud0808/Iconify) (DrDisagree) and [PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next).
  - Adaptive brightness toggle button design and 24x24 sun/`A`/`M` vector glyphs inspired by [LineageOS](https://github.com/LineageOS) and [PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next).
- **Related Projects**: [DialerTweaks](https://github.com/hohojia886/DialerTweaks)
- **Thanks**: [Android Team](https://github.com/android), [@topjohnwu](https://github.com/topjohnwu), [@rovo89](https://github.com/rovo89), [LSPosed Team](https://github.com/LSPosed), and [Vector Team](https://github.com/JingMatrix/Vector).
- **AI Co-Development**: **Antigravity** — architecture refactoring, feature implementation, debugging, and unit testing.
