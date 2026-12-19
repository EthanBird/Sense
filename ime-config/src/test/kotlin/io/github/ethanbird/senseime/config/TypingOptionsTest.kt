package io.github.ethanbird.senseime.config

import org.junit.Test
import org.junit.Assert.*

class TypingOptionsTest {
    @Test fun preservesSettingsDuringSchemeChangeAndReadsOldFiles() {
        val legacy = ImePreferencesCodec.decode("schema_version=1\n".encodeToByteArray())
        assertEquals(TypingOptions(), legacy.typing)
        val profile = legacy.copy(typing = TypingOptions(
            FeedbackMode.ACTIONS, KeyboardTheme.DARK, HandLayout.RIGHT, true, true, true, true,
            false, false, false, voiceReview = true, clipExpiryHours = 168,
            privateMode = true, doublePinyin = true, wordShadow = true, shortcuts = "chengche=程彻\nx=含有=等号",
        ))
        val restored = ImePreferencesCodec.decode(ImePreferencesCodec.encode(profile))
        assertEquals(profile, restored)
        assertEquals(profile.typing, restored.copy(chineseInputScheme = ChineseInputScheme.WUBI_86).typing)
    }
}
