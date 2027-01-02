package com.entropic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Flat matte DATUM App Drawer sheet welded directly above Band 3.
 *
 * Design principles:
 * - Compact anchored floating popup (NEVER a full-screen mobile overlay).
 * - Two switchable desktop paradigms persisted in `LayoutState.appDrawerStyle`:
 *   1. `START_MENU`  — Windows-style 2-pane split (Pinned/Recent/Quick Places + App Grid)
 *   2. `UBUNTU_GRID` — Modern Ubuntu App Collection (wide visual icon grid + category pills)
 * - Coexistence-aware: surfaces a live EntropicLinux Systems bar with 1-click distro launch &
 *   live running indicators ONLY when `com.entropic.linux` is installed.
 * - Reactive: refreshes live in-place whenever `appCatalogVersion` or `entropicDistroSignature` updates.
 */
class AppDrawerOverlay(
    context: Context,
    private val store: EntropicStore,
    private val hardware: HardwareBridge,
    private val onOpenSettings: () -> Unit,
    private val onOpenThemeStudio: () -> Unit,
    private val onOpenAudioWizard: () -> Unit
) : FrameLayout(context) {

    var isOpen: Boolean = false
        private set

    private var currentQuery: String = ""
    private var selectedCategory: String = CAT_ALL
    private var lastPopupDataSig: String = ""

    // Round-13 M-1/M-3: measured Band-2-local rect of the active dock (pushed from
    // MainActivity.syncGeometryOverlays). LEFT/RIGHT docks are floating columns the
    // sheet must clear instead of covering; the rect feeds the horizontal insets so
    // the popup welds to the vertical dock's inner edge exactly like the bottom case
    // welds above the band-3 strip.
    private var dockRectBand: Rect? = null

    private val backdropScrim = View(context).apply {
        visibility = GONE
        setBackgroundColor(Color.argb(48, 0, 0, 0))
        setOnClickListener { close() }
        // Round-13 L-1: secondary-button presses on the dimmed backdrop must not
        // bubble unconsumed to rootFrame's desktop-canvas menu (which opened the
        // wallpaper context menu OVER the still-open drawer). A right-click on the
        // scrim is an outside interaction — treat it exactly like the tap that
        // dismisses: close.
        setOnGenericMotionListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                e.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                close()
                true
            } else {
                false
            }
        }
    }

    private val popupCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        isClickable = true
        isFocusable = true
        elevation = 0f
        // Round-13 L-1: chrome-only secondary presses (header, footer, padding) are
        // consumed here so they never reach rootFrame's canvas-menu listener; entry
        // rows keep their own attachDesktopContextMenu handlers (child listeners run
        // first and consume there).
        setOnGenericMotionListener { _, e ->
            e.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                e.actionButton == MotionEvent.BUTTON_SECONDARY
        }
    }

    // Persistent popup search input so typing never loses focus during reactive updates
    private var activeSearchInput: EditText? = null
    private var activeBodySlot: LinearLayout? = null
    private var activeLinuxSlot: LinearLayout? = null
    private var activeCatsSlot: LinearLayout? = null
    private var activeCountLabel: TextView? = null

    init {
        clipChildren = false
        clipToPadding = false
        isClickable = false
        isFocusable = false

        addView(backdropScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(popupCard, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.LEFT)) // L-4: absolute physical
    }

    fun open() {
        if (!store.layout.appDrawerEnabled) return
        DesktopContextMenu.dismiss()
        DesktopPopovers.dismiss()
        isOpen = true
        backdropScrim.visibility = VISIBLE
        popupCard.visibility = VISIBLE
        buildPopupChrome()
        populateDynamicContent()
        lastPopupDataSig = computePopupDataSig()

        popupCard.alpha = 0f
        popupCard.translationY = context.dpF(18f)
        popupCard.animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(145L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun computePopupDataSig(): String {
        val ls = store.layout
        val th = store.theme
        val rt = store.runtime
        // Round-13 M-3: dockEnabled/dockPosition/geometry belong in the re-render
        // signature — toggleDockPin force-re-enables the dock while the drawer is open
        // (right-click → "Pin to Dock" with the dock hidden), and the sheet kept its
        // stale zero bottomMargin over the freshly re-appeared band-3 strip until
        // close/reopen. Insets are included so measured-rect updates (icon count
        // changes while open) re-anchor too.
        val dm = context.resources.displayMetrics
        val ins = computeDockInsets(if (width > 0) width else dm.widthPixels)
        // Round-14 M-1/L-5: the third inset (band-3 strip height) and the active profile
        // are members — a BOTTOM dock re-enabled mid-open and a Phone↔TV auto-switch
        // both re-anchor the open sheet instead of keeping stale chrome.
        // Round-15 P7: the viewport dims + density are members too — an open sheet
        // re-anchors across a display/density change (HDMI/cast swap, fold; the
        // activity handles those configChanges in place) instead of keeping stale
        // chrome until a close/reopen.
        // Round-20 L-6: textMuted joins the members — the category pills,
        // quick-place rows, and section headers derive from it, and a
        // textMuted-only edit changed no drawer member at all.
        return "${th.surfaceBg}|${th.canvasBg}|${th.capsuleBg}|${th.accent}|${th.border}|${th.textPrimary}|${th.textMuted}|" +
            "${ls.appDrawerStyle.name}|${ls.dockPackages.joinToString(",")}|" +
            "${ls.dockEnabled}|${ls.dockPosition.name}|${ls.activeProfile.name}|" +
            "${ins.first}|${ins.second}|${ins.third}|" +
            "${width}|${height}|${dm.densityDpi}|" +
            "${rt.appCatalogVersion}|${rt.entropicDistroSignature}|${rt.entropicLinuxInstalled}|${rt.touchEditMode}"
    }

    /**
     * Round-13 M-1 / Round-14 M-1+M-2+L-5: physical insets the sheet must clear around
     * the active dock — (left, right, bottom).
     * - BOTTOM returns the profile-aware band-3 strip height, so the chrome tag changes
     *   when the dock is re-enabled mid-open (round-13 M-3's own headline case, which the
     *   insets-only tag missed) AND on a Phone↔TV auto-switch while open (L-5).
     * - LEFT/RIGHT derive the PHYSICAL side from the measured rect itself — the logical
     *   dockPosition mirrors under RTL (bodyContainer mirrors child order; see
     *   MainActivity's dock-hover-label comment), so mapping LEFT→left-inset covered the
     *   dock instead of clearing it in RTL locales. Pre-layout fallback mirrors the
     *   logical side per layoutDirection.
     */
    private fun computeDockInsets(availW: Int): Triple<Int, Int, Int> {
        val ls = store.layout
        if (!ls.dockEnabled) return Triple(0, 0, 0)
        if (ls.dockPosition == DockPosition.BOTTOM) {
            val dockH = context.dp(
                if (ls.activeProfile == ScaleProfileMode.TV) DatumTokens.DOCK_HEIGHT_TV_DP
                else DatumTokens.DOCK_HEIGHT_PHONE_DP
            )
            return Triple(0, 0, dockH)
        }
        // Vertical FloatingDockView column: padH = (dockPaddingDp * 0.85) ≥ 6dp each
        // side (see FloatingDockView) around a dockIconDp icon — estimate adds the
        // hairline stroke + one gap of headroom.
        val est = context.dp(ls.scales.dockIconDp) +
            2 * context.dp((ls.scales.dockPaddingDp * 0.85f).toInt().coerceAtLeast(6)) +
            context.dp(4)
        val rect = dockRectBand?.takeIf { it.width() > 0 }
        val physicallyLeft = if (rect != null) {
            rect.left < availW / 2
        } else {
            val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
            if (rtl) ls.dockPosition == DockPosition.RIGHT else ls.dockPosition == DockPosition.LEFT
        }
        return if (physicallyLeft) {
            Triple((rect?.right ?: est).coerceIn(0, availW / 2), 0, 0)
        } else {
            Triple(0, (rect?.let { availW - it.left } ?: est).coerceIn(0, availW / 2), 0)
        }
    }

    /** Measured dock rect (Band-2-local) from MainActivity; re-anchors an open sheet. */
    fun syncDockRect(rect: Rect?) {
        if (dockRectBand == rect) return
        dockRectBand = rect
        if (!isOpen) return
        val sig = computePopupDataSig()
        if (sig != lastPopupDataSig) {
            lastPopupDataSig = sig
            val styleChanged = popupCard.tag != currentChromeTag()
            if (styleChanged) buildPopupChrome()
            populateDynamicContent()
        }
    }

    private fun currentChromeTag(): String {
        val ls = store.layout
        val th = store.theme
        val dm = context.resources.displayMetrics
        val ins = computeDockInsets(if (width > 0) width else dm.widthPixels)
        // Round-14 M-1/L-5: the bottom inset + profile are tag members so a dock
        // re-enabled mid-open or a TV auto-switch rebuilds the chrome's anchor.
        // Round-15 P7: densityDpi joins them — anchors/dp→px geometry re-derives on a
        // pure density change (same pixel dims) instead of staying stale.
        // Round-17 L-6: entropicLinuxInstalled gates the footer's Console link —
        // without it as a tag member, a peer (un)install mid-open refreshed the
        // strip (data signature) but left the footer's link stale in both
        // directions: missing after install, dead after uninstall.
        val elInstalled = store.runtime.entropicLinuxInstalled
        // Round-20 L-6: the chrome's plate/well/ink/secondary-ink colors derive
        // from canvasBg POLARITY and textPrimary/textMuted/border (via
        // DatumTokens' paper palette), but the tag carried only surfaceBg and
        // accent of the theme — a canvasBg-only edit (round-19 M-2's class) or a
        // textPrimary/border edit refreshed the DATA pane while the card kept its
        // old plate/well/search-well until close/reopen.
        return "${ls.appDrawerStyle.name}|${th.surfaceBg}|${th.capsuleBg}|${th.accent}|" +
            "${th.canvasBg}|${th.border}|${th.textPrimary}|${th.textMuted}|" +
            "${ls.activeProfile.name}|${ins.first}|${ins.second}|${ins.third}|" +
            "${width}|${height}|${dm.densityDpi}|$elInstalled"
    }

    // Round-15 P7: an open sheet re-anchors in the frame its own size changes —
    // SearchCapsuleOverlay's onSizeChanged pattern. Without this, a display/density
    // change (HDMI/cast swap, fold — all handled in place via configChanges) kept
    // the stale sheet until the next store tick or a close/reopen.
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (!isOpen || w == oldw && h == oldh) return
        val sig = computePopupDataSig()
        if (sig != lastPopupDataSig) {
            lastPopupDataSig = sig
            if (popupCard.tag != currentChromeTag()) buildPopupChrome()
            populateDynamicContent()
        }
    }

    fun close() {
        if (!isOpen) return
        isOpen = false
        popupCard.animate().cancel()
        hideKeyboard()
        // Round-15 R4: hiding the PARENT card does not clear a child's focus (only a
        // view's own visibility change clears its own focus) — the old EditText stayed
        // focused inside the GONE card, so round-14 L-6's capture at the next open()
        // read the surviving hasFocus() and re-focused + IME-summoned the fresh field
        // with no user action. Clear the focus here so the reopen capture starts clean.
        activeSearchInput?.clearFocus()
        backdropScrim.visibility = GONE
        popupCard.visibility = GONE
    }

    fun toggle() {
        if (isOpen) close() else open()
    }

    fun syncWithState() {
        val ls = store.layout

        // Unified Band 3 dock strip owns the Apps trigger; never float a second corner button
        if (!ls.appDrawerEnabled) {
            if (isOpen) close()
            return
        }

        if (isOpen) {
            val popupSig = computePopupDataSig()
            if (popupSig != lastPopupDataSig) {
                lastPopupDataSig = popupSig
                // Round-13 M-3: the chrome tag carries the dock geometry too, so a
                // store-side dock change (re-enable/position/margin) rebuilds the
                // chrome's anchor — not just its content.
                val styleChanged = popupCard.tag != currentChromeTag()
                if (styleChanged) {
                    buildPopupChrome()
                }
                populateDynamicContent()
            }
        }
    }

    // ========================================================================
    // COMPACT ANCHORED POPUP CHROME (NEVER FULL-SCREEN)
    // ========================================================================

    private fun buildPopupChrome() {
        val theme = store.theme
        val ls = store.layout
        val fg = DatumTokens.inkColor(theme)
        val muted = DatumTokens.inkSecondaryColor(theme)
        // Round-14 L-6: a chrome rebuild while open (dock-geometry change mid-search)
        // detaches the focused search EditText — capture the focus so it can be restored
        // after the rebuild instead of dropping the typing session.
        // Round-15 R7: hasFocus() alone is the wrong proxy for "the IME is deliberately
        // up" — a BACK dismissal hides the keyboard but RETAINS focus, so a rebuild
        // re-summoned the IME against the user's explicit dismissal. The focus itself
        // is always restored; the keyboard only when it was genuinely visible
        // (minSdk 30: rootWindowInsets/type API always present).
        val restoreSearchFocus = isOpen && activeSearchInput?.hasFocus() == true
        val imeWasUp = restoreSearchFocus &&
            activeSearchInput?.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true

        val dm = context.resources.displayMetrics
        val availW = if (width > 0) width else dm.widthPixels
        val availH = if (height > 0) height else dm.heightPixels

        val isTv = ls.activeProfile == ScaleProfileMode.TV
        val anchors = DatumAnchors.compute(
            context = context,
            viewportWidthPx = availW,
            viewportHeightPx = availH,
            isTvDisplay = isTv
        )
        // Round-13 M-1 / Round-14 M-1: all dock geometry — vertical insets AND the
        // bottom strip height — flows through computeDockInsets so the chrome tag above
        // tracks every dock-geometry change (enabled/position/profile) in one place.
        val (dockInsetLeft, dockInsetRight, dockInsetBottom) = computeDockInsets(availW)
        // Round-15 P11: the 240dp floor plus dockInsetLeft could push the sheet ~26dp
        // past the window edge on a compact screen with a large vertical-dock inset
        // (320dp screen + 80dp-icon dock): 240 + ~96 inset > 320 available. Physical
        // fit wins over the floor — the sheet is never wider than the space left
        // beside the dock — with a degenerate-case minimum so an inset covering more
        // than the viewport cannot collapse it to nothing.
        val targetW = (anchors.twoThirdWidthPx - dockInsetLeft - dockInsetRight)
            .coerceAtLeast(context.dp(240))
            .coerceAtMost(availW - dockInsetLeft - dockInsetRight)
            .coerceAtLeast(context.dp(180))
        val targetH = (availH - dockInsetBottom).coerceAtLeast(context.dp(240))

        val lp = (popupCard.layoutParams as? LayoutParams)
            ?: LayoutParams(targetW, targetH, Gravity.BOTTOM or Gravity.LEFT)
        lp.width = targetW
        lp.height = targetH
        // Round-8 L-4: absolute physical LEFT — the sheet is welded to the left screen
        // edge with physical zero margins; under the old Gravity.START an RTL locale
        // flipped it to the right edge while the background's right=true hairline seam
        // (drawn physically) stayed on the OUTER screen edge instead of the welded
        // inner edge.
        lp.gravity = Gravity.BOTTOM or Gravity.LEFT
        lp.leftMargin = dockInsetLeft
        lp.rightMargin = dockInsetRight
        lp.bottomMargin = dockInsetBottom
        popupCard.layoutParams = lp

        popupCard.tag = currentChromeTag()
        popupCard.removeAllViews()
        val pad = context.dp(14)
        popupCard.setPadding(pad, context.dp(10), pad, context.dp(8))
        popupCard.background = DatumDrawables.hairlineBorder(
            context = context,
            bgColor = DatumTokens.plateColor(theme),
            right = true,
            ruleColor = DatumTokens.ruleActiveColor(theme)
        )

        // 1. Clean single header row: title only. The sheet closes via the backdrop scrim,
        //    the Escape/back guard, or the footer links — no window-control chrome.
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(10) }
        }
        headerRow.addView(TextView(context).apply {
            text = "Apps"
            textSize = if (isTv) 18f else 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(fg)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        popupCard.addView(headerRow)

        // 2. Single recessed search well
        val searchBox = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10), context.dp(7), context.dp(8), context.dp(7))
            background = DatumDrawables.recessedWell(
                context = context,
                wellColor = DatumTokens.wellColor(theme),
                ruleColor = DatumTokens.ruleColor(theme)
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val searchInput = EditText(context).apply {
            hint = "Search apps..."
            setText(currentQuery)
            setSelection(currentQuery.length)
            textSize = if (isTv) 15f else 13f
            setSingleLine(true)
            background = null
            setPadding(0, 0, 0, 0)
            setTextColor(fg)
            setHintTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val clearBtn = TextView(context).apply {
            text = "×"
            textSize = 15f
            setTextColor(muted)
            setPadding(context.dp(6), 0, context.dp(4), 0)
            visibility = if (currentQuery.isNotBlank()) VISIBLE else GONE
            setOnClickListener { searchInput.setText("") }
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                currentQuery = s?.toString() ?: ""
                clearBtn.visibility = if (currentQuery.isNotBlank()) VISIBLE else GONE
                populateDynamicContent()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        // r12 L-5: while a hardware keyboard is attached, a tap on this field must not
        // raise the software keyboard next to it — the hardware input serves the field.
        searchInput.setOnFocusChangeListener { v, hasFocus ->
            if (hasFocus && store.runtime.hasKeyboard) {
                v.post {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as?
                        android.view.inputmethod.InputMethodManager
                    imm?.hideSoftInputFromWindow(v.windowToken, 0)
                }
            }
        }
        activeSearchInput = searchInput
        searchBox.addView(searchInput)
        searchBox.addView(clearBtn)
        popupCard.addView(searchBox)
        // Round-14 L-6: restore the typing session across the rebuild — the IME stays
        // up only when the user deliberately summoned it (software keyboard, no hardware
        // keyboard attached), matching the r11/r12 IME discipline. Round-15 R7: the
        // IME is only re-summoned when it was genuinely visible before the rebuild
        // (imeWasUp) — a BACK-dismissed IME stays down while the focus returns.
        if (restoreSearchFocus) {
            searchInput.requestFocus()
            if (!store.runtime.hasKeyboard && imeWasUp) {
                searchInput.post {
                    val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(searchInput, 0)
                }
            }
        }

        // 2b. Coexistence Linux strip slot — populated in BOTH drawer modes (round-13 M-2)
        val linuxSlot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(8) }
        }
        activeLinuxSlot = linuxSlot
        popupCard.addView(linuxSlot)

        // 3. Minimal flat category underline tabs
        val catsSlot = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        activeCatsSlot = catsSlot
        val catsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(catsSlot)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(8) }
        }
        popupCard.addView(catsScroll)
        popupCard.addView(View(context).apply {
            setBackgroundColor(DatumTokens.ruleColor(theme))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1).coerceAtLeast(1))
        })

        // 4. Single uncluttered app grid body
        val bodySlot = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(8)
            }
        }
        activeBodySlot = bodySlot
        popupCard.addView(bodySlot)

        // 5. Quiet footer hairline strip
        popupCard.addView(View(context).apply {
            setBackgroundColor(DatumTokens.ruleColor(theme))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, context.dp(1).coerceAtLeast(1)
            ).apply { topMargin = context.dp(6); bottomMargin = context.dp(6) }
        })
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val countLabel = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            fontFeatureSettings = "tnum"
            setTextColor(muted)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        activeCountLabel = countLabel
        footer.addView(countLabel)

        fun addFooterLink(label: String, onClick: () -> Unit) {
            footer.addView(TextView(context).apply {
                text = label
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(muted)
                setPadding(context.dp(10), context.dp(4), context.dp(10), context.dp(4))
                isClickable = true
                isFocusable = true
                setOnHoverListener { v, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> (v as TextView).setTextColor(fg)
                        MotionEvent.ACTION_HOVER_EXIT -> (v as TextView).setTextColor(muted)
                    }
                    false
                }
                setOnClickListener { onClick() }
            })
        }
        if (store.runtime.entropicLinuxInstalled) {
            addFooterLink("Console") {
                close()
                EntropicLinuxBridge.openConsole(context)
            }
        }
        addFooterLink("Settings") {
            close()
            onOpenSettings()
        }
        popupCard.addView(footer)
    }

    // ========================================================================
    // LIVE DYNAMIC CONTENT RENDERER
    // ========================================================================

    /**
     * Round-19 L-3: identity of a RESOLVED app, for the recents/pinned dedup.
     * The round-18 M-4 dedup keyed on canonicalDockKey(rec.launchKey) — correct
     * for distros (both key forms canonicalize to entropic-distro:<id>) but
     * identity-preserving for PLAIN apps, and loadLaunchableApps switches a
     * plain app's launchKey between `pkg` and `pkg/cls` when an app update
     * changes the package's launcher-activity count. Both forms resolve through
     * the key map, so an app updated to add a second launcher activity rendered
     * twice in CAT_RECENT / the Start-Menu Recent pane until one form aged out.
     * Identity must come from the resolved app, never the recorded key form:
     * package + activity for plain apps (multi-entry apps share a package but
     * never an activity; both recent forms resolve to the SAME catalog entry,
     * so this is stable across the flip), the canonical distro key for distros.
     */
    private fun resolvedAppIdentity(rec: InstalledApp): String =
        // Round-20 M-6: delegate to the store's identity so the render layer and
        // the mutation layer (toggleDockPin, dock context menus) can never diverge.
        store.resolvedDockIdentity(rec.launchKey)

    private fun populateDynamicContent() {
        val theme = store.theme
        val ls = store.layout
        val rt = store.runtime
        val allApps = AppCatalog.loadLaunchableApps(context)

        renderCategoryPills(theme, allApps)

        val q = currentQuery.trim().lowercase(Locale.getDefault())
        val recentOrder = AppCatalog.getRecentKeys(context)

        val filtered = when {
            q.isNotEmpty() -> allApps.filter { app ->
                app.label.lowercase(Locale.getDefault()).contains(q) ||
                    app.packageName.lowercase(Locale.getDefault()).contains(q) ||
                    app.distroId.lowercase(Locale.getDefault()).contains(q) ||
                    app.badgeText.lowercase(Locale.getDefault()).contains(q)
            }.sortedWith(
                compareByDescending<InstalledApp> { it.label.lowercase(Locale.getDefault()).startsWith(q) }
                    .thenByDescending { it.isEntropicDistro }
                    .thenBy { it.label.lowercase(Locale.getDefault()) }
            )
            selectedCategory == CAT_RECENT -> {
                val map = allApps.associateBy { it.launchKey }
                // Same cold-start guard as the Start-Menu Recent path below: without a
                // snapshot, getApp falls through to synchronous PackageManager work on
                // the main thread. Skip the miss-path lookup in that window — the next
                // catalog bump re-renders this body with the fresh snapshot.
                // Round-18 M-4: canonical-dedup here too — both key forms of one
                // distro resolve to the same InstalledApp and rendered twice.
                val seenRecentCanons = HashSet<String>()
                recentOrder.mapNotNull { key ->
                    map[key] ?: if (AppCatalog.hasSnapshot()) AppCatalog.getApp(context, key) else null
                }.filter { rec ->
                    // Round-19 L-3: resolved-app identity, not key form — see
                    // resolvedAppIdentity (canonicalDockKey alone missed plain
                    // apps whose launchKey flipped pkg ↔ pkg/cls across an update).
                    seenRecentCanons.add(resolvedAppIdentity(rec))
                }.ifEmpty { allApps.take(12) }
            }
            selectedCategory == CAT_ALL -> allApps
            else -> allApps.filter { it.category.name == selectedCategory }
        }

        activeCountLabel?.text = if (filtered.size == allApps.size) {
            "${allApps.size} apps"
        } else {
            "${filtered.size} / ${allApps.size}"
        }

        // Round-13 M-2: the live Linux strip renders in BOTH drawer modes — hiding it
        // in the Ubuntu App Collection left that layout with no distro chips, no
        // right-click session controls (Suspend/Stop/Console), and no strip pin
        // actions. renderLinuxStrip already self-hides when EntropicLinux is absent.
        renderLinuxStrip(theme, rt)

        val bodySlot = activeBodySlot ?: return
        bodySlot.removeAllViews()
        when (ls.appDrawerStyle) {
            AppDrawerStyle.START_MENU -> renderStartMenuBody(bodySlot, theme, ls, allApps, filtered, recentOrder)
            AppDrawerStyle.UBUNTU_GRID -> renderUbuntuGridBody(bodySlot, theme, filtered)
        }
    }

    private fun renderLinuxStrip(theme: ThemeState, rt: RuntimeState) {
        val slot = activeLinuxSlot ?: return
        slot.removeAllViews()
        if (!rt.entropicLinuxInstalled) {
            slot.visibility = GONE
            return
        }
        slot.visibility = VISIBLE
        val accent = safeColor(theme.accent)
        // Round-20 L-7: polarity-aware, like every other live-distro surface
        // (dock strip, tiles, floating dock) — the raw constant is the dark
        // palette's green and washed out on light themes.
        val green = DatumTokens.provenColor(theme)
        val distros = rt.entropicDistros

        val strip = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.dp(10), context.dp(7), context.dp(8), context.dp(7))
            background = GradientDrawable().apply {
                setColor(DatumTokens.wellColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(
                    context.dp(1),
                    if (rt.runningDistroCount > 0) withAlpha(green, 165) else withAlpha(accent, 110)
                )
            }
        }

        strip.addView(object : View(context) {
            private val d = GlyphDrawable(
                TrayGlyph.LINUX,
                if (rt.runningDistroCount > 0) green else accent,
                accent,
                active = rt.runningDistroCount > 0
            )
            private val b = Rect() // reused per-draw (L-1)
            override fun onDraw(canvas: Canvas) { b.set(0, 0, width, height); d.bounds = b; d.draw(canvas) }
        }, LinearLayout.LayoutParams(context.dp(16), context.dp(16)).apply { marginEnd = context.dp(7) })

        val chipsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        if (distros.isEmpty()) {
            chipsRow.addView(TextView(context).apply {
                text = "EntropicLinux Ready • Deploy a distro in Console"
                textSize = 11.5f
                setTextColor(safeColor(theme.textMuted))
            })
        } else {
            distros.forEachIndexed { idx, d ->
                val chip = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(7), context.dp(4), context.dp(9), context.dp(4))
                    val ruleCol = DatumTokens.ruleColor(theme)
                    val idle = if (d.isRunning) {
                        DatumDrawables.selectionRow(
                            context = context,
                            bgColor = DatumTokens.plateColor(theme),
                            signalWash = Color.TRANSPARENT,
                            signalColor = green,
                            bottomRuleColor = ruleCol
                        )
                    } else {
                        DatumDrawables.hairlineBorder(
                            context = context,
                            bgColor = DatumTokens.plateColor(theme),
                            bottom = true,
                            ruleColor = ruleCol
                        )
                    }
                    val hover = DatumDrawables.selectionRow(
                        context = context,
                        bgColor = DatumTokens.hoverPlateColor(theme),
                        signalWash = DatumTokens.signalWashColor(theme),
                        signalColor = accent,
                        bottomRuleColor = ruleCol
                    )
                    background = idle
                    isFocusable = true
                    setOnHoverListener { _, e ->
                        when (e.actionMasked) {
                            MotionEvent.ACTION_HOVER_ENTER -> background = hover
                            MotionEvent.ACTION_HOVER_EXIT -> if (!isFocused) background = idle
                        }
                        false
                    }
                    setOnFocusChangeListener { _, hasFocus ->
                        background = if (hasFocus) hover else idle
                    }
                    setOnClickListener { v ->
                        if (store.runtime.touchEditMode) {
                            val loc = IntArray(2)
                            v.getLocationOnScreen(loc)
                            showDistroContextMenu(d, loc[0] + v.width / 2f, loc[1] + v.height / 2f)
                        } else {
                            close()
                            AppCatalog.launch(context, d.launchKey)
                        }
                    }
                    attachDesktopContextMenu { x, y ->
                        showDistroContextMenu(d, x, y)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { if (idx > 0) marginStart = context.dp(6) }
                }
                chip.addView(ImageView(context).apply {
                    val iconPx = context.dp(18)
                    val rawIcon = EntropicLinuxBridge.loadDistroIcon(
                        context,
                        d,
                        groundColor = DatumTokens.groundColor(theme),
                        provenColor = DatumTokens.provenColor(theme)
                    )
                    val tint = if (d.isRunning) DatumTokens.provenColor(theme) else DatumTokens.inkColor(theme)
                    setImageDrawable(
                        VectorMaskHelper.createMaskedDrawable(
                            context = context,
                            cacheKey = "strip_${d.launchKey}_${tint}",
                            drawable = rawIcon,
                            sizePx = iconPx,
                            tintColor = tint
                        )
                    )
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx).apply {
                        marginEnd = context.dp(6)
                    }
                })
                chip.addView(TextView(context).apply {
                    text = d.effectiveLabel
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(safeColor(theme.textPrimary))
                    maxLines = 1
                })
                if (d.isRunning) {
                    chip.addView(View(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                        cornerRadius = context.dpF(1f)
                            setColor(green)
                        }
                        layoutParams = LinearLayout.LayoutParams(context.dp(6), context.dp(6)).apply {
                            marginStart = context.dp(5)
                        }
                    })
                }
                chipsRow.addView(chip)
            }
        }

        strip.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        strip.addView(makeChipBtn(context, theme, "Console", accent = true) {
            close()
            EntropicLinuxBridge.openConsole(context)
        }.apply {
            textSize = 11f
            setPadding(context.dp(9), context.dp(4), context.dp(9), context.dp(4))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })

        slot.addView(strip)
    }

    private fun renderCategoryPills(theme: ThemeState, allApps: List<InstalledApp>) {
        val slot = activeCatsSlot ?: return
        slot.removeAllViews()

        val categories = buildList {
            add(CAT_ALL to "All")
            add(CAT_RECENT to "Recent")
            if (allApps.any { it.category == AppCategory.LINUX }) add(AppCategory.LINUX.name to "Linux")
            if (allApps.any { it.category == AppCategory.MEDIA }) add(AppCategory.MEDIA.name to "Media")
            if (allApps.any { it.category == AppCategory.WEB }) add(AppCategory.WEB.name to "Web")
            if (allApps.any { it.category == AppCategory.TOOLS }) add(AppCategory.TOOLS.name to "Tools")
            if (allApps.any { it.category == AppCategory.GAMES }) add(AppCategory.GAMES.name to "Games")
            if (allApps.any { it.category == AppCategory.SYSTEM }) add(AppCategory.SYSTEM.name to "System")
        }

        if (categories.none { it.first == selectedCategory }) {
            selectedCategory = CAT_ALL
        }

        val fg = DatumTokens.inkColor(theme)
        val muted = DatumTokens.inkSecondaryColor(theme)
        val signal = DatumTokens.signalColor(theme)

        categories.forEachIndexed { idx, (key, label) ->
            val selected = selectedCategory == key && currentQuery.isBlank()
            val tab = TextView(context).apply {
                text = label
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (selected) fg else muted)
                setPadding(context.dp(10), context.dp(6), context.dp(10), context.dp(7))
                isClickable = true
                isFocusable = true
                background = if (selected) {
                    val tick = GradientDrawable().apply { setColor(signal) }
                    val bg = GradientDrawable().apply { setColor(DatumTokens.signalWashColor(theme)) }
                    android.graphics.drawable.LayerDrawable(arrayOf(bg, tick)).apply {
                        setLayerGravity(1, Gravity.BOTTOM)
                        setLayerHeight(1, context.dp(2).coerceAtLeast(2))
                    }
                } else {
                    null
                }
                setOnClickListener {
                    selectedCategory = key
                    if (currentQuery.isNotBlank()) {
                        activeSearchInput?.setText("")
                    } else {
                        populateDynamicContent()
                    }
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (idx > 0) marginStart = context.dp(4) }
            }
            slot.addView(tab)
        }
    }

    // ========================================================================
    // MODE A: START MENU (WINDOWS-STYLE 2-PANE SPLIT)
    // ========================================================================

    private fun renderStartMenuBody(
        parent: LinearLayout,
        theme: ThemeState,
        ls: LayoutState,
        allApps: List<InstalledApp>,
        filteredApps: List<InstalledApp>,
        recentKeys: List<String>
    ) {
        val leftPane = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(4), context.dp(2), context.dp(8), context.dp(2))
        }
        val leftScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(leftPane)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.38f)
        }

        // Pinned (Dock) section
        val appByKey = allApps.associateBy { it.launchKey }
        // Round-8 M-1: same cold-start guard as the Recent paths below — getApp() with
        // no snapshot is synchronous PackageManager work on the main thread. The section
        // stays hidden for one render and heals on the appCatalogVersion bump.
        // Round-17 M-6: legacy dock state can hold BOTH key forms of one distro (the
        // alias component and the canonical entropic-distro:<id>), and pins are
        // always stored canonicalized — dedupe by the same canonical key used at
        // every other pinned-comparison site before resolving, or the Pinned pane
        // renders two rows for one distro.
        // Round-19 L-3: the dedup (and the pinned↔recent exclusion below) now keys
        // on the RESOLVED app's identity instead of the raw key's canonical form —
        // resolve first, then dedupe. Same effect for distros (both forms resolve
        // to one entry → one canonical identity), and it also catches the plain
        // twin: dock state holding both `pkg` and `pkg/cls` of one app (a pin from
        // before an update added a second launcher activity) used to render two
        // pinned rows, and the raw-key exclusion never matched the Recent pane's
        // identity for the same class.
        val seenPinnedCanons = HashSet<String>()
        val pinnedApps = ls.dockPackages.mapNotNull { key ->
            appByKey[key] ?: if (AppCatalog.hasSnapshot()) AppCatalog.getApp(context, key) else null
        }.filter { rec ->
            seenPinnedCanons.add(resolvedAppIdentity(rec))
        }
        if (pinnedApps.isNotEmpty()) {
            leftPane.addView(makeSectionHeader("Pinned", theme))
            pinnedApps.take(6).forEach { app ->
                leftPane.addView(makeCompactListRow(app, theme))
            }
        }

        // Recent section — a recent key recorded under an alias component that has
        // since been disabled in EntropicLinux resolves through the full key map
        // (which registers both forms) instead of vanishing from Recents.
        // Round-18 M-4: the recents LIST itself must be canonical-deduped too —
        // recordRecent dedupes by exact string, and different surfaces record
        // different key forms of one distro (the alias component from a
        // drawer/search launch; the canonical entropic-distro:<id> from a
        // workspace-tile launch), so both resolved to the same InstalledApp and
        // rendered twice. Dedupe first, then drop pinned entries.
        val seenRecentCanons = HashSet<String>()
        val recentApps = recentKeys.mapNotNull { key ->
            appByKey[key] ?: if (AppCatalog.hasSnapshot()) AppCatalog.getApp(context, key) else null
        }.filter { rec ->
            // Round-19 L-3: resolved-app identity (see resolvedAppIdentity) — the
            // same key L-3 flip that doubled rows here also broke this exclusion
            // against the pinned pane below, so both sides now speak identity.
            val canon = resolvedAppIdentity(rec)
            seenRecentCanons.add(canon) &&
                // Round-17 M-6: a distro's pinned row resolves from the canonicalized
                // dock key while its recent row records the launched ALIAS component —
                // the raw-key compare never matched, so the same distro rendered in
                // both panes. Compare canonical keys, like showAppContextMenu below.
                seenPinnedCanons.none { it == canon }
        }.take(5)
        if (recentApps.isNotEmpty()) {
            leftPane.addView(makeSectionHeader("Recent", theme))
            recentApps.forEach { app ->
                leftPane.addView(makeCompactListRow(app, theme))
            }
        }

        // Quick Places
        leftPane.addView(makeSectionHeader("Places", theme))
        leftPane.addView(makeQuickPlaceRow("Customize Layout", TrayGlyph.EDIT_PEN, theme) {
            close(); onOpenSettings()
        })
        leftPane.addView(makeQuickPlaceRow("Theme Studio", TrayGlyph.PALETTE, theme) {
            close(); onOpenThemeStudio()
        })
        leftPane.addView(makeQuickPlaceRow("Audio Routing", TrayGlyph.VOLUME, theme) {
            close(); onOpenAudioWizard()
        })
        leftPane.addView(makeQuickPlaceRow("Cast Display", TrayGlyph.CAST, theme) {
            close(); hardware.openCastSurface()
        })

        parent.addView(leftScroll)

        // Subtle vertical divider
        parent.addView(View(context).apply {
            setBackgroundColor(withAlpha(safeColor(theme.border), 140))
            layoutParams = LinearLayout.LayoutParams(context.dp(1), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = context.dp(8)
            }
        })

        // Right Pane: 3-column crisp desktop app tiles
        val rightContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val rightScroll = ScrollView(context).apply {
            addView(rightContainer)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.62f)
        }
        populateGridTiles(rightContainer, theme, filteredApps, columns = 3, iconDp = 36)
        parent.addView(rightScroll)
    }

    // ========================================================================
    // MODE B: UBUNTU APP COLLECTION (MODERN VISUAL ICON GRID)
    // ========================================================================

    private fun renderUbuntuGridBody(
        parent: LinearLayout,
        theme: ThemeState,
        filteredApps: List<InstalledApp>
    ) {
        val gridContainer = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(context).apply {
            addView(gridContainer)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        val effW = if (popupCard.width > 0) popupCard.width else (resources.displayMetrics.widthPixels * 2 / 3)
        val cols = if (effW >= context.dp(620)) 5 else 4
        populateGridTiles(gridContainer, theme, filteredApps, columns = cols, iconDp = 44)
        parent.addView(scroll)
    }

    private fun populateGridTiles(
        container: LinearLayout,
        theme: ThemeState,
        apps: List<InstalledApp>,
        columns: Int,
        iconDp: Int
    ) {
        if (apps.isEmpty()) {
            // Distinguish the cold-start catalog window (snapshot still warming in the
            // background, drawer self-heals on the appCatalogVersion bump) from a real
            // no-match query so a device full of apps never reads as "no results".
            container.addView(TextView(context).apply {
                text = if (!AppCatalog.hasSnapshot()) "Loading apps…" else "No matching apps found"
                textSize = 13f
                setTextColor(safeColor(theme.textMuted))
                gravity = Gravity.CENTER
                setPadding(context.dp(12), context.dp(32), context.dp(12), context.dp(32))
            })
            return
        }

        val fg = safeColor(theme.textPrimary)
        val green = DatumTokens.provenColor(theme)
        val iconPx = context.dp(iconDp)
        val gap = context.dp(6)

        var idx = 0
        while (idx < apps.size) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = gap }
            }
            for (c in 0 until columns) {
                if (idx < apps.size) {
                    val app = apps[idx++]
                    val tile = FrameLayout(context).apply {
                        isClickable = true
                        isFocusable = true
                        val idleBg = if (app.isRunning) {
                            DatumDrawables.selectionRow(
                                context = context,
                                bgColor = Color.TRANSPARENT,
                                signalWash = Color.TRANSPARENT,
                                signalColor = green
                            )
                        } else {
                            null
                        }
                        val hoverBg = DatumDrawables.flatPlate(
                            context = context,
                            bgColor = DatumTokens.hoverPlateColor(theme),
                            radiusDp = DatumTokens.RADIUS_WELL_DP
                        )
                        background = idleBg
                        setOnHoverListener { _, e ->
                            when (e.actionMasked) {
                                MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                                MotionEvent.ACTION_HOVER_EXIT -> if (!isFocused) background = idleBg
                            }
                            false
                        }
                        setOnFocusChangeListener { _, hasFocus ->
                            background = if (hasFocus) hoverBg else idleBg
                        }
                        setOnClickListener { v ->
                            if (store.runtime.touchEditMode) {
                                val loc = IntArray(2)
                                v.getLocationOnScreen(loc)
                                showAppContextMenu(app, loc[0] + v.width / 2f, loc[1] + v.height / 2f)
                            } else {
                                close()
                                AppCatalog.launch(context, app.launchKey)
                            }
                        }
                        attachDesktopContextMenu { x, y ->
                            showAppContextMenu(app, x, y)
                        }
                    }

                    val col = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(context.dp(6), context.dp(12), context.dp(6), context.dp(10))
                    }
                    col.addView(ImageView(context).apply {
                        if (app.icon != null) {
                            setImageDrawable(
                                VectorMaskHelper.createMaskedDrawable(
                                    context = context,
                                    cacheKey = app.launchKey,
                                    drawable = app.icon,
                                    sizePx = iconPx,
                                    tintColor = fg
                                )
                            )
                        } else {
                            background = DatumDrawables.flatPlate(
                                context = context,
                                bgColor = withAlpha(safeColor(theme.border), 120),
                                radiusDp = DatumTokens.RADIUS_WELL_DP
                            )
                        }
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                    })
                    col.addView(TextView(context).apply {
                        text = app.label
                        textSize = 11.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(fg)
                        gravity = Gravity.CENTER
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = context.dp(7) }
                    })
                    tile.addView(col, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                    row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                        if (c > 0) marginStart = gap
                    })
                } else {
                    row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply {
                        if (c > 0) marginStart = gap
                    })
                }
            }
            container.addView(row)
        }
    }

    // ========================================================================
    // CONTEXT MENUS & WIDGET HELPERS
    // ========================================================================

    private fun showAppContextMenu(app: InstalledApp, rawX: Float, rawY: Float) {
        // Round-7 M-1: canonical-compare BOTH sides, mirroring toggleDockPin and the
        // Systems popover. The row may be enumerated through its alias component while
        // the dock stores the `entropic-distro:<id>` form (or vice versa in legacy
        // state); a raw contains() then mislabels the action and toggleDockPin does
        // the OPPOSITE of what the label says.
        // Round-20 M-6: the comparison keys on resolved-app identity now — the
        // canonical form is identity-preserving for PLAIN keys, so a key-form flip
        // (pkg ↔ pkg/cls across an app update) mislabeled "Pin to Dock" for an
        // already-pinned app and the toggle stored a second form.
        val appCanon = resolvedAppIdentity(app)
        val pinnedToDock = store.layout.dockPackages.any {
            store.resolvedDockIdentity(it) == appCanon
        }
        val actions = buildList {
            add(ContextAction(
                if (app.isEntropicDistro && app.isRunning) "Resume ${app.label}" else "Launch ${app.label}"
            ) {
                close()
                AppCatalog.launch(context, app.launchKey)
            })
            if (app.isEntropicDistro && app.distroId.isNotBlank()) {
                add(ContextAction("Launch in Safe 2D Mode") {
                    close()
                    AppCatalog.recordRecent(context, app.launchKey)
                    EntropicLinuxBridge.launchDistro(context, app.distroId, safe2d = true)
                })
                if (app.isRunning) {
                    add(ContextAction("Suspend Session", dividerAbove = true) {
                        close()
                        EntropicLinuxBridge.sendDistroAction(context, app.distroId, EntropicLinuxBridge.UI_ACTION_SUSPEND)
                    })
                    add(ContextAction("Stop Session", destructive = true) {
                        close()
                        EntropicLinuxBridge.sendDistroAction(context, app.distroId, EntropicLinuxBridge.UI_ACTION_STOP)
                    })
                }
                add(ContextAction("Open EntropicLinux Console") {
                    close()
                    EntropicLinuxBridge.openConsole(context, focusDistroId = app.distroId)
                })
            }
            add(ContextAction(
                if (pinnedToDock) "Unpin from Dock" else "Pin to Dock",
                dividerAbove = true
            ) {
                val added = store.toggleDockPin(app.launchKey)
                Toast.makeText(
                    context,
                    if (added) "${app.label} pinned to Dock" else "${app.label} unpinned",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("Pin to Empty Desktop Tile") {
                val assigned = store.assignToFirstEmptySlot(app.launchKey, app.label)
                Toast.makeText(
                    context,
                    if (assigned) "Pinned ${app.label} to workspace" else "All workspace tiles are occupied — right-click a tile to replace",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("App Info", dividerAbove = true) {
                close()
                AppCatalog.openAppInfo(context, app.launchKey)
            })
        }
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun showDistroContextMenu(d: EntropicDistroEntry, rawX: Float, rawY: Float) {
        // Canonical equivalence, same as the Systems popover pin chip (round-7 M-1):
        // legacy state may hold the alias component form of the same distro.
        val pinned = store.layout.dockPackages.any {
            store.resolvedDockIdentity(it) == store.resolvedDockIdentity(d.launchKey)
        }
        val actions = buildList {
            add(ContextAction(if (d.isRunning) "Resume ${d.effectiveLabel}" else "Launch ${d.effectiveLabel}") {
                close()
                AppCatalog.launch(context, d.launchKey)
            })
            add(ContextAction("Launch in Safe 2D Mode") {
                close()
                AppCatalog.recordRecent(context, d.launchKey)
                EntropicLinuxBridge.launchDistro(context, d.id, safe2d = true)
            })
            if (d.isRunning) {
                add(ContextAction("Suspend Session", dividerAbove = true) {
                    close()
                    EntropicLinuxBridge.sendDistroAction(context, d.id, EntropicLinuxBridge.UI_ACTION_SUSPEND)
                })
                add(ContextAction("Stop Session", destructive = true) {
                    close()
                    EntropicLinuxBridge.sendDistroAction(context, d.id, EntropicLinuxBridge.UI_ACTION_STOP)
                })
            }
            add(ContextAction(if (pinned) "Unpin from Dock" else "Pin to Dock", dividerAbove = true) {
                val added = store.toggleDockPin(d.launchKey)
                Toast.makeText(
                    context,
                    if (added) "${d.effectiveLabel} pinned to Dock" else "${d.effectiveLabel} unpinned",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("Pin to Empty Desktop Tile") {
                val ok = store.assignToFirstEmptySlot(d.launchKey, d.effectiveLabel)
                Toast.makeText(
                    context,
                    if (ok) "Pinned ${d.effectiveLabel} to workspace" else "No empty workspace slots",
                    Toast.LENGTH_SHORT
                ).show()
            })
            add(ContextAction("Open EntropicLinux Console", dividerAbove = true) {
                close()
                EntropicLinuxBridge.openConsole(context, focusDistroId = d.id)
            })
        }
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun makeCompactListRow(app: InstalledApp, theme: ThemeState): LinearLayout {
        val accent = safeColor(theme.accent)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            setPadding(context.dp(7), context.dp(5), context.dp(7), context.dp(5))
            val idle = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 38)); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            }
            background = idle
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> if (!isFocused) background = idle
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus ->
                background = if (hasFocus) hover else idle
            }
            setOnClickListener { v ->
                if (store.runtime.touchEditMode) {
                    val loc = IntArray(2)
                    v.getLocationOnScreen(loc)
                    showAppContextMenu(app, loc[0] + v.width / 2f, loc[1] + v.height / 2f)
                } else {
                    close()
                    AppCatalog.launch(context, app.launchKey)
                }
            }
            attachDesktopContextMenu { x, y -> showAppContextMenu(app, x, y) }

            // Standardized monochrome vector icon (same masking pipeline as the grid tiles
            // and dock) instead of the raw full-color launcher icon.
            addView(ImageView(context).apply {
                if (app.icon != null) {
                    setImageDrawable(
                        VectorMaskHelper.createMaskedDrawable(
                            context = context,
                            cacheKey = app.launchKey,
                            drawable = app.icon,
                            sizePx = context.dp(22),
                            tintColor = safeColor(theme.textPrimary)
                        )
                    )
                } else {
                    background = DatumDrawables.flatPlate(
                        context = context,
                        bgColor = withAlpha(safeColor(theme.border), 120),
                        radiusDp = DatumTokens.RADIUS_WELL_DP
                    )
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(context.dp(22), context.dp(22)).apply {
                    marginEnd = context.dp(8)
                }
            })
            addView(TextView(context).apply {
                text = app.label
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(safeColor(theme.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (app.isRunning) {
                addView(View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = context.dpF(1f)
                        // Round-20 L-7: polarity-aware — see the Linux strip above.
                        setColor(DatumTokens.provenColor(theme))
                    }
                    layoutParams = LinearLayout.LayoutParams(context.dp(6), context.dp(6)).apply {
                        marginStart = context.dp(4)
                    }
                })
            }
        }
    }

    private fun makeQuickPlaceRow(
        label: String,
        glyph: TrayGlyph,
        theme: ThemeState,
        onClick: () -> Unit
    ): LinearLayout {
        val accent = safeColor(theme.accent)
        return LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            setPadding(context.dp(7), context.dp(6), context.dp(7), context.dp(6))
            val idle = GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            }
            val hover = GradientDrawable().apply {
                setColor(withAlpha(accent, 34)); cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
            }
            background = idle
            setOnHoverListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> background = hover
                    MotionEvent.ACTION_HOVER_EXIT -> if (!isFocused) background = idle
                }
                false
            }
            setOnFocusChangeListener { _, hasFocus ->
                background = if (hasFocus) hover else idle
            }
            setOnClickListener { onClick() }
            addView(object : View(context) {
                private val d = GlyphDrawable(glyph, safeColor(theme.textMuted), accent)
                private val b = Rect() // reused per-draw (L-1)
                override fun onDraw(canvas: Canvas) { b.set(0, 0, width, height); d.bounds = b; d.draw(canvas) }
            }, LinearLayout.LayoutParams(context.dp(15), context.dp(15)).apply { marginEnd = context.dp(9) })
            addView(TextView(context).apply {
                text = label
                textSize = 12f
                setTextColor(safeColor(theme.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
        }
    }

    private fun makeSectionHeader(title: String, theme: ThemeState): TextView = TextView(context).apply {
        text = title
        textSize = 10f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(safeColor(theme.textMuted))
        setPadding(context.dp(6), context.dp(8), context.dp(4), context.dp(4))
    }

    private fun hideKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        val token = activeSearchInput?.windowToken ?: windowToken
        if (token != null) imm?.hideSoftInputFromWindow(token, 0)
    }

    companion object {
        private const val CAT_ALL = "__ALL__"
        private const val CAT_RECENT = "__RECENT__"
    }
}
