package com.xiaoxin.paperreader.ui.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.random.Random

class PaperOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val warmPaint = Paint()
    private val spinePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val edgeLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f
    }
    private val flashPaint = Paint()

    var grainIntensity: Int = 45
        set(value) {
            field = value.coerceIn(0, 100)
            invalidate()
        }

    var warmLightIntensity: Int = 14
        set(value) {
            field = value.coerceIn(0, 80)
            invalidate()
        }

    var showTwoPageSpine: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isDarkPaper: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private var flashPhase: Int = 0 // 0=idle, 1=invert ink, 2=clear paper
    private var spineGradient: LinearGradient? = null
    private var lastSpineWidth: Int = 0
    private var lastSpineDark: Boolean = false

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val tile = buildPaperGrainTile(256)
        grainPaint.shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    fun triggerEinkFlash(darkTheme: Boolean) {
        isDarkPaper = darkTheme
        removeCallbacks(phase2Runnable)
        removeCallbacks(phaseEndRunnable)
        flashPhase = 1
        invalidate()
        postDelayed(phase2Runnable, 55L)
    }

    private val phase2Runnable = Runnable {
        flashPhase = 2
        invalidate()
        postDelayed(phaseEndRunnable, 55L)
    }

    private val phaseEndRunnable = Runnable {
        flashPhase = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        // 1. Two-page book center spine shadow & stacked paper edges on 12.7" landscape
        if (showTwoPageSpine) {
            val centerX = w / 2f
            val spineHalf = (w * 0.022f).coerceIn(18f, 42f)
            if (spineGradient == null || lastSpineWidth != w || lastSpineDark != isDarkPaper) {
                lastSpineWidth = w
                lastSpineDark = isDarkPaper
                val midAlpha = if (isDarkPaper) 115 else 34
                val sideAlpha = if (isDarkPaper) 28 else 8
                spineGradient = LinearGradient(
                    centerX - spineHalf, 0f,
                    centerX + spineHalf, 0f,
                    intArrayOf(
                        Color.TRANSPARENT,
                        Color.argb(sideAlpha, 20, 18, 15),
                        Color.argb(midAlpha, 15, 13, 10),
                        Color.argb(sideAlpha, 255, 255, 250),
                        Color.TRANSPARENT
                    ),
                    floatArrayOf(0f, 0.36f, 0.5f, 0.62f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            spinePaint.shader = spineGradient
            canvas.drawRect(centerX - spineHalf, 0f, centerX + spineHalf, h.toFloat(), spinePaint)

            // Center binding seam line
            edgeLinePaint.color = if (isDarkPaper) Color.argb(90, 0, 0, 0) else Color.argb(48, 40, 35, 28)
            canvas.drawLine(centerX, 0f, centerX, h.toFloat(), edgeLinePaint)

            // Subtle stacked book page edges on left & right borders
            val stackColor = if (isDarkPaper) Color.argb(55, 90, 88, 82) else Color.argb(45, 120, 112, 98)
            edgeLinePaint.color = stackColor
            for (offset in listOf(3f, 6f, 9f)) {
                canvas.drawLine(offset, 8f, offset, h - 8f, edgeLinePaint)
                canvas.drawLine(w - offset, 8f, w - offset, h - 8f, edgeLinePaint)
            }
        }

        // 2. Matte Paper Fiber & E-Ink Micro-Grain Texture
        if (grainIntensity > 0) {
            val maxAlpha = if (isDarkPaper) 95 else 135
            grainPaint.alpha = ((grainIntensity / 100f) * maxAlpha).toInt().coerceIn(0, 255)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), grainPaint)
        }

        // 3. ComfortLight Warm Amber Frontlight Filter
        if (warmLightIntensity > 0) {
            val alpha = ((warmLightIntensity / 100f) * 115f).toInt().coerceIn(0, 130)
            warmPaint.color = Color.argb(alpha, 255, 172, 78)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), warmPaint)
        }

        // 4. E-Ink Waveform Full Refresh Flash
        if (flashPhase == 1) {
            flashPaint.color = if (isDarkPaper) Color.rgb(222, 219, 210) else Color.rgb(28, 28, 26)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), flashPaint)
        } else if (flashPhase == 2) {
            flashPaint.color = if (isDarkPaper) Color.rgb(24, 24, 22) else Color.rgb(246, 245, 239)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), flashPaint)
        }
    }

    private fun buildPaperGrainTile(size: Int): Bitmap {
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(size * size)
        val rng = Random(1270)

        // Matte E-Ink micro-speckle
        for (i in pixels.indices) {
            val r = rng.nextInt(100)
            pixels[i] = when {
                r < 28 -> Color.argb(rng.nextInt(18, 44), 32, 29, 24)
                r < 52 -> Color.argb(rng.nextInt(14, 34), 252, 250, 244)
                else -> Color.TRANSPARENT
            }
        }
        bmp.setPixels(pixels, 0, size, 0, 0, size, size)

        // Subtle organic paper cellulose fibers
        val fiberCanvas = Canvas(bmp)
        val fiberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 0.8f
        }
        repeat(65) {
            val x1 = rng.nextFloat() * size
            val y1 = rng.nextFloat() * size
            val len = rng.nextFloat() * 14f + 4f
            val angle = (rng.nextFloat() - 0.5f) * 0.7f
            val x2 = x1 + len * kotlin.math.cos(angle)
            val y2 = y1 + len * kotlin.math.sin(angle)
            fiberPaint.color = if (rng.nextBoolean()) {
                Color.argb(22, 45, 40, 32)
            } else {
                Color.argb(20, 255, 253, 246)
            }
            fiberCanvas.drawLine(x1, y1, x2, y2, fiberPaint)
        }
        return bmp
    }
}
