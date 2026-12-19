package com.asterion.nexus

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.util.Locale
import java.util.UUID

/** Render a Knowledge script with an installed offline voice. The intermediate
 * is private and disposable. E06 still owns the final waveform, delivery and
 * accepted-edition processing. No engine prompt or automatic voice install. */
internal object NexusKnowledgeSpeech {
    private fun script(row: JSONObject): String {
        for (field in listOf("text", "script", "transcript", "lines", "paragraphs")) {
            (row.opt(field) as? String)?.takeIf(String::isNotBlank)?.let { return it }
            val lines = row.optJSONArray(field) ?: continue
            if (lines.length() > 0) return (0 until lines.length()).joinToString("\n") { i ->
                val line = lines.opt(i)
                requireNotNull((line as? String) ?: ((line as? JSONObject)?.opt("text") as? String)) {
                    "A Voice passage is missing its text."
                }
            }
        }
        error("Select Knowledge containing the text to read.")
    }

    private fun language(row: JSONObject, text: String): Locale {
        val tag = (row.opt("language") as? String)?.replace('_', '-')?.trim().orEmpty()
        if (tag.isNotEmpty() && tag != "auto") {
            val result = Locale.forLanguageTag(tag)
            require(result.language.isNotEmpty()) { "Invalid Voice language in Knowledge." }
            return result
        }
        return when {
            text.any { it in '\u3040'..'\u30ff' } -> Locale.JAPANESE
            text.any { it in '\uac00'..'\ud7af' } -> Locale.KOREAN
            text.any { it in '\u4e00'..'\u9fff' } -> Locale.CHINESE
            text.any { it in '\u0400'..'\u04ff' } -> Locale.forLanguageTag("ru")
            text.any { it in '\u0600'..'\u06ff' } -> Locale.forLanguageTag("ar")
            else -> Locale.getDefault()
        }
    }

    private fun choose(engine: TextToSpeech, locale: Locale, name: String?): Voice? {
        val installed = engine.voices.orEmpty().filter {
            !it.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() &&
                it.locale.language == locale.language && (name == null || name == it.name)
        }
        return installed.maxWithOrNull(compareBy<Voice>(
            { it.locale == locale }, { it.locale.country == locale.country },
            { it.quality }, { -it.latency }, { it.name }))
    }

    // Only the engine's per-call limit applies. Prefer sentence then word
    // boundaries and never split the UTF-16 pair of a supplementary glyph.
    private fun passages(text: String): Sequence<String> = sequence {
        val limit = TextToSpeech.getMaxSpeechInputLength() - 1
        require(limit >= 2)
        var start = 0
        while (start < text.length) {
            var end = start + minOf(limit, text.length - start)
            if (end < text.length) {
                val window = end downTo start + limit / 2
                end = window.firstOrNull { text[it - 1] in ".!?。！？\n" }
                    ?: window.firstOrNull { text[it - 1].isWhitespace() } ?: end
                if (text[end - 1].isHighSurrogate()) end--
            }
            val part = text.substring(start, end)
            if (part.isNotBlank()) yield(part)
            start = end
        }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private suspend fun write(engine: TextToSpeech, passage: String, file: File): Boolean {
        val done = CompletableDeferred<Boolean>()
        val id = UUID.randomUUID().toString()
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                if (utteranceId == id) done.complete(true)
            }
            override fun onError(utteranceId: String?) {
                if (utteranceId == id) done.complete(false)
            }
            override fun onStop(utteranceId: String?, interrupted: Boolean) = onError(utteranceId)
        })
        val options = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS, "true")
        }
        if (engine.synthesizeToFile(passage, options, file, id) != TextToSpeech.SUCCESS) return false
        return withTimeoutOrNull(30_000L + passage.length * 250L) { done.await() } == true
    }

    /** Join the actual PCM chunks. Keeping the successive WAV headers would
     * cause playback to stop at the end of the first passage. */
    private class Wave(private val out: RandomAccessFile) {
        private var format: ByteArray? = null
        private fun RandomAccessFile.le32() = Integer.reverseBytes(readInt()).toLong() and 0xffffffffL
        private fun RandomAccessFile.mark(text: String) = writeBytes(text)
        private fun RandomAccessFile.size32(size: Long) {
            require(size in 0..0xffffffffL) { "Voice exceeds RIFF capacity." }
            writeInt(Integer.reverseBytes(size.toInt()))
        }

        suspend fun append(source: File) = RandomAccessFile(source, "r").use { input ->
            require(input.readInt() == 0x52494646 && input.le32() == input.length() - 8 &&
                input.readInt() == 0x57415645) { "The phone voice returned an incomplete WAV." }
            var found = false
            var copied = false
            val buffer = ByteArray(64 * 1024)
            while (input.filePointer + 8 <= input.length()) {
                val key = input.readInt()
                val count = input.le32()
                val next = input.filePointer + count
                require(next <= input.length()) { "Truncated speech chunk." }
                when (key) {
                    0x666d7420 -> {
                        require(!found && count >= 16)
                        val spec = ByteArray(16).also { input.readFully(it) }
                        if (format == null) {
                            format = spec
                            out.mark("RIFF")
                            out.size32(0)
                            out.mark("WAVEfmt ")
                            out.size32(16)
                            out.write(spec)
                            out.mark("data")
                            out.size32(0)
                        } else require(spec.contentEquals(format)) { "Voice format changed between passages." }
                        found = true
                    }
                    0x64617461 -> {
                        require(found && count > 0)
                        require(out.length() + count - 8 <= 0xffffffffL) { "Voice exceeds RIFF capacity." }
                        while (input.filePointer < next) {
                            currentCoroutineContext().ensureActive()
                            val n = minOf(next - input.filePointer, buffer.size.toLong()).toInt()
                            input.readFully(buffer, 0, n)
                            out.write(buffer, 0, n)
                        }
                        copied = true
                    }
                }
                input.seek(next + count % 2)
            }
            require(copied) { "The local voice returned no samples." }
        }

        fun finish() {
            require(format != null && out.length() > 44)
            out.seek(4)
            out.size32(out.length() - 8)
            out.seek(40)
            out.size32(out.length() - 44)
            out.fd.sync()
        }
    }

    suspend fun render(context: Context, knowledge: JSONObject, directory: File): File? =
        withContext(Dispatchers.IO) {
            val text = script(knowledge)
            require(text.isNotBlank())
            val locale = language(knowledge, text)
            val requested = (knowledge.opt("voiceName") as? String)?.takeIf { it.isNotBlank() }
            val ready = CompletableDeferred<Int>()
            val engine = try {
                TextToSpeech(context.applicationContext) { ready.complete(it) }
            } catch (_: IllegalStateException) { return@withContext null }
            try {
                if (withTimeoutOrNull(15_000L) { ready.await() } != TextToSpeech.SUCCESS) return@withContext null
                val voice = choose(engine, locale, requested)
                require(requested == null || voice != null) { "The selected offline voice is unavailable." }
                if (voice == null || engine.setVoice(voice) != TextToSpeech.SUCCESS) return@withContext null
                require(engine.voice?.name == voice.name) { "The installed voice changed." }
                val rate = knowledge.optDouble("rate", 1.0).toFloat()
                val pitch = knowledge.optDouble("pitch", 1.0).toFloat()
                require(rate.isFinite() && rate > 0f && pitch.isFinite() && pitch > 0f)
                require(engine.setSpeechRate(rate) == TextToSpeech.SUCCESS &&
                    engine.setPitch(pitch) == TextToSpeech.SUCCESS) { "The local voice rejected the requested delivery." }
                val merged = File.createTempFile("utterance-", ".wav", directory)
                var complete = false
                try {
                    RandomAccessFile(merged, "rw").use { destination ->
                        val wave = Wave(destination)
                        for (passage in passages(text)) {
                            currentCoroutineContext().ensureActive()
                            val part = File.createTempFile("passage-", ".wav", directory)
                            try {
                                if (!write(engine, passage, part)) return@withContext null
                                wave.append(part)
                            } finally { part.delete() }
                        }
                        wave.finish()
                    }
                    complete = true
                    merged
                } finally { if (!complete) merged.delete() }
            } finally {
                try { engine.stop() } finally { engine.shutdown() }
            }
        }
}
