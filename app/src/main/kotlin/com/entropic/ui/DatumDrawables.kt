package com.entropic.ui

import android.content.Context
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable

/**
 * Pure Android SDK drawable factory implementing ENTROPIC // DATUM primitives.
 *
 * Enforces the 0-4dp machined corner ceiling, flat matte grounds, directional
 * 1dp hairline seams, 2dp selection ticks, and recessed wells with zero shadows.
 */
object DatumDrawables {

    fun clampRadiusDp(radiusDp: Float): Float =
        radiusDp.coerceIn(DatumTokens.RADIUS_SEAM_DP, DatumTokens.RADIUS_BUTTON_DP)

    fun flatPlate(
        context: Context,
        bgColor: Int,
        strokeColor: Int = Color.TRANSPARENT,
        strokeDp: Float = 0f,
        radiusDp: Float = DatumTokens.RADIUS_SEAM_DP
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(bgColor)
        cornerRadius = context.dpF(clampRadiusDp(radiusDp))
        if (strokeDp > 0f && strokeColor != Color.TRANSPARENT) {
            setStroke(context.dpF(strokeDp).toInt().coerceAtLeast(1), strokeColor)
        }
    }

    /**
     * Produces a flat surface with selective 1dp directional hairline seams.
     * Used for welded rail buttons, dock strips, and seam-locked L1/L2 sheets.
     *
     * Implemented via a purpose-built drawable: the old LayerDrawable construction
     * stacked a full-bounds OPAQUE rule layer under the fill, so any non-opaque fill
     * (Color.TRANSPARENT rows, user-tuned dockAlpha) let the rule color bleed across
     * the whole view — the same class of bug as the round-5 selectionRow tick. The
     * rule is now painted as edge bands only.
     */
    fun hairlineBorder(
        context: Context,
        bgColor: Int,
        top: Boolean = false,
        bottom: Boolean = false,
        left: Boolean = false,
        right: Boolean = false,
        ruleColor: Int,
        freeCornerTopLeftDp: Float = 0f,
        freeCornerTopRightDp: Float = 0f,
        freeCornerBottomRightDp: Float = 0f,
        freeCornerBottomLeftDp: Float = 0f
    ): Drawable {
        val strokePx = context.dpF(DatumTokens.RULE_STROKE_DP).toInt().coerceAtLeast(1)
        val radii = floatArrayOf(
            context.dpF(clampRadiusDp(freeCornerTopLeftDp)), context.dpF(clampRadiusDp(freeCornerTopLeftDp)),
            context.dpF(clampRadiusDp(freeCornerTopRightDp)), context.dpF(clampRadiusDp(freeCornerTopRightDp)),
            context.dpF(clampRadiusDp(freeCornerBottomRightDp)), context.dpF(clampRadiusDp(freeCornerBottomRightDp)),
            context.dpF(clampRadiusDp(freeCornerBottomLeftDp)), context.dpF(clampRadiusDp(freeCornerBottomLeftDp))
        )
        return HairlineBorderDrawable(bgColor, ruleColor, top, bottom, left, right, strokePx, radii)
    }

    /**
     * Active/selected row inside a sheet: flat wash + 2dp left signal tick + optional bottom rule.
     *
     * Implemented via a purpose-built drawable: a LayerDrawable cannot express a
     * width-limited left strip with static insets (the old construction let the solid
     * signal-color tick layer span the full row under the translucent wash, so every
     * selected/hover row rendered as a solid accent block with the tick invisible).
     */
    fun selectionRow(
        context: Context,
        bgColor: Int,
        signalWash: Int,
        signalColor: Int,
        bottomRuleColor: Int = Color.TRANSPARENT
    ): Drawable {
        val tickPx = context.dpF(DatumTokens.TICK_STROKE_DP).toInt().coerceAtLeast(2)
        val rulePx = if (bottomRuleColor != Color.TRANSPARENT) {
            context.dpF(DatumTokens.RULE_STROKE_DP).toInt().coerceAtLeast(1)
        } else 0
        return SelectionRowDrawable(bgColor, signalWash, signalColor, tickPx, bottomRuleColor, rulePx)
    }

    /**
     * Recessed 2dp well for text inputs, logs, and monospace telemetry readouts.
     */
    fun recessedWell(
        context: Context,
        wellColor: Int,
        ruleColor: Int
    ): GradientDrawable = flatPlate(
        context = context,
        bgColor = wellColor,
        strokeColor = ruleColor,
        strokeDp = DatumTokens.RULE_STROKE_DP,
        radiusDp = DatumTokens.RADIUS_WELL_DP
    )

    /**
     * Unassigned workspace slot outline: open ground fill + 1dp dashed hairline border.
     */
    fun dashedEmptySlot(
        context: Context,
        groundColor: Int,
        ruleColor: Int,
        radiusDp: Float = DatumTokens.RADIUS_WELL_DP
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(groundColor)
        cornerRadius = context.dpF(clampRadiusDp(radiusDp))
        setStroke(
            context.dpF(DatumTokens.RULE_STROKE_DP).toInt().coerceAtLeast(1),
            ruleColor,
            context.dpF(4f),
            context.dpF(4f)
        )
    }
}

/**
 * Renders the DATUM selection-row contract: opaque [bgColor] ground, translucent
 * [signalWash] tint across the row, a solid [signalColor] 2dp left tick, and an
 * optional 1dp [bottomRuleColor] rule inside the bottom edge.
 *
 * [setAlpha] modulates every layer: setColor() on a Paint replaces its alpha byte, so
 * the requested modulation is stored and re-applied proportionally to each color's
 * own alpha on every draw.
 */
private class SelectionRowDrawable(
    private val bgColor: Int,
    private val signalWash: Int,
    private val signalColor: Int,
    private val tickPx: Int,
    private val bottomRuleColor: Int,
    private val rulePx: Int
) : Drawable() {

    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    private var alphaMod = 255

    private fun applyColor(color: Int) {
        paint.color = color
        if (alphaMod != 255) {
            paint.alpha = (alphaMod * Color.alpha(color)) / 255
        }
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val left = bounds.left.toFloat()
        val top = bounds.top.toFloat()
        val right = bounds.right.toFloat()
        val bottom = bounds.bottom.toFloat()
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        applyColor(bgColor)
        canvas.drawRect(left, top, right, bottom, paint)
        if (signalWash != Color.TRANSPARENT) {
            applyColor(signalWash)
            canvas.drawRect(left, top, right, bottom, paint)
        }
        if (tickPx > 0) {
            applyColor(signalColor)
            canvas.drawRect(left, top, left + tickPx.toFloat(), bottom, paint)
        }
        if (rulePx > 0) {
            applyColor(bottomRuleColor)
            canvas.drawRect(left, bottom - rulePx, right, bottom, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        alphaMod = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = -1
    override fun getIntrinsicHeight(): Int = -1
}

/**
 * Flat surface with selective hairline seams: paints [bgColor] (any alpha, including
 * fully transparent) across the rounded bounds, then paints 1dp [ruleColor] bands
 * along the requested edges by clipping the same rounded-rect path — the seam follows
 * the corner arcs exactly and nothing shows through where it shouldn't.
 *
 * The 8-element [radii] array carries an independent (x, y) pair per corner
 * (TL, TR, BR, BL); the path is built via addRoundRect so all four free-corner radii
 * are honored (the previous drawRoundRect(radii[0], radii[1]) call silently flattened
 * every corner to the top-left pair). Scratch geometry is preallocated — zero
 * allocations inside draw().
 */
private class HairlineBorderDrawable(
    private val bgColor: Int,
    private val ruleColor: Int,
    private val top: Boolean,
    private val bottom: Boolean,
    private val left: Boolean,
    private val right: Boolean,
    private val strokePx: Int,
    private val radii: FloatArray
) : Drawable() {

    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
    }
    private var alphaMod = 255

    // Reusable scratch geometry: the old draw() allocated a fresh RectF band every frame.
    private val boundsRect = RectF()
    private val bandRect = RectF()
    private val bgPath = Path()
    private val seamPath = Path()
    private var pathDirty = true

    private fun applyColor(color: Int) {
        paint.color = color
        if (alphaMod != 255) {
            paint.alpha = (alphaMod * Color.alpha(color)) / 255
        }
    }

    private fun rebuildPathIfDirty() {
        if (!pathDirty) return
        boundsRect.set(bounds)
        bgPath.rewind()
        bgPath.addRoundRect(boundsRect, radii, Path.Direction.CW)
        // Build the outer-minus-inner seam ring using EVEN_ODD fill so rounded corners
        // with radius > strokePx paint continuously around the full arc with no diagonal gap.
        val inset = strokePx.toFloat().coerceAtLeast(1f)
        seamPath.rewind()
        seamPath.fillType = Path.FillType.EVEN_ODD
        seamPath.addRoundRect(boundsRect, radii, Path.Direction.CW)
        if (boundsRect.width() > inset * 2f && boundsRect.height() > inset * 2f) {
            bandRect.set(boundsRect.left + inset, boundsRect.top + inset, boundsRect.right - inset, boundsRect.bottom - inset)
            val innerRadii = FloatArray(8) { i -> (radii[i] - inset).coerceAtLeast(0f) }
            seamPath.addRoundRect(bandRect, innerRadii, Path.Direction.CW)
        }
        pathDirty = false
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        pathDirty = true
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val bx = bounds.left.toFloat()
        val by = bounds.top.toFloat()
        val br = bounds.right.toFloat()
        val bb = bounds.bottom.toFloat()
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        rebuildPathIfDirty()
        if (bgColor != Color.TRANSPARENT) {
            applyColor(bgColor)
            canvas.drawPath(bgPath, paint)
        }
        if (!top && !bottom && !left && !right) return
        applyColor(ruleColor)
        if (top && bottom && left && right) {
            canvas.drawPath(seamPath, paint)
            return
        }
        val st = strokePx.toFloat().coerceAtLeast(1f)
        // Draw each enabled straight edge at exact stroke thickness `st`, and draw
        // each non-zero rounded corner arc individually so a large radius on one
        // corner never expands the clip band into a perpendicular disabled edge.
        if (left) {
            val topInset = if (radii[1] > 0f) radii[1] else if (top) 0f else st
            val botInset = if (radii[7] > 0f) radii[7] else if (bottom) 0f else st
            if (bb - botInset > by + topInset) {
                bandRect.set(bx, by + topInset, bx + st, bb - botInset)
                drawSeam(canvas)
            }
        }
        if (right) {
            val topInset = if (radii[3] > 0f) radii[3] else if (top) 0f else st
            val botInset = if (radii[5] > 0f) radii[5] else if (bottom) 0f else st
            if (bb - botInset > by + topInset) {
                bandRect.set(br - st, by + topInset, br, bb - botInset)
                drawSeam(canvas)
            }
        }
        if (top) {
            val leftInset = if (radii[0] > 0f) radii[0] else 0f
            val rightInset = if (radii[2] > 0f) radii[2] else 0f
            if (br - rightInset > bx + leftInset) {
                bandRect.set(bx + leftInset, by, br - rightInset, by + st)
                drawSeam(canvas)
            }
        }
        if (bottom) {
            val leftInset = if (radii[6] > 0f) radii[6] else 0f
            val rightInset = if (radii[4] > 0f) radii[4] else 0f
            if (br - rightInset > bx + leftInset) {
                bandRect.set(bx + leftInset, bb - st, br - rightInset, bb)
                drawSeam(canvas)
            }
        }
        // Individual rounded corner arcs (only when that corner actually has radii > 0)
        if ((top || left) && radii[0] > 0f && radii[1] > 0f) {
            bandRect.set(bx, by, bx + radii[0], by + radii[1])
            drawSeam(canvas)
        }
        if ((top || right) && radii[2] > 0f && radii[3] > 0f) {
            bandRect.set(br - radii[2], by, br, by + radii[3])
            drawSeam(canvas)
        }
        if ((bottom || right) && radii[4] > 0f && radii[5] > 0f) {
            bandRect.set(br - radii[4], bb - radii[5], br, bb)
            drawSeam(canvas)
        }
        if ((bottom || left) && radii[6] > 0f && radii[7] > 0f) {
            bandRect.set(bx, bb - radii[7], bx + radii[6], bb)
            drawSeam(canvas)
        }
    }

    private fun drawSeam(canvas: android.graphics.Canvas) {
        val saved = canvas.save()
        canvas.clipRect(bandRect)
        canvas.drawPath(seamPath, paint)
        canvas.restoreToCount(saved)
    }

    override fun setAlpha(alpha: Int) {
        alphaMod = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT

    override fun getIntrinsicWidth(): Int = -1
    override fun getIntrinsicHeight(): Int = -1
}
