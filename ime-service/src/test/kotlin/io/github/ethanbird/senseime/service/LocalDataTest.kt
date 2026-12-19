package io.github.ethanbird.senseime.service

import android.content.Context
import io.github.ethanbird.senseime.core.PinyinSyllableSegmenter
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalDataTest {
    @Test fun historyMigratesDropsSecretsExpiresAndKeepsPinnedAcrossReopen() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("sense_clipboard_history", Context.MODE_PRIVATE).edit()
            .clear().putString("items", """["旧内容","验证码：975311","123456"]""").commit()
        val shelf = ClipShelf(context)
        val now = System.currentTimeMillis()
        assertEquals(listOf("旧内容"), shelf.read(24, now).map { it.text })
        shelf.capture("私密", now, true, 24, now)
        shelf.capture("已过期", now - 3600001, false, 1, now)
        shelf.capture("保留", now, false, 1, now)
        shelf.toggle("保留", 24)
        assertEquals(listOf("保留", "旧内容"), shelf.read(24).map { it.text })
        assertEquals(listOf("保留"), ClipShelf(context).read(1, now + 3600001).map { it.text })
        shelf.delete(null, 24)
        assertEquals("保留", shelf.read(24).single().text)
        shelf.delete("保留", 24)
        shelf.capture("保留", now - 1, false, 24, now)
        assertTrue(shelf.read(24).isEmpty())
    }

    @Test fun importAcceptsFullPinyinAndRejectsAbbreviationsAndNonHan() {
        val segmenter = PinyinSyllableSegmenter(setOf("cheng", "che", "zhi", "neng", "ti"))
        assertEquals("cc", LocalDataActivity.parseWord("ChengChe", "程彻", segmenter)?.initials)
        assertEquals("znt", LocalDataActivity.parseWord("zhinengti", "智能体", segmenter)?.initials)
        assertNull(LocalDataActivity.parseWord("cc", "程彻", segmenter))
        assertNull(LocalDataActivity.parseWord("chengche", "x1", segmenter))
        assertNull(LocalDataActivity.parseWord("chengche", "程", segmenter))
    }

    @Test fun emojiPinsAndRecentsUseDifferentNamespaces() {
        val history = PaletteHistory(RuntimeEnvironment.getApplication())
        history.change(true, "😀", false)
        history.change(true, "🦉", true)
        history.change(false, "。", true)
        assertEquals(listOf("🦉", "😀"), history.items(true))
        assertEquals(listOf("。"), history.items(false))
        history.change(true, "🦉", true)
        assertEquals(listOf("😀"), history.items(true))
    }
}
