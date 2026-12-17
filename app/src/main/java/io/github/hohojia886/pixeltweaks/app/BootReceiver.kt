package io.github.hohojia886.pixeltweaks.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.hohojia886.pixeltweaks.core.logging.Logger

/**
 * Direct-Boot-aware [BroadcastReceiver] that seeds missing defaults, resets transient boot-only
 * security flags, and synchronizes settings across `RemotePreferences` and IPC broadcasts
 * upon `LOCKED_BOOT_COMPLETED`, `BOOT_COMPLETED`, or `MY_PACKAGE_REPLACED`.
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
            val repo = SettingsRepository.getInstance(context)
            if (action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED) {
                repo.resetTransientSecurityOnBoot()
            } else {
                repo.syncAll()
            }
            Logger.i("BootReceiver", "Sync", "Self-healing sync performed for action: $action")
        }
    }
}
