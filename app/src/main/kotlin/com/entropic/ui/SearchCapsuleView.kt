package com.entropic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.abs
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

data class SearchResultsPlacement(
    val bounds: Rect,
    val expandUpward: Boolean
)

/**
 * Pure AABB collision and midpoint-axis solver for the Floating Search Capsule.
 */
object SearchGeometrySolver {

    fun computeSafeZone(
        viewportW: Int,
        viewportH: Int,
        safeMarginPx: Int,
        topBarRect: Rect,
        dockRect: Rect?,
        dockEnabled: Boolean,
        dockPosition: DockPosition,
        gapPx: Int
    ): Rect {
        val left = safeMarginPx
        val top = max(safeMarginPx, topBarRect.bottom + gapPx)
        val right = max(left + 120, viewportW - safeMarginPx)
        val bottom = max(top + 120, viewportH - safeMarginPx)
        val safe = Rect(left, top, right, bottom)

        if (dockEnabled && dockRect != null && !dockRect.isEmpty) {
            when (dockPosition) {
                DockPosition.BOTTOM -> safe.bottom = max(safe.top + 80, min(safe.bottom, dockRect.top - gapPx))
                DockPosition.LEFT -> safe.left = min(safe.right - 120, max(safe.left, dockRect.right + gapPx))
                DockPosition.RIGHT -> safe.right = max(safe.left + 120, min(safe.right, dockRect.left - gapPx))
            }
        }
        return safe
    }

    fun computeDockLeftAnchor(
        viewportW: Int,
        viewportH: Int,
        capsuleW: Int,
        capsuleH: Int,
        safeMarginPx: Int,
        topBarRect: Rect,
        dockRect: Rect?,
        dockEnabled: Boolean,
        dockPosition: DockPosition,
        gapPx: Int
    ): Pair<Int, Int> {
        val safeTop = max(safeMarginPx, topBarRect.bottom + gapPx)
        val maxLeft = max(safeMarginPx, viewportW - safeMarginPx - capsuleW)
        val maxTop = max(safeTop, viewportH - safeMarginPx - capsuleH)

        if (dockEnabled && dockRect != null && !dockRect.isEmpty) {
            return when (dockPosition) {
                DockPosition.BOTTOM -> {
                    val x = dockRect.left.coerceIn(safeMarginPx, maxLeft)
                    val y = (dockRect.top - capsuleH - gapPx).coerceIn(safeTop, maxTop)
                    x to y
                }
                DockPosition.LEFT -> {
                    val x = (dockRect.right + gapPx).coerceIn(safeMarginPx, maxLeft)
                    val y = maxTop
                    x to y
                }
                DockPosition.RIGHT -> {
                    val x = safeMarginPx.coerceIn(safeMarginPx, maxLeft)
                    val y = maxTop
                    x to y
                }
            }
        }
        return safeMarginPx.coerceIn(safeMarginPx, maxLeft) to maxTop
    }

    fun computeResultsPlacement(
        viewportW: Int,
        viewportH: Int,
        safeZone: Rect,
        capsuleRect: Rect,
        minPanelW: Int,
        desiredPanelH: Int,
        gapPx: Int
    ): SearchResultsPlacement {
        val midpointY = viewportH / 2
        val expandUpward = capsuleRect.centerY() >= midpointY

        val targetW = max(capsuleRect.width(), minPanelW).coerceAtMost(max(140, safeZone.width()))
        val anchorRight = capsuleRect.centerX() >= viewportW / 2
        val rawLeft = if (anchorRight) capsuleRect.right - targetW else capsuleRect.left
        val maxLeft = max(safeZone.left, safeZone.right - targetW)
        val clampedLeft = rawLeft.coerceIn(safeZone.left, maxLeft)
        val clampedRight = clampedLeft + targetW

        return if (expandUpward) {
            val bottom = min(capsuleRect.top - gapPx, safeZone.bottom).coerceAtLeast(safeZone.top + 80)
            val availH = max(80, bottom - safeZone.top)
            val finalH = min(desiredPanelH, availH)
            SearchResultsPlacement(
                bounds = Rect(clampedLeft, bottom - finalH, clampedRight, bottom),
                expandUpward = true
            )
        } else {
            val top = max(capsuleRect.bottom + gapPx, safeZone.top).coerceAtMost(max(safeZone.top, safeZone.bottom - 80))
            val availH = max(80, safeZone.bottom - top)
            val finalH = min(desiredPanelH, availH)
            SearchResultsPlacement(
                bounds = Rect(clampedLeft, top, clampedRight, top + finalH),
                expandUpward = false
            )
        }
    }
}

/**
 * Custom capsule container that intercepts touch-drag gestures cleanly when
 * capsuleMoveMode or touchEditMode drag is active, preventing EditText/children
 * from swallowing ACTION_DOWN.
 */
private class DraggableCapsuleLayout(
    context: Context,
    var isDragCaptureEnabled: () -> Boolean,
    var onDragStart: (rawX: Float, rawY: Float) -> Unit,
    var onDragMove: (rawX: Float, rawY: Float) -> Unit,
    var onDragEnd: () -> Unit
) : LinearLayout(context) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var dragging = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isDragCaptureEnabled()) return super.onInterceptTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                dragging = false
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && (abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop)) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onDragStart(downRawX, downRawY)
                    return true
                }
                return dragging
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                return false
            }
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDragCaptureEnabled()) return super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                dragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
                onDragStart(downRawX, downRawY)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) {
                    dragging = true
                    onDragStart(downRawX, downRawY)
                }
                onDragMove(event.rawX, event.rawY)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging) {
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    onDragEnd()
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}

/**
 * Full-viewport overlay hosting:
 * 1. Floating Search Capsule (axis-aware expansion & leftward right-side pill growth)
 * 2. Midpoint axis-aware, AABB collision-clamped results panel
 * 3. Drag/move guide layer with magnetic dock-left snap & persistent drop coordinates
 */
class SearchCapsuleOverlay(
    context: Context,
    private val store: EntropicStore,
    private val hardware: HardwareBridge,
    private val onOpenSettingsSection: (String) -> Unit,
    private val onOpenAudioWizard: () -> Unit,
    private val onRequestIconPicker: () -> Unit,
    private val onOpenAllApps: () -> Unit,
    private val onOpenThemeStudio: () -> Unit = {}
) : FrameLayout(context) {

    private var topBarRect = Rect()
    private var dockRect: Rect? = null

    private var isIconModeExpanded = false
    private var isResultsVisible = false
    private var currentQuery = ""
    private var currentResults: List<SearchResultItem> = emptyList()
    private var selectedIndex = 0
    private var lastExpandUpward = true

    // Move-mode rollback & drag state
    private var preMoveConfig: SearchCapsuleConfig? = null
    private var dragRawX = 0f
    private var dragRawY = 0f
    private var dragStartLeft = 0
    private var dragStartTop = 0
    private var moveLeft = 0
    private var moveTop = 0
    private var snappedToDockLeft = false
    private var isRightAxisExpanded = false

    private var lastBuildSignature = ""

    private val dismissScrim = View(context).apply {
        visibility = GONE
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { collapseAndClear() }
    }

    private val moveGuideCanvas = object : View(context) {
        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = context.spF(11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        }

        override fun onDraw(canvas: Canvas) {
            if (!store.runtime.capsuleMoveMode || width <= 0 || height <= 0) return
            val theme = store.theme
            val layoutState = store.layout
            val accent = safeColor(theme.accent)
            val safePx = context.dp(layoutState.scales.tvSafeMarginDp)
            val safeZone = SearchGeometrySolver.computeSafeZone(
                width, height, safePx, topBarRect, dockRect,
                layoutState.dockEnabled, layoutState.dockPosition, context.dp(10)
            )

            canvas.drawColor(Color.argb(95, 0, 0, 0))

            // Safe bounds
            guidePaint.color = withAlpha(safeColor(theme.border), 210)
            guidePaint.strokeWidth = context.dpF(1.2f)
            canvas.drawRect(
                safeZone.left.toFloat(), safeZone.top.toFloat(),
                safeZone.right.toFloat(), safeZone.bottom.toFloat(),
                guidePaint
            )

            // Horizontal midpoint flip axis
            val midY = height * 0.5f
            guidePaint.color = withAlpha(accent, 175)
            guidePaint.strokeWidth = context.dpF(1.5f)
            canvas.drawLine(safeZone.left.toFloat(), midY, safeZone.right.toFloat(), midY, guidePaint)

            // Vertical expansion axis
            val midX = width * 0.5f
            guidePaint.color = withAlpha(safeColor(theme.accentSecondary), 165)
            guidePaint.strokeWidth = context.dpF(1.5f)
            canvas.drawLine(midX, safeZone.top.toFloat(), midX, safeZone.bottom.toFloat(), guidePaint)

            labelPaint.color = withAlpha(accent, 220)
            canvas.drawText(
                "Drag anywhere to drop • Left = expands right • Right = expands left",
                safeZone.left + context.dpF(10f),
                midY - context.dpF(8f),
                labelPaint
            )

            // Dock-left magnetic snap target
            val capW = max(capsuleContainer.width, computeTargetCapsuleWidthPx())
            val capH = max(capsuleContainer.height, computeTargetCapsuleHeightPx())
            val (snapX, snapY) = SearchGeometrySolver.computeDockLeftAnchor(
                width, height, capW, capH, safePx, topBarRect, dockRect,
                layoutState.dockEnabled, layoutState.dockPosition, context.dp(10)
            )
            val snapRect = RectF(
                snapX.toFloat(), snapY.toFloat(),
                (snapX + capW).toFloat(), (snapY + capH).toFloat()
            )
            fillPaint.color = withAlpha(accent, if (snappedToDockLeft) 58 else 22)
            canvas.drawRoundRect(snapRect, context.dpF(14f), context.dpF(14f), fillPaint)
            guidePaint.color = if (snappedToDockLeft) accent else withAlpha(accent, 140)
            canvas.drawRoundRect(snapRect, context.dpF(14f), context.dpF(14f), guidePaint)
        }
    }.apply {
        visibility = GONE
        isClickable = true
        setOnClickListener { confirmMoveMode() }
    }

    private val moveBanner = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        elevation = context.dpF(18f)
    }

    private val resultsCard = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        visibility = GONE
        elevation = context.dpF(18f)
    }
    private val resultsScroll = ScrollView(context).apply { isVerticalScrollBarEnabled = true }
    private val resultsList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private val capsuleContainer = DraggableCapsuleLayout(
        context = context,
        isDragCaptureEnabled = { store.runtime.capsuleMoveMode || store.runtime.touchEditMode },
        onDragStart = { rx, ry ->
            if (!store.runtime.capsuleMoveMode) {
                enterMoveMode(recordUndoSnapshot = true)
            }
            dragRawX = rx
            dragRawY = ry
            dragStartLeft = moveLeft
            dragStartTop = moveTop
        },
        onDragMove = { rx, ry ->
            val dx = (rx - dragRawX).toInt()
            val dy = (ry - dragRawY).toInt()
            applyMovePosition(dragStartLeft + dx, dragStartTop + dy)
        },
        onDragEnd = {
            commitCurrentMovePosition(exitMoveMode = false)
        }
    ).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        elevation = context.dpF(12f)
        isLongClickable = false
    }

    private var searchInput: EditText? = null
    private var clearButton: View? = null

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
        addView(moveGuideCanvas, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(moveBanner, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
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

        if (layoutState.searchPlacement == SearchPlacement.HIDDEN) {
            visibility = GONE
            collapseAndClear()
            return
        }
        val showFloatingIdle = layoutState.searchPlacement == SearchPlacement.FLOATING
        if (!showFloatingIdle && !isResultsVisible && !isIconModeExpanded && !rt.capsuleMoveMode && searchInput?.hasFocus() != true) {
            visibility = GONE
            return
        }
        visibility = VISIBLE

        val showPill = layoutState.search.mode == SearchCapsuleMode.PILL || isIconModeExpanded || rt.capsuleMoveMode
        val expectedExpandLeft = computeExpandedLeftForCurrentAxis()

        val sig = buildString {
            append(theme.capsuleBg).append('|').append(theme.capsuleAlpha).append('|')
            append(theme.capsuleCornerDp).append('|').append(theme.accent).append('|')
            append(theme.border).append('|').append(theme.textPrimary).append('|').append(theme.textMuted).append('|')
            append(layoutState.search.mode.name).append('|').append(layoutState.search.iconKey).append('|')
            append(layoutState.search.widthDp).append('|').append(layoutState.search.iconDp).append('|')
            append(layoutState.search.textSp).append('|').append(layoutState.search.expandLeftOnRight).append('|')
            append(showPill).append('|').append(expectedExpandLeft).append('|')
            append(rt.capsuleMoveMode).append('|').append(rt.touchEditMode)
        }

        if (sig != lastBuildSignature) {
            lastBuildSignature = sig
            isRightAxisExpanded = expectedExpandLeft
            rebuildCapsuleView(showPill, expectedExpandLeft)
        }

        syncMoveModeChrome()
        positionCapsule()
        if (isResultsVisible && !rt.capsuleMoveMode) {
            positionAndRenderResults()
        }
    }

    private fun computeExpandedLeftForCurrentAxis(): Boolean {
        val cfg = store.layout.search
        if (!cfg.expandLeftOnRight || width <= 0) return false
        val capW = computeTargetCapsuleWidthPx()
        val centerX = if (store.runtime.capsuleMoveMode) {
            moveLeft + capW * 0.5f
        } else if (cfg.pinnedAboveDockLeft) {
            val safePx = context.dp(store.layout.scales.tvSafeMarginDp)
            val (sx, _) = SearchGeometrySolver.computeDockLeftAnchor(
                width, height, capW, computeTargetCapsuleHeightPx(),
                safePx, topBarRect, dockRect, store.layout.dockEnabled,
                store.layout.dockPosition, context.dp(10)
            )
            sx + capW * 0.5f
        } else {
            val usableW = max(1, width - capW)
            cfg.xFrac * usableW + capW * 0.5f
        }
        return centerX >= width * 0.5f
    }

    fun focusAndOpen() {
        if (store.layout.searchPlacement == SearchPlacement.HIDDEN || store.runtime.capsuleMoveMode) return
        visibility = VISIBLE
        if (store.layout.search.mode == SearchCapsuleMode.ICON_ONLY && !isIconModeExpanded) {
            isIconModeExpanded = true
            lastBuildSignature = ""
        }
        isResultsVisible = true
        syncWithState(topBarRect, dockRect)
        dismissScrim.visibility = VISIBLE
        searchInput?.let { et ->
            et.requestFocus()
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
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

        searchInput?.let { et ->
            if (et.text.isNotEmpty()) et.setText("")
            et.clearFocus()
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

    fun isExpandedOrMoving(): Boolean =
        store.runtime.capsuleMoveMode || isResultsVisible || isIconModeExpanded || (searchInput?.hasFocus() == true)

    fun handleEscape(): Boolean {
        if (store.runtime.capsuleMoveMode) {
            cancelMoveMode()
            return true
        }
        if (isResultsVisible || isIconModeExpanded || currentQuery.isNotEmpty() || searchInput?.hasFocus() == true) {
            collapseAndClear()
            return true
        }
        return false
    }

    fun handleMoveKey(keyCode: Int): Boolean {
        if (!store.runtime.capsuleMoveMode) return false
        val step = context.dp(14)
        return when (keyCode) {
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER -> { confirmMoveMode(); true }
            KeyEvent.KEYCODE_ESCAPE -> { cancelMoveMode(); true }
            KeyEvent.KEYCODE_DPAD_LEFT -> { nudgeMove(-step, 0); true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { nudgeMove(step, 0); true }
            KeyEvent.KEYCODE_DPAD_UP -> { nudgeMove(0, -step); true }
            KeyEvent.KEYCODE_DPAD_DOWN -> { nudgeMove(0, step); true }
            else -> false
        }
    }

    fun getCapsuleScreenRect(): RectF? {
        if (!store.layout.searchEnabled || visibility != VISIBLE || capsuleContainer.width <= 0) return null
        val lp = capsuleContainer.layoutParams as? LayoutParams ?: return null
        return RectF(
            lp.leftMargin.toFloat(),
            lp.topMargin.toFloat(),
            (lp.leftMargin + capsuleContainer.width).toFloat(),
            (lp.topMargin + capsuleContainer.height).toFloat()
        )
    }

    private fun computeTargetCapsuleWidthPx(): Int {
        val cfg = store.layout.search
        val sf = store.layout.scales.scaleFactor
        val showPill = cfg.mode == SearchCapsuleMode.PILL || isIconModeExpanded || store.runtime.capsuleMoveMode
        return if (showPill) context.sdp(cfg.widthDp, sf) else context.sdp(cfg.iconDp + 18, sf)
    }

    private fun computeTargetCapsuleHeightPx(): Int {
        val sf = store.layout.scales.scaleFactor
        return max(context.sdp(32, sf), context.dp(30))
    }

    private fun rebuildCapsuleView(showPill: Boolean, expandLeft: Boolean) {
        val theme = store.theme
        val cfg = store.layout.search
        val moving = store.runtime.capsuleMoveMode
        val accent = safeColor(theme.accent)
        val radiusPx = context.dpF(theme.capsuleCornerDp.toFloat())

        capsuleContainer.removeAllViews()
        searchInput = null
        clearButton = null

        capsuleContainer.background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.capsuleBg), theme.capsuleAlpha))
            cornerRadius = radiusPx
            setStroke(
                context.dp(if (moving) 2 else 1),
                if (moving) accent else withAlpha(safeColor(theme.border), 220)
            )
        }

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
                if (parsed != null) svgView.setSvg(parsed, accent, expandLeft)
            }
        } else {
            val glyphView = object : View(context) {
                private val d = GlyphDrawable(
                    TrayGlyph.SEARCH,
                    safeColor(theme.textPrimary),
                    accent,
                    active = isResultsVisible || moving,
                    mirrorHorizontal = expandLeft
                )
                override fun onDraw(canvas: Canvas) {
                    d.bounds = Rect(0, 0, width, height)
                    d.draw(canvas)
                }
            }
            iconHolder.addView(glyphView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }

        if (!showPill) {
            capsuleContainer.gravity = Gravity.CENTER
            capsuleContainer.setPadding(0, 0, 0, 0)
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
                hint = if (moving) "Drag to drop..." else "Search apps, settings..."
                textSize = cfg.textSp.toFloat()
                setSingleLine(true)
                gravity = if (expandLeft) Gravity.END or Gravity.CENTER_VERTICAL else Gravity.START or Gravity.CENTER_VERTICAL
                imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                background = null
                setTextColor(safeColor(theme.textPrimary))
                setHintTextColor(safeColor(theme.textMuted))
                setPadding(context.dp(if (expandLeft) 6 else 10), 0, context.dp(if (expandLeft) 10 else 6), 0)
                isEnabled = !moving
                if (currentQuery.isNotEmpty()) {
                    setText(currentQuery)
                    setSelection(currentQuery.length)
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            }

            val clr = object : View(context) {
                private val d = GlyphDrawable(TrayGlyph.CLOSE, safeColor(theme.textMuted), accent)
                override fun onDraw(canvas: Canvas) {
                    val p = context.dp(3)
                    d.bounds = Rect(p, p, width - p, height - p)
                    d.draw(canvas)
                }
            }.apply {
                visibility = if (currentQuery.isNotEmpty() && !moving) VISIBLE else GONE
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

            if (!moving) {
                et.setOnFocusChangeListener { _, hasFocus ->
                    if (hasFocus) {
                        dismissScrim.visibility = VISIBLE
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
                et.attachDesktopContextMenu { x, y -> showCapsuleContextMenu(x, y) }
            }

            searchInput = et
            clearButton = clr
            capsuleContainer.setOnClickListener {
                if (!moving) {
                    if (store.runtime.touchEditMode) {
                        val loc = IntArray(2)
                        capsuleContainer.getLocationOnScreen(loc)
                        showCapsuleContextMenu(loc[0] + capsuleContainer.width / 2f, loc[1] + capsuleContainer.height / 2f)
                    } else {
                        focusAndOpen()
                    }
                }
            }
        }

        capsuleContainer.attachDesktopContextMenu { x, y ->
            if (!store.runtime.capsuleMoveMode) showCapsuleContextMenu(x, y)
        }
    }

    fun getReservedBottomInsetPx(dockRect: Rect?): Int {
        if (store.layout.searchPlacement != SearchPlacement.FLOATING || store.runtime.capsuleMoveMode) return 0
        if (store.layout.search.pinnedAboveDockLeft) return 0
        val capH = computeTargetCapsuleHeightPx()
        val clearance = context.dp(12)
        return capH + clearance * 2
    }

    private fun positionCapsule() {
        if (width <= 0 || height <= 0) return
        val layoutState = store.layout
        val cfg = layoutState.search
        val safePx = context.dp(layoutState.scales.tvSafeMarginDp)
        val capW = computeTargetCapsuleWidthPx().coerceAtMost(max(120, width - safePx * 2))
        val capH = computeTargetCapsuleHeightPx()
        val clearancePx = context.dp(12)
        val safeTop = max(safePx, topBarRect.bottom + context.dp(8))
        val maxLeft = max(safePx, width - safePx - capW)
        val safeBottomLimit = if (layoutState.dockEnabled && dockRect != null && !dockRect!!.isEmpty && layoutState.dockPosition == DockPosition.BOTTOM) {
            min(height - safePx - capH, dockRect!!.top - clearancePx - capH)
        } else {
            height - safePx - capH
        }
        val maxTop = max(safeTop, safeBottomLimit)

        val isTopBarTriggered = layoutState.searchPlacement == SearchPlacement.TOP_BAR
        val (left, top) = if (isTopBarTriggered) {
            // Command palette mode triggered from Top Bar: centered cleanly right below Top Bar
            ((width - capW) / 2).coerceIn(safePx, maxLeft) to safeTop
        } else if (store.runtime.capsuleMoveMode) {
            moveLeft.coerceIn(safePx, maxLeft) to moveTop.coerceIn(safeTop, maxTop)
        } else if (cfg.pinnedAboveDockLeft) {
            SearchGeometrySolver.computeDockLeftAnchor(
                width, height, capW, capH, safePx, topBarRect, dockRect,
                layoutState.dockEnabled, layoutState.dockPosition, clearancePx
            )
        } else if (abs(cfg.xFrac - 0.50f) < 0.015f && abs(cfg.yFrac - 0.84f) < 0.03f) {
            // Default centered workstation placement with strict >=12dp clearance above dock
            ((width - capW) / 2).coerceIn(safePx, maxLeft) to maxTop
        } else {
            val usableW = max(1, width - capW)
            val usableH = max(1, height - capH)
            (cfg.xFrac * usableW).toInt().coerceIn(safePx, maxLeft) to
                (cfg.yFrac * usableH).toInt().coerceIn(safeTop, maxTop)
        }

        moveLeft = left
        moveTop = top

        val lp = (capsuleContainer.layoutParams as? LayoutParams) ?: LayoutParams(capW, capH)
        lp.width = capW
        lp.height = capH
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = left
        lp.topMargin = top
        capsuleContainer.layoutParams = lp

        val newExpandLeft = computeExpandedLeftForCurrentAxis()
        if (newExpandLeft != isRightAxisExpanded) {
            lastBuildSignature = ""
            syncWithState(topBarRect, dockRect)
        }
    }

    private fun enterMoveMode(recordUndoSnapshot: Boolean = true) {
        collapseAndClear()
        if (recordUndoSnapshot) store.pushUndoSnapshot()
        preMoveConfig = store.layout.search
        snappedToDockLeft = store.layout.search.pinnedAboveDockLeft
        store.updateRuntime { it.copy(capsuleMoveMode = true) }
        syncMoveModeChrome()
        positionCapsule()
    }

    private fun syncMoveModeChrome() {
        val moving = store.runtime.capsuleMoveMode
        moveGuideCanvas.visibility = if (moving) VISIBLE else GONE
        moveBanner.visibility = if (moving) VISIBLE else GONE
        if (!moving) return

        val theme = store.theme
        moveBanner.removeAllViews()
        moveBanner.setPadding(context.dp(14), context.dp(8), context.dp(10), context.dp(8))
        moveBanner.background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.surfaceBg), 248))
            cornerRadius = context.dpF(14f)
            setStroke(context.dp(1), safeColor(theme.accent))
        }
        val lp = (moveBanner.layoutParams as? LayoutParams) ?: LayoutParams(
            LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL
        )
        lp.topMargin = max(context.dp(12), topBarRect.bottom + context.dp(8))
        moveBanner.layoutParams = lp

        moveBanner.addView(TextView(context).apply {
            text = "Drag to drop • Arrow keys nudge"
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(safeColor(theme.textPrimary))
        })
        moveBanner.addView(makeChipBtn(context, theme, "Snap Dock-Left", accent = false) {
            val layoutState = store.layout
            val safePx = context.dp(layoutState.scales.tvSafeMarginDp)
            val (sx, sy) = SearchGeometrySolver.computeDockLeftAnchor(
                width, height, computeTargetCapsuleWidthPx(), computeTargetCapsuleHeightPx(),
                safePx, topBarRect, dockRect, layoutState.dockEnabled, layoutState.dockPosition, context.dp(10)
            )
            snappedToDockLeft = true
            moveLeft = sx
            moveTop = sy
            positionCapsule()
            moveGuideCanvas.invalidate()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(10) }
        })
        moveBanner.addView(makeChipBtn(context, theme, "Lock", accent = true) {
            confirmMoveMode()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(6) }
        })
        moveBanner.addView(makeChipBtn(context, theme, "Cancel", accent = false) {
            cancelMoveMode()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(6) }
        })
        moveGuideCanvas.invalidate()
    }

    private fun applyMovePosition(targetLeft: Int, targetTop: Int) {
        if (width <= 0 || height <= 0) return
        val layoutState = store.layout
        val safePx = context.dp(layoutState.scales.tvSafeMarginDp)
        val capW = computeTargetCapsuleWidthPx()
        val capH = computeTargetCapsuleHeightPx()
        val safeTop = max(safePx, topBarRect.bottom + context.dp(8))
        val maxLeft = max(safePx, width - safePx - capW)
        val maxTop = max(safeTop, height - safePx - capH)

        var nextL = targetLeft.coerceIn(safePx, maxLeft)
        var nextT = targetTop.coerceIn(safeTop, maxTop)

        val (snapX, snapY) = SearchGeometrySolver.computeDockLeftAnchor(
            width, height, capW, capH, safePx, topBarRect, dockRect,
            layoutState.dockEnabled, layoutState.dockPosition, context.dp(10)
        )
        val snapRadius = context.dp(18)
        if (abs(nextL - snapX) <= snapRadius && abs(nextT - snapY) <= snapRadius) {
            nextL = snapX
            nextT = snapY
            snappedToDockLeft = true
        } else {
            snappedToDockLeft = false
        }

        moveLeft = nextL
        moveTop = nextT
        positionCapsule()
        moveGuideCanvas.invalidate()
    }

    private fun nudgeMove(dx: Int, dy: Int) = applyMovePosition(moveLeft + dx, moveTop + dy)

    private fun commitCurrentMovePosition(exitMoveMode: Boolean) {
        val capW = computeTargetCapsuleWidthPx()
        val capH = computeTargetCapsuleHeightPx()
        val usableW = max(1, width - capW)
        val usableH = max(1, height - capH)
        val xf = (moveLeft.toFloat() / usableW).coerceIn(0f, 1f)
        val yf = (moveTop.toFloat() / usableH).coerceIn(0f, 1f)
        val pinned = snappedToDockLeft

        if (exitMoveMode) {
            preMoveConfig = null
            store.updateRuntime { it.copy(capsuleMoveMode = false) }
        }
        store.updateLayout(recordUndo = false) { st ->
            st.copy(
                search = st.search.copy(
                    pinnedAboveDockLeft = pinned,
                    xFrac = xf,
                    yFrac = yf
                )
            )
        }
        if (exitMoveMode) {
            syncMoveModeChrome()
            positionCapsule()
        }
    }

    private fun confirmMoveMode() = commitCurrentMovePosition(exitMoveMode = true)

    private fun cancelMoveMode() {
        val prev = preMoveConfig
        preMoveConfig = null
        store.updateRuntime { it.copy(capsuleMoveMode = false) }
        if (prev != null) {
            store.updateLayout(recordUndo = false) { it.copy(search = prev) }
        }
        syncMoveModeChrome()
        positionCapsule()
    }

    private fun showCapsuleContextMenu(rawX: Float, rawY: Float) {
        val cfg = store.layout.search
        val nextMode = if (cfg.mode == SearchCapsuleMode.PILL) SearchCapsuleMode.ICON_ONLY else SearchCapsuleMode.PILL
        val nextModeLabel = if (nextMode == SearchCapsuleMode.ICON_ONLY) "Mode → Icon-Only" else "Mode → Icon + Pill"

        val actions = listOf(
            ContextAction("Move Capsule") { enterMoveMode(recordUndoSnapshot = true) },
            ContextAction("Snap Above Dock Left") {
                store.updateLayout { st -> st.copy(search = st.search.copy(pinnedAboveDockLeft = true)) }
            },
            ContextAction(nextModeLabel) {
                isIconModeExpanded = false
                store.updateLayout { st -> st.copy(search = st.search.copy(mode = nextMode)) }
            },
            ContextAction(if (cfg.expandLeftOnRight) "Expand Left on Right: ON" else "Expand Left on Right: OFF") {
                store.updateLayout { st ->
                    st.copy(search = st.search.copy(expandLeftOnRight = !st.search.expandLeftOnRight))
                }
            },
            ContextAction("Choose Icon (Iconify)") { onRequestIconPicker() },
            ContextAction("Search Settings", dividerAbove = true) { onOpenSettingsSection("search") },
            ContextAction("Reset Position") {
                store.updateLayout { st ->
                    st.copy(search = st.search.copy(pinnedAboveDockLeft = false, xFrac = 0.50f, yFrac = 0.84f, widthDp = 260))
                }
            },
            ContextAction("Hide Search Capsule", destructive = true, dividerAbove = true) {
                store.updateLayout { it.copy(searchPlacement = SearchPlacement.HIDDEN, searchEnabled = false) }
            }
        )
        DesktopContextMenu.show(context, this, store.theme, rawX, rawY, actions)
    }

    private fun runQuery(rawQuery: String) {
        val q = rawQuery.trim().lowercase(Locale.getDefault())
        val items = ArrayList<SearchResultItem>()
        val linuxInstalled = store.runtime.entropicLinuxInstalled
        val callbacks = SettingsCallbacks(
            openSection = onOpenSettingsSection,
            openThemeStudio = onOpenThemeStudio,
            openAudioWizard = onOpenAudioWizard
        )

        val systemActions = buildList {
            if (linuxInstalled) {
                add(SearchResultItem(
                    "act_linux_console",
                    "EntropicLinux Console",
                    "Linux • ${store.runtime.entropicDistros.size} deployed",
                    SearchResultKind.SYSTEM_ACTION,
                    0,
                    glyph = TrayGlyph.LINUX
                ) { EntropicLinuxBridge.openConsole(context) })
            }
            add(SearchResultItem("act_cast", "Wireless Projection / Cast", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.CAST) { hardware.openCastSettings() })
            add(SearchResultItem("act_wifi", "Wi-Fi & Internet Panel", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.WIFI) { hardware.openInternetPanel() })
            add(SearchResultItem("act_bt", "Bluetooth & Peripherals", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.BLUETOOTH) { hardware.openBluetoothSettings() })
            add(SearchResultItem("act_audio_setup", "Audio Routing Setup Wizard", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.VOLUME) { onOpenAudioWizard() })
            add(SearchResultItem("act_audio_reset", "Reset Audio Route", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.RESET) { hardware.resetAudioRoute() })
            add(SearchResultItem("act_all_apps", "App Drawer (Index / Grid)", "System Action", SearchResultKind.SYSTEM_ACTION, 0, glyph = TrayGlyph.APP_GRID) { onOpenAllApps() })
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
            val dockSet = store.layout.dockPackages
            allApps.filter { dockSet.contains(it.launchKey) || dockSet.contains(it.packageName) }.take(4).forEach { app ->
                val sub = if (app.isEntropicDistro) "Linux • Dock" else "App • Dock"
                items.add(SearchResultItem("app_${app.launchKey}", app.label, sub, SearchResultKind.APP, 10, appIcon = app.icon) {
                    AppCatalog.launch(context, app.launchKey)
                })
            }
            if (items.size < 8) {
                allApps.filter { it.isEntropicDistro }.take(3).forEach { app ->
                    if (items.none { it.id == "app_${app.launchKey}" }) {
                        val tag = if (app.isRunning) "Linux • LIVE" else "Linux System"
                        items.add(SearchResultItem("app_${app.launchKey}", app.label, tag, SearchResultKind.APP, 9, appIcon = app.icon) {
                            AppCatalog.launch(context, app.launchKey)
                        })
                    }
                }
            }
            if (items.size < 8) {
                allApps.take(8 - items.size).forEach { app ->
                    if (items.none { it.id == "app_${app.launchKey}" }) {
                        items.add(SearchResultItem("app_${app.launchKey}", app.label, "App", SearchResultKind.APP, 5, appIcon = app.icon) {
                            AppCatalog.launch(context, app.launchKey)
                        })
                    }
                }
            }
        } else {
            // 1. Apps & Linux distros
            allApps.forEach { app ->
                val meta = if (app.isEntropicDistro) "linux distro ${app.distroId} ${app.badgeText}" else app.packageName
                val s = fuzzyScore(q, app.label, meta)
                if (s > 0) {
                    val subtitle = when {
                        app.isEntropicDistro && app.isRunning -> "Linux • LIVE"
                        app.isEntropicDistro -> "Linux • ${app.distroId}"
                        app.badgeText.isNotBlank() -> "App • ${app.badgeText}"
                        else -> "App • ${app.packageName}"
                    }
                    items.add(SearchResultItem("app_${app.launchKey}", app.label, subtitle, SearchResultKind.APP, s + 12, appIcon = app.icon) {
                        AppCatalog.launch(context, app.launchKey)
                    })
                }
            }
            // 2. Canonical SettingsRegistry (inline toggle or jump straight to section)
            SettingsRegistry.search(q, linuxInstalled).forEachIndexed { idx, reg ->
                val summary = reg.stateSummary(store, store.runtime)
                val subtitle = if (reg.isToggle) "${reg.sectionTitle} • $summary (click to toggle)" else "${reg.sectionTitle} • $summary"
                val baseScore = (92 - idx * 3).coerceAtLeast(45)
                items.add(
                    SearchResultItem(
                        id = "set_${reg.id}",
                        title = reg.title,
                        subtitle = subtitle,
                        kind = SearchResultKind.SETTING,
                        score = baseScore,
                        glyph = if (reg.requiresLinux) TrayGlyph.LINUX else TrayGlyph.GEAR
                    ) {
                        val action = reg.directAction
                        if (action != null) {
                            action(context, store, hardware, callbacks)
                        } else {
                            onOpenSettingsSection(reg.sectionId)
                        }
                    }
                )
            }
            // 3. System actions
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
        val layoutState = store.layout
        val safePx = context.dp(layoutState.scales.tvSafeMarginDp)
        val capLp = capsuleContainer.layoutParams as? LayoutParams ?: return
        val capRect = Rect(
            capLp.leftMargin, capLp.topMargin,
            capLp.leftMargin + max(capsuleContainer.width, capLp.width),
            capLp.topMargin + max(capsuleContainer.height, capLp.height)
        )
        val safeZone = SearchGeometrySolver.computeSafeZone(
            width, height, safePx, topBarRect, dockRect,
            layoutState.dockEnabled, layoutState.dockPosition, context.dp(10)
        )
        val rowHeightPx = context.dp(46)
        val desiredH = (max(1, currentResults.size) * rowHeightPx + context.dp(20)).coerceIn(context.dp(74), context.dp(340))
        val placement = SearchGeometrySolver.computeResultsPlacement(
            width, height, safeZone, capRect, context.dp(310), desiredH, context.dp(8)
        )
        lastExpandUpward = placement.expandUpward

        resultsCard.visibility = VISIBLE
        resultsCard.setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
        resultsCard.background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.surfaceBg), 248))
            cornerRadius = context.dpF(14f)
            setStroke(context.dp(1), safeColor(theme.border))
        }

        val lp = (resultsCard.layoutParams as? LayoutParams) ?: LayoutParams(placement.bounds.width(), placement.bounds.height())
        lp.width = placement.bounds.width()
        lp.height = placement.bounds.height()
        lp.gravity = Gravity.TOP or Gravity.START
        lp.leftMargin = placement.bounds.left
        lp.topMargin = placement.bounds.top
        resultsCard.layoutParams = lp

        renderResultRows(placement.expandUpward)
    }

    private fun renderResultRows(expandUpward: Boolean) {
        val theme = store.theme
        val accent = safeColor(theme.accent)
        resultsList.removeAllViews()

        if (currentResults.isEmpty()) {
            resultsList.addView(TextView(context).apply {
                text = "No matching apps, settings, or actions"
                textSize = 12.5f
                setTextColor(safeColor(theme.textMuted))
                gravity = Gravity.CENTER
                setPadding(context.dp(12), context.dp(16), context.dp(12), context.dp(16))
            })
            return
        }

        val orderedIndices = if (expandUpward) (currentResults.lastIndex downTo 0).toList() else (0..currentResults.lastIndex).toList()
        orderedIndices.forEach { rankIdx ->
            val item = currentResults[rankIdx]
            val selected = rankIdx == selectedIndex

            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(10), context.dp(7), context.dp(10), context.dp(7))
                val idleBg = GradientDrawable().apply {
                    setColor(if (selected) withAlpha(accent, 38) else Color.TRANSPARENT)
                    cornerRadius = context.dpF(10f)
                    if (selected) setStroke(context.dp(1), withAlpha(accent, 180))
                }
                val hoverBg = GradientDrawable().apply {
                    setColor(withAlpha(accent, 52))
                    cornerRadius = context.dpF(10f)
                    setStroke(context.dp(1), accent)
                }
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

            val iconSize = context.dp(26)
            if (item.appIcon != null) {
                row.addView(ImageView(context).apply {
                    setImageDrawable(item.appIcon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply { marginEnd = context.dp(10) }
                })
            } else {
                val g = item.glyph ?: TrayGlyph.SEARCH
                row.addView(object : View(context) {
                    private val drawable = GlyphDrawable(g, safeColor(theme.textPrimary), accent, active = selected)
                    override fun onDraw(canvas: Canvas) {
                        val p = context.dp(3)
                        drawable.bounds = Rect(p, p, width - p, height - p)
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
                setTextColor(safeColor(theme.textPrimary))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            textCol.addView(TextView(context).apply {
                text = item.subtitle
                textSize = 10.5f
                setTextColor(safeColor(theme.textMuted))
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            row.addView(textCol)

            val tagText = when (item.kind) {
                SearchResultKind.APP -> "APP"
                SearchResultKind.SETTING -> "SETTING"
                SearchResultKind.SYSTEM_ACTION -> "ACTION"
            }
            row.addView(TextView(context).apply {
                text = tagText
                textSize = 9.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(if (selected) accent else safeColor(theme.textMuted))
                setPadding(context.dp(6), context.dp(2), context.dp(6), context.dp(2))
                background = GradientDrawable().apply {
                    setColor(withAlpha(safeColor(theme.canvasBg), 170))
                    cornerRadius = context.dpF(6f)
                }
            })

            resultsList.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.dp(2) })
        }

        resultsScroll.post {
            if (expandUpward) resultsScroll.fullScroll(View.FOCUS_DOWN) else resultsScroll.scrollTo(0, 0)
        }
    }

    private fun stepSelection(up: Boolean) {
        if (currentResults.isEmpty()) return
        val delta = if (lastExpandUpward) (if (up) 1 else -1) else (if (up) -1 else 1)
        selectedIndex = (selectedIndex + delta).coerceIn(0, currentResults.lastIndex)
        renderResultRows(lastExpandUpward)
    }

    private fun executeSelectedResult() {
        val item = currentResults.getOrNull(selectedIndex) ?: return
        collapseAndClear()
        item.onExecute()
    }
}
