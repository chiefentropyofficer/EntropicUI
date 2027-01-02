package com.entropic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

enum class SearchResultKind {
    APP,
    SETTING,
    SYSTEM_ACTION
}

data class SearchResultItem(
    val id: String,
    val title: String,
    val subtitle: String,
    val kind: SearchResultKind,
    val score: Int,
    val appIcon: Drawable? = null,
    val glyph: TrayGlyph? = null,
    val onExecute: () -> Unit
)

/**
 * Full-viewport overlay hosting:
 * 1. Search Capsule welded under Band 1, right-of-center (axis-aware expansion & leftward right-side pill growth)
 * 2. Results panel clamped below the capsule (Round-8 L-7: the retired AABB dock-anchor
 *    solver and its placement model are gone — see positionCapsule for the real math)
 */
class SearchCapsuleOverlay(
    context: Context,
    private val store: EntropicStore,
    private val hardware: HardwareBridge,
    private val onOpenSettingsSection: (String) -> Unit,
    private val onOpenAudioWizard: () -> Unit,
    private val onRequestIconPicker: () -> Unit,
    private val onOpenAllApps: () -> Unit
) : FrameLayout(context) {

    private var topBarRect = Rect()
    private var dockRect: Rect? = null

    private var isIconModeExpanded = false
    private var isResultsVisible = false
    private var currentQuery = ""
    private var currentResults: List<SearchResultItem> = emptyList()
    private var selectedIndex = 0

    private var lastBuildSignature = ""
    private var lastCatalogVersion = -1

    private val dismissScrim = View(context).apply {
        visibility = GONE
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { collapseAndClear() }
        setOnGenericMotionListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
            ) {
                collapseAndClear()
                true
            } else false
        }
    }

    private val resultsCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        elevation = 0f
        setOnGenericMotionListener { _, event ->
            event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS &&
                event.actionButton == MotionEvent.BUTTON_SECONDARY
        }
    }
    private val resultsScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = true }
    private val resultsList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private val capsuleContainer = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        elevation = 0f
        isLongClickable = false
    }

    private var searchInput: EditText? = null
    private var clearButton: View? = null

    // Round-15 R8: suppresses the search field's focus-change listener while the
    // L-6 restore re-focuses it programmatically — the listener's runQuery snaps
    // selectedIndex=0 + scroll-to-top, which is only correct for a NEW query, not
    // for a mid-typing rebuild that merely restored focus (r11 M-4 contract).
    private var suppressFocusRunQuery = false

    init {
        isClickable = false
        isFocusable = false
        clipChildren = false
        clipToPadding = false

        resultsScroll.addView(resultsList, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        resultsCard.addView(resultsScroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        addView(dismissScrim, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(resultsCard, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        addView(capsuleContainer, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            positionCapsule()
            if (isResultsVisible) positionAndRenderResults()
        }
    }

    fun syncWithState(newTopBarRect: Rect, newDockRect: Rect?) {
        topBarRect = Rect(newTopBarRect)
        dockRect = newDockRect?.let { Rect(it) }

        val layoutState = store.layout
        val theme = store.theme
        val rt = store.runtime

        // AppCatalog lands asynchronously (cold-start prewarm + background reloads) and
        // bumps appCatalogVersion when it does. The drawer honors that contract via its
        // popup signature; the search overlay re-runs the live query instead of keeping
        // the stale cold-start empty-list rendering until the next keystroke.
        val catalogLanded = rt.appCatalogVersion != lastCatalogVersion
        lastCatalogVersion = rt.appCatalogVersion

        if (!layoutState.searchEnabled) {
            visibility = GONE
            collapseAndClear()
            return
        }
        visibility = VISIBLE

        val activeOpen = isResultsVisible || isIconModeExpanded
        // Round-13 M-5: the container used to be visible ONLY while "open" — and every
        // open state forces showPill=true — so ICON_ONLY's icon-only layout branch was
        // unreachable dead code and the r11 L-8 "Mode → Icon-Only" toggle changed
        // nothing the user could see. The idle ICON_ONLY capsule now renders as a
        // small icon hit target (48dp minimum — see computeTargetCapsuleWidthPx) that
        // expands into the full pill through focusAndOpen, exactly like a rail tap.
        val idleIconOnly = !activeOpen && layoutState.search.mode == SearchCapsuleMode.ICON_ONLY
        capsuleContainer.visibility = if (activeOpen || idleIconOnly) VISIBLE else GONE
        if (!activeOpen) {
            resultsCard.visibility = GONE
            dismissScrim.visibility = GONE
            // Fall through for idleIconOnly so the icon-only capsule is built,
            // re-positioned, and its geometry stays live (width/icon/theme changes
            // re-render through the signature below instead of freezing stale).
            if (!idleIconOnly) return
        }

        val showPill = layoutState.search.mode == SearchCapsuleMode.PILL || isIconModeExpanded
        val expectedExpandLeft = computeExpandedLeftForCurrentAxis()

        val sig = buildString {
            append(theme.canvasBg).append('|').append(theme.surfaceBg).append('|')
            append(theme.capsuleBg).append('|').append(theme.capsuleAlpha).append('|')
            append(theme.capsuleCornerDp).append('|').append(theme.accent).append('|')
            append(theme.border).append('|').append(theme.textPrimary).append('|').append(theme.textMuted).append('|')
            append(layoutState.search.mode.name).append('|').append(layoutState.search.iconKey).append('|')
            append(layoutState.search.widthDp).append('|').append(layoutState.search.iconDp).append('|')
            append(layoutState.search.textSp).append('|').append(layoutState.search.expandLeftOnRight).append('|')
            append(showPill).append('|').append(expectedExpandLeft).append('|')
            append(isResultsVisible).append('|').append(rt.touchEditMode)
        }

        val sigChanged = sig != lastBuildSignature
        if (sigChanged) {
            lastBuildSignature = sig
            rebuildCapsuleView(showPill, expectedExpandLeft)
        }

        positionCapsule()
        if (isResultsVisible) {
            if (catalogLanded) {
                runQuery(currentQuery)
            } else if (sigChanged) {
                positionAndRenderResults()
            }
        }
    }

    private fun computeExpandedLeftForCurrentAxis(): Boolean {
        val cfg = store.layout.search
        if (!cfg.expandLeftOnRight || width <= 0) return false
        // Mirror the ACTUAL placement model (positionCapsule), not a hypothetical
        // dock-anchored float: on non-compact screens the pill is welded right-of-center
        // (`width - capW - 120dp`), compact screens pin it to the left edge. The old
        // heuristic asked the dock-anchor solver, whose results were always at/left-of
        // horizontal center — so expandLeftOnRight never fired despite the pill
        // rendering in the right half.
        val capW = computeTargetCapsuleWidthPx()
        val isCompact = width < context.dp(DatumTokens.COMPACT_WIDTH_BREAKPOINT_DP)
        val sx = if (isCompact) 0 else (width - capW - context.dp(120)).coerceIn(0, max(0, width - capW))
        return sx + capW * 0.5f >= width * 0.5f
    }

    fun focusAndOpen() {
        if (!store.layout.searchEnabled) return
        val needsSync = !isIconModeExpanded || !isResultsVisible
        isIconModeExpanded = true
        isResultsVisible = true
        if (needsSync) {
            lastBuildSignature = ""
            syncWithState(topBarRect, dockRect)
        }
        capsuleContainer.visibility = VISIBLE
        dismissScrim.visibility = VISIBLE
        searchInput?.let { et ->
            suppressFocusRunQuery = true
            et.requestFocus()
            suppressFocusRunQuery = false
            // Round-11 IME discipline: the software keyboard is summoned ONLY for this
            // deliberate user action (a tap on the capsule — the input itself — or an
            // explicit open shortcut), and NEVER while a hardware keyboard is attached
            if (!store.runtime.hasKeyboard) {
                et.post {
                    if (et.isAttachedToWindow && et.hasFocus() && !store.runtime.hasKeyboard) {
                        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                        imm?.showSoftInput(et, 0)
                    }
                }
            }
        }
        runQuery(currentQuery)
    }

    fun collapseAndClear() {
        val hadState = isResultsVisible || isIconModeExpanded || currentQuery.isNotEmpty()
        currentQuery = ""
        currentResults = emptyList()
        selectedIndex = 0
        isResultsVisible = false
        resultsCard.visibility = GONE
        dismissScrim.visibility = GONE
        capsuleContainer.visibility = GONE

        searchInput?.let { et ->
            // r11 H-1: drop focus BEFORE clearing the text. setText("") fires the
            // TextWatcher synchronously; while the field still held focus its guard
            // (hasFocus() || isResultsVisible) was satisfied, re-entering runQuery("")
            // and resurrecting the results panel this collapse had just hidden — on
            // EVERY dismissal with a non-empty query.
            et.clearFocus()
            if (et.text.isNotEmpty()) et.setText("")
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(et.windowToken, 0)
        }

        if (isIconModeExpanded) {
            isIconModeExpanded = false
            lastBuildSignature = ""
            syncWithState(topBarRect, dockRect)
        } else if (hadState) {
            clearButton?.visibility = GONE
        }
    }

    fun isExpandedOrFocused(): Boolean =
        isResultsVisible || isIconModeExpanded || (searchInput?.hasFocus() == true)

    fun handleEscape(): Boolean {
        if (isResultsVisible || isIconModeExpanded || currentQuery.isNotEmpty() || searchInput?.hasFocus() == true) {
            collapseAndClear()
            return true
        }
        return false
    }

    /**
     * Capsule rect in band2Stage-local coordinates — the same space every other
     * highlight target supplies (see MainActivity.viewRectInBand) and the space the
     * TargetHighlightOverlay canvas draws in, since it is another band2Stage child.
     */
    fun getCapsuleScreenRect(): RectF? {
        // Round-13 M-6: check the CAPSULE's visibility, not the overlay's — the idle
        // PILL-mode overlay is VISIBLE while capsuleContainer is GONE, and the old
        // check returned a stale-geometry rect for the hidden capsule (its last
        // laid-out width) that the SEARCH_CAPSULE highlight target drew over nothing.
        // Mirrors viewRectInBand's non-VISIBLE → null contract for every other target.
        if (!store.layout.searchEnabled) return null
        if (capsuleContainer.visibility == VISIBLE && capsuleContainer.width > 0) {
            val band = parent as? View ?: return null
            val bandLoc = IntArray(2)
            val capLoc = IntArray(2)
            band.getLocationInWindow(bandLoc)
            capsuleContainer.getLocationInWindow(capLoc)
            val left = (capLoc[0] - bandLoc[0]).toFloat()
            val top = (capLoc[1] - bandLoc[1]).toFloat()
            return RectF(
                left,
                top,
                left + capsuleContainer.width.toFloat(),
                top + capsuleContainer.height.toFloat()
            )
        }
        // Round-20 L-4: PILL-mode idle keeps capsuleContainer GONE (and opening
        // the settings drawer collapses any open capsule), so the "Pill Width"
        // slider's SEARCH_CAPSULE highlight had NO rect to draw — every sibling
        // slider highlights its target, only this one highlighted nothing outside
        // Icon-Only mode. Fall back to the WOULD-BE geometry from the same anchor
        // math positionCapsule applies, so the highlight tracks the slider's live
        // widthDp exactly where the pill would sit.
        if (width <= 0 || height <= 0) return null
        val isTv = store.layout.activeProfile == ScaleProfileMode.TV
        val anchors = DatumAnchors.compute(context, width, height, isTv)
        val capW = computeTargetCapsuleWidthPx().coerceAtMost(width)
        val capH = computeTargetCapsuleHeightPx().coerceAtLeast(context.dp(44))
        val left = if (anchors.isCompactWidth) 0
            else (width - capW - context.dp(120)).coerceIn(0, max(0, width - capW))
        return RectF(left.toFloat(), 0f, (left + capW).toFloat(), capH.toFloat())
    }

    private fun computeTargetCapsuleWidthPx(): Int {
        val cfg = store.layout.search
        val showPill = cfg.mode == SearchCapsuleMode.PILL || isIconModeExpanded
        // Icon-only mode keeps at least a 48dp-wide hit target now that the container is
        // sized to the icon instead of an invisible 1/3-viewport strip.
        return if (showPill) context.dp(cfg.widthDp) else maxOf(context.dp(cfg.iconDp + 22), context.dp(48))
    }

    private fun computeTargetCapsuleHeightPx(): Int {
        val cfg = store.layout.search
        return max(context.dp(cfg.iconDp + 20), context.dp(42))
    }

    private fun rebuildCapsuleView(showPill: Boolean, expandLeft: Boolean) {
        val theme = store.theme
        val cfg = store.layout.search
        val accent = safeColor(theme.accent)
        // Round-14 L-6 twin: capture focus before the rebuild detaches the EditText —
        // a sig change while the capsule is open (Theme Studio live preview changing
        // tokens mid-typing) otherwise drops focus and the IME mid-query.
        // Round-15 R7: hasFocus() alone is the wrong proxy for "the IME is
        // deliberately up" — a BACK dismissal hides the keyboard while RETAINING
        // focus, so the rebuild re-summoned the IME against the user's explicit
        // dismissal. The focus itself is always restored; the keyboard only when it
        // was genuinely visible (minSdk 30: rootWindowInsets/type API always present).
        val restoreFocus = searchInput?.hasFocus() == true
        val imeWasUp = restoreFocus &&
            searchInput?.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true

        capsuleContainer.removeAllViews()
        searchInput = null
        clearButton = null

        capsuleContainer.background = DatumDrawables.hairlineBorder(
            context = context,
            bgColor = withAlpha(safeColor(theme.capsuleBg, DatumTokens.WELL), theme.capsuleAlpha),
            top = false,
            bottom = true,
            left = true,
            right = true,
            ruleColor = DatumTokens.ruleActiveColor(theme),
            // Round-8 M-3: the token was computed into a dead val and never applied —
            // the capsule stayed sharp-cornered while the Theme Studio skeleton and the
            // Surfaces presets rendered it. hairlineBorder clamps each free corner to
            // the DATUM 0-4dp ceiling, matching the skeleton's own coercion.
            freeCornerTopLeftDp = theme.capsuleCornerDp.toFloat(),
            freeCornerTopRightDp = theme.capsuleCornerDp.toFloat(),
            freeCornerBottomLeftDp = theme.capsuleCornerDp.toFloat(),
            freeCornerBottomRightDp = theme.capsuleCornerDp.toFloat()
        )

        val iconPx = context.dp(cfg.iconDp)
        val iconHolder = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
        }
        val customSvg = if (cfg.iconKey.isNotBlank()) AssetRepository.getCachedSvg(context, cfg.iconKey) else null
        if (customSvg != null) {
            iconHolder.addView(
                SvgCanvasView(context, customSvg, accent, expandLeft),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            )
        } else if (cfg.iconKey.isNotBlank()) {
            val svgView = SvgCanvasView(context, mirrorHorizontal = expandLeft)
            iconHolder.addView(svgView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            AssetRepository.loadIconSvg(context, cfg.iconKey) { parsed ->
                if (parsed != null && svgView.isAttachedToWindow) svgView.setSvg(parsed, accent, expandLeft)
            }
        } else {
            val glyphView = object : View(context) {
                private val d = GlyphDrawable(
                    TrayGlyph.SEARCH,
                    safeColor(theme.textPrimary),
                    accent,
                    active = isResultsVisible,
                    mirrorHorizontal = expandLeft
                )
                private val b = Rect() // reused per-draw (L-1)
                override fun onDraw(canvas: Canvas) {
                    b.set(0, 0, width, height)
                    d.bounds = b
                    d.draw(canvas)
                }
            }
            iconHolder.addView(glyphView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        if (!showPill) {
            capsuleContainer.gravity = Gravity.CENTER
            capsuleContainer.setPadding(0, 0, 0, 0)
            capsuleContainer.isFocusable = true
            capsuleContainer.addView(iconHolder)
            capsuleContainer.setOnClickListener {
                if (store.runtime.touchEditMode) {
                    val loc = IntArray(2)
                    capsuleContainer.getLocationOnScreen(loc)
                    showCapsuleContextMenu(loc[0] + capsuleContainer.width / 2f, loc[1] + capsuleContainer.height / 2f)
                } else {
                    focusAndOpen()
                }
            }
        } else {
            capsuleContainer.gravity = Gravity.CENTER_VERTICAL
            capsuleContainer.setPadding(context.dp(12), context.dp(4), context.dp(12), context.dp(4))

            val et = EditText(context).apply {
                hint = "Search apps, settings..."
                textSize = cfg.textSp.toFloat()
                setSingleLine(true)
                gravity = if (expandLeft) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.START or Gravity.CENTER_VERTICAL
                imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                background = null
                setTextColor(DatumTokens.inkColor(theme))
                setHintTextColor(DatumTokens.inkMutedColor(theme))
                setPadding(context.dp(if (expandLeft) 6 else 10), 0, context.dp(if (expandLeft) 10 else 6), 0)
                if (currentQuery.isNotEmpty()) {
                    setText(currentQuery)
                    setSelection(currentQuery.length)
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }

            val clr = object : View(context) {
                private val d = GlyphDrawable(TrayGlyph.CLOSE, safeColor(theme.textMuted), accent)
                private val b = Rect() // reused per-draw (L-1)
                override fun onDraw(canvas: Canvas) {
                    val p = context.dp(3)
                    b.set(p, p, width - p, height - p)
                    d.bounds = b
                    d.draw(canvas)
                }
            }.apply {
                visibility = if (currentQuery.isNotEmpty()) VISIBLE else GONE
                layoutParams = LinearLayout.LayoutParams(context.dp(22), context.dp(22))
                setOnClickListener {
                    et.setText("")
                    currentQuery = ""
                    runQuery("")
                }
            }

            if (expandLeft) {
                capsuleContainer.addView(clr)
                capsuleContainer.addView(et)
                capsuleContainer.addView(iconHolder)
            } else {
                capsuleContainer.addView(iconHolder)
                capsuleContainer.addView(et)
                capsuleContainer.addView(clr)
            }

            et.setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    dismissScrim.visibility = VISIBLE
                    if (store.runtime.hasKeyboard) {
                        et.post {
                            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                            imm?.hideSoftInputFromWindow(et.windowToken, 0)
                        }
                    }
                    // Round-15 R8: skip runQuery for the programmatic L-6 restore focus
                    // (see rebuildCapsuleView) — only a genuine user focus runs the query.
                    if (suppressFocusRunQuery) return@setOnFocusChangeListener
                    runQuery(et.text?.toString().orEmpty())
                }
            }
            et.setOnClickListener {
                if (store.runtime.touchEditMode) {
                    val loc = IntArray(2)
                    capsuleContainer.getLocationOnScreen(loc)
                    showCapsuleContextMenu(loc[0] + capsuleContainer.width / 2f, loc[1] + capsuleContainer.height / 2f)
                } else {
                    dismissScrim.visibility = VISIBLE
                    runQuery(et.text?.toString().orEmpty())
                }
            }
            et.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    currentQuery = s?.toString().orEmpty()
                    clr.visibility = if (currentQuery.isNotEmpty()) VISIBLE else GONE
                    if (et.hasFocus() || isResultsVisible) runQuery(currentQuery)
                }
                override fun afterTextChanged(s: Editable?) {}
            })
            et.setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (keyCode) {
                        KeyEvent.KEYCODE_ESCAPE -> { collapseAndClear(); true }
                        KeyEvent.KEYCODE_DPAD_UP -> { stepSelection(up = true); true }
                        KeyEvent.KEYCODE_DPAD_DOWN -> { stepSelection(up = false); true }
                        KeyEvent.KEYCODE_ENTER -> { executeSelectedResult(); true }
                        else -> false
                    }
                } else false
            }
            et.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_SEARCH) {
                    executeSelectedResult(); true
                } else false
            }
            // r11 L-12: no desktop context menu on the EditText itself — consuming the
            // touch long-press here killed the platform paste/select menu, leaving
            // touch-only users no way to paste into the search field. The capsule
            // container keeps the menu.
            searchInput = et
            clearButton = clr
            capsuleContainer.setOnClickListener {
                if (store.runtime.touchEditMode) {
                    val loc = IntArray(2)
                    capsuleContainer.getLocationOnScreen(loc)
                    showCapsuleContextMenu(loc[0] + capsuleContainer.width / 2f, loc[1] + capsuleContainer.height / 2f)
                } else {
                    focusAndOpen()
                }
            }
        }

        capsuleContainer.attachDesktopContextMenu { x, y -> showCapsuleContextMenu(x, y) }

        // Round-14 L-6 twin: restore the typing session across the rebuild (the IME
        // returns only when the user deliberately summoned it — the r11 discipline).
        if (restoreFocus) {
            searchInput?.let { et ->
                // Round-15 R8: suppress the focus listener's runQuery around the
                // programmatic re-focus — it fired with the restored query text and
                // reset selectedIndex=0 + scroll-to-top on a mid-typing rebuild that
                // is NOT a new query (DPAD-selected row and scroll position lost on a
                // touchEditMode sig flip).
                suppressFocusRunQuery = true
                et.requestFocus()
                suppressFocusRunQuery = false
                if (!store.runtime.hasKeyboard && imeWasUp) {
                    et.post {
                        if (et.isAttachedToWindow && et.hasFocus() && !store.runtime.hasKeyboard) {
                            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                            imm?.showSoftInput(et, 0)
                        }
                    }
                }
            }
        }
    }

    private fun positionCapsule() {
        if (width <= 0 || height <= 0) return
        val isTv = store.layout.activeProfile == ScaleProfileMode.TV
        val anchors = DatumAnchors.compute(context, width, height, isTv)
        // Pill width follows SearchCapsuleConfig.widthDp (user-tunable, JSON-persisted,
        // 130–560dp; icon mode uses the icon square) instead of a hardcoded 1/3 viewport —
        // matching computeTargetCapsuleWidthPx() and the expand-left heuristic.
        val capW = computeTargetCapsuleWidthPx().coerceAtMost(width)
        val capH = computeTargetCapsuleHeightPx().coerceAtLeast(context.dp(44))

        val left = if (anchors.isCompactWidth) 0 else (width - capW - context.dp(120)).coerceIn(0, max(0, width - capW))
        val top = 0

        val lp = (capsuleContainer.layoutParams as? LayoutParams) ?: LayoutParams(capW, capH)
        lp.width = capW
        lp.height = capH
        // Round-8 L-4: absolute physical LEFT + physical margins. The old
        // Gravity.START flipped to the trailing edge under RTL while leftMargin stayed
        // physical, pinning the capsule flush against the wrong screen edge with the
        // 120dp inset lost — the welded chrome is non-mirrored by design (same choice
        // as the dock hover label).
        lp.gravity = Gravity.TOP or Gravity.LEFT
        lp.leftMargin = left
        lp.topMargin = top
        capsuleContainer.layoutParams = lp
    }

    private fun showCapsuleContextMenu(rawX: Float, rawY: Float) {
        val cfg = store.layout.search
        val nextMode = if (cfg.mode == SearchCapsuleMode.PILL) SearchCapsuleMode.ICON_ONLY else SearchCapsuleMode.PILL
        val nextModeLabel = if (nextMode == SearchCapsuleMode.ICON_ONLY) "Mode → Icon-Only" else "Mode → Icon + Pill"

        val actions = listOf(
            ContextAction("Choose Icon (Iconify)") { onRequestIconPicker() },
            // r11 L-8: the toggle those computed vals were built for — without this
            // entry, capsule mode was unreachable in-app (settable only via JSON import)
            // and nextMode/nextModeLabel were dead code.
            ContextAction(nextModeLabel) {
                store.updateLayout { st -> st.copy(search = st.search.copy(mode = nextMode)) }
            },
            ContextAction("Search Settings", dividerAbove = true) { onOpenSettingsSection("search") },
            // Capsule is welded flush below Band 1 by design; only its geometry is user-tunable.
            ContextAction("Reset Size") {
                store.updateLayout { st ->
                    st.copy(search = st.search.copy(widthDp = 224, iconDp = 20, textSp = 14))
                }
            },
            ContextAction("Hide Search Capsule", destructive = true, dividerAbove = true) {
                store.updateLayout { it.copy(searchEnabled = false) }
            }
        )
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun runQuery(rawQuery: String) {
        val q = rawQuery.trim().lowercase(Locale.getDefault())
        val items = ArrayList<SearchResultItem>()

        // Mirrors the Settings drawer's 7 collapsible sections (ids, real titles,
        // keywords) so search can deep-link into every section, including the
        // previously-unfindable "Workspace chrome" and "Display, audio & Linux".
        val settingsIndex = listOf(
            Triple("visibility", "Workspace chrome", "show hide status tray dock strip search app drawer start menu ubuntu grid visibility"),
            Triple("grid", "Grid & tiles", "grid rows cols padding radius subgrid hero quadrant spacing corner scale preset"),
            Triple("search", "Search", "search pill icon width expand left position capsule"),
            Triple("tray", "Status Tray", "status tray clock wifi bluetooth power gear reorder battery volume 24h date"),
            Triple("dock", "Dock", "dock bottom left right pinned apps icon size opacity hover labels"),
            Triple("theme", "Theme", "theme studio palette presets wallpaper accent colors json"),
            Triple("system", "Display, audio & Linux", "display audio linux safe margin profile distro notification bridge glass wallpaper json drop folder")
        )

        val systemActions = buildList {
            if (store.runtime.entropicLinuxInstalled) {
                add(SearchResultItem(
                    "act_linux_console",
                    "EntropicLinux Console",
                    "Linux Hypervisor • ${store.runtime.entropicDistros.size} deployed",
                    SearchResultKind.SYSTEM_ACTION,
                    0,
                    glyph = TrayGlyph.LINUX
                ) { EntropicLinuxBridge.openConsole(context) })
            }
            add(SearchResultItem("act_cast", "Cast Display", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.CAST) { hardware.openCastSurface() })
            add(SearchResultItem("act_wifi", "Wi-Fi & Internet Panel", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.WIFI) { hardware.openInternetPanel() })
            add(SearchResultItem("act_bt", "Bluetooth & Peripherals", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.BLUETOOTH) { hardware.openBluetoothSettings() })
            add(SearchResultItem("act_audio_setup", "Audio Routing Setup Wizard", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.VOLUME) { onOpenAudioWizard() })
            add(SearchResultItem("act_audio_reset", "Reset Audio Route", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.RESET) { hardware.resetAudioRoute() })
            add(SearchResultItem("act_all_apps", "App Drawer (Start / Ubuntu)", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.APP_GRID) { onOpenAllApps() })
            add(SearchResultItem("act_home", "Default Home App", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.GEAR) { hardware.openHomeSettings() })
            add(SearchResultItem("act_sleep", "Sleep Display", "Power Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.POWER) {
                hardware.executePower(PowerAction.SLEEP) {
                    DesktopDialogs.showAccessibilityPrompt(context, store.theme, hardware)
                }
            })
        }

        val allApps = AppCatalog.loadLaunchableApps(context)

        if (q.isEmpty()) {
            items.addAll(systemActions.take(4))
            val dockIds = store.layout.dockPackages.map { store.resolvedDockIdentity(it) }.toSet()
            allApps.filter { app ->
                dockIds.contains(store.resolvedDockIdentity(app.launchKey))
            }.take(4).forEach { app ->
                val sub = if (app.isEntropicDistro) "Linux • Dock" else "App • Dock"
                items.add(SearchResultItem("app_${app.launchKey}", app.label, sub, SearchResultKind.APP, 10, appIcon = app.icon) {
                    AppCatalog.launch(context, app.launchKey)
                })
            }
            if (items.size < 8) {
                allApps
                    .filter { app -> app.isEntropicDistro && items.none { it.id == "app_${app.launchKey}" } }
                    .take(3)
                    .forEach { app ->
                        val tag = if (app.isRunning) "Linux • LIVE" else "Linux System"
                        items.add(SearchResultItem("app_${app.launchKey}", app.label, tag, SearchResultKind.APP, 9, appIcon = app.icon) {
                            AppCatalog.launch(context, app.launchKey)
                        })
                    }
            }
            if (items.size < 8) {
                allApps
                    .filter { app -> items.none { it.id == "app_${app.launchKey}" } }
                    .take(8 - items.size)
                    .forEach { app ->
                        val sub = when {
                            app.isEntropicDistro && app.isRunning -> "Linux • LIVE"
                            app.isEntropicDistro -> "Linux System"
                            else -> "App"
                        }
                        items.add(SearchResultItem("app_${app.launchKey}", app.label, sub, SearchResultKind.APP, 5, appIcon = app.icon) {
                            AppCatalog.launch(context, app.launchKey)
                        })
                    }
            }
        } else {
            allApps.forEach { app ->
                val meta = if (app.isEntropicDistro) "linux distro ${app.distroId} ${app.badgeText}" else app.packageName
                val s = fuzzyScore(q, app.label, meta)
                if (s > 0) {
                    val subtitle = when {
                        app.isEntropicDistro && app.isRunning -> "EntropicLinux • LIVE"
                        app.isEntropicDistro -> "EntropicLinux • ${app.distroId}"
                        app.badgeText.isNotBlank() -> "App • ${app.badgeText}"
                        else -> "App • ${app.packageName}"
                    }
                    items.add(SearchResultItem("app_${app.launchKey}", app.label, subtitle, SearchResultKind.APP, s + 12, appIcon = app.icon) {
                        AppCatalog.launch(context, app.launchKey)
                    })
                }
            }
            settingsIndex.forEach { (secId, title, keywords) ->
                val s = fuzzyScore(q, title, keywords)
                if (s > 0) items.add(SearchResultItem("set_$secId", title, "Setting", SearchResultKind.SETTING, s + 8, glyph = TrayGlyph.GEAR) {
                    onOpenSettingsSection(secId)
                })
            }
            systemActions.forEach { act ->
                val s = fuzzyScore(q, act.title, act.subtitle)
                if (s > 0) items.add(act.copy(score = s + 6))
            }
            items.sortWith(compareByDescending<SearchResultItem> { it.score }.thenBy { it.title.lowercase(Locale.getDefault()) })
        }

        currentResults = items.take(24)
        selectedIndex = 0
        isResultsVisible = true
        positionAndRenderResults()
        // r11 M-4: only a NEW query snaps to the top; selection stepping scrolls its
        // row into view instead of resetting the scroll.
        resultsScroll.post { resultsScroll.scrollTo(0, 0) }
    }

    private fun fuzzyScore(query: String, primary: String, secondary: String): Int {
        val p = primary.lowercase(Locale.getDefault())
        val s = secondary.lowercase(Locale.getDefault())
        if (p == query) return 120
        if (p.startsWith(query)) return 95
        if (p.split(' ', '-', '_', '.').any { it.startsWith(query) }) return 80
        if (p.contains(query)) return 64
        if (s.contains(query)) return 44
        var qi = 0
        for (ch in p) {
            if (ch == query[qi]) {
                qi++
                if (qi == query.length) return 32
            }
        }
        return 0
    }

    private fun positionAndRenderResults() {
        if (width <= 0 || height <= 0 || !isResultsVisible) return
        val theme = store.theme
        val capLp = capsuleContainer.layoutParams as? LayoutParams ?: return
        val resW = capLp.width.coerceAtLeast(context.dp(240)).coerceAtMost(width)
        val resTop = capLp.topMargin + max(capsuleContainer.height, capLp.height)
        val rowHeightPx = context.dp(46)
        val maxH = (height - resTop).coerceAtLeast(context.dp(80))
        val desiredH = (max(1, currentResults.size) * rowHeightPx + context.dp(20)).coerceIn(context.dp(74), min(context.dp(380), maxH))

        resultsCard.visibility = VISIBLE
        resultsCard.setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        resultsCard.background = DatumDrawables.hairlineBorder(
            context = context,
            bgColor = DatumTokens.plateColor(theme),
            top = false,
            bottom = true,
            left = true,
            right = true,
            ruleColor = DatumTokens.ruleActiveColor(theme),
            freeCornerBottomLeftDp = DatumTokens.RADIUS_WELL_DP,
            freeCornerBottomRightDp = DatumTokens.RADIUS_WELL_DP
        )

        val lp = (resultsCard.layoutParams as? LayoutParams) ?: LayoutParams(resW, desiredH)
        lp.width = resW
        lp.height = desiredH
        lp.gravity = Gravity.TOP or Gravity.LEFT // L-4: absolute physical, mirrors the capsule
        lp.leftMargin = capLp.leftMargin.coerceIn(0, max(0, width - resW))
        lp.topMargin = resTop
        resultsCard.layoutParams = lp

        renderResultRows()
    }

    // r11 M-4: the rendered row views, so keyboard selection can scroll its row into view.
    private var resultRowViews: List<View> = emptyList()

    private fun renderResultRows() {
        val theme = store.theme
        val accent = safeColor(theme.accent)
        resultsList.removeAllViews()

        if (currentResults.isEmpty()) {
            resultRowViews = emptyList()
            resultsList.addView(TextView(context).apply {
                text = "No matching apps, settings, or actions"
                textSize = 12.5f
                setTextColor(safeColor(theme.textMuted))
                gravity = Gravity.CENTER
                setPadding(context.dp(12), context.dp(16), context.dp(12), context.dp(16))
            })
            return
        }

        val ruleCol = DatumTokens.ruleColor(theme)
        val signalCol = DatumTokens.signalColor(theme)
        val signalWash = DatumTokens.signalWashColor(theme)
        val hoverFill = DatumTokens.hoverPlateColor(theme)
        val inkCol = DatumTokens.inkColor(theme)
        val rows = ArrayList<View>()

        (0..currentResults.lastIndex).forEach { rankIdx ->
            val item = currentResults[rankIdx]
            val selected = rankIdx == selectedIndex

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(12), context.dp(9), context.dp(12), context.dp(9))
                val idleBg = if (selected) {
                    DatumDrawables.selectionRow(
                        context = context,
                        bgColor = Color.TRANSPARENT,
                        signalWash = signalWash,
                        signalColor = signalCol,
                        bottomRuleColor = ruleCol
                    )
                } else {
                    DatumDrawables.hairlineBorder(
                        context = context,
                        bgColor = Color.TRANSPARENT,
                        bottom = true,
                        ruleColor = ruleCol
                    )
                }
                val hoverBg = DatumDrawables.selectionRow(
                    context = context,
                    bgColor = hoverFill,
                    signalWash = signalWash,
                    signalColor = signalCol,
                    bottomRuleColor = ruleCol
                )
                background = idleBg
                setOnHoverListener { _, e ->
                    when (e.actionMasked) {
                        MotionEvent.ACTION_HOVER_ENTER -> background = hoverBg
                        MotionEvent.ACTION_HOVER_EXIT -> background = idleBg
                    }
                    false
                }
                setOnClickListener {
                    collapseAndClear()
                    item.onExecute()
                }
            }

            val iconSize = context.dp(24)
            if (item.appIcon != null) {
                // Monochrome vector mask — same standardized icon treatment as the app
                // drawer, dock, and workspace tiles (never the raw full-color icon).
                row.addView(ImageView(context).apply {
                    setImageDrawable(
                        VectorMaskHelper.createMaskedDrawable(
                            context = context,
                            // Round-7 L-9: cache under the bare launch key like every
                            // other surface — item.id ("app_<launchKey>") duplicated
                            // bitmap entries inside the 8MB mask LRU and halved cache
                            // coverage for the same icons.
                            cacheKey = item.id.removePrefix("app_"),
                            drawable = item.appIcon,
                            sizePx = iconSize,
                            tintColor = inkCol
                        )
                    )
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = context.dp(10) }
                })
            } else {
                val g = item.glyph ?: TrayGlyph.SEARCH
                row.addView(object : View(context) {
                    private val drawable = GlyphDrawable(g, DatumTokens.inkSecondaryColor(theme), signalCol, active = false)
                    private val b = Rect() // reused per-draw (L-1)
                    override fun onDraw(canvas: Canvas) {
                        val p = context.dp(3)
                        b.set(p, p, width - p, height - p)
                        drawable.bounds = b
                        drawable.draw(canvas)
                    }
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = context.dp(10) }
                })
            }

            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = item.title
                textSize = 13.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(DatumTokens.inkColor(theme))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            textCol.addView(TextView(context).apply {
                text = item.subtitle
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                setTextColor(DatumTokens.inkSecondaryColor(theme))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(textCol)

            val tagText = when (item.kind) {
                SearchResultKind.APP -> "App"
                SearchResultKind.SETTING -> "Setting"
                SearchResultKind.SYSTEM_ACTION -> "Action"
            }
            row.addView(TextView(context).apply {
                text = tagText
                textSize = 10.5f
                typeface = Typeface.MONOSPACE
                setTextColor(if (selected) signalCol else DatumTokens.inkMutedColor(theme))
                setPadding(context.dp(6), 0, 0, 0)
            })

            rows.add(row)
            resultsList.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        resultRowViews = rows
    }

    private fun stepSelection(up: Boolean) {
        if (currentResults.isEmpty()) return
        selectedIndex = (selectedIndex + if (up) -1 else 1).coerceIn(0, currentResults.lastIndex)
        renderResultRows()
        // r11 M-4: keep the selected row on screen — the card holds up to 24 rows of
        // ~46dp in at most 380dp, so selection can step past the viewport and ENTER
        // would launch an app the user never saw highlighted.
        resultsScroll.post {
            resultRowViews.getOrNull(selectedIndex)?.let { row ->
                val target = (row.top + row.height / 2 - resultsScroll.height / 2).coerceAtLeast(0)
                resultsScroll.smoothScrollTo(0, target)
            }
        }
    }

    private fun executeSelectedResult() {
        val item = currentResults.getOrNull(selectedIndex) ?: return
        collapseAndClear()
        item.onExecute()
    }
}
