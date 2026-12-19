package io.github.ethanbird.senseime.service

import io.github.ethanbird.senseime.core.Candidate
import io.github.ethanbird.senseime.core.CandidateMatchKind
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.ln

/** Evaluation only. The probe has no reference to the editor, candidate session or user dictionary. */
internal class WordOrderShadow(private val open: () -> InputStream) : AutoCloseable {
    private var model: WordTrigrams? = null
    @Volatile private var failed = false
    private var comparisons = 0
    private var changed = 0
    private var micros = 0L
    private val runner = LatestOnlyTaskRunner<List<String>, Pair<Int, Long>>(
        threadName = "sense-word-shadow",
        work = { texts, current ->
            val lm = model ?: open().use(WordTrigrams::load).also { model = it }
            val start = System.nanoTime()
            val best = lm.best(texts, current)
            best to (System.nanoTime() - start) / 1000L
        },
        deliver = { _, _, result -> synchronized(this) {
            if (result.first >= 0) {
                comparisons++
                if (result.first > 0) changed++
                micros += result.second
            }
        } },
        fail = { _, _, _ -> failed = true },
    )

    fun observe(candidates: List<Candidate>) {
        if (failed) return
        val texts = WordTrigrams.eligible(candidates)
        if (texts.size > 1) runner.submit(texts)
    }

    @Synchronized fun summary() =
        "wordShadow compared=$comparisons changed=$changed meanUs=${micros / comparisons.coerceAtLeast(1)} failed=$failed"

    fun invalidate() = runner.invalidate()
    override fun close() = runner.close()
}

/** SWT1, immutable primitive transition tables. Word IDs 0/1/2 are UNK/BOS/EOS. */
internal class WordTrigrams private constructor(
    private val tokens: Map<String, Int>, private val counts: IntArray, private val total: Int,
    private val pairs: Table, private val triples: Table,
) {
    private class Table(val keys: LongArray, val values: IntArray) {
        operator fun get(key: Long): Int {
            val i = keys.binarySearch(key)
            return if (i < 0) 0 else values[i]
        }
    }

    fun best(texts: List<String>, current: () -> Boolean = { true }): Int {
        if (texts.size !in 2..6) return -1
        var winner = 0
        var high = Double.NEGATIVE_INFINITY
        for ((i, text) in texts.withIndex()) {
            if (!current() || text.length !in 4..24 || text.length != texts[0].length) return -1
            val value = score(text) ?: return -1
            if (value > high) { high = value; winner = i }
        }
        return winner
    }

    // Forward maximum-match segmentation. Skip the comparison on OOV instead of rewarding unknowns.
    private fun score(text: String): Double? {
        var a = 1
        var b = 1
        var pos = 0
        var sum = 0.0
        while (pos <= text.length) {
            var c = 2
            if (pos < text.length) {
                var end = minOf(pos + 8, text.length)
                while (end > pos && text.substring(pos, end) !in tokens) end--
                if (end == pos) return null
                c = tokens.getValue(text.substring(pos, end))
                pos = end
            } else pos++
            val base = (counts[c] + 0.1) / (total + counts.size * 0.1)
            val bc = (b.toLong() shl 16) or c.toLong()
            val ab = (a.toLong() shl 16) or b.toLong()
            val prior = if (b == 1) counts[2] else counts[b]
            val pair = (pairs[bc] + 12 * base) / (prior + 12)
            val history = if (a == 1 && b == 1) counts[2] else pairs[ab]
            val probability = if (history == 0) pair else
                (triples[(ab shl 16) or c.toLong()] + 6 * pair) / (history + 6)
            sum += ln(probability)
            a = b
            b = c
        }
        return sum
    }

    companion object {
        const val ASSET = "pinyin_word_shadow.swt"
        private const val SIZE = 1146982
        private const val SHA = "a84463cf189395bf1f400d9c4d121a67b496960f054fc8adc327583abb714db9"

        fun eligible(candidates: List<Candidate>): List<String> {
            val length = candidates.firstOrNull()?.text?.length ?: return emptyList()
            if (length !in 4..24) return emptyList()
            return candidates.asSequence().take(6).takeWhile {
                (it.matchKind == CandidateMatchKind.BASE_COMPOSED || it.matchKind == CandidateMatchKind.BASE_EXACT) &&
                    it.canonicalCode == null && it.text.length == length && it.text.all { ch -> ch.code in 0x3400..0x9fff }
            }.map { it.text }.distinct().toList()
        }

        fun load(stream: InputStream): WordTrigrams {
            val raw = ByteArray(SIZE)
            java.io.DataInputStream(stream).readFully(raw)
            require(stream.read() == -1)
            require(MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it) } == SHA)
            val input = ByteBuffer.wrap(raw)
            require(input.int == 0x53575431)
            val counts = IntArray(input.int.also { require(it in 4..16003) })
            val total = input.int
            val words = HashMap<String, Int>(22000)
            for (i in counts.indices) {
                val n = input.get().toInt() and 255
                counts[i] = input.int
                if (i >= 3) words[ByteArray(n).also { input.get(it) }.decodeToString()] = i
            }
            fun table(): Table {
                val size = input.int.also { require(it in 1..input.remaining() / 12) }
                val keys = LongArray(size)
                val values = IntArray(size)
                for (i in keys.indices) {
                    keys[i] = input.long
                    values[i] = input.int
                    require(i == 0 || keys[i] > keys[i - 1])
                }
                return Table(keys, values)
            }
            val lm = WordTrigrams(words, counts, total, table(), table())
            require(!input.hasRemaining() && counts.sum() == total)
            return lm
        }
    }
}

/** Process-local, bounded, and intentionally text-free. Times end at UI publication, not scanout. */
internal class CandidateLatency {
    private val buckets = Array(2) { LongArray(256) }
    private val used = IntArray(2)
    @Synchronized fun record(short: Boolean, elapsedNanos: Long) {
        val index = if (short) 0 else 1
        val ring = buckets[index]
        ring[used[index]++ and 255] = elapsedNanos.coerceAtLeast(0) / 1000
    }
    @Synchronized fun summary(): String = buckets.indices.joinToString(" ") { i ->
        val n = minOf(used[i], 256)
        val samples = buckets[i].copyOf(n).sortedArray()
        fun percentile(p: Int) = if (n == 0) "-" else samples[(n * p + 99) / 100 - 1].toString()
        (if (i == 0) "short" else "long") + "[n=$n p50Us=${percentile(50)} p95Us=${percentile(95)}]"
    }
}
