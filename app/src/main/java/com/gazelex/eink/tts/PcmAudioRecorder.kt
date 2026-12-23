package com.gazelex.eink.tts

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lightweight 16kHz 16-bit mono PCM -> WAV microphone recorder for E-Ink readers.
 *
 * Works on HyRead Gaze and other Android e-readers even when Google Speech Services
 * (SpeechRecognizer) is NOT installed, allowing recorded WAV audio to be sent directly
 * to Gemini Free Tier multimodal audio for transcription, pronunciation scoring, and Toko roleplay.
 */
class PcmAudioRecorder(
    private val sampleRate: Int = 16_000,
    private val maxDurationSeconds: Int = 25
) {
    private val recording = AtomicBoolean(false)
    private var audioRecord: AudioRecord? = null
    private var recordThread: Thread? = null
    private var pcmBuffer = ByteArrayOutputStream()
    private var startTimeMs: Long = 0L

    val isRecording: Boolean
        get() = recording.get()

    @SuppressLint("MissingPermission")
    fun start(onAutoStopped: ((ByteArray, Int) -> Unit)? = null) {
        if (recording.get()) return

        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            throw IllegalStateException("無法初始化麥克風錄音（裝置不支援 16kHz 單聲道錄音）")
        }

        val bufferSize = (minBuf * 2).coerceAtLeast(4096)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("麥克風初始化失敗，請確認已開啟錄音權限且無其他程式佔用麥克風。")
        }

        pcmBuffer = ByteArrayOutputStream()
        audioRecord = recorder
        recording.set(true)
        startTimeMs = System.currentTimeMillis()
        recorder.startRecording()

        val maxBytes = sampleRate * 2 * maxDurationSeconds
        recordThread = Thread({
            val chunk = ByteArray(bufferSize)
            var hitLimit = false
            try {
                while (recording.get()) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        synchronized(pcmBuffer) {
                            pcmBuffer.write(chunk, 0, read)
                            if (pcmBuffer.size() >= maxBytes) {
                                hitLimit = true
                                recording.set(false)
                            }
                        }
                    } else if (read < 0) {
                        break
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                runCatching { recorder.release() }
                audioRecord = null
                if (hitLimit && onAutoStopped != null) {
                    val wav = buildCurrentWav()
                    val sec = ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt().coerceAtLeast(1)
                    onAutoStopped(wav, sec)
                }
            }
        }, "GazeLex-MicRecorder").apply { start() }
    }

    /**
     * Stops recording and returns (wavBytes, durationSeconds).
     */
    fun stop(): Pair<ByteArray, Int> {
        recording.set(false)
        runCatching { recordThread?.join(1500) }
        recordThread = null
        val elapsedSec = ((System.currentTimeMillis() - startTimeMs) / 1000L).toInt().coerceAtLeast(1)
        val wav = buildCurrentWav()
        return wav to elapsedSec
    }

    fun cancel() {
        recording.set(false)
        runCatching { recordThread?.join(500) }
        recordThread = null
        synchronized(pcmBuffer) { pcmBuffer.reset() }
    }

    private fun buildCurrentWav(): ByteArray {
        val pcmBytes = synchronized(pcmBuffer) { pcmBuffer.toByteArray() }
        if (pcmBytes.isEmpty()) return ByteArray(0)
        return WavAudioHelper.pcmToWav(
            pcmData = pcmBytes,
            sampleRate = sampleRate,
            channels = 1,
            bitsPerSample = 16
        )
    }
}
