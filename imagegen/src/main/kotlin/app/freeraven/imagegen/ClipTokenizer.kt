package app.freeraven.imagegen

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.Normalizer
import java.util.Locale

/**
 * OpenAI CLIP's text tokenizer (byte-level BPE, 49408 tokens), ported from its tokenizer.json. The Jeveration
 * decoder reads the prompt through CLIP, prepared as the WebGPU demo prepares it:
 * 1. lowercase, trim, collapse whitespace (the demo), then NFC (the tokenizer's normalizer);
 * 2. split into words: contractions, letter runs, single digits, other-symbol runs (spaces dropped);
 * 3. map each word's UTF-8 bytes to GPT-2's printable byte alphabet;
 * 4. BPE by merge rank, the last symbol of a word carrying "</w>";
 * 5. [start] ids [end], cut to 77 with the end token kept last, padded with 0 (open_clip's convention).
 */
class ClipTokenizer(tokenizerJson: String) {
    private val vocab: Map<String, Int>
    private val ranks: Map<Pair<String, String>, Int>
    private val cache = HashMap<String, List<Int>>()

    init {
        val model = Json.parseToJsonElement(tokenizerJson).jsonObject["model"]!!.jsonObject
        vocab = model["vocab"]!!.jsonObject.mapValues { it.value.jsonPrimitive.int }
        ranks = HashMap<Pair<String, String>, Int>(50_000).apply {
            model["merges"]!!.jsonArray.forEachIndexed { i, m ->
                val parts = m.jsonPrimitive.content.split(' ')
                put(parts[0] to parts[1], i)
            }
        }
    }

    /** Token ids: start, the words, end (before cutting and padding). */
    fun tokenize(text: String): List<Int> {
        val out = mutableListOf(START)
        val prepared = prepare(text)
        fun words(part: String) { for (word in WORD.findAll(part)) out += bpe(word.value) }
        // Special-token text in a prompt stays a special token, as in Hugging Face tokenizers.
        var at = 0
        for (m in SPECIAL.findAll(prepared)) {
            words(prepared.substring(at, m.range.first))
            out += if (m.value == START_TEXT) START else END
            at = m.range.last + 1
        }
        words(prepared.substring(at))
        out += END
        return out
    }

    /** Exactly 77 ids, as the decoder's CLIP text tower expects. */
    fun encode(text: String): LongArray {
        val ids = tokenize(text)
        val body = ids.take(Jev.CLIP_LEN).toMutableList()
        if (body.size == Jev.CLIP_LEN) body[Jev.CLIP_LEN - 1] = ids.last() // cut: keep the end token last
        return LongArray(Jev.CLIP_LEN) { i -> (body.getOrNull(i) ?: 0).toLong() }
    }

    private fun bpe(word: String): List<Int> = cache.getOrPut(word) {
        val bytes = word.toByteArray(Charsets.UTF_8)
        val symbols = bytes.map { BYTE_CHARS[it.toInt() and 0xFF].toString() }.toMutableList()
        symbols[symbols.lastIndex] = symbols.last() + "</w>"
        while (symbols.size > 1) {
            var best = -1
            var bestRank = Int.MAX_VALUE
            for (i in 0 until symbols.size - 1) {
                val r = ranks[symbols[i] to symbols[i + 1]] ?: continue
                if (r < bestRank) { bestRank = r; best = i }
            }
            if (best < 0) break
            // Merge every occurrence of this pair, left to right, as HF tokenizers' BPE does.
            val left = symbols[best]
            val right = symbols[best + 1]
            val merged = mutableListOf<String>()
            var i = 0
            while (i < symbols.size) {
                if (i < symbols.size - 1 && symbols[i] == left && symbols[i + 1] == right) { merged += left + right; i += 2 }
                else { merged += symbols[i]; i++ }
            }
            symbols.clear(); symbols += merged
        }
        symbols.map { vocab[it] ?: END } // unk_token is <|endoftext|>
    }

    companion object {
        const val START = 49406
        const val END = 49407
        private const val START_TEXT = "<|startoftext|>"
        private const val END_TEXT = "<|endoftext|>"
        private val SPECIAL = Regex("<\\|startoftext\\|>|<\\|endoftext\\|>")
        // tokenizer.json's Split pattern (behaviour Removed, inverted: the matches are the words).
        // ASCII \s is enough here: every other whitespace was collapsed to " " first.
        private val WORD = Regex("'s|'t|'re|'ve|'m|'ll|'d|[\\p{L}]+|[\\p{N}]|[^\\s\\p{L}\\p{N}]+")

        /** The demo's preparation and the tokenizer's normalizer: lowercase, collapse whitespace, trim, NFC. */
        fun prepare(text: String): String {
            val lower = text.lowercase(Locale.ROOT)
            val sb = StringBuilder(lower.length)
            var space = false
            for (ch in lower) {
                if (ch.isWhitespace() || ch == ' ' || ch == ' ' || ch == ' ' || ch == '﻿') { space = true; continue }
                if (space && sb.isNotEmpty()) sb.append(' ')
                space = false
                sb.append(ch)
            }
            return Normalizer.normalize(sb.toString(), Normalizer.Form.NFC)
        }

        /** GPT-2's byte → printable character table used by byte-level BPE. */
        private val BYTE_CHARS: CharArray = CharArray(256).also { table ->
            val printable = (33..126) + (161..172) + (174..255)
            for (b in printable) table[b] = b.toChar()
            var n = 0
            for (b in 0 until 256) if (b !in printable) { table[b] = (256 + n).toChar(); n++ }
        }
    }
}
