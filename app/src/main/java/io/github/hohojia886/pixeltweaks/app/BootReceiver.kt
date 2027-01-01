package io.github.hohojia886.pixeltweaks.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Settings
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Direct-Boot-aware [BroadcastReceiver] that seeds missing defaults, resets transient boot-only
 * security flags, reconciles CE/DE storage after unlock, and synchronizes settings across
 * `RemotePreferences` and IPC broadcasts upon `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, or
 * `MY_PACKAGE_REPLACED`.
 */
class BootReceiver : BroadcastReceiver() {

    /**
     * Performs Direct-Boot self-healing storage sync and full broadcast dispatch.
     *
     * @param context Broadcast receiver host [Context].
     * @param intent Delivered boot or package replacement [Intent].
     */
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return

        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_LOCKED_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            runCatching {
                val repo = SettingsRepository.getInstance(context)
                val bootCount = runCatching {
                    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
                }.getOrDefault(-1)
                when (action) {
                    Intent.ACTION_BOOT_COMPLETED -> {
                        repo.reconcileCeStorageIfUnlocked()
                        repo.resetTransientSecurityOnBoot(bootCount)
                    }
                    Intent.ACTION_LOCKED_BOOT_COMPLETED -> {
                        repo.resetTransientSecurityOnBoot(bootCount)
                    }
                    else -> {
                        repo.reconcileCeStorageIfUnlocked()
                        repo.syncAll()
                    }
                }
                Logger.i("BootReceiver", "Sync", "Self-healing sync performed for action: $action")
            }.onFailure { e ->
                Logger.e("BootReceiver", "Error", "Failed handling boot broadcast ($action)", e)
            }
        }
    }
}
