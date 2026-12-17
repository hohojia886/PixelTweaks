# PixelTweaks Commenting & Documentation Standard

This document establishes the official commenting and documentation guidelines for the PixelTweaks codebase (v1.4.0+). It serves as a reference for present and future maintainers to ensure code readability, maintainability, and architectural clarity.

---

## 1. Core Philosophy

In PixelTweaks, comments are written from the perspective of a **Senior Professional Engineer mentoring Junior Developers**.

- **Explain "Why", Not "What"**: Code shows *what* is happening; comments must explain *why* it was designed this way, highlighting system limitations, Xposed/ART quirks, and architectural decisions.
- **No Mechanical Code Translation**: Do not write comments that merely rephrase Kotlin syntax into English.
- **Architectural Boundaries**: Keep comments aligned with the three-layer architecture:
  - `core/` — shared configuration, logging (`Logger`), IPC (`ModuleSettings`, `BroadcastSender`, `IpcContract`), libxposed runtime (`XposedEntry`, `ProcessRuntime`, `FeatureHook`), and shared UI utilities.
  - `features/` — independent feature hooks organized by domain (`battery`, `statusbar`, `launcher`, `gestures`, `quicksettings`, `security`), wiring exclusively through `HookContext`.
  - `app/` — companion settings app (`PixelTweaksApp`, `XposedServiceHolder`, `SettingsRepository`, `RemotePrefProvider`, `BootReceiver`, Compose UI, and UDF ViewModel).

---

## 2. Public API Documentation (KDoc)

All **public classes, objects, interfaces, composables, and functions** must be documented using standard **KDoc (`/** ... */`)**.

### Requirements for KDoc:
1. **Purpose & Architecture**: Describe what the class or function does and how it fits into `core/`, `features/`, or `app/`.
2. **Parameters (`@param` / `@property`)**: Document every parameter, explaining its expected values and constraints.
3. **Return Values (`@return`)**: Document return values, including edge cases (e.g., `null` on failure, empty collections).
4. **Limitations & Warnings**: Note thread-safety considerations, Direct Boot constraints, SystemUI Compose container invariants, or libxposed API 102 lifecycle requirements.

### Example KDoc Format:

```kotlin
/**
 * Reconciles in-memory settings against the companion app's Device-Protected [RemotePrefProvider].
 * Must only be called with a valid process [Context] (real `Application` context or `system_server`)
 * so `AMS`/`AppOps` package verification succeeds.
 *
 * Overwrites in-memory values when `RemotePreferences` was empty or when DE carries a newer `_prefs_revision`.
 *
 * @param context Valid Application or SystemServer [Context].
 */
fun reconcileWithDeviceProtectedStorage(context: Context)
```

---

## 3. Inline Comments (`//`) for Complex Logic

Use double-slash `//` comments inside function bodies for **complex logic, workarounds, and non-intuitive implementation details**.

### Guidelines for Inline Comments:
- **Design Rationale**: Explain *why* a specific approach was chosen over a naive implementation.
- **System Quirks**: Document SystemUI Compose behavior (Android 17 CP3A/CP4A), ART inlining behavior, and Direct Boot storage isolation.
- **Security & Workarounds**: Detail security precautions (e.g., UID validation, scoped install verification, strong listener retention) and reflection workarounds.
- **Avoid Over-commenting**: Self-explanatory standard Kotlin lines should not have inline comments.

### Good Inline Comment Examples:

```kotlin
// SharedPreferences keeps listeners in a WeakHashMap, so ModuleSettings retains a strong reference
// to remotePrefsListener for the entire lifetime of the hooked process.
private var remotePrefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
```

```kotlin
// Flip percent TextView visibility inside the same Compose animation frame
// so View layout and Compose battery removal commit atomically without bounce.
onComposeFrameSync()
```

```kotlin
// Verify sender UID against authorized App IDs (uid % 100000) to prevent unauthorized broadcast spoofing
// from third-party non-root applications attempting to manipulate module settings.
val isTrusted = senderUid > 0 && (senderAppId == 0 || senderAppId == 1000 || senderAppId == moduleAppId)
```

---

## 4. Private Functions & Internal Helpers

Private functions do **not** require verbose KDoc if their purpose is obvious from their signature and naming.

- **Obvious Helper**: No KDoc needed (e.g., `private fun dp(context: Context, value: Int): Int`).
- **Complex Private Logic**: Add KDoc with `@param` / `@return` if the private method contains non-trivial reflection, mathematical calculations, or IPC handling.
- **Test-Visible `internal` Helpers**: Any `internal` function or property exposed for unit testing (e.g., `resolveStatusBarTouchMethod`, `decideDensityAction`, `shouldBypassSignature`, `resetForTest`) MUST carry KDoc documenting its parameters, return values, and testing contract.

---

## 5. Summary Checklist for Code Reviews

- [ ] All public classes, interfaces, and methods have KDocs.
- [ ] KDocs include `@param` and `@return` tags where applicable.
- [ ] Inline `//` comments explain *why* and *design choices*, not syntactic *what*.
- [ ] Comments are written in clear, professional English.
- [ ] Android 17 framework and Xposed lifecycle constraints are documented cleanly.
