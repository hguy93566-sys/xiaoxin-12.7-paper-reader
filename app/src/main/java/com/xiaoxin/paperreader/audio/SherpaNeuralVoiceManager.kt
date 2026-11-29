package com.xiaoxin.paperreader.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import com.xiaoxin.paperreader.model.VoiceTonePreset
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.zip.ZipInputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

data class NeuralVoiceSpec(
    val id: String,
    val packKey: String,
    val title: String,
    val shortBadge: String,
    val subtitle: String,
    val onnxUrl: String,
    val jsonUrl: String,
    val speakerId: Int = 0,
    val numSpeakersInPack: Int = 1,
    val sampleRate: Int = 22050,
    val approxMb: Int = 61,
    val injectSherpaMeta: Boolean = false
)

data class SynthesizedPcm(
    val pcm16: ShortArray,
    val sampleRate: Int
)

object SherpaNeuralVoiceManager {

    interface VoiceDownloadListener {
        fun onVoiceDownloadProgress(packKey: String, specId: String, percent: Int)
        fun onVoiceDownloadFinished(packKey: String, spec: NeuralVoiceSpec, success: Boolean, errorMsg: String?)
    }

    private const val HF_PIPER_BASE = "https://huggingface.co/nmh19xx/mhtools-piper-voices/resolve/main"
    private const val HF_CSA_BASE = "https://huggingface.co/CakeByVPBank/piper-pgl-v4-vi_VN-version39_epoch39/resolve/main"
    private const val HF_25H_BASE = "https://huggingface.co/csukuangfj/vits-piper-vi_VN-25hours_single-low/resolve/main"

    val VOICE_CATALOG: List<NeuralVoiceSpec> = listOf(
        NeuralVoiceSpec(
            id = "SHERPA_HOAIMY",
            packKey = "hoaimy",
            title = "🌟 Hoài My — Nữ Sài Gòn Ngọt Ngào",
            shortBadge = "🎙 AI Hoài My",
            subtitle = "Chuyên Ngôn Tình, Xuyên Không, Sủng Ngọt • 22kHz Neural",
            onnxUrl = "$HF_PIPER_BASE/hoaimy.onnx",
            jsonUrl = "$HF_PIPER_BASE/hoaimy.onnx.json",
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_NGOCHUYEN",
            packKey = "ngochuyennew",
            title = "🌙 Ngọc Huyền — Nữ Đọc Truyện Đêm Khuya",
            shortBadge = "🎙 AI Ngọc Huyền",
            subtitle = "Trầm êm, thư giãn dễ ngủ • Hợp tản văn & tiểu thuyết dài",
            onnxUrl = "$HF_PIPER_BASE/ngochuyennew.onnx",
            jsonUrl = "$HF_PIPER_BASE/ngochuyennew.onnx.json",
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_MAIPHUONG",
            packKey = "maiphuong",
            title = "🌸 Mai Phương — Nữ Hà Nội Dịu Dàng",
            shortBadge = "🎙 AI Mai Phương",
            subtitle = "Phát âm Bắc chuẩn mực, truyền cảm • Văn học & Chữa lành",
            onnxUrl = "$HF_PIPER_BASE/maiphuong.onnx",
            jsonUrl = "$HF_PIPER_BASE/maiphuong.onnx.json",
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_LACPHI",
            packKey = "lacphi",
            title = "🏯 Lạc Phi — Nữ Cổ Trang Thanh Tao",
            shortBadge = "🎙 AI Lạc Phi",
            subtitle = "Hợp Cung Đấu, Trọng Sinh, Nữ Cường, Tiên Hiệp Cổ Đại",
            onnxUrl = "$HF_PIPER_BASE/lacphi.onnx",
            jsonUrl = "$HF_PIPER_BASE/lacphi.onnx.json",
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_DOANHDOANH",
            packKey = "doanhdoanh",
            title = "✨ Doanh Doanh — Nữ Trẻ Trung Sống Động",
            shortBadge = "🎙 AI Doanh Doanh",
            subtitle = "Tiết tấu linh hoạt • Hợp Đô Thị, Hài Hước, Thanh Xuân",
            onnxUrl = "$HF_PIPER_BASE/doanhdoanh.onnx",
            jsonUrl = "$HF_PIPER_BASE/doanhdoanh.onnx.json",
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_ADAM",
            packKey = "adam",
            title = "🗡 Adam — Nam Trầm Ấm Điện Ảnh",
            shortBadge = "🎙 AI Adam (Nam)",
            subtitle = "Giọng nam dày & sâu • Đỉnh cao Tiên Hiệp, Huyền Huyễn, Trinh Thám",
            onnxUrl = "$HF_PIPER_BASE/adam.onnx",
            jsonUrl = "$HF_PIPER_BASE/adam.json".replace("adam.json", "adam.onnx.json"),
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_NAMTUTIN",
            packKey = "namtutin",
            title = "⚡ Nam Phong — Nam Hào Sảng Mạnh Mẽ",
            shortBadge = "🎙 AI Nam Phong",
            subtitle = "Giọng nam dứt khoát • Hợp Hệ Thống, Kiếm Hiệp, Võng Du",
            onnxUrl = "$HF_PIPER_BASE/namtutin.onnx",
            jsonUrl = "$HF_PIPER_BASE/namtutin.onnx.json",
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_NAMMINH",
            packKey = "namminh",
            title = "📚 Nam Minh — Nam Điềm Đạm Chuẩn Mực",
            shortBadge = "🎙 AI Nam Minh",
            subtitle = "Rõ chữ, chững chạc • Hợp Sách Kinh Tế, Kỹ Năng, Lịch Sử",
            onnxUrl = "$HF_PIPER_BASE/namminh.onnx",
            jsonUrl = "$HF_PIPER_BASE/namminh.onnx.json",
            approxMb = 61
        ),
        NeuralVoiceSpec(
            id = "SHERPA_CSA_0",
            packKey = "csa_multi5",
            title = "🎭 Ngọc Lan Studio — Nữ Bắc Truyền Cảm (Gói 5 giọng)",
            shortBadge = "🎙 AI Ngọc Lan",
            subtitle = "Tải 1 lần dùng chung cả 5 giọng Ngọc Lan, Minh Anh, Quang Huy, Thu Hà, Yến Nhi",
            onnxUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx",
            jsonUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx.json",
            speakerId = 0,
            numSpeakersInPack = 5,
            approxMb = 74,
            injectSherpaMeta = true
        ),
        NeuralVoiceSpec(
            id = "SHERPA_CSA_1",
            packKey = "csa_multi5",
            title = "🎭 Minh Anh Studio — Nữ Bắc Trong Trẻo (Gói 5 giọng)",
            shortBadge = "🎙 AI Minh Anh",
            subtitle = "Mở khóa sẵn ngay khi tải Gói 5 giọng Studio",
            onnxUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx",
            jsonUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx.json",
            speakerId = 1,
            numSpeakersInPack = 5,
            approxMb = 74,
            injectSherpaMeta = true
        ),
        NeuralVoiceSpec(
            id = "SHERPA_CSA_2",
            packKey = "csa_multi5",
            title = "🎭 Quang Huy Studio — Nam Phát Thanh Viên (Gói 5 giọng)",
            shortBadge = "🎙 AI Quang Huy",
            subtitle = "Mở khóa sẵn ngay khi tải Gói 5 giọng Studio",
            onnxUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx",
            jsonUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx.json",
            speakerId = 2,
            numSpeakersInPack = 5,
            approxMb = 74,
            injectSherpaMeta = true
        ),
        NeuralVoiceSpec(
            id = "SHERPA_CSA_3",
            packKey = "csa_multi5",
            title = "🎭 Thu Hà Studio — Nữ Sâu Lắng Tâm Tình (Gói 5 giọng)",
            shortBadge = "🎙 AI Thu Hà",
            subtitle = "Mở khóa sẵn ngay khi tải Gói 5 giọng Studio",
            onnxUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx",
            jsonUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx.json",
            speakerId = 3,
            numSpeakersInPack = 5,
            approxMb = 74,
            injectSherpaMeta = true
        ),
        NeuralVoiceSpec(
            id = "SHERPA_CSA_4",
            packKey = "csa_multi5",
            title = "🎭 Yến Nhi Studio — Nữ Nhẹ Nhàng Tinh Tế (Gói 5 giọng)",
            shortBadge = "🎙 AI Yến Nhi",
            subtitle = "Mở khóa sẵn ngay khi tải Gói 5 giọng Studio",
            onnxUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx",
            jsonUrl = "$HF_CSA_BASE/vi_VN-csa-voice-piper-v3-medium.onnx.json",
            speakerId = 4,
            numSpeakersInPack = 5,
            approxMb = 74,
            injectSherpaMeta = true
        ),
        NeuralVoiceSpec(
            id = "SHERPA_25HOURS",
            packKey = "vi_25hours",
            title = "🍃 Thảo Vy 25Hours — Nữ Miền Nam Siêu Tốc",
            shortBadge = "🎙 AI Thảo Vy",
            subtitle = "Tổng hợp siêu nhanh, tiết kiệm pin tối đa khi nghe nhiều giờ",
            onnxUrl = "$HF_25H_BASE/vi_VN-25hours_single-low.onnx",
            jsonUrl = "$HF_25H_BASE/vi_VN-25hours_single-low.onnx.json",
            sampleRate = 16000,
            approxMb = 63
        )
    )

    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceDownloadExecutor = Executors.newSingleThreadExecutor()
    private val activeDownloadProgress = ConcurrentHashMap<String, Int>()
    private val cancelledPacks = ConcurrentHashMap.newKeySet<String>()
    private val listeners = ConcurrentLinkedQueue<VoiceDownloadListener>()

    private val engineLock = Any()
    private val espeakLock = Any()

    @Volatile
    private var nativeLibChecked = false
    @Volatile
    private var nativeLibAvailable = false

    private var loadedPackKey: String? = null
    private var activeOfflineTts: OfflineTts? = null

    fun addDownloadListener(l: VoiceDownloadListener) {
        if (!listeners.contains(l)) listeners.add(l)
    }

    fun removeDownloadListener(l: VoiceDownloadListener) {
        listeners.remove(l)
    }

    fun getActiveDownloadPercent(packKey: String): Int? = activeDownloadProgress[packKey]

    fun findSpec(voiceId: String): NeuralVoiceSpec? =
        VOICE_CATALOG.firstOrNull { it.id == voiceId }

    fun isNeuralVoiceId(voiceId: String): Boolean =
        voiceId.startsWith("SHERPA_")

    private fun packDir(context: Context, packKey: String): File =
        File(context.filesDir, "neural_voices/$packKey")

    fun isPackInstalled(context: Context, spec: NeuralVoiceSpec): Boolean {
        val dir = packDir(context, spec.packKey)
        val onnx = File(dir, "model.onnx")
        val tokens = File(dir, "tokens.txt")
        return onnx.exists() && onnx.length() > 10_000_000L && tokens.exists() && tokens.length() > 150L
    }

    private fun ensureNativeJniAvailable(): Boolean {
        if (nativeLibChecked) return nativeLibAvailable
        synchronized(engineLock) {
            if (nativeLibChecked) return nativeLibAvailable
            nativeLibAvailable = try {
                System.loadLibrary("onnxruntime")
                System.loadLibrary("sherpa-onnx-jni")
                true
            } catch (_: Throwable) {
                try {
                    System.loadLibrary("sherpa-onnx-jni")
                    true
                } catch (_: Throwable) {
                    false
                }
            }
            nativeLibChecked = true
            return nativeLibAvailable
        }
    }

    fun cancelVoiceDownload(packKey: String) {
        cancelledPacks.add(packKey)
        activeDownloadProgress.remove(packKey)
    }

    /**
     * Process-wide non-crashing background downloader with 4x auto-retry & HTTP Range resume!
     * Survives Activity rotation, backgrounding, or closing the dialog.
     */
    fun enqueueVoiceDownload(context: Context, spec: NeuralVoiceSpec) {
        val appCtx = context.applicationContext
        if (isPackInstalled(appCtx, spec)) {
            notifyFinished(spec.packKey, spec, true, null)
            return
        }
        if (activeDownloadProgress.containsKey(spec.packKey)) {
            // Already downloading in background — just broadcast current progress!
            val cur = activeDownloadProgress[spec.packKey] ?: 1
            notifyProgress(spec.packKey, spec.id, cur)
            return
        }

        cancelledPacks.remove(spec.packKey)
        activeDownloadProgress[spec.packKey] = 1
        notifyProgress(spec.packKey, spec.id, 1)

        voiceDownloadExecutor.execute {
            try {
                // Verify sufficient free disk space (> 140 MB) before downloading
                if (appCtx.filesDir.usableSpace < 140L * 1024L * 1024L) {
                    activeDownloadProgress.remove(spec.packKey)
                    notifyFinished(spec.packKey, spec, false, "Bộ nhớ máy còn trống quá ít (<140MB).")
                    return@execute
                }

                val ok = downloadVoicePackInternal(appCtx, spec) { pct ->
                    activeDownloadProgress[spec.packKey] = pct
                    notifyProgress(spec.packKey, spec.id, pct)
                }
                activeDownloadProgress.remove(spec.packKey)
                if (cancelledPacks.remove(spec.packKey)) {
                    notifyFinished(spec.packKey, spec, false, "Đã hủy tải giọng đọc.")
                } else if (ok) {
                    notifyFinished(spec.packKey, spec, true, null)
                } else {
                    notifyFinished(
                        spec.packKey,
                        spec,
                        false,
                        "Mạng không ổn định khi tải mô hình AI (hãy bấm lại để tự tải nối tiếp phần còn thiếu!)."
                    )
                }
            } catch (t: Throwable) {
                activeDownloadProgress.remove(spec.packKey)
                notifyFinished(spec.packKey, spec, false, "Không thể tải giọng lúc này, vui lòng thử lại.")
            }
        }
    }

    private fun notifyProgress(packKey: String, specId: String, pct: Int) {
        mainHandler.post {
            listeners.forEach { l ->
                runCatching { l.onVoiceDownloadProgress(packKey, specId, pct) }
            }
        }
    }

    private fun notifyFinished(packKey: String, spec: NeuralVoiceSpec, ok: Boolean, err: String?) {
        mainHandler.post {
            listeners.forEach { l ->
                runCatching { l.onVoiceDownloadFinished(packKey, spec, ok, err) }
            }
        }
    }

    fun ensureEspeakDataExtracted(context: Context): File? = synchronized(espeakLock) {
        val baseDir = File(context.filesDir, "sherpa_espeak")
        val espeakDir = File(baseDir, "espeak-ng-data")
        val requiredFiles = listOf("phontab", "phonindex", "phondata", "intonations", "vi_dict")
        if (requiredFiles.all { File(espeakDir, it).let { f -> f.exists() && f.length() > 32L } }) {
            return espeakDir
        }

        return try {
            val tempBase = File(context.filesDir, "sherpa_espeak_tmp_${System.nanoTime()}")
            tempBase.mkdirs()
            val canonicalBase = tempBase.canonicalPath + File.separator
            val buf = ByteArray(65_536)
            context.assets.open("espeak_ng_data.zip").use { rawIn ->
                ZipInputStream(BufferedInputStream(rawIn, 65_536)).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val outFile = File(tempBase, entry.name)
                        if (outFile.canonicalPath.startsWith(canonicalBase)) {
                            if (entry.isDirectory) {
                                outFile.mkdirs()
                            } else {
                                outFile.parentFile?.mkdirs()
                                BufferedOutputStream(FileOutputStream(outFile), 65_536).use { bos ->
                                    var r: Int
                                    while (zis.read(buf).also { r = it } != -1) {
                                        bos.write(buf, 0, r)
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }
            }
            baseDir.deleteRecursively()
            if (!tempBase.renameTo(baseDir)) {
                tempBase.copyRecursively(baseDir, overwrite = true)
                tempBase.deleteRecursively()
            }
            if (requiredFiles.all { File(espeakDir, it).exists() }) espeakDir else null
        } catch (_: Throwable) {
            null
        }
    }

    private fun downloadVoicePackInternal(
        context: Context,
        spec: NeuralVoiceSpec,
        onProgressPercent: (Int) -> Unit
    ): Boolean {
        if (isPackInstalled(context, spec)) {
            onProgressPercent(100)
            return true
        }
        val dir = packDir(context, spec.packKey).apply { mkdirs() }
        val partJson = File(dir, "model.onnx.json.part")
        val finalJson = File(dir, "model.onnx.json")
        val partOnnx = File(dir, "model.onnx.part")
        val finalOnnx = File(dir, "model.onnx")
        val tokensFile = File(dir, "tokens.txt")

        return try {
            onProgressPercent(2)
            if (!finalJson.exists() || finalJson.length() < 100L) {
                if (!downloadFileResumable(spec.packKey, spec.jsonUrl, partJson, minExpectedBytes = 100L, onPercent = null)) {
                    partJson.delete()
                    return false
                }
                if (finalJson.exists()) finalJson.delete()
                if (!partJson.renameTo(finalJson)) {
                    partJson.copyTo(finalJson, overwrite = true)
                    partJson.delete()
                }
            }

            if (!generateTokensTxt(finalJson, tokensFile)) {
                finalJson.delete()
                tokensFile.delete()
                return false
            }
            onProgressPercent(5)

            // Download ONNX with 4x auto-retry & HTTP Range resume if connection drops!
            val okOnnx = downloadFileResumable(
                packKey = spec.packKey,
                urlStr = spec.onnxUrl,
                partFile = partOnnx,
                minExpectedBytes = 15_000_000L
            ) { dlPct ->
                onProgressPercent((5 + (dlPct * 0.92f).roundToInt()).coerceIn(5, 97))
            }
            if (!okOnnx || cancelledPacks.contains(spec.packKey)) {
                if (cancelledPacks.contains(spec.packKey)) {
                    partOnnx.delete()
                }
                return false
            }

            // Copy/move completed .part to staging before injecting metadata so .part stays clean
            val stagedOnnx = File(dir, "model.onnx.staged")
            if (stagedOnnx.exists()) stagedOnnx.delete()
            if (!partOnnx.renameTo(stagedOnnx)) {
                partOnnx.copyTo(stagedOnnx, overwrite = true)
                partOnnx.delete()
            }

            if (spec.injectSherpaMeta) {
                appendSherpaPiperProtobufMeta(
                    onnxFile = stagedOnnx,
                    numSpeakers = spec.numSpeakersInPack,
                    sampleRate = spec.sampleRate
                )
            }

            if (!verifyOnnxModelHasSherpaMeta(stagedOnnx)) {
                stagedOnnx.delete()
                return false
            }

            synchronized(engineLock) {
                if (loadedPackKey == spec.packKey) {
                    try { activeOfflineTts?.free() } catch (_: Throwable) {}
                    activeOfflineTts = null
                    loadedPackKey = null
                }
                if (finalOnnx.exists()) finalOnnx.delete()
                if (!stagedOnnx.renameTo(finalOnnx)) {
                    stagedOnnx.copyTo(finalOnnx, overwrite = true)
                    stagedOnnx.delete()
                }
            }

            if (ensureEspeakDataExtracted(context) == null) return false
            onProgressPercent(100)
            isPackInstalled(context, spec)
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Resilient downloader with 4 retries + HTTP Range (206 Partial Content) resume!
     */
    private fun downloadFileResumable(
        packKey: String,
        urlStr: String,
        partFile: File,
        minExpectedBytes: Long,
        onPercent: ((Int) -> Unit)?
    ): Boolean {
        var attempt = 0
        while (attempt < 4 && !cancelledPacks.contains(packKey)) {
            var conn: HttpURLConnection? = null
            try {
                val existingBytes = if (partFile.exists()) partFile.length() else 0L
                var currentUrl = urlStr
                var redirects = 0

                while (redirects < 7) {
                    val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                        instanceFollowRedirects = false // Handle cross-host HF -> CDN redirects explicitly & preserve Range!
                        connectTimeout = 20_000
                        readTimeout = 60_000
                        setRequestProperty("User-Agent", "Mozilla/5.0 (Android 14; XiaoxinPadPro12.7)")
                        setRequestProperty("Accept-Encoding", "identity")
                        if (existingBytes > 0L) {
                            setRequestProperty("Range", "bytes=$existingBytes-")
                        }
                    }
                    val code = c.responseCode
                    if (code in listOf(301, 302, 303, 307, 308)) {
                        val loc = c.getHeaderField("Location")
                        c.disconnect()
                        if (loc.isNullOrBlank()) break
                        currentUrl = if (loc.startsWith("http")) loc else URL(URL(currentUrl), loc).toString()
                        redirects++
                        continue
                    }
                    conn = c
                    break
                }

                val activeConn = conn ?: throw RuntimeException("Redirect failed")
                val code = activeConn.responseCode

                // 416 = Range Not Satisfiable (already fully downloaded!)
                if (code == 416 && existingBytes >= minExpectedBytes) {
                    activeConn.disconnect()
                    onPercent?.invoke(100)
                    return true
                }

                if (code != 200 && code != 206) {
                    activeConn.disconnect()
                    attempt++
                    Thread.sleep(1500L * attempt)
                    continue
                }

                val isResuming = (code == 206 && existingBytes > 0L)
                val startOffset = if (isResuming) existingBytes else 0L
                val contentLen = activeConn.contentLengthLong
                val expectedTotal = if (contentLen > 0L) startOffset + contentLen else -1L

                var totalWritten = startOffset
                var lastPct = -1
                val buf = ByteArray(65_536)

                activeConn.inputStream.use { input ->
                    BufferedOutputStream(FileOutputStream(partFile, isResuming), 65_536).use { out ->
                        var r: Int
                        while (input.read(buf).also { r = it } != -1) {
                            if (cancelledPacks.contains(packKey)) {
                                out.flush()
                                return false
                            }
                            out.write(buf, 0, r)
                            totalWritten += r
                            if (onPercent != null && expectedTotal > 0L) {
                                val pct = ((totalWritten * 100L) / expectedTotal).toInt().coerceIn(0, 100)
                                if (pct != lastPct) {
                                    lastPct = pct
                                    onPercent(pct)
                                }
                            }
                        }
                        out.flush()
                    }
                }
                activeConn.disconnect()

                val finalLen = partFile.length()
                val exactMatch = (expectedTotal <= 0L || finalLen == expectedTotal)
                if (exactMatch && finalLen >= minExpectedBytes) {
                    return true
                }
            } catch (_: Throwable) {
                runCatching { conn?.disconnect() }
            }

            attempt++
            if (attempt < 4 && !cancelledPacks.contains(packKey)) {
                try { Thread.sleep(1500L * attempt) } catch (_: InterruptedException) { break }
            }
        }
        return false
    }

    private fun generateTokensTxt(jsonFile: File, outTokens: File): Boolean {
        return try {
            val root = JSONObject(jsonFile.readText(Charsets.UTF_8))
            val mapObj = root.getJSONObject("phoneme_id_map")
            val seenCodepoints = HashSet<Int>()
            val sb = StringBuilder(2048)
            var validLines = 0
            val keys = mapObj.keys()
            while (keys.hasNext()) {
                val sym = keys.next()
                if (sym.isEmpty() || sym == "\n" || sym == "\r" || sym == "\t") continue
                if (sym.codePointCount(0, sym.length) != 1) continue
                val cp = sym.codePointAt(0)
                if (!seenCodepoints.add(cp)) continue
                val arr = mapObj.optJSONArray(sym) ?: continue
                if (arr.length() == 0) continue
                val id = arr.getInt(0)
                sb.append(sym).append(' ').append(id).append('\n')
                validLines++
            }
            if (validLines < 80) return false
            outTokens.writeText(sb.toString(), Charsets.UTF_8)
            outTokens.length() > 150L
        } catch (_: Throwable) {
            false
        }
    }

    private fun appendSherpaPiperProtobufMeta(
        onnxFile: File,
        numSpeakers: Int,
        sampleRate: Int
    ) {
        val entries = listOf(
            "model_type" to "vits",
            "comment" to "piper",
            "language" to "Vietnamese",
            "voice" to "vi",
            "has_espeak" to "1",
            "n_speakers" to numSpeakers.toString(),
            "sample_rate" to sampleRate.toString()
        )
        val baos = ByteArrayOutputStream(160)
        for ((k, v) in entries) {
            val kb = k.toByteArray(Charsets.UTF_8)
            val vb = v.toByteArray(Charsets.UTF_8)
            val entryLen = 2 + kb.size + 2 + vb.size
            baos.write(0x72)
            baos.write(entryLen)
            baos.write(0x0A)
            baos.write(kb.size)
            baos.write(kb)
            baos.write(0x12)
            baos.write(vb.size)
            baos.write(vb)
        }
        FileOutputStream(onnxFile, true).use { fos ->
            fos.write(baos.toByteArray())
        }
    }

    fun synthesizeSentence(
        context: Context,
        spec: NeuralVoiceSpec,
        rawSentence: String,
        speed: Float,
        tonePreset: VoiceTonePreset
    ): SynthesizedPcm? {
        if (!isPackInstalled(context, spec)) return null
        if (!ensureNativeJniAvailable()) return null
        val cleaned = preprocessVietnameseForStorytelling(rawSentence)
        if (cleaned.isBlank()) return null

        val generated = synchronized(engineLock) {
            try {
                val tts = getOrCreateEngineLocked(context, spec) ?: return null
                tts.generate(
                    text = cleaned,
                    sid = spec.speakerId.coerceIn(0, (spec.numSpeakersInPack - 1).coerceAtLeast(0)),
                    speed = speed.coerceIn(0.6f, 2.2f)
                )
            } catch (_: Throwable) {
                try { activeOfflineTts?.free() } catch (_: Throwable) {}
                activeOfflineTts = null
                loadedPackKey = null
                null
            }
        } ?: return null

        val samples = generated.samples
        val sr = generated.sampleRate.takeIf { it >= 8000 } ?: spec.sampleRate
        if (samples.isEmpty()) return null

        val pcm16 = applyStudioDspAndConvertToPcm16(samples, sr, tonePreset)
        return SynthesizedPcm(pcm16 = pcm16, sampleRate = sr)
    }

    private fun getOrCreateEngineLocked(context: Context, spec: NeuralVoiceSpec): OfflineTts? {
        if (loadedPackKey == spec.packKey && activeOfflineTts != null) {
            return activeOfflineTts
        }
        try { activeOfflineTts?.free() } catch (_: Throwable) {}
        activeOfflineTts = null
        loadedPackKey = null

        val espeakDir = ensureEspeakDataExtracted(context) ?: return null
        val dir = packDir(context, spec.packKey)
        val onnxFile = File(dir, "model.onnx")
        val tokensFile = File(dir, "tokens.txt")
        if (!onnxFile.exists() || !tokensFile.exists() || tokensFile.length() < 150L) return null

        if (!verifyOnnxModelHasSherpaMeta(onnxFile)) {
            runCatching { dir.deleteRecursively() }
            return null
        }

        return try {
            val vits = OfflineTtsVitsModelConfig(
                model = onnxFile.absolutePath,
                tokens = tokensFile.absolutePath,
                dataDir = espeakDir.absolutePath,
                noiseScale = 0.667f,
                noiseScaleW = 0.8f,
                lengthScale = 1.0f
            )
            val modelCfg = OfflineTtsModelConfig(
                vits = vits,
                numThreads = 4,
                debug = false,
                provider = "cpu"
            )
            val cfg = OfflineTtsConfig(
                model = modelCfg,
                maxNumSentences = 2,
                silenceScale = 0.22f
            )
            OfflineTts(assetManager = null, config = cfg).also { engine ->
                activeOfflineTts = engine
                loadedPackKey = spec.packKey
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun verifyOnnxModelHasSherpaMeta(onnxFile: File): Boolean {
        if (onnxFile.length() < 15_000_000L) return false
        return try {
            RandomAccessFile(onnxFile, "r").use { raf ->
                val head = ByteArray(4)
                if (raf.read(head) < 4 || head[0] != 0x08.toByte()) return@use false
                val tailLen = minOf(8192L, onnxFile.length()).toInt()
                raf.seek(onnxFile.length() - tailLen)
                val tailBytes = ByteArray(tailLen)
                raf.readFully(tailBytes)
                val tailAscii = String(tailBytes, Charsets.ISO_8859_1)
                tailAscii.contains("sample_rate") &&
                    tailAscii.contains("n_speakers") &&
                    tailAscii.contains("language") &&
                    tailAscii.contains("piper")
            }
        } catch (_: Throwable) {
            false
        }
    }

    fun preprocessVietnameseForStorytelling(raw: String): String {
        var s = raw
            .replace('“', '"')
            .replace('”', '"')
            .replace('‘', '\'')
            .replace('’', '\'')
            .replace('【', ' ')
            .replace('】', ',')
            .replace('「', '"')
            .replace('」', '"')
            .replace('『', '"')
            .replace('』', '"')
            .replace(Regex("[=*~_\\-]{3,}"), " ")
            .replace(Regex("\\.{2,}"), ". ")
            .replace(Regex("!{2,}"), "! ")
            .replace(Regex("\\?{2,}"), "? ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (s.length > 360) {
            s = s.take(360)
        }
        return s
    }

    private fun applyStudioDspAndConvertToPcm16(
        samples: FloatArray,
        sampleRate: Int,
        preset: VoiceTonePreset
    ): ShortArray {
        val n = samples.size
        val out = ShortArray(n)
        val fadeSamples = ((sampleRate * 0.008f).toInt()).coerceIn(32, (n / 4).coerceAtLeast(32))

        var lpPrev = 0f
        var prevIn = 0f

        for (i in 0 until n) {
            val x = samples[i].coerceIn(-1.2f, 1.2f)
            val shaped = when (preset) {
                VoiceTonePreset.NATURAL -> x * 1.05f
                VoiceTonePreset.WARM_RADIO -> {
                    lpPrev += 0.24f * (x - lpPrev)
                    (0.72f * x + 0.42f * lpPrev)
                }
                VoiceTonePreset.CLEAR_STUDIO -> {
                    val diff = x - prevIn
                    prevIn = x
                    (x * 1.04f + diff * 0.26f)
                }
            }

            var env = 1f
            if (i < fadeSamples) {
                env = 0.5f * (1f - cos(PI * i / fadeSamples).toFloat())
            } else if (i >= n - fadeSamples) {
                val rem = (n - 1 - i).coerceAtLeast(0)
                env = 0.5f * (1f - cos(PI * rem / fadeSamples).toFloat())
            }

            val v = shaped * env
            val limited = when {
                v > 0.96f -> 0.96f + 0.04f * ((v - 0.96f) / (1f + (v - 0.96f)))
                v < -0.96f -> -0.96f + 0.04f * ((v + 0.96f) / (1f - (v + 0.96f)))
                else -> v
            }.coerceIn(-1f, 1f)

            out[i] = (limited * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }

    fun releaseActiveEngine() {
        synchronized(engineLock) {
            try { activeOfflineTts?.free() } catch (_: Throwable) {}
            activeOfflineTts = null
            loadedPackKey = null
        }
    }
}
