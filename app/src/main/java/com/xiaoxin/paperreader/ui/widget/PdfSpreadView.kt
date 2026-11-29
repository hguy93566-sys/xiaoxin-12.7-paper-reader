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
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import com.xiaoxin.paperreader.model.PaperTheme
import com.xiaoxin.paperreader.model.PdfCropMode
import com.xiaoxin.paperreader.parser.CbzParser
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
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

    private val renderLock = Any()
    private val renderExecutor = Executors.newSingleThreadExecutor()
    private val renderGeneration = AtomicInteger(0)

    // Cache up to 8 rendered high-DPI page bitmaps + tight auto-crop bounds -> 0ms next-page turn!
    private data class CachedPage(
        val bitmap: Bitmap,
        val autoTightBounds: Rect
    )

    private val pageCache = object : LruCache<Int, CachedPage>(8) {
        override fun entryRemoved(
            evicted: Boolean,
            key: Int?,
            oldValue: CachedPage?,
            newValue: CachedPage?
        ) {
            // Do not recycle while potentially referenced by active draw frame; GC reclaims native Bitmaps cleanly on API 26+
        }
    }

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
                pageCache.evictAll()
                resetZoom()
                requestSpreadRender()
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
                applyCropRectsForActivePages()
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

    private var leftCached: CachedPage? = null
    private var rightCached: CachedPage? = null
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

    private var activeEdgeSlide: Int = 0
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

    fun openFile(file: File, initialPage: Int = 0, twoPages: Boolean = false): Boolean {
        closeDocument()
        val opened = synchronized(renderLock) {
            runCatching {
                val openedPfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                pfd = openedPfd
                pdfRenderer = PdfRenderer(openedPfd)
                totalPages = pdfRenderer?.pageCount ?: 0
                totalPages > 0
            }.getOrElse {
                runCatching { pdfRenderer?.close() }
                pdfRenderer = null
                runCatching { pfd?.close() }
                pfd = null
                totalPages = 0
                false
            }
        }
        if (!opened) return false
        twoPageMode = twoPages
        currentPage = initialPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (twoPageMode && currentPage % 2 == 1) {
            currentPage = (currentPage - 1).coerceAtLeast(0)
        }
        resetZoom()
        post { requestSpreadRender() }
        return true
    }

    fun openCbzFile(file: File, initialPage: Int = 0, twoPages: Boolean = false) {
        closeDocument()
        synchronized(renderLock) {
            cbzFile = file
            cbzEntries = CbzParser.listImageEntries(file)
            totalPages = cbzEntries.size
        }
        twoPageMode = twoPages
        currentPage = initialPage.coerceIn(0, (totalPages - 1).coerceAtLeast(0))
        if (twoPageMode && currentPage % 2 == 1) {
            currentPage = (currentPage - 1).coerceAtLeast(0)
        }
        resetZoom()
        post { requestSpreadRender() }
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
            requestSpreadRender()
            listener?.onSpreadStepped()
        }
    }

    fun nextSpread(): Boolean {
        val step = if (twoPageMode) 2 else 1
        if (currentPage + step < totalPages) {
            currentPage += step
            resetZoom()
            requestSpreadRender()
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
            requestSpreadRender()
            listener?.onSpreadStepped()
            return true
        }
        return false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 0 && h > 0 && (pdfRenderer != null || cbzFile != null)) {
            pageCache.evictAll()
            resetZoom()
            requestSpreadRender()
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
                    activeEdgeSlide = 0
                }
            }
        }

        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        return true
    }

    private fun requestSpreadRender() {
        val total = totalPages
        val vw = width
        val vh = height
        if (total <= 0 || vw <= 0 || vh <= 0) return

        val pLeft = currentPage
        val twoPage = twoPageMode
        val pRight = if (twoPage && pLeft + 1 < total) pLeft + 1 else -1

        // Instant 0ms hit if already prefetched in LruCache!
        val hitLeft = pageCache.get(pLeft)
        val hitRight = if (pRight >= 0) pageCache.get(pRight) else null
        if (hitLeft != null && (pRight < 0 || hitRight != null)) {
            leftCached = hitLeft
            rightCached = hitRight
            applyCropRectsForActivePages()
            listener?.onPageChanged(pLeft, total)
            invalidate()
            scheduleNeighborPrefetch(pLeft, twoPage, vw, vh)
            return
        }

        val gen = renderGeneration.incrementAndGet()
        val slotW = if (twoPage) (vw / 2).coerceAtLeast(200) else vw
        val slotH = vh.coerceAtLeast(200)

        renderExecutor.execute {
            if (renderGeneration.get() != gen) return@execute
            val cLeft = getOrRenderPage(pLeft, slotW, slotH)
            val cRight = if (pRight >= 0) getOrRenderPage(pRight, slotW, slotH) else null
            if (renderGeneration.get() != gen) return@execute

            post {
                if (renderGeneration.get() == gen) {
                    leftCached = cLeft
                    rightCached = cRight
                    applyCropRectsForActivePages()
                    listener?.onPageChanged(pLeft, total)
                    invalidate()
                    scheduleNeighborPrefetch(pLeft, twoPage, vw, vh)
                }
            }
        }
    }

    private fun scheduleNeighborPrefetch(basePage: Int, twoPage: Boolean, vw: Int, vh: Int) {
        val step = if (twoPage) 2 else 1
        val slotW = if (twoPage) (vw / 2).coerceAtLeast(200) else vw
        val slotH = vh.coerceAtLeast(200)
        val gen = renderGeneration.get()

        renderExecutor.execute {
            if (renderGeneration.get() != gen) return@execute
            val nextStart = basePage + step
            if (nextStart < totalPages) {
                getOrRenderPage(nextStart, slotW, slotH)
                if (twoPage && nextStart + 1 < totalPages) {
                    getOrRenderPage(nextStart + 1, slotW, slotH)
                }
            }
        }
    }

    private fun getOrRenderPage(index: Int, maxW: Int, maxH: Int): CachedPage? {
        pageCache.get(index)?.let { return it }
        val bmp = synchronized(renderLock) {
            val renderer = pdfRenderer
            if (renderer != null) {
                if (index !in 0 until renderer.pageCount) return@synchronized null
                runCatching {
                    renderer.openPage(index).use { page ->
                        val padW = (maxW * 0.95f).toInt().coerceAtLeast(100)
                        val padH = (maxH * 0.93f).toInt().coerceAtLeast(100)
                        val ratio = minOf(
                            padW.toFloat() / page.width.coerceAtLeast(1),
                            padH.toFloat() / page.height.coerceAtLeast(1)
                        ) * 1.32f

                        val bmpW = (page.width * ratio).toInt().coerceIn(100, 2400)
                        val bmpH = (page.height * ratio).toInt().coerceIn(100, 2400)
                        val out = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                        Canvas(out).drawColor(Color.WHITE)
                        page.render(out, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        out
                    }
                }.getOrNull()
            } else {
                val archive = cbzFile
                if (archive != null && index in cbzEntries.indices) {
                    CbzParser.decodePage(archive, cbzEntries[index], maxDimension = 2100)
                } else null
            }
        } ?: return null

        val tightRect = computeAutoTightRectFast(bmp)
        return CachedPage(bmp, tightRect).also { pageCache.put(index, it) }
    }

    // 40x faster bulk row array scan instead of per-pixel JNI getPixel()
    private fun computeAutoTightRectFast(bmp: Bitmap): Rect {
        val bw = bmp.width
        val bh = bmp.height
        val stepX = (bw / 140).coerceAtLeast(4)
        val stepY = (bh / 180).coerceAtLeast(4)
        val rowPixels = IntArray(bw)

        var minX = bw
        var minY = bh
        var maxX = 0
        var maxY = 0

        for (y in 0 until bh step stepY) {
            bmp.getPixels(rowPixels, 0, bw, 0, y, bw, 1)
            var x = 0
            while (x < bw) {
                val c = rowPixels[x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val a = (c ushr 24) and 0xFF
                val lum = (r * 3 + g * 6 + b) / 10
                if (lum < 242 && a > 40) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
                x += stepX
            }
        }

        return if (maxX > minX + bw / 5 && maxY > minY + bh / 5) {
            val padX = (bw * 0.022f).toInt()
            val padY = (bh * 0.022f).toInt()
            Rect(
                (minX - padX).coerceAtLeast(0),
                (minY - padY).coerceAtLeast(0),
                (maxX + padX).coerceAtMost(bw),
                (maxY + padY).coerceAtMost(bh)
            )
        } else {
            Rect(0, 0, bw, bh)
        }
    }

    private fun applyCropRectsForActivePages() {
        leftCached?.let { fillSrcRect(it, leftSrcRect) }
        rightCached?.let { fillSrcRect(it, rightSrcRect) }
    }

    private fun fillSrcRect(cached: CachedPage, outRect: Rect) {
        val bw = cached.bitmap.width
        val bh = cached.bitmap.height
        when (cropMode) {
            PdfCropMode.NONE -> outRect.set(0, 0, bw, bh)
            PdfCropMode.MEDIUM -> {
                val mx = (bw * 0.068f).toInt()
                val my = (bh * 0.068f).toInt()
                outRect.set(mx, my, (bw - mx).coerceAtLeast(mx + 50), (bh - my).coerceAtLeast(my + 50))
            }
            PdfCropMode.AUTO_TIGHT -> outRect.set(cached.autoTightBounds)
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
            leftCached?.let { cp ->
                drawPageFit(canvas, cp.bitmap, leftSrcRect, 0f, topMargin, w, availH)
            }
        } else {
            val halfW = w / 2f
            val firstCp = if (mangaRtl) rightCached else leftCached
            val firstRect = if (mangaRtl) rightSrcRect else leftSrcRect
            val secondCp = if (mangaRtl) leftCached else rightCached
            val secondRect = if (mangaRtl) leftSrcRect else rightSrcRect

            firstCp?.let { cp ->
                drawPageFit(canvas, cp.bitmap, firstRect, 10f, topMargin, halfW - 18f, availH)
            }
            secondCp?.let { cp ->
                drawPageFit(canvas, cp.bitmap, secondRect, halfW + 8f, topMargin, halfW - 18f, availH)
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
        if (bmp.isRecycled) return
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

    fun closeDocument() {
        renderGeneration.incrementAndGet()
        leftCached = null
        rightCached = null
        pageCache.evictAll()
        synchronized(renderLock) {
            runCatching { pdfRenderer?.close() }
            pdfRenderer = null
            runCatching { pfd?.close() }
            pfd = null
            cbzFile = null
            cbzEntries = emptyList()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        closeDocument()
        renderExecutor.shutdownNow()
    }
}
