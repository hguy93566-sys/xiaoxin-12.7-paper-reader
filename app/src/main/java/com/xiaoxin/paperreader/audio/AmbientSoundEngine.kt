package com.xiaoxin.paperreader.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

enum class AmbientSoundType(val displayName: String, val shortLabel: String) {
    OFF("Tắt âm thanh nền", "🔇 Nền: Tắt"),
    RAIN_ROOF("🌧 Mưa rơi hiên nhà (Êm dịu)", "🌧 Mưa rơi"),
    FIREPLACE("🔥 Lò sưởi củi đêm đông", "🔥 Lò sưởi"),
    OCEAN_WAVES("🌊 Sóng biển đêm tĩnh lặng", "🌊 Sóng biển"),
    BROWN_FOCUS("☕ Không gian tĩnh (Brown Noise)", "☕ Tĩnh tâm");

    companion object {
        fun fromName(name: String?): AmbientSoundType =
            entries.firstOrNull { it.name == name } ?: OFF
    }
}

class AmbientSoundEngine {

    @Volatile
    private var running = false
    @Volatile
    private var currentType: AmbientSoundType = AmbientSoundType.OFF
    @Volatile
    private var baseVolume: Float = 0.28f
    @Volatile
    private var fadeMultiplier: Float = 1.0f

    private var workerThread: Thread? = null
    private var audioTrack: AudioTrack? = null

    fun setSound(type: AmbientSoundType, volumePercent: Int = 28) {
        baseVolume = (volumePercent.coerceIn(0, 100) / 100f) * 0.55f
        currentType = type
        if (type == AmbientSoundType.OFF) {
            stop()
        } else if (!running) {
            startLoop()
        }
        updateTrackGain()
    }

    fun setVolumePercent(volumePercent: Int) {
        baseVolume = (volumePercent.coerceIn(0, 100) / 100f) * 0.55f
        updateTrackGain()
    }

    fun setFadeMultiplier(mult: Float) {
        fadeMultiplier = mult.coerceIn(0f, 1f)
        updateTrackGain()
    }

    private fun updateTrackGain() {
        val gain = (baseVolume * fadeMultiplier).coerceIn(0f, 1f)
        runCatching { audioTrack?.setVolume(gain) }
    }

    private fun startLoop() {
        stop()
        running = true
        workerThread = Thread({
            val sampleRate = 24_000
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(4096)

            val track = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(minBuf * 2)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return@Thread

            audioTrack = track
            updateTrackGain()
            runCatching { track.play() }

            val chunkSamples = 2048
            val pcm = ShortArray(chunkSamples)
            val rng = Random(2026)

            var brown = 0.0
            var lowPass1 = 0.0
            var lowPass2 = 0.0
            var wavePhase = 0.0
            var dropEnv = 0.0
            var crackleEnv = 0.0

            while (running) {
                val mode = currentType
                if (mode == AmbientSoundType.OFF) break

                for (i in 0 until chunkSamples) {
                    val white = rng.nextDouble(-1.0, 1.0)
                    val sample: Double = when (mode) {
                        AmbientSoundType.BROWN_FOCUS -> {
                            brown = (brown + 0.025 * white) / 1.025
                            (brown * 3.2).coerceIn(-0.95, 0.95)
                        }
                        AmbientSoundType.RAIN_ROOF -> {
                            // Soft pink-brown rain curtain + gentle distant roof pattering
                            lowPass1 = lowPass1 * 0.86 + white * 0.14
                            lowPass2 = lowPass2 * 0.94 + lowPass1 * 0.06
                            if (rng.nextInt(1500) == 0) {
                                dropEnv = rng.nextDouble(0.18, 0.42)
                            }
                            dropEnv *= 0.988
                            val drop = white * dropEnv * 0.55
                            ((lowPass1 * 0.45 + lowPass2 * 0.55) * 1.45 + drop).coerceIn(-0.95, 0.95)
                        }
                        AmbientSoundType.FIREPLACE -> {
                            // Warm low hearth rumble + organic wood crackle pops
                            brown = (brown + 0.018 * white) / 1.018
                            if (rng.nextInt(950) == 0) {
                                crackleEnv = rng.nextDouble(0.28, 0.72)
                            }
                            crackleEnv *= 0.965
                            val snap = white * crackleEnv * 0.65
                            (brown * 2.3 + snap).coerceIn(-0.95, 0.95)
                        }
                        AmbientSoundType.OCEAN_WAVES -> {
                            // Slow 0.11 Hz breathing surf cycle
                            wavePhase += (2.0 * PI * 0.11) / sampleRate
                            if (wavePhase > 2.0 * PI) wavePhase -= 2.0 * PI
                            val swell = 0.32 + 0.68 * (0.5 + 0.5 * sin(wavePhase))
                            lowPass1 = lowPass1 * 0.91 + white * 0.09
                            (lowPass1 * swell * 2.1).coerceIn(-0.95, 0.95)
                        }
                        AmbientSoundType.OFF -> 0.0
                    }
                    pcm[i] = (sample * 24_000.0).toInt().coerceIn(-32767, 32767).toShort()
                }

                val written = runCatching { track.write(pcm, 0, chunkSamples) }.getOrDefault(-1)
                if (written < 0) break
            }

            runCatching {
                track.stop()
                track.release()
            }
            if (audioTrack === track) audioTrack = null
        }, "PaperAmbientAudio").apply {
            isDaemon = true
            start()
        }
    }

    fun stop() {
        running = false
        workerThread?.interrupt()
        workerThread = null
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
        }
    }
}
