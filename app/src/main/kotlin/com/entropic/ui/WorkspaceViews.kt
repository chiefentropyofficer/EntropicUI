package com.entropic.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max

/**
 * Modular workspace tile supporting:
 * - Full-bleed backdrops (Wallhaven / local files / directional gradients / Metro solids / transparent)
 * - Decoupled inner content inset (`scales.tileInsetDp`) vs outer inter-grid padding
 * - Density-aware scaling for 4x8 outer grids and 4x4 nested subgrids
 * - Top-layer specular border & accent hover glow overlay
 */
class TileCardView(
    context: Context,
    private val isSubCell: Boolean,
    private val slotIndex: Int,
    private val slotBadge: String,
    private val spec: TileSpec,
    private val theme: ThemeState,
    private val scales: ScaleConfig,
    private val touchEditMode: Boolean,
    private val densityScale: Float = 1.0f,
    private val onLaunchOrAssign: () -> Unit,
    private val onContextMenu: (Float, Float) -> Unit
) : FrameLayout(context) {

    private var hovered = false
    private val isTransparent = spec.backdropType == BackdropType.TRANSPARENT
    private val baseRadiusDp = (if (isSubCell) theme.quadrantCornerDp else theme.heroCornerDp).toFloat()
    private val radiusPx = context.dpF((baseRadiusDp * densityScale.coerceIn(0.35f, 1.0f)).coerceAtLeast(2f))
    private val borderOverlay = View(context)

    init {
        isFocusable = true
        isClickable = true
        isLongClickable = false
        elevation = if (isTransparent) 0f else context.dpF(if (isSubCell) 2f else 4f)

        val hasImage = !isTransparent && spec.backdropType == BackdropType.IMAGE_FILE && spec.bgImageFile.isNotBlank()
        val darkCard = if (isTransparent) !isLightColor(safeColor(theme.canvasBg)) else isCardVisuallyDark(hasImage)

        if (!isTransparent) {
            background = buildBackdropDrawable()
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        // Layer 0: Full-bleed image backdrop
        if (hasImage) {
            val bgImage = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            addView(
                bgImage,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
            val cachedBmp = AssetRepository.getCachedBitmap(spec.bgImageFile)
            if (cachedBmp != null) {
                bgImage.setImageBitmap(cachedBmp)
            } else {
                AssetRepository.loadBackdropBitmap(context, spec.bgImageFile, maxWidthPx = 1440) { bmp ->
                    if (bmp != null && isAttachedToWindow) {
                        bgImage.setImageBitmap(bmp)
                    }
                }
            }

            // Layer 1: Adaptive contrast scrim
            val dimAlpha = ((spec.backdropDim + theme.scrimStrength) / 2).coerceIn(45, 225)
            val topAlpha = (dimAlpha * 0.48f).toInt().coerceIn(20, 180)
            val bottomAlpha = (dimAlpha * 1.15f).toInt().coerceIn(70, 235)
            val scrimView = View(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(topAlpha, 7, 10, 15),
                        Color.argb(dimAlpha, 7, 10, 15),
                        Color.argb(bottomAlpha, 5, 8, 12)
                    )
                )
            }
            addView(
                scrimView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        } else if (!isTransparent) {
            val sheenAlpha = if (darkCard) 20 else 36
            val sheenView = View(context).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(
                        Color.argb(sheenAlpha, 255, 255, 255),
                        Color.TRANSPARENT
                    )
                )
            }
            addView(
                sheenView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    context.dp(if (isSubCell) 28 else 68),
                    Gravity.TOP
                )
            )
        }

        // Layer 2: Center Foreground Content (decoupled from outer grid padding)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            val baseInset = (if (isSubCell) scales.tileInsetDp * 0.65f else scales.tileInsetDp.toFloat())
            val insetPx = context.dp((baseInset * densityScale.coerceIn(0.35f, 1.0f)).coerceAtLeast(3f).toInt())
            setPadding(insetPx, insetPx, insetPx, insetPx)
        }

        val boundApp = if (spec.packageName.isNotBlank()) AppCatalog.getApp(context, spec.packageName) else null
        val hasBinding = spec.packageName.isNotBlank()
        val hasCustomVector = spec.iconKey.isNotBlank()

        val sf = scales.scaleFactor
        val rawIconDp = (if (isSubCell) scales.quadrantIconDp else scales.heroIconDp).toFloat()
        val iconPx = context.sdp((rawIconDp * densityScale.coerceIn(0.45f, 1.0f)).coerceAtLeast(18f).toInt(), sf)
        val rawTextSp = (if (isSubCell) scales.quadrantTextSp else scales.heroTextSp).toFloat()
        val textSizeSp = context.ssp((rawTextSp * densityScale.coerceIn(0.62f, 1.0f)).coerceIn(9.5f, 44f), sf)

        val primaryFg = when {
            isTransparent && theme.canvasImageFile.isNotBlank() -> Color.parseColor("#F5F8FC")
            hasImage -> Color.parseColor("#F5F8FC")
            darkCard -> if (isLightColor(safeColor(theme.textPrimary))) safeColor(theme.textPrimary) else Color.parseColor("#F1F5F9")
            else -> Color.parseColor("#14181F")
        }

        val mutedFg = when {
            isTransparent && theme.canvasImageFile.isNotBlank() -> Color.argb(195, 226, 234, 244)
            hasImage -> Color.argb(195, 226, 234, 244)
            darkCard -> if (isLightColor(safeColor(theme.textPrimary))) safeColor(theme.textMuted) else Color.parseColor("#9AA9BD")
            else -> Color.parseColor("#4C5664")
        }

        if (hasBinding || hasCustomVector) {
            if (hasCustomVector) {
                val vectorTint = if (spec.iconTintHex.isNotBlank()) {
                    safeColor(spec.iconTintHex, primaryFg)
                } else {
                    primaryFg
                }
                val svgView = SvgCanvasView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                }
                val cachedSvg = AssetRepository.getCachedSvg(context, spec.iconKey)
                if (cachedSvg != null) {
                    svgView.setSvg(cachedSvg, vectorTint)
                } else {
                    AssetRepository.loadIconSvg(context, spec.iconKey) { parsed ->
                        if (parsed != null && isAttachedToWindow) {
                            svgView.setSvg(parsed, vectorTint)
                        }
                    }
                }
                content.addView(svgView)
            } else if (boundApp?.icon != null) {
                val framePad = context.sdp(if (densityScale < 0.65f) 2 else if (isSubCell) 3 else 6, sf)
                val iconHolder = FrameLayout(context).apply {
                    setPadding(framePad, framePad, framePad, framePad)
                    background = GradientDrawable().apply {
                        setColor(Color.argb(if (darkCard) 20 else 16, 255, 255, 255))
                        cornerRadius = context.sdpF(if (isSubCell) 8f else 12f, sf)
                        setStroke(1, Color.argb(if (darkCard) 28 else 22, 255, 255, 255))
                    }
                    layoutParams = LinearLayout.LayoutParams(iconPx + framePad * 2, iconPx + framePad * 2)
                }
                val iconView = ImageView(context).apply {
                    setImageDrawable(boundApp.icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }
                iconHolder.addView(iconView, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
                content.addView(iconHolder)
            } else {
                val missingView = TextView(context).apply {
                    text = "?"
                    textSize = if (isSubCell) 16f else 30f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    gravity = Gravity.CENTER
                    setTextColor(Color.parseColor("#FF8A4C"))
                    layoutParams = LinearLayout.LayoutParams(iconPx, iconPx)
                }
                content.addView(missingView)
            }

            if (spec.showTitle && densityScale >= 0.42f) {
                val resolvedTitle = when {
                    spec.title.isNotBlank() -> spec.title
                    boundApp != null -> boundApp.label
                    hasBinding -> "Unbound"
                    else -> ""
                }
                if (resolvedTitle.isNotBlank()) {
                    val titleView = TextView(context).apply {
                        text = resolvedTitle
                        textSize = textSizeSp
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(primaryFg)
                        gravity = Gravity.CENTER
                        maxLines = if (isSubCell) 1 else 2
                        ellipsize = TextUtils.TruncateAt.END
                        if (hasImage || isTransparent) {
                            setShadowLayer(context.dpF(6f), 0f, context.dpF(2f), Color.argb(200, 0, 0, 0))
                        }
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = context.dp(if (densityScale < 0.65f) 3 else if (isSubCell) 6 else 14) }
                    }
                    content.addView(titleView)
                }
            }
        } else {
            val plusDp = ((if (isSubCell) 24 else 38) * densityScale.coerceIn(0.55f, 1.0f)).toInt().coerceAtLeast(18)
            val plusSize = context.dp(plusDp)
            val plusBadge = object : View(context) {
                private val glyph = GlyphDrawable(
                    glyph = TrayGlyph.PLUS,
                    color = mutedFg,
                    accentColor = safeColor(theme.accent)
                )
                override fun onDraw(canvas: Canvas) {
                    val p = context.dp(if (isSubCell) 4 else 7)
                    glyph.bounds = Rect(p, p, width - p, height - p)
                    glyph.draw(canvas)
                }
            }.apply {
                background = GradientDrawable().apply {
                    setColor(
                        if (isTransparent) Color.TRANSPARENT
                        else withAlpha(safeColor(theme.canvasBg), if (darkCard) 110 else 65)
                    )
                    cornerRadius = context.dpF(if (isSubCell) 8f else 14f)
                    setStroke(context.dp(1), withAlpha(safeColor(theme.border), if (isTransparent) 95 else 170))
                }
                layoutParams = LinearLayout.LayoutParams(plusSize, plusSize)
            }
            content.addView(plusBadge)

            if (densityScale >= 0.52f) {
                content.addView(TextView(context).apply {
                    text = if (isSubCell) "Assign" else "Assign App"
                    textSize = if (isSubCell) 10.5f else 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(mutedFg)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = context.dp(if (isSubCell) 4 else 10) }
                })
            }
        }

        addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))

        // Layer 3: Corner Index Badge (shown ONLY while editing/reordering layout)
        if (touchEditMode && slotBadge.isNotBlank() && densityScale >= 0.50f) {
            val badge = TextView(context).apply {
                text = slotBadge
                textSize = 9.5f
                typeface = Typeface.MONOSPACE
                setTextColor(withAlpha(primaryFg, 195))
                setPadding(context.dp(5), context.dp(1), context.dp(5), context.dp(1))
                background = GradientDrawable().apply {
                    setColor(Color.argb(if (darkCard) 128 else 65, 0, 0, 0))
                    cornerRadius = context.dpF(4f)
                }
            }
            val inset = context.dp(if (isSubCell) 5 else 9)
            addView(badge, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START
            ).apply { setMargins(inset, inset, 0, 0) })
        }

        // Layer 3b: Live EntropicLinux status pill or Touch Edit badge in top-right
        val linuxApp = boundApp?.takeIf { it.isEntropicDistro && densityScale >= 0.45f }
        if (touchEditMode) {
            val editChip = TextView(context).apply {
                text = "EDIT"
                textSize = 8.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(safeColor(theme.accent))
                setPadding(context.dp(5), context.dp(1), context.dp(5), context.dp(1))
                background = GradientDrawable().apply {
                    setColor(withAlpha(safeColor(theme.canvasBg), 220))
                    cornerRadius = context.dpF(5f)
                    setStroke(context.dp(1), safeColor(theme.accent))
                }
            }
            val inset = context.dp(if (isSubCell) 5 else 10)
            addView(editChip, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(0, inset, inset, 0) })
        } else if (linuxApp != null) {
            val live = linuxApp.isRunning
            val badgeCol = if (live) Color.parseColor("#22C55E") else safeColor(theme.accent)
            val linuxChip = TextView(context).apply {
                text = if (live) "LIVE" else "LINUX"
                textSize = 8.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(badgeCol)
                setPadding(context.dp(5), context.dp(1), context.dp(5), context.dp(1))
                background = GradientDrawable().apply {
                    setColor(withAlpha(safeColor(theme.canvasBg), 215))
                    cornerRadius = context.dpF(5f)
                    setStroke(context.dp(1), withAlpha(badgeCol, 175))
                }
            }
            val inset = context.dp(if (isSubCell) 5 else 10)
            addView(linuxChip, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(0, inset, inset, 0) })
        }

        // Layer 4: Top Border & Accent Hover Glow Overlay
        borderOverlay.isClickable = false
        borderOverlay.isFocusable = false
        addView(borderOverlay, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        applyBorderState(false)

        val hoverScale = if (isSubCell) 1.02f else 1.012f
        setOnHoverListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> {
                    hovered = true
                    applyBorderState(true)
                    animate().scaleX(hoverScale).scaleY(hoverScale).setDuration(110L).start()
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    hovered = false
                    applyBorderState(isFocused)
                    animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                }
            }
            false
        }
        setOnFocusChangeListener { _, hasFocus -> applyBorderState(hovered || hasFocus) }
        setOnClickListener {
            if (touchEditMode) {
                val loc = IntArray(2)
                getLocationOnScreen(loc)
                onContextMenu(loc[0] + width / 2f, loc[1] + height / 2f)
            } else {
                onLaunchOrAssign()
            }
        }
        attachDesktopContextMenu(onContextMenu)
    }

    private fun buildBackdropDrawable(): GradientDrawable {
        val surface = safeColor(theme.surfaceBg)
        val accent = safeColor(theme.accent)
        val secondary = safeColor(theme.accentSecondary)
        val alpha = theme.surfaceAlpha.coerceIn(0, 255)

        return when (spec.backdropType) {
            BackdropType.TRANSPARENT -> GradientDrawable().apply {
                setColor(Color.TRANSPARENT)
                cornerRadius = radiusPx
            }
            BackdropType.SOLID_COLOR -> {
                val col = safeColor(spec.bgHexStart, surface)
                GradientDrawable().apply {
                    setColor(withAlpha(col, alpha))
                    cornerRadius = radiusPx
                }
            }
            BackdropType.GRADIENT -> {
                val startC: Int
                val endC: Int
                if (spec.bgHexStart.isNotBlank() && spec.bgHexEnd.isNotBlank()) {
                    startC = safeColor(spec.bgHexStart, surface)
                    endC = safeColor(spec.bgHexEnd, surface)
                } else {
                    val tintTarget = if (slotIndex % 2 == 0) accent else secondary
                    startC = blendColors(surface, tintTarget, if (isLightColor(surface)) 0.06f else 0.11f)
                    endC = blendColors(surface, safeColor(theme.canvasBg), 0.32f)
                }
                GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    intArrayOf(withAlpha(startC, alpha), withAlpha(endC, alpha))
                ).apply { cornerRadius = radiusPx }
            }
            BackdropType.THEME_SURFACE, BackdropType.IMAGE_FILE -> GradientDrawable().apply {
                setColor(withAlpha(surface, alpha))
                cornerRadius = radiusPx
            }
        }
    }

    private fun isCardVisuallyDark(hasImage: Boolean): Boolean {
        if (hasImage) return true
        val sample = when (spec.backdropType) {
            BackdropType.TRANSPARENT -> safeColor(theme.canvasBg)
            BackdropType.SOLID_COLOR, BackdropType.GRADIENT ->
                if (spec.bgHexStart.isNotBlank()) safeColor(spec.bgHexStart, safeColor(theme.surfaceBg))
                else safeColor(theme.surfaceBg)
            else -> safeColor(theme.surfaceBg)
        }
        return !isLightColor(sample)
    }

    private fun applyBorderState(active: Boolean) {
        val accent = safeColor(theme.accent)
        if (isTransparent && !active && !spec.showBorderWhenTransparent) {
            borderOverlay.background = null
            return
        }
        val borderCol = when {
            active -> accent
            isTransparent -> withAlpha(safeColor(theme.border), 95)
            else -> withAlpha(safeColor(theme.border), 210)
        }
        val strokeW = context.dp(if (active) 2 else 1)
        val glowFill = if (active) withAlpha(accent, 18) else Color.TRANSPARENT

        borderOverlay.background = GradientDrawable().apply {
            setColor(glowFill)
            cornerRadius = radiusPx
            setStroke(strokeW, borderCol)
        }
    }
}

/**
 * Repositionable floating desktop dock (Bottom, Left, or Right).
 */
class FloatingDockView(
    context: Context,
    private val theme: ThemeState,
    dockConfig: LayoutState,
    private val touchEditMode: Boolean,
    private val onAddApps: () -> Unit,
    private val onIconContextMenu: (index: Int, pkg: String, rawX: Float, rawY: Float) -> Unit,
    private val onDockContextMenu: (rawX: Float, rawY: Float) -> Unit,
    private val onHoverAppLabel: (String?) -> Unit = {}
) : LinearLayout(context) {

    init {
        val sf = dockConfig.scales.scaleFactor
        val isVertical = dockConfig.dockPosition != DockPosition.BOTTOM
        orientation = if (isVertical) VERTICAL else HORIZONTAL
        gravity = Gravity.CENTER
        isLongClickable = false
        clipChildren = false
        clipToPadding = false

        val padBase = dockConfig.scales.dockPaddingDp
        val padPx = context.sdp(padBase.coerceAtLeast(5), sf)
        setPadding(padPx, padPx, padPx, padPx)

        val dockCornerPx = context.sdpF(theme.dockCornerDp.coerceAtMost(18).toFloat(), sf)
        background = GradientDrawable().apply {
            setColor(withAlpha(safeColor(theme.dockBg), (theme.dockAlpha * 0.88f).toInt().coerceIn(120, 235)))
            cornerRadius = dockCornerPx
            setStroke(1, withAlpha(safeColor(theme.border), 170))
        }
        elevation = context.dpF(8f)

        val iconPx = context.sdp(dockConfig.scales.dockIconDp, sf)
        val hoverFactor = dockConfig.scales.dockHoverScalePct / 100f
        val gap = context.sdp(6, sf)
        val inwardShiftPx = context.sdpF(((hoverFactor - 1f) * 20f).coerceIn(0f, 8f), sf)
        val accentCol = safeColor(theme.accent)

        dockConfig.dockPackages.forEachIndexed { idx, pkg ->
            val app = AppCatalog.getApp(context, pkg)
            val appName = app?.label ?: pkg

            val itemContainer = FrameLayout(context).apply {
                clipChildren = false
                clipToPadding = false
                isClickable = true
                isFocusable = true
                isLongClickable = false
                layoutParams = LinearLayout.LayoutParams(iconPx, iconPx).apply {
                    if (isVertical) topMargin = if (idx == 0) 0 else gap
                    else marginStart = if (idx == 0) 0 else gap
                }
            }

            val iconView = ImageView(context).apply {
                if (app?.icon != null) {
                    setImageDrawable(app.icon)
                } else {
                    background = GradientDrawable().apply {
                        setColor(withAlpha(safeColor(theme.border), 120))
                        cornerRadius = context.sdpF(8f, sf)
                    }
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = appName
            }
            itemContainer.addView(iconView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))

            val isLiveDistro = app?.isRunning == true
            val dotSize = context.sdp(if (isLiveDistro) 5 else 4, sf)
            val dotView = View(context).apply {
                alpha = if (isLiveDistro) 1f else 0f
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (isLiveDistro) Color.parseColor("#22C55E") else accentCol)
                }
            }
            val dotGravity = when (dockConfig.dockPosition) {
                DockPosition.BOTTOM -> Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                DockPosition.LEFT -> Gravity.START or Gravity.CENTER_VERTICAL
                DockPosition.RIGHT -> Gravity.END or Gravity.CENTER_VERTICAL
            }
            itemContainer.addView(dotView, FrameLayout.LayoutParams(dotSize, dotSize, dotGravity))

            itemContainer.setOnHoverListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        val tx = when (dockConfig.dockPosition) {
                            DockPosition.LEFT -> inwardShiftPx
                            DockPosition.RIGHT -> -inwardShiftPx
                            DockPosition.BOTTOM -> 0f
                        }
                        val ty = if (dockConfig.dockPosition == DockPosition.BOTTOM) -inwardShiftPx else 0f
                        v.animate().scaleX(hoverFactor).scaleY(hoverFactor)
                            .translationX(tx).translationY(ty).setDuration(95L).start()
                        dotView.animate().alpha(1f).setDuration(95L).start()
                        if (dockConfig.dockShowLabelsOnHover) onHoverAppLabel(appName)
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        v.animate().scaleX(1f).scaleY(1f)
                            .translationX(0f).translationY(0f).setDuration(105L).start()
                        if (!isLiveDistro) {
                            dotView.animate().alpha(0f).setDuration(105L).start()
                        }
                        onHoverAppLabel(null)
                    }
                }
                false
            }

            itemContainer.setOnClickListener {
                if (touchEditMode) {
                    val loc = IntArray(2)
                    itemContainer.getLocationOnScreen(loc)
                    onIconContextMenu(idx, pkg, loc[0] + itemContainer.width / 2f, loc[1] + itemContainer.height / 2f)
                } else {
                    AppCatalog.launch(context, pkg)
                }
            }
            itemContainer.attachDesktopContextMenu { x, y -> onIconContextMenu(idx, pkg, x, y) }
            addView(itemContainer)
        }

        val isDockEmpty = dockConfig.dockPackages.isEmpty()
        val addButton = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            isLongClickable = false
            alpha = if (isDockEmpty) 0.9f else 0.45f
            val idleBg = GradientDrawable().apply {
                setColor(if (isDockEmpty) withAlpha(safeColor(theme.surfaceBg), 150) else Color.TRANSPARENT)
                cornerRadius = context.sdpF(9f, sf)
                if (isDockEmpty) setStroke(1, withAlpha(safeColor(theme.border), 150))
            }
            val hoverBg = GradientDrawable().apply {
                setColor(withAlpha(accentCol, 32))
                cornerRadius = context.sdpF(9f, sf)
                setStroke(1, withAlpha(accentCol, 190))
            }
            background = idleBg

            val plusIcon = object : View(context) {
                private val glyph = GlyphDrawable(TrayGlyph.PLUS, safeColor(theme.textMuted), accentCol)
                override fun onDraw(canvas: Canvas) {
                    glyph.bounds = Rect(0, 0, width, height)
                    glyph.draw(canvas)
                }
            }
            val glyphPx = context.sdp(15, sf)
            addView(plusIcon, LinearLayout.LayoutParams(glyphPx, glyphPx))

            if (isDockEmpty && !isVertical) {
                setPadding(context.sdp(12, sf), 0, context.sdp(12, sf), 0)
                addView(TextView(context).apply {
                    text = "Add Apps"
                    textSize = context.ssp(11.5f, sf)
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(safeColor(theme.textMuted))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = context.sdp(5, sf) }
                })
            }

            val btnW = if (isDockEmpty && !isVertical) ViewGroup.LayoutParams.WRAP_CONTENT else iconPx
            layoutParams = LinearLayout.LayoutParams(btnW, iconPx).apply {
                if (!isDockEmpty) {
                    if (isVertical) topMargin = gap else marginStart = gap
                }
            }

            setOnHoverListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_HOVER_ENTER -> {
                        v.background = hoverBg
                        v.animate().alpha(1f).setDuration(90L).start()
                    }
                    MotionEvent.ACTION_HOVER_EXIT -> {
                        v.background = idleBg
                        v.animate().alpha(if (isDockEmpty) 0.9f else 0.45f).setDuration(110L).start()
                    }
                }
                false
            }
            setOnClickListener { onAddApps() }
            attachDesktopContextMenu(onDockContextMenu)
        }
        addView(addButton)
        attachDesktopContextMenu(onDockContextMenu)
    }
}

/**
 * Non-intercepting overlay highlighting the active Settings slider target.
 */
class TargetHighlightOverlay(context: Context) : View(context) {

    private var targetRects: List<RectF> = emptyList()
    private var badgeText: String = ""
    private var accentColor: Int = Color.parseColor("#00E5FF")
    private var badgeBgColor: Int = Color.parseColor("#0E151E")
    private var badgeTextColor: Int = Color.WHITE

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = context.spF(11.5f)
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    init {
        isClickable = false
        isFocusable = false
    }

    fun updateHighlight(rects: List<RectF>, label: String, theme: ThemeState) {
        targetRects = rects
        badgeText = label
        accentColor = safeColor(theme.accent)
        badgeBgColor = withAlpha(safeColor(theme.surfaceBg), 245)
        badgeTextColor = safeColor(theme.textPrimary)
        visibility = if (rects.isEmpty()) GONE else VISIBLE
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        if (targetRects.isEmpty()) return

        val corner = context.dpF(12f)
        val inset = context.dpF(2f)
        strokePaint.color = accentColor
        strokePaint.strokeWidth = context.dpF(2.2f)
        fillPaint.color = withAlpha(accentColor, 26)

        for (r in targetRects) {
            val expanded = RectF(r.left - inset, r.top - inset, r.right + inset, r.bottom + inset)
            canvas.drawRoundRect(expanded, corner, corner, fillPaint)
            canvas.drawRoundRect(expanded, corner, corner, strokePaint)
        }

        if (badgeText.isNotBlank()) {
            val anchor = targetRects.first()
            val textW = textPaint.measureText(badgeText)
            val fm = textPaint.fontMetrics
            val textH = fm.descent - fm.ascent
            val padH = context.dpF(10f)
            val padV = context.dpF(5f)
            val pillW = textW + padH * 2f
            val pillH = textH + padV * 2f

            val rawLeft = anchor.centerX() - pillW * 0.5f
            val left = rawLeft.coerceIn(context.dpF(8f), max(context.dpF(8f), width - pillW - context.dpF(8f)))
            val aboveTop = anchor.top - pillH - context.dpF(8f)
            val top = if (aboveTop >= context.dpF(8f)) aboveTop
            else (anchor.bottom + context.dpF(8f)).coerceAtMost(max(context.dpF(8f), height - pillH - context.dpF(8f)))

            val pillRect = RectF(left, top, left + pillW, top + pillH)
            fillPaint.color = badgeBgColor
            canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, fillPaint)
            strokePaint.strokeWidth = context.dpF(1.2f)
            canvas.drawRoundRect(pillRect, pillH * 0.5f, pillH * 0.5f, strokePaint)

            textPaint.color = badgeTextColor
            canvas.drawText(badgeText, left + padH, top + padV - fm.ascent, textPaint)
        }
    }
}
