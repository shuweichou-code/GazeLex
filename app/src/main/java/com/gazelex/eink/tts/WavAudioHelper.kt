package com.gazelex.eink.tts

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/**
 * Pure Kotlin audio utilities for wrapping Gemini raw PCM (audio/L16;codec=pcm;rate=24000)
 * into standard RIFF WAV files for instant Android MediaPlayer playback and offline disk caching.
 */
object WavAudioHelper {

    private val rateRegex = Regex("rate=(\\d+)", RegexOption.IGNORE_CASE)

    fun parseSampleRate(mimeType: String, defaultRate: Int = 24_000): Int {
        val m = rateRegex.find(mimeType) ?: return defaultRate
        return m.groupValues[1].toIntOrNull()?.coerceIn(8_000, 96_000) ?: defaultRate
    }

    fun isRawPcm(mimeType: String): Boolean {
        val lower = mimeType.lowercase()
        return lower.contains("pcm") || lower.contains("l16")
    }

    /**
     * Wraps raw signed 16-bit little-endian PCM bytes with a standard 44-byte RIFF/WAVE header.
     */
    fun pcmToWav(
        pcmData: ByteArray,
        sampleRate: Int = 24_000,
        channels: Int = 1,
        bitsPerSample: Int = 16
    ): ByteArray {
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = (channels * (bitsPerSample / 8)).toShort()
        val dataSize = pcmData.size
        val chunkSize = 36 + dataSize

        val out = ByteArray(44 + dataSize)
        val buf = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)

        // RIFF header
        buf.put('R'.code.toByte()).put('I'.code.toByte()).put('F'.code.toByte()).put('F'.code.toByte())
        buf.putInt(chunkSize)
        buf.put('W'.code.toByte()).put('A'.code.toByte()).put('V'.code.toByte()).put('E'.code.toByte())

        // fmt sub-chunk
        buf.put('f'.code.toByte()).put('m'.code.toByte()).put('t'.code.toByte()).put(' '.code.toByte())
        buf.putInt(16) // PCM sub-chunk size
        buf.putShort(1) // AudioFormat = 1 (PCM)
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign)
        buf.putShort(bitsPerSample.toShort())

        // data sub-chunk
        buf.put('d'.code.toByte()).put('a'.code.toByte()).put('t'.code.toByte()).put('a'.code.toByte())
        buf.putInt(dataSize)
        buf.put(pcmData)
        return out
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
