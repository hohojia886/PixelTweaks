# PixelTweaks

<p align="center">
  <img src="https://img.shields.io/badge/Android-17%20CP3A%2FCP4A%20(API%2037)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android" />
  <img src="https://img.shields.io/badge/Kotlin-2.2-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin" />
  <img src="https://img.shields.io/badge/Compose-Material%203-4285F4?style=for-the-badge&logo=jetpackcompose&logoColor=white" alt="Compose" />
  <img src="https://img.shields.io/badge/Architecture-Core%20%2B%20Features%20%2B%20MVVM-FF6F00?style=for-the-badge&logo=android&logoColor=white" alt="Architecture" />
  <img src="https://img.shields.io/badge/License-GPL--3.0-blue.svg?style=for-the-badge" alt="License" />
</p>

**版本：** v1.4.9  
**目標：** Android 17 `CP3A` / `CP4A` (Pixel), `libxposed` API 102 (LSPosed & Vector)

專為 Google Pixel 裝置量身打造的高效能專業 Xposed 模組。

---

[English README](README.md) | **繁體中文說明**

## 📸 預覽圖

<p align="center">
  <a href="art/screenshot1.png" target="_blank"><img src="art/screenshot1.png" alt="Screenshot Part 1" width="200" /></a>
  &nbsp;&nbsp;
  <a href="art/screenshot2.png" target="_blank"><img src="art/screenshot2.png" alt="Screenshot Part 2" width="200" /></a>
  &nbsp;&nbsp;
  <a href="art/screenshot3.png" target="_blank"><img src="art/screenshot3.png" alt="Screenshot Part 3" width="200" /></a>
</p>
<p align="center">
  <em>(點擊任意圖片檢視原始大小)</em>
</p>

## ✨ 功能特點 (v1.4.9)

### 📶 狀態列 (Status Bar)
- **狀態欄電量百分比**：於狀態列最右側顯示純文字電量百分比（如 `100%`），在 Android 17 CP3A/CP4A Compose 架構下隱藏原廠電池圖示（並保留下拉快捷面板電池資訊），動態對齊時鐘字體、主題色彩、受開關門檻保護的充電脈衝漸層與快取資源查找。
- **前鏡頭環形電量光環**：硬體加速繪製圍繞前置鏡頭挖孔的動態電量光環（自 `onApplyWindowInsets` 快取 `DisplayCutout` 幾何），支援電量色彩切換、解鎖 3 秒霓虹外發光、低電量 (<10%) 每分鐘呼吸脈動、充電 3 秒 HSV 彩虹漸層、省電模式橘色連動（`#FF9500`）、統一 33ms LTPO 節拍器（API 35+ 提示 `30f`）、半徑/粗細微調滑桿、「僅在充電時顯示」、啟用時才延遲掛載並於關閉時乾淨卸載，與橫向模式自動隱藏暫停。
- **網路流量指示器**：狀態列即時上下傳網速監控（支援 `B`/`K`/`M`/`G` 單位），搭載等寬數字（`tnum`）寬度快取（免每秒 `requestLayout()`）、`ConnectivityManager` 離線暫停、鎖屏暫停與解鎖秒恢復，並可自訂刷新間隔、字體大小與自動隱藏門檻。
- **隱藏 VPN 圖示**：於 Android 17 原生 Compose 管線隱藏狀態列常駐系統 VPN 鑰匙圖示（`SystemStatusIconsViewModelImpl` + `VpnIconViewModel` 搭配快取 slot extractor 與 `ComposeRecompositionBridge` 即時切換），且嚴格排除第三方通知圖示（不會誤隱 AdGuard）。

### 🧩 介面與快捷設定 (Interface & Quick Settings)
- **清除全部按鈕**：在 Pixel Launcher 近期任務（Recents）畫面新增原生風格（或平板懸浮膠囊）的「清除全部」按鈕，支援多視窗 `WeakReference` 追蹤與資源快取。
- **強制關閉 Wi-Fi**：繞過「暫停 Wi-Fi」機制，切換關閉時立即執行完全關閉（`setWifiEnabled(false)`）。
- **首次下拉顯示亮度條（QQS）**：於第一次下拉通知欄時直接在兩列快捷磁貼上方顯示 Android 17 原生亮度條（覆蓋 `QSFragmentCompose` 與 `SceneContainer` 雙管線，與展開 QS 共用同一元素鍵值滑順過渡，支援即時 Compose 重組與關閉時還原原始 slot，並在 Split Shade／Tablet 模式下自動退讓）。
- **自動亮度按鈕**：於亮度條右側新增 Material 3 變形動畫自動亮度切換鈕（點擊切換、長按開啟顯示設定、程式繪製向量圖示免模組資源依賴，並於拖曳鏡像預覽時自動隱藏）。
- **禁止誤滑常駐通知**：於滑動與查詢當下即時評估常駐通知可滑除狀態（掛鉤 `ExpandableNotificationRow` 與獨立熔斷器保護的 `NotificationDismissibilityProviderImpl`，僅在兩者皆不可用時退回 `StatusBarNotification#isNonDismissable()`），開關切換立即零延遲生效於單一通知、群組與通知組合。
- **鎖屏即時充電詳情**：免 Root、零背景輪詢，直接於鎖屏底部原生充電提示文字下方換行顯示即時功率、電壓、電流（單位 `A`）與電池溫度（`W • V • A • °C`），啟用時自動放寬 `TextView.maxLines` 避免截斷並於關閉時還原原始上限。
- **Tablet 模式**：透過 `maximumWindowMetrics` 動態計算並安全限制 DPI 於 `[120, 640]`，經 `system_server` `IWindowManager` 套用全系統平板版型密度（`sw >= 600dp`），並具備獨立 `Settings.Secure` fallback。

### 🎨 手勢與互動 (Gestures & Interactions)
- **桌面雙擊熄屏**：透過不干擾小工具的 `onTouchEvent` 與點擊逾時防護在 Pixel Launcher 桌面空白處雙擊熄屏（滑動或縮放自動取消點擊緩衝）。
- **鎖定畫面雙擊熄屏**：在鎖定畫面雙擊熄屏（具完整 Bouncer 隱藏／重置追蹤、輸入密碼與防誤觸保護）。
- **狀態列雙擊熄屏**：在狀態列雙擊熄屏（具拖曳與喚醒防誤觸保護）。

### 🛡️ 系統與安全 (System & Security)
- **解除截圖限制**：全面解除受限制 App 的 `FLAG_SECURE`（`SurfaceControl.Builder`）與 `system_server` 限制（`WindowManagerService`／短路 `WindowState#isSecureLocked`），並新增 Android 14+ 截圖偵測分發隱藏（`ScreenCaptureObserver#onScreenCaptured`、`notifyScreenshotListeners`）及 Android 15+ 螢幕錄影狀態遮罩（`WindowManagerImpl#addScreenRecordingCallback`、`ScreenRecordingCallbacks#notifyCallbacks`、`ScreenRecordingCallbackController`）。
- **輕鬆解鎖 (Easy Unlock)**：輸入的 PIN 碼長度符合已學習模式時自動確認解鎖（具 `isPin()` 驗證、於錯誤 PIN 重試期間維持 Compose Bouncer / Keyguard PIN 長度偽裝一致並於密碼變更時交由 AOSP 原生 lockout 顯示 Enter 鍵、主使用者隔離、已驗證 SystemUI 背景非同步 DE 儲存寫入與類型／範圍檢查保護），可選是否於重開機後首次即 bypass 限制。
- **允許應用降級**：在不遺失資料的前提下覆蓋安裝較舊版本的 APK（採用單調時鐘 3 分鐘自動重設）。
- **繞過簽名驗證**：閒置零開銷且限縮於安裝會話的簽章繞過（支援單調時鐘 3 分鐘逾時追蹤、保留既有活躍時間戳與 fail-closed suspend 防護），允許在 Debug 與 Release 不同簽名之間無縫覆蓋安裝。

### 🔋 電池資訊 (Battery Info)
- **顯示電池資訊**：讀取並於前景螢幕亮起時每 2 秒即時刷新 18 項硬體電池與健康度指標（含 `<= 0°C` 正確顯示，結果寫入獨立 `batteryData` `StateFlow`）——採用丟棄 stderr、驗證 exit code 與分隔符、可取消的零 `cat` 分支 shell built-in 迴圈與 3 秒逾時 `ProcessBuilder`（**需 Root 權限**）。

### 🐞 除錯日誌 (Debug Build 限定)
- **啟用主日誌與分類開關**：標準化 `PXTK_` 零配置延遲（Lazy Lambda）日誌系統，支援 `Security`、`Interface`、`Gestures` 與 `QuickSettings` 獨立過濾。

### 🌐 其他 (Others)
- **多國語系切換**：支援 Android 13+ 原生 Per-App Language 切換（含繁中、簡中、英、日、韓等 18 國語系）。
- **系統版本號**：顯示目前系統 `Build.DISPLAY` 版本號。
- **Hook 健康狀態**：透過受信任廣播按需拉取各已掛鉤行程即時 `FeatureHealthGuard` 熔斷狀態與最近錯誤摘要（Debug 與 Release 皆可使用），方便在系統更新後快速定位失效或熔斷的 Hook。

## 🏗️ 專案架構 (v1.4.9)

PixelTweaks 採用清楚的三層式模組化架構：
- **`core/`**：單次防護 Xposed 模組入口（[`XposedEntry`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/XposedEntry.kt) 使用 `onPackageReady`）、執行期每功能熔斷保護器（[`FeatureHealthGuard`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/FeatureHealthGuard.kt) 與支援不可變參數暨回傳值轉換的 [`HookExtensions`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/HookExtensions.kt) 安全 Hook DSL，含 `hookAfterTransformGuarded`）、四重冪等 Context 暨限定範圍 DE 自動重試生命週期管理器（[`ProcessRuntime`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/xposed/ProcessRuntime.kt)）、SystemUI 統一事件匯流排（[`SystemUiEventHub`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/system/SystemUiEventHub.kt)）、整合 `RemotePreferences` 即時監聽 + 顯式廣播 + 單調版本保護 DE 對帳的 [`ModuleSettings`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/ModuleSettings.kt)、強制 `FLAG_SYSTEM` 驗證的 [`IpcContract`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/IpcContract.kt)、[`BroadcastSender`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/BroadcastSender.kt) 與 [`HookHealthReport`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ipc/HookHealthReport.kt)、延遲格式化 [`Logger`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/logging/Logger.kt)、無鎖快照重組的 [`ComposeRecompositionBridge`](app/src/main/java/io/github/hohojia886/pixeltweaks/core/ui/ComposeRecompositionBridge.kt) 及共用 UI/系統工具（`core/ui/`）。
- **`features/`**：各領域獨立 `FeatureHook` 實作（`battery/` 含 `LockscreenChargingHook`、`statusbar/`、`launcher/`、`gestures/`、`quicksettings/` 含 `QsBrightnessHook`、`AutoBrightnessToggleView` 與 `OngoingNotificationPinHook`、`security/`），統一透過 `HookContext` 存取設定與生命週期。
- **`app/`**：設定 App 與跨行程持久化核心（`PixelTweaksApp`、全行程單例 [`XposedServiceHolder`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/XposedServiceHolder.kt)、單一權威 DE 儲存且具一次性 CE→DE 遷移與非同步寫入的 [`SettingsRepository`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/SettingsRepository.kt)、Direct-Boot 角色限縮 [`RemotePrefProvider`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/RemotePrefProvider.kt)、非導出且具 `BOOT_COUNT` 判斷的 [`BootReceiver`](app/src/main/java/io/github/hohojia886/pixeltweaks/app/BootReceiver.kt)、MVVM+UDF `presentation/`，以及採用 `material-icons-core` + 內建 `AppIcons` 與最小化 R8 `XposedEntry` 縮減的 Material 3 Compose `ui/`）。

### 🔄 LSPosed 與 Vector 框架：設定同步與生命週期差異說明

雖然 LSPosed 與 Vector 皆實作 `libxposed` API 102，兩者在底層設定同步機制與套包生命週期觸發上仍有關鍵差異：
- **Vector（`JingMatrix/Vector`）**：由背景守護程式（daemon）維護獨立 JSON `PreferenceStore`，能主動跨行程推播 `RemotePreferences` 變更且在重開機後維持高度一致；但其 `LoadedApkCreateCLHooker` 於 Split-APK 或 `ClassLoader` 更新時可能多次派發 `onPackageReady`（且 `isFirstPackage = true`），容易造成同支 Hook 重複疊加（已於 `v1.4.4` 加入全面單次防護與觸控去重修正）。
- **LSPosed**：`LSPosedRemotePreferences` 仰賴 Binder 與 `lspd` 守護程式通訊並連動 `XposedService` 綁定狀態；裝置冷啟動或曾切換 LSPosed / Vector 框架後，早期 `onPackageReady` / `Application#attach` 讀取階段常尚未取回最新設定或讀到舊快取，且 Android 14+ 跨套件存取與廣播需要明確 `<queries>` 宣告。
- **PixelTweaks `v1.4.4+` 多通道對帳設計**：同時結合 `RemotePreferences` 即時監聽、帶 `<queries>` 權限的定向 IPC 廣播，以及 Direct-Boot `RemotePrefProvider` DE 權威對帳（`deRev >= currentRevision`）；若啟動早期 Provider 尚未就緒，`ProcessRuntime` 會透過延遲排程（`1.5s` / `5s` / `12s`）、`Application#onCreate` 與 `ACTION_USER_PRESENT` 解鎖事件自動重試對帳，且 `XposedService` 一綁定即主動補發全量同步廣播。
- **使用建議**：尤其在 **LSPosed** 環境下（或於 LSPosed 與 Vector 之間切換框架、更新模組後），請**先開啟一次 PixelTweaks App** 再重開機，以清除系統 `STOPPED` 狀態並確保 DE 儲存與 `RemotePreferences` 雙軌皆完成同步。

## 📝 更新日誌

- 更新日誌：[CHANGELOG_ZHT.md](CHANGELOG_ZHT.md)（[English](ChangeLogs.md)）

## 🛠️ 需求與安裝

- **Root + LSPosed v2.x 或 Vector**（任何支援 `libxposed` API 102 的框架）。
- **Android 17 (API 37)** `CP3A` / `CP4A` 或更新版本。
- **靜態作用域**：System Framework (`android`)、`com.android.systemui` 與 Pixel Launcher。

### 安裝步驟
1. 於本機編譯，或前往 GitHub **Actions -> Build PixelTweaks APKs -> Run workflow** 手動觸發編譯並從產出的 Release 或 Artifacts 下載 `pixel-tweaks-v1.4.9-debug.apk` / `pixel-tweaks-v1.4.9-release.apk`。
2. 安裝 APK 並在框架管理器中啟用 PixelTweaks。
3. 開啟 **PixelTweaks** App 一次（尤其在 **LSPosed** 或切換框架後）以消除 Android `STOPPED` 狀態並完成 DE 與 `RemotePreferences` 設定同步。
4. 重新啟動裝置。

## 📦 編譯與簽名說明

### 1. GitHub Actions 手動編譯與自動發布 Release
- **GitHub Actions 手動編譯與發布**：切換至專案 **Actions -> Build PixelTweaks APKs -> Run workflow** 即可手動編譯並產出 Debug 與 Release APK，建置完成後會自動發布或更新對應版號的 GitHub Release（附上英文 ChangeLogs 與兩版 APK）。兩者皆使用專案共用的 [`debug.keystore`](debug.keystore) 簽名，確保**不同版本與每次 CI 編譯出來的 APK 皆具備完全相同的簽章指紋**，方便直接覆蓋測試。
- **Windows 批次檔**：雙擊 **`Build_APKs.bat`**。
- **終端機指令**：
  ```bash
  ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:assembleRelease
  ```
  產出檔案位於 `app/build/outputs/apk/`。

### 2. 本地個人簽名自動偵測（受 `.gitignore` 保護不上傳）
`app/keystore/`、`*.jks`、`*.keystore` 與 `local.properties` 皆已被 `.gitignore` 嚴格排除，絕不會意外提交至 GitHub。
1. 將您的個人簽名金鑰置於 **`app/keystore/release.jks`**（或於 `local.properties` 使用 `keystore.file=...` 指定相對路徑）。
2. 在 **`local.properties`** 中填入憑證：
   ```properties
   keystore.storePassword=your_store_password
   keystore.keyAlias=your_key_alias
   keystore.keyPassword=your_key_password
   # 選填：預設為 true（Debug 與 Release 本地皆改用個人簽名）；設為 false 則僅 Release 使用個人簽名
   keystore.signDebug=true
   ```
3. 本地存在個人金鑰與憑證時，Gradle 會自動套用您的個人簽名；若不存在（如 GitHub Actions 環境），則 Debug 與 Release 自動統一使用專案 [`debug.keystore`](debug.keystore)。

## 📄 License

本專案採用 **GNU General Public License v3.0 (GPL-3.0)** 授權條款釋出，詳情請參閱 [LICENSE](./LICENSE)。

## 📚 相關專案與致謝

- **靈感來源**：部分早期構想啟發自 [PixelXpert](https://github.com/siavash79/PixelXpert)。
- **架構與功能參考**：
  - `FeatureHealthGuard` 單一功能故障隔離（`CrashGuard`）、亮度條自動亮度鏡像跳過與 Compose restart-bit 處理（`AutoBrightness`）、禁止誤滑常駐通知（`OngoingNoDismiss`）以及鎖屏即時充電詳情（`ChargingDetails`）參考自 [PixelInjector](https://github.com/hxreborn/PixelInjector)。
  - Compose 首次下拉（QQS）亮度條 slot 重排與 `SceneContainer` `BrightnessSliderContainer` 重放思路參考自 [Iconify](https://github.com/Mahmud0808/Iconify)（DrDisagree）與 [PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next)。
  - 自動亮度切換按鈕設計與太陽＋`A`/`M` 向量圖形參考自 [LineageOS](https://github.com/LineageOS) 與 [PixelXpert-Next](https://github.com/anirudhgupta109/PixelXpert-Next)。
- **相關專案**：[DialerTweaks](https://github.com/hohojia886/DialerTweaks)
- **感謝**：[Android Team](https://github.com/android)、[@topjohnwu](https://github.com/topjohnwu)、[@rovo89](https://github.com/rovo89)、[LSPosed Team](https://github.com/LSPosed)、[Vector Team](https://github.com/JingMatrix/Vector)。
- **AI 協作開發**：**Antigravity** — 架構重整、功能實作、除錯分析與單元測試建置。
