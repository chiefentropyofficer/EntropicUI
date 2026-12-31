package com.entropic.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build

/**
 * Coexistence bridge between standalone EntropicUI and EntropicCast (`com.entropic.cast`).
 *
 * Mirrors [EntropicLinuxBridge] exactly:
 * - Zero hard dependency: when EntropicCast is not installed, [isInstalled] returns false in O(1)
 *   and [openPicker] returns false so EntropicUI gracefully falls back to Android Cast Settings.
 * - When installed together, EntropicUI observes `content://com.entropic.cast.provider/state`
 *   for in-place top-rail updates (`Cast` -> `Cast · Probing` -> `Cast · Q-713` -> `Cast · Blocked`),
 *   launches EntropicCast as a nested sheet via `ACTION_OPEN_PICKER`, and exposes a 1-tap `Stop`.
 */
data class EntropicCastSnapshot(
    val installed: Boolean = false,
    val phase: String = EntropicCastBridge.PHASE_IDLE,
    val targetName: String = "",
    val activePack: String = "",
    val sealed: Boolean = false,
    val bitrateKbps: Int = 0,
    val fps: Float = 0f,
    val lastWriteMs: Float = 0f
) {
    val isLive: Boolean
        get() = phase.equals(EntropicCastBridge.PHASE_CASTING, ignoreCase = true)

    val isProbing: Boolean
        get() = phase.equals(EntropicCastBridge.PHASE_PROBING, ignoreCase = true)

    val isPaused: Boolean
        get() = phase.equals(EntropicCastBridge.PHASE_PAUSED, ignoreCase = true)

    val isBlocked: Boolean
        get() = phase.equals(EntropicCastBridge.PHASE_ERROR, ignoreCase = true)

    val isActive: Boolean
        get() = isLive || isProbing || isPaused

    val signature: String
        get() = "$installed|$phase|$targetName|$activePack|$sealed"
}

object EntropicCastBridge {

    const val PACKAGE_NAME = "com.entropic.cast"
    const val PROVIDER_AUTHORITY = "com.entropic.cast.provider"
    const val ACTION_OPEN_PICKER = "com.entropic.cast.action.OPEN_PICKER"
    const val ACTION_STOP_CAST = "com.entropic.cast.action.STOP_CAST"
    const val EXTRA_NESTED = "entropic.nested"

    const val PHASE_IDLE = "IDLE"
    const val PHASE_PROBING = "PROBING"
    const val PHASE_CASTING = "CASTING"
    const val PHASE_PAUSED = "PAUSED"
    const val PHASE_ERROR = "ERROR"

    val PROVIDER_STATE_URI: Uri = Uri.parse("content://$PROVIDER_AUTHORITY/state")

    @Volatile
    var latestSnapshot: EntropicCastSnapshot = EntropicCastSnapshot()
        private set

    fun isInstalled(context: Context): Boolean = runCatching {
        val pm = context.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(PACKAGE_NAME, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(PACKAGE_NAME, 0)
        }
        true
    }.getOrDefault(false)

    fun probeSnapshot(context: Context): EntropicCastSnapshot {
        if (!isInstalled(context)) {
            return EntropicCastSnapshot(installed = false).also { latestSnapshot = it }
        }
        var phase = PHASE_IDLE
        var targetName = ""
        var activePack = ""
        var sealed = false
        var bitrateKbps = 0
        var fps = 0f
        var lastWriteMs = 0f

        runCatching {
            context.contentResolver.query(PROVIDER_STATE_URI, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    fun strCol(name: String): String {
                        val idx = c.getColumnIndex(name)
                        return if (idx >= 0 && !c.isNull(idx)) c.getString(idx).orEmpty() else ""
                    }
                    fun intCol(name: String): Int {
                        val idx = c.getColumnIndex(name)
                        return if (idx >= 0 && !c.isNull(idx)) c.getInt(idx) else 0
                    }
                    fun floatCol(name: String): Float {
                        val idx = c.getColumnIndex(name)
                        return if (idx >= 0 && !c.isNull(idx)) c.getFloat(idx) else 0f
                    }
                    phase = strCol("phase").ifBlank { PHASE_IDLE }
                    targetName = strCol("active_target")
                    activePack = strCol("active_pack")
                    sealed = intCol("sealed") != 0
                    bitrateKbps = intCol("bitrate_kbps")
                    fps = floatCol("fps")
                    lastWriteMs = floatCol("last_write_ms")
                }
            }
        }

        return EntropicCastSnapshot(
            installed = true,
            phase = phase,
            targetName = targetName,
            activePack = activePack,
            sealed = sealed,
            bitrateKbps = bitrateKbps,
            fps = fps,
            lastWriteMs = lastWriteMs
        ).also { latestSnapshot = it }
    }

    /**
     * Opens EntropicCast's nested picker sheet. Returns false if EntropicCast is not installed
     * or cannot handle the intent, allowing the caller to fall back to Android Cast Settings.
     */
    fun openPicker(context: Context): Boolean {
        if (!isInstalled(context)) return false
        val intent = Intent(ACTION_OPEN_PICKER).apply {
            setPackage(PACKAGE_NAME)
            putExtra(EXTRA_NESTED, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return runCatching {
            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
                true
            } else {
                false
            }
        }.getOrDefault(false)
    }

    /**
     * Sends a 1-tap stop command to EntropicCast for immediate stream teardown from the rail.
     */
    fun stopActiveCast(context: Context): Boolean {
        if (!isInstalled(context)) return false
        return runCatching {
            context.sendBroadcast(
                Intent(ACTION_STOP_CAST).setPackage(PACKAGE_NAME)
            )
            true
        }.getOrDefault(false)
    }
}
