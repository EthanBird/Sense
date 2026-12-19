package io.github.ethanbird.senseime.service

import java.time.LocalDateTime
import io.github.ethanbird.senseime.core.*
import io.github.ethanbird.senseime.config.TypingOptions
import org.junit.Assert.*
import org.junit.Test

class TypingPolicyTest {
    @Test fun voiceReviewNeverTruncatesExistingDraftOrRecognizedText() {
        val draft = AgentDraftBuffer(maxChars = 6)
        assertTrue(draft.insert("已有"))
        assertTrue(draft.canInsert("\n三个字"))
        assertFalse(draft.canInsert("\n四个汉字"))
        assertFalse(draft.insert("\n四个汉字"))
        assertEquals("已有", draft.text)
        assertTrue(draft.insert("\n三个字"))
        assertTrue(draft.undo())
        assertEquals("已有", draft.text)
    }

    @Test fun rulesAreReversibleAndPacksAreOptIn() {
        val base = TypingOptions()
        assertEquals("", TermPacks.merge(base))
        val technical = base.copy(technicalTerms = true)
        assertEquals(listOf("智能体"), TypingPolicy.expand(TermPacks.merge(technical), "zhinengti"))
        assertTrue(TypingPolicy.expand(TermPacks.merge(technical), "xianhuohuangjin").isEmpty())
        val rules = TypingPolicy.rules("cc=程彻", "zhinengti", "智能体", false)
        assertTrue(TypingPolicy.expand(TermPacks.merge(technical.copy(shortcuts = rules)), "zhinengti").isEmpty())
        assertEquals(listOf("其他", "智能体"), TypingPolicy.reorder(listOf("智能体", "其他"), rules, "zhinengti") { it })
        assertEquals("cc=程彻", TypingPolicy.rules(rules, "zhinengti", "智能体", null))
        val packed = TermPacks.merge(technical.copy(financeTerms = true))
        assertTrue(packed.lines().count { '=' in it } > 50)
        assertTrue(packed.lines().filter { it.isNotBlank() }.all { it.matches(Regex("[a-z]+=.+")) })
    }

    @Test fun contextOnlyAdjustsExactHomophonesAndNeverShortInput() {
        val names = listOf("城市", "诚实", "程式").map { Candidate(it, canonicalPinyin = "chengshi") }
        val hint = AssociationSuggestion("程式", 1f, AssociationSuggestionSource.CONTEXT_LANGUAGE_MODEL)
        assertEquals(listOf("城市", "程式", "诚实"), TypingPolicy.contextOrder(names, "chengshi", "编写") { listOf(hint) }.map { it.text })
        assertSame(names, TypingPolicy.contextOrder(names, "cs", "编写") { error("short spelling") })
        val mixed = names.toMutableList().also { it[1] = Candidate("Sense", matchKind = CandidateMatchKind.ENGLISH_EXACT) }
        assertSame(mixed, TypingPolicy.contextOrder(mixed, "chengshi", "编写") { error("English protected") })
        assertSame(names, TypingPolicy.contextOrder(names, "chengshi", "编写") { emptyList() })
    }

    @Test fun removingAnEntryAndUndoPreserveItsEvidenceWithoutOverwritingLaterLearning() {
        val store = MemoryUserLexicon()
        val phrase = store.record("chengche", "cc", "程彻")
        assertTrue(store.forget("chengche", "程彻"))
        assertTrue(store.undoForget(phrase))
        assertEquals(1, store.lookup("chengche", 10).single().useCount)
        store.record("chengche", "cc", "程彻")
        assertFalse(store.undoForget(phrase))
        assertEquals(2, store.personalEntries().single().useCount)
    }

    @Test fun reselectRetractsOnlyTheMostRecentAcceptanceAndRestoresExistingEvidence() {
        val store = MemoryUserLexicon()
        val initial = store.record("chengche", "cc", "澄澈")
        val extra = store.record("chengche", "cc", "澄澈", setOf("chengc"))
        assertFalse(store.retractLatest(initial))
        assertTrue(store.retractLatest(extra))
        assertEquals(initial, store.personalEntries().single())
        assertTrue(store.lookup("chengc", 3).isEmpty())
        assertFalse(store.retractLatest(extra))
        val newWord = store.record("chengche", "cc", "程彻")
        assertTrue(store.retractLatest(newWord))
        assertEquals(initial, store.personalEntries().single())
    }

    @Test fun graphemesAreDeletedAsOne() {
        for (unit in listOf("👨‍👩‍👧‍👦", "🇨🇳", "👍🏾", "🏳️‍🌈", "1️⃣", "é", "程", "\r\n")) {
            assertEquals(unit, unit.length, GraphemeDeletion.length("abc$unit"))
            val draft = AgentDraftBuffer()
            draft.insert("abc$unit")
            assertTrue(draft.deleteBackward())
            assertEquals("abc", draft.text)
            assertTrue(draft.undo())
            assertEquals("abc$unit", draft.text)
        }
        assertEquals(2, GraphemeDeletion.length("🇨🇳🇫"))
    }

    @Test fun privateClipAndOtpAreExcluded() {
        assertFalse(TypingPolicy.keepClip("abc", true))
        assertFalse(TypingPolicy.keepClip("银行验证码：123456，在十分钟内有效", false))
        assertFalse(TypingPolicy.keepClip(" 1234 ", false))
        assertTrue(TypingPolicy.keepClip("明天去图书馆", false))
    }

    @Test fun localShortcutsAndDoublePinyin() {
        val t = LocalDateTime.of(2026, 12, 19, 8, 9)
        assertEquals(listOf("2026-12-19 08:09"), TypingPolicy.expand("dt={日期} {时间}\ndt={日期} {时间}", "DT", t))
        assertTrue(TypingPolicy.expand("dt=日期", "d", t).isEmpty())
        assertEquals("nihao", FlyPinyin.decode("nihc"))
        assertEquals("chengche", FlyPinyin.decode("igie"))
        assertEquals("zhinengti", FlyPinyin.decode("vingti"))
        assertEquals("zhongguo", FlyPinyin.decode("vsgo"))
        assertEquals("xi'an", FlyPinyin.decode("xi'an"))
        assertEquals("mingtian", FlyPinyin.decode("mktm"))
    }
}
