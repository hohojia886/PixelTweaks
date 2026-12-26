package io.github.hohojia886.pixeltweaks.core.xposed

import android.os.Process
import io.github.hohojia886.pixeltweaks.core.ipc.IpcContract
import io.github.hohojia886.pixeltweaks.core.ipc.ModuleSettings
import io.github.hohojia886.pixeltweaks.core.logging.Logger
import io.github.hohojia886.pixeltweaks.features.battery.BatteryPercentHook
import io.github.hohojia886.pixeltweaks.features.battery.EnergyRingHook
import io.github.hohojia886.pixeltweaks.features.battery.LockscreenChargingHook
import io.github.hohojia886.pixeltweaks.features.gestures.DoubleTapToSleepHook
import io.github.hohojia886.pixeltweaks.features.launcher.ClearAllButtonHook
import io.github.hohojia886.pixeltweaks.features.quicksettings.OngoingNotificationPinHook
import io.github.hohojia886.pixeltweaks.features.quicksettings.QsBrightnessHook
import io.github.hohojia886.pixeltweaks.features.quicksettings.QuickSettingsHook
import io.github.hohojia886.pixeltweaks.features.security.EasyUnlockHook
import io.github.hohojia886.pixeltweaks.features.security.PackageManagerHook
import io.github.hohojia886.pixeltweaks.features.security.ScreenshotAppFeature
import io.github.hohojia886.pixeltweaks.features.security.ScreenshotServerFeature
import io.github.hohojia886.pixeltweaks.features.statusbar.HideVpnIconHook
import io.github.hohojia886.pixeltweaks.features.statusbar.NetworkTrafficHook
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Primary libxposed API 102 entry point registered in `META-INF/xposed/java_init.list`.
 *
 * Uses [onSystemServerStarting] for `system_server` and [onPackageReady] (`isFirstPackage == true`)
 * for app processes so custom `AppComponentFactory` class loaders are ready before hooks install
 * and secondary package or Split-APK loads inside an already-hooked process never re-trigger setup.
 */
class XposedEntry : XposedModule() {

    @Volatile private var isSystemServerProcess = false
    private val systemServerHooked = AtomicBoolean(false)
    private val hookedPackages = ConcurrentHashMap.newKeySet<String>()

    private val features: List<FeatureHook> = listOf(
        PackageManagerHook,
        ScreenshotServerFeature,
        ScreenshotAppFeature,
        ClearAllButtonHook,
        DoubleTapToSleepHook,
        EasyUnlockHook,
        QuickSettingsHook,
        QsBrightnessHook,
        OngoingNotificationPinHook,
        LockscreenChargingHook,
        NetworkTrafficHook,
        EnergyRingHook,
        BatteryPercentHook,
        HideVpnIconHook,
    )

    /**
     * Initializes [ModuleSettings] and binds [Logger] immediately when the Xposed framework loads
     * the module generation into a target process.
     *
     * @param param Load metadata identifying process name and whether this process is `system_server`.
     */
    override fun onModuleLoaded(param: ModuleLoadedParam) {
        super.onModuleLoaded(param)
        isSystemServerProcess = param.isSystemServer
        ModuleSettings.initialize(this)
        Logger.attachToSettings(ModuleSettings)
        Logger.i(
            "Hook",
            "Started",
            "Module loaded in ${param.processName} (PID=${Process.myPid()}, UID=${Process.myUid()}, " +
                "sysServer=$isSystemServerProcess, framework=$frameworkName $frameworkVersion)"
        )
    }

    /**
     * Installs system server hooks and schedules deferred IPC binding on `AMS.systemReady`.
     *
     * @param param System server startup payload supplying the system [ClassLoader].
     */
    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        super.onSystemServerStarting(param)
        if (!systemServerHooked.compareAndSet(false, true)) {
            Logger.d("Hook", "Skipped", "Ignoring duplicate onSystemServerStarting invocation")
            return
        }
        isSystemServerProcess = true

        val cl = param.classLoader
        ProcessRuntime.initForSystemServer(this, cl)

        val ctx = HookContext(
            module = this,
            classLoader = cl,
            packageName = "android",
            isSystemServer = true,
            settings = ModuleSettings,
            runtime = ProcessRuntime,
        )
        dispatchFeatures(setOf(ProcessTarget.SYSTEM_SERVER), ctx)
    }

    /**
     * Installs hooks for the main package loaded in an app process once its `AppComponentFactory`
     * class loader is ready. Ignores secondary shared-UID loads and repeat Split-APK dispatches
     * inside already-hooked packages so hook installation remains strictly single-shot per process.
     *
     * @param param Package metadata and resolved [ClassLoader].
     */
    override fun onPackageReady(param: PackageReadyParam) {
        super.onPackageReady(param)
        if (isSystemServerProcess) return
        if (!param.isFirstPackage) return

        val pkgName = param.packageName
        if (!hookedPackages.add(pkgName)) {
            Logger.d("Hook", "Skipped", "Ignoring duplicate onPackageReady for already-hooked package: $pkgName")
            return
        }

        val classLoader = param.classLoader
        val appClassName = param.applicationInfo.className

        ProcessRuntime.initForApp(this, classLoader, appClassName)

        val targets = resolveTargetsForPackage(pkgName)
        val ctx = HookContext(
            module = this,
            classLoader = classLoader,
            packageName = pkgName,
            isSystemServer = false,
            settings = ModuleSettings,
            runtime = ProcessRuntime,
        )
        dispatchFeatures(targets, ctx)
    }

    private fun resolveTargetsForPackage(packageName: String): Set<ProcessTarget> {
        val result = linkedSetOf<ProcessTarget>()
        if (packageName == IpcContract.SYSTEMUI_PACKAGE) {
            result.add(ProcessTarget.SYSTEM_UI)
        } else {
            result.add(ProcessTarget.NON_SYSTEM_UI_APP)
        }
        if (packageName in IpcContract.LAUNCHER_PACKAGES) {
            result.add(ProcessTarget.LAUNCHER)
        }
        return result
    }

    private fun dispatchFeatures(activeTargets: Set<ProcessTarget>, ctx: HookContext) {
        features.forEach { feature ->
            if (feature.targets.none { it in activeTargets }) return@forEach
            val health = FeatureHealthGuard.handleFor(feature.name)
            if (health.isTripped) {
                Logger.d("Hook", "Skipped", "[${feature.name}] circuit open for ${ctx.packageName}")
                return@forEach
            }
            try {
                feature.onHook(ctx)
                Logger.i("Hook", "Applied", "[${feature.name}] initialized for ${ctx.packageName}")
            } catch (e: VirtualMachineError) {
                throw e
            } catch (t: Throwable) {
                health.tripImmediately(t, "registration failed for ${ctx.packageName}")
            }
        }
    }
}
