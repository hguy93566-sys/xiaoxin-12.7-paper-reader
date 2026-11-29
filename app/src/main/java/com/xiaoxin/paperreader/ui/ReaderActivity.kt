package com.xiaoxin.paperreader.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.ActionMode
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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewAssetLoader
import com.xiaoxin.paperreader.audio.AmbientSoundEngine
import com.xiaoxin.paperreader.audio.AmbientSoundType
import com.xiaoxin.paperreader.audio.AudiobookPlaybackService
import com.xiaoxin.paperreader.audio.ModernNarratorEngine
import com.xiaoxin.paperreader.audio.SherpaNeuralVoiceManager
import com.xiaoxin.paperreader.audio.VoiceOption
import com.xiaoxin.paperreader.databinding.ActivityReaderBinding
import com.xiaoxin.paperreader.model.BookFormat
import com.xiaoxin.paperreader.model.BookItem
import com.xiaoxin.paperreader.model.EinkRefreshMode
import com.xiaoxin.paperreader.model.FooterInfoMode
import com.xiaoxin.paperreader.model.PaperTheme
import com.xiaoxin.paperreader.model.PdfCropMode
import com.xiaoxin.paperreader.model.ReaderFont
import com.xiaoxin.paperreader.model.ReaderSettings
import com.xiaoxin.paperreader.model.SpreadMode
import com.xiaoxin.paperreader.model.TocEntry
import com.xiaoxin.paperreader.model.VoiceTonePreset
import com.xiaoxin.paperreader.parser.EpubParser
import com.xiaoxin.paperreader.parser.ParsedEpub
import com.xiaoxin.paperreader.parser.ParsedTxt
import com.xiaoxin.paperreader.parser.TxtParser
import com.xiaoxin.paperreader.storage.BookMemoryCache
import com.xiaoxin.paperreader.storage.LibraryRepository
import com.xiaoxin.paperreader.ui.widget.PdfSpreadView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

class ReaderActivity : AppCompatActivity(), SherpaNeuralVoiceManager.VoiceDownloadListener {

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
    private var pendingAutoStartTtsAfterLoad: Boolean = false

    private var currentSelectedText: String = ""
    private var activeTabIndex: Int = 0

    private var sessionStartMs: Long = System.currentTimeMillis()
    private var sessionPagesTurned: Int = 0
    private var pageTurnCounter: Int = 0
    private var customFontRevision: Long = System.currentTimeMillis()

    // v3.0 Modern Audiobook Studio & Ambient Soundscape Engine
    private lateinit var narrator: ModernNarratorEngine
    private val ambientEngine = AmbientSoundEngine()
    private var isStudioCollapsed: Boolean = false
    private var activeVoiceDownloadDialog: AlertDialog? = null
    private var dialogProgressBar: android.widget.ProgressBar? = null
    private var dialogStatusTv: TextView? = null
    private var trackingPackKey: String? = null
    private var pendingActivateVoiceId: String? = null

    // Sleep Timer (-1 = End of Chapter, 0 = Off, >0 = remaining seconds)
    private var sleepTimerRemainingSec: Int = 0
    private var sleepStopAtChapterEnd: Boolean = false

    private val importFontLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            lifecycleScope.launch {
                val fontName = withContext(Dispatchers.IO) {
                    repository.importCustomFontUri(uri)
                }
                if (fontName != null) {
                    customFontRevision = System.currentTimeMillis()
                    settings = settings.copy(
                        fontName = ReaderFont.CUSTOM_TTF.name,
                        customFontLabel = fontName
                    )
                    repository.saveSettings(settings)
                    applyFontButtonTypefaces()
                    applySettingsToChrome()
                    repaginateCurrentWebChapter(rebuildDom = false)
                    Toast.makeText(
                        this@ReaderActivity,
                        "Đã nạp và áp dụng phông chữ: $fontName",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    Toast.makeText(
                        this@ReaderActivity,
                        "File font không hợp lệ. Hãy chọn file .TTF hoặc .OTF.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var autoTurnElapsedMs: Long = 0L

    private val autoTurnTickRunnable = object : Runnable {
        override fun run() {
            val sec = settings.autoTurnSeconds
            if (sec > 0 && binding.hudContainer.visibility != View.VISIBLE && !narrator.isPlaying) {
                autoTurnElapsedMs += 250L
                val totalMs = sec * 1000L
                binding.paperOverlay.autoTurnProgressRatio =
                    (autoTurnElapsedMs.toFloat() / totalMs).coerceIn(0f, 1f)
                if (autoTurnElapsedMs >= totalMs) {
                    autoTurnElapsedMs = 0L
                    binding.paperOverlay.autoTurnProgressRatio = 0f
                    turnNextPage()
                }
                mainHandler.postDelayed(this, 250L)
            } else {
                binding.paperOverlay.autoTurnProgressRatio = 0f
            }
        }
    }

    private val sleepTimerRunnable = object : Runnable {
        override fun run() {
            if (sleepTimerRemainingSec > 0) {
                sleepTimerRemainingSec--
                val minLeft = (sleepTimerRemainingSec + 59) / 60
                binding.btnTtsSleep.text = if (sleepTimerRemainingSec < 60) {
                    "🌙 ${sleepTimerRemainingSec}s"
                } else {
                    "🌙 ${minLeft}p"
                }

                // Gentle 15-second volume fade-out before going to sleep!
                if (sleepTimerRemainingSec in 1..15) {
                    val fade = (sleepTimerRemainingSec / 15f).coerceIn(0.08f, 1f)
                    narrator.volumeGain = fade
                    ambientEngine.setFadeMultiplier(fade)
                }

                if (sleepTimerRemainingSec <= 0) {
                    narrator.volumeGain = 1.0f
                    ambientEngine.setFadeMultiplier(1.0f)
                    binding.btnTtsSleep.text = "🌙 Hẹn ngủ: Tắt"
                    stopAudiobookAndAmbient()
                    Toast.makeText(
                        this@ReaderActivity,
                        "🌙 Đã hết hẹn giờ ngủ — chúc bạn ngủ ngon!",
                        Toast.LENGTH_LONG
                    ).show()
                    return
                }
                mainHandler.postDelayed(this, 1000L)
            }
        }
    }

    private val audioServiceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != AudiobookPlaybackService.BROADCAST_CONTROL) return
            when (intent.getStringExtra(AudiobookPlaybackService.EXTRA_CMD)) {
                AudiobookPlaybackService.CMD_TOGGLE_PLAY -> narrator.togglePlayPause()
                AudiobookPlaybackService.CMD_PREV -> stepBackSentenceOrChapter()
                AudiobookPlaybackService.CMD_NEXT -> stepForwardSentenceOrChapter()
                AudiobookPlaybackService.CMD_STOP -> closeAudiobookStudio()
            }
        }
    }

    private var activeEdgeSlide: Int = 0
    private var lastEdgeTouchY: Float = 0f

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

        setupNarratorEngine()
        ContextCompat.registerReceiver(
            this,
            audioServiceReceiver,
            IntentFilter(AudiobookPlaybackService.BROADCAST_CONTROL),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        enterImmersiveReaderMode()
        BookMemoryCache.enablePowerSavingReaderRefreshRate(this)
        applyFontButtonTypefaces()
        setupWebView()
        setupPdfView()
        setupSelectionAndStudioControls()
        setupHudControls()
        applySettingsToChrome()
        syncAmbientEngineFromSettings()
        loadBookContent()
    }

    override fun onResume() {
        super.onResume()
        sessionStartMs = System.currentTimeMillis()
        sessionPagesTurned = 0
        enterImmersiveReaderMode()
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        registerReceiver(statusTickReceiver, filter)
        SherpaNeuralVoiceManager.addDownloadListener(this)
        updateClockAndBatteryLabel()
        restartAutoTurnTimer()
    }

    override fun onPause() {
        super.onPause()
        SherpaNeuralVoiceManager.removeDownloadListener(this)
        mainHandler.removeCallbacks(autoTurnTickRunnable)
        runCatching { unregisterReceiver(statusTickReceiver) }
        val elapsedSec = ((System.currentTimeMillis() - sessionStartMs) / 1000L).toInt()
        repository.recordReadingSession(elapsedSec, sessionPagesTurned)
        sessionPagesTurned = 0
        persistProgressNow()
        // Keep narrator & ambientEngine running when screen turns off so background listening works seamlessly!
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        BookMemoryCache.trimMemory(level)
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching {
            activeVoiceDownloadDialog?.let { if (it.isShowing) it.dismiss() }
        }
        activeVoiceDownloadDialog = null
        runCatching { unregisterReceiver(audioServiceReceiver) }
        AudiobookPlaybackService.stopService(this)
        ambientEngine.stop()
        narrator.release()
        runCatching {
            binding.webViewReader.stopLoading()
            binding.webViewReader.removeJavascriptInterface("PaperBridge")
            binding.webViewReader.destroy()
        }
        super.onDestroy()
    }

    override fun onActionModeStarted(mode: ActionMode?) {
        mode?.menu?.clear()
        super.onActionModeStarted(mode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val twoPage = isEffectiveTwoPageMode()
        binding.paperOverlay.showTwoPageSpine = twoPage
        if (isPagedGraphicFormat()) {
            binding.pdfSpreadView.twoPageMode = twoPage
        } else {
            binding.webViewReader.postDelayed({ repaginateCurrentWebChapter(rebuildDom = false) }, 90L)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (settings.volumeKeyTurn && !narrator.isPlaying) {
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
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (currentSelectedText.isNotBlank()) {
                clearWebSelection()
                return true
            }
            if (binding.hudContainer.visibility == View.VISIBLE) {
                hideHud()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        persistProgressNow()
        super.finish()
        overridePendingTransition(0, 0)
    }

    private fun isPagedGraphicFormat(): Boolean =
        book?.format == BookFormat.PDF || book?.format == BookFormat.CBZ

    private fun setupNarratorEngine() {
        narrator = ModernNarratorEngine(
            context = this,
            listener = object : ModernNarratorEngine.Listener {
                override fun onSentenceStarted(index: Int, total: Int, sentence: String) {
                    binding.tvTtsStatus.text = "🎧 Câu ${index + 1}/$total • ${binding.tvRunningChapter.text}"
                    binding.tvTtsLiveQuote.text = sentence
                    binding.seekTtsSentence.max = (total - 1).coerceAtLeast(0)
                    binding.seekTtsSentence.progress = index.coerceIn(0, binding.seekTtsSentence.max)

                    highlightKaraokeOnPage(index, -1, -1)
                    AudiobookPlaybackService.updateNotification(
                        context = this@ReaderActivity,
                        bookTitle = book?.title ?: "Giấy Mực 12.7",
                        subtitle = "(${index + 1}/$total) ${sentence.take(65)}",
                        isPlaying = narrator.isPlaying
                    )
                }

                override fun onWordRangeProgress(sentenceIndex: Int, charStart: Int, charEnd: Int) {
                    val sent = narrator.sentences.getOrNull(sentenceIndex) ?: return
                    if (charStart in 0 until sent.length && charEnd > charStart) {
                        val safeEnd = charEnd.coerceAtMost(sent.length)
                        val spanStr = SpannableString(sent).apply {
                            setSpan(StyleSpan(android.graphics.Typeface.BOLD), charStart, safeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            setSpan(UnderlineSpan(), charStart, safeEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        binding.tvTtsLiveQuote.text = spanStr
                    }
                    highlightKaraokeOnPage(sentenceIndex, charStart, charEnd)
                }

                override fun onChapterCompleted() {
                    if (sleepStopAtChapterEnd) {
                        sleepStopAtChapterEnd = false
                        binding.btnTtsSleep.text = "🌙 Hẹn ngủ: Tắt"
                        stopAudiobookAndAmbient()
                        Toast.makeText(
                            this@ReaderActivity,
                            "🌙 Đã đọc xong chương — tự động dừng theo hẹn giờ ngủ!",
                            Toast.LENGTH_LONG
                        ).show()
                        return
                    }

                    if (currentChapterIndex + 1 < totalChapterCount()) {
                        pendingAutoStartTtsAfterLoad = true
                        openWebChapter(currentChapterIndex + 1, targetPage = 0)
                    } else {
                        closeAudiobookStudio()
                        Toast.makeText(this@ReaderActivity, "🎧 Đã đọc hoàn tất cuốn sách!", Toast.LENGTH_LONG).show()
                    }
                }

                override fun onPlaybackStateChanged(isPlaying: Boolean) {
                    binding.btnTtsPlayPause.text = if (isPlaying) "⏸ Tạm dừng" else "▶ Tiếp tục"
                    if (binding.ttsMiniBar.visibility == View.VISIBLE) {
                        val curSent = narrator.sentences.getOrNull(narrator.currentIndex).orEmpty()
                        AudiobookPlaybackService.updateNotification(
                            context = this@ReaderActivity,
                            bookTitle = book?.title ?: "Giấy Mực 12.7",
                            subtitle = if (isPlaying) curSent.take(65) else "Đã tạm dừng nghe sách",
                            isPlaying = isPlaying
                        )
                    }
                }

                override fun onError(message: String) {
                    Toast.makeText(this@ReaderActivity, message, Toast.LENGTH_SHORT).show()
                }
            }
        ).apply {
            voiceMode = settings.ttsVoiceMode
            voiceTone = settings.voiceTone
            speed = settings.ttsSpeed
            pitch = settings.ttsPitch
        }
    }

    private fun applyFontButtonTypefaces() {
        val literata = BookMemoryCache.getAssetTypeface(this, "fonts/Literata.ttf")
        binding.tvRunningBookTitle.typeface = literata
        binding.tvRunningChapter.typeface = literata
        binding.tvRunningPageInfo.typeface = literata
        binding.tvRunningClockBattery.typeface = literata
        binding.tvHudTitle.typeface = literata
        binding.tvTtsLiveQuote.typeface = literata

        binding.btnFontLiterata.typeface = literata
        binding.btnFontLora.typeface = BookMemoryCache.getAssetTypeface(this, "fonts/Lora.ttf")
        binding.btnFontNewsreader.typeface = BookMemoryCache.getAssetTypeface(this, "fonts/Newsreader.ttf")
        binding.btnFontMerriweather.typeface = BookMemoryCache.getAssetTypeface(this, "fonts/Merriweather.ttf")
        binding.btnFontSpectral.typeface = BookMemoryCache.getAssetTypeface(this, "fonts/Spectral.ttf")
        binding.btnFontBeVietnam.typeface = BookMemoryCache.getAssetTypeface(this, "fonts/BeVietnamPro.ttf")

        repository.getCustomFontFile()?.let { cf ->
            binding.btnFontCustom.typeface = BookMemoryCache.getFileTypeface(cf)
        }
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
        wv.setLayerType(View.LAYER_TYPE_HARDWARE, null)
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
            cacheMode = WebSettings.LOAD_DEFAULT
            defaultTextEncodingName = "UTF-8"
        }

        wv.addJavascriptInterface(PaginationBridge(), "PaperBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url ?: return null
                val path = url.path ?: ""

                if (path == "/favicon.ico") {
                    return WebResourceResponse("image/x-icon", null, 204, "No Content", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                }

                if (path.startsWith("/__pr_fonts/")) {
                    val fontFile = path.removePrefix("/__pr_fonts/").substringBefore('?')
                    val inputStream = if (fontFile == "custom_user_font.ttf") {
                        repository.getCustomFontFile()?.inputStream()?.buffered(32_768)
                    } else {
                        runCatching { assets.open("fonts/$fontFile") }.getOrNull()
                    }
                    if (inputStream != null) {
                        return WebResourceResponse(
                            "font/ttf",
                            null,
                            200,
                            "OK",
                            mapOf(
                                "Access-Control-Allow-Origin" to "*",
                                "Cache-Control" to "public, max-age=31536000, immutable"
                            ),
                            inputStream
                        )
                    }
                }

                // Resolve EPUB assets cleanly (including case-insensitive fallback for Windows-built EPUB CSS/images!)
                if (url.host == "book.paperreader.local") {
                    val rootDir = parsedEpub?.rootDir
                    if (rootDir != null) {
                        val relPath = Uri.decode(path.removePrefix("/"))
                        val exact = File(rootDir, relPath)
                        val resolvedFile = if (exact.exists() && exact.isFile) {
                            exact
                        } else {
                            resolveCaseInsensitiveChild(rootDir, relPath)
                        }
                        if (resolvedFile != null && resolvedFile.exists() && resolvedFile.isFile) {
                            val mime = guessEpubMimeType(resolvedFile.name)
                            return WebResourceResponse(mime, "UTF-8", resolvedFile.inputStream().buffered(32_768))
                        }
                        return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
                    }
                }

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
                    val pathOnly = Uri.decode(rel.substringBefore('#'))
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
                repaginateCurrentWebChapter(rebuildDom = true)
                if (pendingAutoStartTtsAfterLoad) {
                    pendingAutoStartTtsAfterLoad = false
                    wv.postDelayed({ startChapterAudiobook(fromCurrentPage = false) }, 350L)
                }
            }
        }

        val detector = GestureDetector(
            this,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onDown(e: MotionEvent): Boolean = false

                override fun onScroll(
                    e1: MotionEvent?,
                    e2: MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (settings.readingRuler && currentSelectedText.isBlank() && activeEdgeSlide == 0) {
                        val rx = e2.x / wv.width.coerceAtLeast(1)
                        if (rx in 0.22f..0.78f && abs(distanceY) > abs(distanceX)) {
                            updateRulerPosition(e2.y / wv.height.coerceAtLeast(1))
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
                    if (e1 != null && currentSelectedText.isBlank() && activeEdgeSlide == 0) {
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
                    if (currentSelectedText.isNotBlank()) {
                        clearWebSelection()
                        return true
                    }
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
            val w = wv.width.toFloat().coerceAtLeast(1f)
            val h = wv.height.toFloat().coerceAtLeast(1f)

            if (settings.edgeGestureEnabled && event.pointerCount == 1) {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val rx = event.x / w
                        activeEdgeSlide = when {
                            rx < 0.055f -> 1
                            rx > 0.945f -> 2
                            else -> 0
                        }
                        lastEdgeTouchY = event.y
                    }
                    MotionEvent.ACTION_MOVE -> {
                        if (activeEdgeSlide != 0) {
                            val dy = lastEdgeTouchY - event.y
                            if (abs(dy) > 4f) {
                                lastEdgeTouchY = event.y
                                handleEdgeVerticalSlide(
                                    isLeftEdge = activeEdgeSlide == 1,
                                    deltaRatioY = dy / (h * 0.65f)
                                )
                                return@setOnTouchListener true
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        activeEdgeSlide = 0
                    }
                }
            }

            detector.onTouchEvent(event)
            false
        }
    }

    private fun resolveCaseInsensitiveChild(rootDir: File, relPath: String): File? {
        return runCatching {
            var cur = rootDir
            for (seg in relPath.split('/').filter { it.isNotEmpty() }) {
                val direct = File(cur, seg)
                cur = if (direct.exists()) {
                    direct
                } else {
                    cur.listFiles()?.firstOrNull { it.name.equals(seg, ignoreCase = true) } ?: return null
                }
            }
            cur.takeIf { it.exists() && it.canonicalPath.startsWith(rootDir.canonicalPath) }
        }.getOrNull()
    }

    private fun guessEpubMimeType(fileName: String): String {
        return when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "xhtml", "html", "htm" -> "text/html"
            "css" -> "text/css"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "svg" -> "image/svg+xml"
            "ttf" -> "font/ttf"
            "otf" -> "font/otf"
            "woff" -> "font/woff"
            "woff2" -> "font/woff2"
            else -> "application/octet-stream"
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
                sessionPagesTurned++
                autoTurnElapsedMs = 0L
                maybeTriggerEinkRefresh()
            }

            override fun onEdgeVerticalSlide(isLeftEdge: Boolean, deltaRatioY: Float) {
                handleEdgeVerticalSlide(isLeftEdge, deltaRatioY)
            }

            override fun onRulerDrag(yRatio: Float) {
                updateRulerPosition(yRatio)
            }
        }
    }

    private fun handleEdgeVerticalSlide(isLeftEdge: Boolean, deltaRatioY: Float) {
        if (isLeftEdge) {
            val base = if (settings.screenBrightness < 0) 55 else settings.screenBrightness
            val next = (base + (deltaRatioY * 100f).roundToInt()).coerceIn(5, 100)
            settings = settings.copy(screenBrightness = next)
            repository.saveSettings(settings)
            applyWindowBrightness(next)
            binding.seekBrightness.progress = next
            binding.tvBrightnessLabel.text = "Độ sáng đèn nền: $next%"
            binding.paperOverlay.showTransientHudPill("☀ Độ sáng màn hình: $next%")
        } else {
            val next = (settings.warmLightIntensity + (deltaRatioY * 80f).roundToInt()).coerceIn(0, 80)
            settings = settings.copy(warmLightIntensity = next)
            repository.saveSettings(settings)
            binding.paperOverlay.warmLightIntensity = next
            binding.seekWarmLight.progress = next
            binding.tvWarmLabel.text = "Đèn vàng ấm (ComfortLight): $next%"
            binding.paperOverlay.showTransientHudPill("🕯 Đèn vàng ấm: $next%")
        }
    }

    private fun updateRulerPosition(yRatio: Float) {
        val clamped = yRatio.coerceIn(0.12f, 0.88f)
        settings = settings.copy(rulerYRatio = clamped)
        repository.saveSettings(settings)
        binding.paperOverlay.rulerYRatio = clamped
    }

    private fun setupSelectionAndStudioControls() {
        binding.btnSelClose.setOnClickListener { clearWebSelection() }

        binding.btnSelHighlight.setOnClickListener {
            val currentBook = book ?: return@setOnClickListener
            val text = currentSelectedText.trim()
            if (text.isNotEmpty()) {
                repository.addHighlightNote(
                    bookId = currentBook.id,
                    chapterIndex = currentChapterIndex,
                    pageIndex = currentPageInChapter,
                    selectedText = text,
                    noteText = ""
                )
                clearWebSelection()
                repaginateCurrentWebChapter(rebuildDom = true)
                Toast.makeText(this, "🖍 Đã tô sáng đoạn văn", Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnSelNote.setOnClickListener {
            val currentBook = book ?: return@setOnClickListener
            val text = currentSelectedText.trim()
            if (text.isEmpty()) return@setOnClickListener

            val input = EditText(this).apply {
                hint = "Nhập suy nghĩ hoặc ghi chú của bạn..."
                setPadding(42, 32, 42, 32)
            }
            AlertDialog.Builder(this)
                .setTitle("📝 Ghi chú giấy dán (Sticky Note)")
                .setMessage("“${text.take(160)}${if (text.length > 160) "..." else ""}”")
                .setView(input)
                .setPositiveButton("Lưu ghi chú") { _, _ ->
                    val note = input.text?.toString()?.trim().orEmpty()
                    repository.addHighlightNote(
                        bookId = currentBook.id,
                        chapterIndex = currentChapterIndex,
                        pageIndex = currentPageInChapter,
                        selectedText = text,
                        noteText = note
                    )
                    clearWebSelection()
                    repaginateCurrentWebChapter(rebuildDom = true)
                    Toast.makeText(this, "Đã lưu trích dẫn & ghi chú", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Hủy", null)
                .show()
        }

        binding.btnSelLookup.setOnClickListener {
            val text = currentSelectedText.trim()
            if (text.isEmpty()) return@setOnClickListener
            showLookupAndTranslateDialog(text)
        }

        binding.btnSelSpeak.setOnClickListener {
            val text = currentSelectedText.trim()
            if (text.isNotEmpty()) {
                clearWebSelection()
                startChapterAudiobook(fromCurrentPage = true, matchSnippet = text)
            }
        }

        // Modern Audiobook Studio Console Controls
        binding.btnTtsCollapse.setOnClickListener {
            isStudioCollapsed = !isStudioCollapsed
            binding.ttsExpandedBody.visibility = if (isStudioCollapsed) View.GONE else View.VISIBLE
            binding.btnTtsCollapse.text = if (isStudioCollapsed) "▴ Mở rộng" else "▾ Thu gọn"
        }

        binding.btnTtsStop.setOnClickListener { closeAudiobookStudio() }

        binding.btnTtsPlayPause.setOnClickListener { narrator.togglePlayPause() }

        binding.btnTtsPrevSent.setOnClickListener { stepBackSentenceOrChapter() }
        binding.btnTtsNextSent.setOnClickListener { stepForwardSentenceOrChapter() }

        binding.seekTtsSentence.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) narrator.seekToSentence(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.btnTtsVoice.setOnClickListener { showVoicePickerDialog() }

        binding.btnTtsSpeed.setOnClickListener {
            val speeds = floatArrayOf(0.8f, 0.95f, 1.0f, 1.15f, 1.25f, 1.5f, 1.75f, 2.0f)
            val idx = speeds.indexOfFirst { abs(it - settings.ttsSpeed) < 0.04f }
            val nextSpeed = speeds[(idx + 1) % speeds.size]
            settings = settings.copy(ttsSpeed = nextSpeed)
            repository.saveSettings(settings)
            narrator.applyLiveSpeedAndPitch(nextSpeed, settings.ttsPitch)
            applySettingsToChrome()
        }

        binding.btnTtsPitch.setOnClickListener {
            val pitches = floatArrayOf(0.88f, 1.0f, 1.10f)
            val idx = pitches.indexOfFirst { abs(it - settings.ttsPitch) < 0.04f }
            val nextPitch = pitches[(idx + 1) % pitches.size]
            settings = settings.copy(ttsPitch = nextPitch)
            repository.saveSettings(settings)
            narrator.applyLiveSpeedPitchAndTone(settings.ttsSpeed, nextPitch, settings.voiceTone)
            applySettingsToChrome()
        }

        binding.btnTtsTone.setOnClickListener {
            val tones = VoiceTonePreset.entries
            val nextTone = tones[(tones.indexOf(settings.voiceTone) + 1) % tones.size]
            settings = settings.copy(ttsVoiceToneName = nextTone.name)
            repository.saveSettings(settings)
            narrator.applyLiveSpeedPitchAndTone(settings.ttsSpeed, settings.ttsPitch, nextTone)
            applySettingsToChrome()
            binding.paperOverlay.showTransientHudPill(nextTone.displayName)
        }

        binding.btnTtsSleep.setOnClickListener { showSleepTimerDialog() }
        binding.btnTtsAmbient.setOnClickListener { showAmbientMixerDialog() }
    }

    private fun stepBackSentenceOrChapter() {
        if (!narrator.stepSentence(-1) && currentChapterIndex > 0) {
            pendingAutoStartTtsAfterLoad = true
            openWebChapter(currentChapterIndex - 1, jumpLast = true)
        }
    }

    private fun stepForwardSentenceOrChapter() {
        if (!narrator.stepSentence(1) && currentChapterIndex + 1 < totalChapterCount()) {
            pendingAutoStartTtsAfterLoad = true
            openWebChapter(currentChapterIndex + 1, targetPage = 0)
        }
    }

    private fun requestNotifPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            runCatching { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
        }
    }

    // --- Karaoke Sentence & Word Sync + Start From Current Page ---
    private fun startChapterAudiobook(fromCurrentPage: Boolean = true, matchSnippet: String = "") {
        if (isPagedGraphicFormat()) {
            Toast.makeText(
                this,
                "Phòng Nghe Sách AI hỗ trợ sách chữ EPUB và TXT (tự tô sáng câu & tự lật trang).",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        requestNotifPermissionIfNeeded()
        hideHud()

        val safeMatch = JSONObject.quote(matchSnippet.take(90))
        val jsPrepare = """
            (function() {
                var scroller = document.getElementById('pr-eink-columns');
                if (!scroller) return JSON.stringify({ startIdx: 0, list: [] });

                // Restore clean HTML before wrapping karaoke sentence spans
                if (typeof window.__prRawHtml === 'string') {
                    scroller.innerHTML = window.__prRawHtml;
                }

                var walker = document.createTreeWalker(scroller, NodeFilter.SHOW_TEXT, null, false);
                var nodes = [];
                var n;
                while ((n = walker.nextNode())) {
                    var pTag = n.parentNode ? n.parentNode.nodeName : '';
                    if (pTag !== 'SCRIPT' && pTag !== 'STYLE' && n.nodeValue && n.nodeValue.trim().length > 1) {
                        nodes.push(n);
                    }
                }

                var sentences = [];
                var sIdx = 0;
                var segRe = /[^.!?…\n]+[.!?…]*/g;

                for (var i = 0; i < nodes.length; i++) {
                    var tn = nodes[i];
                    var raw = tn.nodeValue;
                    var matches = raw.match(segRe);
                    if (!matches) continue;
                    var frag = document.createDocumentFragment();
                    var pos = 0;
                    for (var m = 0; m < matches.length; m++) {
                        var piece = matches[m];
                        var foundAt = raw.indexOf(piece, pos);
                        if (foundAt > pos) {
                            frag.appendChild(document.createTextNode(raw.slice(pos, foundAt)));
                        }
                        var clean = piece.replace(/\s+/g, ' ').trim();
                        if (clean.length >= 2) {
                            var sp = document.createElement('span');
                            sp.className = 'pr-tts-s';
                            sp.id = 'pr-s-' + sIdx;
                            sp.setAttribute('data-raw', piece);
                            sp.textContent = piece;
                            frag.appendChild(sp);
                            sentences.push(clean);
                            sIdx++;
                        } else {
                            frag.appendChild(document.createTextNode(piece));
                        }
                        pos = foundAt + piece.length;
                    }
                    if (pos < raw.length) {
                        frag.appendChild(document.createTextNode(raw.slice(pos)));
                    }
                    tn.parentNode.replaceChild(frag, tn);
                }

                // Recalculate column count after lightweight span wrap
                if (window.__prRecalcAndGo && window.__prState) {
                    window.__prRecalcAndGo(window.__prState.page, "");
                }

                var startIdx = 0;
                var snippet = $safeMatch;
                if (snippet && snippet.length >= 3) {
                    for (var k = 0; k < sentences.length; k++) {
                        if (sentences[k].indexOf(snippet) >= 0 || snippet.indexOf(sentences[k]) >= 0) {
                            startIdx = k;
                            break;
                        }
                    }
                } else if ($fromCurrentPage) {
                    var clip = document.getElementById('pr-eink-clip');
                    var clipLeft = clip ? clip.getBoundingClientRect().left : 0;
                    for (var j = 0; j < sentences.length; j++) {
                        var el = document.getElementById('pr-s-' + j);
                        if (el) {
                            var r = el.getBoundingClientRect();
                            if (r.width > 0 && r.left >= clipLeft - 14) {
                                startIdx = j;
                                break;
                            }
                        }
                    }
                }
                return JSON.stringify({ startIdx: startIdx, list: sentences });
            })();
        """.trimIndent()

        binding.webViewReader.evaluateJavascript(jsPrepare) { rawEval ->
            val decodedJson = runCatching { JSONArray("[$rawEval]").getString(0) }.getOrDefault("")
            val parsed = runCatching { JSONObject(decodedJson) }.getOrNull()
            if (parsed == null) {
                Toast.makeText(this, "Không thể trích xuất văn bản chương này", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }
            val arr = parsed.optJSONArray("list") ?: JSONArray()
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                list.add(arr.getString(i))
            }
            val startAt = parsed.optInt("startIdx", 0)
            if (list.isEmpty()) {
                Toast.makeText(this, "Chương này không có nội dung chữ để nghe", Toast.LENGTH_SHORT).show()
                return@evaluateJavascript
            }

            binding.ttsMiniBar.visibility = View.VISIBLE
            isStudioCollapsed = false
            binding.ttsExpandedBody.visibility = View.VISIBLE
            binding.btnTtsCollapse.text = "▾ Thu gọn"
            applySettingsToChrome()
            narrator.startQueue(list, startIndex = startAt)
        }
    }

    private var lastKaraokeKey: String = ""

    private fun highlightKaraokeOnPage(sentenceIdx: Int, wordStart: Int, wordEnd: Int) {
        if (isPagedGraphicFormat()) return
        val kKey = "$sentenceIdx:$wordStart:$wordEnd"
        if (kKey == lastKaraokeKey) return
        lastKaraokeKey = kKey
        val js = """
            (function() {
                var prev = window.__prActiveSpan;
                if (prev && prev.id !== 'pr-s-$sentenceIdx') {
                    prev.classList.remove('pr-tts-active');
                    var rawPrev = prev.getAttribute('data-raw');
                    if (rawPrev) prev.textContent = rawPrev;
                }
                var el = document.getElementById('pr-s-$sentenceIdx');
                if (!el) return;
                window.__prActiveSpan = el;
                el.classList.add('pr-tts-active');

                var rawTxt = el.getAttribute('data-raw') || el.textContent || '';
                if ($wordStart >= 0 && $wordEnd > $wordStart && $wordEnd <= rawTxt.length) {
                    var a = rawTxt.slice(0, $wordStart).replace(/&/g,'&amp;').replace(/</g,'&lt;');
                    var b = rawTxt.slice($wordStart, $wordEnd).replace(/&/g,'&amp;').replace(/</g,'&lt;');
                    var c = rawTxt.slice($wordEnd).replace(/&/g,'&amp;').replace(/</g,'&lt;');
                    el.innerHTML = a + '<span class="pr-tts-word">' + b + '</span>' + c;
                }

                // Auto-turn E-Ink spread if sentence moved onto another page!
                var scroller = document.getElementById('pr-eink-columns');
                if (scroller && window.__prState && window.__prGoToPage) {
                    var rect = el.getBoundingClientRect();
                    var scRect = scroller.getBoundingClientRect();
                    if (rect.width > 0) {
                        var offsetLeft = Math.max(0, rect.left - scRect.left);
                        var targetPage = Math.floor(offsetLeft / window.__prState.stride);
                        if (targetPage !== window.__prState.page) {
                            window.__prGoToPage(targetPage);
                        }
                    }
                }
            })();
        """.trimIndent()
        binding.webViewReader.evaluateJavascript(js, null)
    }

    private fun closeAudiobookStudio() {
        narrator.stopAll()
        AudiobookPlaybackService.stopService(this)
        binding.ttsMiniBar.visibility = View.GONE
        binding.webViewReader.evaluateJavascript(
            "(function(){ var p = window.__prActiveSpan; if (p) { p.classList.remove('pr-tts-active'); var r = p.getAttribute('data-raw'); if (r) p.textContent = r; } })();",
            null
        )
    }

    private fun stopAudiobookAndAmbient() {
        closeAudiobookStudio()
        settings = settings.copy(ambientSoundName = AmbientSoundType.OFF.name)
        repository.saveSettings(settings)
        syncAmbientEngineFromSettings()
        applySettingsToChrome()
    }

    private fun showVoicePickerDialog() {
        val voices = narrator.getAvailableVoices()
        val labels = voices.map { v ->
            val mark = if (v.id == settings.ttsVoiceMode) "● " else "○ "
            "$mark${v.label}\n    ↳ ${v.subtitle}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("🎙 Phòng Thu Giọng Đọc AI v5.0 (14 Giọng Neural & Google WaveNet)")
            .setItems(labels) { _, which ->
                val chosen = voices[which]
                handleVoiceSelection(chosen)
            }
            .setNeutralButton("🔊 Nghe thử giọng đang chọn") { _, _ ->
                narrator.speakSamplePreview(
                    "Xin chào! Đây là chất giọng đọc sách truyền cảm trên máy Xiaoxin mười hai chấm bảy Pro của bạn."
                )
            }
            .setPositiveButton("🎛 Đổi chất âm (${settings.voiceTone.shortLabel})") { _, _ ->
                val tones = VoiceTonePreset.entries
                val nextTone = tones[(tones.indexOf(settings.voiceTone) + 1) % tones.size]
                settings = settings.copy(ttsVoiceToneName = nextTone.name)
                repository.saveSettings(settings)
                narrator.applyLiveSpeedPitchAndTone(settings.ttsSpeed, settings.ttsPitch, nextTone)
                applySettingsToChrome()
                Toast.makeText(this, "Đã chuyển sang: ${nextTone.displayName}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun handleVoiceSelection(chosen: VoiceOption) {
        if (chosen.isNeuralPack && !chosen.isInstalled) {
            val spec = SherpaNeuralVoiceManager.findSpec(chosen.id) ?: return
            val inFlightPct = SherpaNeuralVoiceManager.getActiveDownloadPercent(spec.packKey)
            if (inFlightPct != null) {
                pendingActivateVoiceId = spec.id
                showOrAttachVoiceDownloadDialog(spec, inFlightPct)
                return
            }
            AlertDialog.Builder(this)
                .setTitle("⬇ Tải Giọng AI Phòng Thu Offline")
                .setMessage(
                    "${spec.title}\n\n" +
                        "• ${spec.subtitle}\n" +
                        "• Dung lượng tải 1 lần duy nhất: ~${spec.approxMb} MB (tự nối tiếp nếu mạng chập chờn)\n" +
                        "• Bạn có thể bấm 'Chạy ngầm' để vừa đọc sách vừa tải — xong sẽ tự kích hoạt!"
                )
                .setPositiveButton("⬇ Tải ngay & Kích hoạt") { _, _ ->
                    downloadAndActivateNeuralVoice(spec)
                }
                .setNegativeButton("Để sau", null)
                .show()
            return
        }

        activateChosenVoice(chosen.id, chosen.label)
    }

    private fun downloadAndActivateNeuralVoice(spec: com.xiaoxin.paperreader.audio.NeuralVoiceSpec) {
        pendingActivateVoiceId = spec.id
        showOrAttachVoiceDownloadDialog(spec, SherpaNeuralVoiceManager.getActiveDownloadPercent(spec.packKey) ?: 1)
        SherpaNeuralVoiceManager.enqueueVoiceDownload(this, spec)
    }

    private fun showOrAttachVoiceDownloadDialog(spec: com.xiaoxin.paperreader.audio.NeuralVoiceSpec, initialPct: Int) {
        runCatching { activeVoiceDownloadDialog?.let { if (it.isShowing) it.dismiss() } }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 36, 56, 20)
        }
        val statusTv = TextView(this).apply {
            text = "Đang tải mô hình giọng Neural VITS 22kHz: $initialPct%"
            textSize = 14f
        }
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = initialPct
            setPadding(0, 24, 0, 8)
        }
        box.addView(statusTv)
        box.addView(bar)

        trackingPackKey = spec.packKey
        dialogProgressBar = bar
        dialogStatusTv = statusTv

        val dlg = AlertDialog.Builder(this)
            .setTitle("⬇ Đang tải ${spec.shortBadge} (~${spec.approxMb} MB)")
            .setView(box)
            .setCancelable(true)
            .setPositiveButton("Chạy ngầm (Vừa đọc vừa tải)") { d, _ ->
                d.dismiss()
                Toast.makeText(
                    this,
                    "⏳ Đang tải ngầm ${spec.shortBadge}... tải xong sẽ tự động kích hoạt!",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("✕ Hủy tải") { d, _ ->
                SherpaNeuralVoiceManager.cancelVoiceDownload(spec.packKey)
                pendingActivateVoiceId = null
                d.dismiss()
            }
            .create()
        activeVoiceDownloadDialog = dlg
        if (!isFinishing && !isDestroyed) {
            dlg.show()
        }
    }

    override fun onVoiceDownloadProgress(packKey: String, specId: String, percent: Int) {
        if (isFinishing || isDestroyed) return
        if (trackingPackKey == packKey) {
            dialogProgressBar?.progress = percent
            dialogStatusTv?.text = if (percent < 98) {
                "Đang tải mô hình giọng Neural VITS 22kHz: $percent% (Tự giữ tiến độ nếu mạng rớt)"
            } else {
                "Đang xác thực & giải nén bộ âm vị Tiếng Việt Offline..."
            }
        }
        if (percent % 25 == 0 && activeVoiceDownloadDialog?.isShowing != true) {
            binding.paperOverlay.showTransientHudPill("⏳ Tải giọng AI: $percent%")
        }
    }

    override fun onVoiceDownloadFinished(
        packKey: String,
        spec: com.xiaoxin.paperreader.audio.NeuralVoiceSpec,
        success: Boolean,
        errorMsg: String?
    ) {
        if (isFinishing || isDestroyed) return
        if (trackingPackKey == packKey) {
            runCatching { activeVoiceDownloadDialog?.let { if (it.isShowing) it.dismiss() } }
            activeVoiceDownloadDialog = null
            dialogProgressBar = null
            dialogStatusTv = null
        }
        if (success) {
            val targetId = pendingActivateVoiceId?.takeIf {
                SherpaNeuralVoiceManager.findSpec(it)?.packKey == packKey
            } ?: spec.id
            pendingActivateVoiceId = null
            Toast.makeText(
                this,
                "✓ Đã cài xong ${spec.shortBadge} — sẵn sàng nghe Offline trọn đời!",
                Toast.LENGTH_LONG
            ).show()
            activateChosenVoice(targetId, spec.title)
        } else if (!errorMsg.isNullOrBlank()) {
            Toast.makeText(this, errorMsg, Toast.LENGTH_LONG).show()
        }
    }

    private fun activateChosenVoice(voiceId: String, displayLabel: String) {
        settings = settings.copy(ttsVoiceMode = voiceId)
        repository.saveSettings(settings)
        narrator.voiceMode = voiceId
        applySettingsToChrome()
        if (narrator.isPlaying) {
            narrator.seekToSentence(narrator.currentIndex)
        } else {
            narrator.speakSamplePreview(
                "Xin chào! Mình đã sẵn sàng đọc sách cùng bạn với giọng mới."
            )
        }
        binding.paperOverlay.showTransientHudPill("Đã chọn: ${narrator.getShortVoiceLabel()}")
    }

    private fun showSleepTimerDialog() {
        val options = arrayOf(
            "Tắt hẹn giờ ngủ",
            "🌙 Sau 15 phút (Nhỏ dần âm lượng 15s cuối)",
            "🌙 Sau 30 phút",
            "🌙 Sau 45 phút",
            "🌙 Sau 60 phút",
            "📖 Đọc hết chương hiện tại rồi tự dừng"
        )
        AlertDialog.Builder(this)
            .setTitle("🌙 Hẹn Giờ Ngủ Thông Minh")
            .setItems(options) { _, which ->
                mainHandler.removeCallbacks(sleepTimerRunnable)
                narrator.volumeGain = 1.0f
                ambientEngine.setFadeMultiplier(1.0f)
                sleepStopAtChapterEnd = false
                sleepTimerRemainingSec = 0

                when (which) {
                    0 -> binding.btnTtsSleep.text = "🌙 Hẹn ngủ: Tắt"
                    1 -> startSleepCountdown(15 * 60)
                    2 -> startSleepCountdown(30 * 60)
                    3 -> startSleepCountdown(45 * 60)
                    4 -> startSleepCountdown(60 * 60)
                    5 -> {
                        sleepStopAtChapterEnd = true
                        binding.btnTtsSleep.text = "🌙 Hết chương"
                        Toast.makeText(this, "Sẽ tự dừng khi đọc xong chương này", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun startSleepCountdown(seconds: Int) {
        sleepTimerRemainingSec = seconds
        binding.btnTtsSleep.text = "🌙 ${seconds / 60}p"
        mainHandler.postDelayed(sleepTimerRunnable, 1000L)
    }

    private fun showAmbientMixerDialog() {
        val types = AmbientSoundType.entries
        val currentType = AmbientSoundType.fromName(settings.ambientSoundName)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 12)
        }

        val volLabel = TextView(this).apply {
            text = "Âm lượng tiếng nền thư giãn: ${settings.ambientVolume}%"
            textSize = 13.5f
        }
        val volSeek = SeekBar(this).apply {
            max = 100
            progress = settings.ambientVolume
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) {
                        settings = settings.copy(ambientVolume = p)
                        repository.saveSettings(settings)
                        volLabel.text = "Âm lượng tiếng nền thư giãn: $p%"
                        ambientEngine.setVolumePercent(p)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        container.addView(volLabel)
        container.addView(volSeek)

        val labels = types.map { t ->
            val mark = if (t == currentType) "● " else "○ "
            "$mark${t.displayName}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("🌧 Không Gian Âm Thanh Đọc & Nghe Sách")
            .setItems(labels) { _, which ->
                val chosen = types[which]
                settings = settings.copy(ambientSoundName = chosen.name)
                repository.saveSettings(settings)
                syncAmbientEngineFromSettings()
                applySettingsToChrome()
            }
            .setView(container)
            .setPositiveButton("Xong", null)
            .show()
    }

    private fun syncAmbientEngineFromSettings() {
        val type = AmbientSoundType.fromName(settings.ambientSoundName)
        ambientEngine.setSound(type, settings.ambientVolume)
    }

    private fun clearWebSelection() {
        currentSelectedText = ""
        binding.selectionBar.visibility = View.GONE
        binding.webViewReader.evaluateJavascript(
            "window.getSelection && window.getSelection().removeAllRanges();",
            null
        )
    }

    private fun showLookupAndTranslateDialog(selected: String) {
        val wordCount = selected.split(Regex("\\s+")).filter { it.isNotBlank() }.size
        val charCount = selected.length
        val actions = arrayOf(
            "🌐 Dịch sang Tiếng Việt / Anh (Google Translate)",
            "📚 Tra từ điển Wiktionary tiếng Việt",
            "🔎 Tìm kiến thức trên Wikipedia",
            "📋 Sao chép đoạn văn vào bộ nhớ tạm"
        )
        AlertDialog.Builder(this)
            .setTitle("📖 Tra cứu nhanh ($wordCount từ • $charCount ký tự)")
            .setMessage("“${selected.take(240)}${if (selected.length > 240) "..." else ""}”")
            .setItems(actions) { _, which ->
                val encoded = URLEncoder.encode(selected.take(350), "UTF-8")
                when (which) {
                    0 -> openExternalUrl("https://translate.google.com/?sl=auto&tl=vi&text=$encoded&op=translate")
                    1 -> openExternalUrl("https://vi.wiktionary.org/wiki/Special:Search?search=$encoded")
                    2 -> openExternalUrl("https://vi.wikipedia.org/wiki/Special:Search?search=$encoded")
                    3 -> {
                        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("Trích dẫn sách", selected))
                        Toast.makeText(this, "Đã chép vào bộ nhớ tạm", Toast.LENGTH_SHORT).show()
                    }
                }
                clearWebSelection()
            }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }.onFailure {
            Toast.makeText(this, "Không tìm thấy trình duyệt để mở liên kết", Toast.LENGTH_SHORT).show()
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
            BookFormat.PDF, BookFormat.CBZ -> {
                binding.webViewReader.visibility = View.GONE
                binding.pdfSpreadView.visibility = View.VISIBLE
                binding.btnTtsStart.visibility = View.GONE
                binding.tabPdfTools.visibility = View.VISIBLE
                binding.rowFonts.visibility = View.GONE
                binding.rowSizeAndSpacing.visibility = View.GONE
                binding.btnBionicToggle.visibility = View.GONE
                binding.cbJustify.visibility = View.GONE

                binding.pdfSpreadView.paperTheme = settings.theme
                binding.pdfSpreadView.cropMode = settings.pdfCropMode
                binding.pdfSpreadView.contrastBoost = settings.pdfContrastBoost
                binding.pdfSpreadView.mangaRtl = settings.mangaRtl
                binding.pdfSpreadView.edgeGestureEnabled = settings.edgeGestureEnabled
                binding.pdfSpreadView.readingRulerActive = settings.readingRuler

                if (currentBook.format == BookFormat.PDF) {
                    val okPdf = binding.pdfSpreadView.openFile(
                        file = file,
                        initialPage = currentBook.currentPage,
                        twoPages = isEffectiveTwoPageMode()
                    )
                    if (!okPdf) {
                        Toast.makeText(
                            this,
                            "Không thể mở file PDF này (file có mật khẩu bảo vệ hoặc bị lỗi định dạng).",
                            Toast.LENGTH_LONG
                        ).show()
                        finish()
                        return
                    }
                    binding.tvRunningChapter.text = "Tài liệu PDF"
                } else {
                    binding.pdfSpreadView.openCbzFile(
                        file = file,
                        initialPage = currentBook.currentPage,
                        twoPages = isEffectiveTwoPageMode()
                    )
                    if (binding.pdfSpreadView.totalPages <= 0) {
                        Toast.makeText(this, "File truyện tranh CBZ trống hoặc bị lỗi.", Toast.LENGTH_LONG).show()
                        finish()
                        return
                    }
                    binding.tvRunningChapter.text = "Truyện tranh CBZ"
                }

                val stepToc = (binding.pdfSpreadView.totalPages / 15).coerceIn(5, 25)
                tocList = (0 until binding.pdfSpreadView.totalPages step stepToc).map { p ->
                    TocEntry("Trang ${p + 1}", 0, anchor = p.toString())
                }
            }

            BookFormat.EPUB -> {
                binding.pdfSpreadView.visibility = View.GONE
                binding.webViewReader.visibility = View.VISIBLE
                binding.tabPdfTools.visibility = View.GONE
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
                binding.tabPdfTools.visibility = View.GONE
                lifecycleScope.launch {
                    val txt = withContext(Dispatchers.IO) {
                        TxtParser.parse(file, this@ReaderActivity, currentBook.id)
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
        clearWebSelection()

        if (currentBook.format == BookFormat.EPUB) {
            val epub = parsedEpub ?: return
            if (epub.chapters.isEmpty()) {
                Toast.makeText(this, "File EPUB này không có chương nội dung hợp lệ.", Toast.LENGTH_LONG).show()
                finish()
                return
            }
            currentChapterIndex = chapterIndex.coerceIn(0, epub.chapters.lastIndex)
            val chap = epub.chapters[currentChapterIndex]
            binding.tvRunningChapter.text = chap.title
            val encodedRel = chap.relativePathFromRoot.split('/').joinToString("/") { Uri.encode(it) }
            binding.webViewReader.loadUrl("https://book.paperreader.local/$encodedRel")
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

    private fun repaginateCurrentWebChapter(rebuildDom: Boolean = false) {
        val currentBook = book ?: return
        if (isPagedGraphicFormat()) return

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

        val chapterHighlights = repository.getHighlights(currentBook.id)
            .filter { it.chapterIndex == currentChapterIndex }
        val hlArray = JSONArray()
        chapterHighlights.forEach { hl ->
            hlArray.put(
                JSONObject().apply {
                    put("text", hl.selectedText)
                    put("hasNote", hl.noteText.isNotBlank())
                }
            )
        }
        val safeHighlightsJson = JSONObject.quote(hlArray.toString())

        val targetPage = when {
            pendingJumpToLastPage -> -999
            pendingTargetPage >= 0 -> pendingTargetPage
            else -> currentPageInChapter
        }
        val safeAnchor = JSONObject.quote(pendingAnchor)
        pendingJumpToLastPage = false
        pendingTargetPage = -1
        pendingAnchor = ""

        val hlBg = if (theme.isDark) "rgba(185, 162, 78, 0.34)" else "rgba(228, 205, 112, 0.52)"
        val ttsSentBg = if (theme.isDark) "rgba(195, 168, 72, 0.32)" else "rgba(226, 194, 88, 0.44)"

        val js = """
            (function() {
                var vw = window.innerWidth || document.documentElement.clientWidth || 1000;
                var vh = window.innerHeight || document.documentElement.clientHeight || 700;
                var cols = ${if (twoPage) 2 else 1};
                var padX = $padX;
                var padY = $padY;
                var gutter = $gutter;
                var fontStack = $safeFontFamily;
                var enableBionic = ${settings.bionicReading};
                var forceRebuild = $rebuildDom;
                var hlList = JSON.parse($safeHighlightsJson);

                var fontFaceEl = document.getElementById('pr-font-faces');
                if (!fontFaceEl || window.__prFontRev !== $customFontRevision) {
                    window.__prFontRev = $customFontRevision;
                    if (!fontFaceEl) {
                        fontFaceEl = document.createElement('style');
                        fontFaceEl.id = 'pr-font-faces';
                        document.head.appendChild(fontFaceEl);
                    }
                    fontFaceEl.textContent =
                        "@font-face { font-family: 'PR_Literata'; src: url('/__pr_fonts/Literata.ttf') format('truetype'); font-weight: 100 900; font-display: block; }" +
                        "@font-face { font-family: 'PR_Lora'; src: url('/__pr_fonts/Lora.ttf') format('truetype'); font-weight: 100 900; font-display: block; }" +
                        "@font-face { font-family: 'PR_Newsreader'; src: url('/__pr_fonts/Newsreader.ttf') format('truetype'); font-weight: 100 900; font-display: block; }" +
                        "@font-face { font-family: 'PR_Merriweather'; src: url('/__pr_fonts/Merriweather.ttf') format('truetype'); font-weight: 100 900; font-display: block; }" +
                        "@font-face { font-family: 'PR_Spectral'; src: url('/__pr_fonts/Spectral.ttf') format('truetype'); font-weight: 400; font-display: block; }" +
                        "@font-face { font-family: 'PR_Spectral'; src: url('/__pr_fonts/Spectral-Bold.ttf') format('truetype'); font-weight: 600 900; font-display: block; }" +
                        "@font-face { font-family: 'PR_BeVietnam'; src: url('/__pr_fonts/BeVietnamPro.ttf') format('truetype'); font-weight: 400; font-display: block; }" +
                        "@font-face { font-family: 'PR_BeVietnam'; src: url('/__pr_fonts/BeVietnamPro-Bold.ttf') format('truetype'); font-weight: 600 900; font-display: block; }" +
                        "@font-face { font-family: 'PR_CustomFont'; src: url('/__pr_fonts/custom_user_font.ttf?v=$customFontRevision') format('truetype'); font-weight: 100 900; font-display: block; }";
                }

                var rawClipW = Math.max(220, vw - padX * 2);
                var colW = cols === 2 ? Math.floor((rawClipW - gutter) / 2) : rawClipW;
                var clipW = cols === 2 ? (colW * 2 + gutter) : colW;
                var extraX = Math.floor((vw - clipW) / 2);
                var clipH = Math.max(180, vh - padY * 2);
                var stride = cols * (colW + gutter);

                var clip = document.getElementById('pr-eink-clip');
                var scroller = document.getElementById('pr-eink-columns');
                var isFirstWrap = false;
                if (!clip || !scroller) {
                    isFirstWrap = true;
                    clip = document.createElement('div');
                    clip.id = 'pr-eink-clip';
                    scroller = document.createElement('div');
                    scroller.id = 'pr-eink-columns';
                    while (document.body.firstChild) {
                        scroller.appendChild(document.body.firstChild);
                    }
                    clip.appendChild(scroller);
                    document.body.appendChild(clip);
                    window.__prRawHtml = scroller.innerHTML;
                }

                if (!window.__prSelBound) {
                    window.__prSelBound = true;
                    document.addEventListener('selectionchange', function() {
                        var s = (window.getSelection ? window.getSelection().toString() : '').trim();
                        if (window.PaperBridge) {
                            window.PaperBridge.onSelectionChanged(s);
                        }
                    });
                }

                if (isFirstWrap || forceRebuild) {
                    if (!isFirstWrap && typeof window.__prRawHtml === 'string') {
                        scroller.innerHTML = window.__prRawHtml;
                    }
                    if (hlList && hlList.length > 0) {
                        var htmlNow = scroller.innerHTML;
                        for (var i = 0; i < hlList.length; i++) {
                            var snippet = hlList[i].text;
                            if (snippet && snippet.length >= 3) {
                                var badge = hlList[i].hasNote ? ' <sup style="font-size:0.7em;">📝</sup>' : '';
                                var idx = htmlNow.indexOf(snippet);
                                if (idx >= 0) {
                                    htmlNow = htmlNow.substring(0, idx) +
                                        '<mark class="pr-hl">' + snippet + badge + '</mark>' +
                                        htmlNow.substring(idx + snippet.length);
                                }
                            }
                        }
                        scroller.innerHTML = htmlNow;
                    }

                    if (enableBionic) {
                        var walker = document.createTreeWalker(scroller, NodeFilter.SHOW_TEXT, null, false);
                        var textNodes = [];
                        var n;
                        while ((n = walker.nextNode())) {
                            var pTag = n.parentNode ? n.parentNode.nodeName : '';
                            if (pTag !== 'SCRIPT' && pTag !== 'STYLE' && n.nodeValue && n.nodeValue.trim().length > 1) {
                                textNodes.push(n);
                            }
                        }
                        var wordRe = /([\p{L}]{2,})/gu;
                        for (var t = 0; t < textNodes.length; t++) {
                            var tn = textNodes[t];
                            var txt = tn.nodeValue;
                            if (wordRe.test(txt)) {
                                var span = document.createElement('span');
                                span.innerHTML = txt
                                    .replace(/&/g, '&amp;')
                                    .replace(/</g, '&lt;')
                                    .replace(/>/g, '&gt;')
                                    .replace(/([\p{L}]{2,})/gu, function(w) {
                                        var cut = Math.ceil(w.length * 0.45);
                                        return '<b class="pr-bio">' + w.slice(0, cut) + '</b>' + w.slice(cut);
                                    });
                                tn.parentNode.replaceChild(span, tn);
                            }
                        }
                    }
                }

                var styleEl = document.getElementById('pr-eink-style');
                if (!styleEl) {
                    styleEl = document.createElement('style');
                    styleEl.id = 'pr-eink-style';
                    document.head.appendChild(styleEl);
                }

                var boldWeight = Math.min(800, ${settings.fontWeight} + 250);

                styleEl.textContent =
                    'html, body { margin: 0 !important; padding: 0 !important; width: ' + vw + 'px !important; height: ' + vh + 'px !important; overflow: hidden !important; background: ${theme.paperHex} !important; color: ${theme.inkHex} !important; -webkit-text-size-adjust: none !important; }' +
                    '#pr-eink-clip { position: fixed !important; left: ' + extraX + 'px !important; top: ' + padY + 'px !important; width: ' + clipW + 'px !important; height: ' + clipH + 'px !important; overflow: hidden !important; background: ${theme.paperHex} !important; }' +
                    '#pr-eink-columns { height: ' + clipH + 'px !important; column-width: ' + colW + 'px !important; column-gap: ' + gutter + 'px !important; column-fill: auto !important; font-family: ' + fontStack + ' !important; font-size: ${settings.fontSizeSp}px !important; font-weight: ${settings.fontWeight} !important; font-kerning: normal !important; font-variant-ligatures: common-ligatures !important; text-rendering: optimizeLegibility !important; -webkit-font-smoothing: antialiased !important; line-height: ${settings.lineHeight} !important; text-align: $alignCss !important; color: ${theme.inkHex} !important; transition: none !important; will-change: transform; }' +
                    '#pr-eink-columns * { background-color: transparent !important; color: inherit !important; max-width: 100% !important; }' +
                    '#pr-eink-columns mark.pr-hl { background-color: $hlBg !important; border-bottom: 1.5px solid ${theme.inkHex} !important; padding: 0 2px; }' +
                    '#pr-eink-columns span.pr-tts-active { background-color: $ttsSentBg !important; border-radius: 3px; padding: 1px 0; }' +
                    '#pr-eink-columns span.pr-tts-word { font-weight: ' + boldWeight + ' !important; border-bottom: 2px solid ${theme.inkHex} !important; }' +
                    '#pr-eink-columns b.pr-bio { font-weight: ' + boldWeight + ' !important; }' +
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

                if (document.fonts && document.fonts.ready) {
                    document.fonts.ready.then(function() {
                        window.__prRecalcAndGo($targetPage, $safeAnchor);
                    });
                } else {
                    requestAnimationFrame(function() {
                        window.__prRecalcAndGo($targetPage, $safeAnchor);
                    });
                }
            })();
        """.trimIndent()

        binding.webViewReader.evaluateJavascript(js, null)
    }

    inner class PaginationBridge {
        @JavascriptInterface
        fun onPaginationUpdated(page: Int, totalPages: Int) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                currentPageInChapter = page.coerceAtLeast(0)
                totalPagesInChapter = totalPages.coerceAtLeast(1)
                updateRunningLabelsAndScrubber()
                persistProgressNow()
            }
        }

        @JavascriptInterface
        fun onSelectionChanged(selected: String) {
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                currentSelectedText = selected.trim()
                binding.selectionBar.visibility =
                    if (currentSelectedText.length >= 2) View.VISIBLE else View.GONE
            }
        }
    }

    private fun turnNextPage() {
        hideHud()
        autoTurnElapsedMs = 0L
        if (isPagedGraphicFormat()) {
            binding.pdfSpreadView.nextSpread()
            return
        }

        if (currentPageInChapter + 1 < totalPagesInChapter) {
            sessionPagesTurned++
            val next = currentPageInChapter + 1
            binding.webViewReader.evaluateJavascript("window.__prGoToPage && window.__prGoToPage($next);", null)
            maybeTriggerEinkRefresh()
        } else {
            val maxChap = totalChapterCount() - 1
            if (currentChapterIndex < maxChap) {
                sessionPagesTurned++
                openWebChapter(currentChapterIndex + 1, targetPage = 0)
                maybeTriggerEinkRefresh()
            } else {
                Toast.makeText(this, "Đã tới trang cuối sách", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun turnPrevPage() {
        hideHud()
        autoTurnElapsedMs = 0L
        if (isPagedGraphicFormat()) {
            binding.pdfSpreadView.prevSpread()
            return
        }

        if (currentPageInChapter > 0) {
            sessionPagesTurned++
            val prev = currentPageInChapter - 1
            binding.webViewReader.evaluateJavascript("window.__prGoToPage && window.__prGoToPage($prev);", null)
            maybeTriggerEinkRefresh()
        } else if (currentChapterIndex > 0) {
            sessionPagesTurned++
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
        if (isPagedGraphicFormat()) {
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
        binding.paperOverlay.bookProgressRatio = pct / 100f

        when (settings.footerMode) {
            FooterInfoMode.MINIMAL -> {
                binding.tvRunningPageInfo.text = "$pct%"
            }
            FooterInfoMode.TIME_LEFT_KINDLE -> {
                val pagesRemainingChap = (totalPagesInChapter - 1 - currentPageInChapter).coerceAtLeast(0)
                val minChap = (pagesRemainingChap * (if (twoPage) 1.1f else 0.65f)).roundToInt().coerceAtLeast(1)
                val totalWords = book?.wordCountEstimate ?: 6000
                val minBook = (((100 - pct) / 100f) * (totalWords / 220f)).roundToInt().coerceAtLeast(1)
                binding.tvRunningPageInfo.text = if (isPagedGraphicFormat()) {
                    "Còn khoảng $minBook phút hết tài liệu  •  $pct%"
                } else {
                    "Còn ~$minChap phút hết chương  •  ~$minBook phút hết sách  •  $pct%"
                }
            }
            FooterInfoMode.PAGE_AND_CHAPTER -> {
                if (isPagedGraphicFormat()) {
                    val rightText = if (twoPage && currentPageInChapter + 1 < totalPagesInChapter) {
                        "${currentPageInChapter + 1}–${currentPageInChapter + 2}"
                    } else {
                        "${currentPageInChapter + 1}"
                    }
                    binding.tvRunningPageInfo.text = "Trang $rightText / $totalPagesInChapter  •  $pct%"
                } else {
                    val chTotal = totalChapterCount()
                    binding.tvRunningPageInfo.text =
                        "Trang ${currentPageInChapter + 1} / $totalPagesInChapter  •  Chương ${currentChapterIndex + 1}/$chTotal  •  $pct%"
                }
            }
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

    private fun restartAutoTurnTimer() {
        mainHandler.removeCallbacks(autoTurnTickRunnable)
        autoTurnElapsedMs = 0L
        if (settings.autoTurnSeconds > 0 && binding.hudContainer.visibility != View.VISIBLE) {
            mainHandler.postDelayed(autoTurnTickRunnable, 250L)
        } else {
            binding.paperOverlay.autoTurnProgressRatio = 0f
        }
    }

    private fun toggleHud() {
        if (binding.hudContainer.visibility == View.VISIBLE) hideHud() else showHud()
    }

    private fun showHud() {
        updateRunningLabelsAndScrubber()
        binding.hudContainer.visibility = View.VISIBLE
        restartAutoTurnTimer()
    }

    private fun hideHud() {
        binding.hudContainer.visibility = View.GONE
        enterImmersiveReaderMode()
        restartAutoTurnTimer()
    }

    private fun setupHudControls() {
        binding.btnBack.setOnClickListener { finish() }
        binding.hudDismissArea.setOnClickListener { hideHud() }

        binding.runningFooter.setOnClickListener {
            val modes = FooterInfoMode.entries
            val next = modes[(modes.indexOf(settings.footerMode) + 1) % modes.size]
            settings = settings.copy(footerModeName = next.name)
            repository.saveSettings(settings)
            updateRunningLabelsAndScrubber()
            binding.paperOverlay.showTransientHudPill("Chân trang: ${next.displayName}")
        }

        binding.btnAmbientHud.setOnClickListener { showAmbientMixerDialog() }

        binding.btnTtsStart.setOnClickListener {
            if (binding.ttsMiniBar.visibility == View.VISIBLE) {
                closeAudiobookStudio()
            } else {
                startChapterAudiobook(fromCurrentPage = true)
            }
        }

        binding.btnSpreadToggle.setOnClickListener {
            val modes = SpreadMode.entries
            val next = modes[(modes.indexOf(settings.spreadMode) + 1) % modes.size]
            settings = settings.copy(spreadModeName = next.name)
            repository.saveSettings(settings)
            applySettingsToChrome()
            if (isPagedGraphicFormat()) {
                binding.pdfSpreadView.twoPageMode = isEffectiveTwoPageMode()
            } else {
                repaginateCurrentWebChapter(rebuildDom = false)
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

        binding.btnToc.setOnClickListener { showTocBookmarksAndNotesDialog() }

        binding.btnPrevChapter.setOnClickListener {
            if (isPagedGraphicFormat()) {
                binding.pdfSpreadView.jumpToPage((currentPageInChapter - 10).coerceAtLeast(0))
            } else if (currentChapterIndex > 0) {
                openWebChapter(currentChapterIndex - 1, targetPage = 0)
            }
        }

        binding.btnNextChapter.setOnClickListener {
            if (isPagedGraphicFormat()) {
                binding.pdfSpreadView.jumpToPage((currentPageInChapter + 10).coerceAtMost(totalPagesInChapter - 1))
            } else if (currentChapterIndex + 1 < totalChapterCount()) {
                openWebChapter(currentChapterIndex + 1, targetPage = 0)
            }
        }

        binding.seekPage.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    if (isPagedGraphicFormat()) {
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

        binding.tabPaperInk.setOnClickListener {
            activeTabIndex = 0
            applySettingsToChrome()
        }
        binding.tabTypography.setOnClickListener {
            activeTabIndex = 1
            applySettingsToChrome()
        }
        binding.tabPdfTools.setOnClickListener {
            activeTabIndex = 2
            applySettingsToChrome()
        }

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
                if (isPagedGraphicFormat()) {
                    binding.pdfSpreadView.paperTheme = pTheme
                } else {
                    repaginateCurrentWebChapter(rebuildDom = false)
                }
            }
        }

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

        val fontMap = listOf(
            binding.btnFontLiterata to ReaderFont.LITERATA,
            binding.btnFontLora to ReaderFont.LORA,
            binding.btnFontNewsreader to ReaderFont.NEWSREADER,
            binding.btnFontMerriweather to ReaderFont.MERRIWEATHER,
            binding.btnFontSpectral to ReaderFont.SPECTRAL,
            binding.btnFontBeVietnam to ReaderFont.BE_VIETNAM
        )
        for ((btn, rFont) in fontMap) {
            btn.setOnClickListener {
                settings = settings.copy(fontName = rFont.name)
                repository.saveSettings(settings)
                applySettingsToChrome()
                repaginateCurrentWebChapter(rebuildDom = false)
            }
        }

        binding.btnFontCustom.setOnClickListener {
            val existingCustom = repository.getCustomFontFile()
            if (existingCustom != null && settings.font != ReaderFont.CUSTOM_TTF) {
                settings = settings.copy(fontName = ReaderFont.CUSTOM_TTF.name)
                repository.saveSettings(settings)
                applySettingsToChrome()
                repaginateCurrentWebChapter(rebuildDom = false)
            } else {
                importFontLauncher.launch(
                    arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream", "*/*")
                )
            }
        }
        binding.btnFontCustom.setOnLongClickListener {
            importFontLauncher.launch(
                arrayOf("font/ttf", "font/otf", "application/x-font-ttf", "application/octet-stream", "*/*")
            )
            true
        }

        binding.btnFontMinus.setOnClickListener {
            val newSize = (settings.fontSizeSp - 2).coerceIn(14, 38)
            settings = settings.copy(fontSizeSp = newSize)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter(rebuildDom = false)
        }
        binding.btnFontPlus.setOnClickListener {
            val newSize = (settings.fontSizeSp + 2).coerceIn(14, 38)
            settings = settings.copy(fontSizeSp = newSize)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter(rebuildDom = false)
        }

        binding.btnWeightCycle.setOnClickListener {
            val nextW = when (settings.fontWeight) {
                400 -> 500
                500 -> 600
                else -> 400
            }
            settings = settings.copy(fontWeight = nextW)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter(rebuildDom = false)
        }

        binding.btnLineMinus.setOnClickListener {
            val nl = ((settings.lineHeight - 0.12f) * 100).roundToInt() / 100f
            settings = settings.copy(lineHeight = nl.coerceIn(1.30f, 2.25f))
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter(rebuildDom = false)
        }
        binding.btnLinePlus.setOnClickListener {
            val nl = ((settings.lineHeight + 0.12f) * 100).roundToInt() / 100f
            settings = settings.copy(lineHeight = nl.coerceIn(1.30f, 2.25f))
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter(rebuildDom = false)
        }

        binding.btnMarginCycle.setOnClickListener {
            val nextMargin = (settings.marginLevel % 3) + 1
            settings = settings.copy(marginLevel = nextMargin)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter(rebuildDom = false)
        }

        binding.btnBionicToggle.setOnClickListener {
            val next = !settings.bionicReading
            settings = settings.copy(bionicReading = next)
            repository.saveSettings(settings)
            applySettingsToChrome()
            repaginateCurrentWebChapter(rebuildDom = true)
        }

        binding.btnRulerToggle.setOnClickListener {
            val next = !settings.readingRuler
            settings = settings.copy(readingRuler = next)
            repository.saveSettings(settings)
            binding.pdfSpreadView.readingRulerActive = next
            applySettingsToChrome()
            if (next) {
                Toast.makeText(
                    this,
                    "Đã bật Thước dẫn dòng — vuốt dọc giữa trang để kéo thước",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        binding.btnAutoTurnCycle.setOnClickListener {
            val intervals = intArrayOf(0, 15, 25, 40, 60)
            val idx = intervals.indexOfFirst { it == settings.autoTurnSeconds }
            val nextSec = intervals[(idx + 1) % intervals.size]
            settings = settings.copy(autoTurnSeconds = nextSec)
            repository.saveSettings(settings)
            applySettingsToChrome()
            restartAutoTurnTimer()
        }

        binding.cbJustify.isChecked = settings.justifyText
        binding.cbJustify.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(justifyText = isChecked)
            repository.saveSettings(settings)
            repaginateCurrentWebChapter(rebuildDom = false)
        }

        binding.cbVolumeTurn.isChecked = settings.volumeKeyTurn
        binding.cbVolumeTurn.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(volumeKeyTurn = isChecked)
            repository.saveSettings(settings)
        }

        binding.cbEdgeGesture.isChecked = settings.edgeGestureEnabled
        binding.cbEdgeGesture.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(edgeGestureEnabled = isChecked)
            repository.saveSettings(settings)
            binding.pdfSpreadView.edgeGestureEnabled = isChecked
        }

        binding.btnPdfCropCycle.setOnClickListener {
            val modes = PdfCropMode.entries
            val next = modes[(modes.indexOf(settings.pdfCropMode) + 1) % modes.size]
            settings = settings.copy(pdfCropModeName = next.name)
            repository.saveSettings(settings)
            binding.pdfSpreadView.cropMode = next
            applySettingsToChrome()
        }

        binding.seekPdfContrast.progress = ((settings.pdfContrastBoost - 1.0f) * 100f).roundToInt().coerceIn(0, 80)
        binding.seekPdfContrast.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val boost = 1.0f + (progress / 100f)
                    settings = settings.copy(pdfContrastBoost = boost)
                    repository.saveSettings(settings)
                    binding.pdfSpreadView.contrastBoost = boost
                    binding.tvContrastLabel.text =
                        "Độ đậm mực scan (Boox Contrast): ${(boost * 100).roundToInt()}%"
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })

        binding.cbMangaRtl.isChecked = settings.mangaRtl
        binding.cbMangaRtl.setOnCheckedChangeListener { _, isChecked ->
            settings = settings.copy(mangaRtl = isChecked)
            repository.saveSettings(settings)
            binding.pdfSpreadView.mangaRtl = isChecked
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

        binding.selectionBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 8f
            setColor(theme.surfaceColor)
            setStroke(2, theme.inkColor)
        }
        binding.ttsMiniBar.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 10f
            setColor(theme.surfaceColor)
            setStroke(2, theme.inkColor)
        }

        binding.tvTtsStatus.setTextColor(theme.inkColor)
        binding.tvTtsLiveQuote.setTextColor(theme.mutedColor)
        binding.btnTtsStop.setTextColor(theme.inkColor)
        binding.btnSelClose.setTextColor(theme.inkColor)

        val ambientType = AmbientSoundType.fromName(settings.ambientSoundName)
        binding.btnAmbientHud.text = ambientType.shortLabel
        binding.btnTtsAmbient.text = ambientType.shortLabel
        binding.btnTtsVoice.text = narrator.getShortVoiceLabel()
        binding.btnTtsSpeed.text = "⚡ ${settings.ttsSpeed}x"
        binding.btnTtsPitch.text = when {
            settings.ttsPitch < 0.94f -> "🎼 Trầm ấm"
            settings.ttsPitch > 1.05f -> "🎼 Thanh sáng"
            else -> "🎼 Tự nhiên"
        }
        binding.btnTtsTone.text = settings.voiceTone.shortLabel

        listOf(
            binding.btnSelHighlight,
            binding.btnSelNote,
            binding.btnSelLookup,
            binding.btnSelSpeak,
            binding.btnTtsSleep,
            binding.btnTtsCollapse,
            binding.btnTtsPrevSent,
            binding.btnTtsNextSent,
            binding.btnTtsVoice,
            binding.btnTtsSpeed,
            binding.btnTtsPitch,
            binding.btnTtsTone
        ).forEach { styleOutline(it, theme) }

        if (ambientType != AmbientSoundType.OFF) {
            styleSolid(binding.btnAmbientHud, theme)
            styleSolid(binding.btnTtsAmbient, theme)
        } else {
            styleOutline(binding.btnAmbientHud, theme)
            styleOutline(binding.btnTtsAmbient, theme)
        }
        styleSolid(binding.btnTtsPlayPause, theme)

        binding.tvRunningBookTitle.setTextColor(theme.mutedColor)
        binding.tvRunningChapter.setTextColor(theme.mutedColor)
        binding.tvRunningPageInfo.setTextColor(theme.mutedColor)
        binding.tvRunningClockBattery.setTextColor(theme.mutedColor)
        binding.tvHudTitle.setTextColor(theme.inkColor)

        binding.paperOverlay.isDarkPaper = theme.isDark
        binding.paperOverlay.grainIntensity = settings.grainIntensity
        binding.paperOverlay.warmLightIntensity = settings.warmLightIntensity
        binding.paperOverlay.showTwoPageSpine = isEffectiveTwoPageMode()
        binding.paperOverlay.showReadingRuler = settings.readingRuler
        binding.paperOverlay.rulerYRatio = settings.rulerYRatio
        applyWindowBrightness(settings.screenBrightness)

        binding.btnSpreadToggle.text = settings.spreadMode.displayName
        binding.tvGrainLabel.text = "Vân nhám hạt giấy: ${settings.grainIntensity}%"
        binding.tvGrainLabel.setTextColor(theme.inkColor)
        binding.tvWarmLabel.text = "Đèn vàng ấm (ComfortLight): ${settings.warmLightIntensity}%"
        binding.tvWarmLabel.setTextColor(theme.inkColor)
        binding.tvBrightnessLabel.text = if (settings.screenBrightness < 0) {
            "Độ sáng đèn nền (hoặc vuốt mép trái): Theo máy"
        } else {
            "Độ sáng đèn nền: ${settings.screenBrightness}%"
        }
        binding.tvBrightnessLabel.setTextColor(theme.inkColor)

        binding.btnRefreshMode.text = settings.einkRefresh.displayName
        binding.tvFontSizeVal.text = "Cỡ ${settings.fontSizeSp}"
        binding.tvFontSizeVal.setTextColor(theme.inkColor)

        val weightName = when (settings.fontWeight) {
            500 -> "Đậm vừa"
            600 -> "Đậm rõ"
            else -> "Thường"
        }
        binding.btnWeightCycle.text = "Mực: $weightName"

        binding.tvLineHeightVal.text = String.format(Locale.US, "Dòng %.1f", settings.lineHeight)
        binding.tvLineHeightVal.setTextColor(theme.inkColor)

        val marginName = when (settings.marginLevel) {
            1 -> "Hẹp"
            3 -> "Rộng"
            else -> "Vừa"
        }
        binding.btnMarginCycle.text = "Lề: $marginName"

        binding.btnFontCustom.text = if (settings.customFontLabel.isNotBlank()) {
            "Font riêng: ${settings.customFontLabel}"
        } else {
            "+ Nạp font .TTF riêng"
        }

        binding.btnBionicToggle.text =
            if (settings.bionicReading) "⚡ Đọc nhanh Bionic: BẬT" else "⚡ Đọc nhanh Bionic: Tắt"
        binding.btnRulerToggle.text =
            if (settings.readingRuler) "📏 Thước dẫn dòng: BẬT" else "📏 Thước dẫn dòng: Tắt"
        binding.btnAutoTurnCycle.text = if (settings.autoTurnSeconds == 0) {
            "⏱ Tự lật rảnh tay: Tắt"
        } else {
            "⏱ Tự lật: ${settings.autoTurnSeconds} giây"
        }

        binding.btnPdfCropCycle.text = "✂ Cắt lề: ${settings.pdfCropMode.displayName}"
        binding.tvContrastLabel.text =
            "Độ đậm mực scan (Boox Contrast): ${(settings.pdfContrastBoost * 100).roundToInt()}%"
        binding.tvContrastLabel.setTextColor(theme.inkColor)
        binding.cbMangaRtl.setTextColor(theme.inkColor)

        binding.cbJustify.setTextColor(theme.inkColor)
        binding.cbVolumeTurn.setTextColor(theme.inkColor)
        binding.cbEdgeGesture.setTextColor(theme.inkColor)

        binding.panelPaperInk.visibility = if (activeTabIndex == 0) View.VISIBLE else View.GONE
        binding.panelTypography.visibility = if (activeTabIndex == 1) View.VISIBLE else View.GONE
        binding.panelPdfTools.visibility = if (activeTabIndex == 2) View.VISIBLE else View.GONE

        val outlineButtons = listOf(
            binding.btnBack,
            binding.btnTtsStart,
            binding.btnSpreadToggle,
            binding.btnBookmark,
            binding.btnPrevChapter,
            binding.btnNextChapter,
            binding.btnRefreshMode,
            binding.btnFontMinus,
            binding.btnFontPlus,
            binding.btnWeightCycle,
            binding.btnLineMinus,
            binding.btnLinePlus,
            binding.btnMarginCycle,
            binding.btnPdfCropCycle
        )
        outlineButtons.forEach { styleOutline(it, theme) }
        styleSolid(binding.btnToc, theme)

        if (settings.bionicReading) styleSolid(binding.btnBionicToggle, theme) else styleOutline(binding.btnBionicToggle, theme)
        if (settings.readingRuler) styleSolid(binding.btnRulerToggle, theme) else styleOutline(binding.btnRulerToggle, theme)
        if (settings.autoTurnSeconds > 0) styleSolid(binding.btnAutoTurnCycle, theme) else styleOutline(binding.btnAutoTurnCycle, theme)

        if (activeTabIndex == 0) styleSolid(binding.tabPaperInk, theme) else styleOutline(binding.tabPaperInk, theme)
        if (activeTabIndex == 1) styleSolid(binding.tabTypography, theme) else styleOutline(binding.tabTypography, theme)
        if (activeTabIndex == 2) styleSolid(binding.tabPdfTools, theme) else styleOutline(binding.tabPdfTools, theme)

        val fontPairs = listOf(
            binding.btnFontLiterata to ReaderFont.LITERATA,
            binding.btnFontLora to ReaderFont.LORA,
            binding.btnFontNewsreader to ReaderFont.NEWSREADER,
            binding.btnFontMerriweather to ReaderFont.MERRIWEATHER,
            binding.btnFontSpectral to ReaderFont.SPECTRAL,
            binding.btnFontBeVietnam to ReaderFont.BE_VIETNAM,
            binding.btnFontCustom to ReaderFont.CUSTOM_TTF
        )
        for ((tv, rf) in fontPairs) {
            if (settings.font == rf) styleSolid(tv, theme) else styleOutline(tv, theme)
        }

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

    private fun showTocBookmarksAndNotesDialog() {
        val currentBook = book ?: return
        val bookmarks = repository.getBookmarks(currentBook.id)
        val highlights = repository.getHighlights(currentBook.id)

        val topChoices = arrayOf(
            "📖 Mục lục chương (${tocList.size})",
            "🖍 Đoạn tô sáng & Ghi chú (${highlights.size})",
            "★ Trang đã đánh dấu (${bookmarks.size})"
        )

        AlertDialog.Builder(this)
            .setTitle(currentBook.title)
            .setItems(topChoices) { _, which ->
                when (which) {
                    0 -> showChapterListDialog()
                    1 -> showHighlightsDialog()
                    2 -> showBookmarkListDialog()
                }
            }
            .show()
    }

    private fun showChapterListDialog() {
        if (tocList.isEmpty()) {
            Toast.makeText(this, "Sách chưa có mục lục", Toast.LENGTH_SHORT).show()
            return
        }
        val titles = tocList.map { entry ->
            val prefix = if (entry.chapterIndex == currentChapterIndex && !isPagedGraphicFormat()) "▸ " else "   "
            "$prefix${entry.title}"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("📖 Mục lục")
            .setItems(titles) { _, idx ->
                val selected = tocList[idx]
                hideHud()
                if (isPagedGraphicFormat()) {
                    val pageIdx = selected.anchor.toIntOrNull() ?: 0
                    binding.pdfSpreadView.jumpToPage(pageIdx)
                } else {
                    openWebChapter(selected.chapterIndex, targetPage = 0, anchor = selected.anchor)
                }
                maybeTriggerEinkRefresh()
            }
            .show()
    }

    private fun showHighlightsDialog() {
        val currentBook = book ?: return
        val highlights = repository.getHighlights(currentBook.id)
        if (highlights.isEmpty()) {
            Toast.makeText(
                this,
                "Chưa có đoạn tô sáng nào. Hãy nhấn giữ chọn chữ trên trang sách để tô sáng hoặc ghi chú!",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val labels = highlights.map { h ->
            val notePart = if (h.noteText.isNotBlank()) "\n   📝 ${h.noteText}" else ""
            "“${h.selectedText.take(90)}${if (h.selectedText.length > 90) "..." else ""}”$notePart"
        }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("🖍 Đoạn tô sáng & Ghi chú")
            .setItems(labels) { _, idx ->
                val h = highlights[idx]
                AlertDialog.Builder(this)
                    .setTitle("Chi tiết trích dẫn")
                    .setMessage(
                        "“${h.selectedText}”" +
                            if (h.noteText.isNotBlank()) "\n\n📝 Ghi chú: ${h.noteText}" else ""
                    )
                    .setPositiveButton("Đi tới trang này") { _, _ ->
                        hideHud()
                        openWebChapter(h.chapterIndex, targetPage = h.pageIndex)
                    }
                    .setNeutralButton("Xóa trích dẫn") { _, _ ->
                        repository.deleteHighlight(h.id)
                        repaginateCurrentWebChapter(rebuildDom = true)
                    }
                    .setNegativeButton("Đóng", null)
                    .show()
            }
            .setNeutralButton("Xuất tất cả") { _, _ ->
                val exportText = highlights.joinToString("\n\n──────────\n\n") { h ->
                    val np = if (h.noteText.isNotBlank()) "\n📝 Ghi chú: ${h.noteText}" else ""
                    "“${h.selectedText}”$np"
                }
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, "Ghi chú sách: ${currentBook.title}")
                    putExtra(Intent.EXTRA_TEXT, exportText)
                }
                startActivity(Intent.createChooser(share, "Chia sẻ ghi chú sách"))
            }
            .setNegativeButton("Đóng", null)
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
            .setTitle("★ Trang đã đánh dấu")
            .setItems(labels) { _, idx ->
                val bm = bookmarks[idx]
                hideHud()
                if (isPagedGraphicFormat()) {
                    binding.pdfSpreadView.jumpToPage(bm.pageIndex)
                } else {
                    openWebChapter(bm.chapterIndex, targetPage = bm.pageIndex)
                }
                maybeTriggerEinkRefresh()
            }
            .show()
    }
}
