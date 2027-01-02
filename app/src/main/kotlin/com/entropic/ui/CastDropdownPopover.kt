package com.entropic.ui

import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * 7-step seamless Cast dropdown anchored below EntropicUI's top-rail Cast pill:
 *   1. Open dropdown (falls back to system Cast settings when EntropicCast isn't installed)
 *   2. Verify Wi-Fi (inline prompt + Open Wi-Fi button if disconnected)
 *   3.1 Probe & list nearby displays (+ saved casts for current SSID; auto-advance if 1 found)
 *   3.2 Auto-probe & solve single winning connection
 *   4. Short Label input + Cast button
 *   5. Watch for VERIFIED_LIVE transmission and prompt "Save this Cast?"
 *   6. Save on (SSID, deviceFingerprint, adapterKey)
 *   7. Zero-shell plain-English error overlay with 1-tap fix button
 */
object CastDropdownPopover {

    private enum class Step {
        CHECKING_WIFI,
        WIFI_REQUIRED,
        SCANNING,
        DEVICE_LIST,
        SOLVING,
        READY_TO_CAST,
        CASTING,
        ASK_SAVE,
        ERROR
    }

    // Round-18 L-5: the popover's provider reads are binder calls with NO timeout.
    // A hung-but-alive EntropicCast process used to wedge this single-thread
    // executor for the entire process lifetime — every later cast action (Retry,
    // device tap, Cast, Save) queued behind it forever. bgExecute keeps
    // single-thread ordering in the healthy case but abandons a POISONED
    // executor (a task still running after ITS poison budget — see POISON_MS /
    // SOLVE_POISON_MS / SCAN_POISON_MS) and swaps in a fresh one; the wedged
    // daemon thread stays blocked on its binder read and is simply left behind.
    //
    // R10 cross-repo sizing: the poison budget is PER TASK, because the provider
    // calls have different legitimate worst-case walls. probe_and_solve may take
    // EntropicCast's full PROBE_WALL_BUDGET_MS = 60 s (the engine's own R8-M2
    // comment documents healthy rich TVs probing 18-28 s — far past the old flat
    // 12 s line, which reclassified a healthy solve as a hung read and tore the
    // executor down mid-probe). Short calls keep the 12 s line.
    private var bgExecutor: ExecutorService = newPopoverExecutor()
    @Volatile private var bgTaskStartMs = 0L
    @Volatile private var bgTaskPoisonMs = POISON_MS

    /** Short-call poison line: a non-solve/scan task still running after this is a hung read. */
    private const val POISON_MS = 12_000L

    /**
     * Solve-call poison line, sized to the provider contract: EntropicCast's
     * CastProbeEngine.PROBE_WALL_BUDGET_MS (60 s) plus margin for the binder
     * round trip and result assembly. A probe_and_solve still running under this
     * line is LEGITIMATE — only past it is the read treated as hung.
     */
    private const val SOLVE_POISON_MS = 65_000L

    /**
     * Scan-call poison line, same sizing discipline: the provider's scan_devices
     * latch waits nsdMs (this popover passes scanDevices' 3.5 s default) plus its
     * R8-M2 SCAN_WALL_BUDGET_MS cap (30 s), so a healthy scan may legitimately
     * run ~33.5 s. 38.5 s = 33.5 s wall + binder margin.
     */
    private const val SCAN_POISON_MS = 38_500L

    private fun newPopoverExecutor(): ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "entropic-cast-ui").apply { isDaemon = true }
        }

    /**
     * Round-19 M-6: the poison swap, factored out of bgExecute so the live
     * poll's hang watchdog (round-19 M-7) can trigger it too. shutdownNow()
     * DRAINS the executor's queue — its return list is every task still
     * waiting behind the hung read. Round-18 L-5 discarded that list, so a
     * queued USER action (a Save Cast tapped while the live poll's read hung
     * at t0) vanished with no toast and no dismiss — its whole result post
     * lived inside the dropped task. The drained wrappers are re-dispatched
     * on the fresh executor, in order; a drained task is by definition
     * unstarted, so its wrapper body (budget + stamp publish, task, guarded
     * finally) runs exactly once — just later, on a healthy thread. The
     * marker is zeroed here because the abandoned read no longer owns it;
     * its own finally is round-19 M-5's compare-and-clear, so it can never
     * zero a live task's stamp either way. Main-thread only (every dispatch
     * site and the hang watchdog are main-thread).
     */
    private fun swapPoisonedExecutor() {
        val drained = runCatching { bgExecutor.shutdownNow() }.getOrDefault(emptyList<Runnable>())
        bgExecutor = newPopoverExecutor()
        bgTaskStartMs = 0L
        drained.forEach { bgExecutor.execute(it) }
    }

    private fun bgExecute(task: () -> Unit) = bgExecute(POISON_MS, task)

    private fun bgExecute(poisonMs: Long, task: () -> Unit) {
        val runningSinceMs = bgTaskStartMs
        val runningPoisonMs = bgTaskPoisonMs
        if (runningSinceMs != 0L && SystemClock.elapsedRealtime() - runningSinceMs > runningPoisonMs) {
            swapPoisonedExecutor()
        }
        bgExecutor.execute {
            // Publish the budget BEFORE the start stamp so the poison check never
            // reads the previous task's line for a running one.
            bgTaskPoisonMs = poisonMs
            val startMs = SystemClock.elapsedRealtime()
            bgTaskStartMs = startMs
            try {
                task()
            } finally {
                // Round-19 M-5: compare-and-clear — only the task that still owns
                // the PUBLISHED stamp may zero it. The old unconditional clear was
                // self-defeating after one swap: the abandoned task kept running on
                // the poisoned executor with its finally intact, so when its binder
                // call eventually returned it zeroed the marker under a live task
                // on the fresh executor — every later bgExecute then read "idle"
                // and the poison detection was blind for the rest of the process
                // (the exact process-lifetime wedge round-18 L-5 was written to
                // eliminate, reintroduced through its own back door). Value
                // ownership is unambiguous: a stamp is published once, by the
                // current executor's single thread, and that thread runs a task's
                // finally before the next task's publish — while a post-swap task's
                // stamp is always ≥ one poison budget newer than the abandoned
                // task's, so the values can never collide.
                if (bgTaskStartMs == startMs) bgTaskStartMs = 0L
            }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    fun show(
        context: Context,
        anchorRoot: View,
        anchorView: View,
        store: EntropicStore,
        hardware: HardwareBridge
    ) {
        if (!EntropicCastBridge.isInstalled(context)) {
            hardware.openCastSurface()
            return
        }

        val theme = store.theme
        val inkCol = DatumTokens.inkColor(theme)
        val mutedCol = DatumTokens.inkMutedColor(theme)
        val accentCol = DatumTokens.signalColor(theme)
        val provenCol = DatumTokens.provenColor(theme)
        val ruleCol = DatumTokens.ruleColor(theme)
        val wellCol = DatumTokens.wellColor(theme)
        val stopCol = DatumTokens.stopColor(theme)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        var currentStep = Step.CHECKING_WIFI
        var currentSsid = ""
        var devices: List<CastDiscoveredDevice> = emptyList()
        var savedForSsid: List<CastSavedProfile> = emptyList()
        // Round-15 R3: false until savedForSsid has been adopted from an ANSWERED
        // provider call (checkWifi/scan). Every ASK_SAVE transition — both the
        // reopen entry and the live poll's CASTING→ASK_SAVE step — must be gated
        // on it: an unknown save-state must never re-prompt Save for an already-saved
        // cast (a second Save writes a duplicate profile row) nor discard valid saves
        // alongside a provider-answered soft error (VPN active with saved_casts_json).
        var saveStateKnown = false
        // Round-15 R3: bounded retries for a failed checkWifi CALL (dead/restarting
        // provider) while a live session needs its save-state resolved. Reset on
        // every answered call.
        var checkWifiRetries = 0
        // Round-17 M-7: bounded retries for a failed provider READ too (query()
        // throws — dead or crash-looping EntropicCast). The old unbounded 1.2s
        // loop rendered "Checking Wi-Fi connection…" forever with no error and no
        // fix action, because the round-15 P8 fault card is only reachable when the
        // state query succeeds and the check_wifi CALL fails. Reset on every good
        // read, mirroring checkWifiRetries.
        var readFailRetries = 0
        // Round-18 M-2: the live poll's own read-failure counter (sibling of
        // readFailRetries above) — reset on every good poll read.
        var pollReadFails = 0
        var winner: CastWinnerLink? = null
        var pendingLabel = ""
        var typedLabel: Pair<String, String>? = null
        var currentError: CastUiError? = null
        var closed = false
        var pollRunnable: Runnable? = null
        // Round-19 M-7: generation of the live poll's read chain — bumped by
        // stopPolling() and captured by each tick. A result post or hang guard
        // whose generation is stale must do nothing: a corpse read that returns
        // after the watchdog escalated (or after a stop/restart) must not
        // resurrect the dead chain or double-schedule beside a new one.
        var pollGeneration = 0

        fun stopPolling() {
            pollRunnable?.let { mainHandler.removeCallbacks(it) }
            pollRunnable = null
            // Invalidate any in-flight read's result post and any armed hang
            // guard (round-19 M-7).
            pollGeneration++
        }

        /**
         * Saved-profile match for the active cast. Requires a non-blank stored fingerprint:
         * a legacy row with blank fingerprint/adapterKey must never blank-match an active
         * snapshot's blank fields, which would permanently suppress the save prompt for
         * a genuinely unsaved cast. A blank stored adapterKey still matches any active
         * key (legacy rows predate per-adapter identity).
         */
        fun isAlreadySaved(activeFingerprint: String, activeAdapterKey: String): Boolean =
            savedForSsid.any {
                it.deviceFingerprint.isNotBlank() &&
                    it.deviceFingerprint == activeFingerprint &&
                    (it.adapterKey.isBlank() || it.adapterKey == activeAdapterKey)
            }

        /**
         * Shared card for every needs-permission dead end: a retry without the grant
         * loops forever, so route to the app instead of the generic "Retry" dead-end.
         * Used for the provider's needs_permission failure AND for a broken/failed
         * consent trampoline launch (both must never fall into the live poll).
         */
        fun permissionRequiredError() = CastUiError(
            code = "PERMISSION_REQUIRED",
            title = "Projection Permission Needed",
            explanation = "EntropicCast needs its projection permission granted once before mirroring can start.",
            fixAction = EntropicCastBridge.FIX_OPEN_APP,
            fixLabel = "Open EntropicCast"
        )

        fun makeActionBtn(label: String, primary: Boolean, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", if (primary) Typeface.BOLD else Typeface.NORMAL)
                // Derive primary-button contrast from the accent so custom light accents
                // can't produce washed-out white-on-pale text.
                setTextColor(
                    if (primary) {
                        if (isLightColor(accentCol)) DatumTokens.GROUND else Color.WHITE
                    } else inkCol
                )
                gravity = Gravity.CENTER
                setPadding(context.dp(12), context.dp(7), context.dp(12), context.dp(7))
                background = DatumDrawables.flatPlate(
                    context = context,
                    bgColor = if (primary) accentCol else wellCol,
                    strokeColor = if (primary) accentCol else ruleCol,
                    strokeDp = DatumTokens.RULE_STROKE_DP,
                    radiusDp = DatumTokens.RADIUS_BUTTON_DP
                )
                setOnClickListener { onClick() }
            }

        lateinit var render: () -> Unit
        lateinit var runWifiCheck: () -> Unit
        lateinit var runScan: () -> Unit
        lateinit var runSolve: (hostIp: String, airPlayPort: Int) -> Unit

        /**
         * Round-20 M-2: the hang escalation for the flow's non-poll reads (entry
         * Wi-Fi check, scan, solve). Round-19 M-7 armed a hang guard around the
         * POLL reads only; these three dispatches had no active protection — the
         * R10 poison budgets guarding them fire only from a LATER bgExecute's
         * lazy pre-check, and the CHECKING_WIFI/SCANNING/SOLVING states render
         * no button that dispatches anything, so a wedged provider meant
         * "Checking Wi-Fi connection…" (or the scan/solve spinner) forever with
         * the honest card never shown. stopPolling's generation bump drops the
         * hung read's late result post should its binder call ever return;
         * swapPoisonedExecutor abandons the wedged executor (round-19 M-6
         * re-dispatches anything the drain recovers).
         */
        fun escalateHungRead() {
            currentError = CastUiError(
                code = "BRIDGE_UNAVAILABLE",
                title = "EntropicCast Unavailable",
                explanation = "EntropicCast did not respond. Open the app or retry in a moment.",
                fixAction = EntropicCastBridge.FIX_OPEN_APP,
                fixLabel = "Open EntropicCast"
            )
            currentStep = Step.ERROR
            stopPolling()
            swapPoisonedExecutor()
            render()
        }

        fun startLivePoll() {
            stopPolling()
            // Round-18 M-2: a fresh live session starts a fresh read-failure budget —
            // an escalated poll must not insta-escalate the next one's first hiccup.
            pollReadFails = 0
            val tick = object : Runnable {
                override fun run() {
                    if (closed) return
                    // Round-19 M-7: the tick used to reschedule ONLY inside the
                    // read's own result post — a probeSnapshot that never returned
                    // (wedged provider thread) never posted, the chain died, and
                    // pollReadFails was never incremented: M-2's escalation counts
                    // only RETURNED failures. The popover sat frozen on
                    // "Live • label" (or the Save prompt) with no error card and no
                    // timer, and the L-5 poison watchdog could not help either —
                    // its swap needs a new bgExecute call, and Step.CASTING's only
                    // button ("Stop Cast") never makes one. Arm a main-thread hang
                    // watchdog around every read: it fires at the read's own poison
                    // line (POISON_MS) and escalates even when the read never
                    // comes back.
                    val gen = ++pollGeneration
                    val hangGuard = Runnable {
                        if (closed || gen != pollGeneration) return@Runnable
                        currentError = CastUiError(
                            code = "BRIDGE_UNAVAILABLE",
                            title = "EntropicCast Unavailable",
                            explanation = "EntropicCast did not respond. Open the app or retry in a moment.",
                            fixAction = EntropicCastBridge.FIX_OPEN_APP,
                            fixLabel = "Open EntropicCast"
                        )
                        currentStep = Step.ERROR
                        // stopPolling bumps the generation, so the corpse read's
                        // late result post (should its binder call ever return)
                        // is dropped instead of resurrecting the chain.
                        stopPolling()
                        // Abandon the wedged executor — the corpse read still
                        // holds it, and without a swap every later cast action
                        // queues behind it forever (round-19 M-6 re-dispatches
                        // anything the drain recovers).
                        swapPoisonedExecutor()
                        render()
                    }
                    mainHandler.postDelayed(hangGuard, POISON_MS)
                    bgExecute {
                        val snap = EntropicCastBridge.probeSnapshot(context)
                        mainHandler.post {
                            if (closed) return@post
                            // Round-19 M-7: a superseded tick (hang guard fired,
                            // or the poll was stopped/restarted while this read
                            // was in flight) — drop the late result.
                            if (gen != pollGeneration) return@post
                            mainHandler.removeCallbacks(hangGuard)
                            // Round-13 L-5: transient provider read failure — the state is
                            // UNKNOWN, not IDLE. Keep the current step (no blocked/idle
                            // transitions, no scan restart on a possibly-live session)
                            // and retry on the next tick.
                            // Round-18 M-2: but only three times — round-17 M-7 bounded
                            // runWifiCheck's entry loop and missed this sibling path: a
                            // provider that dies mid-session left the poll retrying
                            // silently forever, keeping "Live • label" (or a Save prompt
                            // for a dead session) frozen with a binder attempt every
                            // 900ms. Escalate to the same honest bridge-unavailable
                            // card after the third failed read.
                            if (snap.readFailed) {
                                pollReadFails++
                                if (pollReadFails >= 3) {
                                    currentError = CastUiError(
                                        code = "BRIDGE_UNAVAILABLE",
                                        title = "EntropicCast Unavailable",
                                        explanation = "EntropicCast did not respond. Open the app or retry in a moment.",
                                        fixAction = EntropicCastBridge.FIX_OPEN_APP,
                                        fixLabel = "Open EntropicCast"
                                    )
                                    currentStep = Step.ERROR
                                    stopPolling()
                                    render()
                                    return@post
                                }
                                mainHandler.postDelayed(this, 900L)
                                return@post
                            }
                            pollReadFails = 0
                            if (snap.isBlocked) {
                                currentError = CastUiError(
                                    code = snap.errorCode.ifBlank { "CAST_ERROR" },
                                    title = snap.errorTitle.ifBlank { "Cast Stopped" },
                                    explanation = snap.errorExplanation.ifBlank {
                                        "The display stopped receiving the stream."
                                    },
                                    fixAction = snap.errorFixAction.ifBlank { EntropicCastBridge.FIX_RETRY },
                                    fixLabel = snap.errorFixLabel.ifBlank { "Retry" }
                                )
                                currentStep = Step.ERROR
                                stopPolling()
                                render()
                                return@post
                            }
                            if (snap.isLive && snap.verifiedLive && currentStep == Step.CASTING) {
                                // Round-15 R3: never flip CASTING→ASK_SAVE on an UNKNOWN
                                // save-state (checkWifi call failed at entry and retries
                                // exhausted): isAlreadySaved on a stale/empty list would
                                // re-prompt Save for an already-saved cast.
                                val alreadySaved = !saveStateKnown ||
                                    isAlreadySaved(snap.activeFingerprint, snap.activeAdapterKey)
                                if (!alreadySaved) {
                                    currentStep = Step.ASK_SAVE
                                    // Round-14 H-1 (fixing round-13 L-4, which removed the old
                                    // stopPolling() but kept the early return — so the poll STILL
                                    // died at the save prompt and the guards below were dead code).
                                    // Render the prompt but FALL THROUGH to the reschedule tail:
                                    // the blocked branch above and the IDLE restart below must
                                    // keep firing from ASK_SAVE, or a stream dying behind the
                                    // prompt leaves "Connected • label" frozen with no ERROR
                                    // transition and lets Save Cast write a dead session's row.
                                    render()
                                }
                            }
                            if (snap.phase == EntropicCastBridge.PHASE_IDLE &&
                                (currentStep == Step.CASTING || currentStep == Step.ASK_SAVE)
                            ) {
                                // L-4 twin: a stream that ended while the save prompt was
                                // showing restarts the flow instead of idling stale.
                                runWifiCheck()
                                return@post
                            }
                            mainHandler.postDelayed(this, 900L)
                        }
                    }
                }
            }
            pollRunnable = tick
            mainHandler.postDelayed(tick, 900L)
        }

        fun applyFixAction(action: String) {
            when (action) {
                EntropicCastBridge.FIX_OPEN_WIFI -> {
                    DesktopPopovers.dismiss()
                    hardware.openInternetPanel()
                }
                EntropicCastBridge.FIX_DISABLE_VPN -> {
                    DesktopPopovers.dismiss()
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }.onFailure { hardware.openInternetPanel() }
                }
                EntropicCastBridge.FIX_OPEN_APP -> {
                    DesktopPopovers.dismiss()
                    // Round-17 M-7: openPicker returns false when EntropicCast is
                    // missing or cannot handle the intent (uninstalled mid-flow,
                    // picker activity disabled) — honor the documented fallback
                    // instead of a silent no-op button on the error card.
                    if (!EntropicCastBridge.openPicker(context)) {
                        hardware.openCastSettings()
                    }
                }
                else -> runWifiCheck()
            }
        }

        runSolve = { hostIp, airPlayPort ->
            currentStep = Step.SOLVING
            currentError = null
            render()
            // R10: the solve call gets the provider's 60 s probe_and_solve wall —
            // see SOLVE_POISON_MS. Round-20 M-2: the same line now also arms an
            // ACTIVE main-thread hang guard (the budget alone only ever fired
            // lazily, from a later dispatch that these button-less spinner
            // states never make).
            val gen = ++pollGeneration
            val hangGuard = Runnable {
                if (closed || gen != pollGeneration) return@Runnable
                escalateHungRead()
            }
            mainHandler.postDelayed(hangGuard, SOLVE_POISON_MS)
            bgExecute(SOLVE_POISON_MS) {
                val res = EntropicCastBridge.probeAndSolve(context, hostIp, airPlayPort)
                mainHandler.post {
                    if (closed) return@post
                    if (gen != pollGeneration) return@post
                    mainHandler.removeCallbacks(hangGuard)
                    if (res.ok && res.winner != null) {
                        winner = res.winner
                        if (res.ssid.isNotBlank()) currentSsid = res.ssid
                        // Reuse a label the user typed for this same display earlier in the
                        // session instead of discarding it on every Back -> re-solve round trip.
                        pendingLabel = typedLabel
                            ?.takeIf { (it.first == hostIp || it.first == res.winner.targetHost) && it.second.isNotBlank() }
                            ?.second
                            ?: res.winner.savedLabel.ifBlank { res.winner.label }
                        currentStep = Step.READY_TO_CAST
                    } else {
                        currentError = res.error ?: CastUiError(
                            code = "SOLVE_FAILED",
                            title = "Could Not Prepare Link",
                            explanation = "EntropicCast could not find a working link for this display.",
                            fixAction = EntropicCastBridge.FIX_RETRY,
                            fixLabel = "Retry"
                        )
                        currentStep = Step.ERROR
                    }
                    render()
                }
            }
        }

        runScan = {
            currentStep = Step.SCANNING
            currentError = null
            render()
            // R10: the scan call gets the provider's nsdMs + 30 s latch wall —
            // see SCAN_POISON_MS. Round-20 M-2: active hang guard at the same
            // line (see runSolve above).
            val gen = ++pollGeneration
            val hangGuard = Runnable {
                if (closed || gen != pollGeneration) return@Runnable
                escalateHungRead()
            }
            mainHandler.postDelayed(hangGuard, SCAN_POISON_MS)
            bgExecute(SCAN_POISON_MS) {
                val res = EntropicCastBridge.scanDevices(context)
                mainHandler.post {
                    if (closed) return@post
                    if (gen != pollGeneration) return@post
                    mainHandler.removeCallbacks(hangGuard)
                    if (res.ssid.isNotBlank()) currentSsid = res.ssid
                    devices = res.devices
                    savedForSsid = res.savedCasts
                    // Round-15 R3: an ANSWERED scan (devices came back, or no error at
                    // all — the failed-call fallback has both empty devices and an
                    // error, and lands on ERROR below where no ASK_SAVE can be reached)
                    // makes its savedCasts authoritative for the save-state.
                    if (devices.isNotEmpty() || res.error == null) saveStateKnown = true
                    // Round-13 L-3: an error surfaced ONLY when the device list was empty
                    // was silently dropped when devices came back with it — a partial
                    // scan failure auto-advanced into solving with zero indication.
                    if (res.error != null) currentError = res.error
                    if (devices.isEmpty() && res.error != null) {
                        currentStep = Step.ERROR
                        render()
                    } else if (devices.size == 1 && res.error == null) {
                        // Step 3.1 -> 3.2: auto-advance when a single display is discovered
                        // (never past a reported scan error — the list shows it first)
                        val d = devices.first()
                        runSolve(d.ip, d.airPlayPort)
                    } else {
                        currentStep = Step.DEVICE_LIST
                        render()
                    }
                }
            }
        }

        runWifiCheck = {
            currentStep = Step.CHECKING_WIFI
            currentError = null
            render()
            // Round-20 M-2: the ENTRY read gets an active hang guard at its own
            // poison line (round-19 M-7 armed one only around the poll reads —
            // without this, a wedged provider left "Checking Wi-Fi connection…"
            // forever, because the M-7 escalation counts only RETURNED failures
            // and this state renders no button that dispatches anything).
            val gen = ++pollGeneration
            val hangGuard = Runnable {
                if (closed || gen != pollGeneration) return@Runnable
                escalateHungRead()
            }
            mainHandler.postDelayed(hangGuard, POISON_MS)
            bgExecute {
                val snap = EntropicCastBridge.probeSnapshot(context)
                // Round-13 L-5: transient read failure — state unknown. Neither claim a
                // live session nor restart the scan (the synthetic IDLE used to do both);
                // stay on "Checking…" and retry the check shortly.
                // Round-17 M-7: but only three times — a genuinely dead/restart-
                // looping provider never recovers, and the unbounded loop left the
                // dropdown stuck on "Checking Wi-Fi connection…" forever while the
                // P8 fault card (which needs a successful query to reach checkWifi)
                // stayed unreachable. Escalate to that same honest card after the
                // third failed read.
                if (snap.readFailed) {
                    readFailRetries++
                    mainHandler.post {
                        if (closed) return@post
                        if (gen != pollGeneration) return@post
                        mainHandler.removeCallbacks(hangGuard)
                        if (readFailRetries >= 3) {
                            currentError = CastUiError(
                                code = "BRIDGE_UNAVAILABLE",
                                title = "EntropicCast Unavailable",
                                explanation = "EntropicCast did not respond. Open the app or retry in a moment.",
                                fixAction = EntropicCastBridge.FIX_OPEN_APP,
                                fixLabel = "Open EntropicCast"
                            )
                            currentStep = Step.ERROR
                            render()
                        } else {
                            mainHandler.postDelayed({ if (!closed) runWifiCheck() }, 1200L)
                        }
                    }
                    return@bgExecute
                }
                readFailRetries = 0
                // PAUSED counts as active too: the rail renders "Cast · X (Paused)" with a
                // Stop for those sessions, so a dropdown reopen must land in the
                // live-session view — not skip to a fresh scan and risk issuing a second
                // startCast on top of the retained session.
                if (snap.isActive) {
                    // Saved profiles for the dedup below are otherwise only populated on
                    // the scan/checkWifi paths; without them a reopen during a verified
                    // cast re-prompts "Save this Cast?" every time (and a second Save Cast
                    // writes a duplicate profile).
                    val wifi = EntropicCastBridge.checkWifi(context)
                    mainHandler.post {
                        if (closed) return@post
                        if (gen != pollGeneration) return@post
                        mainHandler.removeCallbacks(hangGuard)
                        // Round-15 R3: round-14 L-8 preserved the PREVIOUS list on a
                        // failed call — which is empty on FIRST entry, so a transient
                        // checkWifi failure re-prompted Save for a session the user had
                        // already saved (a second Save writes a duplicate profile row).
                        // A failed CALL means the save-state is UNKNOWN: retry the check
                        // instead of proceeding. A provider-ANSWERED soft error
                        // (callFailed=false, e.g. VPN active alongside a valid
                        // saved_casts_json) proceeds below and its saves ARE adopted —
                        // the old error==null gate wrongly discarded them.
                        if (wifi.callFailed && checkWifiRetries < 3) {
                            checkWifiRetries++
                            mainHandler.postDelayed({ if (!closed) runWifiCheck() }, 1200L)
                            return@post
                        }
                        if (wifi.callFailed) {
                            // Retries exhausted (provider down for good): degrade to the
                            // live-session view WITHOUT the save prompt — saveStateKnown
                            // stays false, so the poll below never flips an unknown
                            // save-state into ASK_SAVE either. Not prompting is the safe
                            // side: a missed prompt self-heals on the next good checkWifi;
                            // a duplicate profile row does not.
                            pendingLabel = snap.activeShortLabel.ifBlank { snap.targetName }
                            currentStep = Step.CASTING
                            render()
                            startLivePoll()
                            return@post
                        }
                        checkWifiRetries = 0
                        currentSsid = snap.activeSsid.ifBlank { wifi.ssid }
                        // checkWifi returns saves for the CURRENT network; when the cast
                        // is running on a different SSID (network switched mid-cast),
                        // only rows for the ACTIVE SSID are relevant to the dedup.
                        savedForSsid = wifi.savedCasts.filter {
                            it.ssid.isBlank() || it.ssid == currentSsid
                        }
                        saveStateKnown = true
                        pendingLabel = snap.activeShortLabel.ifBlank { snap.targetName }
                        currentStep = if (
                            snap.isLive && snap.verifiedLive &&
                            !isAlreadySaved(snap.activeFingerprint, snap.activeAdapterKey)
                        ) Step.ASK_SAVE else Step.CASTING
                        render()
                        // Round-14 H-1 twin: a reopen that lands directly on an unsaved
                        // live session (ASK_SAVE) starts the poll too — the old CASTING-only
                        // gate left that entry path with no poll at all.
                        if (currentStep == Step.CASTING || currentStep == Step.ASK_SAVE) startLivePoll()
                    }
                    return@bgExecute
                }
                val wifi = EntropicCastBridge.checkWifi(context)
                mainHandler.post {
                    if (closed) return@post
                    if (gen != pollGeneration) return@post
                    mainHandler.removeCallbacks(hangGuard)
                    // Round-15 P8: the round-14 guard made BRIDGE_UNAVAILABLE sets
                    // connected=false, so a dead/restarting provider rendered as
                    // "Wi-Fi disconnected" with an Open Wi-Fi button — a misleading
                    // diagnosis and a dead button for a provider problem. Surface the
                    // real fault instead: the bridge's error carries the honest
                    // "EntropicCast did not respond" card with an Open EntropicCast fix.
                    if (wifi.callFailed) {
                        currentError = wifi.error
                        currentStep = Step.ERROR
                        render()
                        return@post
                    }
                    currentSsid = wifi.ssid
                    savedForSsid = wifi.savedCasts
                    saveStateKnown = true
                    if (!wifi.connected) {
                        currentStep = Step.WIFI_REQUIRED
                        render()
                    } else {
                        runScan()
                    }
                }
            }
        }

        // Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, context.dp(8))
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "EntropicCast"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(inkCol)
        })
        val subtitleView = TextView(context).apply {
            text = "Checking link…"
            textSize = 11f
            setTextColor(mutedCol)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleCol.addView(subtitleView)
        header.addView(titleCol)
        header.addView(makeActionBtn("Full App", primary = false) {
            DesktopPopovers.dismiss()
            // Round-18 L-4: honor openPicker()'s boolean — the exact silent-no-op the
            // round-17 M-7 fix eliminated at the FIX_OPEN_APP site, left unfixed
            // here: a picker that cannot open now falls back to Android Cast settings.
            if (!EntropicCastBridge.openPicker(context)) {
                hardware.openCastSettings()
            }
        })
        root.addView(header)

        // Hairline divider
        root.addView(View(context).apply {
            setBackgroundColor(ruleCol)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1)
            ).apply { bottomMargin = context.dp(10) }
        })

        root.addView(body)

        render = {
            body.removeAllViews()
            subtitleView.text = when (currentStep) {
                Step.CHECKING_WIFI -> "Checking Wi-Fi…"
                Step.WIFI_REQUIRED -> "Wi-Fi disconnected"
                Step.SCANNING -> if (currentSsid.isNotBlank()) "Scanning $currentSsid…" else "Scanning Wi-Fi…"
                Step.DEVICE_LIST -> if (currentSsid.isNotBlank()) "$currentSsid • ${devices.size} found" else "${devices.size} found"
                Step.SOLVING -> "Solving best link…"
                Step.READY_TO_CAST -> "Ready to cast"
                Step.CASTING -> "Live • $pendingLabel"
                Step.ASK_SAVE -> "Connected • $pendingLabel"
                Step.ERROR -> currentError?.title ?: "Cast issue"
            }
            subtitleView.setTextColor(
                when (currentStep) {
                    Step.CASTING, Step.ASK_SAVE -> provenCol
                    Step.ERROR, Step.WIFI_REQUIRED -> stopCol
                    else -> mutedCol
                }
            )

            when (currentStep) {
                Step.CHECKING_WIFI, Step.SCANNING, Step.SOLVING -> {
                    val msg = when (currentStep) {
                        Step.CHECKING_WIFI -> "Checking Wi-Fi connection…"
                        Step.SCANNING -> "Probing nearby displays on Wi-Fi…"
                        else -> "Solving best link…"
                    }
                    body.addView(TextView(context).apply {
                        text = msg
                        textSize = 13f
                        setTextColor(inkCol)
                        setPadding(0, context.dp(8), 0, context.dp(10))
                    })
                }

                Step.WIFI_REQUIRED -> {
                    body.addView(TextView(context).apply {
                        text = "Connect to the same Wi-Fi network as your display to cast."
                        textSize = 12.5f
                        setTextColor(inkCol)
                        setPadding(0, context.dp(4), 0, context.dp(10))
                    })
                    body.addView(makeActionBtn("Open Wi-Fi", primary = true) {
                        applyFixAction(EntropicCastBridge.FIX_OPEN_WIFI)
                    })
                }

                Step.DEVICE_LIST -> {
                    // Round-13 L-3: partial-scan failures that still returned devices
                    // surface as a one-line caution above the list instead of vanishing.
                    currentError?.let { err ->
                        body.addView(TextView(context).apply {
                            text = "${err.title} — scan incomplete"
                            textSize = 10.5f
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                            setTextColor(stopCol)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setPadding(0, 0, 0, context.dp(6))
                        })
                    }
                    if (savedForSsid.isNotEmpty()) {
                        body.addView(TextView(context).apply {
                            text = "SAVED ON THIS WI-FI"
                            textSize = 10f
                            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                            setTextColor(mutedCol)
                            setPadding(0, 0, 0, context.dp(4))
                        })
                        savedForSsid.take(3).forEach { sp ->
                            val row = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                                background = DatumDrawables.flatPlate(
                                    context, wellCol, ruleCol, DatumTokens.RULE_STROKE_DP, DatumTokens.RADIUS_WELL_DP
                                )
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { bottomMargin = context.dp(6) }
                                setOnClickListener {
                                    // Legacy saved rows can lack a host_ip (the provider only
                                    // requires short_label); fall back to discovery instead of
                                    // rendering a dead interactive row.
                                    if (sp.hostIp.isNotBlank()) runSolve(sp.hostIp, 0) else runScan()
                                }
                            }
                            row.addView(TextView(context).apply {
                                text = sp.shortLabel
                                textSize = 13f
                                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                                setTextColor(inkCol)
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            })
                            row.addView(TextView(context).apply {
                                text = "Saved"
                                textSize = 10.5f
                                setTextColor(provenCol)
                            })
                            body.addView(row)
                        }
                    }

                    if (devices.isEmpty()) {
                        body.addView(TextView(context).apply {
                            text = "No displays found on this Wi-Fi network yet."
                            textSize = 12.5f
                            setTextColor(mutedCol)
                            setPadding(0, context.dp(6), 0, context.dp(10))
                        })
                    } else {
                        body.addView(TextView(context).apply {
                            text = "NEARBY DISPLAYS"
                            textSize = 10f
                            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                            setTextColor(mutedCol)
                            setPadding(0, context.dp(4), 0, context.dp(4))
                        })
                        devices.forEach { d ->
                            val row = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL
                                gravity = Gravity.CENTER_VERTICAL
                                setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                                background = DatumDrawables.hairlineBorder(
                                    context, Color.TRANSPARENT, bottom = true, ruleColor = ruleCol
                                )
                                setOnClickListener { runSolve(d.ip, d.airPlayPort) }
                            }
                            val col = LinearLayout(context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                            }
                            col.addView(TextView(context).apply {
                                text = d.name
                                textSize = 13f
                                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                                setTextColor(inkCol)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                            })
                            col.addView(TextView(context).apply {
                                text = d.services.joinToString(" · ").ifBlank { d.ip }
                                textSize = 10.5f
                                setTextColor(mutedCol)
                            })
                            row.addView(col)
                            if (d.warningBadge.isNotBlank()) {
                                row.addView(TextView(context).apply {
                                    text = d.warningBadge
                                    textSize = 10f
                                    setTextColor(stopCol)
                                })
                            }
                            body.addView(row)
                        }
                    }

                    body.addView(LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END
                        setPadding(0, context.dp(10), 0, 0)
                        addView(makeActionBtn("Rescan", primary = false) { runScan() })
                    })
                }

                Step.READY_TO_CAST -> {
                    val w = winner
                    if (w != null) {
                        val card = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                            background = DatumDrawables.flatPlate(
                                context, wellCol, ruleCol, DatumTokens.RULE_STROKE_DP, DatumTokens.RADIUS_WELL_DP
                            )
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { bottomMargin = context.dp(10) }
                        }
                        card.addView(TextView(context).apply {
                            text = w.rawLabel.ifBlank { w.targetHost }
                            textSize = 13.5f
                            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                            setTextColor(inkCol)
                        })
                        card.addView(TextView(context).apply {
                            text = listOfNotNull(
                                w.deliveryTier.takeIf { it.isNotBlank() },
                                w.latencyClass.takeIf { it.isNotBlank() },
                                if (w.isHardwareDecoded) "HW" else null
                            ).joinToString(" · ").ifBlank { w.summary }
                            textSize = 11f
                            setTextColor(provenCol)
                        })
                        body.addView(card)

                        body.addView(TextView(context).apply {
                            text = "SHORT LABEL"
                            textSize = 10f
                            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                            setTextColor(mutedCol)
                            setPadding(0, 0, 0, context.dp(4))
                        })
                        val labelInput = EditText(context).apply {
                            setText(pendingLabel)
                            hint = "e.g. Living Room TV"
                            textSize = 13f
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
                            setTextColor(inkCol)
                            setHintTextColor(mutedCol)
                            isSingleLine = true
                            setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                            background = DatumDrawables.flatPlate(
                                context, wellCol, ruleCol, DatumTokens.RULE_STROKE_DP, DatumTokens.RADIUS_WELL_DP
                            )
                        }
                        body.addView(labelInput, LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = context.dp(10) })

                        val actions = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.END
                        }
                        actions.addView(makeActionBtn("Back", primary = false) {
                            val typed = labelInput.text?.toString()?.trim().orEmpty()
                            if (typed.isNotBlank()) typedLabel = w.targetHost to typed
                            runScan()
                        }.apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { marginEnd = context.dp(8) }
                        })
                        actions.addView(makeActionBtn("Cast", primary = true) {
                            val chosen = labelInput.text?.toString()?.trim().orEmpty()
                                .ifBlank { w.label }
                            pendingLabel = chosen
                            currentStep = Step.CASTING
                            render()
                            bgExecute {
                                val res = EntropicCastBridge.startCast(context, chosen)
                                mainHandler.post {
                                    if (closed) return@post
                                    if (!res.ok) {
                                        currentError = if (res.needsPermission) {
                                            // The provider's needs_permission failure: a retry
                                            // without the grant loops forever, so route to the
                                            // app instead of the generic "Retry" dead-end.
                                            permissionRequiredError()
                                        } else {
                                            res.error ?: CastUiError(
                                                code = "START_FAILED",
                                                title = "Could Not Start Cast",
                                                explanation = "Unable to begin casting to this display.",
                                                fixAction = EntropicCastBridge.FIX_RETRY,
                                                fixLabel = "Retry"
                                            )
                                        }
                                        currentStep = Step.ERROR
                                        render()
                                    } else {
                                        if (res.needsPermission) {
                                            // EntropicCast P-2 contract: start_cast returned
                                            // ok=true with a permission_pending_intent — the
                                            // stream is queued behind a first-time consent
                                            // prompt that this foreground session must
                                            // launch. Without this, a first-time headless
                                            // cast would sit in Step.CASTING forever with no
                                            // way for the user to grant. The live poll below
                                            // then tracks the outcome (grant → casting,
                                            // deny → provider error phase).
                                            val pi = res.permissionPendingIntent
                                            if (pi == null) {
                                                // Broken contract: needs_permission without a
                                                // consent PendingIntent. Never fall into the
                                                // live poll — it would wait forever on a
                                                // prompt that can never appear.
                                                currentError = permissionRequiredError()
                                                currentStep = Step.ERROR
                                                render()
                                            } else {
                                                // Android 14+ (targetSdk 36): a foreground app
                                                // launching a PendingIntent minted by another
                                                // package (EntropicCast) must opt in to the
                                                // background activity start via ActivityOptions,
                                                // or the OS can silently block the consent
                                                // trampoline while the dropdown polls forever.
                                                val launched = runCatching {
                                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                                        // API 34-36 BAL opt-in: MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                                                        // (= 1, verified against android-36/android.jar) is the only
                                                        // opt-in spanning all three levels — the API-36 android.jar
                                                        // flags it @Deprecated in favor of an API-36-only boolean
                                                        // setter that is itself flagged there.
                                                        @Suppress("DEPRECATION")
                                                        val balAllowed =
                                                            ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                                                        val options = ActivityOptions.makeBasic()
                                                        options.setPendingIntentBackgroundActivityStartMode(balAllowed)
                                                        context.startIntentSender(
                                                            pi.intentSender, null, 0, 0, 0, options.toBundle()
                                                        )
                                                    } else {
                                                        context.startIntentSender(pi.intentSender, null, 0, 0, 0)
                                                    }
                                                }
                                                if (launched.isFailure) {
                                                    // Trampoline launch failed: without this
                                                    // fallback the dead poll below never resolves.
                                                    currentError = permissionRequiredError()
                                                    currentStep = Step.ERROR
                                                    render()
                                                } else {
                                                    startLivePoll()
                                                }
                                            }
                                        } else {
                                            startLivePoll()
                                        }
                                    }
                                }
                            }
                        })
                        body.addView(actions)
                    }
                }

                Step.CASTING -> {
                    body.addView(TextView(context).apply {
                        text = "Verifying active transmission to $pendingLabel…"
                        textSize = 12.5f
                        setTextColor(inkCol)
                        setPadding(0, context.dp(4), 0, context.dp(10))
                    })
                    body.addView(makeActionBtn("Stop Cast", primary = false) {
                        stopPolling()
                        EntropicCastBridge.stopActiveCast(context)
                        DesktopPopovers.dismiss()
                    })
                }

                Step.ASK_SAVE -> {
                    body.addView(TextView(context).apply {
                        text = "Transmission verified! Save this Cast for $currentSsid?"
                        textSize = 12.5f
                        setTextColor(inkCol)
                        setPadding(0, context.dp(4), 0, context.dp(10))
                    })
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.END
                    }
                    row.addView(makeActionBtn("Stop", primary = false) {
                        stopPolling()
                        EntropicCastBridge.stopActiveCast(context)
                        DesktopPopovers.dismiss()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = context.dp(8) }
                    })
                    row.addView(makeActionBtn("Not Now", primary = false) {
                        DesktopPopovers.dismiss()
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { marginEnd = context.dp(8) }
                    })
                    row.addView(makeActionBtn("Save Cast", primary = true) {
                        val snap = EntropicCastBridge.latestSnapshot
                        val w = winner
                        val ssid = currentSsid.ifBlank { snap.activeSsid }
                        val fp = w?.fingerprint?.ifBlank { null } ?: snap.activeFingerprint
                        val key = w?.adapterKey?.ifBlank { null } ?: snap.activeAdapterKey
                        val host = w?.targetHost?.ifBlank { null } ?: snap.activeHostIp
                        val label = pendingLabel.ifBlank { snap.activeShortLabel.ifBlank { snap.targetName } }
                        bgExecute {
                            val ok = EntropicCastBridge.saveCast(context, ssid, fp, key, label, host)
                            mainHandler.post {
                                if (!closed) {
                                    Toast.makeText(
                                        context,
                                        if (ok) "Saved \"$label\" for $ssid" else "Could not save Cast profile",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    DesktopPopovers.dismiss()
                                }
                            }
                        }
                    })
                    body.addView(row)
                }

                Step.ERROR -> {
                    val err = currentError
                    val overlay = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
                        background = DatumDrawables.flatPlate(
                            context, wellCol, stopCol, DatumTokens.RULE_STROKE_DP, DatumTokens.RADIUS_WELL_DP
                        )
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = context.dp(10) }
                    }
                    overlay.addView(TextView(context).apply {
                        text = err?.title ?: "Cast Issue"
                        textSize = 13.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                        setTextColor(stopCol)
                    })
                    overlay.addView(TextView(context).apply {
                        text = err?.explanation.orEmpty().ifBlank { "Something interrupted casting." }
                        textSize = 12f
                        setTextColor(inkCol)
                        setPadding(0, context.dp(4), 0, context.dp(10))
                    })
                    overlay.addView(makeActionBtn(err?.fixLabel ?: "Retry", primary = true) {
                        applyFixAction(err?.fixAction ?: EntropicCastBridge.FIX_RETRY)
                    })
                    body.addView(overlay)
                }
            }
        }

        render()
        val popup = DesktopPopovers.showAnchored(context, anchorRoot, anchorView, theme, widthDp = 320, content = root)
        popup.setOnDismissListener {
            closed = true
            stopPolling()
        }
        runWifiCheck()
    }
}
