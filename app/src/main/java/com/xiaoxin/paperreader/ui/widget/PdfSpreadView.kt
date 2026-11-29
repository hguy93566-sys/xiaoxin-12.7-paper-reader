package com.xiaoxin.paperreader.ui.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.xiaoxin.paperreader.model.PaperTheme
import com.xiaoxin.paperreader.model.PdfCropMode
import com.xiaoxin.paperreader.parser.CbzParser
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
        fun onEdgeVerticalSlide(isLeftEdge: Boolean, deltaRatioY: Float)
        fun onRulerDrag(yRatio: Float)
    }

    var listener: Listener? = null

    private var pfd: ParcelFileDescriptor? = null
    private var pdfRenderer: PdfRenderer? = null
    private var cbzFile: File? = null
    private var cbzEntries: List<String> = emptyList()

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

    var cropMode: PdfCropMode = PdfCropMode.NONE
        set(value) {
            if (field != value) {
                field = value
                recomputeCropRects()
                invalidate()
            }
        }

    var contrastBoost: Float = 1.12f
        set(value) {
            field = value.coerceIn(1.0f, 1.85f)
            updatePaperColorFilter()
            invalidate()
        }

    var mangaRtl: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var edgeGestureEnabled: Boolean = true
    var readingRulerActive: Boolean = false

    private var leftBitmap: Bitmap? = null
    private var rightBitmap: Bitmap? = null
    private val leftSrcRect = Rect()
    private val rightSrcRect = Rect()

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

    private var activeEdgeSlide: Int = 0 // 0=none, 1=left, 2=right
    private var lastTouchY: Float = 0f

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val prev = scaleFactor
                scaleFactor = (scaleFactor * detector.scaleFactor).coerceIn(1f, 3.8f)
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
                if (readingRulerActive && e1 != null) {
                    val rx = e2.x / width.coerceAtLeast(1)
                    if (rx in 0.2f..0.8f) {
                        listener?.onRulerDrag(e2.y / height.coerceAtLeast(1))
                        return true
                    }
                }
                return false
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (scaleFactor <= 1.04f && e1 != null && activeEdgeSlide == 0) {
                    val dx = e2.x - e1.x
                    val dy = e2.y - e1.y
                    if (abs(dx) > 90 && abs(dx) > abs(dy) * 1.3f) {
                        if (mangaRtl) {
                            if (dx > 0) nextSpread() else prevSpread()
                        } else {
                            if (dx < 0) nextSpread() else prevSpread()
                        }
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
                        ratioX < 0.24f -> if (mangaRtl) nextSpread() else prevSpread()
                        ratioX > 0.76f -> if (mangaRtl) prevSpread() else nextSpread()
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
        closeDocument()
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

    fun openCbzFile(file: File, initialPage: Int = 0, twoPages: Boolean = false) {
        closeDocument()
        cbzFile = file
        cbzEntries = CbzParser.listImageEntries(file)
        totalPages = cbzEntries.size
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
        if (w > 0 && h > 0 && (pdfRenderer != null || cbzFile != null)) {
            resetZoom()
            renderCurrentSpread()
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)

        if (edgeGestureEnabled && scaleFactor <= 1.05f && event.pointerCount == 1) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val rx = event.x / w
                    activeEdgeSlide = when {
                        rx < 0.055f -> 1
                        rx > 0.945f -> 2
                        else -> 0
                    }
                    lastTouchY = event.y
                }
                MotionEvent.ACTION_MOVE -> {
                    if (activeEdgeSlide != 0) {
                        val dy = lastTouchY - event.y
                        if (abs(dy) > 4f) {
                            lastTouchY = event.y
                            listener?.onEdgeVerticalSlide(
                                isLeftEdge = activeEdgeSlide == 1,
                                deltaRatioY = dy / (h * 0.65f)
                            )
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (activeEdgeSlide != 0) {
                        activeEdgeSlide = 0
                    }
                }
            }
        }

        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun renderCurrentSpread() {
        if (totalPages <= 0 || width <= 0 || height <= 0) return

        recycleBitmaps()

        val slotW = if (twoPageMode) (width / 2).coerceAtLeast(200) else width
        val slotH = height.coerceAtLeast(200)

        leftBitmap = loadSinglePageBitmap(currentPage, slotW, slotH)
        if (twoPageMode && currentPage + 1 < totalPages) {
            rightBitmap = loadSinglePageBitmap(currentPage + 1, slotW, slotH)
        }
        recomputeCropRects()

        listener?.onPageChanged(currentPage, totalPages)
        invalidate()
    }

    private fun loadSinglePageBitmap(index: Int, maxW: Int, maxH: Int): Bitmap? {
        val renderer = pdfRenderer
        if (renderer != null) {
            if (index !in 0 until renderer.pageCount) return null
            return runCatching {
                renderer.openPage(index).use { page ->
                    val padW = (maxW * 0.95f).toInt().coerceAtLeast(100)
                    val padH = (maxH * 0.93f).toInt().coerceAtLeast(100)
                    val ratio = minOf(
                        padW.toFloat() / page.width.coerceAtLeast(1),
                        padH.toFloat() / page.height.coerceAtLeast(1)
                    ) * 1.35f

                    val bmpW = (page.width * ratio).toInt().coerceIn(100, 2600)
                    val bmpH = (page.height * ratio).toInt().coerceIn(100, 2600)
                    val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }.getOrNull()
        }

        val archive = cbzFile
        if (archive != null && index in cbzEntries.indices) {
            return CbzParser.decodePage(archive, cbzEntries[index], maxDimension = 2200)
        }
        return null
    }

    private fun recomputeCropRects() {
        leftBitmap?.let { computeCropRect(it, leftSrcRect) }
        rightBitmap?.let { computeCropRect(it, rightSrcRect) }
    }

    private fun computeCropRect(bmp: Bitmap, outRect: Rect) {
        val bw = bmp.width
        val bh = bmp.height
        when (cropMode) {
            PdfCropMode.NONE -> {
                outRect.set(0, 0, bw, bh)
            }
            PdfCropMode.MEDIUM -> {
                val mx = (bw * 0.068f).toInt()
                val my = (bh * 0.068f).toInt()
                outRect.set(mx, my, (bw - mx).coerceAtLeast(mx + 50), (bh - my).coerceAtLeast(my + 50))
            }
            PdfCropMode.AUTO_TIGHT -> {
                // KOReader-style automatic whitespace margin detection
                val stepX = (bw / 140).coerceAtLeast(4)
                val stepY = (bh / 180).coerceAtLeast(4)
                var minX = bw
                var minY = bh
                var maxX = 0
                var maxY = 0

                for (y in 0 until bh step stepY) {
                    for (x in 0 until bw step stepX) {
                        val c = bmp.getPixel(x, y)
                        val lum = (Color.red(c) * 3 + Color.green(c) * 6 + Color.blue(c)) / 10
                        if (lum < 242 && Color.alpha(c) > 40) {
                            if (x < minX) minX = x
                            if (x > maxX) maxX = x
                            if (y < minY) minY = y
                            if (y > maxY) maxY = y
                        }
                    }
                }

                if (maxX > minX + bw / 5 && maxY > minY + bh / 5) {
                    val padX = (bw * 0.022f).toInt()
                    val padY = (bh * 0.022f).toInt()
                    outRect.set(
                        (minX - padX).coerceAtLeast(0),
                        (minY - padY).coerceAtLeast(0),
                        (maxX + padX).coerceAtMost(bw),
                        (maxY + padY).coerceAtMost(bh)
                    )
                } else {
                    outRect.set(0, 0, bw, bh)
                }
            }
        }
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

        val boost = contrastBoost
        val sr = ((pr - ir) / 255f) * boost
        val sg = ((pg - ig) / 255f) * boost
        val sb = ((pb - ib) / 255f) * boost

        val or = ir + (pr - ir) * (1f - boost)
        val og = ig + (pg - ig) * (1f - boost)
        val ob = ib + (pb - ib) * (1f - boost)

        val cm = ColorMatrix(
            floatArrayOf(
                sr, 0f, 0f, 0f, or,
                0f, sg, 0f, 0f, og,
                0f, 0f, sb, 0f, ob,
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

        val topMargin = h * 0.032f
        val bottomMargin = h * 0.032f
        val availH = (h - topMargin - bottomMargin).coerceAtLeast(100f)

        if (!twoPageMode) {
            leftBitmap?.let { bmp ->
                drawPageFit(canvas, bmp, leftSrcRect, 0f, topMargin, w, availH)
            }
        } else {
            val halfW = w / 2f
            val firstBmp = if (mangaRtl) rightBitmap else leftBitmap
            val firstRect = if (mangaRtl) rightSrcRect else leftSrcRect
            val secondBmp = if (mangaRtl) leftBitmap else rightBitmap
            val secondRect = if (mangaRtl) leftSrcRect else rightSrcRect

            firstBmp?.let { bmp ->
                drawPageFit(canvas, bmp, firstRect, 10f, topMargin, halfW - 18f, availH)
            }
            secondBmp?.let { bmp ->
                drawPageFit(canvas, bmp, secondRect, halfW + 8f, topMargin, halfW - 18f, availH)
            }
        }

        canvas.restore()
    }

    private fun drawPageFit(
        canvas: Canvas,
        bmp: Bitmap,
        srcRect: Rect,
        slotX: Float,
        slotY: Float,
        slotW: Float,
        slotH: Float
    ) {
        val sw = srcRect.width().coerceAtLeast(1)
        val sh = srcRect.height().coerceAtLeast(1)
        val scale = minOf(slotW / sw, slotH / sh)
        val dw = sw * scale
        val dh = sh * scale
        val left = slotX + (slotW - dw) / 2f
        val top = slotY + (slotH - dh) / 2f
        dstRect.set(left, top, left + dw, top + dh)
        canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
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

    fun closeDocument() {
        recycleBitmaps()
        runCatching { pdfRenderer?.close() }
        pdfRenderer = null
        runCatching { pfd?.close() }
        pfd = null
        cbzFile = null
        cbzEntries = emptyList()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        closeDocument()
    }
}
