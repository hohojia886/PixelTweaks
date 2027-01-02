### v1.4.9
- 🩺 **Hook 健康狀態／熔斷診斷介面（`PIX-008`）**：
  - 於 `FeatureHealthGuard` 的 `FeatureHealthSnapshot` 新增單行長度受限的 `lastError` 摘要（上限 `160` 字元、去除換行），並維持 `isTripped` / `recordSuccess()` 熱路徑零額外配置。
  - 新增 `HookHealthReport` 原生陣列 `Intent` 編解碼器（防護異常長度、上限 `64` 筆）並於 `IpcContract`、`BroadcastSender` 與 `ProcessRuntime` 實作按需拉取廣播（`ACTION_REQUEST_HEALTH_REPORT` / `ACTION_HEALTH_REPORT`）；在 `system_server` 內改採反射呼叫 `sendBroadcastAsUser` 以避免 `ContextImpl` 輸出 `Log.wtf` 警告。
  - 雙端強制驗證呼叫者身分（請求端維持 `allowLaunchers = false`；App 接收端採 `allowLaunchers = true` 並驗證 `FLAG_SYSTEM`/`FLAG_UPDATED_SYSTEM_APP`，且直接於 `SettingsActivity` 註冊與反註冊）。
  - 於 **其他** 卡片新增 **Hook 健康狀態** 項目與可捲動 Material 3 詳情對話框（Debug 與 Release 皆顯示），狀態獨立於 `SettingsViewModel.hookHealthReports` `StateFlow` 以避免全畫面重組。
- 🌐 **多國語系與單元測試**：
  - 於全部 19 語系 `res/values*/strings.xml` 補齊 9 個 Hook 健康狀態字串資源。
  - 新增 `HookHealthReportTest` 並擴充 `FeatureHealthGuardTest`、`BroadcastSenderTest` 與 `SettingsViewModelTest`（`38` suites、`188` 項全數通過）。

### v1.4.8
- 🛡️ **安全性與 IPC 權限強化**：
  - 於 `IpcContract` 與 `RemotePrefProvider` 全面強制驗證 `FLAG_SYSTEM`/`FLAG_UPDATED_SYSTEM_APP`，切分呼叫者信任角色（設定廣播排除 Launcher、`get` 在模組與已驗證 SystemUI 外過濾 `expected_pass_len`、外部寫入僅限已驗證 SystemUI/root/system 的 `expected_pass_len`），並修正 root UID `0` 遭誤擋問題。
  - 將 `BootReceiver` 改為 `android:exported="false"`，並以 `Settings.Global.BOOT_COUNT` 實作每次開機僅重置一次，避免延遲送達的 `ACTION_BOOT_COMPLETED` 在安裝途中誤清進行中的安全繞過開關。
  - 強化 `EasyUnlockHook`：於錯誤 PIN 重試期間維持 `getPinLength()` / `isAutoPinConfirmEnabled()` 偽裝一致（防止 Compose Bouncer 每按一鍵即自動送出 1 位數驗證，改交由 AOSP 原生 lockout 顯示 Enter 鍵）、限定主使用者（`userId == 0`）、學習勾點補齊 `isEnabled` 門檻，以及排隊延遲儲存並於 Context 就緒時寫入。
  - 強化 `PackageManagerHook`：雙開關切換時保留既有活躍時間戳、強制處理 `-1L` 逾期標記、將 `lastInstallSessionTime` 嚴格限縮並於會話結束時清理，並在 suspend Hook 數量為 `0` 時採 fail-closed 返回。
- 🎨 **Compose、快捷設定與 SystemUI 穩定性修復**：
  - 修正 `QsBrightnessHook` 中 `WeakHashMap` value→key 強引用循環與即時切換重複包裝問題，新增關閉時還原原始 slot（`slotOrigins` / `unwrapSlot`）、外層版面與代理 `composeBridge` 觀察、平衡 Compose replace group（`GROUP_QQS_BRIGHTNESS`、`GROUP_QS_SHARED_ON`/`OFF`）、`onContextReady` 同步、熱路徑反射／資源快取，並以 `createLambdaProxy` 收斂代理建立。
  - 將 `OngoingNotificationPinHook` 改為滑動與查詢當下即時評估（掛鉤 `ExpandableNotificationRow#canViewBeDismissed`/`canExpandableViewBeDismissed` 並去最佳化呼叫端，搭配獨立熔斷器 `OngoingNotificationPin-Provider` 保護的 `NotificationDismissibilityProviderImpl#isDismissable` 與 `NotifCollection` 查詢，`StatusBarNotification#isNonDismissable()` 僅作為退回備援），避免污染 `nonDismissableEntryKeys` 快取使關閉開關立即零延遲生效；同時為 `BroadcastSender` 設定同步與更新廣播補上 `Intent.FLAG_RECEIVER_FOREGROUND`。
  - 消除 `AutoBrightnessToggleView` 每幀 Binder IPC 與動畫重啟動風暴（`androidViewUpdateSlot` 改為空操作、提升 `PathInterpolator` 並於動畫結束時清空 `animator`）。
  - 修復 `ComposeRecompositionBridge` 鎖順序死鎖風險（於鎖內快照後在鎖外呼叫 `invalidate()`）並改採不可變物件原子發佈反射句柄。
  - 將 `HideVpnIconHook` 精簡為 Android 17 原生 Compose 架構（`SystemStatusIconsViewModelImpl` + `VpnIconViewModel`）並快取 slot extractor，移除過時 Pre-Compose View/Controller 勾點與 Layer C 掃描。
  - 防護 `ClearAllButtonHook` 與 `NetworkTrafficHook` 方法查找不退回框架基底 View（加上 `isInstance` 保護），並修復 `NetworkTrafficHook` 1ms 假飆速、重複輪詢與調整門檻後不刷新問題。
  - 修復 `DoubleTapToSleepHook` 搶奪桌面小工具雙擊（改掛 `Workspace#onTouchEvent` 並加上 `ACTION_UP` 逾時判定）及 `StatusBarKeyguardViewManager` Bouncer 狀態追蹤（檢查 `reset` 布林參數並補掛 `hidePrimaryBouncer`/`hide`）。
  - 為 `StatusBarTintManager` 補齊 `FeatureHealthGuard` 包裝、`BatteryPercentViewInjector#updatePercentTextColors` 切回主執行緒，並將 `BatteryStateController` 脈衝狀態限制於 `mainHandler`。
  - 將 Tablet 模式 DPI 計算限制於 `[120, 640]`、`TabletModeDpiController` 精確比對 `Int` 多載並拆分獨立 `Settings.Secure` fallback；`EnergyRingHook` 改為僅在啟用時延遲掛載、關閉時乾淨卸載。
- ⚙️ **核心生命週期、儲存與電池資訊可靠度**：
  - 修復 `ProcessRuntime` 綁定與回呼競態（鎖內就緒與排空）、排除第三方 App 觸發 DE 對帳重試並清理已完成 `retryFutures`。
  - `SettingsRepository` 改為單一權威 DE 儲存搭配一次性 CE→DE 遷移與非同步寫入（避免 Direct Boot 預設種子覆蓋既有 CE 設定），並於 `ModuleSettings` 加入單調版本號防舊廣播覆蓋。
  - 將 `BatteryData` 拆分至 `SettingsViewModel` 獨立 `StateFlow`，消除 2 秒 Root 電池輪詢觸發全畫面 Compose 重組。
  - 強化 `BatteryUtils`：丟棄 stderr、驗證 exit code 與輸出分隔符、於 `try/finally` + `runInterruptible` 正確關閉／銷毀子行程，並改用 `Float.NaN` 區分缺失溫度以正確顯示 `<= 0°C`。
- 📦 **APK 瘦身、R8 最佳化、測試與 CI 清理**：
  - 將 `proguard-rules.pro` 寬鬆整包 `-keep` 規則收斂為最小 `XposedEntry` keep 規則（保留 `onModuleLoaded`、`onSystemServerStarting`、`onPackageReady`）。
  - 移除 `material-icons-extended` 與 `com.google.android.material:material`，改用精簡內建 `AppIcons`、`material-icons-core` 與 `Theme.AppCompat.DayNight.NoActionBar`（Release APK 縮減約 26% / 937 KiB）。
  - 刪除死碼與冗餘資源／依賴／文件（`ViewHierarchyUtils`、未使用的 `Logger` 多載與非 lambda `inline`、退役的 `EXTRA_BATTERY_*` / `IS_FIRST_UNLOCK_DONE` 鍵值、`SettingsEvent.RefreshBatteryInfo`、未使用的 XML 主題／圖檔／色彩、`espresso-core`、`Comments.md` 與 `Logger.md`）。
  - 簡化 `.github/workflows/build.yml` 為快取 `~/.m2/repository/org/robolectric` 搭配 `-Drobolectric.dependency.repo.url`，移除寫死的 SDK 34 SHA-512 預抓腳本。
  - 擴充單元測試至 `37` suites、`180` 項全數通過（新增 `IpcContractTest`、`StatusBarTintManagerTest`、`TabletModeDpiControllerTest`）。

### v1.4.7
- 📌 **禁止誤滑常駐通知（Pin Ongoing Notifications）**：
  - 新增 `OngoingNotificationPinHook`，透過全新受保護回傳值轉換 DSL（`hookAfterTransformGuarded`，確保 `chain.proceed()` 位於模組例外邊界之外）掛鉤 SystemUI 的 `StatusBarNotification#isNonDismissable()`。
  - 在開啟時將進行中的常駐通知標記為不可滑動清除，完整保留系統原生非可清除旗標（預設關閉、納入 `FeatureHealthGuard` 熔斷隔離與單次 `AtomicBoolean` 防護）。
- ⚡ **鎖屏即時充電詳情（Lockscreen Charging Details）**：
  - 新增 `LockscreenChargingHook`，免 Root、零背景輪詢，直接於鎖屏底部原生充電提示文字下方換行顯示即時功率、電壓、電流（單位 `A`）與電池溫度（`W • V • A • °C`）。
  - 優先掛鉤 `KeyguardIndicationControllerGoogle#computePowerIndication()`（備援支援 AOSP `KeyguardIndicationController` 與 `KeyguardIndicationRotateTextViewController#updateIndication`），安全處理 Pixel 電流正負極與 `Int.MIN_VALUE` 溢位、防止重複換行附加，啟用時自動放寬 `TextView.maxLines` 並於關閉時還原原始上限與即時觸發文字刷新。
- 🌐 **多國語系、單元測試與介面預覽更新**：
  - 於 **介面與快捷設定** 卡片新增兩項開關並補齊全部 19 語系 `strings.xml` 翻譯（預設皆關閉），擴充 `HookExtensionsTest`、`OngoingNotificationPinHookTest`、`LockscreenChargingHookTest`、`SettingsViewModelTest` 與 `XposedEntryTest` 單元測試，並重新產出 `v1.4.7` Debug 版 App 介面預覽截圖（`art/screenshot*.png`）。
- 🙏 **致謝與參考**：
  - 禁止誤滑常駐通知（`OngoingNoDismiss`）與鎖屏即時充電詳情（`ChargingDetails`）Hook 構想與實作參考自 [PixelInjector](https://github.com/hxreborn/PixelInjector)。

### v1.4.6
- ☀️ **首次下拉顯示亮度條（QQS Brightness Slider）**：
  - 在第一次下拉通知欄時，於兩列快捷磁貼上方直接顯示 Android 17 原生 `BrightnessSliderContainer` 亮度調整條，完整覆蓋 `QSFragmentCompose`（`QuickQuickSettingsLayout` + `QuickSettingsLayout`）與 `SceneContainer`（`ShadeSceneKt#MediaAndQqsLayout*` + `ToSingleShadeTransitionKt#toSingleShadeTransition`）雙軌 Compose 管線。
  - 與展開後的四列 QS 共用同一元素鍵值（`ElementKey`）實現滑順過渡，支援 `DrawPunchHoleElement` 遮罩、`qs_brightness_margin_top` 間距與 `shade_panel_fallback` 色彩，並於橫向／Split Shade／Tablet 模式下自動退讓（不出現重複亮度條）。
  - 接入 `ComposeRecompositionBridge` 實現即時切換（自動清除 slot 弱參考快取），並嚴格遵循不可變參數 `hookModifyArgsGuarded` 與單次 `AtomicBoolean` 註冊防護。
- 🔆 **亮度條右側「自動亮度」快捷鈕（Auto-Brightness Toggle）**：
  - 新增原生 Material 3 變形動畫按鈕 `AutoBrightnessToggleView`（方圓↔膠囊 `200ms` 過渡、動態對齊 SystemUI `materialColor*` 主題色，並採程式繪製 24x24 太陽＋`A`/`M` 向量圖示，零模組 APK 資源依賴），固定於一次下拉與展開 QS 亮度條右側。
  - 點擊即時切換 `Settings.System.SCREEN_BRIGHTNESS_MODE`（含震動回饋與 `ContentObserver` 同步），長按開啟顯示設定並收合通知欄。
  - 自動隱藏於拖曳鏡像預覽（`DrawInContainer*` / `DrawInOverlay*` / `ContainerElement`），於 Compose 強制重組影格（`changed and 1`）跳過額外節點發射以維持 slot table 穩定，關閉開關時乾淨還原 `Modifier` 內距，並在 ROM 已內建 `drawAutoBrightnessButton` 時自動退讓。
- 🛡️ **熔斷隔離、多國語系與單元測試**：
  - 將 `QsBrightnessHook` 拆分為三組獨立 `FeatureHealthGuard` 熔斷句柄（`QsBrightness-Fragment`、`QsBrightness-Scene`、`QsBrightness-AutoButton`）。
  - 補齊全部 19 語系 `strings.xml` 翻譯（兩項開關預設皆關閉），並新增 `QsBrightnessHookTest` 涵蓋即時重組、單次防護、QQS 置頂順序、防重複包裝、內距還原、重組位元偵測、三路熔斷隔離與 `AutoBrightnessToggleView` 生命週期測試。
- 🙏 **致謝與參考**：
  - Compose QQS 亮度條 slot 重排與 `SceneContainer` `BrightnessSliderContainer` 重放思路參考自 [Iconify](https://github.com/Mahmud0808/Iconify)（DrDisagree）與 [PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next)。
  - 自動亮度切換按鈕設計、太陽＋`A`/`M` 向量圖形與鏡像隱藏／Compose restart-bit 處理思路參考自 [LineageOS](https://github.com/LineageOS)、[PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next) 與 [PixelInjector](https://github.com/hxreborn/PixelInjector)。

### v1.4.5
- 🛡️ **「隱藏 VPN 圖示」架構清理與高頻切換穩定性強化**：
  - 移除 `HideVpnIconHook` 過時的 CP2A `Settings.Secure`（`icon_blacklist`）主執行緒讀寫邏輯，全面聚焦 Android 17 `CP3A`/`CP4A` 原生 Compose 狀態列管線並減少無謂的系統設定寫入與 Binder 抖動。
  - 新增 50ms 主執行緒切換合併防抖（`updateVpnIconVisibility` → `performVpnVisibilityRefresh`），連續快速切換開關只會觸發單次 `ComposeRecompositionBridge.trigger()` 與 View 刷新，徹底根治頻繁連點導致系統介面卡死的問題。
  - 為 `syncVpnViaController` 加入 `ThreadLocal` 重入防護，避免模組自身同步呼叫 `setIconVisibility("vpn", false)` 時反覆覆蓋 `lastSystemVpnVisibility`，確保關閉開關後能準確還原既有顯示狀態。
  - 將 `HideVpnIconHook` 的 `FeatureHealthGuard` 拆分為四組獨立熔斷句柄（`HideVpnIcon-ComposeList`、`HideVpnIcon-VpnViewModel`、`HideVpnIcon-Controller`、`HideVpnIcon-LegacyView`），避免傳統 View／Controller 異常連帶關閉 Compose 隱藏層。
  - 擴展 `SystemStatusIconsViewModelImpl` 建構子、`SnapshotStateKt__DerivedStateKt#derivedStateOf` 與 `SystemStatusIconsKt` 的 `safeDeoptimize` 涵蓋範圍，將 `$$ExternalSyntheticLambda` 探測上限提高至 `0..63`，並為 `wrapDerivedCalculation` 代理補齊 `hashCode`/`toString` 原生回應；同步於 `HideVpnIconHookTest` 新增快速切換合併、重入狀態保護與分層熔斷隔離單元測試。

### v1.4.4
- 🔧 **修復 libxposed API 102 不可變參數導致 LSPosed 功能熔斷（`hookModifyArgsGuarded`）**：
  - 於 `HookExtensions` 新增 `hookModifyArgsGuarded`，將 `HideVpnIconHook`（`DerivedSnapshotState`、`StatusBarIconControllerImpl#setIconVisibility` 及各綁定 VPN 圖示 View）與 `StockBatterySuppressor`（`setVisibleState`、`setVisibility`）原本原地寫入 `chain.args[i] = ...` 的邏輯全面改用複製陣列並透過 `chain.proceed(modifiedArgs)` 傳遞。
  - 徹底消除 LSPosed 下 `Collections.unmodifiableList` 拋出 `UnsupportedOperationException` 觸發 `FeatureHealthGuard`（`[CircuitOpen]`）進而在 `v1.4.3` 停用系統列 Hook 的問題。
- 👆 **單次掛鉤防護與雙擊熄屏防誤觸修復**：
  - 於 `XposedEntry`（`systemServerHooked` 與 `hookedPackages`）及所有 `FeatureHook` 加入冪等單次安裝保護，避免 Vector `LoadedApkCreateCLHooker` 因 Split-APK / `ClassLoader` 重複觸發 `onPackageReady`（`isFirstPackage = true`）而疊加多層相同 Hook。
  - 於 `DoubleTapToSleepHook` 加入 `MotionEvent.downTime` 同手勢去重與 `40ms..400ms` 有效雙擊間隔門檻，徹底修復 Pixel Launcher（`CP4A`／Vector）桌面單擊即誤觸熄屏的異常。
- 🔄 **SystemUI 系統廣播與 LSPosed 冷啟動設定同步強化**：
  - 將 `SystemUiEventHub` 與 `SettingsActivity` 動態系統廣播接收器自 `Context.RECEIVER_NOT_EXPORTED` 改回 Android 14+ 接收系統廣播所需的 `Context.RECEIVER_EXPORTED`。
  - 新增 `SystemUiEventHub` 的 `BatteryManager` 電量與充電狀態後備探測（解決 Direct Boot 早期尚未發送 sticky 電池廣播的盲點）、`NetworkTrafficHook` 鎖屏狀態自癒檢查，以及 `BatteryPercentViewInjector` 沿父類別階層搜尋 `mView`。
  - 全面強化冷開機與跨框架同步：`AndroidManifest.xml` 補齊 SystemUI 與 Launcher `<queries>` 套件可見性、`RemotePrefProvider#handlePut` 寫入自動遞增 `_prefs_revision`、`ModuleSettings` 採用 `deRev >= currentRevision` 權威對帳、`ProcessRuntime` 新增延遲排程（`1.5s`、`5s`、`12s`）、`Application#onCreate` 與 `ACTION_USER_PRESENT` 解鎖後自動重試對帳、`SettingsRepository` 於 `XposedService` 綁定時立即補發全量廣播並改以背景常駐執行緒 `syncAllAsync()` 完成離開頁同步，且將 `Settings`、`Ipc` 與 `SystemUiEventHub` 錯誤納入無條件 `Logger.e` 輸出。
  - 於 `README.md` / `README_ZHT.md` 補充 LSPosed 與 Vector 設定同步差異說明，新增 `XposedEntryTest` 並擴充 9 組單元測試覆蓋所有回歸情境。

### v1.4.3
- 🛡️ **執行期 Hook 熔斷保護機制（`FeatureHealthGuard`）**：
  - 新增無鎖且熱路徑零配置的每功能獨立熔斷器（`FeatureCircuitHandle` 與 `FeatureHealthGuard`，預設連續失敗 5 次自動熔斷），於 `PXTK_Hook` 僅發送單次 `[CircuitOpen]` 紀錄。
  - 新增受保護 Hook DSL（`HookProceed`、`hookBeforeGuarded`、`hookAfterGuarded`、`hookInterceptGuarded`）並全面接入所有功能 Hook 及 `XposedEntry` 派發流程，確保僅有模組自身異常會累計失敗並於熔斷後自動退回原始實作，同時讓系統 `chain.proceed()` 原生例外直接傳遞不受攔截。
- 📸 **Android 14+ 截圖偵測與 Android 15+ 螢幕錄影偵測隱藏**：
  - 擴展 `ScreenshotHook`（`Screenshot-Server` 與 `Screenshot-App`），在既有 `FLAG_SECURE` 解除之上新增隱藏截圖偵測分發（`ScreenCaptureCallbackHandler$ScreenCaptureObserver#onScreenCaptured` 與 `WMS`/`ATMS#notifyScreenshotListeners`）以及遮罩螢幕錄影狀態通知（`WindowManagerImpl#addScreenRecordingCallback` post-`proceed()` 遮罩、`ScreenRecordingCallbacks#notifyCallbacks`、`ScreenRecordingCallbackController#register` 與 `#dispatchCallbacks` 及 `WMS#registerScreenRecordingCallback` 備援）。
  - 在 `system_server` 與 App 端皆保留原註冊執行（`chain.proceed()` 後僅覆寫回傳的可見狀態值），確保取消註冊不發生例外且使用者在執行期關閉「解除截圖限制」開關後能立即恢復原生錄影通知，無須重開 App。
- 🔧 **建置清理與測試擴充**：
  - 關閉 `debug` 建置的程式碼混淆與資源縮減以消除 AGP `DEBUGGABLE_AND_MINIFIED_ENABLED` 警告（`release` 維持 R8 最佳化），並移除過時的 `res/raw/keep.xml`。
  - 新增 `FeatureHealthGuardTest` 並擴充 `ScreenshotHookTest`，涵蓋熔斷臨界值、原例外透傳與截圖／錄影遮罩邏輯驗證。
- 🔋 **狀態列電量百分比字體視覺調整**：
  - 於 `BatteryPercentViewInjector` 使用 `RelativeSizeSpan` 將末尾 `%` 符號微調縮小一級（相對比例 `0.8f`），數字部分維持與狀態列時鐘相同大小。

### v1.4.2
- ⚡ **SystemUI 廣播整合、零配置繪圖與 LTPO 節能更新**：
  - **統一廣播匯流排（`SystemUiEventHub`）**：整合螢幕亮滅、`USER_PRESENT` 解鎖、電量／充電狀態與省電模式廣播，將 `EnergyRingHook`、`BatteryStateController`、`DoubleTapToSleepHook` 與 `NetworkTrafficHook` 合併為單一去重接收器。
  - **電量與前鏡頭光環效能最佳化**：僅在「狀態欄電量百分比」啟用時啟動 `BatteryStateController` 充電彩虹脈衝；將 `BatteryStateController` 與 `EnergyRingView` 的 `ValueAnimator` 全面改寫為單一 33ms LTPO `Handler` 節拍器（API 35+ 主動提示 `30f` `requestedFrameRate`）；`BatteryColorManager` 改用 `ThreadLocal<FloatArray>` 消除每幀配置；`EnergyRingView` 移除軟體渲染層並於 `onApplyWindowInsets` 快取挖孔幾何、移除不必要 `requestLayout()`，且在橫向模式自動隱藏與暫停繪製。
  - **網速監控與狀態列最佳化**：`NetworkTrafficHook` 新增 `ConnectivityManager.NetworkCallback` 離線暫停、鎖屏休眠並於 `USER_PRESENT` 秒恢復、`TrafficStats.UNSUPPORTED` 負值歸零防護、`TypedValue.applyDimension` 字級縮放、等寬數字（`tnum`）寬度快取以消除每秒 `requestLayout()`，並補齊 `GB/s` 單位顯示。`StatusBarTintManager` 改用 `CopyOnWriteArrayList` 並過濾抽象 `applyDark` 方法及色碼去重；`BatteryPercentViewInjector` 改用 `hookAfter` 並快取資源 ID；`ClearAllButtonHook` 改為多實例 `WeakReference` 按鈕清單追蹤與 Launcher 資源快取。
  - **零配置延遲日誌（Lazy Logging）**：於 `Logger` 新增 `isLoggable` 與 inline lambda 多載，關閉日誌時零字串建構開銷。
- 🛡️ **安全性、精準度與系統穩定性強化**：
  - **PackageManager 與 DPI 穩定性**：`PackageManagerHook` 於高頻簽章檢查（`checkSignatures`、`compareSignatures`、`SigningDetails`）最前緣即先短路返回，避免未啟用時無謂查詢 Clock/Map/ThreadLocal；導入 `SystemClock.elapsedRealtime()` 單調時鐘追蹤 3 分鐘逾時免疫時間跳變；合併重複 `createSession` Hook 並快取 `installFlags` 欄位，補充 `destroySession` 與 `PackageInstallerSession` 完成清理。`DensityUtils` 升級為 `WindowManager.maximumWindowMetrics` 並與 `TabletModeDpiController` 共用。
  - **IPC 與動態廣播安全收斂**：`RemotePrefProvider` 外部寫入白名單嚴格收斂至 `expected_pass_len`（限 `4..16` Int）與 `is_first_unlock_done`（Boolean），移除過時 Dialer 信任套件；`SettingsActivity` 動態廣播接收器全面標記 `Context.RECEIVER_NOT_EXPORTED`。
  - **EasyUnlock、截圖與雙擊熄屏強化**：修正 `LockPatternUtils#userHas6DigitPin` 解鎖／重開機狀態保護，驗證憑證 `isPin()` 排除圖形／英數密碼並移除 `KeyguardPasswordViewController`，合併 `onPasswordChecked` Hook 與嘗試後清空暫存長度，且將偏好寫入移轉至背景執行緒。移除無效 `ScreenshotSystemUiFeature` 並於啟用時直接短路 `WindowState#isSecureLocked()`。`DoubleTapToSleepHook` 改用 `.filter` 掛鉤所有 Bouncer 多載並即時查詢狀態、滑動超過 `touchSlop`/多指觸控/`ACTION_CANCEL` 時取消誤判，並快取 `PowerManager#goToSleep` 反射方法。
- 🔋 **Root Sysfs 電池輪詢與設定 App 生命週期節能**：
  - **零 Subprocess Fork 電池節點讀取**：重寫 `BatteryUtils`，改以 shell 內建 `IFS= read -r` 迴圈搭配 3 秒逾時 `ProcessBuilder` 合併錯誤流讀取 17 個硬件節點（取代每秒多達 17 次 `cat` fork），並預先編譯涵蓋至 2039 年的序號日期正則。
  - **SettingsViewModel 生命週期優化**：加入 `isForeground` 保護避免背景誤觸發 `OnScreenOn` 輪詢、循序執行電池查詢協程、僅在降級或簽章開關開啟時才運行倒數計時器、`syncAll()` 移至 `Dispatchers.IO` 背景執行，並過濾未變更的滑桿更新。

### v1.4.1
- 🐞 **修復重開機一解鎖即閃退錯誤（Direct Boot Crash）**：修正裝置處於未解鎖狀態（Direct Boot）啟動 `PixelTweaksApp` 或 `BootReceiver` 時，因 `SettingsRepository` 誤存取尚未解密的 CE 儲存空間導致的「Pixel Tweaks keeps stopping」崩潰。全面以 `UserManager.isUserUnlocked` 防護 CE 讀寫、鎖屏期間 100% 僅讀寫 DE 與 `RemotePreferences`，並於解鎖後自動補齊 DE ↔ CE 同步與加入啟動/接收器防禦保護。
- 🛡️ **重寫「隱藏 VPN 圖示」功能（開關即時生效 ＋ 徹底杜絕誤殺 AdGuard）**：
  - **切換即刻生效（免重開網路或重開機）**：接入與電量百分比相同的 `ComposeRecompositionBridge`（於 Android 17 CP3A/CP4A 的 `SystemStatusIconsViewModelImpl` 多層 `iconViewModels` / `$$ExternalSyntheticLambda` / `DerivedSnapshotState` 與 `VpnIconViewModel` 中訂閱並主動觸發重組），並淘汰破壞性的 `removeAllIconsForSlot`，改為可逆的顯隱控制，開關切換瞬間立即顯示或隱藏。
  - **徹底解決 Google VPN 自動連線與 AdGuard 衝突時圖示一起消失問題**：完整移除 `NotificationIconContainer`、`PhoneStatusBarView` / `KeyguardStatusBarView` 全樹掃描與任何 `contentDescription` / `StatusBarNotification` 模糊字串比對，將目標嚴格限定為非通知圖示（`getNotification() == null`）且系統 Slot 精確符合系統 VPN 的元件，從根本消除誤隱藏第三方 VPN 通知圖示的可能。
- 🚀 **GitHub Actions 自動發布 Release**：升級 `.github/workflows/build.yml`（新增 `contents: write` 權限與動態版號解析），於手動執行建置後自動建立或更新 `v<版號>` Release，同時上傳兩版同簽章 APK 並自動擷取 `ChangeLogs.md` 英文更新日誌與 SHA-256 校驗資訊。

### v1.4.0
- 🏗️ **三層式架構全面重整（`core/` + `features/` + `app/`）**：將舊版 `v1.3.4` 備份至 `legacy-v1.3` 分支，並於 `main` 建立清楚分離的核心基礎層、領域功能層（`FeatureHook`）與配套 App 層，便於後續功能擴充與維護。
- 🔄 **徹底修復 Hook 生命週期與跨框架設定讀寫失聯問題**：
  - 改用 libxposed API 102 `onPackageReady`（確保取得 `AppComponentFactory` 後的最終 `ClassLoader` 並檢查 `param.isFirstPackage`），嚴格以 `isSystemServer` 區分 `system_server`。
  - 以四重冪等 Context 生命週期錨點（[`ProcessRuntime`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/ProcessRuntime.kt)：`Instrumentation.callApplicationOnCreate` + `ActivityThread.handleBindApplication` 反優化、`Application.attach`、`Application.onCreate` 子類別反優化與 UI View 自癒補捉）取代原本容易被 ART 內聯跳過的單一空函式掛鉤。
  - 引入全域單例 `PixelTweaksApp`、`XposedServiceHolder` 與單例 `SettingsRepository`，解決反覆進出設定頁導致 `XposedService` 失聯的問題。
  - 建立三軌同步的 [`ModuleSettings`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/ModuleSettings.kt)：整合 `RemotePreferences` 即時監聽（`OnSharedPreferenceChangeListener`）、顯式套件廣播與具 `_prefs_revision` 版本對帳的 Direct-Boot DE 回補機制，徹底消除空快取預設值鎖死與切換 LSPosed/Vector 後設定不套用問題。
- 🧹 **精簡聚焦 Android 17 CP3A / CP4A**：保留既有穩定功能機制，完整移除過時 CP2A / pre-CP3A 相容碼，包含 `SystemVersion`、舊版行動數據直接切換（`Dialog#show` 全域攔截與 19 國介面開關）、`UnifiedBatteryViewBinder`、舊版 `StatusIconContainer` 電池抑制及 `HideVpnIconHook` CP2A 分支與監聽器洩漏。
- 🎨 **設定 UI 重新分組**：重整為 **狀態列（含電量百分比、前鏡頭光環、網速、隱藏 VPN）**、**介面與快捷設定（清除全部、強制關 Wi-Fi、Tablet 模式）**、**手勢與互動**、**系統與安全**、**電池資訊**（獨立隔離 2 秒 Root 輪詢重組）、**除錯日誌** 與 **其他**，同步更新 19 國語言資源。
- 🔐 **統一簽名與手動 GitHub Actions 編譯**：加入專案共用 `debug.keystore` 讓手動 CI（`.github/workflows/build.yml`）產出的 Debug 與 Release APK 保持完全一致的簽章指紋；本地則自動偵測受 `.gitignore` 保護的個人金鑰（`app/keystore/release.jks` + `local.properties`）優先覆蓋簽名。

### v1.3.4
- 🔋 **修復下拉 Quick Settings 狀態列電池消失問題（支援 CP3A 與 CP2A）**：解決啟用「狀態欄右側電量百分比」後下拉 Quick Tiles 時右上角電池資訊消失的問題。透過掛載 `BatteryWithEstimateKt` 與 `ShadeHeaderKt.BatteryInfo` 建立 Shade Header 作用域與 `BatteryViewModel` 實例追蹤（並同步於 CP2A `UnifiedBatteryViewBinder` 路徑加入 Shade Header 祖先視圖排除），確保下拉通知欄時完整保留原廠電池圖示與剩餘時間預估，且不受後續 Compose 單獨重組影響，同時維持桌面與鎖定畫面之純文字電量百分比顯示。
- 🧪 **單元測試**：於 `BatteryPercentHookTest` 補齊 QS Shade Header 放行邏輯與 Kotlin 名稱混淆比對測試（共 94 項測試全數通過）。

### v1.3.3
- 🔋 **Android 17 CP3A 斷網電池圖示修復與零閃爍切換**：導入抗 R8 混淆的 `ComposeRecompositionBridge`（結合 `MutableState` 讀取與 `RecomposeScope` 雙重觸發 Compose 重組），搭配同幀原子切換機制，徹底解決 CP3A 斷網重開機時原廠電池圖示殘留並消除開關切換閃爍。
- 🎨 **狀態列雙擊熄屏（Android 17 修復）**：於 `DoubleTapToSleepHook` 新增 `PhoneStatusBarView#onTouchEvent` 攔截路徑，修復 Android 17（`CP3A.261005.005`）狀態列雙擊熄屏失效問題，改用系統 `ViewConfiguration.scaledDoubleTapSlop` 動態計算雙擊公差，並將舊版 `KeyguardAbsKeyInputViewController` 調整為靜默探測。
- 🛡️ **Android 17 CP3A 相容性修正與 Logcat 零錯誤清理**：修正 `HideVpnIconHook` 建構子執行順序與安全反射查找（`removeAllIconsForSlot` / `mIgnoredSlots`），並將 `PackageManagerHook` 中跨版本預期不存在的 `PermissionManagerServiceImpl` 改以 `[Probe]` Debug 探測，消除開機日誌錯誤。
- 🏗️ **核心架構模組化重構與規範稽核**：將 `BatteryPercentHook` 拆分為 `BatteryStateController`、`StockBatterySuppressor`、`BatteryPercentViewInjector` 與共用 `ComposeRecompositionBridge`；將 `SettingsScreen` 拆分為 `SettingsCommonComponents`、`BatterySettingsSection` 與 `OthersSection`；抽離 `EnergyRingView`、`TabletModeDpiController` 及共用反射工具（`HookUtils.findField` / `findMethod`）；同步稽核全專案 `.kt` 檔案以符合 `Logger.md` / `Comments.md` 規範，單元測試擴充至 92+ 項。

### v1.3.2
- 📦 **作用域簽章繞過與應用降級修復**：透過 ThreadLocal 深度追蹤機制（`withInstallVerification`）將簽章繞過嚴格限制於安裝驗證階段，杜絕系統全域洩漏；並攔截 `PackageManagerServiceUtils#compareSignatures` 與隱藏的 `SigningDetails` 能力判定方法（如 `checkCapability`、`signaturesMatchExactly` 等），支援 Debug 與 Release 簽章間無縫覆蓋切換與降級安裝。
- 📱 **平板模式與系統服務生命週期修復**：修正現代 Android 版本上的 `AMS.systemReady` 反射簽章查找問題，並引入狀態感知解析（`decideDensityAction`），確保平板模式精確作用於 `DEFAULT_DISPLAY` 且不會在廣播同步時意外重置自訂顯示大小。
- 🔒 **EasyUnlock 與安全性強化**：全面優化憑證判定邏輯防止錯誤 PIN 碼誤學，消除回呼記憶體洩漏，於 Manifest 關閉 `allowBackup`，並確保開機時自動重置降級與簽章等高風險開關。
- 🛡️ **IPC 廣播安全升級與遠端偏好設定整合**：將敏感廣播改為明確 `setPackage` 目標傳遞，杜絕參數外洩；完整導入 `io.github.libxposed:service` 依賴，確保開機早期即能穩定同步模組偏好設定。

### v1.3.1
- 🔒 **EasyUnlock Android 17 CP3A 適配**：修復 Android 17（`CP3A` 韌體）上因 Bouncer 重構導致的自動確認失效，加入輸入框清空前快照與 `LockPatternUtils` 底層憑證攔截。
- 🛡️ **RemotePrefProvider IPC 授權修復**：新增動態 `getPackagesForUid` 呼叫者驗證，解決 SystemUI 與 Launcher 在 Direct Boot 階段 IPC 讀寫遭拒問題，恢復狀態欄所有功能。
- 🐞 **LSPosed 載入遞迴防護**：優化 `getSafeContext` 避開 `LoadedApk` 建立，防止 `onPackageLoaded` 空值指標例外。

### v1.3.0
- 🔋 **電量光圈視覺特效**：新增解鎖 3 秒霓虹外發光與厚度脈動，以及低電量 (<10%) 每分鐘一次的 1.5 秒紅色呼吸警示。
- 📝 **程式碼與 Log 正規化**：統一全專案 32 個檔案 Logcat 標籤 (`PXTK_`)，並建立 `Logger.md` / `Comments.md` 規範。
- 🧪 **測試套件擴充**：補齊 Logger、光圈與規範文件單元測試，達成 76 項測試 100% 通過。

### v1.2.9
- 🔋 **狀態欄電量百分比更新**：修改電池百分比功能以配合新版 Android 17（`CP3A` 韌體）；Pixel 11 系列若有不同版號可能不適用。
- 🛡️ **隱藏 VPN 圖示功能**：新增隱藏狀態列 VPN 鑰匙圖示功能（支援 18 國語言）。
- 🌐 **全語系翻譯補全**：補齊義大利語與匈牙利語語言包，達成 18 種非英文語系 100% 字串完全覆蓋。

### v1.2.8
- ℹ️ **系統版本號**：於「其他」區塊顯示系統版本號（支援 17 國語言）。
- ⚙️ **行動網路切換**：僅在指定 Android 17 版本（`CP2A.260605/260705/260805`）顯示與啟用該開關（從 `CP3A.260905` 起已不需要此功能）。

### v1.2.7
- ⚡ **行動數據對話框修復**：修復阻擋行動數據開啟對話框功能，達成 0 毫秒視覺閃爍與全語系相容。

### v1.2.6
- 🛡️ **前鏡頭光環觸控穿透**：修復前鏡頭電量光環阻擋第三方 App 觸控點擊問題。
- 🔒 **開機安全開關自動重置**：修正 `BootReceiver` 機制，確保裝置重新開機時自動重置安全開關。

### v1.2.5
- 🛡️ **IPC 通訊與安全性強化**：強化跨進程通訊安全與身份驗證機制，提高系統存取穩定度。
- 🔒 **安裝 Session 與逾時機制優化**：改進簽章繞過 Session 追蹤流程，並優化安全性原則倒數計時。
- 🚀 **統一進程 IPC Dispatcher**：統一 SystemUI、SystemServer 與 Launcher 的進程廣播接收器註冊機制。
- 🔋 **電量光環與系統介面修復**：恢復 SystemUI 廣播同步，優化鏡頭挖孔顯示，並加入螢幕關閉時的動畫省電機制。
- ⚡ **微調滑桿即時響應**：修正跨進程數值解析，確保所有微調滑桿（網速、光環大小與粗細）修改後即時生效。
- 🧪 **單元測試套件全面擴充**：補齊所有新功能、工具類別、Repository 與 ViewModel 單元測試，測試數量由 32 項大幅擴充至 58 項。

### v1.2.4
- 💫 **前鏡頭電量光環動態旋轉**：新增「光環隨時間動態旋轉」開關，使電量光環起點角度圍繞前置鏡頭進行平滑旋轉。
- ⚡ **LTPO 螢幕 30 FPS 節流與實時對齊**：採用 `System.currentTimeMillis() % 60000L` 實時對齊算式，亮屏瞬間即刻精準指向當前秒數；並限制最高 30 FPS 繪製頻率，允許 Pixel LTPO 螢幕自動降頻至 30Hz，兼具流暢體驗與低功耗。
- 🎨 **智慧省電模式與色彩動態連動**：動態監聽系統「省電模式 (`PowerManager.ACTION_POWER_SAVE_MODE_CHANGED`)」，當開啟省電模式時光環與狀態欄電量百分比文字同步切換為橘黃色 (`#FF9500`)；充電時文字顏色與光環 100% 同頻進行 3 秒 HSV 動態彩虹漸層閃爍。

### v1.2.3
- 🛡️ **跨進程通訊與儲存安全強化 (RemotePrefProvider & IpcManager)**：全面升級跨進程通訊與儲存橋接機制，採用執行緒安全的多使用者 App ID 比對與嚴格存取控制，並修復非簽章系統元件之廣播相容性，確保系統設定即時同步與硬體數據讀取穩定流暢。
- 🔒 **系統安全性原則精準限縮 (PackageManagerHook & ScreenshotHook)**：強化政策繞過機制的防篡改防護，採用單調運行計時器 (`SystemClock.elapsedRealtime`) 防止時間修改，並將進階授權繞過範圍精準限縮至進行中的安裝操作，全面兼顧隱私與系統安全。
- 🔋 **狀態欄電池圖示與百分比完美呈現**：精準靶向 Android 17 ModernStatusBarView 與系統圖標容器，完美支援狀態欄原廠電池隱藏與時鐘樣式等比同步的純文字電量百分比顯示。

### v1.2.2
- 🔋 **前鏡頭環形電量光環**：新增圍繞前置鏡頭挖孔 (`DisplayCutout`) 的動態電量光環，支援三段式電量色彩變化 (<=20% 黃色, <=10% 紅色, >20% 青綠色)、充電 360 度 HSV 漸層脈衝動畫與預設 2.0dp 粗細。支援螢幕熄滅 (`ACTION_SCREEN_OFF`) 時自動暫停動畫與繪製更新，達成背景零耗電。
- ⚙️ **電量光環微調選單與限定選項**：新增「僅在充電時顯示」開關，以及光環大小微調 (`-2.0dp` ~ `+2.0dp`) 與光環線條粗細 (`1.0dp` ~ `3.0dp`) 滑桿，採用與流量指示器一致的 5 段式精準吸附刻度。
- 🐞 **Debug 主日誌系統 Leak 修復**：修正原生 `Log.i` 及跨進程同步日誌未經過 Master Log 開關攔截的問題，確保 Debug 總開關關閉時全系統 Logcat 100% 保持靜默。

### v1.2.1
- 🌐 **全球 18 種多國語言切換**：採用 Android 13+ 原生 Per-App Language 機制，支援全球 18 種 Pixel 販售市場語系、可滾動單選對話框與合併「其他」選單卡片。
- 🔋 **螢幕熄滅 (Screen OFF) 自動暫停電池刷新**：新增動態 `ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON` 廣播監聽，當螢幕鎖屏熄滅時自動關閉 2 秒 Root 刷新定時器，達成零背景耗電。
- 🎨 **UI 視覺樣式與顏色對齊**：將外框卡片替換為 Material 3 填滿容器卡片 (`surfaceContainerHigh`)，確保在亮色、深色與動態桌布主題下 100% 顏色對齊。

### v1.2.0
- 🏗️ **完整 MVVM 與單向資料流 (UDF) 架構重構**：重大架構重構，將 UI 介面層 (`SettingsActivity`, `SettingsScreen`) 與商業邏輯/資料層 (`SettingsViewModel`, `SettingsRepository`) 完全解耦。Activity 程式碼由 400 多行巨幅精簡為 40 行的極簡 View。
- ⚡ **Kotlin 協程定時器與 StateFlow**：以生命週期安全的 Kotlin Coroutines (`viewModelScope.launch`) 徹底淘汰舊有 `Handler`/`Thread` 定時器，並將所有狀態收斂為單一不可變的 `StateFlow<SettingsUiState>`。
- 📁 **Clean Architecture 套件目錄重構**：將專案清晰劃分為 `presentation/`、`data/repository/` 與 `ui/` 三層套件結構。

### v1.1.0
- 🔋 **進階電池資訊與即時監控**：新增按需開啟的電池資訊卡片（需 Root 權限），提供 18 項進階硬體與即時數據（即時功率 W、電壓 V、電流 mA、剩餘 mAh、充電次數、計算預估容量健康度、晶片容量/阻抗健康度評分、溫度 °C、內阻 mΩ、生產序號、製造日期與年齡、當前最高充電限制），支援前台 2 秒自動定時刷新與整齊的兩行式排版。
- 📱 **Tablet 模式與動態 DPI 計算**：新增 Tablet 模式切換開關，根據裝置螢幕物理解析度動態計算目標 DPI ($sw \ge 600dp$)，並透過純 LSPosed 系統層 `system_server` 實現免 Root 切換。
- ⚡ **效能優化與 IPC 同步機制補齊**：使用 `remember(context)` 優化 Compose 介面重繪效能、快取 `PackageManagerHook` 中的 Java 反射方法，並補齊 `ENABLE_TABLET_MODE` 於開機自癒與背景同步流程。

### v1.0.9
- 📱 **Tablet 模式與動態 DPI 計算**：新增 Tablet 模式切換開關，根據裝置螢幕物理解析度動態計算目標 DPI ($sw \ge 600dp$)，並透過純 LSPosed 系統層 `system_server` 實現免 Root 切換。
- 📱 **Tablet 模式相容性修復**：修正 `ClearAllButtonHook` 的 Fallback 備援觸發邏輯（加入 `smallestScreenWidthDp >= 600` 判斷），確保在平板模式或調低 DPI 時能準確呼叫右側中間的「清除全部」膠囊按鈕版型。

### v1.0.8
- 🎨 **Compose UI 佈局與間距微調**：優化說明文字自動換行與 16dp 安全間距、開關內建勾勾與叉叉圖示色彩、頂部 TopAppBar 高度與選單標題。
- 🧪 **ProGuard/R8 瘦身規則與測試優化**：優化 `proguard-rules.pro` 程式碼裁切規則與 R8 混淆，並擴充補全單元測試。

### v1.0.7
- 🎨 **Jetpack Compose + Material 3 全面重構**：將設定介面由傳統 XML 重構為現代化 Jetpack Compose，完美支援 Material You 與動態配色主題。
- 📂 **套件與目錄結構重構**：將所有 Hook 檔案與單元測試重新劃分至 4 大分類套件 (`security`, `interface`, `gestures`, `quicksettings`)，實現程式碼與 UI 選單 1:1 精準對齊。
- 🐞 **除錯日誌介面優化**：精簡日誌選單並明確標示各模組的 Logcat 搜尋關鍵字。

### v1.0.6
- 🚀 **專案架構簡化與構建風味統一**：移除 Lite/Full 構建風味，統一為單一 PixelTweaks 產出，顯著降低 APK 體積。
- 🗑️ **功能完全剝離**：將通話錄音與 Call Notes 功能完全移至獨立專案 **[DialerTweaks](https://github.com/hohojia886/DialerTweaks)** 維護。

### v1.0.5
- 🛡️ **IPC 安全性強化與白名單修正**：在 `RemotePrefProvider` 實作嚴格的 UID 存取控制，並將 Launcher 系列包名補齊至信任白名單中。
- ⚡ **Java 反射與高頻事件攔截效能優化**：預先快取高頻 Hook（雙擊熄屏、快速設定、截圖解除限制）中的 Java 反射欄位與方法，消除 UI 操作延遲與 GC 負擔。
- 🧹 **無效程式碼清理與 Log 重複輸出過濾**：清理無用程式碼，並對 IPC 廣播日誌進行 Debouncing 去顫過濾，提供更乾淨的 Logcat 除錯體驗。

### v1.0.4
- 🛠️ **設定儲存架構重構與自我修復**：將 LSPosed RemotePreferences 設為唯一權威來源，徹底解決安裝其他模組後設定消失或重開機被預設值覆蓋的問題。
- 🔄 **雙向同步與 Direct Boot 防護**：實作 SettingsActivity 啟動時 CE/DE 雙向自我修復與 `BootReceiver` 解鎖時同步機制，確保設定永不丟失且跨進程即時生效。

### v1.0.3
- 🐛 **LSPosed API 102 崩潰修復**：修復 `ScreenshotHook` 直接修改不可變引數清單造成的 `UnsupportedOperationException` 例外崩潰，改用合規的 `chain.proceed(args)`。
- 🛡️ **Native 庫載入安全防護**：將 `libdexkit.so` 的載入包覆於 `runCatching` 保護區塊，避免多模組並存時背景掃描線程意外中斷。
- 📶 **網速指示器與 IPC 偏好護航**：修復初次安裝時字型與輪詢週期歸零導致顯示隱形的問題，強化 SystemUI 跨進程偏好數據防護。

### v1.0.2
- 🔓 **Direct Boot DE 儲存區統一載入器**：將所有 Hook 模組改為開機初期優先經由 `RemotePrefProvider` 存取 DE 儲存區，徹底解鎖 FBE 加密下首解前的設定綁定。
- ⚙️ **預設設定重新微調**：將通話錄音與 Call Notes 預設狀態調整為關閉，保持乾淨的初始安裝體驗。

### v1.0.1
- 🔀 **功能互斥保護**：設定介面中通話錄音與 Call Notes 無法同時開啟，防止音訊衝突。
- 🔓 **Easy Unlock 修正**：修復更新或重開機後 PIN 碼長度被重置的問題。
- 🎨 **DT2S 雙擊熄屏優化**：優化雙擊觸控視窗與手勢響應。
- 🐞 **Log 覆蓋**：補齊所有開關與滑桿的除錯日誌。
