package com.xiaoxin.paperreader.ui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Bundle
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import com.xiaoxin.paperreader.databinding.ActivityReaderBinding
import com.xiaoxin.paperreader.model.BookFormat
import com.xiaoxin.paperreader.model.BookItem
import com.xiaoxin.paperreader.model.EinkRefreshMode
import com.xiaoxin.paperreader.model.PaperTheme
import com.xiaoxin.paperreader.model.ReaderFont
import com.xiaoxin.paperreader.model.ReaderSettings
import com.xiaoxin.paperreader.model.SpreadMode
import com.xiaoxin.paperreader.model.TocEntry
import com.xiaoxin.paperreader.parser.EpubParser
import com.xiaoxin.paperreader.parser.ParsedEpub
import com.xiaoxin.paperreader.parser.ParsedTxt
import com.xiaoxin.paperreader.parser.TxtParser
import com.xiaoxin.paperreader.storage.LibraryRepository
import com.xiaoxin.paperreader.ui.widget.PdfSpreadView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class ReaderActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BOOK_ID = "extra_book_id"
    }

    private lateinit var binding: ActivityReaderBinding
    private lateinit var repository: LibraryRepository
    private lateinit var settings: ReaderSettings

    private var book: BookItem? = null
    private var parsedEpub: ParsedEpub? = null
    private var parsedTxt: ParsedTxt? = null
    private var tocList: List<TocEntry> = emptyList()
    private var epubAssetLoader: WebViewAssetLoader? = null

    private var currentChapterIndex: Int = 0
    private var currentPageInChapter: Int = 0
    private var totalPagesInChapter: Int = 1
    private var pendingJumpToLastPage: Boolean = false
    private var pendingTargetPage: Int = -1
    private var pendingAnchor: String = ""

    private var pageTurnCounter: Int = 0
    private var batteryPercent: Int = 100
    private val clockFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

    private val statusTickReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
                val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
                batteryPercent = ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
            }
            updateClockAndBatteryLabel()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReaderBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repository = LibraryRepository(this)
        settings = repository.getSettings()

        val bookId = intent.getStringExtra(EXTRA_BOOK_ID)
        book = bookId?.let { repository.getBookById(it) }
        if (book == null) {
            Toast.makeText(this, "Không tìm thấy sách", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        enterImmersiveReaderMode()
        setupWebView()
        setupPdfView()
        setupHudControls()
        applySettingsToChrome()
        loadBookContent()
    }

    override fun onResume() {
        super.onResume()
        enterImmersiveReaderMode()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        registerReceiver(statusTickReceiver, filter)
        updateClockAndBatteryLabel()
    }

    override fun onPause() {
        super.onPause()
        runCatching { unregisterReceiver(statusTickReceiver) }
        persistProgressNow()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val twoPage = isEffectiveTwoPageMode()
        binding.paperOverlay.showTwoPageSpine = twoPage
        if (book?.format == BookFormat.PDF) {
            binding.pdfSpreadView.twoPageMode = twoPage
        } else {
            binding.webViewReader.postDelayed({ repaginateCurrentWebChapter() }, 120L)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (settings.volumeKeyTurn) {
            when (keyCode) {
                KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    turnNextPage()
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_PAGE_UP -> {
                    turnPrevPage()
                    return true
                }
            }
        }
        if (keyCode == KeyEvent.KEYCODE_BACK && binding.hudContainer.visibility == View.VISIBLE) {
            hideHud()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        persistProgressNow()
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun enterImmersiveReaderMode() {
        WindowCompat.setDecorFitsSystemWindows(window, true)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.navigationBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun isEffectiveTwoPageMode(): Boolean {
        return when (settings.spreadMode) {
            SpreadMode.TWO_PAGE -> true
            SpreadMode.ONE_PAGE -> false
            SpreadMode.AUTO_12_7 -> resources.configuration.screenWidthDp >= 780
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWebView() {
        val wv = binding.webViewReader
        wv.setBackgroundColor(settings.theme.paperColor)
        wv.isVerticalScrollBarEnabled = false
        wv.isHorizontalScrollBarEnabled = false

        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            builtInZoomControls = false
            displayZoomControls = false
            loadWithOverviewMode = false
            useWideViewPort = false
            cacheMode = WebSettings.LOAD_NO_CACHE
            defaultTextEncodingName = "UTF-8"
        }

        wv.addJavascriptInterface(PaginationBridge(), "PaperBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                return epubAssetLoader?.shouldInterceptRequest(url)
                    ?: super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                if (url.startsWith("https://book.paperreader.local/")) {
                    val rel = url.removePrefix("https://book.paperreader.local/")
                    val pathOnly = rel.substringBefore('#')
                    val anchor = rel.substringAfter('#', "")
                    val targetIdx = parsedEpub?.chapters?.indexOfFirst {
                        it.relativePathFromRoot.equals(pathOnly, ignoreCase = true)
                    } ?: -1
                    if (targetIdx >= 0) {
                        openWebChapter(targetIdx, targetPage = 0, anchor = anchor)
                        return true
                    }
                }
                return true
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                repaginateCurrentWebChapter()
            }
        }

        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = true

                override fun onFling(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    velocityX: Float,
                    velocityY: Float
                ): Boolean {
                    if (e1 != null) {
                        val dx = e2.x - e1.x
                        val dy = e2.y - e1.y
                        if (abs(dx) > 85 && abs(dx) > abs(dy) * 1.25f) {
                            if (dx < 0) turnNextPage() else turnPrevPage()
                            return true
                        }
                    }
                    return false
                }

                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    val w = wv.width.toFloat().coerceAtLeast(1f)
                    val ratioX = e.x / w
                    when {
                        ratioX < 0.24f -> turnPrevPage()
                        ratioX > 0.76f -> turnNextPage()
                        else -> toggleHud()
                    }
                    return true
                }
            }
        )

        wv.setOnTouchListener { _, event ->
            detector.onTouchEvent(event)
            true
        }
    }

    private fun setupPdfView() {
        binding.pdfSpreadView.listener = object : PdfSpreadView.Listener {
            override fun onPageChanged(currentPage: Int, totalPages: Int) {
                currentChapterIndex = 0
                currentPageInChapter = currentPage
                totalPagesInChapter = totalPages.coerceAtLeast(1)
                updateRunningLabelsAndScrubber()
                persistProgressNow()
            }

            override fun onCenterTapped() {
                toggleHud()
            }

            override fun onSpreadStepped() {
                maybeTriggerEinkRefresh()
            }
        }
    }

    private fun loadBookContent() {
        val currentBook = book ?: return
        val file = File(currentBook.localFilePath)
        if (!file.exists()) {
            Toast.makeText(this, "File sách không còn tồn tại", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        binding.tvRunningBookTitle.text = currentBook.title
        binding.tvHudTitle.text = currentBook.title
        currentChapterIndex = currentBook.currentChapter
        pendingTargetPage = currentBook.currentPage

        when (currentBook.format) {
            BookFormat.PDF -> {
                binding.webViewReader.visibility = View.GONE
                binding.pdfSpreadView.visibility = View.VISIBLE
                binding.tabTypography.visibility = View.GONE
                binding.panelTypography.visibility = View.GONE
                binding.panelPaperInk.visibility = View.VISIBLE

                binding.pdfSpreadView.paperTheme = settings.theme
                binding.pdfSpreadView.openFile(
                    file = file,
                    initialPage = currentBook.currentPage,
                    twoPages = isEffectiveTwoPageMode()
                )
                tocList = (0 until binding.pdfSpreadView.totalPages step 10).map { p ->
                    TocEntry("Trang ${p + 1}", 0, anchor = p.toString())
                }
                binding.tvRunningChapter.text = "Tài liệu PDF"
            }

            BookFormat.EPUB -> {
                binding.pdfSpreadView.visibility = View.GONE
                binding.webViewReader.visibility = View.VISIBLE
                lifecycleScope.launch {
                    val epub = withContext(Dispatchers.IO) {
                        EpubParser.parse(this@ReaderActivity, currentBook.id, file)
                    }
                    parsedEpub = epub
                    tocList = epub.toc
                    epubAssetLoader = WebViewAssetLoader.Builder()
                        .setDomain("book.paperreader.local")
                        .addPathHandler(
                            "/",
                            WebViewAssetLoader.InternalStoragePathHandler(
                                this@ReaderActivity,
                                epub.rootDir
                            )
                        )
                        .build()

                    val startChap = currentChapterIndex.coerceIn(0, (epub.chapters.size - 1).coerceAtLeast(0))
                    openWebChapter(startChap, targetPage = pendingTargetPage.coerceAtLeast(0))
                }
            }

            BookFormat.TXT -> {
                binding.pdfSpreadView.visibility = View.GONE
                binding.webViewReader.visibility = View.VISIBLE
                lifecycleScope.launch {
                    val txt = withContext(Dispatchers.IO) {
                        TxtParser.parse(file)
                    }
                    parsedTxt = txt
                    tocList = txt.toc
                    val startChap = currentChapterIndex.coerceIn(0, (txt.chapters.size - 1).coerceAtLeast(0))
                    openWebChapter(startChap, targetPage = pendingTargetPage.coerceAtLeast(0))
                }
            }
        }
    }

    private fun openWebChapter(
        chapterIndex: Int,
        targetPage: Int = 0,
        jumpLast: Boolean = false,
        anchor: String = ""
    ) {
        val currentBook = book ?: return
        pendingJumpToLastPage = jumpLast
        pendingTargetPage = targetPage
        pendingAnchor = anchor

        if (currentBook.format == BookFormat.EPUB) {
            val epub = parsedEpub ?: return
            if (epub.chapters.isEmpty()) return
            currentChapterIndex = chapterIndex.coerceIn(0, epub.chapters.lastIndex)
            val chap = epub.chapters[currentChapterIndex]
            binding.tvRunningChapter.text = chap.title
            binding.webViewReader.loadUrl("https://book.paperreader.local/${chap.relativePathFromRoot}")
        } else if (currentBook.format == BookFormat.TXT) {
            val txt = parsedTxt ?: return
            if (txt.chapters.isEmpty()) return
            currentChapterIndex = chapterIndex.coerceIn(0, txt.chapters.lastIndex)
            val chap = txt.chapters[currentChapterIndex]
            binding.tvRunningChapter.text = chap.title
            val htmlDoc = """
                <!DOCTYPE html>
                <html lang="vi">
                <head>
                    <meta charset="UTF-8"/>
                    <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=1.0, user-scalable=no"/>
                </head>
                <body>
                    ${chap.htmlBody}
                </body>
                </html>
            """.trimIndent()
            binding.webViewReader.loadDataWithBaseURL(
                "https://txt.paperreader.local/",
                htmlDoc,
                "text/html",
                "UTF-8",
                null
            )
        }
    }

    private fun repaginateCurrentWebChapter() {
        if (book?.format == BookFormat.PDF) return
        val theme = settings.theme
        val twoPage = isEffectiveTwoPageMode()
        binding.paperOverlay.showTwoPageSpine = twoPage

        val padX = when (settings.marginLevel) {
            1 -> 26
            3 -> 64
            else -> 44
        }
        val padY = when (settings.marginLevel) {
            1 -> 12
            3 -> 32
            else -> 20
        }
        val gutter = if (twoPage) (padX * 1.55f).roundToInt().coerceAtLeast(52) else 40
        val alignCss = if (settings.justifyText) "justify" else "left"
        val safeFontFamily = JSONObject.quote(settings.font.cssFamily)
        val targetPage = when {
            pendingJumpToLastPage -> -999
            pendingTargetPage >= 0 -> pendingTargetPage
            else -> currentPageInChapter
        }
        val safeAnchor = JSONObject.quote(pendingAnchor)
        pendingJumpToLastPage = false
        pendingTargetPage = -1
        pendingAnchor = ""

        val js = """
            (function() {
                var vw = window.innerWidth || document.documentElement.clientWidth || 1000;
                var vh = window.innerHeight || document.documentElement.clientHeight || 700;
                var cols = ${if (twoPage) 2 else 1};
                var padX = $padX;
                var padY = $padY;
                var gutter = $gutter;
                var fontStack = $safeFontFamily;

                var rawClipW = Math.max(220, vw - padX * 2);
                var colW = cols === 2 ? Math.floor((rawClipW - gutter) / 2) : rawClipW;
                var clipW = cols === 2 ? (colW * 2 + gutter) : colW;
                var extraX = Math.floor((vw - clipW) / 2);
                var clipH = Math.max(180, vh - padY * 2);
                var stride = cols * (colW + gutter);

                var clip = document.getElementById('pr-eink-clip');
                var scroller = document.getElementById('pr-eink-columns');
                if (!clip || !scroller) {
                    clip = document.createElement('div');
                    clip.id = 'pr-eink-clip';
                    scroller = document.createElement('div');
                    scroller.id = 'pr-eink-columns';
                    while (document.body.firstChild) {
                        scroller.appendChild(document.body.firstChild);
                    }
                    clip.appendChild(scroller);
                    document.body.appendChild(clip);
                }

                var styleEl = document.getElementById('pr-eink-style');
                if (!styleEl) {
                    styleEl = document.createElement('style');
                    styleEl.id = 'pr-eink-style';
                    document.head.appendChild(styleEl);
                }

                styleEl.textContent =
                    'html, body { margin: 0 !important; padding: 0 !important; width: ' + vw + 'px !important; height: ' + vh + 'px !important; overflow: hidden !important; background: ${theme.paperHex} !important; color: ${theme.inkHex} !important; -webkit-text-size-adjust: none !important; }' +
                    '#pr-eink-clip { position: fixed !important; left: ' + extraX + 'px !important; top: ' + padY + 'px !important; width: ' + clipW + 'px !important; height: ' + clipH + 'px !important; overflow: hidden !important; background: ${theme.paperHex} !important; }' +
                    '#pr-eink-columns { height: ' + clipH + 'px !important; column-width: ' + colW + 'px !important; column-gap: ' + gutter + 'px !important; column-fill: auto !important; font-family: ' + fontStack + ' !important; font-size: ${settings.fontSizeSp}px !important; line-height: ${settings.lineHeight} !important; text-align: $alignCss !important; color: ${theme.inkHex} !important; transition: none !important; will-change: transform; }' +
                    '#pr-eink-columns * { background-color: transparent !important; color: inherit !important; max-width: 100% !important; }' +
                    '#pr-eink-columns p { margin: 0 0 0.68em 0 !important; text-indent: 1.4em; orphans: 2; widows: 2; }' +
                    '#pr-eink-columns h1, #pr-eink-columns h2, #pr-eink-columns h3 { text-indent: 0 !important; text-align: left !important; line-height: 1.32 !important; margin: 0.4em 0 0.7em 0 !important; break-after: avoid; }' +
                    '#pr-eink-columns a { color: ${theme.inkHex} !important; text-decoration: underline !important; }' +
                    '#pr-eink-columns img, #pr-eink-columns svg, #pr-eink-columns figure { display: block; margin: 0.5em auto !important; max-width: 100% !important; max-height: ' + (clipH - 28) + 'px !important; width: auto !important; height: auto !important; object-fit: contain !important; break-inside: avoid !important; }';

                window.__prState = { stride: stride, colW: colW, gutter: gutter, cols: cols, page: 0, total: 1 };

                window.__prRecalcAndGo = function(reqPage, anchorId) {
                    var sw = scroller.scrollWidth || clipW;
                    var totalCols = Math.max(1, Math.round((sw + gutter) / (colW + gutter)));
                    var totalSpreads = cols === 2 ? Math.max(1, Math.ceil(totalCols / 2)) : totalCols;
                    window.__prState.total = totalSpreads;

                    var p = reqPage;
                    if (anchorId && anchorId.length > 0) {
                        var el = document.getElementById(anchorId);
                        if (el) {
                            var rect = el.getBoundingClientRect();
                            var scRect = scroller.getBoundingClientRect();
                            var offsetLeft = Math.max(0, rect.left - scRect.left);
                            p = Math.floor(offsetLeft / stride);
                        }
                    }
                    if (p === -999) p = totalSpreads - 1;
                    p = Math.max(0, Math.min(totalSpreads - 1, p));
                    window.__prState.page = p;
                    scroller.style.transform = 'translate3d(-' + (p * stride) + 'px, 0, 0)';
                    if (window.PaperBridge) {
                        window.PaperBridge.onPaginationUpdated(p, totalSpreads);
                    }
                };

                window.__prGoToPage = function(p) {
                    var total = window.__prState ? window.__prState.total : 1;
                    var clamped = Math.max(0, Math.min(total - 1, p));
                    window.__prState.page = clamped;
                    scroller.style.transform = 'translate3d(-' + (clamped * window.__prState.stride) + 'px, 0, 0)';
                    if (window.PaperBridge) {
                        window.PaperBridge.onPaginationUpdated(clamped, total);
                    }
                };

                requestAnimationFrame(function() {
                    window.__prRecalcAndGo($targetPage, $safeAnchor);
                });
            })();
        """.trimIndent()

        binding.webViewReader.evaluateJavascript(js, null)
    }

    inner class PaginationBridge {
        @JavascriptInterface
        fun onPaginationUpdated(page: Int, totalPages: Int) {
            runOnUiThread {
                currentPageInChapter = page.coerceAtLeast(0)
                totalPagesInChapter = totalPages.coerceAtLeast(1)
                updateRunningLabelsAndScrubber()
                persistProgressNow()
            }
        }
    }

    private fun turnNextPage() {
        hideHud()
        val currentBook = book ?: return
        if (currentBook.format == BookFormat.PDF) {
            binding.pdfSpreadView.nextSpread()
            return
        }

        if (currentPageInChapter + 1 < totalPagesInChapter) {
            val next = currentPageInChapter + 1
            binding.webViewReader.evaluateJavascript("window.__prGoToPage && window.__prGoToPage($next);", null)
            maybeTriggerEinkRefresh()
        } else {
            val maxChap = totalChapterCount() - 1
            if (currentChapterIndex < maxChap) {
                openWebChapter(currentChapterIndex + 1, targetPage = 0)
                maybeTriggerEinkRefresh()
            } else {
                Toast.makeText(this, "Đã tới trang cuối sách", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun turnPrevPage() {
        hideHud()
        val currentBook = book ?: return
        if (currentBook.format == BookFormat.PDF) {
            binding.pdfSpreadView.prevSpread()
            return
        }

        if (currentPageInChapter > 0) {
            val prev = currentPageInChapter - 1
            binding.webViewReader.evaluateJavascript("window.__prGoToPage && window.__prGoToPage($prev);", null)
            maybeTriggerEinkRefresh()
        } else if (currentChapterIndex > 0) {
            openWebChapter(currentChapterIndex - 1, jumpLast = true)
            maybeTriggerEinkRefresh()
        } else {
            Toast.makeText(this, "Đang ở trang đầu tiên", Toast.LENGTH_SHORT).show()
        }
    }

    private fun maybeTriggerEinkRefresh() {
        pageTurnCounter++
        val freq = settings.einkRefresh.pagesPerFlash
        if (freq > 0 && pageTurnCounter % freq == 0) {
            binding.paperOverlay.triggerEinkFlash(settings.theme.isDark)
        }
    }

    private fun totalChapterCount(): Int {
        return when (book?.format) {
            BookFormat.EPUB -> parsedEpub?.chapters?.size ?: 1
            BookFormat.TXT -> parsedTxt?.chapters?.size ?: 1
            else -> 1
        }.coerceAtLeast(1)
    }

    private fun computeOverallPercent(): Int {
        val currentBook = book ?: return 0
        if (currentBook.format == BookFormat.PDF) {
            val total = totalPagesInChapter.coerceAtLeast(1)
            val step = if (isEffectiveTwoPageMode()) 2 else 1
            return (((currentPageInChapter + step).coerceAtMost(total) * 100f) / total)
                .roundToInt().coerceIn(0, 100)
        }
        val chCount = totalChapterCount()
        val chapFraction = (currentPageInChapter + 1).toFloat() / totalPagesInChapter.coerceAtLeast(1)
        return (((currentChapterIndex + chapFraction) / chCount) * 100f)
            .roundToInt().coerceIn(1, 100)
    }

    private fun updateRunningLabelsAndScrubber() {
        val pct = computeOverallPercent()
        val twoPage = isEffectiveTwoPageMode()

        if (book?.format == BookFormat.PDF) {
            val rightText = if (twoPage && currentPageInChapter + 1 < totalPagesInChapter) {
                "${currentPageInChapter + 1}–${currentPageInChapter + 2}"
            } else {
                "${currentPageInChapter + 1}"
            }
            binding.tvRunningPageInfo.text = "Trang $rightText / $totalPagesInChapter • $pct%"
        } else {
            val chTotal = totalChapterCount()
            binding.tvRunningPageInfo.text =
                "Trang ${currentPageInChapter + 1} / $totalPagesInChapter  •  Chương ${currentChapterIndex + 1}/$chTotal  •  $pct%"
        }

        binding.seekPage.max = (totalPagesInChapter - 1).coerceAtLeast(0)
        binding.seekPage.progress = currentPageInChapter.coerceIn(0, binding.seekPage.max)

        val currentBook = book
        if (currentBook != null) {
            val marked = repository.isPageBookmarked(
                currentBook.id,
                currentChapterIndex,
                currentPageInChapter
            )
            binding.btnBookmark.text = if (marked) "★ Đã đánh dấu" else "☆ Đánh dấu"
        }
        updateClockAndBatteryLabel()
    }

    private fun updateClockAndBatteryLabel() {
        val nowStr = clockFormat.format(Date())
        binding.tvRunningClockBattery.text = "$nowStr  •  Pin $batteryPercent%"
    }

    private fun persistProgressNow() {
        val currentBook = book ?: return
        repository.updateReadingProgress(
            bookId = currentBook.id,
            chapterIndex = currentChapterIndex,
            pageIndex = currentPageInChapter,
            totalPages = totalPagesInChapter,
            progressPercent = computeOverallPercent()
        )
    }

    private fun toggleHud() {
        if (binding.hudContainer.visibility == View.VISIBLE) hideHud() else showHud()
    }

    private fun showHud() {
        updateRunningLabelsAndScrubber()
        binding.hudContainer.visibility = View.VISIBLE
    }

    private fun hideHud() {
        binding.hudContainer.visibility = View.GONE
        enterImmersiveReaderMode()
    }

    private fun setupHudControls() {
        binding.btnBack.setOnClickListener { finish() }
        binding.hudDismissArea.setOnClickListener { hideHud() }

        binding.btnSpreadToggle.setOnClickListener {
            val modes = SpreadMode.entries
            val next = modes[(modes.indexOf(settings.spreadMode) + 1) % modes.size]
            settings = settings.copy(spreadModeName = next.name)
            repository.saveSettings(settings)
            applySettingsToChrome()
            if (book?.format == BookFormat.PDF) {
                binding.pdfSpreadView.twoPageMode = isEffectiveTwoPageMode()
            } else {
                repaginateCurrentWebChapter()
            }
            Toast.makeText(this, next.displayName, Toast.LENGTH_SHORT).show()
        }

        binding.btnBookmark.setOnClickListener {
            val currentBook = book ?: return@setOnClickListener
            val chapName = binding.tvRunningChapter.text?.toString().orEmpty()
            val label = "$chapName — Trang ${currentPageInChapter + 1}"
            val added = repository.toggleBookmark(
                bookId = currentBook.id,
                label = label,
                chapterIndex = currentChapterIndex,
                pageIndex = currentPageInChapter,
                snippet = "${computeOverallPercent()}% sách"
            )
            updateRunningLabelsAndScrubber()
            Toast.makeText(
                this,
                if (added) "Đã lưu dấu trang giấy" else "Đã gỡ dấu trang",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnToc.setOnClickListener {
            showTocAndBookmarksDialog()
        }

        binding.btnPrevChapter.setOnClickListener {
            if (book?.format == BookFormat.PDF) {
                binding.pdfSpreadView.jumpToPage((currentPageInChapter - 10).coerceAtLeast(0))
            } else if (currentChapterIndex > 0) {
                openWebChapter(currentChapterIndex - 1, targetPage = 0)
            }
        }

        binding.btnNextChapter.setOnClickListener {
            if (book?.format == BookFormat.PDF) {
                binding.pdfSpreadView.jumpToPage((currentPageInChapter + 10).coerceAtMost(totalPagesInChapter - 1))
            } else if (currentChapterIndex + 1 < totalChapterCount()) {
                openWebChapter(currentChapterIndex + 1, targetPage = 0)
            }
        }

        binding.seekPage.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    if (book?.format == BookFormat.PDF) {
                        binding.pdfSpreadView.jumpToPage(progress)
                    } else {
                        binding.webViewReader.evaluateJavascript(
                            "window.__prGoToPage && window.__prGoToPage($progress);",
                            null
                        )
                    }
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // Tabs: Paper & Ink vs Typography
        binding.tabPaperInk.setOnClickListener {
            binding.panelPaperInk.visibility = View.VISIBLE
            binding.panelTypography.visibility = View.GONE
            applySettingsToChrome()
        }
        binding.tabTypography.setOnClickListener {
            binding.panelPaperInk.visibility = View.GONE
            binding.panelTypography.visibility = View.VISIBLE
            applySettingsToChrome()
        }

        // 6 Paper Theme Swatches
        val themeMap = listOf(
            binding.btnThemeCarta to PaperTheme.CARTA_1200,
            binding.btnThemeSepia to PaperTheme.SEPIA_COMFORT,
            binding.btnThemeBoox to PaperTheme.BOOX_NEWSPRINT,
            binding.btnThemeGiayDo to PaperTheme.GIAY_DO,
            binding.btnThemeSage to PaperTheme.SAGE_GREEN,
            binding.btnThemeDark to PaperTheme.EINK_DARK
        )
        for ((view, pTheme) in themeMap) {
            view.setOnClickListener {
                settings = settings.copy(themeName = pTheme.name)
                repository.saveSettings(settings)
                binding.paperOverlay.triggerEinkFlash(pTheme.isDark)
                applySettingsToChrome()
                if (book?.format == BookFormat.PDF) {
                    binding.pdfSpreadView.paperTheme = pTheme
                } else {
                    repaginateCurrentWebChapter()
                }
            }
        }

        // Paper Grain Slider
        binding.seekGrain.progress = settings.grainIntensity
        binding.seekGrain.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    settings = settings.copy(grainIntensity = progress)
                    repository.saveSettings(settings)
                    binding.paperOverlay.grainIntensity = progress
                    binding.tvGrainLabel.text = "Vân nhám hạt giấy: $progress%"
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // Warm ComfortLight Slider
        binding.seekWarmLight.progress = settings.warmLightIntensity
        binding.seekWarmLight.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    settings = settings.copy(warmLightIntensity = progress)
                    repository.saveSettings(settings)
                    binding.paperOverlay.warmLightIntensity = progress
                    binding.tvWarmLabel.text = "Đèn vàng ấm (ComfortLight): $progress%"
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // Screen Brightness Slider
        binding.seekBrightness.progress = if (settings.screenBrightness < 0) 55 else settings.screenBrightness
        binding.seekBrightness.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val clamped = progress.coerceIn(5, 100)
                    settings = settings.copy(screenBrightness = clamped)
                    repository.saveSettings(settings)
                    applyWindowBrightness(clamped)
                    binding.tvBrightnessLabel.text = "Độ sáng đèn nền: $clamped%"
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        // E-Ink Refresh Flash Frequency
        binding.btnRefreshMode.setOnClickListener {
            val modes = EinkRefreshMode.entries
            val next = modes[(modes.indexOf(settings.einkRefresh) + 1) % modes.size]
            settings = settings.copy(einkRefreshName = next.name)
            repository.saveSettings(settings)
            if (next != EinkRefreshMode.OFF) {
                binding.paperOverlay.triggerEinkFlash(settings.theme.isDark)
            }
            applySettingsToChrome()
        }

        // Typography Controls
        val fontMap = listOf(
            binding.btnFontSerif to ReaderFont.SERIF_BOOK,
            binding.btnFontClassic to ReaderFont.CLASSIC_LITERARY,
            binding.btnFontSans to ReaderFont.SANS_MODERN,
            binding.btnFontMono to ReaderFont.TYPEWRITER
        )
        for ((btn, rFont) in fontMap) {
            btn.setOnClickListener {
                settings = settings.copy(fontName = rFont.name)
                repository.saveSettings(settings)
                applySettingsToChrome()
                repaginateCurrentWebChapter()
            }
        }

        binding.btnFontMinus.setOnClickListener {
            val newSize = (settings.fontSizeSp - 2).coerceIn(14, 38)
            settings = settings.copy(fontSizeSp = newSize)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter()
        }
        binding.btnFontPlus.setOnClickListener {
            val newSize = (settings.fontSizeSp + 2).coerceIn(14, 38)
            settings = settings.copy(fontSizeSp = newSize)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter()
        }

        binding.btnLineMinus.setOnClickListener {
            val nl = ((settings.lineHeight - 0.12f) * 100).roundToInt() / 100f
            settings = settings.copy(lineHeight = nl.coerceIn(1.30f, 2.25f))
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter()
        }
        binding.btnLinePlus.setOnClickListener {
            val nl = ((settings.lineHeight + 0.12f) * 100).roundToInt() / 100f
            settings = settings.copy(lineHeight = nl.coerceIn(1.30f, 2.25f))
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter()
        }

        binding.btnMarginCycle.setOnClickListener {
            val nextMargin = (settings.marginLevel % 3) + 1
            settings = settings.copy(marginLevel = nextMargin)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter()
        }

        binding.cbJustify.isChecked = settings.justifyText
        binding.cbJustify.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(justifyText = isChecked)
            repository.saveSettings(settings)
            repaginateCurrentWebChapter()
        }

        binding.cbVolumeTurn.isChecked = settings.volumeKeyTurn
        binding.cbVolumeTurn.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(volumeKeyTurn = isChecked)
            repository.saveSettings(settings)
        }
    }

    private fun applyWindowBrightness(brightnessPercent: Int) {
        val lp = window.attributes
        lp.screenBrightness = if (brightnessPercent < 0) {
            -1f
        } else {
            (brightnessPercent / 100f).coerceIn(0.05f, 1.0f)
        }
        window.attributes = lp
    }

    private fun applySettingsToChrome() {
        val theme = settings.theme
        binding.readerRoot.setBackgroundColor(theme.paperColor)
        binding.webViewReader.setBackgroundColor(theme.paperColor)
        binding.topHudBar.setBackgroundColor(theme.surfaceColor)
        binding.bottomHudPanel.setBackgroundColor(theme.surfaceColor)

        binding.tvRunningBookTitle.setTextColor(theme.mutedColor)
        binding.tvRunningChapter.setTextColor(theme.mutedColor)
        binding.tvRunningPageInfo.setTextColor(theme.mutedColor)
        binding.tvRunningClockBattery.setTextColor(theme.mutedColor)
        binding.tvHudTitle.setTextColor(theme.inkColor)

        binding.paperOverlay.isDarkPaper = theme.isDark
        binding.paperOverlay.grainIntensity = settings.grainIntensity
        binding.paperOverlay.warmLightIntensity = settings.warmLightIntensity
        binding.paperOverlay.showTwoPageSpine = isEffectiveTwoPageMode()
        applyWindowBrightness(settings.screenBrightness)

        binding.btnSpreadToggle.text = settings.spreadMode.displayName
        binding.tvGrainLabel.text = "Vân nhám hạt giấy: ${settings.grainIntensity}%"
        binding.tvGrainLabel.setTextColor(theme.inkColor)
        binding.tvWarmLabel.text = "Đèn vàng ấm (ComfortLight): ${settings.warmLightIntensity}%"
        binding.tvWarmLabel.setTextColor(theme.inkColor)
        binding.tvBrightnessLabel.text = if (settings.screenBrightness < 0) {
            "Độ sáng đèn nền: Theo máy"
        } else {
            "Độ sáng đèn nền: ${settings.screenBrightness}%"
        }
        binding.tvBrightnessLabel.setTextColor(theme.inkColor)

        binding.btnRefreshMode.text = settings.einkRefresh.displayName
        binding.tvFontSizeVal.text = "Cỡ ${settings.fontSizeSp}"
        binding.tvFontSizeVal.setTextColor(theme.inkColor)
        binding.tvLineHeightVal.text = String.format(Locale.US, "Dòng %.1f", settings.lineHeight)
        binding.tvLineHeightVal.setTextColor(theme.inkColor)

        val marginName = when (settings.marginLevel) {
            1 -> "Hẹp"
            3 -> "Rộng"
            else -> "Vừa"
        }
        binding.btnMarginCycle.text = "Lề trang: $marginName"
        binding.cbJustify.setTextColor(theme.inkColor)
        binding.cbVolumeTurn.setTextColor(theme.inkColor)

        val outlineButtons = listOf(
            binding.btnBack,
            binding.btnSpreadToggle,
            binding.btnBookmark,
            binding.btnPrevChapter,
            binding.btnNextChapter,
            binding.btnRefreshMode,
            binding.btnFontMinus,
            binding.btnFontPlus,
            binding.btnLineMinus,
            binding.btnLinePlus,
            binding.btnMarginCycle
        )
        outlineButtons.forEach { styleOutline(it, theme) }
        styleSolid(binding.btnToc, theme)

        val paperVisible = binding.panelPaperInk.visibility == View.VISIBLE
        if (paperVisible) {
            styleSolid(binding.tabPaperInk, theme)
            styleOutline(binding.tabTypography, theme)
        } else {
            styleOutline(binding.tabPaperInk, theme)
            styleSolid(binding.tabTypography, theme)
        }

        // Highlight active font
        val fontPairs = listOf(
            binding.btnFontSerif to ReaderFont.SERIF_BOOK,
            binding.btnFontClassic to ReaderFont.CLASSIC_LITERARY,
            binding.btnFontSans to ReaderFont.SANS_MODERN,
            binding.btnFontMono to ReaderFont.TYPEWRITER
        )
        for ((tv, rf) in fontPairs) {
            if (settings.font == rf) styleSolid(tv, theme) else styleOutline(tv, theme)
        }

        // Highlight active paper swatch border
        val swatchPairs = listOf(
            binding.btnThemeCarta to PaperTheme.CARTA_1200,
            binding.btnThemeSepia to PaperTheme.SEPIA_COMFORT,
            binding.btnThemeBoox to PaperTheme.BOOX_NEWSPRINT,
            binding.btnThemeGiayDo to PaperTheme.GIAY_DO,
            binding.btnThemeSage to PaperTheme.SAGE_GREEN,
            binding.btnThemeDark to PaperTheme.EINK_DARK
        )
        for ((tv, pt) in swatchPairs) {
            val active = settings.theme == pt
            tv.background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 6f
                setColor(pt.paperColor)
                setStroke(if (active) 5 else 2, if (active) pt.inkColor else pt.borderColor)
            }
        }
    }

    private fun styleOutline(tv: TextView, theme: PaperTheme) {
        tv.setTextColor(theme.inkColor)
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(Color.TRANSPARENT)
            setStroke(2, theme.inkColor)
        }
    }

    private fun styleSolid(tv: TextView, theme: PaperTheme) {
        tv.setTextColor(theme.paperColor)
        tv.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 6f
            setColor(theme.inkColor)
        }
    }

    private fun showTocAndBookmarksDialog() {
        val currentBook = book ?: return
        val bookmarks = repository.getBookmarks(currentBook.id)

        val topChoices = arrayOf(
            "📖 Mục lục chương (${tocList.size})",
            "★ Trang đã đánh dấu (${bookmarks.size})"
        )

        AlertDialog.Builder(this)
            .setTitle(currentBook.title)
            .setItems(topChoices) { _, which ->
                if (which == 0) {
                    showChapterListDialog()
                } else {
                    showBookmarkListDialog()
                }
            }
            .show()
    }

    private fun showChapterListDialog() {
        if (tocList.isEmpty()) {
            Toast.makeText(this, "Sách chưa có mục lục", Toast.LENGTH_SHORT).show()
            return
        }
        val titles = tocList.mapIndexed { idx, entry ->
            val prefix = if (entry.chapterIndex == currentChapterIndex && book?.format != BookFormat.PDF) "▸ " else "   "
            "$prefix${entry.title}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Mục lục")
            .setItems(titles) { _, idx ->
                val selected = tocList[idx]
                hideHud()
                if (book?.format == BookFormat.PDF) {
                    val pageIdx = selected.anchor.toIntOrNull() ?: 0
                    binding.pdfSpreadView.jumpToPage(pageIdx)
                } else {
                    openWebChapter(selected.chapterIndex, targetPage = 0, anchor = selected.anchor)
                }
                maybeTriggerEinkRefresh()
            }
            .show()
    }

    private fun showBookmarkListDialog() {
        val currentBook = book ?: return
        val bookmarks = repository.getBookmarks(currentBook.id)
        if (bookmarks.isEmpty()) {
            Toast.makeText(this, "Chưa có trang nào được đánh dấu", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = bookmarks.map { "${it.label} (${it.snippet})" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Trang đã đánh dấu")
            .setItems(labels) { _, idx ->
                val bm = bookmarks[idx]
                hideHud()
                if (currentBook.format == BookFormat.PDF) {
                    binding.pdfSpreadView.jumpToPage(bm.pageIndex)
                } else {
                    openWebChapter(bm.chapterIndex, targetPage = bm.pageIndex)
                }
                maybeTriggerEinkRefresh()
            }
            .show()
    }
}
