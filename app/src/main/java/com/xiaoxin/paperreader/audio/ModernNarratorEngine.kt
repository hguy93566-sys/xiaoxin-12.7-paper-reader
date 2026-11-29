package com.xiaoxin.paperreader.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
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
    val isNetwork: Boolean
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
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val fetchExecutor = Executors.newFixedThreadPool(2)
    private val cacheDir = File(context.cacheDir, "tts_cloud_mp3").apply { mkdirs() }
    private val playbackGen = AtomicInteger(0)

    private var systemTts: TextToSpeech? = null
    private var isSystemTtsReady = false
    private var mediaPlayer: MediaPlayer? = null

    var voiceMode: String = VOICE_CLOUD_VI
    var speed: Float = 1.0f
    var pitch: Float = 1.0f
    var volumeGain: Float = 1.0f
        set(value) {
            field = value.coerceIn(0.05f, 1.0f)
            runCatching { mediaPlayer?.setVolume(field, field) }
        }

    var sentences: List<String> = emptyList()
        private set
    var currentIndex: Int = 0
        private set
    var isPlaying: Boolean = false
        private set

    init {
        initSystemTts()
    }

    private fun initSystemTts() {
        systemTts = TextToSpeech(context.applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = systemTts?.setLanguage(Locale("vi", "VN"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    systemTts?.language = Locale.getDefault()
                }
                isSystemTtsReady = true
                attachSystemListener()
            }
        }
    }

    fun getAvailableVoices(): List<VoiceOption> {
        val list = mutableListOf(
            VoiceOption(
                id = VOICE_CLOUD_VI,
                label = "🌐 Google Cloud AI Tiếng Việt (Tự nhiên, ngắt nghỉ mượt — Khuyên dùng)",
                isNetwork = true
            )
        )
        if (isSystemTtsReady) {
            val viVoices = runCatching {
                systemTts?.voices?.filter { v ->
                    v.locale.language.equals("vi", ignoreCase = true)
                }?.sortedWith(
                    compareByDescending<Voice> { it.quality }
                        .thenBy { it.isNetworkConnectionRequired }
                        .thenBy { it.name }
                ) ?: emptyList()
            }.getOrDefault(emptyList())

            viVoices.forEachIndexed { idx, v ->
                val netTag = if (v.isNetworkConnectionRequired) "Neural Online" else "Offline Trên Máy"
                val genderHint = when {
                    v.name.contains("gft", true) || v.name.contains("vif", true) || v.name.contains("vic", true) -> "Giọng Nữ"
                    v.name.contains("vid", true) || v.name.contains("vie", true) || v.name.contains("vim", true) -> "Giọng Nam"
                    else -> "Giọng #${idx + 1}"
                }
                list.add(
                    VoiceOption(
                        id = v.name,
                        label = "🎙 $genderHint ($netTag • ${v.name.substringAfterLast('-')})",
                        isNetwork = v.isNetworkConnectionRequired
                    )
                )
            }

            if (viVoices.isEmpty()) {
                list.add(
                    VoiceOption(
                        id = "SYSTEM_DEFAULT",
                        label = "📱 Giọng mặc định hệ thống Android",
                        isNetwork = false
                    )
                )
            }
        } else {
            list.add(
                VoiceOption(
                    id = "SYSTEM_DEFAULT",
                    label = "📱 Giọng đọc Offline trên máy",
                    isNetwork = false
                )
            )
        }
        return list
    }

    fun getShortVoiceLabel(): String {
        if (voiceMode == VOICE_CLOUD_VI) return "🎙 Cloud AI Việt"
        val found = getAvailableVoices().firstOrNull { it.id == voiceMode }
        return if (found != null) {
            when {
                found.label.contains("Giọng Nữ") -> "🎙 Giọng Nữ"
                found.label.contains("Giọng Nam") -> "🎙 Giọng Nam"
                else -> "🎙 Offline Máy"
            }
        } else "🎙 Offline Máy"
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
        if (isPlaying) {
            pause()
        } else {
            resume()
        }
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
            val s = sentences[currentIndex]
            listener.onSentenceStarted(currentIndex, sentences.size, s)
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

    fun applyLiveSpeedAndPitch(newSpeed: Float, newPitch: Float) {
        speed = newSpeed.coerceIn(0.6f, 2.5f)
        pitch = newPitch.coerceIn(0.75f, 1.35f)
        val mp = mediaPlayer
        if (mp != null && isPlaying && voiceMode == VOICE_CLOUD_VI) {
            val applied = runCatching {
                if (mp.isPlaying) {
                    mp.playbackParams = PlaybackParams().setSpeed(speed).setPitch(pitch)
                    true
                } else false
            }.getOrDefault(false)
            if (!applied) speakCurrent()
        } else if (isPlaying) {
            speakCurrent()
        }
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
    }

    private fun speakCurrent() {
        stopActiveOutputOnly()
        if (!isPlaying || currentIndex !in sentences.indices) return

        val gen = playbackGen.incrementAndGet()
        val idx = currentIndex
        val line = sentences[idx]
        listener.onSentenceStarted(idx, sentences.size, line)

        if (voiceMode == VOICE_CLOUD_VI) {
            // Prefetch current + next 2 sentences on background pool for 0ms gapless narration!
            fetchExecutor.execute {
                val mp3 = fetchOrCacheCloudMp3(line)
                if (playbackGen.get() != gen || !isPlaying) return@execute

                // Trigger background prefetch for idx+1 and idx+2 immediately
                for (ahead in 1..2) {
                    val nextIdx = idx + ahead
                    if (nextIdx in sentences.indices) {
                        val nextLine = sentences[nextIdx]
                        fetchExecutor.execute { fetchOrCacheCloudMp3(nextLine) }
                    }
                }

                mainHandler.post {
                    if (playbackGen.get() != gen || !isPlaying) return@post
                    if (mp3 != null && mp3.exists() && mp3.length() > 128L) {
                        playCloudMp3File(mp3, line, idx, gen)
                    } else {
                        // Seamless offline fallback to On-Device Android Neural TTS!
                        speakViaSystemTts(line, idx, gen)
                    }
                }
            }
        } else {
            speakViaSystemTts(line, idx, gen)
        }
    }

    private fun playCloudMp3File(file: File, line: String, idx: Int, gen: Int) {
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
            runCatching {
                mp.playbackParams = PlaybackParams().setSpeed(speed).setPitch(pitch)
            }
            mp.setOnCompletionListener {
                if (playbackGen.get() == gen && isPlaying) {
                    advanceToNextSentence()
                }
            }
            mp.setOnErrorListener { _, _, _ ->
                if (playbackGen.get() == gen && isPlaying) {
                    speakViaSystemTts(line, idx, gen)
                }
                true
            }
            mp.start()
            scheduleCloudWordKaraokeTick(mp, line, idx, gen)
            true
        }.getOrDefault(false)

        if (!ok && playbackGen.get() == gen && isPlaying) {
            speakViaSystemTts(line, idx, gen)
        }
    }

    private fun scheduleCloudWordKaraokeTick(mp: MediaPlayer, line: String, idx: Int, gen: Int) {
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
                        listener.onWordRangeProgress(idx, wStart, wEnd)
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
            listener.onError("Đang khởi tạo bộ đọc giọng nói trên máy...")
            return
        }
        runCatching {
            if (voiceMode != VOICE_CLOUD_VI && voiceMode != "SYSTEM_DEFAULT") {
                tts.voices?.firstOrNull { it.name == voiceMode }?.let { v ->
                    tts.voice = v
                }
            }
            tts.setSpeechRate(speed)
            tts.setPitch(pitch)
            val params = Bundle().apply {
                putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volumeGain)
            }
            tts.speak(line, TextToSpeech.QUEUE_FLUSH, params, "utt_${gen}_$idx")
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
        val trimmed = sentence.trim().take(220)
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
        fetchExecutor.shutdownNow()
        runCatching { systemTts?.shutdown() }
        systemTts = null
    }
}
