package com.toanbb.autokitopen.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import com.toanbb.autokitopen.audio.AudioSettings

class TechWallpaperView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var mode: Int = AudioSettings.WALLPAPER_CYBER_GRID
    private var cachedBitmap: Bitmap? = null
    private var cachedMode: Int = -1

    fun setMode(newMode: Int) {
        if (mode == newMode && cachedBitmap != null) return
        mode = newMode
        if (width > 0 && height > 0) {
            rebuildBitmap(width, height)
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0) {
            rebuildBitmap(w, h)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = cachedBitmap
        if (bmp != null && !bmp.isRecycled) {
            canvas.drawBitmap(bmp, 0f, 0f, null)
        } else {
            canvas.drawColor(0xFF000000.toInt())
        }
    }

    override fun onDetachedFromWindow() {
        cachedBitmap?.recycle()
        cachedBitmap = null
        cachedMode = -1
        super.onDetachedFromWindow()
    }

    private fun rebuildBitmap(w: Int, h: Int) {
        if (cachedBitmap != null && cachedMode == mode &&
            cachedBitmap!!.width == w && cachedBitmap!!.height == h
        ) {
            return
        }
        cachedBitmap?.recycle()
        cachedBitmap = null
        cachedMode = mode

        if (mode == AudioSettings.WALLPAPER_BLACK) {
            return
        }

        val bmp = try {
            Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        } catch (_: OutOfMemoryError) {
            return
        }
        val c = Canvas(bmp)
        when (mode) {
            AudioSettings.WALLPAPER_CYBER_GRID -> drawCyberGrid(c, w.toFloat(), h.toFloat())
            AudioSettings.WALLPAPER_CIRCUIT_HUD -> drawCircuitHud(c, w.toFloat(), h.toFloat())
            AudioSettings.WALLPAPER_CARBON_TECH -> drawCarbonTech(c, w.toFloat(), h.toFloat())
            AudioSettings.WALLPAPER_AURORA_DARK -> drawAuroraDark(c, w.toFloat(), h.toFloat())
            else -> c.drawColor(0xFF000000.toInt())
        }
        cachedBitmap = bmp
    }

    private fun drawCyberGrid(c: Canvas, w: Float, h: Float) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, h,
                intArrayOf(0xFF050914.toInt(), 0xFF0A1628.toInt(), 0xFF06101E.toInt()),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, bgPaint)

        val horizonY = h * 0.54f
        val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f, horizonY, w * 0.55f,
                intArrayOf(0x4400E5FF.toInt(), 0x180077FF.toInt(), 0x00000000),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, glowPaint)

        // Perspective ground grid
        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x3800E5FF
            strokeWidth = 1.5f
        }
        val horizonLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x7700E5FF
            strokeWidth = 2f
        }
        c.drawLine(0f, horizonY, w, horizonY, horizonLinePaint)

        val rows = 10
        for (i in 1..rows) {
            val t = (i.toFloat() / rows)
            val y = horizonY + (h - horizonY) * (t * t)
            linePaint.alpha = (25 + (t * 75).toInt()).coerceIn(25, 110)
            c.drawLine(0f, y, w, y, linePaint)
        }
        val cols = 14
        val vanishX = w * 0.5f
        for (i in -cols..cols) {
            val bottomX = vanishX + (i.toFloat() / cols) * w * 1.4f
            linePaint.alpha = 50
            c.drawLine(vanishX, horizonY, bottomX, h, linePaint)
        }

        // Subtle upper tech dots
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x26A0E8FF }
        val step = (w / 24f).coerceAtLeast(32f)
        var y = step * 0.6f
        while (y < horizonY - 12f) {
            var x = step * 0.6f
            while (x < w) {
                c.drawCircle(x, y, 1.5f, dotPaint)
                x += step
            }
            y += step
        }
    }

    private fun drawCircuitHud(c: Canvas, w: Float, h: Float) {
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f, h * 0.5f, maxOf(w, h) * 0.72f,
                intArrayOf(0xFF0B1C2C.toInt(), 0xFF060E18.toInt(), 0xFF03060B.toInt()),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, bgPaint)

        val cx = w * 0.5f
        val cy = h * 0.5f
        val minDim = minOf(w, h)

        val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x2A00D4FF
            strokeWidth = 2f
        }
        for (rFactor in floatArrayOf(0.24f, 0.36f, 0.48f)) {
            c.drawCircle(cx, cy, minDim * rFactor, ringPaint)
        }

        // Corner HUD brackets
        val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x5500E5FF
            strokeWidth = 3f
        }
        val m = 24f
        val len = minDim * 0.09f
        val corners = arrayOf(
            floatArrayOf(m, m + len, m, m, m + len, m),
            floatArrayOf(w - m - len, m, w - m, m, w - m, m + len),
            floatArrayOf(m, h - m - len, m, h - m, m + len, h - m),
            floatArrayOf(w - m - len, h - m, w - m, h - m, w - m, h - m - len)
        )
        for (pts in corners) {
            val p = Path().apply {
                moveTo(pts[0], pts[1])
                lineTo(pts[2], pts[3])
                lineTo(pts[4], pts[5])
            }
            c.drawPath(p, bracketPaint)
        }

        // Symmetrical PCB circuit traces on left & right wings
        val tracePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = 0x3300D4FF
            strokeWidth = 2f
        }
        val nodePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = 0x6600E5FF
        }
        val wingYs = floatArrayOf(0.22f, 0.38f, 0.62f, 0.78f)
        for ((idx, yf) in wingYs.withIndex()) {
            val y0 = h * yf
            val bendX = w * (0.14f + (idx % 2) * 0.05f)
            val endX = w * (0.26f + (idx % 2) * 0.04f)
            val dy = if (yf < 0.5f) 24f else -24f

            val lp = Path().apply {
                moveTo(0f, y0)
                lineTo(bendX, y0)
                lineTo(bendX + 24f, y0 + dy)
                lineTo(endX, y0 + dy)
            }
            c.drawPath(lp, tracePaint)
            c.drawCircle(endX, y0 + dy, 4f, nodePaint)

            val rp = Path().apply {
                moveTo(w, y0)
                lineTo(w - bendX, y0)
                lineTo(w - bendX - 24f, y0 + dy)
                lineTo(w - endX, y0 + dy)
            }
            c.drawPath(rp, tracePaint)
            c.drawCircle(w - endX, y0 + dy, 4f, nodePaint)
        }
    }

    private fun drawCarbonTech(c: Canvas, w: Float, h: Float) {
        c.drawColor(0xFF0C0E12.toInt())

        val cell = 14f
        val lightTile = Paint().apply { color = 0xFF151921.toInt() }
        val midTile = Paint().apply { color = 0xFF101319.toInt() }
        var row = 0
        var y = 0f
        while (y < h) {
            var col = 0
            var x = 0f
            while (x < w) {
                val p = if ((row + col) % 2 == 0) lightTile else midTile
                c.drawRect(x, y, x + cell - 1f, y + cell * 0.5f, p)
                x += cell
                col++
            }
            y += cell * 0.5f
            row++
        }

        // Vignette for readability
        val vignette = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.5f, h * 0.48f, maxOf(w, h) * 0.72f,
                intArrayOf(0x00000000, 0x88000000.toInt(), 0xCC000000.toInt()),
                floatArrayOf(0.2f, 0.72f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, vignette)

        // Subtle blue automotive accent rails top & bottom
        val railPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(0x0000A8FF, 0x8800C8FF.toInt(), 0x0000A8FF),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
            strokeWidth = 3f
        }
        c.drawLine(w * 0.08f, 6f, w * 0.92f, 6f, railPaint)
        c.drawLine(w * 0.08f, h - 6f, w * 0.92f, h - 6f, railPaint)
    }

    private fun drawAuroraDark(c: Canvas, w: Float, h: Float) {
        val base = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(0xFF050A18.toInt(), 0xFF0A1428.toInt(), 0xFF09081A.toInt()),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, base)

        val blob1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.25f, h * 0.28f, w * 0.55f,
                intArrayOf(0x4000D4B4, 0x160080FF, 0x00000000),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, blob1)

        val blob2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(
                w * 0.78f, h * 0.72f, w * 0.52f,
                intArrayOf(0x3D6C3BFF, 0x162563EB, 0x00000000),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        c.drawRect(0f, 0f, w, h, blob2)
    }
}
