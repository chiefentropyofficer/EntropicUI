package com.entropic.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

enum class TrayGlyph {
    CAST,
    SEARCH,
    WIFI,
    BLUETOOTH,
    VOLUME,
    BATTERY,
    GEAR,
    POWER,
    PLUS,
    CLOSE,
    CHEVRON_DOWN,
    CHEVRON_RIGHT,
    CHEVRON_LEFT,
    EDIT_PEN,
    UNDO,
    RESET,
    LOCK,
    UNLOCK,
    PALETTE,
    APP_GRID,
    LINUX
}

enum class AudioBadgeState {
    NONE,
    RED_DENIED,
    GREEN_ACTIVE
}

class GlyphDrawable(
    var glyph: TrayGlyph,
    var color: Int = DatumTokens.INK,
    var accentColor: Int = DatumTokens.SIGNAL,
    var active: Boolean = false,
    level: Int = 4,
    var muted: Boolean = false,
    var charging: Boolean = false,
    var audioBadge: AudioBadgeState = AudioBadgeState.NONE,
    var badgeCutoutColor: Int = DatumTokens.GROUND,
    // Round-15 P3: status colors for the battery fill / charging / low-charge and the
    // audio denial/active badges. DatumTokens.PROVEN/STOP are DARK-palette constants —
    // light "Drafting Paper" themes rendered dark badges (#C94A4A) instead of the
    // theme-aware tokens used everywhere else. Caller-themed exactly like
    // badgeCutoutColor above; the defaults keep non-tray callers unchanged.
    var statusOkColor: Int = DatumTokens.PROVEN,
    var statusStopColor: Int = DatumTokens.STOP,
    var mirrorHorizontal: Boolean = false
) : Drawable() {

    var glyphLevel: Int = level

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val workPath = Path()
    private val workRect = RectF()

    // Round-7 L-2: setAlpha() previously wrote paint.alpha directly, but every
    // draw() re-assigns paint.color (which REPLACES the alpha byte) and never called
    // invalidateSelf — so a caller's fade was silently clobbered on the next frame.
    // The requested modulation is now stored and re-applied proportionally to each
    // color's own alpha at every assignment (the SelectionRowDrawable pattern).
    private var alphaMod = 255

    private fun applyColor(paint: Paint, color: Int) {
        paint.color = color
        if (alphaMod != 255) {
            paint.alpha = (alphaMod * Color.alpha(color)) / 255
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return

        val size = min(b.width(), b.height()).toFloat()
        val ox = b.left + (b.width() - size) * 0.5f
        val oy = b.top + (b.height() - size) * 0.5f
        val u = size / 24f

        canvas.save()
        canvas.translate(ox, oy)
        if (mirrorHorizontal) {
            canvas.scale(-1f, 1f, 12f * u, 12f * u)
        }

        val baseColor = if (active) accentColor else color
        applyColor(strokePaint, baseColor)
        strokePaint.strokeWidth = max(1.4f, 1.9f * u)
        applyColor(fillPaint, baseColor)

        when (glyph) {
            TrayGlyph.CAST -> drawCast(canvas, u, baseColor)
            TrayGlyph.SEARCH -> drawSearch(canvas, u)
            TrayGlyph.WIFI -> drawWifi(canvas, u, baseColor)
            TrayGlyph.BLUETOOTH -> drawBluetooth(canvas, u, baseColor)
            TrayGlyph.VOLUME -> drawVolume(canvas, u, baseColor)
            TrayGlyph.BATTERY -> drawBattery(canvas, u, baseColor)
            TrayGlyph.GEAR -> drawGear(canvas, u)
            TrayGlyph.POWER -> drawPower(canvas, u)
            TrayGlyph.PLUS -> drawPlus(canvas, u)
            TrayGlyph.CLOSE -> drawClose(canvas, u)
            TrayGlyph.CHEVRON_DOWN -> drawChevron(canvas, u, dir = 0)
            TrayGlyph.CHEVRON_RIGHT -> drawChevron(canvas, u, dir = 1)
            TrayGlyph.CHEVRON_LEFT -> drawChevron(canvas, u, dir = 2)
            TrayGlyph.EDIT_PEN -> drawEditPen(canvas, u)
            TrayGlyph.UNDO -> drawUndo(canvas, u)
            TrayGlyph.RESET -> drawReset(canvas, u)
            TrayGlyph.LOCK -> drawLock(canvas, u, locked = true)
            TrayGlyph.UNLOCK -> drawLock(canvas, u, locked = false)
            TrayGlyph.PALETTE -> drawPalette(canvas, u)
            TrayGlyph.APP_GRID -> drawAppGrid(canvas, u)
            TrayGlyph.LINUX -> drawLinuxTerminal(canvas, u)
        }

        canvas.restore()
    }

    private fun drawCast(c: Canvas, u: Float, baseColor: Int) {
        workPath.reset()
        workPath.moveTo(2f * u, 8.5f * u)
        workPath.lineTo(2f * u, 5.5f * u)
        workPath.quadTo(2f * u, 4f * u, 3.5f * u, 4f * u)
        workPath.lineTo(20.5f * u, 4f * u)
        workPath.quadTo(22f * u, 4f * u, 22f * u, 5.5f * u)
        workPath.lineTo(22f * u, 18.5f * u)
        workPath.quadTo(22f * u, 20f * u, 20.5f * u, 20f * u)
        workPath.lineTo(13.5f * u, 20f * u)
        c.drawPath(workPath, strokePaint)

        c.drawCircle(3.2f * u, 19.2f * u, 1.15f * u, fillPaint)
        workRect.set(-1.3f * u, 14.7f * u, 7.7f * u, 23.7f * u)
        c.drawArc(workRect, -90f, 90f, false, strokePaint)
        workRect.set(-5.3f * u, 10.7f * u, 11.7f * u, 27.7f * u)
        c.drawArc(workRect, -90f, 90f, false, strokePaint)

        if (active) {
            applyColor(fillPaint, withAlpha(baseColor, 55))
            workRect.set(4.5f * u, 6.2f * u, 19.5f * u, 17.5f * u)
            c.drawRoundRect(workRect, 1.5f * u, 1.5f * u, fillPaint)
            applyColor(fillPaint, baseColor)
        }
    }

    private fun drawSearch(c: Canvas, u: Float) {
        c.drawCircle(10.5f * u, 10.5f * u, 6.4f * u, strokePaint)
        c.drawLine(15.4f * u, 15.4f * u, 20.6f * u, 20.6f * u, strokePaint)
    }

    private fun drawWifi(c: Canvas, u: Float, baseColor: Int) {
        val cx = 12f * u
        val cy = 18.8f * u
        val dimColor = withAlpha(baseColor, 72)

        val radii = floatArrayOf(5.0f * u, 9.2f * u, 13.4f * u)
        radii.forEachIndexed { idx, rad ->
            applyColor(strokePaint, if (active && glyphLevel >= idx + 2) baseColor else dimColor)
            workRect.set(cx - rad, cy - rad, cx + rad, cy + rad)
            c.drawArc(workRect, -135f, 90f, false, strokePaint)
        }
        applyColor(fillPaint, if (active && glyphLevel >= 1) baseColor else dimColor)
        c.drawCircle(cx, cy, 1.35f * u, fillPaint)

        if (!active) {
            applyColor(strokePaint, dimColor)
            c.drawLine(4.5f * u, 4.5f * u, 19.5f * u, 19.5f * u, strokePaint)
        }
        applyColor(strokePaint, baseColor)
        applyColor(fillPaint, baseColor)
    }

    private fun drawBluetooth(c: Canvas, u: Float, baseColor: Int) {
        applyColor(strokePaint, if (active) baseColor else withAlpha(baseColor, 95))
        workPath.reset()
        workPath.moveTo(7.2f * u, 7.6f * u)
        workPath.lineTo(16.6f * u, 16.2f * u)
        workPath.lineTo(12f * u, 20.5f * u)
        workPath.lineTo(12f * u, 3.5f * u)
        workPath.lineTo(16.6f * u, 7.8f * u)
        workPath.lineTo(7.2f * u, 16.4f * u)
        c.drawPath(workPath, strokePaint)

        if (active && glyphLevel > 0) {
            applyColor(fillPaint, baseColor)
            c.drawCircle(4.4f * u, 12f * u, 1.2f * u, fillPaint)
            c.drawCircle(19.6f * u, 12f * u, 1.2f * u, fillPaint)
        }
    }

    private fun drawVolume(c: Canvas, u: Float, baseColor: Int) {
        workPath.reset()
        workPath.moveTo(4.2f * u, 9.2f * u)
        workPath.lineTo(7.8f * u, 9.2f * u)
        workPath.lineTo(12.4f * u, 5.2f * u)
        workPath.lineTo(12.4f * u, 18.2f * u)
        workPath.lineTo(7.8f * u, 14.2f * u)
        workPath.lineTo(4.2f * u, 14.2f * u)
        workPath.close()
        c.drawPath(workPath, strokePaint)

        if (muted || glyphLevel <= 0) {
            c.drawLine(15.6f * u, 9.2f * u, 20.4f * u, 14.2f * u, strokePaint)
            c.drawLine(20.4f * u, 9.2f * u, 15.6f * u, 14.2f * u, strokePaint)
        } else {
            val dim = withAlpha(baseColor, 75)
            applyColor(strokePaint, if (glyphLevel >= 1) baseColor else dim)
            workRect.set(11.6f * u, 8.2f * u, 17.6f * u, 15.2f * u)
            c.drawArc(workRect, -48f, 96f, false, strokePaint)

            applyColor(strokePaint, if (glyphLevel >= 3) baseColor else dim)
            workRect.set(11.6f * u, 5.4f * u, 21.0f * u, 18.0f * u)
            c.drawArc(workRect, -52f, 104f, false, strokePaint)
            applyColor(strokePaint, baseColor)
        }

        when (audioBadge) {
            AudioBadgeState.RED_DENIED -> {
                val bx = 5.4f * u
                val by = 18.6f * u
                val outerR = 4.6f * u
                val ringR = 3.2f * u
                applyColor(fillPaint, badgeCutoutColor)
                c.drawCircle(bx, by, outerR, fillPaint)
                applyColor(strokePaint, statusStopColor)
                strokePaint.strokeWidth = max(1.4f, 1.45f * u)
                c.drawCircle(bx, by, ringR, strokePaint)
                val d = ringR * 0.68f
                c.drawLine(bx - d, by - d, bx + d, by + d, strokePaint)
                applyColor(strokePaint, baseColor)
                strokePaint.strokeWidth = max(1.4f, 1.9f * u)
                applyColor(fillPaint, baseColor)
            }
            AudioBadgeState.GREEN_ACTIVE -> {
                val bx = 5.4f * u
                val by = 18.6f * u
                applyColor(fillPaint, badgeCutoutColor)
                c.drawCircle(bx, by, 4.4f * u, fillPaint)
                applyColor(fillPaint, statusOkColor)
                c.drawCircle(bx, by, 3.1f * u, fillPaint)
                applyColor(fillPaint, Color.argb(120, 255, 255, 255))
                c.drawCircle(bx - 0.8f * u, by - 0.9f * u, 0.85f * u, fillPaint)
                applyColor(fillPaint, baseColor)
            }
            AudioBadgeState.NONE -> Unit
        }
    }

    private fun drawBattery(c: Canvas, u: Float, baseColor: Int) {
        workRect.set(2.5f * u, 7f * u, 19.2f * u, 17f * u)
        c.drawRoundRect(workRect, 2f * u, 2f * u, strokePaint)
        workRect.set(20.6f * u, 9.8f * u, 22f * u, 14.2f * u)
        c.drawRoundRect(workRect, 0.8f * u, 0.8f * u, fillPaint)

        val pct = glyphLevel.coerceIn(0, 100) / 100f
        val fillColor = when {
            charging -> statusOkColor
            glyphLevel <= 20 -> statusStopColor
            else -> baseColor
        }
        applyColor(fillPaint, fillColor)
        val innerMaxW = 12.8f * u
        val fillW = (innerMaxW * pct).coerceAtLeast(if (glyphLevel > 0) 1.5f * u else 0f)
        workRect.set(4.5f * u, 9f * u, 4.5f * u + fillW, 15f * u)
        c.drawRoundRect(workRect, 1f * u, 1f * u, fillPaint)
        applyColor(fillPaint, baseColor)
    }

    private fun drawGear(c: Canvas, u: Float) {
        val cx = 12f * u
        val cy = 12f * u
        c.drawCircle(cx, cy, 3.2f * u, strokePaint)
        c.drawCircle(cx, cy, 6.7f * u, strokePaint)
        for (i in 0 until 8) {
            val ang = i * (PI / 4.0)
            val x1 = cx + (7.1f * u * cos(ang)).toFloat()
            val y1 = cy + (7.1f * u * sin(ang)).toFloat()
            val x2 = cx + (9.6f * u * cos(ang)).toFloat()
            val y2 = cy + (9.6f * u * sin(ang)).toFloat()
            c.drawLine(x1, y1, x2, y2, strokePaint)
        }
    }

    private fun drawPower(c: Canvas, u: Float) {
        c.drawLine(12f * u, 3.4f * u, 12f * u, 11.4f * u, strokePaint)
        workRect.set(4.6f * u, 5.4f * u, 19.4f * u, 20.2f * u)
        c.drawArc(workRect, -52f, 284f, false, strokePaint)
    }

    private fun drawPlus(c: Canvas, u: Float) {
        c.drawLine(12f * u, 5f * u, 12f * u, 19f * u, strokePaint)
        c.drawLine(5f * u, 12f * u, 19f * u, 12f * u, strokePaint)
    }

    private fun drawClose(c: Canvas, u: Float) {
        c.drawLine(6f * u, 6f * u, 18f * u, 18f * u, strokePaint)
        c.drawLine(18f * u, 6f * u, 6f * u, 18f * u, strokePaint)
    }

    private fun drawChevron(c: Canvas, u: Float, dir: Int) {
        workPath.reset()
        when (dir) {
            0 -> { // Down
                workPath.moveTo(6f * u, 9.2f * u)
                workPath.lineTo(12f * u, 15.2f * u)
                workPath.lineTo(18f * u, 9.2f * u)
            }
            1 -> { // Right
                workPath.moveTo(9.2f * u, 6f * u)
                workPath.lineTo(15.2f * u, 12f * u)
                workPath.lineTo(9.2f * u, 18f * u)
            }
            else -> { // Left
                workPath.moveTo(14.8f * u, 6f * u)
                workPath.lineTo(8.8f * u, 12f * u)
                workPath.lineTo(14.8f * u, 18f * u)
            }
        }
        c.drawPath(workPath, strokePaint)
    }

    private fun drawEditPen(c: Canvas, u: Float) {
        workPath.reset()
        workPath.moveTo(4.5f * u, 19.5f * u)
        workPath.lineTo(8.5f * u, 18.6f * u)
        workPath.lineTo(18.8f * u, 8.3f * u)
        workPath.lineTo(15.7f * u, 5.2f * u)
        workPath.lineTo(5.4f * u, 15.5f * u)
        workPath.close()
        c.drawPath(workPath, strokePaint)
    }

    private fun drawUndo(c: Canvas, u: Float) {
        workPath.reset()
        workPath.moveTo(8.5f * u, 6f * u)
        workPath.lineTo(4.2f * u, 10f * u)
        workPath.lineTo(8.5f * u, 14f * u)
        c.drawPath(workPath, strokePaint)
        workPath.reset()
        workPath.moveTo(4.8f * u, 10f * u)
        workPath.lineTo(14.5f * u, 10f * u)
        workPath.quadTo(19.5f * u, 10f * u, 19.5f * u, 14.5f * u)
        workPath.quadTo(19.5f * u, 18.5f * u, 15f * u, 18.5f * u)
        workPath.lineTo(10f * u, 18.5f * u)
        c.drawPath(workPath, strokePaint)
    }

    private fun drawReset(c: Canvas, u: Float) {
        workRect.set(4.8f * u, 4.8f * u, 19.2f * u, 19.2f * u)
        c.drawArc(workRect, -60f, 295f, false, strokePaint)
        workPath.reset()
        workPath.moveTo(15.2f * u, 3.6f * u)
        workPath.lineTo(18.6f * u, 7.6f * u)
        workPath.lineTo(13.8f * u, 8.8f * u)
        c.drawPath(workPath, strokePaint)
    }

    private fun drawLock(c: Canvas, u: Float, locked: Boolean) {
        workRect.set(5.5f * u, 11f * u, 18.5f * u, 20f * u)
        c.drawRoundRect(workRect, 2.2f * u, 2.2f * u, strokePaint)
        workPath.reset()
        if (locked) {
            workPath.moveTo(8f * u, 11f * u)
            workPath.lineTo(8f * u, 7.8f * u)
            workRect.set(8f * u, 4f * u, 16f * u, 11.6f * u)
            workPath.arcTo(workRect, 180f, 180f, false)
            workPath.lineTo(16f * u, 11f * u)
        } else {
            workPath.moveTo(8f * u, 11f * u)
            workPath.lineTo(8f * u, 7.6f * u)
            workRect.set(8f * u, 4f * u, 16f * u, 11.6f * u)
            workPath.arcTo(workRect, 180f, 140f, false)
        }
        c.drawPath(workPath, strokePaint)
        c.drawCircle(12f * u, 15.5f * u, 1.3f * u, fillPaint)
    }

    private fun drawPalette(c: Canvas, u: Float) {
        workRect.set(3.5f * u, 3.5f * u, 20.5f * u, 20.5f * u)
        c.drawArc(workRect, 35f, 305f, false, strokePaint)
        c.drawCircle(8.5f * u, 9.5f * u, 1.3f * u, fillPaint)
        c.drawCircle(12.2f * u, 7.2f * u, 1.3f * u, fillPaint)
        c.drawCircle(16.2f * u, 9.5f * u, 1.3f * u, fillPaint)
        c.drawCircle(8.8f * u, 14.2f * u, 1.3f * u, fillPaint)
    }

    private fun drawAppGrid(c: Canvas, u: Float) {
        // Modern 3x3 Ubuntu / Start Menu rounded-dot app launcher glyph
        val coords = floatArrayOf(5.8f * u, 12f * u, 18.2f * u)
        val r = 1.85f * u
        for (y in coords) {
            for (x in coords) {
                c.drawCircle(x, y, r, fillPaint)
            }
        }
    }

    private fun drawLinuxTerminal(c: Canvas, u: Float) {
        // Clean desktop Linux console / hypervisor window emblem
        workRect.set(3.2f * u, 4.4f * u, 20.8f * u, 19.6f * u)
        c.drawRoundRect(workRect, 2.4f * u, 2.4f * u, strokePaint)
        workPath.reset()
        workPath.moveTo(7.2f * u, 9.2f * u)
        workPath.lineTo(10.6f * u, 12.2f * u)
        workPath.lineTo(7.2f * u, 15.2f * u)
        c.drawPath(workPath, strokePaint)
        c.drawLine(12.2f * u, 15.2f * u, 16.8f * u, 15.2f * u, strokePaint)
    }

    override fun setAlpha(alpha: Int) {
        alphaMod = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        strokePaint.colorFilter = colorFilter
        fillPaint.colorFilter = colorFilter
        // r11 L-7: parity with setAlpha's round-7 L-2 fix — invalidate on filter change.
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

// ============================================================================
// NATIVE ZERO-DEPENDENCY SVG PARSER & DRAWABLE (FOR ICONIFY VECTORS)
// ============================================================================

data class SvgShape(
    val path: Path,
    val fillColor: Int?,
    val strokeColor: Int?,
    val strokeWidth: Float,
    // Round-20 L-8: one flag per painted property. The single shared flag ORed
    // fill- and stroke-derived conditions, so in a tinted context (every real
    // one) a currentColor/url() value on ONE property tinted the shape's
    // EXPLICITLY COLORED other property too — fill="currentColor"
    // stroke="#FF0000" lost the red stroke (two-tone collapsed to mono), and
    // the mirror case tinted an explicit red fill away.
    val usesCurrentColorFill: Boolean,
    val usesCurrentColorStroke: Boolean,
    /** r12 L-7: dash pattern in user units, pre-scaled by the transform's stroke scale. */
    val dashArray: List<Float>? = null,
    /** Round-17 L-8: accumulated opacity/fill-opacity/stroke-opacity (ancestors × own). */
    val fillAlpha: Float = 1f,
    val strokeAlpha: Float = 1f,
    /** Round-18 M-6: fill was a gradient reference (fill="url(#…)") — no flat color
     *  exists, but the shape still renders: tinted contexts paint the tint (the
     *  currentColor contract) and untinted contexts a flat neutral silhouette. */
    val fillIsUrl: Boolean = false,
    /** Round-19 L-4: stroke was a gradient reference (stroke="url(#…)") — renders
     *  like the url-fill degrade: the tint in mono-color contexts, a flat neutral
     *  stroke otherwise. */
    val strokeIsUrl: Boolean = false
)

data class ParsedSvg(
    val viewBoxX: Float,
    val viewBoxY: Float,
    val viewBoxW: Float,
    val viewBoxH: Float,
    val shapes: List<SvgShape>,
    /**
     * Transform declared on the ROOT `<svg>` element. Per the SVG spec it applies
     * OUTSIDE the viewport (viewBox fit) transform, so the parser must not bake it
     * into shape geometry — MiniSvgDrawable applies it after the fit matrix.
     */
    val rootTransform: Matrix? = null
)

/** Round-18 M-6: untinted gradient-reference fills degrade to this flat neutral
 *  silhouette (tinted contexts paint the tint — the currentColor contract). */
private const val GRADIENT_FILL_DEGRADE = 0xFF808080.toInt()

class MiniSvgDrawable(
    private val svg: ParsedSvg,
    private val tintColor: Int? = null,
    var mirrorHorizontal: Boolean = false
) : Drawable() {

    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val matrix = Matrix()
    private val transformedPath = Path()

    // Round-15 P10c: a dashed icon used to allocate a fresh scaled list, a filter
    // list, and a DashPathEffect for EVERY dashed shape on EVERY draw call.
    // Cache the scaled effect per shape; rebuild only when the fit scale changes
    // (bounds change). Keyed by shape identity — SvgShape equality degenerates to
    // path identity, which is exactly the needed semantics, and the cache is
    // bounded by this drawable's own dashed-shape count.
    private val dashEffectCache = HashMap<SvgShape, Pair<Float, DashPathEffect?>>()

    // Round-7 L-2: same fix as GlyphDrawable — draw() re-assigns drawPaint.color every
    // shape, which replaces the alpha byte a direct setAlpha wrote.
    private var alphaMod = 255

    private fun applyPaintColor(color: Int, shapeAlpha: Float = 1f) {
        // Round-17 L-8: scale the color's own alpha byte by the accumulated shape
        // opacity BEFORE the drawable-level alphaMod, so both compose.
        val scaled = if (shapeAlpha >= 1f) color else
            (color and 0x00FFFFFF) or
                ((Color.alpha(color) * shapeAlpha).roundToInt().coerceIn(0, 255) shl 24)
        drawPaint.color = scaled
        if (alphaMod != 255) {
            drawPaint.alpha = (alphaMod * Color.alpha(scaled)) / 255
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0 || svg.viewBoxW <= 0f || svg.viewBoxH <= 0f) return

        val scale = min(b.width() / svg.viewBoxW, b.height() / svg.viewBoxH)
        val dxLocal = (b.width() - svg.viewBoxW * scale) * 0.5f - svg.viewBoxX * scale
        val dyLocal = (b.height() - svg.viewBoxH * scale) * 0.5f - svg.viewBoxY * scale

        matrix.reset()
        matrix.setScale(scale, scale)
        matrix.postTranslate(dxLocal, dyLocal)
        // Root <svg> transform applies outside the viewport fit per spec — SVG2:
        // "The transform should be applied as if the 'svg' had a parent element
        // with that transform set," i.e. to the PLACED icon. Round-18 H-1: round-17
        // flipped this to preConcat believing it produced the outside order — but
        // per AOSP Matrix.java, preConcat is M' = M × other (other applied BEFORE
        // the existing transform, i.e. inside) while postConcat is M' = other × M
        // (other applied AFTER, i.e. outside). postConcat was already the
        // spec-correct order all along; after the round-17 change a
        // translate-bearing root transform with fit scale ≠ 1 mistranslated by
        // the fit factor (10px became 20px at scale 2).
        svg.rootTransform?.let { matrix.postConcat(it) }
        matrix.postTranslate(b.left.toFloat(), b.top.toFloat())

        canvas.save()
        if (mirrorHorizontal) {
            canvas.scale(-1f, 1f, b.exactCenterX(), b.exactCenterY())
        }

        for (shape in svg.shapes) {
            shape.path.transform(matrix, transformedPath)
            // Round-19 M-4: drawPaint is shared across every shape AND every
            // draw() call, and pathEffect was only ever assigned in the stroke
            // branch below — the round-15 P10c comment says "solid strokes reset
            // the effect each shape", but fills never touched it. Skia applies
            // the path effect to the path BEFORE filling, so a dash left over
            // from a previous dashed stroke shattered a later shape's solid fill
            // into perimeter slivers (<path stroke-dasharray …/><path fill …/>),
            // and a single fill+dashed-stroke shape was correct on frame 1 and
            // corrupted on every later frame (its own stroke's effect persisted
            // in the field into the next draw()'s fill). Reset per shape so
            // every branch starts effect-free.
            drawPaint.pathEffect = null
            val effectiveFill = when {
                // Round-18 M-6: a gradient-reference fill renders like currentColor —
                // the tint in mono-color contexts (restores the single-path tint the
                // round-17 degrade blanked), and a flat neutral silhouette otherwise
                // (an all-gradient icon must show SOMETHING, not parse to null and
                // get negative-cached as unparseable).
                shape.fillIsUrl -> if (tintColor != null) tintColor else GRADIENT_FILL_DEGRADE
                shape.fillColor == null -> null
                tintColor != null && shape.usesCurrentColorFill -> tintColor
                tintColor != null && svg.shapes.size == 1 -> tintColor
                else -> shape.fillColor
            }
            if (effectiveFill != null) {
                drawPaint.style = Paint.Style.FILL
                applyPaintColor(effectiveFill, shape.fillAlpha)
                canvas.drawPath(transformedPath, drawPaint)
            }
            val effectiveStroke = when {
                // Round-19 L-4: url()-stroke degrade — the mirror of the round-18
                // M-6 url-fill degrade above. A url stroke parsed to
                // strokeColor == null and the branch below dropped it, while the
                // parse gate dropped url-stroke-only shapes entirely — an
                // all-url-stroke line-art icon parsed to null and was
                // negative-cached, the identical blank-icon end-state M-6
                // eliminated for the fill flavor. Tinted contexts paint the tint
                // (usesCurrentColorStroke carries isUrlStroke), untinted contexts
                // a flat neutral stroke.
                shape.strokeIsUrl -> if (tintColor != null) tintColor else GRADIENT_FILL_DEGRADE
                shape.strokeColor == null -> null
                tintColor != null && shape.usesCurrentColorStroke -> tintColor
                // Round-20 L-8: the single-shape full-tint clause, symmetric with
                // the fill branch above — a lone stroked icon in a mono-color
                // context is a glyph and tints like a lone filled one (the old
                // asymmetry kept a single-path icon's explicit stroke color while
                // replacing its explicit fill with the tint).
                tintColor != null && svg.shapes.size == 1 -> tintColor
                else -> shape.strokeColor
            }
            if (effectiveStroke != null && shape.strokeWidth > 0f) {
                drawPaint.style = Paint.Style.STROKE
                applyPaintColor(effectiveStroke, shape.strokeAlpha)
                drawPaint.strokeWidth = max(1f, shape.strokeWidth * scale)
                // r12 L-7: the dash pattern (transform-scaled at parse, fit-scaled here)
                // — dasharray icons used to stroke as solid lines. drawPaint is shared
                // across every shape, so solid strokes reset the effect each shape.
                // Round-15 P10c: served from the per-shape cache above — the scaled
                // list + effect objects are only built when the fit scale changes.
                // Round-17 L-8: zero-length entries survive the fit scaling — with
                // this drawable's ROUND caps a "0 4" pattern renders as dots, per
                // spec (the old > 0f filter folded it into a solid 4-on/4-off dash).
                drawPaint.pathEffect = shape.dashArray?.let { spec ->
                    val cached = dashEffectCache[shape]
                    if (cached != null && cached.first == scale) {
                        cached.second
                    } else {
                        val effect = spec.map { it * scale }
                            .takeIf { it.isNotEmpty() }
                            ?.let { floats -> DashPathEffect(floats.toFloatArray(), 0f) }
                        dashEffectCache[shape] = scale to effect
                        effect
                    }
                }
                canvas.drawPath(transformedPath, drawPaint)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        alphaMod = alpha.coerceIn(0, 255)
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        drawPaint.colorFilter = colorFilter
        // r11 L-7: parity with setAlpha's round-7 L-2 fix — without invalidateSelf a
        // filter applied to a live drawable repaints only at the next unrelated
        // invalidation.
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

object MiniSvgParser {
    private val attrRegex = Regex("""([a-zA-Z0-9_:-]+)\s*=\s*["']([^"']*)["']""")
    // Round-17 L-9: the tag scanner matches <path>/<g>/… anywhere in the document —
    // including inside <!-- … --> comments, so a commented-out shape used to
    // render as live geometry on top of the real one. Strip comments before scanning.
    // Round-18 L-7: (a) strip CDATA blocks FIRST — their text content is never
    // markup to this scanner (style/script bodies), but a "<!--" inside one used
    // to eat real tags document-wide up to the next "-->"; (b) after removing
    // closed comments, an UNCLOSED "<!--" still means (per XML) that the rest of
    // the document is comment text — its shapes must not render either.
    // Round-19 L-5 (documented trade-off in (b)): the unclosed-tail strip runs
    // on raw text with no attribute awareness, so a literal "<!--" inside an
    // ATTRIBUTE VALUE (data-note="<!--") truncates the rest of the document.
    // XML — this parser's actual input domain, all Iconify content — forbids
    // "<" in attribute values and rejects such documents outright, so the strip
    // is XML-faithful; only HTML-inlined-SVG-style files that browsers render
    // anyway lose trailing content. Accepted as documented behavior.
    private val commentRegex = Regex("<!--[\\s\\S]*?-->")
    private val cdataRegex = Regex("<!\\[CDATA\\[[\\s\\S]*?\\]\\]>")
    private val unclosedCommentRegex = Regex("<!--[\\s\\S]*$")
    // Round-20 L-9: the attribute group is QUOTE-AWARE. The old lazy [^>]*?
    // ended a tag at the first '>' — including one inside a quoted attribute
    // value — and XML forbids only '<' (and bare '&') in attribute values, not
    // '>', so <path title="a>b" d="M0 0h24" fill="red"/> truncated at title="a
    // and silently dropped the load-bearing attributes that follow (the shape
    // itself for a geometry-bearing truncation). The alternation consumes
    // quoted spans whole; a quote char can only enter through them. An
    // UNBALANCED quote fails every alternative and the tag match fails —
    // malformed input is dropped rather than mis-scanned, which is also what a
    // conformant parser does to the document.
    private val tagRegex = Regex(
        """<(/?)(svg|g|path|circle|rect|ellipse|polygon|polyline|line|defs|clipPath|mask|symbol|marker|linearGradient|radialGradient|pattern|filter|style|title|desc|metadata)\b((?:[^>"']|"[^"]*"|'[^']*')*?)(/?)>"""
    )

    // Round-13 M-11: non-rendering container elements (SVG is case-sensitive; the
    // parser lowercases tag names after matching, so compare lowercased). Geometry
    // nested inside any of these is DEFINITION content — clip paths, masks, symbols,
    // gradient/vector defs — not visible shapes. The old scanner had no container
    // awareness: a <clipPath>-wrapped <path> rendered as a visible black-filled
    // shape layered into the icon (default fill is Color.BLACK).
    private val containerTags = setOf(
        "defs", "clippath", "mask", "symbol", "marker", "lineargradient",
        "radialgradient", "pattern", "filter", "style", "title", "desc", "metadata"
    )

    private data class GroupStyle(
        val fill: String?,
        val stroke: String?,
        val strokeW: Float,
        val dash: List<Float>? = null,
        // Round-18 M-5 (correcting round-17 L-8's model): `opacity` is NOT an
        // inherited property — it composites its GROUP, so only its product is
        // carried down (effOpacity). fill-opacity/stroke-opacity ARE inherited
        // properties whose computed value REPLACES — an unset child keeps the
        // parent's computed value exactly once (no re-multiplication), and a
        // child's own value overrides it.
        val fillOpacity: Float = 1f,
        val strokeOpacity: Float = 1f,
        val effOpacity: Float = 1f,
        val fillRule: String? = null
    )

    /**
     * r12 L-7 + Round-17 L-8: zero-length entries are valid per CSS/SVG — with
     * round caps, "0 4" renders a dotted line — so only a negative list is
     * rejected as invalid. An ODD count is doubled per SVG 1.1 §11.4 ("the list
     * of values is repeated to yield an even number of values");
     * DashPathEffect rejects odd interval arrays. Round-18 L-6: non-finite
     * entries (NaN/Infinity — toFloatOrNull accepts them) are rejected too; the
     * old `all { it > 0f }` guard did, the round-17 rewrite let them through to
     * DashPathEffect (Skia requires a finite total).
     *
     * Return contract (Round-20 M-8): null = ABSENT or INVALID (CSS drops the
     * bad declaration → the inherited property keeps its parent value);
     * EMPTY LIST = an EXPLICIT "none" or an all-zero list — both mean "solid
     * stroke" per SVG 1.1 §11.4 ("a value of none indicates no dashing"; "if
     * all of the values are zero, then the stroke is rendered as a solid line
     * without any dashing") and, on an INHERITED property, a child's explicit
     * none must OVERRIDE the ancestor's dash. The r12 model mapped both valid
     * forms to null, so every consumer's `?: inherited.dash` re-inherited the
     * ancestor's dash — a "solid" path inside a dashed group rendered dashed.
     */
    private fun parseDashArray(raw: String?): List<Float>? {
        val trimmed = raw?.trim()
        if (trimmed.isNullOrEmpty()) return null
        if (trimmed.equals("none", ignoreCase = true)) return emptyList()
        val tokens = trimmed.split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
        val vals = ArrayList<Float>(tokens.size)
        for (tok in tokens) {
            val f = tok.toFloatOrNull()
            if (f == null || !f.isFinite() || f < 0f) return null
            vals.add(f)
        }
        if (vals.isEmpty()) return null
        if (vals.none { it > 0f }) return emptyList()
        return if (vals.size % 2 == 1) vals + vals else vals
    }

    /**
     * Round-19 L-2: toFloatOrNull() accepts "NaN"/"Infinity", and NaN survives
     * coerceIn (every comparison is false) into the alpha math, where
     * (alpha × NaN).roundToInt() = 0 blanks the shape — opacity="NaN" on a top
     * <g> blanked every descendant, and stroke-width="NaN" reached setStrokeWidth
     * as NaN (max(1f, NaN) = NaN). Round-18 L-6 guarded only dasharray. Per the
     * CSS invalid-value rule a non-finite value parses as UNSET: opacity falls
     * back to the initial 1 / the inherited computed value, exactly like an
     * absent attribute (browsers apply the same rule).
     */
    private fun parseFiniteFloat(raw: String?): Float? =
        raw?.toFloatOrNull()?.takeIf { it.isFinite() }

    /** Round-18 M-5: pushes an inherited group style (svg-nested/g). fill-opacity/
     *  stroke-opacity inherit WITH REPLACE (own value ?: parent's computed value);
     *  group opacity never inherits its raw value — only effOpacity's product
     *  carries it down (group opacity composites the group). */
    private fun pushGroupStyle(
        styleStack: ArrayDeque<GroupStyle>,
        attrs: Map<String, String>,
        parent: GroupStyle
    ) {
        val op = parseFiniteFloat(attrs["opacity"])
        val fo = parseFiniteFloat(attrs["fill-opacity"]) ?: parent.fillOpacity
        val so = parseFiniteFloat(attrs["stroke-opacity"]) ?: parent.strokeOpacity
        styleStack.addLast(
            GroupStyle(
                fill = attrs["fill"] ?: parent.fill,
                stroke = attrs["stroke"] ?: parent.stroke,
                strokeW = parseFiniteFloat(attrs["stroke-width"]) ?: parent.strokeW,
                // Round-20 M-8: absent/unparseable inherits the parent's dash;
                // an explicit none/all-zero OVERRIDES it to solid (emptyList).
                dash = when (val d = attrs["stroke-dasharray"]) {
                    null -> parent.dash
                    else -> parseDashArray(d) ?: parent.dash
                },
                fillOpacity = fo,
                strokeOpacity = so,
                effOpacity = parent.effOpacity * (op ?: 1f),
                fillRule = attrs["fill-rule"] ?: parent.fillRule
            )
        )
    }

    fun parse(svgXml: String): ParsedSvg? = runCatching {
        // Round-17 L-9 + Round-18 L-7: CDATA first, then closed comments, then an
        // unclosed comment's tail — see the regex definitions above.
        val src = unclosedCommentRegex.replace(commentRegex.replace(cdataRegex.replace(svgXml, ""), ""), "")
        var vbX = 0f
        var vbY = 0f
        var vbW = 24f
        var vbH = 24f
        val styleStack = ArrayDeque<GroupStyle>().apply {
            // Round-17 L-10: the SVG 1.1/2 initial stroke-width is 1 (the 1.5 was an
            // undocumented deviation — every conformant renderer strokes 1).
            addLast(GroupStyle(fill = null, stroke = null, strokeW = 1f))
        }
        // Accumulated transform per nesting level (root = identity). SVG `transform`
        // attributes were previously ignored entirely, so any Iconify vector that
        // positions its glyph via transform="translate(..)" rendered misplaced/clipped.
        val matrixStack = ArrayDeque<Matrix>().apply { addLast(Matrix()) }
        val shapes = ArrayList<SvgShape>()
        var sawRootSvg = false
        var rootTransform: Matrix? = null
        // Nesting depth inside non-rendering containers (see containerTags). Tags
        // consumed while skipDepth > 0 are definition content and never reach the
        // shape/style/transform machinery — including nested <g>, whose push/pop
        // stays balanced because both its open and close are skipped together.
        var skipDepth = 0

        for (match in tagRegex.findAll(src)) {
            val isClosing = match.groupValues[1] == "/"
            val tag = match.groupValues[2].lowercase()
            val rawAttrs = match.groupValues[3]
            val isSelfClosing = match.groupValues[4] == "/"

            if (tag in containerTags) {
                // Track nesting only; containers never render and never push style.
                if (isClosing) {
                    if (skipDepth > 0) skipDepth--
                } else if (!isSelfClosing) {
                    skipDepth++
                }
                continue
            }
            if (skipDepth > 0) continue

            if (isClosing) {
                // r11 L-4: </svg> pops the style stack like </g> — the nested-svg branch
                // pushes a group-style entry that previously never popped.
                if ((tag == "g" || tag == "svg") && styleStack.size > 1) {
                    styleStack.removeLast()
                }
                if ((tag == "g" || tag == "svg") && matrixStack.size > 1) {
                    matrixStack.removeLast()
                }
                continue
            }

            val attrs = extractAttrs(rawAttrs)

            if (tag == "svg") {
                // r11 L-4: only the ROOT svg establishes the viewport (a nested svg's
                // viewBox used to overwrite the root's, corrupting every later fit),
                // and only the root RESETS the style stack — a nested <svg> pushes a
                // group-style entry derived from the ENCLOSING group (styleStack.last,
                // not .first, which wiped every enclosing <g> style so later shapes
                // lost their inherited fill/stroke). Its closing tag pops both stacks
                // like a group's; self-closing svgs push nothing.
                val nested = sawRootSvg
                if (!nested) {
                    val vb = attrs["viewBox"] ?: attrs["viewbox"]
                    if (!vb.isNullOrBlank()) {
                        val parts = vb.trim().split(Regex("""[\s,]+""")).mapNotNull { it.toFloatOrNull()?.takeIf { f -> f.isFinite() } }
                        if (parts.size == 4 && parts[2] > 0f && parts[3] > 0f) {
                            vbX = parts[0]
                            vbY = parts[1]
                            vbW = parts[2]
                            vbH = parts[3]
                        }
                    } else {
                        attrs["width"]?.replace("px", "", ignoreCase = true)?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }?.let { if (it > 0f) vbW = it }
                        attrs["height"]?.replace("px", "", ignoreCase = true)?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() }?.let { if (it > 0f) vbH = it }
                    }
                }
                if (!isSelfClosing) {
                    val base = if (nested) styleStack.last() else styleStack.first()
                    if (!nested) styleStack.clear()
                    pushGroupStyle(styleStack, attrs, base)
                    if (!nested) {
                        // The ROOT svg's transform applies OUTSIDE the viewport transform
                        // per spec — keep it aside for MiniSvgDrawable instead of baking
                        // it into shape geometry. Nested <svg> elements behave like
                        // groups and keep stacking normally.
                        rootTransform = parseTransform(attrs["transform"])
                    } else {
                        pushTransform(matrixStack, attrs["transform"])
                        val nx = parseFiniteFloat(attrs["x"]) ?: 0f
                        val ny = parseFiniteFloat(attrs["y"]) ?: 0f
                        if (nx != 0f || ny != 0f) {
                            matrixStack.last().preTranslate(nx, ny)
                        }
                    }
                }
                sawRootSvg = true
                continue
            }

            if (tag == "g") {
                if (!isSelfClosing) {
                    pushGroupStyle(styleStack, attrs, styleStack.last())
                    pushTransform(matrixStack, attrs["transform"])
                }
                continue
            }

            val path = when (tag) {
                "path" -> attrs["d"]?.let { parsePathData(it) }
                "circle" -> {
                    val cx = attrs["cx"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val cy = attrs["cy"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val r = attrs["r"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    if (r > 0f) Path().apply { addCircle(cx, cy, r, Path.Direction.CW) } else null
                }
                "ellipse" -> {
                    val cx = attrs["cx"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val cy = attrs["cy"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val rx = attrs["rx"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    val ry = attrs["ry"]?.toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
                    if (rx > 0f && ry > 0f) {
                        Path().apply { addOval(RectF(cx - rx, cy - ry, cx + rx, cy + ry), Path.Direction.CW) }
                    } else null
                }
                "rect" -> {
                    val x = parseFiniteFloat(attrs["x"]) ?: 0f
                    val y = parseFiniteFloat(attrs["y"]) ?: 0f
                    val w = parseFiniteFloat(attrs["width"]) ?: 0f
                    val h = parseFiniteFloat(attrs["height"]) ?: 0f
                    val rawRx = parseFiniteFloat(attrs["rx"])?.coerceAtLeast(0f)
                    val rawRy = parseFiniteFloat(attrs["ry"])?.coerceAtLeast(0f)
                    val rx = rawRx ?: rawRy ?: 0f
                    val ry = rawRy ?: rawRx ?: 0f
                    if (w > 0f && h > 0f) {
                        Path().apply { addRoundRect(RectF(x, y, x + w, y + h), rx, ry, Path.Direction.CW) }
                    } else null
                }
                "line" -> {
                    val x1 = parseFiniteFloat(attrs["x1"]) ?: 0f
                    val y1 = parseFiniteFloat(attrs["y1"]) ?: 0f
                    val x2 = parseFiniteFloat(attrs["x2"]) ?: 0f
                    val y2 = parseFiniteFloat(attrs["y2"]) ?: 0f
                    Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
                }
                "polygon", "polyline" -> {
                    val pts = (attrs["points"] ?: "").trim()
                        .split(Regex("""[\s,]+"""))
                        .mapNotNull { it.toFloatOrNull()?.takeIf { f -> f.isFinite() } }
                    if (pts.size >= 4) {
                        Path().apply {
                            moveTo(pts[0], pts[1])
                            var i = 2
                            while (i + 1 < pts.size) {
                                lineTo(pts[i], pts[i + 1])
                                i += 2
                            }
                            if (tag == "polygon") close()
                        }
                    } else null
                }
                else -> null
            } ?: continue

            val inherited = styleStack.last()
            val effectiveFillRule = (attrs["fill-rule"] ?: inherited.fillRule)?.trim()
            if (effectiveFillRule.equals("evenodd", ignoreCase = true)) {
                path.fillType = Path.FillType.EVEN_ODD
            }

            // Apply the accumulated transform chain (ancestors · own) in user space, before
            // the viewBox fit matrix that MiniSvgDrawable applies at draw time.
            val composed = Matrix(matrixStack.last())
            parseTransform(attrs["transform"])?.let { composed.preConcat(it) }
            if (!composed.isIdentity) {
                path.transform(composed)
            }

            val rawFill = (attrs["fill"] ?: inherited.fill)?.trim()
            val rawStroke = (attrs["stroke"] ?: inherited.stroke)?.trim()
            val rawStrokeW = parseFiniteFloat(attrs["stroke-width"]) ?: inherited.strokeW
            // Round-20 M-8: absent/unparseable inherits; explicit none/all-zero
            // overrides to solid (emptyList) — see parseDashArray.
            val rawDash = when (val d = attrs["stroke-dasharray"]) {
                null -> inherited.dash
                else -> parseDashArray(d) ?: inherited.dash
            }
            // Round-18 M-5: per-shape opacity (attrs or CSS style — extractAttrs
            // folds style declarations into the map): the shape's own opacity
            // applies to the whole shape; fill/stroke-opacity REPLACE the
            // inherited computed value. effOpacity carries the product of all
            // ancestor group opacities. Approximation (unchanged): group opacity
            // composites per shape rather than flattening the group first, so
            // overlapping shapes in a translucent group show their overlap.
            val shapeOpacity = parseFiniteFloat(attrs["opacity"]) ?: 1f
            val shapeFillOpacity = parseFiniteFloat(attrs["fill-opacity"]) ?: inherited.fillOpacity
            val shapeStrokeOpacity = parseFiniteFloat(attrs["stroke-opacity"]) ?: inherited.strokeOpacity
            val fillAlpha = (inherited.effOpacity * shapeOpacity * shapeFillOpacity).coerceIn(0f, 1f)
            val strokeAlpha = (inherited.effOpacity * shapeOpacity * shapeStrokeOpacity).coerceIn(0f, 1f)
            // Stroke width must follow the transform's scale: baking geometry without
            // scaling the stroke leaves `scale(.5)` icons outlined at full thickness
            // (bloated blobs). Approximate the (possibly non-uniform) transform with
            // sqrt(|det|), the geometric-mean scale of the two axes.
            // Round-15 P10a: the ROOT <svg> transform is deliberately kept out of
            // matrixStack (MiniSvgDrawable composes it AFTER the viewBox fit), so
            // composedScale(composed) excluded it — a root transform="scale(k)" scaled
            // the geometry but not the stroke width or dash pattern. Fold the root
            // transform's geometric-mean scale into the same factor (the drawable's
            // fit-scale multiplication completes the chain).
            val strokeScale = composedScale(composed) *
                (rootTransform?.let { composedScale(it) } ?: 1f)
            val strokeW = rawStrokeW * strokeScale
            // r12 L-7: dash lengths follow the same transform scaling as strokeW.
            val dash = rawDash?.map { it * strokeScale }

            val isCurrentFill = rawFill == null || rawFill.equals("currentColor", ignoreCase = true)
            val isCurrentStroke = rawStroke != null && rawStroke.equals("currentColor", ignoreCase = true)
            // Round-17 M-8 + Round-18 M-6: a gradient reference (fill="url(#g)"; the
            // gradient defs themselves are skipped as containers) must not fall into
            // parseSvgColor → null → Color.BLACK (every gradient shape a black blob)
            // NOR be silently dropped (round-17's degrade lost url-fill-only shapes
            // entirely — blanking whole all-gradient icons and regressing the
            // single-path tint case). The shape now carries fillIsUrl and renders
            // like currentColor: tinted contexts paint the tint, untinted contexts
            // a flat neutral silhouette.
            val isUrlFill = rawFill != null && rawFill.startsWith("url(", ignoreCase = true)
            val isUrlStroke = rawStroke != null && rawStroke.startsWith("url(", ignoreCase = true)

            val fillInt = when {
                rawFill == null -> Color.BLACK
                rawFill.equals("none", ignoreCase = true) || rawFill.equals("transparent", ignoreCase = true) -> null
                rawFill.equals("currentColor", ignoreCase = true) -> Color.BLACK
                isUrlFill -> null
                else -> {
                    val parsed = parseSvgColor(rawFill)
                    when {
                        parsed == null -> Color.BLACK
                        Color.alpha(parsed) == 0 -> null
                        else -> parsed
                    }
                }
            }
            val strokeInt = when {
                rawStroke == null -> null
                rawStroke.equals("none", ignoreCase = true) || rawStroke.equals("transparent", ignoreCase = true) -> null
                rawStroke.equals("currentColor", ignoreCase = true) -> Color.BLACK
                isUrlStroke -> null
                else -> parseSvgColor(rawStroke)?.takeIf { Color.alpha(it) != 0 }
            }

            // Round-18 M-6: a url()-filled shape is always added (fillIsUrl) — the
            // old gate dropped fill-only gradient shapes entirely.
            // Round-19 L-4: a url()-STROKED shape is always added too (strokeIsUrl)
            // — fill="none" stroke="url(#g)" line art was dropped the same way.
            if (fillInt != null || strokeInt != null || isUrlFill || isUrlStroke) {
                shapes.add(
                    SvgShape(
                        path = path,
                        fillColor = fillInt,
                        strokeColor = strokeInt,
                        strokeWidth = strokeW,
                        usesCurrentColorFill = isCurrentFill || isUrlFill,
                        usesCurrentColorStroke = isCurrentStroke || isUrlStroke,
                        dashArray = dash,
                        fillAlpha = fillAlpha,
                        strokeAlpha = strokeAlpha,
                        fillIsUrl = isUrlFill,
                        strokeIsUrl = isUrlStroke
                    )
                )
            }
        }

        if (shapes.isEmpty()) null else ParsedSvg(vbX, vbY, vbW, vbH, shapes, rootTransform)
    }.getOrNull()

    private fun extractAttrs(raw: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (m in attrRegex.findAll(raw)) {
            map[m.groupValues[1].lowercase(java.util.Locale.ROOT)] = m.groupValues[2].trim()
        }
        map["style"]?.split(";")?.forEach { decl ->
            val idx = decl.indexOf(':')
            if (idx > 0) {
                val k = decl.substring(0, idx).trim().lowercase(java.util.Locale.ROOT)
                val v = decl.substring(idx + 1).trim()
                    .replace(Regex("""\s*!important\s*$""", RegexOption.IGNORE_CASE), "")
                    .trim()
                if (k.isNotEmpty() && v.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    /**
     * Pushes [raw]'s parsed transform onto [stack] composed below the current top
     * (parent · own). ALWAYS pushes — identity composition when [raw] is null/blank —
     * because the closing-tag handler pops every matched open. The old early return
     * made a no-transform <g> pop its PARENT's transform off the stack on close,
     * misplacing every sibling shape that followed it.
     */
    /** Geometric-mean scale factor of [m] (1f for identity; sqrt(|det|) otherwise). */
    private fun composedScale(m: Matrix): Float {
        val v = FloatArray(9)
        m.getValues(v)
        val det = v[Matrix.MSCALE_X] * v[Matrix.MSCALE_Y] - v[Matrix.MSKEW_X] * v[Matrix.MSKEW_Y]
        val s = kotlin.math.sqrt(kotlin.math.abs(det))
        return if (s.isFinite() && s > 0f) s else 1f
    }

    private fun pushTransform(stack: ArrayDeque<Matrix>, raw: String?) {
        val composed = Matrix(stack.last())
        parseTransform(raw)?.let { composed.preConcat(it) }
        stack.addLast(composed)
    }

    /**
     * Parses an SVG `transform` attribute (any number of whitespace/comma-separated
     * functions). Functions compose left-to-right per the SVG spec — the leftmost is the
     * outermost matrix — which `preConcat` in sequence produces on Android.
     */
    private fun parseTransform(raw: String?): Matrix? {
        if (raw.isNullOrBlank()) return null
        val m = Matrix()
        var any = false
        val fnRegex = Regex("""\b(translate|scale|rotate|matrix|skewX|skewY)\s*\(([^)]*)\)""")
        for (fnMatch in fnRegex.findAll(raw)) {
            val fn = fnMatch.groupValues[1]
            // Round-20 L-1: toFloatOrNull() accepts "NaN"/"Infinity", and a
            // non-finite arg poisons the matrix (every transformed point NaN —
            // the shape vanishes). Per the SVG error rule an invalid transform
            // list is ignored entirely (identity), so one non-finite argument
            // invalidates the whole attribute rather than the single function.
            val tokens = fnMatch.groupValues[2].trim().split(Regex("""[\s,]+""")).filter { it.isNotEmpty() }
            val args = ArrayList<Float>(tokens.size)
            for (tok in tokens) {
                val f = tok.toFloatOrNull()
                if (f == null || !f.isFinite()) return null
                args.add(f)
            }
            val step = Matrix()
            when (fn) {
                "translate" -> step.setTranslate(args.getOrElse(0) { 0f }, args.getOrElse(1) { 0f })
                "scale" -> {
                    val sx = args.getOrElse(0) { 1f }
                    val sy = args.getOrElse(1) { sx }
                    step.setScale(sx, sy)
                }
                "rotate" -> {
                    val deg = args.getOrElse(0) { 0f }
                    if (args.size >= 3) step.setRotate(deg, args[1], args[2]) else step.setRotate(deg)
                }
                "matrix" -> if (args.size >= 6) {
                    // SVG matrix(a,b,c,d,e,f) = [[a c e],[b d f],[0 0 1]]. Android
                    // Matrix.setValues takes the row-major 9-float array
                    // [a c e b d f 0 0 1] and throws ArrayIndexOutOfBoundsException
                    // on anything shorter — the 6 bare affine entries crash it.
                    step.setValues(
                        floatArrayOf(args[0], args[2], args[4], args[1], args[3], args[5], 0f, 0f, 1f)
                    )
                }
                "skewX" -> step.setSkew(kotlin.math.tan(args.getOrElse(0) { 0f } * (PI / 180f).toFloat()), 0f)
                "skewY" -> step.setSkew(0f, kotlin.math.tan(args.getOrElse(0) { 0f } * (PI / 180f).toFloat()))
                else -> continue
            }
            m.preConcat(step)
            any = true
        }
        return if (any) m else null
    }

    private fun parseSvgColor(raw: String): Int? {
        val s = raw.trim()
        if (s.startsWith("#")) {
            // Normalize the compact/alpha hex forms Color.parseColor can't take on every
            // API level: #RGB (3), #RGBA (4), #RRGGBB (6), #RRGGBBAA (8).
            val body = s.substring(1)
            val argb = when (body.length) {
                3 -> {
                    val r = body[0].digitToIntOrNull(16) ?: return null
                    val g = body[1].digitToIntOrNull(16) ?: return null
                    val b = body[2].digitToIntOrNull(16) ?: return null
                    Color.rgb(r * 17, g * 17, b * 17)
                }
                4 -> {
                    val r = body[0].digitToIntOrNull(16) ?: return null
                    val g = body[1].digitToIntOrNull(16) ?: return null
                    val b = body[2].digitToIntOrNull(16) ?: return null
                    val a = body[3].digitToIntOrNull(16) ?: return null
                    Color.argb(a * 17, r * 17, g * 17, b * 17)
                }
                6 -> runCatching { Color.parseColor("#$body") }.getOrNull()
                8 -> {
                    val argbHex = body.substring(6, 8) + body.substring(0, 6) // RRGGBBAA -> AARRGGBB
                    runCatching { Color.parseColor("#$argbHex") }.getOrNull()
                }
                else -> null
            }
            return argb
        }
        if (s.startsWith("rgb", ignoreCase = true)) {
            // Handles rgb(r,g,b), rgb(r% g% b%) and rgba(r,g,b,a) / rgba(r% g% b% / a%).
            val inner = s.substringAfter("(", "").substringBefore(")", "")
            val parts = inner.split(',', '/', ' ')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (parts.size >= 3) {
                fun channel(tok: String, pctScale: Boolean): Int? {
                    val clean = tok.removeSuffix("%")
                    // Round-20 L-1: NaN survives roundToInt's coercion path oddly
                    // and Infinity coerces to an endpoint — a non-finite channel
                    // is an invalid color (the existing null → fallback path),
                    // never a value.
                    val v = clean.toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
                    return if (pctScale) (v * 2.55f).roundToInt().coerceIn(0, 255)
                    else v.roundToInt().coerceIn(0, 255)
                }
                val r = channel(parts[0], parts[0].endsWith("%")) ?: return null
                val g = channel(parts[1], parts[1].endsWith("%")) ?: return null
                val b = channel(parts[2], parts[2].endsWith("%")) ?: return null
                val alpha = if (parts.size >= 4) {
                    val aTok = parts[3]
                    // Round-20 L-1: NaN survives coerceIn (all comparisons false)
                    // into (NaN × 255).roundToInt() = 0 — fully transparent; a
                    // non-finite alpha is absent, like an unparseable one.
                    val aVal = aTok.removeSuffix("%").toFloatOrNull()?.takeIf { it.isFinite() }
                        ?: return Color.rgb(r, g, b)
                    val a = if (aTok.endsWith("%")) aVal / 100f else aVal
                    (a.coerceIn(0f, 1f) * 255f).roundToInt()
                } else 255
                return Color.argb(alpha, r, g, b)
            }
        }
        // Round-17 L-7: SVG 1.1's color keywords (the CSS3 extended set, plus
        // rebeccapurple from CSS Colors 4). Color.parseColor accepts only ~22
        // basics, so fill="orange" rendered black and stroke="orange" vanished.
        namedColors[s.lowercase(Locale.ROOT)]?.let { return it }
        return runCatching { Color.parseColor(s) }.getOrNull()
    }

    // ARGB-packed (0xFF alpha); keys lowercase — parseSvgColor lowercases lookups.
    private val namedColors: Map<String, Int> = mapOf(
        "aliceblue" to 0xFFF0F8FF.toInt(), "antiquewhite" to 0xFFFAEBD7.toInt(),
        "aqua" to 0xFF00FFFF.toInt(), "aquamarine" to 0xFF7FFFD4.toInt(),
        "azure" to 0xFFF0FFFF.toInt(), "beige" to 0xFFF5F5DC.toInt(),
        "bisque" to 0xFFFFE4C4.toInt(), "black" to 0xFF000000.toInt(),
        "blanchedalmond" to 0xFFFFEBCD.toInt(), "blue" to 0xFF0000FF.toInt(),
        "blueviolet" to 0xFF8A2BE2.toInt(), "brown" to 0xFFA52A2A.toInt(),
        "burlywood" to 0xFFDEB887.toInt(), "cadetblue" to 0xFF5F9EA0.toInt(),
        "chartreuse" to 0xFF7FFF00.toInt(), "chocolate" to 0xFFD2691E.toInt(),
        "coral" to 0xFFFF7F50.toInt(), "cornflowerblue" to 0xFF6495ED.toInt(),
        "cornsilk" to 0xFFFFF8DC.toInt(), "crimson" to 0xFFDC143C.toInt(),
        "cyan" to 0xFF00FFFF.toInt(), "darkblue" to 0xFF00008B.toInt(),
        "darkcyan" to 0xFF008B8B.toInt(), "darkgoldenrod" to 0xFFB8860B.toInt(),
        "darkgray" to 0xFFA9A9A9.toInt(), "darkgreen" to 0xFF006400.toInt(),
        "darkgrey" to 0xFFA9A9A9.toInt(), "darkkhaki" to 0xFFBDB76B.toInt(),
        "darkmagenta" to 0xFF8B008B.toInt(), "darkolivegreen" to 0xFF556B2F.toInt(),
        "darkorange" to 0xFFFF8C00.toInt(), "darkorchid" to 0xFF9932CC.toInt(),
        "darkred" to 0xFF8B0000.toInt(), "darksalmon" to 0xFFE9967A.toInt(),
        "darkseagreen" to 0xFF8FBC8F.toInt(), "darkslateblue" to 0xFF483D8B.toInt(),
        "darkslategray" to 0xFF2F4F4F.toInt(), "darkslategrey" to 0xFF2F4F4F.toInt(),
        "darkturquoise" to 0xFF00CED1.toInt(), "darkviolet" to 0xFF9400D3.toInt(),
        "deeppink" to 0xFFFF1493.toInt(), "deepskyblue" to 0xFF00BFFF.toInt(),
        "dimgray" to 0xFF696969.toInt(), "dimgrey" to 0xFF696969.toInt(),
        "dodgerblue" to 0xFF1E90FF.toInt(), "firebrick" to 0xFFB22222.toInt(),
        "floralwhite" to 0xFFFFFAF0.toInt(), "forestgreen" to 0xFF228B22.toInt(),
        "fuchsia" to 0xFFFF00FF.toInt(), "gainsboro" to 0xFFDCDCDC.toInt(),
        "ghostwhite" to 0xFFF8F8FF.toInt(), "gold" to 0xFFFFD700.toInt(),
        "goldenrod" to 0xFFDAA520.toInt(), "gray" to 0xFF808080.toInt(),
        "green" to 0xFF008000.toInt(), "greenyellow" to 0xFFADFF2F.toInt(),
        "grey" to 0xFF808080.toInt(), "honeydew" to 0xFFF0FFF0.toInt(),
        "hotpink" to 0xFFFF69B4.toInt(), "indianred" to 0xFFCD5C5C.toInt(),
        "indigo" to 0xFF4B0082.toInt(), "ivory" to 0xFFFFFFF0.toInt(),
        "khaki" to 0xFFF0E68C.toInt(), "lavender" to 0xFFE6E6FA.toInt(),
        "lavenderblush" to 0xFFFFF0F5.toInt(), "lawngreen" to 0xFF7CFC00.toInt(),
        "lemonchiffon" to 0xFFFFFACD.toInt(), "lightblue" to 0xFFADD8E6.toInt(),
        "lightcoral" to 0xFFF08080.toInt(), "lightcyan" to 0xFFE0FFFF.toInt(),
        "lightgoldenrodyellow" to 0xFFFAFAD2.toInt(), "lightgray" to 0xFFD3D3D3.toInt(),
        "lightgreen" to 0xFF90EE90.toInt(), "lightgrey" to 0xFFD3D3D3.toInt(),
        "lightpink" to 0xFFFFB6C1.toInt(), "lightsalmon" to 0xFFFFA07A.toInt(),
        "lightseagreen" to 0xFF20B2AA.toInt(), "lightskyblue" to 0xFF87CEFA.toInt(),
        "lightslategray" to 0xFF778899.toInt(), "lightslategrey" to 0xFF778899.toInt(),
        "lightsteelblue" to 0xFFB0C4DE.toInt(), "lightyellow" to 0xFFFFFFE0.toInt(),
        "lime" to 0xFF00FF00.toInt(), "limegreen" to 0xFF32CD32.toInt(),
        "linen" to 0xFFFAF0E6.toInt(), "magenta" to 0xFFFF00FF.toInt(),
        "maroon" to 0xFF800000.toInt(), "mediumaquamarine" to 0xFF66CDAA.toInt(),
        "mediumblue" to 0xFF0000CD.toInt(), "mediumorchid" to 0xFFBA55D3.toInt(),
        "mediumpurple" to 0xFF9370DB.toInt(), "mediumseagreen" to 0xFF3CB371.toInt(),
        "mediumslateblue" to 0xFF7B68EE.toInt(), "mediumspringgreen" to 0xFF00FA9A.toInt(),
        "mediumturquoise" to 0xFF48D1CC.toInt(), "mediumvioletred" to 0xFFC71585.toInt(),
        "midnightblue" to 0xFF191970.toInt(), "mintcream" to 0xFFF5FFFA.toInt(),
        "mistyrose" to 0xFFFFE4E1.toInt(), "moccasin" to 0xFFFFE4B5.toInt(),
        "navajowhite" to 0xFFFFDEAD.toInt(), "navy" to 0xFF000080.toInt(),
        "oldlace" to 0xFFFDF5E6.toInt(), "olive" to 0xFF808000.toInt(),
        "olivedrab" to 0xFF6B8E23.toInt(), "orange" to 0xFFFFA500.toInt(),
        "orangered" to 0xFFFF4500.toInt(), "orchid" to 0xFFDA70D6.toInt(),
        "palegoldenrod" to 0xFFEEE8AA.toInt(), "palegreen" to 0xFF98FB98.toInt(),
        "paleturquoise" to 0xFFAFEEEE.toInt(), "palevioletred" to 0xFFDB7093.toInt(),
        "papayawhip" to 0xFFFFEFD5.toInt(), "peachpuff" to 0xFFFFDAB9.toInt(),
        "peru" to 0xFFCD853F.toInt(), "pink" to 0xFFFFC0CB.toInt(),
        "plum" to 0xFFDDA0DD.toInt(), "powderblue" to 0xFFB0E0E6.toInt(),
        "purple" to 0xFF800080.toInt(), "rebeccapurple" to 0xFF663399.toInt(),
        "red" to 0xFFFF0000.toInt(), "rosybrown" to 0xFFBC8F8F.toInt(),
        "royalblue" to 0xFF4169E1.toInt(), "saddlebrown" to 0xFF8B4513.toInt(),
        "salmon" to 0xFFFA8072.toInt(), "sandybrown" to 0xFFF4A460.toInt(),
        "seagreen" to 0xFF2E8B57.toInt(), "seashell" to 0xFFFFF5EE.toInt(),
        "sienna" to 0xFFA0522D.toInt(), "silver" to 0xFFC0C0C0.toInt(),
        "skyblue" to 0xFF87CEEB.toInt(), "slateblue" to 0xFF6A5ACD.toInt(),
        "slategray" to 0xFF708090.toInt(), "slategrey" to 0xFF708090.toInt(),
        "snow" to 0xFFFFFAFA.toInt(), "springgreen" to 0xFF00FF7F.toInt(),
        "steelblue" to 0xFF4682B4.toInt(), "tan" to 0xFFD2B48C.toInt(),
        "teal" to 0xFF008080.toInt(), "thistle" to 0xFFD8BFD8.toInt(),
        "tomato" to 0xFFFF6347.toInt(), "transparent" to Color.TRANSPARENT, "turquoise" to 0xFF40E0D0.toInt(),
        "violet" to 0xFFEE82EE.toInt(), "wheat" to 0xFFF5DEB3.toInt(),
        "white" to 0xFFFFFFFF.toInt(), "whitesmoke" to 0xFFF5F5F5.toInt(),
        "yellow" to 0xFFFFFF00.toInt(), "yellowgreen" to 0xFF9ACD32.toInt()
    )

    private class PathReader(private val s: String) {
        var pos = 0
        val len = s.length

        fun skipSep() {
            while (pos < len) {
                val c = s[pos]
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == ',') pos++ else break
            }
        }

        fun hasNext(): Boolean {
            skipSep()
            return pos < len
        }

        fun peekChar(): Char? {
            skipSep()
            return if (pos < len) s[pos] else null
        }

        fun isCommand(c: Char): Boolean = (c in 'A'..'Z') || (c in 'a'..'z')

        fun readCommand(): Char {
            skipSep()
            return s[pos++]
        }

        fun readFlag(): Boolean {
            skipSep()
            if (pos >= len) return false
            val c = s[pos++]
            return c == '1'
        }

        fun readFloat(): Float {
            skipSep()
            val start = pos
            if (pos < len && (s[pos] == '+' || s[pos] == '-')) pos++
            var hasDot = false
            while (pos < len) {
                val c = s[pos]
                if (c in '0'..'9') {
                    pos++
                } else if (c == '.' && !hasDot) {
                    hasDot = true
                    pos++
                } else {
                    break
                }
            }
            if (pos < len && (s[pos] == 'e' || s[pos] == 'E')) {
                val expStart = pos
                pos++
                if (pos < len && (s[pos] == '+' || s[pos] == '-')) pos++
                val digitsStart = pos
                while (pos < len && s[pos] in '0'..'9') pos++
                if (pos == digitsStart) pos = expStart
            }
            if (pos == start) return 0f
            return s.substring(start, pos).toFloatOrNull()?.takeIf { it.isFinite() } ?: 0f
        }
    }

    fun parsePathData(d: String): Path {
        val path = Path()
        val r = PathReader(d)
        var cmd = ' '
        var cx = 0f
        var cy = 0f
        var sx = 0f
        var sy = 0f
        var lastCtrlX = 0f
        var lastCtrlY = 0f
        var prevCmd = ' '

        while (r.hasNext()) {
            val startPos = r.pos
            val next = r.peekChar() ?: break
            if (r.isCommand(next)) {
                cmd = r.readCommand()
            } else if (cmd == ' ') {
                break
            }

            when (cmd) {
                'M', 'm' -> {
                    val rel = cmd == 'm'
                    val x = r.readFloat() + if (rel) cx else 0f
                    val y = r.readFloat() + if (rel) cy else 0f
                    path.moveTo(x, y)
                    cx = x; cy = y; sx = x; sy = y
                    cmd = if (rel) 'l' else 'L'
                }
                'L', 'l' -> {
                    val rel = cmd == 'l'
                    val x = r.readFloat() + if (rel) cx else 0f
                    val y = r.readFloat() + if (rel) cy else 0f
                    path.lineTo(x, y)
                    cx = x; cy = y
                }
                'H', 'h' -> {
                    val x = r.readFloat() + if (cmd == 'h') cx else 0f
                    path.lineTo(x, cy)
                    cx = x
                }
                'V', 'v' -> {
                    val y = r.readFloat() + if (cmd == 'v') cy else 0f
                    path.lineTo(cx, y)
                    cy = y
                }
                'C', 'c' -> {
                    val rel = cmd == 'c'
                    val ox = if (rel) cx else 0f
                    val oy = if (rel) cy else 0f
                    val x1 = r.readFloat() + ox
                    val y1 = r.readFloat() + oy
                    val x2 = r.readFloat() + ox
                    val y2 = r.readFloat() + oy
                    val x = r.readFloat() + ox
                    val y = r.readFloat() + oy
                    path.cubicTo(x1, y1, x2, y2, x, y)
                    lastCtrlX = x2; lastCtrlY = y2
                    cx = x; cy = y
                }
                'S', 's' -> {
                    val rel = cmd == 's'
                    val ox = if (rel) cx else 0f
                    val oy = if (rel) cy else 0f
                    val x1 = if (prevCmd in "CcSs") 2f * cx - lastCtrlX else cx
                    val y1 = if (prevCmd in "CcSs") 2f * cy - lastCtrlY else cy
                    val x2 = r.readFloat() + ox
                    val y2 = r.readFloat() + oy
                    val x = r.readFloat() + ox
                    val y = r.readFloat() + oy
                    path.cubicTo(x1, y1, x2, y2, x, y)
                    lastCtrlX = x2; lastCtrlY = y2
                    cx = x; cy = y
                }
                'Q', 'q' -> {
                    val rel = cmd == 'q'
                    val ox = if (rel) cx else 0f
                    val oy = if (rel) cy else 0f
                    val x1 = r.readFloat() + ox
                    val y1 = r.readFloat() + oy
                    val x = r.readFloat() + ox
                    val y = r.readFloat() + oy
                    path.quadTo(x1, y1, x, y)
                    lastCtrlX = x1; lastCtrlY = y1
                    cx = x; cy = y
                }
                'T', 't' -> {
                    val rel = cmd == 't'
                    val ox = if (rel) cx else 0f
                    val oy = if (rel) cy else 0f
                    val x1 = if (prevCmd in "QqTt") 2f * cx - lastCtrlX else cx
                    val y1 = if (prevCmd in "QqTt") 2f * cy - lastCtrlY else cy
                    val x = r.readFloat() + ox
                    val y = r.readFloat() + oy
                    path.quadTo(x1, y1, x, y)
                    lastCtrlX = x1; lastCtrlY = y1
                    cx = x; cy = y
                }
                'A', 'a' -> {
                    val rel = cmd == 'a'
                    val rx = r.readFloat()
                    val ry = r.readFloat()
                    val rot = r.readFloat()
                    val largeArc = r.readFlag()
                    val sweep = r.readFlag()
                    val x = r.readFloat() + if (rel) cx else 0f
                    val y = r.readFloat() + if (rel) cy else 0f
                    drawArcTo(path, cx, cy, x, y, rx, ry, rot, largeArc, sweep)
                    cx = x; cy = y
                }
                'Z', 'z' -> {
                    path.close()
                    cx = sx; cy = sy
                    cmd = ' '
                }
                else -> break
            }
            if (r.pos == startPos) break
            prevCmd = cmd
        }
        return path
    }

    private fun drawArcTo(
        path: Path, x0: Float, y0: Float, x: Float, y: Float,
        aIn: Float, bIn: Float, thetaDeg: Float,
        isMoreThanHalf: Boolean, isPositiveArc: Boolean
    ) {
        if (x0 == x && y0 == y) return
        var rx = abs(aIn).toDouble()
        var ry = abs(bIn).toDouble()
        if (rx == 0.0 || ry == 0.0) {
            path.lineTo(x, y)
            return
        }
        val theta = Math.toRadians(thetaDeg.toDouble())
        val cosT = cos(theta)
        val sinT = sin(theta)

        val dx2 = (x0 - x) / 2.0
        val dy2 = (y0 - y) / 2.0
        val x1p = cosT * dx2 + sinT * dy2
        val y1p = -sinT * dx2 + cosT * dy2

        var rxSq = rx * rx
        var rySq = ry * ry
        val x1pSq = x1p * x1p
        val y1pSq = y1p * y1p

        val lambda = x1pSq / rxSq + y1pSq / rySq
        if (lambda > 1.0) {
            val s = sqrt(lambda)
            rx *= s; ry *= s
            rxSq = rx * rx; rySq = ry * ry
        }

        val num = max(0.0, rxSq * rySq - rxSq * y1pSq - rySq * x1pSq)
        val den = rxSq * y1pSq + rySq * x1pSq
        if (den == 0.0) {
            path.lineTo(x, y)
            return
        }
        val sign = if (isMoreThanHalf == isPositiveArc) -1.0 else 1.0
        val coef = sign * sqrt(num / den)
        val cxp = coef * (rx * y1p / ry)
        val cyp = coef * -(ry * x1p / rx)

        val cx = cosT * cxp - sinT * cyp + (x0 + x) / 2.0
        val cy = sinT * cxp + cosT * cyp + (y0 + y) / 2.0

        val ux = (x1p - cxp) / rx
        val uy = (y1p - cyp) / ry
        val vx = (-x1p - cxp) / rx
        val vy = (-y1p - cyp) / ry

        fun vecAngle(ax: Double, ay: Double, bx: Double, by: Double): Double {
            val dot = ax * bx + ay * by
            val mag = sqrt((ax * ax + ay * ay) * (bx * bx + by * by))
            val ratio = (dot / max(1e-9, mag)).coerceIn(-1.0, 1.0)
            val ang = acos(ratio)
            return if (ax * by - ay * bx < 0) -ang else ang
        }

        val startAngle = vecAngle(1.0, 0.0, ux, uy)
        var sweepAngle = vecAngle(ux, uy, vx, vy)
        if (!isPositiveArc && sweepAngle > 0) sweepAngle -= 2.0 * PI
        else if (isPositiveArc && sweepAngle < 0) sweepAngle += 2.0 * PI

        val segs = max(1, ceil(abs(sweepAngle) / (PI / 2.0)).toInt())
        val delta = sweepAngle / segs
        var eta1 = startAngle
        val alpha = sin(delta) * (sqrt(4.0 + 3.0 * tan(delta / 2.0) * tan(delta / 2.0)) - 1.0) / 3.0

        var p1x = x0.toDouble()
        var p1y = y0.toDouble()
        for (i in 0 until segs) {
            val eta2 = eta1 + delta
            val cos1 = cos(eta1); val sin1 = sin(eta1)
            val cos2 = cos(eta2); val sin2 = sin(eta2)

            val e2x = cx + rx * cosT * cos2 - ry * sinT * sin2
            val e2y = cy + rx * sinT * cos2 + ry * cosT * sin2

            val d1x = -rx * cosT * sin1 - ry * sinT * cos1
            val d1y = -rx * sinT * sin1 + ry * cosT * cos1
            val d2x = -rx * cosT * sin2 - ry * sinT * cos2
            val d2y = -rx * sinT * sin2 + ry * cosT * cos2

            val q1x = p1x + alpha * d1x
            val q1y = p1y + alpha * d1y
            val q2x = e2x - alpha * d2x
            val q2y = e2y - alpha * d2y

            path.cubicTo(
                q1x.toFloat(), q1y.toFloat(),
                q2x.toFloat(), q2y.toFloat(),
                e2x.toFloat(), e2y.toFloat()
            )
            p1x = e2x; p1y = e2y; eta1 = eta2
        }
    }
}

// ============================================================================
// CUSTOM DESKTOP CONTROLS (ZERO STOCK CHECKBOXES OR BLUE SEEKBARS)
// ============================================================================

class EntropicSwitch(
    context: Context,
    private val theme: ThemeState,
    private val label: String,
    initialChecked: Boolean,
    private val onToggle: (Boolean) -> Unit
) : LinearLayout(context) {

    var isChecked: Boolean = initialChecked
        private set

    private var thumbProgress: Float = if (initialChecked) 1f else 0f
    private var hovered = false

    private val trackView = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(context.dp(38), context.dp(20))
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val r = context.dpF(DatumTokens.RADIUS_WELL_DP)
            val offTrack = DatumTokens.ruleColor(theme)
            val onTrack = DatumTokens.ruleActiveColor(theme)

            rect.set(1f, 1f, w - 1f, h - 1f)
            paint.style = Paint.Style.FILL
            paint.color = blendColors(offTrack, onTrack, thumbProgress)
            canvas.drawRoundRect(rect, r, r, paint)

            paint.style = Paint.Style.STROKE
            paint.strokeWidth = context.dpF(1f)
            paint.color = if (hovered || thumbProgress > 0.5f) {
                DatumTokens.inkSecondaryColor(theme)
            } else {
                DatumTokens.ruleActiveColor(theme)
            }
            canvas.drawRoundRect(rect, r, r, paint)

            val pad = context.dpF(2.5f)
            val thumbSize = h - pad * 2f
            val minX = pad
            val maxX = w - pad - thumbSize
            val x = minX + (maxX - minX) * thumbProgress
            rect.set(x, pad, x + thumbSize, pad + thumbSize)
            paint.style = Paint.Style.FILL
            paint.color = if (thumbProgress > 0.5f) DatumTokens.inkColor(theme) else DatumTokens.inkMutedColor(theme)
            canvas.drawRoundRect(rect, context.dpF(1f), context.dpF(1f), paint)
        }
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        // Round-8 L-6: DPAD/keyboard parity — the rail segments and glyph buttons are
        // focusable with visible states; switches must be reachable the same way.
        isFocusable = true
        val padH = context.dp(10)
        val padV = context.dp(8)
        setPadding(padH, padV, padH, padV)
        applyRowBg(false)

        val textView = TextView(context).apply {
            text = label
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(safeColor(theme.textPrimary))
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        addView(textView)
        addView(trackView)

        setOnHoverListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> { hovered = true; applyRowBg(true); trackView.invalidate() }
                MotionEvent.ACTION_HOVER_EXIT -> { hovered = false; applyRowBg(isFocused); trackView.invalidate() }
            }
            false
        }
        // L-6: symmetric with the hover listener — losing focus must not drop a
        // still-hovered row to the flat idle background.
        setOnFocusChangeListener { _, hasFocus ->
            applyRowBg(hasFocus || hovered)
            trackView.invalidate()
        }
        setOnClickListener {
            setChecked(!isChecked, notify = true)
        }
        updateA11yDescription()
    }

    // Round-15 P10f: the switch never exposed its checked state — TalkBack
    // announced only the label with no on/off. The description carries the state
    // and refreshes (with a spoken announcement) on every toggle.
    private fun updateA11yDescription() {
        val state = if (isChecked) "on" else "off"
        contentDescription = "$label, $state"
        stateDescription = state
    }

    private var thumbAnimator: ValueAnimator? = null

    fun setChecked(checked: Boolean, notify: Boolean = false) {
        if (isChecked == checked) return
        isChecked = checked
        updateA11yDescription()
        // Cancel the previous toggle's animator so rapid taps can't run two concurrent
        // 120ms animations writing thumbProgress to conflicting values each frame.
        thumbAnimator?.cancel()
        thumbAnimator = ValueAnimator.ofFloat(thumbProgress, if (checked) 1f else 0f).apply {
            duration = 120L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                thumbProgress = it.animatedValue as Float
                trackView.invalidate()
            }
            start()
        }
        if (notify) onToggle(isChecked)
    }

    override fun onDetachedFromWindow() {
        thumbAnimator?.cancel()
        thumbAnimator = null
        super.onDetachedFromWindow()
    }

    private fun applyRowBg(hl: Boolean) {
        background = DatumDrawables.flatPlate(
            context = context,
            bgColor = if (hl) DatumTokens.hoverPlateColor(theme) else Color.TRANSPARENT,
            radiusDp = DatumTokens.RADIUS_WELL_DP
        )
    }
}

class EntropicSlider(
    context: Context,
    private val theme: ThemeState,
    private val label: String,
    private val minVal: Int,
    private val maxVal: Int,
    initialVal: Int,
    private val unit: String = "",
    private val onHoverState: (Boolean, String) -> Unit = { _, _ -> },
    private val onGestureStart: () -> Unit = {},
    private val onValueChanged: (Int) -> Unit,
    private val onGestureEnd: (Int) -> Unit = {}
) : LinearLayout(context) {

    private var currentValue: Int = initialVal.coerceIn(minVal, maxVal)
    private var hovered = false
    private var dragging = false

    // Round-8 L-6: a held DPAD/+/- key runs the same begin→nudge→end gesture contract
    // as a touch drag, so onGestureStart/End (undo snapshots, drag guards, highlight)
    // fire exactly once per key gesture.
    private var keyGestureActive = false

    // Single shared track inset: onDraw and touch hit-mapping must map x→value
    // with the exact same padding or the thumb position lies about the value.
    private val trackPadXPx = context.dpF(6f)

    private val valueBadge = TextView(context).apply {
        text = formatVal(currentValue)
        textSize = 11.5f
        typeface = Typeface.MONOSPACE
        fontFeatureSettings = "tnum"
        setTextColor(DatumTokens.inkSecondaryColor(theme))
    }

    private val trackBar = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            setMeasuredDimension(w, context.dp(24))
        }

        override fun onDraw(canvas: Canvas) {
            val padX = trackPadXPx
            val usableW = max(1f, width - padX * 2f)
            val cy = height * 0.5f
            val trackH = context.dpF(2f)
            val ratio = (currentValue - minVal).toFloat() / max(1, maxVal - minVal)
            val thumbX = padX + usableW * ratio.coerceIn(0f, 1f)

            paint.style = Paint.Style.FILL
            paint.color = DatumTokens.ruleColor(theme)
            rect.set(padX, cy - trackH * 0.5f, width - padX, cy + trackH * 0.5f)
            canvas.drawRect(rect, paint)

            val accent = if (dragging || this@EntropicSlider.isFocused) {
                DatumTokens.signalColor(theme)
            } else {
                DatumTokens.inkSecondaryColor(theme)
            }
            paint.color = accent
            rect.set(padX, cy - trackH * 0.5f, thumbX, cy + trackH * 0.5f)
            canvas.drawRect(rect, paint)

            val thumbW = context.dpF(if (dragging) 6f else 4f)
            val thumbH = context.dpF(14f)
            rect.set(thumbX - thumbW * 0.5f, cy - thumbH * 0.5f, thumbX + thumbW * 0.5f, cy + thumbH * 0.5f)
            paint.style = Paint.Style.FILL
            paint.color = DatumTokens.inkColor(theme)
            canvas.drawRoundRect(rect, context.dpF(1f), context.dpF(1f), paint)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragging = true
                    onGestureStart()
                    updateFromX(event.x)
                    onHoverState(true, "$label ${formatVal(currentValue)}")
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    // Round-15 P6: a scrim/Escape close mid-drag hides this row while
                    // the in-flight touch stream keeps delivering to it (visibility
                    // GONE does not cancel an established target). Self-cancel once
                    // hidden and gate further moves — no blind value writes from a
                    // drawer the user can no longer see.
                    if (dragging && !isShown) {
                        dragging = false
                        parent?.requestDisallowInterceptTouchEvent(false)
                        invalidate()
                        onGestureEnd(currentValue)
                        if (!hovered) onHoverState(false, "")
                        return true
                    }
                    if (!dragging) return true
                    updateFromX(event.x)
                    onHoverState(true, "$label ${formatVal(currentValue)}")
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) return true
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    onGestureEnd(currentValue)
                    if (!hovered) onHoverState(false, "")
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateFromX(x: Float) {
            val padX = trackPadXPx
            val usableW = max(1f, width - padX * 2f)
            val frac = ((x - padX) / usableW).coerceIn(0f, 1f)
            val next = (minVal + Math.round(frac * (maxVal - minVal))).coerceIn(minVal, maxVal)
            if (next != currentValue) {
                currentValue = next
                valueBadge.text = formatVal(currentValue)
                invalidate()
                onValueChanged(currentValue)
            } else {
                invalidate()
            }
        }
    }

    init {
        orientation = VERTICAL
        // Round-8 L-6: reachable + adjustable by DPAD/keyboard like every other control.
        isFocusable = true
        setPadding(context.dp(4), context.dp(5), context.dp(4), context.dp(5))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(context).apply {
                text = label
                textSize = 12.5f
                setTextColor(safeColor(theme.textPrimary))
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(valueBadge)
        }
        addView(header)
        addView(trackBar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(24)))

        setOnHoverListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> {
                    hovered = true
                    trackBar.invalidate()
                    onHoverState(true, "$label ${formatVal(currentValue)}")
                }
                MotionEvent.ACTION_HOVER_EXIT -> {
                    hovered = false
                    trackBar.invalidate()
                    if (!dragging) onHoverState(false, "")
                }
            }
            false
        }
    }

    private fun formatVal(v: Int): String = if (unit.isBlank()) v.toString() else "$v$unit"

    // Round-15 P10d: the whole row (label + value-badge area above the bar) is the
    // slider's touch surface — 48dp guidance — not just the 24dp bar. Events no child
    // consumes land on this LinearLayout; forward them to the bar translated into
    // bar-local coordinates, so a press on the label starts the same drag the bar
    // itself would (the bar clamps the value fraction to its track range).
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val local = MotionEvent.obtain(event)
        local.setLocation(event.x - trackBar.left, event.y - trackBar.top)
        val handled = trackBar.dispatchTouchEvent(local)
        local.recycle()
        return handled
    }

    // Round-8 L-6: key-driven adjustment mirroring the touch gesture contract. First
    // key-down opens the gesture (dragging visuals + onGestureStart), repeats nudge by
    // one step, key-up closes it (onGestureEnd) — identical undo/drag-guard semantics
    // to a touch drag.
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val dir = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MINUS -> -1
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_EQUALS -> 1
            else -> return super.onKeyDown(keyCode, event)
        }
        if (!keyGestureActive) {
            keyGestureActive = true
            dragging = true
            onGestureStart()
            trackBar.invalidate()
        }
        val next = (currentValue + dir).coerceIn(minVal, maxVal)
        if (next != currentValue) {
            currentValue = next
            valueBadge.text = formatVal(currentValue)
            trackBar.invalidate()
            onValueChanged(currentValue)
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
            keyCode == KeyEvent.KEYCODE_MINUS || keyCode == KeyEvent.KEYCODE_PLUS ||
            keyCode == KeyEvent.KEYCODE_EQUALS
        ) {
            if (keyGestureActive) {
                keyGestureActive = false
                dragging = false
                trackBar.invalidate()
                onGestureEnd(currentValue)
            }
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // Round-13 L-6: a key gesture can end in a focus loss instead of a key-up — hold
    // DPAD_RIGHT, then move focus away (DPAD_UP/DOWN falls through to super). The
    // still-held key's KEYCODE_DPAD_RIGHT key-up is then delivered to the newly
    // focused view, so the old path left the slider stuck in dragging=true (signal
    // track on an unfocused row) and the NEXT key gesture skipped onGestureStart
    // entirely — breaking the undo-snapshot/drag-guard contract the r8 L-6 comment
    // above calls load-bearing. Ending the gesture here mirrors the key-up close.
    fun setValue(v: Int) {
        if (dragging) return
        val clamped = v.coerceIn(minVal, maxVal)
        if (clamped != currentValue) {
            currentValue = clamped
            valueBadge.text = formatVal(currentValue)
            trackBar.invalidate()
        }
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocused: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocused)
        if (!gainFocus && keyGestureActive) {
            keyGestureActive = false
            dragging = false
            trackBar.invalidate()
            onGestureEnd(currentValue)
        } else {
            trackBar.invalidate()
        }
    }
}

class GlyphButtonView(
    context: Context,
    private val theme: ThemeState,
    val drawable: GlyphDrawable,
    iconSizeDp: Int,
    padDp: Int = 7,
    private val highlighted: Boolean = false,
    // Round-15 P2: icon-only buttons were invisible to TalkBack — the class exposed
    // no label at all, so close/undo/lock/reorder buttons across every modal
    // announced nothing. The label becomes the contentDescription (the repo's own
    // norm — tray buttons label their icon-only views). Blank keeps the caller free
    // to set its own description afterwards (tray items do).
    label: String = ""
) : View(context) {

    private var iconPx = context.dp(iconSizeDp)
    private var padPx = context.dp(padDp)
    private var hovered = false
    // Reused per-draw bounds (round-7 L-1): onDraw runs on every hover, focus, and
    // telemetry invalidation — a fresh Rect each frame is pure GC churn.
    private val glyphBounds = Rect()

    init {
        isClickable = true
        isFocusable = true
        if (label.isNotBlank()) contentDescription = label
        applyBg()
        setOnHoverListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER -> { hovered = true; applyBg(); invalidate() }
                MotionEvent.ACTION_HOVER_EXIT -> { hovered = false; applyBg(); invalidate() }
            }
            false
        }
        // Keyboard/DPAD parity: the top-rail text segments show a clear focus wash,
        // so glyph tray buttons (volume, bluetooth, wifi, settings, power) must too.
        setOnFocusChangeListener { _, hasFocus -> applyBg(); invalidate() }
    }

    // Round-15 P10e: pressed-state feedback — hover and focus had visible washes
    // but a click/press showed nothing until the action landed.
    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        applyBg()
        invalidate()
    }

    private fun applyBg() {
        val accent = safeColor(theme.accent)
        val fill = when {
            highlighted -> DatumTokens.signalWashColor(theme)
            isPressed -> withAlpha(accent, 44)
            hovered || isFocused -> DatumTokens.hoverPlateColor(theme)
            else -> Color.TRANSPARENT
        }
        val stroke = if (highlighted) accent else Color.TRANSPARENT
        background = DatumTokens.flatRect(
            context = context,
            fillColor = fill,
            strokeColor = stroke,
            strokeDp = if (highlighted) 1f else 0f,
            radiusDp = 0f
        )
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val total = iconPx + padPx * 2
        setMeasuredDimension(total, total)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        glyphBounds.set(padPx, padPx, width - padPx, height - padPx)
        drawable.bounds = glyphBounds
        drawable.draw(canvas)
    }
}
