### v1.4.9
- 🩺 **Hook Health / Circuit Diagnostics (`PIX-008`)**:
  - Added bounded single-line `lastError` summaries (max `160` chars, newline-sanitized) to `FeatureHealthSnapshot` in `FeatureHealthGuard` while keeping `isTripped`/`recordSuccess()` hot paths allocation-free.
  - Added `HookHealthReport` primitive-array `Intent` codec (clamped lengths, capped at `64` snapshots) and on-demand pull IPC (`ACTION_REQUEST_HEALTH_REPORT` / `ACTION_HEALTH_REPORT`) in `IpcContract`, `BroadcastSender`, and `ProcessRuntime`, using reflective `sendBroadcastAsUser` inside `system_server` to avoid `ContextImpl`'s `Log.wtf` warning.
  - Enforced strict trust verification on both ends (request handler requires `allowLaunchers = false`; app report receiver uses `allowLaunchers = true` with `FLAG_SYSTEM`/`FLAG_UPDATED_SYSTEM_APP` verification and registers/unregisters directly on `SettingsActivity`).
  - Added **Hook Health** row and scrollable Material 3 detail dialog under **Others** (visible in both Debug and Release builds), isolated in a dedicated `SettingsViewModel.hookHealthReports` `StateFlow` so incoming reports never trigger full-screen recomposition.
- 🌐 **Localization & Tests**:
  - Added 9 localized Hook Health string resources across all 19 `res/values*/strings.xml` locales.
  - Added `HookHealthReportTest` and expanded `FeatureHealthGuardTest`, `BroadcastSenderTest`, and `SettingsViewModelTest` (`38` suites / `188` passing tests).

### v1.4.8
- 🛡️ **Security & IPC Hardening**:
  - Verified `FLAG_SYSTEM`/`FLAG_UPDATED_SYSTEM_APP` package checks across `IpcContract` and `RemotePrefProvider`, split sender/read trust roles (excluding launchers from settings receivers and stripping `expected_pass_len` outside module/verified SystemUI, restricting external writes to `expected_pass_len` from verified SystemUI/root/system), and fixed root UID `0` handling.
  - Set `BootReceiver` to `android:exported="false"` and switched post-boot security bypass resets to `Settings.Global.BOOT_COUNT` once-per-boot tracking so delayed `ACTION_BOOT_COMPLETED` deliveries cannot wipe active bypasses mid-install.
  - Hardened `EasyUnlockHook` with consistent `getPinLength()`/`isAutoPinConfirmEnabled()` spoofing across wrong-PIN retries (preventing Compose Bouncer per-keypress 1-digit submission while relying on AOSP's native lockout Enter fallback), primary-user (`userId == 0`) scoping, `isEnabled` gating on learning hooks, and queued deferred saves flushed on context bind.
  - Hardened `PackageManagerHook` with active timestamp preservation on dual-toggle updates, `-1L` expired sentinel enforcement, session-scoped `lastInstallSessionTime` cleanup, and fail-closed suspend-hook guarding.
- 🎨 **Compose, Quick Settings & SystemUI Stability**:
  - Eliminated `WeakHashMap` strong value→key retention cycles and live-toggle double-wrapping in `QsBrightnessHook`, added live-toggle OFF slot unwrapping (`slotOrigins` / `unwrapSlot`), Compose observation across outer layout composables and wrapped proxies, balanced Compose replace groups (`GROUP_QQS_BRIGHTNESS`, `GROUP_QS_SHARED_ON`/`OFF`), `onContextReady` sync, hot-path Compose reflection/resource caches, and consolidated lambda proxy creation via `createLambdaProxy`.
  - Switched `OngoingNotificationPinHook` to zero-delay live dismissibility evaluation at swipe/query time (`ExpandableNotificationRow#canViewBeDismissed`/`canExpandableViewBeDismissed` with caller deoptimization plus `NotificationDismissibilityProviderImpl#isDismissable` + `NotifCollection` lookup under an isolated `OngoingNotificationPin-Provider` circuit, keeping `StatusBarNotification#isNonDismissable()` strictly as a fallback) so toggling OFF never waits for `ShadeListBuilder.buildList()` and never poisons `nonDismissableEntryKeys`, and added `Intent.FLAG_RECEIVER_FOREGROUND` to `BroadcastSender` settings sync/update broadcasts.
  - Stopped per-frame `AutoBrightnessToggleView` Binder IPC and animator restarts by making `androidViewUpdateSlot` a no-op, hoisting `PathInterpolator`, and clearing finished animators.
  - Fixed `ComposeRecompositionBridge` lock-order deadlock (snapshotting live scopes before invoking `invalidate()` outside the lock) and published reflection handles atomically.
  - Streamlined `HideVpnIconHook` to Android 17 Compose-native hooks (`SystemStatusIconsViewModelImpl` + `VpnIconViewModel`) with cached slot extractors, removing obsolete pre-Compose View/Controller hooks and Layer C scans.
  - Guarded `ClearAllButtonHook` and `NetworkTrafficHook` method lookups from escalating to framework base views, added `isInstance` checks, and fixed `NetworkTrafficHook` 1ms speed spikes, duplicate polling loops, and threshold-change refreshes.
  - Fixed `DoubleTapToSleepHook` launcher widget interception (`Workspace#onTouchEvent` + `ACTION_UP` tap timeout) and `StatusBarKeyguardViewManager` Bouncer tracking (`reset` arg + `hidePrimaryBouncer`/`hide`).
  - Added `FeatureHealthGuard` wrapping to `StatusBarTintManager`, main-thread marshaling to `BatteryPercentViewInjector#updatePercentTextColors`, and `mainHandler` confinement for `BatteryStateController` pulse state.
  - Clamped Tablet Mode DPI calculations to `[120, 640]`, matched exact primitive `Int` overloads in `TabletModeDpiController` with an independent `Settings.Secure` fallback, and updated `EnergyRingHook` to mount lazily only when enabled and detach cleanly on disable.
- ⚙️ **Core Runtime, Storage & Battery Info Reliability**:
  - Fixed `ProcessRuntime` bind/callback races under `bindLock`, excluded third-party apps from DE reconciliation retries, and pruned completed `retryFutures`.
  - Switched `SettingsRepository` to single-source DE storage with one-time CE→DE migration and non-blocking async saves (preventing Direct Boot default seeding from overwriting CE settings), and added monotonic revision guards in `ModuleSettings`.
  - Isolated `BatteryData` into its own `StateFlow` in `SettingsViewModel` so 2s Root battery polling no longer forces full-screen Compose recomposition.
  - Hardened `BatteryUtils` to discard stderr, verify exit code and output delimiter, drain/close/destroy subprocesses cleanly in `try/finally` with `runInterruptible`, and use `Float.NaN` for missing temperatures so `<= 0°C` reads accurately.
- 📦 **APK Size, R8 Optimization, Tests & CI Cleanup**:
  - Replaced blanket package R8 `-keep` rules with a minimal `XposedEntry` keep rule (`onModuleLoaded`, `onSystemServerStarting`, `onPackageReady`).
  - Replaced `material-icons-extended` and `com.google.android.material:material` with minimal in-repo `AppIcons`, `material-icons-core`, and `Theme.AppCompat.DayNight.NoActionBar` (shrinking the Release APK by ~26% / ~937 KiB).
  - Removed dead code and unused assets/dependencies/docs (`ViewHierarchyUtils`, unused `Logger` overloads & eager `inline`, retired `EXTRA_BATTERY_*` / `IS_FIRST_UNLOCK_DONE` keys, `SettingsEvent.RefreshBatteryInfo`, unused XML themes/drawables/colors, `espresso-core`, `Comments.md`, and `Logger.md`).
  - Simplified `.github/workflows/build.yml` to cache `~/.m2/repository/org/robolectric` with `-Drobolectric.dependency.repo.url` instead of a hardcoded SDK 34 SHA-512 pre-fetch.
  - Expanded unit test coverage to `180` passing tests across `37` suites (adding `IpcContractTest`, `StatusBarTintManagerTest`, and `TabletModeDpiControllerTest`).

### v1.4.7
- 📌 **Pin Ongoing Notifications**:
  - Added `OngoingNotificationPinHook` targeting `StatusBarNotification#isNonDismissable()` inside SystemUI via a new guarded return-value transformer (`hookAfterTransformGuarded` keeping `chain.proceed()` strictly outside module exception boundaries).
  - Prevents ongoing notifications from being accidentally swiped away while preserving native non-dismissable flags untouched (default off, isolated under `FeatureHealthGuard`, single-shot `AtomicBoolean` guard).
- ⚡ **Lockscreen Charging Details**:
  - Added `LockscreenChargingHook` appending live wattage, voltage, current (in Amps), and temperature (`W • V • A • °C`) directly beneath the native bottom lockscreen charging indication text without requiring Root or background polling.
  - Primarily hooks `KeyguardIndicationControllerGoogle#computePowerIndication()` (falling back to AOSP `KeyguardIndicationController`, then `KeyguardIndicationRotateTextViewController#updateIndication` for `INDICATION_TYPE_BATTERY`), widens microamps to `Long` before `abs(...)` to handle Pixel current polarity and `Int.MIN_VALUE` safely, prevents duplicate appends, relaxes `TextView.maxLines` while enabled, restores stock limits when disabled, and requests a live indication refresh on toggle changes.
- 🌐 **Localization, Tests & Previews**:
  - Added toggle entries under **Interface & Quick Settings**, updated all 19 `strings.xml` locales (both toggles default off), added unit tests in `HookExtensionsTest`, `OngoingNotificationPinHookTest`, `LockscreenChargingHookTest`, `SettingsViewModelTest`, and `XposedEntryTest`, and refreshed the Debug UI preview screenshots (`art/screenshot*.png`).
- 🙏 **Credits & Acknowledgments**:
  - Ongoing notification pinning (`OngoingNoDismiss`) and lockscreen charging telemetry indication (`ChargingDetails`) hook patterns inspired by [PixelInjector](https://github.com/hxreborn/PixelInjector).

### v1.4.6
- ☀️ **Brightness Slider in First Pull-Down (QQS)**:
  - Displays the native Android 17 `BrightnessSliderContainer` directly above the two rows of Quick Tiles on the first status bar pull-down across both `QSFragmentCompose` (`QuickQuickSettingsLayout` + `QuickSettingsLayout`) and `SceneContainer` (`ShadeSceneKt#MediaAndQqsLayout*` + `ToSingleShadeTransitionKt#toSingleShadeTransition`) Compose pipelines.
  - Shares the slider element key seamlessly into expanded Quick Settings, includes optional `DrawPunchHoleElement` notification cutout tracking, honors `qs_brightness_margin_top` spacing and `shade_panel_fallback` mirror colors, and automatically yields in Split Shade / landscape / Tablet Mode (`mediaInRow == true` or `config_use_split_notification_shade`).
  - Wired into `ComposeRecompositionBridge` for instant live toggles (clearing weak slot caches automatically) and protected with immutable-safe `hookModifyArgsGuarded` plus single-shot `AtomicBoolean` guards.
- 🔆 **Auto-Brightness Toggle Button Beside Brightness Slider**:
  - Adds a native Material 3 morphing adaptive-brightness toggle (`AutoBrightnessToggleView`, squircle↔pill animation, `200ms` `PathInterpolator`, dynamic SystemUI `materialColor*` theming, and programmatic 24x24 sun + `A`/`M` vector paths requiring zero module APK resources) aligned at `CenterEnd` of the brightness slider in both QQS and expanded QS.
  - Tap toggles `Settings.System.SCREEN_BRIGHTNESS_MODE` with haptic feedback and live `ContentObserver` sync; long press opens Display Settings and collapses the notification shade.
  - Automatically skips mirrored drag overlays (`DrawInContainer*` / `DrawInOverlay*` / `ContainerElement`), preserves Compose slot-table stability on forced-restart frames (`changed and 1`), unwraps slider `Modifier` padding cleanly when toggled off, and automatically disables itself if a ROM ships native `drawAutoBrightnessButton`.
- 🛡️ **Fault Isolation, Localization & Tests**:
  - Isolated `QsBrightnessHook` into three independent `FeatureHealthGuard` circuit handles (`QsBrightness-Fragment`, `QsBrightness-Scene`, `QsBrightness-AutoButton`).
  - Added full translations across all 19 `strings.xml` locales (default off for both switches) and added `QsBrightnessHookTest` covering reactive recomposition, single-shot guards, QQS prepend ordering, double-wrap prevention, modifier padding/unwrapping, restart-bit detection, 3-circuit isolation, and `AutoBrightnessToggleView` lifecycle.
- 🙏 **Credits & Acknowledgments**:
  - Compose QQS brightness slider slot reordering & `SceneContainer` `BrightnessSliderContainer` replay reference inspired by [Iconify](https://github.com/Mahmud0808/Iconify) (DrDisagree) and [PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next).
  - Adaptive brightness toggle button design, Material 3 vector path glyphs (sun + `A`/`M`), and Compose mirror-skip / restart-bit handling inspired by [LineageOS](https://github.com/LineageOS), [PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next), and [PixelInjector](https://github.com/hxreborn/PixelInjector).

### v1.4.5
- 🛡️ **Hide VPN Icon Hardening & Rapid-Toggle Stability**:
  - Removed obsolete CP2A `Settings.Secure` (`icon_blacklist`) main-thread read/writes from `HideVpnIconHook` (`SystemStatusIconsViewModelImpl` renders directly from Compose on Android 17 `CP3A`/`CP4A`).
  - Added 50ms main-handler coalescing (`updateVpnIconVisibility` -> `performVpnVisibilityRefresh`) so rapid back-to-back toggle switches collapse cleanly into one Compose snapshot trigger and View refresh pass without UI stalls.
  - Added a `ThreadLocal` re-entrancy guard around `syncVpnViaController` so PixelTweaks' own `setIconVisibility("vpn", false)` synchronization never overwrites `lastSystemVpnVisibility` when restoring native visibility later.
  - Split `HideVpnIconHook` circuit breakers into isolated subsystem handles (`HideVpnIcon-ComposeList`, `HideVpnIcon-VpnViewModel`, `HideVpnIcon-Controller`, `HideVpnIcon-LegacyView`) so legacy view/controller faults cannot trip modern Compose suppression.
  - Expanded Compose hook reliability by probing `$$ExternalSyntheticLambda0..63`, deoptimizing `SystemStatusIconsViewModelImpl` constructors, `SnapshotStateKt__DerivedStateKt#derivedStateOf`, and `SystemStatusIconsKt`, and handling `hashCode`/`toString` directly in `wrapDerivedCalculation`.
  - Added unit tests in `HideVpnIconHookTest` covering rapid toggle coalescing, re-entrant `lastSystemVpnVisibility` preservation, and cross-layer circuit isolation.

### v1.4.4
- 🔧 **libxposed API 102 Immutable Arguments Fix (`hookModifyArgsGuarded`)**:
  - Replaced in-place `chain.args[i] = ...` writes in `HideVpnIconHook` (`DerivedSnapshotState`, `StatusBarIconControllerImpl#setIconVisibility`, and bindable VPN icon views) and `StockBatterySuppressor` (`setVisibleState` and `setVisibility`) with a new `hookModifyArgsGuarded` DSL invoking `chain.proceed(modifiedArgs)` outside the module catch block.
  - Eliminated `UnsupportedOperationException` on `Collections.unmodifiableList` inside LSPosed `chain.args` that caused `FeatureHealthGuard` (`[CircuitOpen]`) to permanently disable SystemUI hooks in `v1.4.3`.
- 👆 **Single-Shot Hook Guards & Double-Tap-to-Sleep Precision**:
  - Added idempotent framework and feature guards across `XposedEntry` (`systemServerHooked` + `hookedPackages` set) and all `FeatureHook` modules so repeated `onPackageReady` (`isFirstPackage = true`) dispatches triggered by Vector's `LoadedApkCreateCLHooker` on Split-APK / `ClassLoader` updates never register duplicate hooks.
  - Added `MotionEvent.downTime` gesture identity deduplication and `40ms..400ms` double-tap interval bounds inside `DoubleTapToSleepHook`, eliminating accidental single-tap screen-off on Pixel Launcher (Android 17 `CP4A` / Vector).
- 🔄 **SystemUI Broadcasts & Cold-Reboot LSPosed Settings Sync Hardening**:
  - Switched `SystemUiEventHub` and `SettingsActivity` dynamic system broadcast receivers from `Context.RECEIVER_NOT_EXPORTED` to `Context.RECEIVER_EXPORTED` for Android 14+ screen power, `USER_PRESENT`, battery, and power-save delivery.
  - Added `BatteryManager` capacity/status fallback probing in `SystemUiEventHub` when early Direct Boot boots have not yet emitted a sticky `ACTION_BATTERY_CHANGED` broadcast, self-healing Keyguard pause evaluation in `NetworkTrafficHook`, and superclass `mView` field resolution in `BatteryPercentViewInjector`.
  - Hardened cold-reboot and cross-framework synchronization with `<queries>` visibility in `AndroidManifest.xml`, automatic `_prefs_revision` incrementing in `RemotePrefProvider#handlePut`, authoritative `deRev >= currentRevision` reconciliation in `ModuleSettings`, deferred (`1.5s`, `5s`, `12s`), `Application#onCreate`, and `ACTION_USER_PRESENT` unlock DE retries in `ProcessRuntime`, immediate IPC broadcast upon `XposedService` bind plus daemon-executor `syncAllAsync()` in `SettingsRepository` & `SettingsViewModel`, and always-on `Logger.e` visibility for `Settings`, `Ipc`, and `SystemUiEventHub`.
  - Documented LSPosed vs. Vector settings-sync architecture and recommendations in `README.md` / `README_ZHT.md`, added `XposedEntryTest`, and expanded unit test suites across 9 test classes.

### v1.4.3
- 🛡️ **Runtime Hook Circuit Breaker (`FeatureHealthGuard`)**:
  - Added lock-free per-feature circuit breakers (`FeatureCircuitHandle` and `FeatureHealthGuard`, default threshold 5 consecutive failures) with zero-allocation volatile fast-path checks and single-shot `[CircuitOpen]` diagnostics under `PXTK_Hook`.
  - Added guarded hook DSL helpers (`HookProceed`, `hookBeforeGuarded`, `hookAfterGuarded`, `hookInterceptGuarded`) and wired every feature hook (`BatteryPercentHook`, `StockBatterySuppressor`, `BatteryPercentViewInjector`, `HideVpnIconHook`, `NetworkTrafficHook`, `ClearAllButtonHook`, `DoubleTapToSleepHook`, `QuickSettingsHook`, `EasyUnlockHook`, `PackageManagerHook`, and `ScreenshotHook`) plus `XposedEntry` feature dispatch so repeated hook faults isolate cleanly while native `chain.proceed()` exceptions propagate untouched outside module catch blocks.
- 📸 **Android 14+ Screenshot & Android 15+ Screen Recording Detection Hiding**:
  - Extended `ScreenshotHook` (`Screenshot-Server` & `Screenshot-App`) beyond `FLAG_SECURE` stripping to suppress screenshot detection deliveries (`ScreenCaptureCallbackHandler$ScreenCaptureObserver#onScreenCaptured` and `WMS`/`ATMS#notifyScreenshotListeners`) and mask screen recording visibility (`WindowManagerImpl#addScreenRecordingCallback` post-proceed masking, `ScreenRecordingCallbacks#notifyCallbacks`, `ScreenRecordingCallbackController#register` & `#dispatchCallbacks`, and `WMS#registerScreenRecordingCallback` fallback).
  - Preserved framework callback registration execution in both `system_server` and apps (`chain.proceed()` runs before masking returned active visibility) so app unregistration stays crash-free and disabling Unrestricted Screenshots live restores native notifications without restarting apps.
- 🔧 **Build & Resource Hygiene**:
  - Disabled minification and resource shrinking on `debug` builds to eliminate the AGP `DEBUGGABLE_AND_MINIFIED_ENABLED` warning while keeping R8 optimization active on `release` builds, and removed the obsolete `res/raw/keep.xml` keep rule.
  - Added `FeatureHealthGuardTest` and expanded `ScreenshotHookTest` verifying circuit-breaker isolation, guarded DSL behavior, screenshot listener suppression, and screen-recording state normalization.
- 🔋 **Status Bar Battery Percent Typography**:
  - Scaled the trailing `%` symbol one visual step smaller (`0.8f` relative size via `RelativeSizeSpan`) in `BatteryPercentViewInjector` while keeping numeric digits matched to the status bar Clock size.

### v1.4.2
- ⚡ **SystemUI Event Multiplexing, Zero-Allocation Graphics & LTPO Pacing**:
  - **Shared SystemUI Broadcast Hub (`SystemUiEventHub`)**: Consolidated screen interactive, `USER_PRESENT`, battery/charging, and power-save broadcasts from separate per-feature receivers (`EnergyRingHook`, `BatteryStateController`, `DoubleTapToSleepHook`, and `NetworkTrafficHook`) into one deduplicated receiver.
  - **Battery & Energy Ring Efficiency**: Gated `BatteryStateController` charging rainbow pulse strictly on active feature enablement (`isEnabledProvider`), replaced `ValueAnimator` instances in `BatteryStateController` and `EnergyRingView` with single 33 ms LTPO pacers (with API 35+ `30f` `requestedFrameRate` hints), eliminated per-frame `FloatArray` allocations in `BatteryColorManager` via `ThreadLocal`, switched `EnergyRingView` to hardware rendering with `onApplyWindowInsets` cutout caching, removed unconditional `requestLayout()` calls, and auto-paused/hid the ring in landscape orientation.
  - **Network Traffic & Status Bar Optimizations**: Upgraded `NetworkTrafficHook` with `ConnectivityManager.NetworkCallback` offline gating, `Keyguard` sleep pause with instant `USER_PRESENT` wake resume, `TrafficStats.UNSUPPORTED` baseline reset handling, `TypedValue.applyDimension` text sizing, tabular numeral (`tnum`) cached widths to prevent per-second `requestLayout()`, and `GB/s` formatting. Upgraded `StatusBarTintManager` (`CopyOnWriteArrayList`, non-abstract `applyDark`, color dedup), `BatteryPercentViewInjector` (`hookAfter` + cached SystemUI IDs), and `ClearAllButtonHook` (multi-instance `WeakReference` button tracking + cached Launcher resources).
  - **Zero-Allocation Lazy Logging**: Added `Logger.isLoggable` and inline lambda overloads (`d`/`i`/`w`) so disabled log strings are never constructed.
- 🛡️ **Security, Precision & Gesture Hardening**:
  - **PackageManager & DPI Stability**: Short-circuited `PackageManagerHook` signature hooks (`checkSignatures`, `compareSignatures`, `SigningDetails`) before map/clock/`ThreadLocal` work when inactive, tracked bypass windows monotonically via `SystemClock.elapsedRealtime()`, merged duplicate `createSession` hooks with cached `installFlags` field access, and cleaned up finished sessions (`destroySession` / `PackageInstallerSession`). Switched `DensityUtils` to `WindowManager.maximumWindowMetrics` and shared it with `TabletModeDpiController`.
  - **IPC & Activity Security**: Restricted `RemotePrefProvider` external writes strictly to `expected_pass_len` (`4..16` Int) and `is_first_unlock_done` (`Boolean`), removed stale Dialer packages from `TRUSTED_PACKAGES`, and marked `SettingsActivity` dynamic receivers `Context.RECEIVER_NOT_EXPORTED`.
  - **EasyUnlock, Screenshot & DT2S Fixes**: Enforced unlock/reboot state gating on `LockPatternUtils#userHas6DigitPin`, verified credential `isPin()` to ignore pattern/password entries, excluded `KeyguardPasswordViewController`, consolidated `onPasswordChecked` hooks with buffer resets, and offloaded EasyUnlock IPC persistence to a background executor. Removed dead `ScreenshotSystemUiFeature` while short-circuiting `WindowState#isSecureLocked()`. Upgraded `DoubleTapToSleepHook` to hook all Bouncer overloads with live state probing, cancel in-flight taps on swipe/multi-touch/`ACTION_CANCEL`, and cache `PowerManager#goToSleep`.
- 🔋 **Root Sysfs Polling & Companion App Lifecycle**:
  - **Zero-Fork Battery Reader**: Rewrote `BatteryUtils` to read all 17 hardware sysfs nodes via shell built-in `IFS= read -r` inside a 3-second timeout `ProcessBuilder` with merged stderr (replacing 17 `cat` forks per poll) and precompiled the serial date regex through 2039.
  - **SettingsViewModel Optimization**: Added `isForeground` gating on screen-on events, sequential coroutine battery fetches, conditional security countdown timers active only while unlock/downgrade bypasses are enabled, `Dispatchers.IO` offloading for `syncAll()`, and no-op slider deduplication.

### v1.4.1
- 🐞 **Direct Boot Startup Crash Fix**: Fixed the "Pixel Tweaks keeps stopping" crash shown upon first unlock after reboot when `PixelTweaksApp` or `BootReceiver` initialized `SettingsRepository` before Credential-Encrypted (CE) storage was unlocked. Guarded CE `SharedPreferences` reads/writes behind `UserManager.isUserUnlocked` checks, kept locked-state initialization strictly on Device-Protected (DE) storage and `RemotePreferences`, and added automatic post-unlock DE ↔ CE reconciliation plus defensive boot guards.
- 🛡️ **Hide VPN Icon Overhaul (Instant Toggle & Zero AdGuard Collateral Hiding)**:
  - **Instant UI Toggle (No Network Toggle or Reboot Needed)**: Integrated `ComposeRecompositionBridge` (`observe` + `trigger`) into Android 17 CP3A/CP4A Compose pipelines (`SystemStatusIconsViewModelImpl` multi-layer `iconViewModels` / `$$ExternalSyntheticLambda` / `DerivedSnapshotState` slot filtering and `VpnIconViewModel`), replacing ineffective `AndroidComposeView.invalidate()` calls and restoring `StatusBarIconControllerImpl` visibility reversibly without destructive `removeAllIconsForSlot` calls.
  - **Prevented AdGuard / App Notification False Positives**: Removed `NotificationIconContainer` hooks, `PhoneStatusBarView` / `KeyguardStatusBarView` recursive tree scans, `OnGlobalLayoutListener` / `OnHierarchyChangeListener` overrides, and loose `contentDescription` / `StatusBarNotification` `"vpn"` substring checks that accidentally matched AdGuard's conflict notification when Google VPN automatically connected. Hiding now strictly targets non-notification system `"vpn"` slots (`getNotification() == null` + exact VPN slot match).
- 🚀 **GitHub Actions Auto-Release**: Extended `.github/workflows/build.yml` (`permissions: contents: write`) to automatically publish or update a tagged GitHub Release (`v<version>`) attaching both identically signed `debug` and `release` APKs along with English release notes parsed from `ChangeLogs.md`.

### v1.4.0
- 🏗️ **Three-Layer Architecture Overhaul (`core/` + `features/` + `app/`)**: Rebuilt the module entry (`XposedEntry`), declarative `FeatureHook` registry, and UI layout on `main` (while backing up the v1.3.x codebase on branch `legacy-v1.3`).
- 🔄 **Root-Cause Fixes for Hook Lifecycle & Cross-Framework Settings Sync**:
  - Switched package hooking to libxposed API 102 `onPackageReady` with `param.isFirstPackage` guarding and strict `ModuleLoadedParam.isSystemServer` separation.
  - Replaced the single `Application.onCreate()` hook with multi-anchor context acquisition (`ProcessRuntime`: `Instrumentation.callApplicationOnCreate` + `ActivityThread.handleBindApplication` deoptimization, `Application.attach`, `Application.onCreate` subclass deoptimization, and opportunistic UI View self-healing), eliminating silent context/IPC loss on AOT-compiled kernels.
  - Moved `XposedServiceHelper.registerListener()` into process-wide singleton `PixelTweaksApp` + `XposedServiceHolder` and made `SettingsRepository` a singleton so recreated Activities never drop `RemotePreferences` writes.
  - Built 3-channel `ModuleSettings` combining live `RemotePreferences.OnSharedPreferenceChangeListener`, explicit package-targeted broadcasts (`BroadcastSender`), and monotonic `_prefs_revision` reconciliation against `RemotePrefProvider` without default-value poisoning.
- 🧹 **Android 17 CP3A/CP4A Streamlining**: Removed obsolete pre-CP3A/CP2A code paths including `SystemVersion`, Direct Mobile Data Toggle (`Dialog#show` global interception and `enable_qs_data_fix` across UI/19 locales), `UnifiedBatteryViewBinder`, `StatusIconContainer` legacy battery hooks, and `HideVpnIconHook` CP2A gating/layout-listener leaks.
- 🎨 **Reorganized UI Categories**: Regrouped settings into clean Compose cards (**Status Bar**, **Interface & Quick Settings**, **Gestures & Interactions**, **System & Security**, **Battery Info**, **Debug Logging**, and **Others**), isolating Status Bar sliders from 2s Root battery polling recompositions.
- 🔐 **Unified Signing & Manual GitHub Actions Build**: Added shared `debug.keystore` so CI and default local `debug`/`release` APKs share an identical signature, automatic local personal-keystore detection (`.gitignore`d `app/keystore/` & `local.properties`), and manual `workflow_dispatch` CI workflow (`.github/workflows/build.yml`).

### v1.3.4
- 🔋 **Quick Settings Shade Header Battery Preservation (CP3A & CP2A)**: Fixed an issue where pulling down the Quick Settings panel caused the top-right battery indicator to disappear when Status Bar Battery Percent was enabled. Added Shade Header scope and `BatteryViewModel` instance tracking across `BatteryWithEstimateKt` and `ShadeHeaderKt.BatteryInfo` (plus `MotionLayout` / Shade Header ancestor checks for CP2A `UnifiedBatteryViewBinder`), preserving the native QS battery icon and remaining time estimate across standalone Compose recompositions while keeping home/keyguard status bar replacement active.
- 🧪 **Unit Tests**: Expanded `BatteryPercentHookTest` with QS Shade Header bypass and Kotlin value-class name mangling verification (94 tests passed).

### v1.3.3
- 🔋 **Android 17 CP3A Offline Battery Fix & Zero-Flicker Toggle**: Introduced an R8-resilient `ComposeRecompositionBridge` (combining `MutableState` snapshot reads and `RecomposeScope` invalidation) with atomic same-frame visibility swapping, permanently resolving the CP3A offline reboot stock battery icon overlap and eliminating toggle flicker.
- 🎨 **Status Bar Double Tap To Sleep (Android 17)**: Restored status bar DT2S on Android 17 (`CP3A.261005.005`) by hooking `PhoneStatusBarView#onTouchEvent`, adopting `ViewConfiguration.scaledDoubleTapSlop` for adaptive double-tap tolerance, and converting legacy `KeyguardAbsKeyInputViewController` lookups to non-error probes.
- 🛡️ **Android 17 CP3A Compatibility & Clean Logcat**: Resolved `HideVpnIconHook` constructor hook ordering and safe reflection lookups (`removeAllIconsForSlot` / `mIgnoredSlots`), and silenced expected cross-firmware class probe noise (`PermissionManagerServiceImpl`) in `PackageManagerHook`.
- 🏗️ **Major Modularization & Standards Audit**: Split `BatteryPercentHook` into `BatteryStateController`, `StockBatterySuppressor`, `BatteryPercentViewInjector`, and shared `ComposeRecompositionBridge`; decomposed `SettingsScreen` into `SettingsCommonComponents`, `BatterySettingsSection`, and `OthersSection`; extracted `EnergyRingView`, `TabletModeDpiController`, and shared reflection utilities (`HookUtils.findField` / `findMethod`); aligned all `.kt` files with `Logger.md` / `Comments.md` standards and expanded the unit test suite to 92+ tests.

### v1.3.2
- 📦 **Scoped Signature Bypass & Package Downgrade**: Scoped install-time signature bypass using thread-local depth tracking (`withInstallVerification`) to prevent global bypass leaks, while hooking `PackageManagerServiceUtils#compareSignatures` and hidden `SigningDetails` capability checks (`checkCapability`, `hasAncestorOrSelf`, `signaturesMatchExactly`, etc.) to allow switching between Debug and Release builds.
- 📱 **Tablet Mode & System Server Stability**: Resolved `systemReady` reflection lookup failure on modern Android releases and integrated state-aware density action resolution (`decideDensityAction`), ensuring Tablet Mode applies reliably to `DEFAULT_DISPLAY` without getting reset during settings sync broadcasts.
- 🔒 **EasyUnlock & Security Hardening**: Optimized credential verification checks to prevent false-positive PIN learning, eliminated callback hook memory leaks, disabled application backup (`allowBackup="false"`), and ensured security switches auto-reset on boot.
- 🛡️ **Secure IPC & Xposed Service Integration**: Replaced implicit IPC broadcasts with explicit package targeting (`setPackage`) for sensitive payloads, and integrated `io.github.libxposed:service` for low-latency early remote preference synchronization.

### v1.3.1
- 🔒 **EasyUnlock Android 17 CP3A Bouncer Refactoring**: Resolved Auto PIN Confirm issues on Android 17 (`CP3A` build) by adding pre-clear entry text capture and direct `LockPatternUtils` credential interception.
- 🛡️ **RemotePrefProvider IPC Authorization Fix**: Implemented dynamic `getPackagesForUid` caller verification in `RemotePrefProvider`, ensuring reliable Direct Boot settings reads/writes for SystemUI and Launcher across all firmware builds.
- 🐞 **LSPosed Package Loaded Re-Entrancy Fix**: Prevented `LoadedApk` re-entrancy NPEs during early module loading by using system ActivityThread context.

### v1.3.0
- 🔋 **Energy Ring Visual Effects**: Added 3s unlock neon glow pulse and low-battery (<10%) once-per-minute 1.5s breathing alert.
- 📝 **Code Quality & Log Normalization**: Standardized logcat tags (`PXTK_`) across all 32 source files and created `Logger.md` & `Comments.md` standards.
- 🧪 **Test Suite Expansion**: Added unit tests for Logger, Energy Ring, and documentation guards (76 tests passed).

### v1.2.9
- 🔋 **Battery Percentage Refactoring**: Updated status bar battery percentage implementation to support new Android 17 builds (`CP3A` firmwares). Note: Pixel 11 series builds with different build tags may not be compatible.
- 🛡️ **Hide VPN Icon**: Added feature to hide the system VPN status bar icon (18 languages supported).
- 🌐 **Full Multi-Language Support**: Completed missing Italian and Hungarian language packs, ensuring 100% string coverage across 18 non-English languages.

### v1.2.8
- ℹ️ **System Build Number**: Display system build number under "Others" (17 languages supported).
- ⚙️ **Mobile Data Toggle**: Limit direct mobile data toggle to specific Android 17 builds (`CP2A.260605/260705/260805`), as this feature is no longer needed starting from `CP3A.260905`.

### v1.2.7
- ⚡ **Mobile Data Confirmation Bypass Fix**: Fixed mobile data toggle confirmation bypass feature with 0ms visual flicker and full multi-language compatibility.

### v1.2.6
- 🛡️ **Camera Ring Touch Pass-Through**: Prevented camera energy ring overlay from blocking touch interactions in third-party apps.
- 🔒 **Boot Security Switch Auto-Reset**: Fixed `BootReceiver` lifecycle to unconditionally reset security switches on device boot.

### v1.2.5
- 🛡️ **IPC & Security Hardening**: Enhanced cross-process communication security and identity verification across system components.
- 🔒 **Package Installer & Timeout Stability**: Improved signature bypass session tracking and aligned security policy timeout countdowns.
- 🚀 **Centralized IPC Dispatcher**: Unified broadcast receiver registration across SystemUI, SystemServer, and Launcher processes.
- 🔋 **Battery & System UI Restorations**: Restored SystemUI broadcast sync, improved camera cutout overlay compatibility, and added screen-off animation power saving.
- ⚡ **Real-Time Slider Responsiveness**: Fixed parameter extra type parsing for instant UI slider responsiveness across all fine-tuning settings.
- 🧪 **Comprehensive Test Suite Expansion**: Expanded unit test coverage from 32 to 58 tests across all new features, utility classes, repositories, and ViewModels.

### v1.2.4
- 💫 **Camera Hole Energy Ring Smooth Rotation**: Added "Rotate Ring Over Time" feature toggle, continuously animating the start angle of the battery ring around the front camera cutout.
- ⚡ **LTPO 30 FPS Frame Throttling & Real-Time Sync**: Synchronized start angle directly with `System.currentTimeMillis() % 60000L` for seamless instant angle positioning upon screen wake, while capping animation frequency at 30 FPS to allow LTPO displays to drop to 30Hz VRR.
- 🎨 **System Power Save Mode & Color Synchronization**: Added dynamic `PowerManager.ACTION_POWER_SAVE_MODE_CHANGED` listener to instantly update both Energy Ring and status bar battery percentage text to orange-yellow (`#FF9500`) during Battery Saver mode, with full charging HSV rainbow gradient pulse sync.

### v1.2.3
- 🛡️ **Cross-Process Communication & Storage Security Hardening**: Upgraded IPC communication and storage bridge mechanisms with thread-safe multi-user App ID matching and strict access control, ensuring robust real-time settings synchronization and hardware metric reading.
- 🔒 **Security Policy & Authorization Scoping**: Strengthened anti-tamper protections for policy bypasses using monotonic runtime timers (`SystemClock.elapsedRealtime`) and strictly scoped advanced privilege bypasses to active installation operations.
- 🔋 **Status Bar Battery Suppression & Typography Alignment**: Precisely targeted Android 17 status bar components to suppress stock battery icons while seamlessly matching native clock typography and spacing.

### v1.2.2
- 🔋 **Camera Hole Energy Ring**: Added dynamic battery level & charging status energy ring rendered around front camera cutout (`DisplayCutout`) with color thresholds (<=20% Yellow, <=10% Red, >20% Cyan/Green), charging HSV pulse animation, and 2.0dp default stroke width. Pauses animations & draws when screen turns OFF (`ACTION_SCREEN_OFF`) for zero background power drain.
- ⚙️ **Camera Energy Ring Customization & Controls**: Added feature toggle and fine-tuning sliders for Ring Radius Offset (`-2.0dp` ~ `+2.0dp`) and Ring Stroke Width (`1.0dp` ~ `3.0dp`) with discrete 5-step snapping and "Show Only While Charging" toggle.
- 🐞 **Debug Master Logging Leak Fix**: Enforced Master Log toggle checks across all SystemServer and ViewModel logging calls to ensure complete log privacy when Debug Master switch is OFF.

### v1.2.1
- 🌐 **Global Multi-Language Selection (18 Languages)**: Added Android 13+ native Per-App Language Selection supporting 18 global languages across Pixel device sales markets with a scrollable radio-button selection dialog and merged "Others" category card.
- 🔋 **Screen OFF Battery Auto-Pause Protection**: Added dynamic `ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON` broadcast listeners to automatically cancel the 2s Root battery refresh Coroutine loop when the screen is turned off or locked, achieving zero background power drain.
- 🎨 **UI Alignment & Color Consistency**: Replaced `OutlinedCard` with Material 3 filled `surfaceContainerHigh` cards to ensure 100% color alignment across light, dark, and dynamic wallpaper themes.

### v1.2.0
- 🏗️ **Full MVVM & Unidirectional Data Flow (UDF) Architecture**: Major architectural refactoring decoupling the UI layer (`SettingsActivity`, `SettingsScreen`) from business logic and data persistence (`SettingsViewModel`, `SettingsRepository`). Reduced Activity from 400+ lines down to a clean 40-line View.
- ⚡ **Coroutine-Based Timers & StateFlow**: Replaced legacy `Handler`/`Thread` timers with lifecycle-aware Kotlin Coroutines (`viewModelScope.launch`) and unified state management into a single immutable `StateFlow<SettingsUiState>`.
- 📁 **Clean Package Restructuring**: Reorganized the project into distinct layers (`presentation/`, `data/repository/`, `ui/`).

### v1.1.0
- 🔋 **Battery Info Suite & Real-Time Monitoring**: Added on-demand Battery Info card (requires Root) featuring 18 advanced hardware and real-time battery metrics (instant wattage W, voltage V, current mA, stored charge mAh, charge cycles, calculated & chip capacity health scores, temperature °C, internal resistance mΩ, serial number, manufacture date & age, and current max charging limits) with a 2s foreground auto-refresh timer and clean two-line layout.
- 📱 **Tablet Mode & Dynamic Density**: Added Tablet Mode toggle that dynamically calculates the required display density ($\text{sw} \ge 600\text{dp}$) from screen physical resolution and applies it via LSPosed system server integration.
- ⚡ **Performance & Synchronization Optimizations**: Optimized Compose UI recomposition performance with `remember(context)`, cached reflection methods in `PackageManagerHook`, and aligned `ENABLE_TABLET_MODE` IPC synchronization across boot and pause events.

### v1.0.9
- 📱 **Tablet Mode & Dynamic DPI Calculation**: Added Tablet Mode toggle with dynamic DPI calculation based on screen physical resolution ($sw \ge 600dp$) and pure LSPosed system server integration.
- 📱 **Tablet Mode Fallback Fix**: Refined `ClearAllButtonHook`'s fallback trigger logic (adding `smallestScreenWidthDp >= 600` detection) to ensure tablet mode or lowered DPI setups reliably invoke the floating right-center "Clear all" button layout.

### v1.0.8
- 🎨 **Compose UI Layout & Spacing Polish**: Refined switch summary text constraints (auto-wrapping, 16dp spacing), switch thumb check/cross icons and colors, top app bar height, and title wording.
- 🧪 **ProGuard/R8 Rules & Test Suite Optimization**: Optimized R8 keep rules (`proguard-rules.pro`) for Compose minification and expanded unit test validations.

### v1.0.7
- 🎨 **Jetpack Compose + Material 3 Refactoring**: Upgraded the Settings UI from legacy XML layouts to modern Jetpack Compose with full Material You / Material 3 dynamic color support.
- 📂 **Package & Directory Alignment**: Restructured all Kotlin hook files into 4 clean package categories (`security`, `interface`, `gestures`, `quicksettings`) matching the 1:1 structure of the UI.
- 🐞 **Debug Logging Streamlining**: Organized debug logging options in UI with clear Logcat tag search identifiers.

### v1.0.6
- 🚀 **Simplified Architecture & Flavor Unification**: Removed Full/Lite build variants into a unified PixelTweaks build with reduced APK size.
- 🗑️ **Feature Deprecation**: Completely extracted and removed Call Recording & Call Notes features into [DialerTweaks](https://github.com/hohojia886/DialerTweaks).

### v1.0.5
- 🛡️ **IPC Security & Whitelist Enforcement**: Enforced strict UID access controls in `RemotePrefProvider` and updated trusted package whitelists for launcher components.
- ⚡ **Reflection & Event Interception Performance Optimizations**: Cached Java reflection fields/methods in high-frequency hooks (DoubleTapToSleep, QuickSettings, ScreenshotHook) to eliminate UI latency and reduce GC overhead.
- 🧹 **Dead Code Removal & Log Debouncing**: Cleaned up uncalled code blocks and debounced duplicated IPC broadcast log outputs for a cleaner Logcat experience.

### v1.0.4
- 🛠️ **Settings Persistence & Self-Healing Architecture**: Refactored preference storage to establish LSPosed RemotePreferences as the primary source of truth, resolving preference loss and boot override issues when installing other modules.
- 🔄 **Bidirectional Sync & Direct Boot Protection**: Implemented robust startup CE/DE self-healing and `ACTION_USER_UNLOCKED` synchronization to ensure user settings are never overwritten and sync instantly across processes.

### v1.0.3
- 🐛 **LSPosed API 102 Exception Fix**: Resolved an `UnsupportedOperationException` in `ScreenshotHook` by replacing immutable argument list mutations with standard `chain.proceed(args)` calls.
- 🛡️ **Native Library Load Protection**: Wrapped DexKit native library loading (`libdexkit.so`) in `runCatching` safety blocks to prevent thread crashes in multi-module environments.
- 📶 **Network Traffic & IPC Guard**: Fixed zero-value defaults for traffic font size/polling interval and improved SystemUI IPC preference fallback reliability across initial installs.

### v1.0.2
- 🔓 **Direct Boot DE Storage Unified Loader**: Unified all 10 hook modules to prioritize reading settings directly from DE (Device-Protected) storage via `RemotePrefProvider` on early boot, completely resolving FBE encryption barriers prior to the first unlock.
- ⚙️ **Default Settings Realignment**: Realigned Call Recording and Call Notes default states to OFF for a cleaner initial installation experience.

### v1.0.1
- 🔀 **Feature Mutual Exclusion**: Call Recording and Call Notes cannot be enabled at the same time in Settings to prevent audio conflict.
- 🔓 **Easy Unlock Fix**: Fixed PIN length reset issues after app updates or reboots by adding robust DE storage fallback queries.
- 🎨 **DT2S Tuning**: Made double-tap to sleep more responsive and easier to trigger on the launcher.
- 🐞 **Log Coverage**: Added complete log output for all switches and sliders.
