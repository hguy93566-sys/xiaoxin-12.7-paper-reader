package com.xiaoxin.paperreader.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.LruCache
import com.xiaoxin.paperreader.model.VoiceTonePreset
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class VoiceOption(
    val id: String,
    val label: String,
    val subtitle: String,
    val isNetwork: Boolean,
    val isNeuralPack: Boolean = false,
    val isInstalled: Boolean = true,
    val approxMb: Int = 0
)

class ModernNarratorEngine(
    private val context: Context,
    private val listener: Listener
) {

    interface Listener {
        fun onSentenceStarted(index: Int, total: Int, sentence: String)
        fun onWordRangeProgress(sentenceIndex: Int, charStart: Int, charEnd: Int)
        fun onChapterCompleted()
        fun onPlaybackStateChanged(isPlaying: Boolean)
        fun onError(message: String)
    }

    companion object {
        const val VOICE_CLOUD_VI = "CLOUD_VI"
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
    }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val fetchExecutor = Executors.newFixedThreadPool(2)
    private val neuralSynthExecutor = Executors.newSingleThreadExecutor()
    private val audioStreamExecutor = Executors.newSingleThreadExecutor()

    private fun safeSubmit(exec: java.util.concurrent.ExecutorService, task: () -> Unit) {
        if (!exec.isShutdown) {
            runCatching { exec.execute(task) }
        }
    }
    private val cacheDir = File(appContext.cacheDir, "tts_cloud_mp3").apply { mkdirs() }
    private val playbackGen = AtomicInteger(0)

    // Keep next 5 synthesized neural sentences in RAM for 0ms gapless transitions
    private val neuralPcmCache = LruCache<String, SynthesizedPcm>(5)

    private var systemTts: TextToSpeech? = null
    private var isSystemTtsReady = false
    private var mediaPlayer: MediaPlayer? = null

    @Volatile
    private var activeAudioTrack: AudioTrack? = null

    var voiceMode: String = VOICE_CLOUD_VI
    var voiceTone: VoiceTonePreset = VoiceTonePreset.NATURAL
    var speed: Float = 1.0f
    var pitch: Float = 1.0f
    var volumeGain: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.05f, 1.0f)
            runCatching { mediaPlayer?.setVolume(field, field) }
            runCatching { activeAudioTrack?.setVolume(field) }
        }

    var sentences: List<String> = emptyList()
        private set
    var currentIndex: Int = 0
        private set
    var isPlaying: Boolean = false
        private set

    init {
        initGoogleOrSystemTts()
        pruneDiskMp3CacheAsync()
    }

    /**
     * Explicitly bind to Speech Services by Google (com.google.android.tts) first
     * so Lenovo ZUI doesn't misroute TTS to googlequicksearchbox!
     */
    private fun initGoogleOrSystemTts() {
        systemTts = TextToSpeech(appContext, { status ->
            if (status == TextToSpeech.SUCCESS) {
                configureSystemTtsLanguage()
            } else {
                // Fallback to system default engine if Google TTS isn't enabled
                systemTts = TextToSpeech(appContext) { fallbackStatus ->
                    if (fallbackStatus == TextToSpeech.SUCCESS) {
                        configureSystemTtsLanguage()
                    }
                }
            }
        }, GOOGLE_TTS_PACKAGE)
    }

    private fun configureSystemTtsLanguage() {
        val res = systemTts?.setLanguage(Locale("vi", "VN"))
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            systemTts?.language = Locale.getDefault()
        }
        isSystemTtsReady = true
        attachSystemListener()
    }

    fun getAvailableVoices(): List<VoiceOption> {
        val list = ArrayList<VoiceOption>(26)

        // 1. Curated Studio Neural AI Voices (Sherpa-ONNX VITS 100% Offline after 1-tap download)
        for (spec in SherpaNeuralVoiceManager.VOICE_CATALOG) {
            val installed = SherpaNeuralVoiceManager.isPackInstalled(appContext, spec)
            val dlPct = SherpaNeuralVoiceManager.getActiveDownloadPercent(spec.packKey)
            val statusBadge = when {
                installed -> "✓ Đã tải Offline"
                dlPct != null -> "⏳ Đang tải ngầm $dlPct%"
                else -> "⬇ Tải 1 chạm ~${spec.approxMb}MB"
            }
            list.add(
                VoiceOption(
                    id = spec.id,
                    label = "${spec.title} [$statusBadge]",
                    subtitle = spec.subtitle,
                    isNetwork = false,
                    isNeuralPack = true,
                    isInstalled = installed,
                    approxMb = spec.approxMb
                )
            )
        }

        // 2. Fast Cloud AI Vietnamese Voice (0MB download, 3-sentence prefetch)
        list.add(
            VoiceOption(
                id = VOICE_CLOUD_VI,
                label = "🌐 Google Cloud AI Tiếng Việt [Dùng ngay • Ngắt nghỉ mượt]",
                subtitle = "Tự tải trước 3 câu tiếp theo • Tự chuyển sang Offline khi mất mạng",
                isNetwork = true,
                isNeuralPack = false,
                isInstalled = true
            )
        )

        // 3. Google WaveNet / Neural2 & On-Device Vietnamese Voices from com.google.android.tts
        if (isSystemTtsReady) {
            val viVoices = runCatching {
                systemTts?.voices?.filter { v ->
                    v.locale.language.equals("vi", ignoreCase = true)
                }?.sortedWith(
                    compareBy<Voice> { it.isNetworkConnectionRequired }
                        .thenByDescending { it.quality }
                        .thenBy { it.name }
                ) ?: emptyList()
            }.getOrDefault(emptyList())

            viVoices.forEachIndexed { idx, v ->
                val friendlyName = describeGoogleVietnameseVoice(v, idx)
                val modeDesc = if (v.isNetworkConnectionRequired) {
                    "Google WaveNet Trực Tuyến • Dùng ngay 0MB"
                } else {
                    "Google Neural Sẵn Trên Máy • Nghe Offline 0MB"
                }
                list.add(
                    VoiceOption(
                        id = v.name,
                        label = friendlyName,
                        subtitle = modeDesc,
                        isNetwork = v.isNetworkConnectionRequired,
                        isInstalled = true
                    )
                )
            }
        }

        if (list.none { !it.isNeuralPack && it.id != VOICE_CLOUD_VI }) {
            list.add(
                VoiceOption(
                    id = "SYSTEM_DEFAULT",
                    label = "📱 Giọng Đọc Mặc Định Trên Máy [Offline 0MB]",
                    subtitle = "Sử dụng bộ tổng hợp tiếng Việt tích hợp sẵn của Android",
                    isNetwork = false,
                    isInstalled = true
                )
            )
        }

        return list
    }

    private fun describeGoogleVietnameseVoice(v: Voice, idx: Int): String {
        val lower = v.name.lowercase(Locale.ROOT)
        val tag = if (v.isNetworkConnectionRequired) "WaveNet Online" else "Neural Offline Máy"
        return when {
            lower.contains("gft") -> "🎙 Google — Nữ Miền Bắc Tự Nhiên [$tag]"
            lower.contains("vie") -> "🎙 Google — Nam Miền Bắc Trầm Ấm [$tag]"
            lower.contains("vic") -> "🎙 Google — Nữ Miền Nam Dịu Dàng [$tag]"
            lower.contains("vid") -> "🎙 Google — Nam Miền Nam Truyền Cảm [$tag]"
            lower.contains("language") -> "🎙 Google — Giọng Chuẩn Tiếng Việt [$tag]"
            else -> "🎙 Google Tiếng Việt #${idx + 1} [$tag]"
        }
    }

    fun getShortVoiceLabel(): String {
        SherpaNeuralVoiceManager.findSpec(voiceMode)?.let { return it.shortBadge }
        if (voiceMode == VOICE_CLOUD_VI) return "🎙 Cloud AI Việt"
        val lower = voiceMode.lowercase(Locale.ROOT)
        return when {
            lower.contains("gft") -> "🎙 Nữ Bắc GG"
            lower.contains("vie") -> "🎙 Nam Bắc GG"
            lower.contains("vic") -> "🎙 Nữ Nam GG"
            lower.contains("vid") -> "🎙 Nam Nam GG"
            else -> "🎙 Giọng Máy"
        }
    }

    fun speakSamplePreview(sampleText: String) {
        val previewLine = sampleText.ifBlank {
            "Xin chào! Đây là giọng đọc sách truyền cảm trên máy Xiaoxin mười hai chấm bảy Pro của bạn."
        }
        val wasPlaying = isPlaying
        if (wasPlaying) pause()
        val gen = playbackGen.incrementAndGet()

        val spec = SherpaNeuralVoiceManager.findSpec(voiceMode)
        if (spec != null && SherpaNeuralVoiceManager.isPackInstalled(appContext, spec)) {
            safeSubmit(neuralSynthExecutor) {
                val pcm = SherpaNeuralVoiceManager.synthesizeSentence(
                    context = appContext,
                    spec = spec,
                    rawSentence = previewLine,
                    speed = speed,
                    tonePreset = voiceTone
                )
                if (pcm != null && playbackGen.get() == gen) {
                    playNeuralPcm(pcm, previewLine, -1, gen, isPreviewOnly = true)
                }
            }
            return
        }

        if (voiceMode == VOICE_CLOUD_VI) {
            safeSubmit(fetchExecutor) {
                val mp3 = fetchOrCacheCloudMp3(previewLine)
                mainHandler.post {
                    if (playbackGen.get() != gen) return@post
                    if (mp3 != null && mp3.exists()) {
                        playCloudMp3File(mp3, previewLine, -1, gen, isPreviewOnly = true)
                    } else {
                        speakViaSystemTts(previewLine, -1, gen)
                    }
                }
            }
        } else {
            speakViaSystemTts(previewLine, -1, gen)
        }
    }

    fun startQueue(newSentences: List<String>, startIndex: Int = 0) {
        if (newSentences.isEmpty()) return
        sentences = newSentences
        currentIndex = startIndex.coerceIn(0, newSentences.lastIndex)
        isPlaying = true
        listener.onPlaybackStateChanged(true)
        speakCurrent()
    }

    fun togglePlayPause() {
        if (sentences.isEmpty()) return
        if (isPlaying) pause() else resume()
    }

    fun pause() {
        isPlaying = false
        playbackGen.incrementAndGet()
        stopActiveOutputOnly()
        listener.onPlaybackStateChanged(false)
    }

    fun resume() {
        if (sentences.isEmpty()) return
        isPlaying = true
        listener.onPlaybackStateChanged(true)
        speakCurrent()
    }

    fun seekToSentence(index: Int) {
        if (sentences.isEmpty()) return
        currentIndex = index.coerceIn(0, sentences.lastIndex)
        if (isPlaying) {
            speakCurrent()
        } else {
            listener.onSentenceStarted(currentIndex, sentences.size, sentences[currentIndex])
        }
    }

    fun stepSentence(delta: Int): Boolean {
        if (sentences.isEmpty()) return false
        val next = currentIndex + delta
        if (next !in sentences.indices) return false
        currentIndex = next
        if (isPlaying) {
            speakCurrent()
        } else {
            listener.onSentenceStarted(currentIndex, sentences.size, sentences[currentIndex])
        }
        return true
    }

    fun applyLiveSpeedPitchAndTone(newSpeed: Float, newPitch: Float, newTone: VoiceTonePreset = voiceTone) {
        speed = newSpeed.coerceIn(0.6f, 2.5f)
        pitch = newPitch.coerceIn(0.75f, 1.35f)
        if (voiceTone != newTone) {
            voiceTone = newTone
            neuralPcmCache.evictAll()
        }
        val mp = mediaPlayer
        if (mp != null && isPlaying && voiceMode == VOICE_CLOUD_VI) {
            val effectivePitch = when (voiceTone) {
                VoiceTonePreset.WARM_RADIO -> (pitch * 0.95f).coerceIn(0.75f, 1.35f)
                VoiceTonePreset.CLEAR_STUDIO -> (pitch * 1.03f).coerceIn(0.75f, 1.35f)
                VoiceTonePreset.NATURAL -> pitch
            }
            val applied = runCatching {
                if (mp.isPlaying) {
                    mp.playbackParams = PlaybackParams().setSpeed(speed).setPitch(effectivePitch)
                    true
                } else false
            }.getOrDefault(false)
            if (!applied) speakCurrent()
        } else if (isPlaying) {
            neuralPcmCache.evictAll()
            speakCurrent()
        }
    }

    fun applyLiveSpeedAndPitch(newSpeed: Float, newPitch: Float) {
        applyLiveSpeedPitchAndTone(newSpeed, newPitch, voiceTone)
    }

    fun stopAll() {
        isPlaying = false
        playbackGen.incrementAndGet()
        stopActiveOutputOnly()
        listener.onPlaybackStateChanged(false)
    }

    private fun stopActiveOutputOnly() {
        mainHandler.removeCallbacksAndMessages(null)
        runCatching { systemTts?.stop() }
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        val track = activeAudioTrack
        activeAudioTrack = null
        if (track != null) {
            runCatching {
                track.pause()
                track.flush()
                track.release()
            }
        }
    }

    private fun neuralCacheKey(specId: String, spd: Float, tone: VoiceTonePreset, line: String): String =
        "$specId|${(spd * 100).toInt()}|${tone.name}|$line"

    private fun speakCurrent() {
        stopActiveOutputOnly()
        if (!isPlaying || currentIndex !in sentences.indices) return

        val gen = playbackGen.incrementAndGet()
        val idx = currentIndex
        val line = sentences[idx]
        listener.onSentenceStarted(idx, sentences.size, line)

        // Path 1: Studio Offline Neural AI Voice (Sherpa-ONNX VITS)
        val neuralSpec = SherpaNeuralVoiceManager.findSpec(voiceMode)
        if (neuralSpec != null && SherpaNeuralVoiceManager.isPackInstalled(appContext, neuralSpec)) {
            val curKey = neuralCacheKey(neuralSpec.id, speed, voiceTone, line)
            val cachedNow = neuralPcmCache.get(curKey)
            if (cachedNow != null) {
                playNeuralPcm(cachedNow, line, idx, gen, isPreviewOnly = false)
                prefetchNextNeuralSentences(neuralSpec, idx, gen)
            } else {
                safeSubmit(neuralSynthExecutor) {
                    val synthesized = neuralPcmCache.get(curKey)
                        ?: SherpaNeuralVoiceManager.synthesizeSentence(
                            context = appContext,
                            spec = neuralSpec,
                            rawSentence = line,
                            speed = speed,
                            tonePreset = voiceTone
                        )?.also { neuralPcmCache.put(curKey, it) }

                    if (playbackGen.get() != gen || !isPlaying) return@safeSubmit
                    if (synthesized != null) {
                        playNeuralPcm(synthesized, line, idx, gen, isPreviewOnly = false)
                        prefetchNextNeuralSentences(neuralSpec, idx, gen)
                    } else {
                        mainHandler.post {
                            if (playbackGen.get() == gen && isPlaying) {
                                speakViaSystemTts(line, idx, gen)
                            }
                        }
                    }
                }
            }
            return
        }

        // Path 2: Google Cloud AI Vietnamese with 3-sentence lookahead prefetch
        if (voiceMode == VOICE_CLOUD_VI) {
            safeSubmit(fetchExecutor) {
                val mp3 = fetchOrCacheCloudMp3(line)
                if (playbackGen.get() != gen || !isPlaying) return@safeSubmit

                for (ahead in 1..3) {
                    val nextIdx = idx + ahead
                    if (nextIdx in sentences.indices) {
                        val nextLine = sentences[nextIdx]
                        safeSubmit(fetchExecutor) { fetchOrCacheCloudMp3(nextLine) }
                    }
                }

                mainHandler.post {
                    if (playbackGen.get() != gen || !isPlaying) return@post
                    if (mp3 != null && mp3.exists() && mp3.length() > 128L) {
                        playCloudMp3File(mp3, line, idx, gen, isPreviewOnly = false)
                    } else {
                        speakViaSystemTts(line, idx, gen)
                    }
                }
            }
            return
        }

        // Path 3: Google WaveNet / Neural2 System TTS
        speakViaSystemTts(line, idx, gen)
    }

    private fun prefetchNextNeuralSentences(spec: NeuralVoiceSpec, fromIdx: Int, gen: Int) {
        for (ahead in 1..2) {
            val nextIdx = fromIdx + ahead
            if (nextIdx in sentences.indices) {
                val nextLine = sentences[nextIdx]
                val key = neuralCacheKey(spec.id, speed, voiceTone, nextLine)
                if (neuralPcmCache.get(key) == null) {
                    safeSubmit(neuralSynthExecutor) {
                        if (playbackGen.get() != gen && !isPlaying) return@safeSubmit
                        if (neuralPcmCache.get(key) == null) {
                            SherpaNeuralVoiceManager.synthesizeSentence(
                                context = appContext,
                                spec = spec,
                                rawSentence = nextLine,
                                speed = speed,
                                tonePreset = voiceTone
                            )?.let { neuralPcmCache.put(key, it) }
                        }
                    }
                }
            }
        }
    }

    private fun playNeuralPcm(
        pcm: SynthesizedPcm,
        line: String,
        idx: Int,
        gen: Int,
        isPreviewOnly: Boolean
    ) {
        safeSubmit(audioStreamExecutor) {
            if (playbackGen.get() != gen || (!isPlaying && !isPreviewOnly)) return@safeSubmit
            val samples = pcm.pcm16
            val sr = pcm.sampleRate
            val totalFrames = samples.size
            if (totalFrames <= 0) return@safeSubmit

            val minBufBytes = AudioTrack.getMinBufferSize(
                sr,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBufBytes * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return@safeSubmit

            activeAudioTrack = track
            runCatching {
                track.setVolume(volumeGain)
                if (pitch != 1.0f) {
                    runCatching {
                        track.playbackParams = PlaybackParams().setPitch(pitch).setSpeed(1.0f)
                    }
                }
                track.play()
            }

            if (!isPreviewOnly && idx >= 0) {
                mainHandler.post {
                    scheduleNeuralKaraokeTick(track, totalFrames, line, idx, gen)
                }
            }

            // Stream in small 2048-sample (~90ms) chunks so Pause/Skip responds instantly
            val chunkSize = 2048
            var offset = 0
            while (offset < totalFrames && playbackGen.get() == gen && (isPlaying || isPreviewOnly)) {
                val count = minOf(chunkSize, totalFrames - offset)
                val written = runCatching {
                    track.write(samples, offset, count)
                }.getOrDefault(-1)
                if (written <= 0) break
                offset += written
            }

            // Wait cleanly for hardware AudioTrack buffer drain before advancing sentence
            var waitLoops = 0
            while (playbackGen.get() == gen && (isPlaying || isPreviewOnly) && waitLoops < 45) {
                val head = runCatching { track.playbackHeadPosition }.getOrDefault(totalFrames)
                if (head >= totalFrames - (sr / 25)) break
                try {
                    Thread.sleep(25L)
                } catch (_: InterruptedException) {
                    break
                }
                waitLoops++
            }

            if (activeAudioTrack === track) {
                activeAudioTrack = null
            }
            runCatching {
                track.stop()
                track.release()
            }

            if (!isPreviewOnly && playbackGen.get() == gen && isPlaying) {
                mainHandler.post {
                    if (playbackGen.get() == gen && isPlaying) {
                        advanceToNextSentence()
                    }
                }
            }
        }
    }

    private fun scheduleNeuralKaraokeTick(
        track: AudioTrack,
        totalFrames: Int,
        line: String,
        idx: Int,
        gen: Int
    ) {
        var lastReportedStart = -1
        val tick = object : Runnable {
            override fun run() {
                if (playbackGen.get() != gen || !isPlaying || activeAudioTrack !== track) return
                runCatching {
                    val head = track.playbackHeadPosition.coerceIn(0, totalFrames)
                    val ratio = (head.toFloat() / totalFrames.coerceAtLeast(1)).coerceIn(0f, 0.99f)
                    val charPos = (ratio * line.length).toInt().coerceIn(0, (line.length - 1).coerceAtLeast(0))
                    val wStart = line.lastIndexOf(' ', charPos).let { if (it < 0) 0 else it + 1 }
                    val wEnd = line.indexOf(' ', charPos).let { if (it < 0) line.length else it }
                    if (wStart != lastReportedStart) {
                        lastReportedStart = wStart
                        listener.onWordRangeProgress(idx, wStart, wEnd)
                    }
                }
                mainHandler.postDelayed(this, 85L)
            }
        }
        mainHandler.postDelayed(tick, 60L)
    }

    private fun playCloudMp3File(
        file: File,
        line: String,
        idx: Int,
        gen: Int,
        isPreviewOnly: Boolean
    ) {
        val ok = runCatching {
            val mp = MediaPlayer()
            mediaPlayer = mp
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            mp.setDataSource(file.absolutePath)
            mp.prepare()
            mp.setVolume(volumeGain, volumeGain)
            val effectivePitch = when (voiceTone) {
                VoiceTonePreset.WARM_RADIO -> (pitch * 0.95f).coerceIn(0.75f, 1.35f)
                VoiceTonePreset.CLEAR_STUDIO -> (pitch * 1.03f).coerceIn(0.75f, 1.35f)
                VoiceTonePreset.NATURAL -> pitch
            }
            runCatching {
                mp.playbackParams = PlaybackParams().setSpeed(speed).setPitch(effectivePitch)
            }
            mp.setOnCompletionListener {
                if (!isPreviewOnly && playbackGen.get() == gen && isPlaying) {
                    advanceToNextSentence()
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                if (!isPreviewOnly && playbackGen.get() == gen && isPlaying) {
                    speakViaSystemTts(line, idx, gen)
                }
                true
            }
            mp.start()
            if (!isPreviewOnly && idx >= 0) {
                scheduleCloudWordKaraokeTick(mp, line, idx, gen)
            }
            true
        }.getOrDefault(false)

        if (!ok && !isPreviewOnly && playbackGen.get() == gen && isPlaying) {
            speakViaSystemTts(line, idx, gen)
        }
    }

    private fun scheduleCloudWordKaraokeTick(mp: MediaPlayer, line: String, idx: Int, gen: Int) {
        var lastWStart = -1
        val tick = object : Runnable {
            override fun run() {
                if (playbackGen.get() != gen || !isPlaying || mediaPlayer !== mp) return
                runCatching {
                    if (mp.isPlaying) {
                        val dur = mp.duration.coerceAtLeast(1)
                        val pos = mp.currentPosition.coerceIn(0, dur)
                        val ratio = (pos.toFloat() / dur).coerceIn(0f, 0.99f)
                        val charPos = (ratio * line.length).toInt().coerceIn(0, (line.length - 1).coerceAtLeast(0))
                        val wStart = line.lastIndexOf(' ', charPos).let { if (it < 0) 0 else it + 1 }
                        val wEnd = line.indexOf(' ', charPos).let { if (it < 0) line.length else it }
                        if (wStart != lastWStart) {
                            lastWStart = wStart
                            listener.onWordRangeProgress(idx, wStart, wEnd)
                        }
                    }
                }
                mainHandler.postDelayed(this, 95L)
            }
        }
        mainHandler.postDelayed(tick, 80L)
    }

    private fun speakViaSystemTts(line: String, idx: Int, gen: Int) {
        val tts = systemTts
        if (tts == null || !isSystemTtsReady) {
            listener.onError("Đang khởi tạo giọng đọc tiếng Việt trên máy...")
            return
        }
        runCatching {
            val cleanLine = SherpaNeuralVoiceManager.preprocessVietnameseForStorytelling(line)
            if (voiceMode != VOICE_CLOUD_VI && voiceMode != "SYSTEM_DEFAULT" && !SherpaNeuralVoiceManager.isNeuralVoiceId(voiceMode)) {
                tts.voices?.firstOrNull { it.name == voiceMode }?.let { v ->
                    tts.voice = v
                }
            }
            val effectivePitch = when (voiceTone) {
                VoiceTonePreset.WARM_RADIO -> (pitch * 0.94f).coerceIn(0.75f, 1.35f)
                VoiceTonePreset.CLEAR_STUDIO -> (pitch * 1.04f).coerceIn(0.75f, 1.35f)
                VoiceTonePreset.NATURAL -> pitch
            }
            tts.setSpeechRate(speed)
            tts.setPitch(effectivePitch)
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volumeGain)
            }
            val uttId = if (idx < 0) "preview_$gen" else "utt_${gen}_$idx"
            tts.speak(cleanLine, TextToSpeech.QUEUE_FLUSH, params, uttId)
        }
    }

    private fun attachSystemListener() {
        systemTts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) {
                val genNow = playbackGen.get()
                if (utteranceId?.startsWith("utt_${genNow}_") == true) {
                    mainHandler.post {
                        if (isPlaying) {
                            listener.onWordRangeProgress(currentIndex, start, end)
                        }
                    }
                }
            }

            override fun onDone(utteranceId: String?) {
                val genNow = playbackGen.get()
                if (utteranceId?.startsWith("utt_${genNow}_") == true) {
                    mainHandler.post {
                        if (isPlaying && playbackGen.get() == genNow) {
                            advanceToNextSentence()
                        }
                    }
                }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {}
        })
    }

    private fun advanceToNextSentence() {
        if (!isPlaying) return
        if (currentIndex + 1 < sentences.size) {
            currentIndex++
            speakCurrent()
        } else {
            listener.onChapterCompleted()
        }
    }

    private fun fetchOrCacheCloudMp3(sentence: String): File? {
        val trimmed = SherpaNeuralVoiceManager.preprocessVietnameseForStorytelling(sentence).take(220)
        if (trimmed.isEmpty()) return null
        val key = sha1Hex(trimmed)
        val outFile = File(cacheDir, "$key.mp3")
        if (outFile.exists() && outFile.length() > 128L) return outFile

        return runCatching {
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val url = URL("https://translate.googleapis.com/translate_tts?ie=UTF-8&client=tw-ob&tl=vi&q=$encoded")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 6000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            if (conn.responseCode == 200) {
                val tmp = File(cacheDir, "$key.tmp")
                conn.inputStream.use { input ->
                    FileOutputStream(tmp).use { fos ->
                        input.copyTo(fos)
                    }
                }
                if (tmp.length() > 128L) {
                    tmp.renameTo(outFile)
                    outFile
                } else {
                    tmp.delete()
                    null
                }
            } else null
        }.getOrNull()
    }

    private fun pruneDiskMp3CacheAsync() {
        fetchExecutor.execute {
            runCatching {
                val files = cacheDir.listFiles() ?: return@execute
                if (files.size > 180) {
                    files.sortedBy { it.lastModified() }
                        .take(files.size - 120)
                        .forEach { it.delete() }
                }
            }
        }
    }

    private fun sha1Hex(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            sb.append(String.format(Locale.US, "%02x", b))
        }
        return sb.toString()
    }

    fun release() {
        stopAll()
        neuralPcmCache.evictAll()
        fetchExecutor.shutdownNow()
        neuralSynthExecutor.shutdownNow()
        audioStreamExecutor.shutdownNow()
        runCatching { systemTts?.shutdown() }
        systemTts = null
    }
}
