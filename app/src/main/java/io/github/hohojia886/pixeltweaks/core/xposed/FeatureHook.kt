package io.github.hohojia886.pixeltweaks.core.xposed

/**
 * Target process categories supported by PixelTweaks feature hooks.
 */
enum class ProcessTarget {
    SYSTEM_SERVER,
    SYSTEM_UI,
    LAUNCHER,
    NON_SYSTEM_UI_APP,
}

/**
 * Contract implemented by each self-contained feature module under `features/`.
 *
 * Replaces process-matching boilerplate with declarative [targets] and a typed [HookContext].
 */
interface FeatureHook {
    /** Unique identifier used for lifecycle logs and diagnostics. */
    val name: String

    /** Process roles into which this feature should be installed. */
    val targets: Set<ProcessTarget>

    /**
     * Installs reflection hooks and subscribes to [HookContext.settings] / [HookContext.runtime].
     *
     * @param ctx Active process [HookContext] carrying Xposed primitives, class loader, settings, and runtime.
     */
    fun onHook(ctx: HookContext)
}
