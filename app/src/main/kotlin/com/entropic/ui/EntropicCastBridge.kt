package com.entropic.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * Coexistence bridge between standalone EntropicUI and EntropicCast (`com.entropic.cast`).
 *
 * Mirrors [EntropicLinuxBridge] exactly:
 * - Zero hard dependency: when EntropicCast is not installed, [isInstalled] returns false via PackageManager
 *   and [openPicker] returns false so EntropicUI gracefully falls back to Android Cast Settings.
 * - When installed together, EntropicUI observes `content://com.entropic.cast.provider/state`
 *   for in-place top-rail updates (`Cast` -> `Cast · Probing` -> `Cast · Q-713` -> `Cast · Blocked`),
 *   drives the 7-step Cast dropdown via signature-gated `ContentProvider.call()` methods,
 *   and exposes a 1-tap `Stop`.
 */
data class EntropicCastSnapshot(
    val installed: Boolean = false,
    // Round-13 L-5: true when the provider is installed but the state READ failed
    // (query threw / null cursor / empty row set) — the synthetic IDLE defaults must
    // never be mistaken for a genuine no-cast state. Callers skip state transitions
    // and retry; latestSnapshot keeps the last GOOD read.
    val readFailed: Boolean = false,
    val phase: String = EntropicCastBridge.PHASE_IDLE,
    val targetName: String = "",
    val activePack: String = "",
    val sealed: Boolean = false,
    // R11-F1: bitrate_kbps / fps / last_write_ms removed — phantom telemetry keys
    // the cast side pruned in its P-5 fix ("nothing ever produced them"); the
    // guarded getColumnIndex reads silently returned 0 and nothing consumed them.
    val verifiedLive: Boolean = false,
    val activeSsid: String = "",
    val activeFingerprint: String = "",
    val activeAdapterKey: String = "",
    val activeHostIp: String = "",
    val activeShortLabel: String = "",
    val errorCode: String = "",
    val errorTitle: String = "",
    val errorExplanation: String = "",
    val errorFixAction: String = "",
    val errorFixLabel: String = ""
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
        get() = "$installed|$phase|$targetName|$activePack|$activeSsid|$activeHostIp|$activeShortLabel|$activeFingerprint|$sealed|$verifiedLive|$errorCode|$errorTitle|$errorExplanation|$errorFixAction|$errorFixLabel"
}

data class CastUiError(
    val code: String,
    val title: String,
    val explanation: String,
    val fixAction: String,
    val fixLabel: String
)

data class CastSavedProfile(
    val ssid: String,
    val deviceFingerprint: String,
    val adapterKey: String,
    val shortLabel: String,
    val hostIp: String
)

data class CastWifiCheckResult(
    val connected: Boolean,
    val ssid: String,
    val hasInternet: Boolean,
    val vpnActive: Boolean,
    val savedCasts: List<CastSavedProfile>,
    val error: CastUiError? = null,
    // Round-15 R3: true ONLY when the provider call itself failed (callProvider
    // returned null — dead/restarting process). A provider-ANSWERED soft error
    // (e.g. VPN active alongside a valid saved_casts_json) keeps callFailed=false:
    // its saves are real data and must be adopted, not discarded. Distinguishing
    // the two via error==null conflated them in round-14's L-8 guard.
    val callFailed: Boolean = false
)

data class CastDiscoveredDevice(
    val ip: String,
    val name: String,
    val rawName: String,
    val services: List<String>,
    val airPlayPort: Int,
    val warningSeverity: String,
    val warningBadge: String,
    val warningDetail: String,
    val savedLabel: String,
    val savedFingerprint: String,
    val savedAdapterKey: String
)

data class CastScanResult(
    val ok: Boolean,
    val ssid: String,
    val devices: List<CastDiscoveredDevice>,
    val savedCasts: List<CastSavedProfile>,
    val error: CastUiError? = null,
    val callFailed: Boolean = false
)

data class CastWinnerLink(
    val fingerprint: String,
    val adapterKey: String,
    val label: String,
    val rawLabel: String,
    val targetHost: String,
    val stackArchetype: String,
    val deliveryTier: String,
    val latencyClass: String,
    val summary: String,
    val activePack: String,
    val sealed: Boolean,
    val isHardwareDecoded: Boolean,
    val savedLabel: String,
    val services: List<String>
)

data class CastSolveResult(
    val ok: Boolean,
    val ssid: String,
    val winner: CastWinnerLink? = null,
    val error: CastUiError? = null,
    val callFailed: Boolean = false
)

data class CastStartResult(
    val ok: Boolean,
    val needsPermission: Boolean = false,
    val permissionPendingIntent: android.app.PendingIntent? = null,
    val error: CastUiError? = null,
    val callFailed: Boolean = false
)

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

    const val FIX_OPEN_WIFI = "OPEN_WIFI"
    const val FIX_DISABLE_VPN = "DISABLE_VPN"
    const val FIX_RETRY = "RETRY"
    const val FIX_OPEN_APP = "OPEN_APP"

    private const val METHOD_CHECK_WIFI = "check_wifi"
    private const val METHOD_SCAN_DEVICES = "scan_devices"
    private const val METHOD_PROBE_AND_SOLVE = "probe_and_solve"
    private const val METHOD_START_CAST = "start_cast"
    private const val METHOD_SAVE_CAST = "save_cast"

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
        var verifiedLive = false
        var activeSsid = ""
        var activeFp = ""
        var activeAdapterKey = ""
        var activeHostIp = ""
        var activeShortLabel = ""
        var errorCode = ""
        var errorTitle = ""
        var errorExplanation = ""
        var errorFixAction = ""
        var errorFixLabel = ""
        // Round-13 L-5: the old runCatching swallowed query failures, null cursors, and
        // empty row sets into the default IDLE snapshot — a transient provider failure
        // while a cast was LIVE flipped the rail from "Cast · <device>" + Stop to a
        // bare "Cast" and restarted the dropdown's scan, with the failure itself never
        // reported anywhere. A failed read now returns a marked snapshot WITHOUT
        // clobbering latestSnapshot; callers keep their last good state and retry.
        var readOk = false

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
                    phase = strCol("phase").ifBlank { PHASE_IDLE }
                    targetName = strCol("active_target")
                    activePack = strCol("active_pack")
                    sealed = intCol("sealed") != 0
                    verifiedLive = intCol("verified_live") != 0
                    activeSsid = strCol("active_ssid")
                    activeFp = strCol("active_fingerprint")
                    activeAdapterKey = strCol("active_adapter_key")
                    activeHostIp = strCol("active_host_ip")
                    activeShortLabel = strCol("active_short_label")
                    errorCode = strCol("error_code")
                    errorTitle = strCol("error_title")
                    errorExplanation = strCol("error_explanation")
                    errorFixAction = strCol("error_fix_action")
                    errorFixLabel = strCol("error_fix_label")
                    // Round-15 R6: the row's column reads all completed without
                    // throwing — only now is this a GOOD read. The round-13 L-5
                    // marker fired on moveToNext() alone, so a DeadObjectException
                    // out of a column read escaped with readOk=true and published
                    // the defaulted (IDLE) fields as a genuine no-cast state.
                    readOk = true
                }
            }
        }

        if (!readOk) {
            // Provider is installed but its state row could not be read (throw / null
            // cursor / empty set). Marker only — latestSnapshot keeps the last GOOD read.
            return EntropicCastSnapshot(installed = true, readFailed = true)
        }

        return EntropicCastSnapshot(
            installed = true,
            phase = phase,
            targetName = targetName,
            activePack = activePack,
            sealed = sealed,
            verifiedLive = verifiedLive,
            activeSsid = activeSsid,
            activeFingerprint = activeFp,
            activeAdapterKey = activeAdapterKey,
            activeHostIp = activeHostIp,
            activeShortLabel = activeShortLabel,
            errorCode = errorCode,
            errorTitle = errorTitle,
            errorExplanation = errorExplanation,
            errorFixAction = errorFixAction,
            errorFixLabel = errorFixLabel
        ).also { latestSnapshot = it }
    }

    fun checkWifi(context: Context): CastWifiCheckResult {
        val bundle = callProvider(context, METHOD_CHECK_WIFI, null)
            ?: return CastWifiCheckResult(
                connected = false,
                ssid = "",
                hasInternet = false,
                vpnActive = false,
                savedCasts = emptyList(),
                error = CastUiError(
                    code = "BRIDGE_UNAVAILABLE",
                    title = "EntropicCast Unavailable",
                    explanation = "EntropicCast did not respond. Open the app or retry in a moment.",
                    fixAction = FIX_OPEN_APP,
                    fixLabel = "Open EntropicCast"
                ),
                callFailed = true
            )
        return CastWifiCheckResult(
            connected = bundle.getBoolean("connected", false),
            ssid = bundle.getString("active_ssid").orEmpty(),
            hasInternet = bundle.getBoolean("has_internet", false),
            vpnActive = bundle.getBoolean("vpn_active", false),
            savedCasts = parseSavedProfiles(bundle.getString("saved_casts_json")),
            error = parseError(bundle)
        )
    }

    fun scanDevices(context: Context, timeoutMs: Long = 3500L): CastScanResult {
        val args = Bundle().apply { putLong("timeout_ms", timeoutMs) }
        val bundle = callProvider(context, METHOD_SCAN_DEVICES, args)
            ?: return CastScanResult(
                ok = false,
                ssid = "",
                devices = emptyList(),
                savedCasts = emptyList(),
                error = CastUiError(
                    code = "SCAN_FAILED",
                    title = "Could Not Scan Displays",
                    explanation = "EntropicCast could not scan your local Wi-Fi network.",
                    fixAction = FIX_RETRY,
                    fixLabel = "Retry"
                ),
                callFailed = true
            )
        val devices = parseDevices(bundle.getString("devices_json"))
        return CastScanResult(
            ok = bundle.getBoolean("ok", false),
            ssid = bundle.getString("active_ssid").orEmpty(),
            devices = devices,
            savedCasts = parseSavedProfiles(bundle.getString("saved_casts_json")),
            error = parseError(bundle)
        )
    }

    fun probeAndSolve(context: Context, hostIp: String, airPlayPort: Int = 0): CastSolveResult {
        val args = Bundle().apply {
            putString("host_ip", hostIp)
            putInt("airplay_port", airPlayPort)
        }
        val bundle = callProvider(context, METHOD_PROBE_AND_SOLVE, args)
            ?: return CastSolveResult(
                ok = false,
                ssid = "",
                error = CastUiError(
                    code = "PROBE_FAILED",
                    title = "Could Not Reach Display",
                    explanation = "EntropicCast did not finish probing this display.",
                    fixAction = FIX_RETRY,
                    fixLabel = "Retry"
                ),
                callFailed = true
            )
        val winnerStr = bundle.getString("winner_json").orEmpty()
        val winner = if (winnerStr.isNotBlank()) parseWinner(winnerStr) else null
        val ok = bundle.getBoolean("ok", false) && winner != null
        val error = parseError(bundle) ?: if (!ok) {
            CastUiError(
                code = "PROBE_INVALID_PAYLOAD",
                title = "Invalid Display Response",
                explanation = "EntropicCast returned an incomplete or unreadable display probe result.",
                fixAction = FIX_RETRY,
                fixLabel = "Retry"
            )
        } else null
        return CastSolveResult(
            ok = ok,
            ssid = bundle.getString("active_ssid").orEmpty(),
            winner = winner,
            error = error
        )
    }

    fun startCast(context: Context, shortLabel: String): CastStartResult {
        val args = Bundle().apply { putString("short_label", shortLabel) }
        val bundle = callProvider(context, METHOD_START_CAST, args)
            ?: return CastStartResult(
                ok = false,
                error = CastUiError(
                    code = "START_FAILED",
                    title = "Could Not Start Cast",
                    explanation = "EntropicCast could not start mirroring right now.",
                    fixAction = FIX_RETRY,
                    fixLabel = "Retry"
                ),
                callFailed = true
            )
        // EntropicCast P-2 contract: a first-time headless start returns ok=true with
        // needs_permission=true plus a permission_pending_intent that the FOREGROUND
        // caller must launch (the consent prompt). The stream proceeds once granted.
        val permissionPendingIntent: android.app.PendingIntent? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                bundle.getParcelable("permission_pending_intent", android.app.PendingIntent::class.java)
            } else {
                @Suppress("DEPRECATION")
                bundle.getParcelable("permission_pending_intent")
            }
        return CastStartResult(
            ok = bundle.getBoolean("ok", false),
            needsPermission = bundle.getBoolean("needs_permission", false),
            permissionPendingIntent = permissionPendingIntent,
            error = parseError(bundle)
        )
    }

    fun saveCast(
        context: Context,
        ssid: String,
        fingerprint: String,
        adapterKey: String,
        shortLabel: String,
        hostIp: String
    ): Boolean {
        val args = Bundle().apply {
            putString("ssid", ssid)
            putString("fingerprint", fingerprint)
            putString("adapter_key", adapterKey)
            putString("short_label", shortLabel)
            putString("host_ip", hostIp)
        }
        return callProvider(context, METHOD_SAVE_CAST, args)?.getBoolean("ok", false) == true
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
                Intent(ACTION_STOP_CAST).setPackage(PACKAGE_NAME),
                "com.entropic.cast.permission.CONTROL_CAST"
            )
            true
        }.getOrDefault(false)
    }

    private fun callProvider(context: Context, method: String, extras: Bundle?): Bundle? {
        if (!isInstalled(context)) return null
        return runCatching {
            context.contentResolver.call(PROVIDER_AUTHORITY, method, null, extras)
        }.getOrNull()
    }

    private fun parseError(bundle: Bundle): CastUiError? {
        val code = bundle.getString("error_code").orEmpty()
        if (code.isBlank()) return null
        return CastUiError(
            code = code,
            title = bundle.getString("error_title").orEmpty().ifBlank { "Cast Issue" },
            explanation = bundle.getString("error_explanation").orEmpty(),
            fixAction = bundle.getString("error_fix_action").orEmpty().ifBlank { FIX_RETRY },
            fixLabel = bundle.getString("error_fix_label").orEmpty().ifBlank { "Retry" }
        )
    }

    private fun parseSavedProfiles(raw: String?): List<CastSavedProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val label = o.optString("short_label").trim()
                    if (label.isBlank()) continue
                    add(
                        CastSavedProfile(
                            ssid = o.optString("ssid"),
                            deviceFingerprint = o.optString("device_fingerprint"),
                            adapterKey = o.optString("adapter_key"),
                            shortLabel = label,
                            hostIp = o.optString("host_ip")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseDevices(raw: String?): List<CastDiscoveredDevice> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val ip = o.optString("ip").trim()
                    if (ip.isBlank()) continue
                    val svcs = mutableListOf<String>()
                    val sArr = o.optJSONArray("services")
                    if (sArr != null) {
                        for (j in 0 until sArr.length()) {
                            val s = sArr.optString(j).trim()
                            if (s.isNotBlank()) svcs.add(s)
                        }
                    }
                    add(
                        CastDiscoveredDevice(
                            ip = ip,
                            name = o.optString("name").ifBlank { ip },
                            rawName = o.optString("raw_name").ifBlank { ip },
                            services = svcs,
                            airPlayPort = o.optInt("airplay_port", 0),
                            warningSeverity = o.optString("warning_severity"),
                            warningBadge = o.optString("warning_badge"),
                            warningDetail = o.optString("warning_detail"),
                            savedLabel = o.optString("saved_label"),
                            savedFingerprint = o.optString("saved_fingerprint"),
                            savedAdapterKey = o.optString("saved_adapter_key")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun parseWinner(raw: String): CastWinnerLink? = runCatching {
        val o = JSONObject(raw)
        val svcs = mutableListOf<String>()
        val sArr = o.optJSONArray("services")
        if (sArr != null) {
            for (j in 0 until sArr.length()) {
                val s = sArr.optString(j).trim()
                if (s.isNotBlank()) svcs.add(s)
            }
        }
        CastWinnerLink(
            fingerprint = o.optString("fingerprint"),
            adapterKey = o.optString("adapter_key"),
            label = o.optString("label"),
            rawLabel = o.optString("raw_label"),
            targetHost = o.optString("target_host"),
            stackArchetype = o.optString("stack_archetype"),
            deliveryTier = o.optString("delivery_tier"),
            latencyClass = o.optString("latency_class"),
            summary = o.optString("summary"),
            activePack = o.optString("active_pack"),
            sealed = o.optBoolean("sealed", false),
            isHardwareDecoded = o.optBoolean("is_hardware_decoded", false),
            savedLabel = o.optString("saved_label"),
            services = svcs
        )
    }.getOrNull()
}
