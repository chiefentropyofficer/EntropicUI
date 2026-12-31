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

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (sbn.isOngoing) return

        val pkg = sbn.packageName.orEmpty()
        if (pkg.isBlank() || pkg == packageName || pkg == EntropicLinuxBridge.PACKAGE_NAME) return

        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return

        val summary = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
        if (summary.isBlank() && body.isBlank()) return

        val appLabel = runCatching {
            val ai = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(ai).toString()
        }.getOrDefault(pkg)

        // Channel importance is the source of truth since API 26 (notification.priority is
        // ignored for channel-based posts, i.e. every notification on this minSdk 30 app);
        // the legacy priority heuristic remains only as a channel-less fallback.
        val nm = getSystemService(NotificationManager::class.java)
        val channel = notification.channelId?.let { id -> runCatching { nm?.getNotificationChannel(id) }.getOrNull() }
        @Suppress("DEPRECATION")
        val urgency = when {
            channel != null && channel.importance >= NotificationManager.IMPORTANCE_HIGH -> 2
            channel != null && channel.importance <= NotificationManager.IMPORTANCE_LOW -> 0
            channel != null -> 1
            notification.channelId != null -> 1
            notification.priority >= Notification.PRIORITY_HIGH -> 2
            notification.priority <= Notification.PRIORITY_LOW -> 0
            else -> 1
        }

        val intent = Intent(ACTION_FORWARD_NOTIFICATION).apply {
            setPackage(EntropicLinuxBridge.PACKAGE_NAME)
            putExtra(EXTRA_APP, appLabel)
            putExtra(EXTRA_SUMMARY, summary)
            putExtra(EXTRA_BODY, body)
            putExtra(EXTRA_URGENCY, urgency)
            putExtra(EXTRA_ANDROID_PKG, pkg)
        }
        sendBroadcast(intent)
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
            // The settings store always uses full flattenToString() components
            // ("pkg/pkg.ClassName"), so a single exact form is enough.
            val expected = "${context.packageName}/${EntropicNotificationListenerService::class.java.name}"
            return flat.split(':').any { it.equals(expected, ignoreCase = false) }
        }

        fun openNotificationAccessSettings(context: android.content.Context) {
            val intent = Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }
}
