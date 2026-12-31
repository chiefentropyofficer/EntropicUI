package com.entropic.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable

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
        val ruleLayer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(ruleColor)
            cornerRadii = floatArrayOf(
                context.dpF(clampRadiusDp(freeCornerTopLeftDp)), context.dpF(clampRadiusDp(freeCornerTopLeftDp)),
                context.dpF(clampRadiusDp(freeCornerTopRightDp)), context.dpF(clampRadiusDp(freeCornerTopRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomRightDp)), context.dpF(clampRadiusDp(freeCornerBottomRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomLeftDp)), context.dpF(clampRadiusDp(freeCornerBottomLeftDp))
            )
        }
        val fillLayer = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(bgColor)
            cornerRadii = floatArrayOf(
                context.dpF(clampRadiusDp(freeCornerTopLeftDp)), context.dpF(clampRadiusDp(freeCornerTopLeftDp)),
                context.dpF(clampRadiusDp(freeCornerTopRightDp)), context.dpF(clampRadiusDp(freeCornerTopRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomRightDp)), context.dpF(clampRadiusDp(freeCornerBottomRightDp)),
                context.dpF(clampRadiusDp(freeCornerBottomLeftDp)), context.dpF(clampRadiusDp(freeCornerBottomLeftDp))
            )
        }
        return LayerDrawable(arrayOf(ruleLayer, fillLayer)).apply {
            setLayerInset(
                1,
                if (left) strokePx else 0,
                if (top) strokePx else 0,
                if (right) strokePx else 0,
                if (bottom) strokePx else 0
            )
        }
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

    override fun draw(canvas: android.graphics.Canvas) {
        val w = bounds.width().toFloat()
        val h = bounds.height().toFloat()
        if (w <= 0f || h <= 0f) return
        paint.color = bgColor
        canvas.drawRect(0f, 0f, w, h, paint)
        if (signalWash != Color.TRANSPARENT) {
            paint.color = signalWash
            canvas.drawRect(0f, 0f, w, h, paint)
        }
        if (tickPx > 0) {
            paint.color = signalColor
            canvas.drawRect(0f, 0f, tickPx.toFloat(), h, paint)
        }
        if (rulePx > 0) {
            paint.color = bottomRuleColor
            canvas.drawRect(0f, h - rulePx, w, h, paint)
        }
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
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
