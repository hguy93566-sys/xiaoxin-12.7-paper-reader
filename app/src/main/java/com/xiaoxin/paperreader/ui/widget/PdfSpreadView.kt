package com.xiaoxin.paperreader.ui.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.xiaoxin.paperreader.model.PaperTheme
import java.io.File
import kotlin.math.abs

class PdfSpreadView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    interface Listener {
        fun onPageChanged(currentPage: Int, totalPages: Int)
        fun onCenterTapped()
        fun onSpreadStepped()
    }

    var listener: Listener? = null

    private var pfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null

    var totalPages: Int = 0
        private set
    var currentPage: Int = 0
        private set

    var twoPageMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (value && currentPage % 2 == 1) {
                    currentPage = (currentPage - 1).coerceAtLeast(0)
                }
                resetZoom()
                renderCurrentSpread()
            }
        }

    var paperTheme: PaperTheme = PaperTheme.CARTA_1200
        set(value) {
            field = value
            updatePaperColorFilter()
            invalidate()
        }

    private var leftBitmap: Bitmap? = null
    private var rightBitmap: Bitmap? = null
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pageBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }

    private var scaleFactor = 1f
    private var panX = 0f
    private var panY = 0f
    private val drawMatrix = Matrix()
    private val dstRect = RectF()

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val prev = scaleFactor
                scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(1f, 3.5f)
                val ratio = scaleFactor / prev
                panX = detector.focusX - (detector.focusX - panX) * ratio
                panY = detector.focusY - (detector.focusY - panY) * ratio
                clampPan()
                invalidate()
                return true
            }
        }
    )

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (scaleFactor > 1.05f) {
                    resetZoom()
                } else {
                    scaleFactor = 2.0f
                    panX = e.x - e.x * scaleFactor
                    panY = e.y - e.y * scaleFactor
                    clampPan()
                }
                invalidate()
                return true
            }

            override fun onScroll(
                e1: MotionEvent?,
                e2: MotionEvent,
                distanceX: Float,
                distanceY: Float
            ): Boolean {
                if (scaleFactor > 1.02f) {
                    panX -= distanceX
                    panY -= distanceY
                    clampPan()
                    invalidate()
                    return true
                }
                return false
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (scaleFactor <= 1.04f && e1 != null) {
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    if (abs(dx) > 90 && abs(dx) > abs(dy) * 1.3f) {
                        if (dx < 0) nextSpread() else prevSpread()
                        return true
                    }
                }
                return false
            }

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                val w = width.toFloat().coerceAtLeast(1f)
                val ratioX = e.x / w
                if (scaleFactor <= 1.05f) {
                    when {
                        ratioX < 0.24f -> prevSpread()
                        ratioX > 0.76f -> nextSpread()
                        else -> listener?.onCenterTapped()
                    }
                } else {
                    listener?.onCenterTapped()
                }
                return true
            }
        }
    )

    init {
        updatePaperColorFilter()
    }

    fun openFile(file: File, initialPage: Int = 0, twoPages: Boolean = false) {
        closePdf()
        pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        pdfRenderer = PdfRenderer(pfd!!)
        totalPages = pdfRenderer?.pageCount ?: 0
        twoPageMode = twoPages
        currentPage = initialPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (twoPageMode && currentPage % 2 == 1) {
            currentPage = (currentPage - 1).coerceAtLeast(0)
        }
        resetZoom()
        post { renderCurrentSpread() }
    }

    fun jumpToPage(pageIndex: Int) {
        if (totalPages <= 0) return
        var target = pageIndex.coerceIn(0, totalPages - 1)
        if (twoPageMode && target % 2 == 1) {
            target = (target - 1).coerceAtLeast(0)
        }
        if (target != currentPage) {
            currentPage = target
            resetZoom()
            renderCurrentSpread()
            listener?.onSpreadStepped()
        }
    }

    fun nextSpread(): Boolean {
        val step = if (twoPageMode) 2 else 1
        if (currentPage + step < totalPages) {
            currentPage += step
            resetZoom()
            renderCurrentSpread()
            listener?.onSpreadStepped()
            return true
        }
        return false
    }

    fun prevSpread(): Boolean {
        val step = if (twoPageMode) 2 else 1
        if (currentPage - step >= 0) {
            currentPage = (currentPage - step).coerceAtLeast(0)
            resetZoom()
            renderCurrentSpread()
            listener?.onSpreadStepped()
            return true
        }
        return false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && pdfRenderer != null) {
            resetZoom()
            renderCurrentSpread()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun renderCurrentSpread() {
        val renderer = pdfRenderer ?: return
        if (totalPages <= 0 || width <= 0 || height <= 0) return

        recycleBitmaps()

        val slotW = if (twoPageMode) (width / 2).coerceAtLeast(200) else width
        val slotH = height.coerceAtLeast(200)

        leftBitmap = renderSinglePageBitmap(renderer, currentPage, slotW, slotH)
        if (twoPageMode && currentPage + 1 < totalPages) {
            rightBitmap = renderSinglePageBitmap(renderer, currentPage + 1, slotW, slotH)
        }

        listener?.onPageChanged(currentPage, totalPages)
        invalidate()
    }

    private fun renderSinglePageBitmap(
        renderer: PdfRenderer,
        index: Int,
        maxW: Int,
        maxH: Int
    ): Bitmap? {
        if (index !in 0 until renderer.pageCount) return null
        return runCatching {
            renderer.openPage(index).use { page ->
                val padW = (maxW * 0.94f).toInt().coerceAtLeast(100)
                val padH = (maxH * 0.92f).toInt().coerceAtLeast(100)
                val ratio = minOf(
                    padW.toFloat() / page.width.coerceAtLeast(1),
                    padH.toFloat() / page.height.coerceAtLeast(1)
                ) * 1.35f // Extra crisp DPI for Xiaoxin 12.7" 2944x1840 panel

                val bmpW = (page.width * ratio).toInt().coerceIn(100, 2600)
                val bmpH = (page.height * ratio).toInt().coerceIn(100, 2600)
                val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                Canvas(bmp).drawColor(Color.WHITE)
                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bmp
            }
        }.getOrNull()
    }

    private fun updatePaperColorFilter() {
        val paper = paperTheme.paperColor
        val ink = paperTheme.inkColor

        val pr = Color.red(paper)
        val pg = Color.green(paper)
        val pb = Color.blue(paper)

        val ir = Color.red(ink)
        val ig = Color.green(ink)
        val ib = Color.blue(ink)

        val sr = (pr - ir) / 255f
        val sg = (pg - ig) / 255f
        val sb = (pb - ib) / 255f

        val cm = ColorMatrix(
            floatArrayOf(
                sr, 0f, 0f, 0f, ir.toFloat(),
                0f, sg, 0f, 0f, ig.toFloat(),
                0f, 0f, sb, 0f, ib.toFloat(),
                0f, 0f, 0f, 1f, 0f
            )
        )
        bitmapPaint.colorFilter = ColorMatrixColorFilter(cm)
        pageBorderPaint.color = paperTheme.borderColor
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(paperTheme.paperColor)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.save()
        drawMatrix.reset()
        drawMatrix.postScale(scaleFactor, scaleFactor)
        drawMatrix.postTranslate(panX, panY)
        canvas.concat(drawMatrix)

        val topMargin = h * 0.045f
        val bottomMargin = h * 0.045f
        val availH = (h - topMargin - bottomMargin).coerceAtLeast(100f)

        if (!twoPageMode) {
            leftBitmap?.let { bmp ->
                drawPageFit(canvas, bmp, 0f, topMargin, w, availH)
            }
        } else {
            val halfW = w / 2f
            leftBitmap?.let { bmp ->
                drawPageFit(canvas, bmp, 12f, topMargin, halfW - 20f, availH)
            }
            rightBitmap?.let { bmp ->
                drawPageFit(canvas, bmp, halfW + 8f, topMargin, halfW - 20f, availH)
            }
        }

        canvas.restore()
    }

    private fun drawPageFit(
        canvas: Canvas,
        bmp: Bitmap,
        slotX: Float,
        slotY: Float,
        slotW: Float,
        slotH: Float
    ) {
        val scale = minOf(slotW / bmp.width, slotH / bmp.height)
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = slotX + (slotW - dw) / 2f
        val top = slotY + (slotH - dh) / 2f
        dstRect.set(left, top, left + dw, top + dh)
        canvas.drawBitmap(bmp, null, dstRect, bitmapPaint)
        canvas.drawRect(dstRect, pageBorderPaint)
    }

    private fun resetZoom() {
        scaleFactor = 1f
        panX = 0f
        panY = 0f
    }

    private fun clampPan() {
        val maxPanX = 0f
        val minPanX = width * (1f - scaleFactor)
        val maxPanY = 0f
        val minPanY = height * (1f - scaleFactor)
        panX = panX.coerceIn(minPanX, maxPanX)
        panY = panY.coerceIn(minPanY, maxPanY)
    }

    private fun recycleBitmaps() {
        leftBitmap?.recycle()
        leftBitmap = null
        rightBitmap?.recycle()
        rightBitmap = null
    }

    fun closePdf() {
        recycleBitmaps()
        runCatching { pdfRenderer?.close() }
        pdfRenderer = null
        runCatching { pfd?.close() }
        pfd = null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        closePdf()
    }
}
