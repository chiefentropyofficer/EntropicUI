package com.entropic.ui

import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Forwards posted Android notifications to EntropicLinux (`com.entropic.linux`)
 * using the unified 5-field notification spool contract:
 * `app`, `summary`, `body`, `urgency` (0-2), `android_pkg`.
 *
 * Skips ongoing events and self / EntropicLinux echoes to prevent feedback loops.
 */
class EntropicNotificationListenerService : NotificationListenerService() {

    // Ranking-aware override (API 24+). The framework's two-arg callback is the only
    // entry point: the default implementation forwards to the one-arg variant, so the
    // one-arg override is intentionally NOT defined to avoid double handling.
    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        sbn ?: return
        if (sbn.isOngoing) return

        val pkg = sbn.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName || pkg == EntropicLinuxBridge.PACKAGE_NAME) return

        if (!EntropicLinuxBridge.isInstalled(this)) return

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val summary = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().take(512)
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().take(4096)
        if (summary.isBlank() && body.isBlank()) return

        val appLabel = runCatching {
            val ai = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(
                    pkg,
                    android.content.pm.PackageManager.ApplicationInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(pkg, 0)
            }
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)

        // Effective importance comes from the listener ranking: `NotificationManager.
        // getNotificationChannel` only resolves channels owned by the calling package,
        // so it always returns null for foreign apps' channels here. The ranking (API
        // for getImportance/getChannel is 24; minSdk is 30) carries the posting app's
        // channel importance across the process boundary. The legacy priority heuristic
        // remains only as the ranking-miss fallback (e.g. pre-channel posts).
        val ranking = Ranking()
        val importance = if (rankingMap?.getRanking(sbn.key, ranking) == true) ranking.importance else null
        @Suppress("DEPRECATION")
        val urgency = when (importance) {
            NotificationManager.IMPORTANCE_UNSPECIFIED -> 1
            null -> when {
                notification.channelId != null -> 1
                notification.priority >= Notification.PRIORITY_HIGH -> 2
                notification.priority <= Notification.PRIORITY_LOW -> 0
                else -> 1
            }
            else -> when {
                importance >= NotificationManager.IMPORTANCE_HIGH -> 2
                importance >= NotificationManager.IMPORTANCE_DEFAULT -> 1
                else -> 0 // LOW, MIN, NONE
            }
        }

        val intent = Intent(ACTION_FORWARD_NOTIFICATION).apply {
            setPackage(EntropicLinuxBridge.PACKAGE_NAME)
            putExtra(EXTRA_APP, appLabel)
            putExtra(EXTRA_SUMMARY, summary)
            putExtra(EXTRA_BODY, body)
            putExtra(EXTRA_URGENCY, urgency)
            putExtra(EXTRA_ANDROID_PKG, pkg)
        }
        runCatching {
            sendBroadcast(intent, "com.entropic.linux.permission.CONTROL_SESSION")
        }
    }

    companion object {
        const val ACTION_FORWARD_NOTIFICATION = "com.entropic.linux.action.FORWARD_NOTIFICATION"
        const val EXTRA_APP = "app"
        const val EXTRA_SUMMARY = "summary"
        const val EXTRA_BODY = "body"
        const val EXTRA_URGENCY = "urgency"
        const val EXTRA_ANDROID_PKG = "android_pkg"

        fun isNotificationAccessEnabled(context: android.content.Context): Boolean {
            val flat = android.provider.Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            val expected = android.content.ComponentName(
                context,
                EntropicNotificationListenerService::class.java
            )
            return flat.split(':').any { entry ->
                android.content.ComponentName.unflattenFromString(entry) == expected
            }
        }

        fun openNotificationAccessSettings(context: android.content.Context) {
            val intent = Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }
}
