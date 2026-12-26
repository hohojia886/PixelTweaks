# PixelTweaks Logging & Logcat Standardization Guidelines

This document defines the official logging rules and standards for the PixelTweaks codebase (v1.4.0+). It ensures log consistency, privacy, performance, and compatibility with Logcat analysis tools.

---

## 1. Core Rules

1. **100% English Language Requirement**:
   - Every log message, status bracket, error context, and exception explanation MUST be written in clear, concise English.
2. **Mandatory Tag Prefix**:
   - All log messages dispatched through [Logger] automatically prepend `PXTK_` to the specified tag string (e.g., `Logger.i("Security", ...)` outputs logcat tag `PXTK_Security`).
3. **Structured Payload Format (`[Status] Message`)**:
   - Log payloads MUST follow the status bracket convention: `Logger.x(TAG, "Status", "Message")`.
   - The status tag string is automatically enclosed in brackets `[Status]` in logcat output.
4. **No Silent Exception Swallowing**:
   - All `runCatching { ... }.onFailure { e -> ... }` and `try { ... } catch (e: Exception) { ... }` blocks MUST log the failure via `Logger.e(TAG, "Error", "Failure message context", e)`. Never leave failure handlers silent.
   - Exception for expected cross-firmware class probing: when probing optional Android/SystemUI classes or methods, log `ClassNotFoundException` or optional reflection absences via `Logger.d(TAG, "Probe", ...)` rather than swallowing silently or falsely reporting `Logger.e`.
5. **Debouncing High-Frequency Events**:
   - High-frequency loops (e.g., 30 FPS drawing, continuous byte polling, repeated toggle sync logs) MUST debounce log output (minimum `2000ms` interval).
6. **Early Error Visibility**:
   - Critical initialization, synchronization, and lifecycle errors under tags `Hook`, `Runtime`, `Settings`, `Ipc`, and `SystemUiEventHub` are ALWAYS emitted via `Logger.e(...)` even before `enable_master_log` has synchronized from storage.

---

## 2. Standardized Category Tags

| Category Tag | Functional Area | Enabled Sub-toggle |
| :--- | :--- | :--- |
| `Security` | Package Manager, Downgrade, Signature Bypasses, DE Provider Auth | `logSecurity` |
| `EasyUnlock` | Auto PIN Confirm & PIN Length Learning | `logSecurity` |
| `Screenshot` | System-wide `FLAG_SECURE` Bypass | `logSecurity` |
| `HideVpn` | Status Bar VPN Icon Hiding | `logSecurity` |
| `Interface` | Shared Status Bar Tint Manager (`StatusBarTintManager`) & Ongoing Notification Pinning | `logInterface` |
| `ClearAll` | Recents Overview "Clear All" Button | `logInterface` |
| `Traffic` | Network Traffic Speed Indicator | `logInterface` |
| `Battery` | Status Bar Text Battery, Lockscreen Charging Details & Root Sysfs Battery Info | `logInterface` |
| `EnergyRing` | Camera Cutout Battery Energy Ring Overlay | `logInterface` |
| `DT2S` | Double Tap To Sleep Gestures | `logGestures` |
| `QuickSettings` | Quick Settings Force Wi-Fi Off, QQS Brightness Slider & Auto-Brightness Button | `logQuickSettings` |
| `Hook` | Module Entry (`XposedEntry`) & Feature Dispatching (Errors Always On) | Core (`isMasterEnabled`) |
| `Runtime` | Application Context Acquisition & Lifecycle Anchors (Errors Always On) | Core (`isMasterEnabled`) |
| `Settings` | `ModuleSettings` RemotePrefs & DE Reconciliation (Errors Always On) | Core (`isMasterEnabled`) |
| `Ipc` | Targeted Broadcast Dispatching & `XposedServiceHolder` (Errors Always On) | Core (`isMasterEnabled`) |
| `BootReceiver` | System Boot & Direct Boot Self-Healing Sync | Core (`isMasterEnabled`) |
| `SystemUiEventHub` | Shared SystemUI Screen, Battery & Power Broadcast Multiplexer (Errors Always On) | Core (`isMasterEnabled`) |
| `Density` | System Density & Tablet Mode Calculations | Core (`isMasterEnabled`) |

---

## 3. Standardized Status Bracket Keywords

When calling `Logger.x(TAG, "Status", "Message")`, use one of the following standardized status keywords:

- `[Init]` / `[Started]` — Module, hook, runtime, or receiver initialization.
- `[Probe]` — Expected cross-firmware class/method probing (logged at `Logger.d`).
- `[Sync]` — Preference loading, RemotePreferences events, DE reconciliation, or IPC broadcast sync.
- `[Active]` / `[Running]` / `[Applied]` — Dynamic feature activation or hook interception.
- `[Success]` — Successful operation completion or bypass execution.
- `[Blocked]` — Unauthorized IPC attempt, disallowed write key, or missing safety guard.
- `[CircuitOpen]` — Per-feature runtime circuit breaker tripped open after repeated hook or registration failures (always logged under `PXTK_Hook`).
- `[Error]` / `[SectionA]` / `[SectionB]` / `[SectionC]` — Exception or failure context.
- Subsystem-specific brackets (e.g., `[ComposeModifier]`, `[ShadeHeader]`, `[IconContainer]`, `[Controller]`) are permitted for fine-grained diagnostics within a feature hook.

---

## 4. API Usage Examples

```kotlin
// Info level log with status bracket
Logger.i("Security", "Active", "Bypassed version check for package: $pkg")

// Debug level probe log for optional firmware class
Logger.d("EasyUnlock", "Probe", "Keyguard candidate class absent: $className")

// Warning level log
Logger.w("EasyUnlock", "Blocked", "Incorrect PIN attempt during learning mode")

// Error level log with exception stacktrace
Logger.e("Runtime", "Error", "Failed installing Instrumentation callApplicationOnCreate anchor", e)
```
