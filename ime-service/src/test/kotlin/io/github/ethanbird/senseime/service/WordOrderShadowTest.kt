package io.github.ethanbird.senseime.service

import io.github.ethanbird.senseime.core.*
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WordOrderShadowTest {
    private val assets get() = RuntimeEnvironment.getApplication().assets
    private val root get() = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test fun corruptMissingAndCancelledComparisonsNeverReachTheKeyboard() {
        val bytes = assets.open(WordTrigrams.ASSET).use { it.readBytes() }
        val model = WordTrigrams.load(bytes.inputStream())
        val candidates = listOf("我喜欢你", "你喜欢我")
        assertTrue(model.best(candidates) in 0..1)
        assertEquals(-1, model.best(candidates) { false })
        assertEquals(-1, model.best(listOf("我喜欢你", "你喜欢x")))
        val personal = listOf(Candidate(candidates[0], matchKind = CandidateMatchKind.USER_FULL),
            Candidate(candidates[1]))
        assertTrue(WordTrigrams.eligible(personal).isEmpty())
        assertThrows(IOException::class.java) { WordTrigrams.load(bytes.inputStream(0, 42)) }
        bytes[100] = (bytes[100].toInt() xor 42).toByte()
        assertThrows(IllegalArgumentException::class.java) { WordTrigrams.load(bytes.inputStream()) }
    }

    @Test fun latencyContainsOnlyTheLatest256CompletedTimingsPerLengthGroup() {
        val stats = CandidateLatency()
        repeat(10) { stats.record(true, 1_000_000L) }
        repeat(256) { stats.record(true, (it + 1) * 1000L) }
        assertEquals("short[n=256 p50Us=128 p95Us=244] long[n=0 p50Us=- p95Us=-]", stats.summary())
    }

    @Test fun replayTheFixedDailySplitAlongsideTheRealDecoderWithoutMutatingRanks() {
        val model = assets.open(WordTrigrams.ASSET).use(WordTrigrams::load)
        val bigrams = assets.open("pinyin_bigrams.bin").use(BinaryCharacterBigramModel::load)
        val base = BundledPinyinLexicon.load(bigrams) { assets.open(it) }
        val syllables = assets.open("pinyin_syllables.txt").bufferedReader().use { it.readLines().toSet() }
        val english = assets.open("english_lexicon.txt").use(EnglishLexicon::load)
        val decoder = ProductionPinyinDecoders.create(base, MemoryUserLexicon(), PinyinSyllableSegmenter(syllables),
            english, BundledPinyinLanguageModel.load { assets.open(it) }.model).fullPinyin
        val samples = File(root, "benchmarks/corpus/p2c-daily-mixture-v8/test.tsv")
            .readLines().filter { it.isNotBlank() && !it.startsWith('#') }.map { line ->
                val cols = line.split('\t')
                cols[1] to cols[2]
            } + File(root, "benchmarks/replay/word-shadow-v1.tsv").readLines()
                .filter { it.isNotBlank() && !it.startsWith('#') }.map { it.substringBefore('\t') to it.substringAfter('\t') }
        require(samples.size > 124)
        val report = File(root, ".artifacts/word-shadow-replay.tsv")
        report.parentFile.mkdirs()
        report.bufferedWriter().use { out ->
            out.appendLine("index\ttop1\tshadowTop1\ttop3\ttop10\tcompared\tchanged\tscoreUs")
            var comparisons = 0
            samples.forEachIndexed { index, (query, gold) ->
                val words = decoder.decodeProgressively(PinyinComposition(remainingPinyin = query), "", 255).wholeCandidates
                val items = SemanticCandidateMixer.merge(
                    CuratedLexicalCandidateCatalog.merge(query, words, 255), SemanticCandidateCatalog.suggest(query), 255)
                val before = items.toList()
                val t = System.nanoTime()
                val texts = WordTrigrams.eligible(items)
                val best = model.best(texts)
                val elapsed = (System.nanoTime() - t) / 1000L
                assertEquals(before, items)
                val pos = items.indexOfFirst { it.text == gold }
                if (best >= 0) comparisons++
                val flags = listOf(pos == 0, pos == best.coerceAtLeast(0), pos in 0..2, pos in 0..9,
                    best >= 0, best > 0)
                out.appendLine(index.toString() + "\t" + flags.joinToString("\t") { if (it) "1" else "0" } + "\t$elapsed")
            }
            assertTrue(comparisons > 0)
        }
    }
}
