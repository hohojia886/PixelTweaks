package io.github.hohojia886.pixeltweaks.core.xposed

import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.libxposed.api.XposedModule

/**
 * Immutable context passed to every [FeatureHook.onHook] invocation.
 *
 * @property module Active libxposed [XposedModule] providing hook and deoptimization primitives.
 * @property classLoader Resolved [ClassLoader] for the hooked package (via `PackageReadyParam.classLoader` or `system_server`).
 * @property packageName Target package name (`"android"` inside `system_server`).
 * @property isSystemServer True when running inside the Android `system_server` process.
 * @property settings Process-wide [ModuleSettings] store for reads and key observation.
 * @property runtime Process-wide [ProcessRuntime] for Application context callbacks.
 */
data class HookContext(
    val module: XposedModule,
    val classLoader: ClassLoader,
    val packageName: String,
    val isSystemServer: Boolean,
    val settings: ModuleSettings = ModuleSettings,
    val runtime: ProcessRuntime = ProcessRuntime,
)
