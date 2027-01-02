package com.entropic.ui

import android.app.Dialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

enum class PaletteHarmony(val label: String) {
    ANALOGOUS("Analogous"),
    COMPLEMENTARY("Complementary"),
    SPLIT_COMP("Split-Comp"),
    TRIADIC("Triadic"),
    MONOCHROME("Monochrome"),
    CYBER("Cyber")
}

object HarmonicThemeGenerator {

    fun generate(
        current: ThemeState,
        harmony: PaletteHarmony,
        darkMode: Boolean,
        locked: Set<String>
    ): ThemeState {
        val baseHue = Random.nextFloat() * 360f
        val (accentHue, secondaryHue) = when (harmony) {
            PaletteHarmony.ANALOGOUS ->
                ((baseHue + 28f) % 360f) to ((baseHue + 58f) % 360f)
            PaletteHarmony.COMPLEMENTARY ->
                ((baseHue + 180f) % 360f) to ((baseHue + 150f) % 360f)
            PaletteHarmony.SPLIT_COMP ->
                ((baseHue + 150f) % 360f) to ((baseHue + 210f) % 360f)
            PaletteHarmony.TRIADIC ->
                ((baseHue + 120f) % 360f) to ((baseHue + 240f) % 360f)
            PaletteHarmony.MONOCHROME ->
                baseHue to ((baseHue + 12f) % 360f)
            PaletteHarmony.CYBER ->
                ((baseHue + 175f) % 360f) to ((baseHue + 295f) % 360f)
        }

        val canvasBgHex = if ("canvasBg" in locked) current.canvasBg else {
            if (darkMode) hslToHex(baseHue, randRange(0.18f, 0.34f), randRange(0.04f, 0.09f))
            else hslToHex(baseHue, randRange(0.12f, 0.24f), randRange(0.90f, 0.95f))
        }

        val canvasBgEndHex = if ("canvasBgEnd" in locked) current.canvasBgEnd else {
            val endHue = (baseHue + randRange(12f, 34f)) % 360f
            if (darkMode) hslToHex(endHue, randRange(0.22f, 0.40f), randRange(0.08f, 0.14f))
            else hslToHex(endHue, randRange(0.14f, 0.26f), randRange(0.83f, 0.89f))
        }

        val surfaceBgHex = if ("surfaceBg" in locked) current.surfaceBg else {
            if (darkMode) hslToHex(baseHue, randRange(0.16f, 0.30f), randRange(0.11f, 0.17f))
            else hslToHex(baseHue, randRange(0.10f, 0.20f), randRange(0.95f, 0.99f))
        }

        val accentHex = if ("accent" in locked) current.accent else {
            val sat = if (harmony == PaletteHarmony.CYBER) randRange(0.85f, 1.0f) else randRange(0.62f, 0.92f)
            val lit = if (darkMode) randRange(0.54f, 0.68f) else randRange(0.38f, 0.50f)
            hslToHex(accentHue, sat, lit)
        }

        val accentSecHex = if ("accentSecondary" in locked) current.accentSecondary else {
            val sat = if (harmony == PaletteHarmony.MONOCHROME) randRange(0.35f, 0.55f) else randRange(0.58f, 0.88f)
            val lit = if (darkMode) randRange(0.56f, 0.70f) else randRange(0.40f, 0.52f)
            hslToHex(secondaryHue, sat, lit)
        }

        val borderHex = if ("border" in locked) current.border else {
            if (darkMode) hslToHex(baseHue, randRange(0.16f, 0.28f), randRange(0.21f, 0.29f))
            else hslToHex(baseHue, randRange(0.12f, 0.22f), randRange(0.75f, 0.83f))
        }

        // Text polarity must follow the SAME rule used everywhere else in the app
        // (DatumTokens.isLightTheme decides by canvasBg, not surfaceBg) or mixed
        // themes can end up with white ink on a light canvas.
        val canvasIsLight = isLightColor(safeColor(canvasBgHex))
        val textPrimaryHex = if (canvasIsLight) DatumTokens.HEX_PAPER_INK else DatumTokens.HEX_INK
        val textMutedHex = if (canvasIsLight) DatumTokens.HEX_PAPER_INK_SECONDARY else DatumTokens.HEX_INK_SECONDARY

        val surfaceInt = safeColor(surfaceBgHex)

        val dockBgHex = colorToHex(blendColors(safeColor(canvasBgHex), surfaceInt, 0.55f))
        val capsuleBgHex = colorToHex(blendColors(safeColor(canvasBgHex), surfaceInt, 0.72f))

        return current.copy(
            name = "${harmony.label} ${Random.nextInt(10, 99)}",
            canvasBg = canvasBgHex,
            canvasBgEnd = canvasBgEndHex,
            surfaceBg = surfaceBgHex,
            accent = accentHex,
            accentSecondary = accentSecHex,
            textPrimary = textPrimaryHex,
            textMuted = textMutedHex,
            border = borderHex,
            dockBg = dockBgHex,
            capsuleBg = capsuleBgHex
        )
    }

    private fun randRange(min: Float, max: Float): Float = min + Random.nextFloat() * (max - min)

    private fun hslToHex(hDeg: Float, s: Float, l: Float): String {
        val h = ((hDeg % 360f) + 360f) % 360f
        val c = (1f - abs(2f * l - 1f)) * s
        val x = c * (1f - abs((h / 60f) % 2f - 1f))
        val m = l - c / 2f
        val (r1, g1, b1) = when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val r = ((r1 + m) * 255f).toInt().coerceIn(0, 255)
        val g = ((g1 + m) * 255f).toInt().coerceIn(0, 255)
        val b = ((b1 + m) * 255f).toInt().coerceIn(0, 255)
        return colorToHex(Color.rgb(r, g, b))
    }
}

/**
 * Live Canvas skeleton mirroring the user's real outer grid, nested subgrids,
 * top bar tray items, floating dock position, search capsule, and wallpaper.
 */
class SkeletonHomePreviewView(
    context: Context,
    private var draftTheme: ThemeState,
    private val layoutState: LayoutState
) : View(context) {

    private var wallpaperBmp: Bitmap? = null
    private var loadedWallpaperName: String = ""

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rect = RectF()
    // Reused per-draw clip path: onDraw runs on every slider tick during drags, so
    // allocating a fresh Path each frame is pure GC churn.
    private val clipPath = android.graphics.Path()

    init {
        syncWallpaper()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (wallpaperBmp == null && draftTheme.canvasImageFile.isNotBlank()) {
            loadedWallpaperName = ""
            syncWallpaper()
        }
    }

    fun updateDraft(next: ThemeState) {
        draftTheme = next
        syncWallpaper()
        invalidate()
    }

    private fun syncWallpaper() {
        val file = draftTheme.canvasImageFile
        if (file == loadedWallpaperName) return
        loadedWallpaperName = file
        if (file.isBlank()) {
            wallpaperBmp = null
            return
        }
        wallpaperBmp = AssetRepository.getCachedBitmap(file)
        if (wallpaperBmp == null) {
            val syncCall = arrayOf(true)
            AssetRepository.loadBackdropBitmap(context, file, maxWidthPx = 640) { bmp ->
                if (loadedWallpaperName == file && (syncCall[0] || isAttachedToWindow)) {
                    wallpaperBmp = bmp
                    invalidate()
                }
            }
            syncCall[0] = false
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val outerR = context.dpF(12f)
        val borderCol = safeColor(draftTheme.border)
        val accentCol = safeColor(draftTheme.accent)
        val secCol = safeColor(draftTheme.accentSecondary)
        val surfaceCol = safeColor(draftTheme.surfaceBg)
        val textCol = safeColor(draftTheme.textPrimary)

        // 1. Flat Matte Canvas or Wallpaper
        rect.set(0f, 0f, w, h)
        val bgStart = safeColor(draftTheme.canvasBg)
        val bgEndHex = draftTheme.canvasBgEnd.trim()
        if (bgEndHex.isNotBlank() && !bgEndHex.equals(draftTheme.canvasBg.trim(), ignoreCase = true)) {
            fillPaint.shader = android.graphics.LinearGradient(
                0f, 0f, w, h,
                bgStart, safeColor(bgEndHex, bgStart),
                android.graphics.Shader.TileMode.CLAMP
            )
        } else {
            fillPaint.shader = null
            fillPaint.color = bgStart
        }
        canvas.drawRoundRect(rect, outerR, outerR, fillPaint)
        fillPaint.shader = null

        val bmp = wallpaperBmp
        if (bmp != null && !bmp.isRecycled) {
            val save = canvas.save()
            clipPath.rewind()
            clipPath.addRoundRect(rect, outerR, outerR, android.graphics.Path.Direction.CW)
            canvas.clipPath(clipPath)
            val srcRect = Rect(0, 0, bmp.width, bmp.height)
            canvas.drawBitmap(bmp, srcRect, rect, null)
            val groundCol = DatumTokens.groundColor(draftTheme)
            fillPaint.color = Color.argb(
                draftTheme.canvasDimAlpha,
                Color.red(groundCol),
                Color.green(groundCol),
                Color.blue(groundCol)
            )
            canvas.drawRect(rect, fillPaint)
            canvas.restoreToCount(save)
        }

        val pad = context.dpF(10f)
        val topBarH = context.dpF(16f)

        // 2. Top Bar Skeleton (Cast segment left + enabled tray square pips right)
        fillPaint.color = surfaceCol
        rect.set(pad, pad, pad + context.dpF(38f), pad + topBarH)
        canvas.drawRoundRect(rect, context.dpF(2f), context.dpF(2f), fillPaint)
        fillPaint.color = accentCol
        val leadSq = context.dpF(4.5f)
        val leadCy = pad + topBarH * 0.5f
        canvas.drawRect(pad + context.dpF(6f), leadCy - leadSq * 0.5f, pad + context.dpF(6f) + leadSq, leadCy + leadSq * 0.5f, fillPaint)

        if (layoutState.trayEnabled) {
            val enabledCount = layoutState.trayItems.count { it.enabled }.coerceIn(1, 7)
            var rx = w - pad
            val sq = context.dpF(5f)
            val cy = pad + topBarH * 0.5f
            val step = context.dpF(9f)
            for (i in 0 until enabledCount) {
                fillPaint.color = if (i == 0) accentCol else withAlpha(textCol, 175)
                canvas.drawRect(rx - sq, cy - sq * 0.5f, rx, cy + sq * 0.5f, fillPaint)
                rx -= step
            }
        }

        // 3. Compute Workspace & Dock Rects
        val dockThickness = if (layoutState.dockEnabled) context.dpF(20f) else 0f
        val gap = context.dpF(6f)
        var wsLeft = pad
        var wsTop = pad + topBarH + gap
        var wsRight = w - pad
        var wsBottom = h - pad

        if (layoutState.dockEnabled) {
            when (layoutState.dockPosition) {
                DockPosition.BOTTOM -> wsBottom -= (dockThickness + gap)
                DockPosition.LEFT -> wsLeft += (dockThickness + gap)
                DockPosition.RIGHT -> wsRight -= (dockThickness + gap)
            }
        }

        // 4. Outer Grid & Subdivided Cells
        val grid = layoutState.grid
        val rows = grid.rows.coerceIn(1, 4)
        val cols = grid.cols.coerceIn(1, 8)
        val cellGap = context.dpF(4f)
        val cellW = max(6f, (wsRight - wsLeft - cellGap * (cols - 1)) / cols)
        val cellH = max(6f, (wsBottom - wsTop - cellGap * (rows - 1)) / rows)
        val heroR = context.dpF((draftTheme.heroCornerDp * 0.45f).coerceIn(0f, 12f))
        val quadR = context.dpF((draftTheme.quadrantCornerDp * 0.45f).coerceIn(0f, 8f))

        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val cell = grid.cellAt(r, c)
                val cx = wsLeft + c * (cellW + cellGap)
                val cy = wsTop + r * (cellH + cellGap)

                if (!cell.isSubdivided) {
                    drawMiniTile(
                        canvas, cx, cy, cellW, cellH, heroR,
                        isTransparent = cell.hero.backdropType == BackdropType.TRANSPARENT,
                        tintTarget = if ((r + c) % 2 == 0) accentCol else secCol,
                        surfaceCol = surfaceCol,
                        borderCol = borderCol,
                        textCol = textCol
                    )
                } else {
                    val srCount = cell.subRows.coerceIn(1, 4)
                    val scCount = cell.subCols.coerceIn(1, 4)
                    val sGap = context.dpF(2.2f)
                    val sw = max(3f, (cellW - sGap * (scCount - 1)) / scCount)
                    val sh = max(3f, (cellH - sGap * (srCount - 1)) / srCount)
                    for (sr in 0 until srCount) {
                        for (sc in 0 until scCount) {
                            val t = cell.tileAt(sr, sc)
                            drawMiniTile(
                                canvas,
                                cx + sc * (sw + sGap),
                                cy + sr * (sh + sGap),
                                sw, sh, quadR,
                                isTransparent = t.backdropType == BackdropType.TRANSPARENT,
                                tintTarget = if ((sr + sc) % 2 == 0) accentCol else secCol,
                                surfaceCol = surfaceCol,
                                borderCol = borderCol,
                                textCol = textCol
                            )
                        }
                    }
                }
            }
        }

        // 5. Dock Strip Skeleton
        if (layoutState.dockEnabled) {
            val dockR = context.dpF(DatumDrawables.clampRadiusDp(draftTheme.dockCornerDp.toFloat()).coerceAtMost(2f))
            fillPaint.color = withAlpha(safeColor(draftTheme.dockBg), draftTheme.dockAlpha)
            strokePaint.color = borderCol
            strokePaint.strokeWidth = context.dpF(1f)

            when (layoutState.dockPosition) {
                DockPosition.BOTTOM -> {
                    val dw = (w * 0.44f).coerceAtLeast(context.dpF(64f))
                    val dx = (w - dw) * 0.5f
                    rect.set(dx, h - pad - dockThickness, dx + dw, h - pad)
                }
                DockPosition.LEFT -> {
                    val dh = (wsBottom - wsTop) * 0.65f
                    val dy = wsTop + ((wsBottom - wsTop) - dh) * 0.5f
                    rect.set(pad, dy, pad + dockThickness, dy + dh)
                }
                DockPosition.RIGHT -> {
                    val dh = (wsBottom - wsTop) * 0.65f
                    val dy = wsTop + ((wsBottom - wsTop) - dh) * 0.5f
                    rect.set(w - pad - dockThickness, dy, w - pad, dy + dh)
                }
            }
            canvas.drawRoundRect(rect, dockR, dockR, fillPaint)
            canvas.drawRoundRect(rect, dockR, dockR, strokePaint)
        }

        // 6. Search Sheet Skeleton (capsule is welded flush below Band 1, right-of-center)
        if (layoutState.searchEnabled) {
            val capW = if (layoutState.search.mode == SearchCapsuleMode.PILL) context.dpF(56f) else context.dpF(16f)
            val capH = context.dpF(14f)
            val capR = context.dpF(DatumDrawables.clampRadiusDp(draftTheme.capsuleCornerDp.toFloat()).coerceAtMost(2f))
            val capX = (wsRight - capW).coerceAtLeast(wsLeft)
            val capY = pad + topBarH
            rect.set(capX, capY, capX + capW, capY + capH)
            fillPaint.color = withAlpha(safeColor(draftTheme.capsuleBg), draftTheme.capsuleAlpha)
            canvas.drawRoundRect(rect, capR, capR, fillPaint)
            strokePaint.color = accentCol
            strokePaint.strokeWidth = context.dpF(1f)
            canvas.drawRoundRect(rect, capR, capR, strokePaint)
        }

        // Outer frame border
        rect.set(0.5f, 0.5f, w - 0.5f, h - 0.5f)
        strokePaint.color = borderCol
        strokePaint.strokeWidth = context.dpF(1f)
        canvas.drawRoundRect(rect, outerR, outerR, strokePaint)
    }

    private fun drawMiniTile(
        canvas: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        r: Float,
        isTransparent: Boolean,
        tintTarget: Int,
        surfaceCol: Int,
        borderCol: Int,
        textCol: Int
    ) {
        rect.set(x, y, x + w, y + h)
        if (!isTransparent) {
            val tinted = blendColors(surfaceCol, tintTarget, 0.12f)
            fillPaint.color = withAlpha(tinted, draftTheme.surfaceAlpha)
            canvas.drawRoundRect(rect, r, r, fillPaint)
            strokePaint.color = withAlpha(borderCol, 200)
            strokePaint.strokeWidth = context.dpF(0.9f)
            canvas.drawRoundRect(rect, r, r, strokePaint)
        } else {
            strokePaint.color = withAlpha(borderCol, 85)
            strokePaint.strokeWidth = context.dpF(0.7f)
            canvas.drawRoundRect(rect, r, r, strokePaint)
        }

        // Center mini icon square + bar
        val cx = x + w * 0.5f
        val cy = y + h * 0.45f
        val dotR = (minOf(w, h) * 0.14f).coerceIn(context.dpF(1.5f), context.dpF(5.5f))
        fillPaint.color = tintTarget
        canvas.drawRect(cx - dotR, cy - dotR, cx + dotR, cy + dotR, fillPaint)

        if (h > context.dpF(18f) && w > context.dpF(18f)) {
            val barW = (w * 0.45f).coerceAtMost(context.dpF(26f))
            val barH = context.dpF(2f)
            fillPaint.color = withAlpha(textCol, 170)
            canvas.drawRect(cx - barW * 0.5f, cy + dotR + context.dpF(3f), cx + barW * 0.5f, cy + dotR + context.dpF(3f) + barH, fillPaint)
        }
    }
}

// ============================================================================
// DEEP THEME STUDIO MODAL
// ============================================================================

object ThemeStudioModal {

    /**
     * While a Theme Studio modal is open, imported canvas wallpapers land in its DRAFT
     * (and refresh the live preview) instead of writing straight to store.theme —
     * which the dismiss-revert would then clobber. Cleared on dismiss so a picker
     * result arriving after the studio closed falls back to the plain theme write.
     */
    @Volatile
    var canvasImageSink: ((fileName: String) -> Unit)? = null

    fun show(
        context: Context,
        store: EntropicStore,
        onPickLocalWallpaper: () -> Unit
    ) {
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
        var draft = store.theme
        var activeTab = 0 // 0 = Palette & Randomizer, 1 = Opacity & Radii, 2 = Saved Library
        var selectedHarmony = PaletteHarmony.ANALOGOUS
        var darkMode = !isLightColor(safeColor(draft.canvasBg))
        var showGeneratorControls = false
        val lockedKeys = HashSet<String>()

        var originalTheme = store.theme
        // Round-7 H-1: capture the pre-studio theme DURABLY. Live preview writes the
        // draft straight through to ThemeState.json, and the in-memory dismiss-revert
        // below never runs if the process dies or the task is removed with this dialog
        // showing — the next EntropicStore construction then restores this point
        // instead of stranding the never-applied draft as the persisted theme.
        store.markThemeStudioRevertPoint(originalTheme)
        var livePreviewDesktop = true
        var appliedAndKept = false
        // r12 L-6: the name this studio session last saved as — re-saving that target
        // is a normal update; a matching DIFFERENT custom theme needs an overwrite confirm.
        var savedAsName: String? = null

        val chromeTheme = store.theme
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(16)
            setPadding(pad, pad, pad, pad)
            background = DatumDrawables.hairlineBorder(
                context = context,
                bgColor = DatumTokens.plateColor(chromeTheme),
                top = true,
                ruleColor = DatumTokens.ruleActiveColor(chromeTheme)
            )
        }

        // Header
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleCol.addView(TextView(context).apply {
            text = "Theme Studio"
            textSize = 18f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(chromeTheme.textPrimary))
        })
        val draftNameTv = TextView(context).apply {
            text = "Draft: ${draft.name}"
            textSize = 11.5f
            setTextColor(safeColor(chromeTheme.accent))
        }
        titleCol.addView(draftNameTv)
        header.addView(titleCol)

        var liveBtnRef: TextView? = null
        val liveBtn = makeChipBtn(context, chromeTheme, "Live Preview: ON", accent = true) {
            livePreviewDesktop = !livePreviewDesktop
            liveBtnRef?.text = if (livePreviewDesktop) "Live Preview: ON" else "Live Preview: OFF"
            liveBtnRef?.setTextColor(
                if (livePreviewDesktop) safeColor(chromeTheme.accent) else safeColor(chromeTheme.textMuted)
            )
            val isLight = DatumTokens.isLightTheme(chromeTheme)
            val sig = DatumTokens.signalColor(chromeTheme)
            liveBtnRef?.background = DatumDrawables.flatPlate(
                context = context,
                bgColor = if (livePreviewDesktop) DatumTokens.signalWashFor(sig, isLight) else DatumTokens.plateColor(chromeTheme),
                strokeColor = if (livePreviewDesktop) sig else DatumTokens.ruleColor(chromeTheme),
                strokeDp = DatumTokens.RULE_STROKE_DP,
                radiusDp = DatumTokens.RADIUS_BUTTON_DP
            )
            if (livePreviewDesktop) {
                store.updateTheme(recordUndo = false) { draft }
            } else {
                store.updateTheme(recordUndo = false) { originalTheme }
            }
        }.apply {
            textSize = 11f
            setPadding(context.dp(10), context.dp(5), context.dp(10), context.dp(5))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = context.dp(8) }
        }
        liveBtnRef = liveBtn
        header.addView(liveBtn)

        header.addView(GlyphButtonView(
            context, chromeTheme,
            GlyphDrawable(TrayGlyph.CLOSE, safeColor(chromeTheme.textPrimary), safeColor(chromeTheme.accent)),
            iconSizeDp = 16, padDp = 6,
            // Round-15 P2: label the icon-only close button for TalkBack.
            label = "Close"
        ).apply { setOnClickListener { dialog.dismiss() } })
        root.addView(header)

        dialog.setOnDismissListener {
            canvasImageSink = null
            if (!appliedAndKept && store.theme != originalTheme) {
                store.updateTheme(recordUndo = false) { originalTheme }
            }
            // r11 M-1 + M-2: write the session's outcome through BEFORE the marker is
            // dropped — UNCONDITIONALLY. The round-10 guard covered only the revert
            // branch: a Live-Preview-OFF toggle or a Save As left the in-memory theme
            // already equal to the marker content while DISK still held the
            // live-preview draft (nothing but a 240 ms-debounced save pending), and
            // Apply's two updateTheme calls were debounced-only — in every one of those
            // paths a callback-less kill inside the window deleted the marker ahead of
            // the durable state (the never-applied draft became permanent, or the
            // explicitly applied theme was lost). flushNow() lands the final state
            // synchronously and invalidates the queued debounced save (r9 M-1), so the
            // marker is never again cleared ahead of the state it protects — for
            // revert, apply, and save-as alike.
            store.flushNow()
            // The session resolved in-memory (applied or reverted): drop the durable
            // revert point so the next launch does NOT undo this outcome (H-1).
            store.clearThemeStudioRevertPoint()
        }

        // Main Split Body: Left = Live Skeleton Preview + Actions, Right = Tabs + Controls
        val splitBody = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(12)
            }
        }
        root.addView(splitBody)

        // LEFT PANE
        val leftPane = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f).apply {
                marginEnd = context.dp(14)
            }
        }
        val previewView = SkeletonHomePreviewView(context, draft, store.layout).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        leftPane.addView(previewView)

        val leftControls = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(10) }
        }
        val randomizeBtn = makeChipBtn(context, chromeTheme, "Randomize", accent = true) {}
        val wallpaperBtn = makeChipBtn(context, chromeTheme, "Wallpaper", accent = false) {}
        leftControls.addView(randomizeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        leftControls.addView(wallpaperBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(8)
        })
        leftPane.addView(leftControls)

        val saveRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(8) }
        }
        val saveAsBtn = makeChipBtn(context, chromeTheme, "Save As...", accent = false) {}
        val applyBtn = makeChipBtn(context, chromeTheme, "Apply Theme", accent = true) {}
        saveRow.addView(saveAsBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        saveRow.addView(applyBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = context.dp(8)
        })
        leftPane.addView(saveRow)
        splitBody.addView(leftPane)

        // RIGHT PANE
        val rightPane = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f)
        }
        val tabBar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        rightPane.addView(tabBar)

        val tabContent = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val rightScroll = ScrollView(context).apply {
            addView(tabContent)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = context.dp(10)
            }
        }
        rightPane.addView(rightScroll)
        splitBody.addView(rightPane)

        fun refreshPreview() {
            draftNameTv.text = "Draft: ${draft.name}"
            previewView.updateDraft(draft)
            if (livePreviewDesktop) {
                store.updateTheme(recordUndo = false) { draft }
            }
        }

        canvasImageSink = { fileName ->
            draft = draft.copy(canvasImageFile = fileName)
            refreshPreview()
        }

        lateinit var renderActiveTab: () -> Unit

        fun renderGeneratorTab() {
            tabContent.removeAllViews()

            // Collapsible generator disclosure row so Palette opens cleanly to the color tokens
            val genToggle = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(context.dp(10), context.dp(9), context.dp(10), context.dp(9))
                background = if (showGeneratorControls) {
                    DatumDrawables.selectionRow(
                        context = context,
                        bgColor = DatumTokens.wellColor(chromeTheme),
                        signalWash = DatumTokens.signalWashColor(chromeTheme),
                        signalColor = DatumTokens.signalColor(chromeTheme),
                        bottomRuleColor = DatumTokens.ruleColor(chromeTheme)
                    )
                } else {
                    DatumDrawables.hairlineBorder(
                        context = context,
                        bgColor = DatumTokens.wellColor(chromeTheme),
                        bottom = true,
                        ruleColor = DatumTokens.ruleColor(chromeTheme)
                    )
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(8) }
                setOnClickListener {
                    showGeneratorControls = !showGeneratorControls
                    renderActiveTab()
                }
            }
            genToggle.addView(TextView(context).apply {
                text = if (showGeneratorControls) "▾  Generate palette" else "▸  Generate palette"
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(DatumTokens.inkColor(chromeTheme))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            genToggle.addView(TextView(context).apply {
                text = "${if (darkMode) "Dark" else "Light"} · ${selectedHarmony.label}"
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextColor(DatumTokens.inkMutedColor(chromeTheme))
            })
            tabContent.addView(genToggle)

            if (showGeneratorControls) {
                val modeRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(8) }
                }
                modeRow.addView(makeChipBtn(context, chromeTheme, "Dark Mode", accent = darkMode) {
                    darkMode = true
                    draft = HarmonicThemeGenerator.generate(draft, selectedHarmony, darkMode, lockedKeys)
                    refreshPreview()
                    renderActiveTab()
                }.apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                modeRow.addView(makeChipBtn(context, chromeTheme, "Light Mode", accent = !darkMode) {
                    darkMode = false
                    draft = HarmonicThemeGenerator.generate(draft, selectedHarmony, darkMode, lockedKeys)
                    refreshPreview()
                    renderActiveTab()
                }.apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = context.dp(8)
                    }
                })
                tabContent.addView(modeRow)

                val chipRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                PaletteHarmony.values().forEach { h ->
                    chipRow.addView(makeChipBtn(context, chromeTheme, h.label, accent = h == selectedHarmony) {
                        selectedHarmony = h
                        draft = HarmonicThemeGenerator.generate(draft, selectedHarmony, darkMode, lockedKeys)
                        refreshPreview()
                        renderActiveTab()
                    }, LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = context.dp(6) })
                }
                tabContent.addView(HorizontalScrollView(context).apply {
                    isHorizontalScrollBarEnabled = false
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(8) }
                    addView(chipRow)
                })
            }

            // Lockable & Editable Color Tokens
            tabContent.addView(TextView(context).apply {
                text = "Palette tokens"
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(DatumTokens.inkMutedColor(chromeTheme))
                setPadding(0, context.dp(6), 0, context.dp(6))
            })

            val tokens = listOf(
                Triple("canvasBg", "Canvas Start", draft.canvasBg),
                Triple("canvasBgEnd", "Canvas End", draft.canvasBgEnd),
                Triple("surfaceBg", "Tile Surface", draft.surfaceBg),
                Triple("accent", "Primary Accent", draft.accent),
                Triple("accentSecondary", "Secondary Accent", draft.accentSecondary),
                Triple("border", "Border Stroke", draft.border)
            )

            tokens.forEach { (key, label, hex) ->
                val isLocked = key in lockedKeys
                val openColorPicker: () -> Unit = {
                    showSwatchColorPicker(
                        context = context,
                        theme = chromeTheme,
                        title = "Pick $label Color",
                        currentHex = hex
                    ) { clean ->
                        draft = when (key) {
                            // r12 H-2: text polarity follows the CANVAS — the file's own
                            // documented rule. The old canvasBg branch did no recompute
                            // (light canvas, stale light ink → invisible text after Apply)
                            // and the surfaceBg branch recomputed from the picked SURFACE
                            // (dark ink flipped onto a still-dark canvas).
                            "canvasBg" -> {
                                val canvasLight = isLightColor(safeColor(clean))
                                // Round-15 P9: keep the darkMode draft variable in sync
                                // with a polarity-flipping canvas pick — the generator
                                // chips/label and the next Randomize generated for the
                                // stale polarity otherwise.
                                darkMode = !canvasLight
                                draft.copy(
                                    canvasBg = clean,
                                    dockBg = if (canvasLight) DatumTokens.HEX_PAPER_GROUND else DatumTokens.HEX_GROUND,
                                    capsuleBg = if (canvasLight) DatumTokens.HEX_PAPER_WELL else DatumTokens.HEX_WELL,
                                    textPrimary = if (canvasLight) DatumTokens.HEX_PAPER_INK else DatumTokens.HEX_INK,
                                    textMuted = if (canvasLight) DatumTokens.HEX_PAPER_INK_SECONDARY else DatumTokens.HEX_INK_SECONDARY
                                )
                            }
                            "canvasBgEnd" -> draft.copy(canvasBgEnd = clean)
                            "surfaceBg" -> {
                                val canvasLight = isLightColor(safeColor(draft.canvasBg))
                                draft.copy(
                                    surfaceBg = clean,
                                    textPrimary = if (canvasLight) DatumTokens.HEX_PAPER_INK else DatumTokens.HEX_INK,
                                    textMuted = if (canvasLight) DatumTokens.HEX_PAPER_INK_SECONDARY else DatumTokens.HEX_INK_SECONDARY
                                )
                            }
                            "accent" -> draft.copy(accent = clean)
                            "accentSecondary" -> draft.copy(accentSecondary = clean)
                            "border" -> draft.copy(border = clean)
                            else -> draft
                        }
                        refreshPreview()
                        renderActiveTab()
                    }
                }
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(10), context.dp(7), context.dp(8), context.dp(7))
                    background = DatumDrawables.hairlineBorder(
                        context = context,
                        bgColor = DatumTokens.wellColor(chromeTheme),
                        bottom = true,
                        ruleColor = DatumTokens.ruleColor(chromeTheme)
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = context.dp(6) }
                }

                val swatch = View(context).apply {
                    background = GradientDrawable().apply {
                        setColor(safeColor(hex))
                        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                        setStroke(context.dp(1), DatumTokens.ruleColor(chromeTheme))
                    }
                    layoutParams = LinearLayout.LayoutParams(context.dp(26), context.dp(26)).apply {
                        marginEnd = context.dp(10)
                    }
                    setOnClickListener { openColorPicker() }
                }
                val labelTv = TextView(context).apply {
                    text = label
                    textSize = 12.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(safeColor(chromeTheme.textPrimary))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { openColorPicker() }
                }
                val hexBtn = TextView(context).apply {
                    text = hex.uppercase()
                    textSize = 11.5f
                    typeface = Typeface.MONOSPACE
                    setTextColor(safeColor(chromeTheme.accent))
                    setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
                    background = GradientDrawable().apply {
                        setColor(DatumTokens.plateColor(chromeTheme))
                        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                    }
                    setOnClickListener { openColorPicker() }
                }

                val lockBtn = GlyphButtonView(
                    context = context,
                    theme = chromeTheme,
                    drawable = GlyphDrawable(
                        if (isLocked) TrayGlyph.LOCK else TrayGlyph.UNLOCK,
                        if (isLocked) safeColor(chromeTheme.accent) else safeColor(chromeTheme.textMuted),
                        safeColor(chromeTheme.accent),
                        active = isLocked
                    ),
                    iconSizeDp = 14,
                    padDp = 5,
                    highlighted = isLocked,
                    // Round-15 P2: label the icon-only token lock for TalkBack.
                    label = if (isLocked) "Unlock $label" else "Lock $label"
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = context.dp(8) }
                    setOnClickListener {
                        if (isLocked) lockedKeys.remove(key) else lockedKeys.add(key)
                        renderActiveTab()
                    }
                }

                row.addView(swatch)
                row.addView(labelTv)
                row.addView(hexBtn)
                row.addView(lockBtn)
                tabContent.addView(row)
            }
        }

        fun renderSurfacesTab() {
            tabContent.removeAllViews()
            // Bounds match Settings → Theme → "Glass Opacity" (0..255) so the same token
            // has the same range everywhere it is edited.
            tabContent.addView(EntropicSlider(
                context, chromeTheme, "Surface opacity", 0, 255, draft.surfaceAlpha.coerceIn(0, 255),
                onValueChanged = { v ->
                    // r12 L-4: write ONLY the token the slider displays — the old
                    // triple-write silently snapped independently tuned dockAlpha/
                    // capsuleAlpha (Settings → Dock → Opacity writes dockAlpha alone)
                    // to the surface value on the first studio drag.
                    draft = draft.copy(surfaceAlpha = v)
                    refreshPreview()
                }
            ))
            tabContent.addView(EntropicSlider(
                context, chromeTheme, "Wallpaper dim", 0, 235, draft.canvasDimAlpha.coerceIn(0, 235),
                onValueChanged = { v -> draft = draft.copy(canvasDimAlpha = v); refreshPreview() }
            ))
            tabContent.addView(TextView(context).apply {
                text = "Corner style"
                textSize = 11f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(DatumTokens.inkMutedColor(chromeTheme))
                setPadding(0, context.dp(10), 0, context.dp(6))
            })
            // A chip is "selected" only when ALL four corner tokens match its preset, so a
            // theme with per-token radii (e.g. 36dp from Settings' Corner Radius slider)
            // shows neither chip active instead of misrepresenting it as "Standard · 2dp".
            val allSharp = draft.heroCornerDp == 0 && draft.quadrantCornerDp == 0 &&
                draft.dockCornerDp == 0 && draft.capsuleCornerDp == 0
            val allStandard = draft.heroCornerDp == 2 && draft.quadrantCornerDp == 2 &&
                draft.dockCornerDp == 2 && draft.capsuleCornerDp == 2
            val cornerRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            cornerRow.addView(makeChipBtn(context, chromeTheme, "Sharp · 0dp", accent = allSharp) {
                draft = draft.copy(heroCornerDp = 0, quadrantCornerDp = 0, dockCornerDp = 0, capsuleCornerDp = 0)
                refreshPreview()
                renderActiveTab()
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            cornerRow.addView(makeChipBtn(context, chromeTheme, "Standard · 2dp", accent = allStandard) {
                draft = draft.copy(heroCornerDp = 2, quadrantCornerDp = 2, dockCornerDp = 2, capsuleCornerDp = 2)
                refreshPreview()
                renderActiveTab()
            }.apply {
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.dp(8)
                }
            })
            tabContent.addView(cornerRow)
        }

        fun renderLibraryTab() {
            tabContent.removeAllViews()
            val builtInNames = ThemePresets.all.map { it.name }.toSet()
            val allThemes = store.allAvailableThemes()

            allThemes.forEach { item ->
                val isCustom = item.name !in builtInNames
                // Round-15 P9 companion: the draft highlight matched the NAME alone —
                // a different saved theme sharing a generated name ("<Harmony> <10-99>",
                // ~1/540 per click) got the draft's highlight row. Match structurally
                // (the click adopts the item modulo the retained canvas image file).
                val isDraft = item.name == draft.name &&
                    item.copy(canvasImageFile = draft.canvasImageFile) == draft
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(context.dp(10), context.dp(9), context.dp(10), context.dp(9))
                    background = if (isDraft) {
                        DatumDrawables.selectionRow(
                            context = context,
                            bgColor = safeColor(item.surfaceBg),
                            signalWash = DatumTokens.signalWashColor(item),
                            signalColor = safeColor(item.accent),
                            bottomRuleColor = safeColor(item.border)
                        )
                    } else {
                        DatumDrawables.hairlineBorder(
                            context = context,
                            bgColor = safeColor(item.surfaceBg),
                            bottom = true,
                            ruleColor = safeColor(item.border)
                        )
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    setOnClickListener {
                        draft = item.copy(canvasImageFile = draft.canvasImageFile)
                        darkMode = !isLightColor(safeColor(draft.canvasBg))
                        refreshPreview()
                        renderActiveTab()
                    }
                }

                // 3-chip square palette preview strip
                listOf(item.canvasBg, item.accent, item.accentSecondary).forEach { hex ->
                    row.addView(View(context).apply {
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = context.dpF(1f)
                            setColor(safeColor(hex))
                        }
                        layoutParams = LinearLayout.LayoutParams(context.dp(11), context.dp(11)).apply {
                            marginEnd = context.dp(4)
                        }
                    })
                }

                row.addView(TextView(context).apply {
                    text = item.name
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setTextColor(safeColor(item.textPrimary))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = context.dp(6)
                    }
                })

                if (isCustom) {
                    row.addView(TextView(context).apply {
                        text = "Delete"
                        textSize = 11f
                        setTextColor(DatumTokens.stopColor(item))
                        setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
                        setOnClickListener {
                            // r11 L-15: deletion rewrites CustomThemes.json synchronously
                            // with no undo (the stack holds theme+layout pairs only) —
                            // confirm first, like the sibling Clear Asset Cache action.
                            DesktopDialogs.showConfirmModal(
                                context,
                                chromeTheme,
                                title = "Delete \"${item.name}\"?",
                                message = "This saved theme is removed permanently.",
                                confirmLabel = "Delete",
                                destructive = true
                            ) {
                                store.deleteCustomTheme(item.name)
                                renderActiveTab()
                            }
                        }
                    })
                }

                tabContent.addView(row)
            }
        }

        renderActiveTab = {
            when (activeTab) {
                0 -> renderGeneratorTab()
                1 -> renderSurfacesTab()
                else -> renderLibraryTab()
            }
        }

        fun rebuildTabs() {
            tabBar.removeAllViews()
            listOf("Palette", "Surfaces", "Library").forEachIndexed { idx, label ->
                tabBar.addView(makeChipBtn(context, chromeTheme, label, accent = idx == activeTab) {
                    activeTab = idx
                    rebuildTabs()
                    renderActiveTab()
                }.apply {
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx > 0) marginStart = context.dp(6)
                    }
                })
            }
        }

        randomizeBtn.setOnClickListener {
            draft = HarmonicThemeGenerator.generate(draft, selectedHarmony, darkMode, lockedKeys)
            refreshPreview()
            if (activeTab == 0) renderActiveTab()
        }

        wallpaperBtn.setOnClickListener {
            BackdropBrowserModal.show(
                context = context,
                theme = chromeTheme,
                titleText = "Home Screen Wallpaper",
                allowTransparent = false,
                onPickLocalFile = {
                    // Stay in the studio (same as the Wallhaven/gradient paths): the
                    // imported file lands in the draft via canvasImageSink; dismissing
                    // here triggered the dismiss-revert and silently discarded every
                    // in-progress edit.
                    onPickLocalWallpaper()
                }
            ) { selection ->
                draft = when (selection) {
                    BackdropSelection.ThemeSurface, BackdropSelection.Transparent ->
                        draft.copy(canvasImageFile = "")
                    is BackdropSelection.SolidColor -> {
                        // Round-15 P9: the wallpaper paths change the canvas polarity
                        // too — sync the generator's darkMode draft variable or the
                        // chips/label and the next Randomize use the stale mode.
                        val canvasLight = isLightColor(safeColor(selection.hex))
                        darkMode = !canvasLight
                        draft.copy(
                            canvasImageFile = "",
                            canvasBg = selection.hex,
                            canvasBgEnd = selection.hex,
                            dockBg = if (canvasLight) DatumTokens.HEX_PAPER_GROUND else DatumTokens.HEX_GROUND,
                            capsuleBg = if (canvasLight) DatumTokens.HEX_PAPER_WELL else DatumTokens.HEX_WELL,
                            textPrimary = if (canvasLight) DatumTokens.HEX_PAPER_INK else DatumTokens.HEX_INK,
                            textMuted = if (canvasLight) DatumTokens.HEX_PAPER_INK_SECONDARY else DatumTokens.HEX_INK_SECONDARY
                        )
                    }
                    is BackdropSelection.Gradient -> {
                        val canvasLight = isLightColor(safeColor(selection.startHex))
                        darkMode = !canvasLight
                        draft.copy(
                            canvasImageFile = "",
                            canvasBg = selection.startHex,
                            canvasBgEnd = selection.endHex,
                            dockBg = if (canvasLight) DatumTokens.HEX_PAPER_GROUND else DatumTokens.HEX_GROUND,
                            capsuleBg = if (canvasLight) DatumTokens.HEX_PAPER_WELL else DatumTokens.HEX_WELL,
                            textPrimary = if (canvasLight) DatumTokens.HEX_PAPER_INK else DatumTokens.HEX_INK,
                            textMuted = if (canvasLight) DatumTokens.HEX_PAPER_INK_SECONDARY else DatumTokens.HEX_INK_SECONDARY
                        )
                    }
                    is BackdropSelection.ImageFile ->
                        draft.copy(canvasImageFile = selection.fileName)
                }
                refreshPreview()
                if (activeTab == 0) renderActiveTab()
            }
        }

        saveAsBtn.setOnClickListener {
            DesktopDialogs.showTextPrompt(
                context = context,
                theme = chromeTheme,
                title = "Save Custom Theme",
                initial = draft.name,
                hint = "Theme name"
            ) { name ->
                val clean = name.trim().take(40).ifBlank { "Custom Theme" }
                val normalizedTargetName = if (ThemePresets.all.any { it.name.equals(clean, ignoreCase = true) }) {
                    "$clean (Custom)".take(40)
                } else clean
                fun commitSave() {
                    // Adopt the STORE-normalized theme (de-collided "(Custom)" suffix, 40-char
                    // truncation): keeping the pre-rename draft would diverge the active
                    // theme from its saved Library row and re-target the next Save As at the
                    // built-in preset's name.
                    val preCommitOriginal = originalTheme
                    val saved = store.saveCustomTheme(draft.copy(name = clean))
                    draft = saved
                    originalTheme = saved
                    savedAsName = saved.name
                    // Save As is a commit point: move the durable revert point to the saved
                    // theme so a process death right after saving restores "saved is
                    // active", not the pre-studio theme (H-1).
                    store.markThemeStudioRevertPoint(saved)
                    // Restore pre-studio theme silently first so livePreviewDesktop=true
                    // does not suppress or corrupt the undo snapshot on commit.
                    if (store.theme != preCommitOriginal) {
                        store.updateTheme(recordUndo = false) { preCommitOriginal }
                    }
                    store.updateTheme(recordUndo = true) { saved }
                    refreshPreview()
                    Toast.makeText(context, "Saved \"${saved.name}\"", Toast.LENGTH_SHORT).show()
                    if (activeTab == 2) renderActiveTab()
                }
                // r12 L-6: saveCustomTheme is an upsert — typing a DIFFERENT existing
                // custom theme's name silently replaced its contents with no undo.
                // Confirm that case; re-saving this session's own target updates it.
                val existingOther = store.customThemes.firstOrNull {
                    it.name.equals(normalizedTargetName, ignoreCase = true) && !it.name.equals(savedAsName, ignoreCase = true)
                }
                if (existingOther != null) {
                    DesktopDialogs.showConfirmModal(
                        context,
                        chromeTheme,
                        title = "Overwrite \"${existingOther.name}\"?",
                        message = "A saved custom theme with this name exists and will be replaced.",
                        confirmLabel = "Overwrite",
                        destructive = true
                    ) { commitSave() }
                } else {
                    commitSave()
                }
            }
        }

        applyBtn.setOnClickListener {
            appliedAndKept = true
            // When Live Preview is ON, store.theme already equals draft — restore
            // originalTheme silently first so updateTheme(recordUndo = true) records
            // a real undo entry back to originalTheme.
            if (draft != originalTheme && store.theme != originalTheme) {
                store.updateTheme(recordUndo = false) { originalTheme }
            }
            store.updateTheme(recordUndo = true) { draft }
            dialog.dismiss()
        }

        rebuildTabs()
        renderActiveTab()

        dialog.setContentView(root)
        val isTv = store.layout.activeProfile == ScaleProfileMode.TV
        DatumAnchors.anchorDialogBelowSpine(dialog, context, isTv = isTv, widthMode = 2)
        dialog.show()
    }

    private fun showSwatchColorPicker(
        context: Context,
        theme: ThemeState,
        title: String,
        currentHex: String,
        onPicked: (String) -> Unit
    ) {
        val swatches = listOf(
            DatumTokens.HEX_GROUND, DatumTokens.HEX_WELL, DatumTokens.HEX_PLATE, DatumTokens.HEX_PLATE_HOVER, DatumTokens.HEX_RULE, DatumTokens.HEX_RULE_ACTIVE,
            DatumTokens.HEX_PAPER_GROUND, DatumTokens.HEX_PAPER_PLATE, DatumTokens.HEX_PAPER_RULE, DatumTokens.HEX_INK, DatumTokens.HEX_INK_SECONDARY, DatumTokens.HEX_INK_MUTED,
            DatumTokens.HEX_SIGNAL, DatumTokens.HEX_PAPER_SIGNAL, DatumTokens.HEX_PROVEN, DatumTokens.HEX_CAUTION, DatumTokens.HEX_STOP, DatumTokens.HEX_PAPER_PROVEN,
            "#1D1F23", "#2A2D32", "#474C54", "#C99738", "#4A7FB5", "#F5F1E8"
        )
        val dialog = entropicModalDialog(context) // L-2: tracked for teardown
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = context.dp(16)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(safeColor(theme.surfaceBg))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1).coerceAtLeast(1), safeColor(theme.border))
            }
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(context).apply {
            text = title
            textSize = 16f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(safeColor(theme.textPrimary))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(GlyphButtonView(
            context, theme,
            GlyphDrawable(TrayGlyph.CLOSE, safeColor(theme.textPrimary), safeColor(theme.accent)),
            iconSizeDp = 15, padDp = 6,
            // Round-15 P2: label the icon-only close button for TalkBack.
            label = "Close"
        ).apply { setOnClickListener { dialog.dismiss() } })
        root.addView(header)

        // 4x6 Visual Color Swatch Grid
        val gridWrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(12) }
        }
        val cols = 6
        val gap = context.dp(8)
        swatches.chunked(cols).forEachIndexed { rIdx, rowHexes ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { if (rIdx > 0) topMargin = gap }
            }
            rowHexes.forEachIndexed { cIdx, hex ->
                val selected = hex.equals(currentHex, ignoreCase = true)
                val sw = View(context).apply {
                    background = GradientDrawable().apply {
                        setColor(safeColor(hex))
                        cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                        setStroke(
                            context.dp(if (selected) 3 else 1),
                            if (selected) safeColor(theme.accent) else DatumTokens.ruleColor(theme)
                        )
                    }
                    setOnClickListener {
                        dialog.dismiss()
                        onPicked(hex)
                    }
                }
                row.addView(sw, LinearLayout.LayoutParams(0, context.dp(36), 1f).apply {
                    if (cIdx > 0) marginStart = gap
                })
            }
            gridWrap.addView(row)
        }
        root.addView(gridWrap)

        // Custom Hex Input Row
        val hexRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(14) }
        }
        val hexInput = android.widget.EditText(context).apply {
            setText(currentHex.uppercase(java.util.Locale.ROOT))
            setSelection(text.length)
            hint = "#RRGGBB"
            textSize = 13.5f
            typeface = Typeface.MONOSPACE
            setSingleLine(true)
            setTextColor(safeColor(theme.textPrimary))
            setHintTextColor(safeColor(theme.textMuted))
            setPadding(context.dp(10), context.dp(7), context.dp(10), context.dp(7))
            background = GradientDrawable().apply {
                setColor(DatumTokens.wellColor(theme))
                cornerRadius = context.dpF(DatumTokens.RADIUS_WELL_DP)
                setStroke(context.dp(1), safeColor(theme.border))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        hexRow.addView(hexInput)
        hexRow.addView(makeChipBtn(context, theme, "Use Hex", accent = true) {
            val raw = hexInput.text.toString().trim()
            val clean = if (raw.startsWith("#")) raw else "#$raw"
            // r12 L-3: strictly 6-digit #RRGGBB per the hint. Color.parseColor also
            // accepts #AARRGGBB/#RGB/#ARGB — an alpha-bearing token renders
            // half-translucent while colorToHex re-encoding strips alpha from derived
            // tokens, producing an inconsistent set after Apply.
            if (!clean.matches(Regex("^#[0-9a-fA-F]{6}$"))) {
                Toast.makeText(context, "Use a 6-digit hex color (#RRGGBB)", Toast.LENGTH_SHORT).show()
                return@makeChipBtn
            }
            dialog.dismiss()
            onPicked(clean)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.dp(8) }
        })
        root.addView(hexRow)

        dialog.setContentView(root)
        DatumAnchors.anchorDialogBelowSpine(dialog, context, widthMode = 0, wrapHeight = true)
        dialog.show()
    }
}
