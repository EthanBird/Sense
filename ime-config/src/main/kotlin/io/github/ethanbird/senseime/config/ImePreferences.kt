package io.github.ethanbird.senseime.config

/** Chinese spelling/shape scheme. Geometry is derived separately by the keyboard surface. */
enum class ChineseInputScheme {
    PINYIN_QWERTY,
    PINYIN_T9,
    WUBI_86,
}

enum class WubiAutoCommitMode {
    OFF,
    UNIQUE_AT_4,
    RIME_STYLE,
}

enum class FeedbackMode { SYSTEM, ACTIONS, OFF }
enum class KeyboardTheme { SYSTEM, LIGHT, DARK, CONTRAST }
enum class HandLayout { FULL, LEFT, RIGHT }

data class TypingOptions(
    val feedback: FeedbackMode = FeedbackMode.SYSTEM,
    val theme: KeyboardTheme = KeyboardTheme.SYSTEM,
    val hand: HandLayout = HandLayout.FULL,
    val sound: Boolean = false,
    val preview: Boolean = false,
    val reduceMotion: Boolean = false,
    val numberRow: Boolean = false,
    val spaceCursor: Boolean = true,
    val associations: Boolean = true,
    val clipboard: Boolean = true,
    val voiceReview: Boolean = false,
    val clipExpiryHours: Int = 24,
    val privateMode: Boolean = false,
    val doublePinyin: Boolean = false,
    val shortcuts: String = "",
    val pairSymbols: Boolean = true,
    val edgeDp: Int = 0,
    val technicalTerms: Boolean = false,
    val financeTerms: Boolean = false,
    val wordShadow: Boolean = false,
)

/** Versioned preferences shared by the settings and isolated IME processes. */
data class ImePreferencesV1(
    val chineseInputScheme: ChineseInputScheme = ChineseInputScheme.PINYIN_QWERTY,
    val wubiAutoCommitMode: WubiAutoCommitMode = WubiAutoCommitMode.RIME_STYLE,
    val portraitKeyboardHeightDp: Int = KeyboardHeightPolicy.DEFAULT_PORTRAIT_HEIGHT_DP,
    val landscapeKeyboardHeightDp: Int = KeyboardHeightPolicy.DEFAULT_LANDSCAPE_HEIGHT_DP,
    val t9SideSymbols: List<String> = T9SideSymbolPolicy.DEFAULT_SYMBOLS,
    val typing: TypingOptions = TypingOptions(),
) {
    init {
        KeyboardHeightPolicy.requireValid(portraitKeyboardHeightDp, "portraitKeyboardHeightDp")
        KeyboardHeightPolicy.requireValid(landscapeKeyboardHeightDp, "landscapeKeyboardHeightDp")
        T9SideSymbolPolicy.requireValid(t9SideSymbols)
    }

    val schemaVersion: Int
        get() = SCHEMA_VERSION

    companion object {
        const val SCHEMA_VERSION = 1
        val DEFAULT = ImePreferencesV1()
    }
}

/** Deterministic, dependency-free wire format kept small enough to re-read at every editor start. */
object ImePreferencesCodec {
    fun encode(value: ImePreferencesV1): ByteArray = buildString {
        append("schema_version=").append(value.schemaVersion).append('\n')
        append("chinese_input_scheme=").append(value.chineseInputScheme.name).append('\n')
        append("wubi_auto_commit_mode=").append(value.wubiAutoCommitMode.name).append('\n')
        append("portrait_keyboard_height_dp=").append(value.portraitKeyboardHeightDp).append('\n')
        append("landscape_keyboard_height_dp=").append(value.landscapeKeyboardHeightDp).append('\n')
        append("t9_side_symbols=").append(encodeSymbols(value.t9SideSymbols)).append('\n')
        if (value.typing != TypingOptions()) with(value.typing) {
            appendLine("feedback=$feedback")
            appendLine("theme=$theme")
            appendLine("hand=$hand")
            appendLine("sound=$sound")
            appendLine("preview=$preview")
            appendLine("reduce_motion=$reduceMotion")
            appendLine("number_row=$numberRow")
            appendLine("space_cursor=$spaceCursor")
            appendLine("associations=$associations")
            appendLine("clipboard=$clipboard")
            appendLine("voice_review=$voiceReview")
            appendLine("clip_expiry=$clipExpiryHours")
            appendLine("private_mode=$privateMode")
            appendLine("double_pinyin=$doublePinyin")
            appendLine("pair_symbols=$pairSymbols")
            appendLine("edge_dp=$edgeDp")
            appendLine("technical_terms=$technicalTerms")
            appendLine("finance_terms=$financeTerms")
            appendLine("word_shadow=$wordShadow")
            if (shortcuts.isNotEmpty()) appendLine("shortcuts=" +
                java.util.Base64.getEncoder().encodeToString(shortcuts.encodeToByteArray()))
        }
    }.encodeToByteArray()

    fun decode(bytes: ByteArray): ImePreferencesV1 {
        val values = LinkedHashMap<String, String>()
        bytes.decodeToString().lineSequence().forEach { line ->
            if (line.isBlank()) return@forEach
            val separator = line.indexOf('=')
            require(separator > 0 && separator < line.lastIndex) { "Malformed IME preference" }
            val key = line.substring(0, separator)
            require(values.put(key, line.substring(separator + 1)) == null) {
                "Duplicate IME preference: $key"
            }
        }
        require(values["schema_version"]?.toIntOrNull() == ImePreferencesV1.SCHEMA_VERSION) {
            "Unsupported IME preference schema"
        }
        return ImePreferencesV1(
            typing = TypingOptions(
                feedback = values["feedback"]?.let(FeedbackMode::valueOf) ?: FeedbackMode.SYSTEM,
                theme = values["theme"]?.let(KeyboardTheme::valueOf) ?: KeyboardTheme.SYSTEM,
                hand = values["hand"]?.let(HandLayout::valueOf) ?: HandLayout.FULL,
                sound = values["sound"]?.toBooleanStrict() ?: false,
                preview = values["preview"]?.toBooleanStrict() ?: false,
                reduceMotion = values["reduce_motion"]?.toBooleanStrict() ?: false,
                numberRow = values["number_row"]?.toBooleanStrict() ?: false,
                spaceCursor = values["space_cursor"]?.toBooleanStrict() ?: true,
                associations = values["associations"]?.toBooleanStrict() ?: true,
                clipboard = values["clipboard"]?.toBooleanStrict() ?: true,
                voiceReview = values["voice_review"]?.toBooleanStrict() ?: false,
                clipExpiryHours = values["clip_expiry"]?.toIntOrNull()?.takeIf { it in setOf(0, 1, 24, 168) } ?: 24,
                privateMode = values["private_mode"]?.toBooleanStrict() ?: false,
                doublePinyin = values["double_pinyin"]?.toBooleanStrict() ?: false,
                pairSymbols = values["pair_symbols"]?.toBooleanStrict() ?: true,
                edgeDp = values["edge_dp"]?.toIntOrNull()?.takeIf { it in setOf(0, 4, 8, 12) } ?: 0,
                technicalTerms = values["technical_terms"]?.toBooleanStrict() ?: false,
                financeTerms = values["finance_terms"]?.toBooleanStrict() ?: false,
                wordShadow = values["word_shadow"]?.toBooleanStrict() ?: false,
                shortcuts = values["shortcuts"]?.let { java.util.Base64.getDecoder().decode(it).decodeToString() }.orEmpty(),
            ),
            chineseInputScheme = values["chinese_input_scheme"]
                ?.let(ChineseInputScheme::valueOf)
                ?: ChineseInputScheme.PINYIN_QWERTY,
            wubiAutoCommitMode = values["wubi_auto_commit_mode"]
                ?.let(WubiAutoCommitMode::valueOf)
                ?: WubiAutoCommitMode.RIME_STYLE,
            portraitKeyboardHeightDp = values["portrait_keyboard_height_dp"]
                ?.toInt()
                ?: KeyboardHeightPolicy.DEFAULT_PORTRAIT_HEIGHT_DP,
            landscapeKeyboardHeightDp = values["landscape_keyboard_height_dp"]
                ?.toInt()
                ?: KeyboardHeightPolicy.DEFAULT_LANDSCAPE_HEIGHT_DP,
            t9SideSymbols = values["t9_side_symbols"]
                ?.let(::decodeSymbols)
                ?: T9SideSymbolPolicy.DEFAULT_SYMBOLS,
        )
    }

    private fun encodeSymbols(values: List<String>): String =
        T9SideSymbolPolicy.requireValid(values).joinToString(",") { value ->
            buildList {
                var offset = 0
                while (offset < value.length) {
                    val codePoint = value.codePointAt(offset)
                    add(codePoint.toString(16))
                    offset += Character.charCount(codePoint)
                }
            }.joinToString(".")
        }

    private fun decodeSymbols(encoded: String): List<String> = encoded.split(',').map { token ->
        require(token.isNotBlank()) { "Malformed T9 side symbol" }
        buildString {
            token.split('.').forEach { codePointToken ->
                val codePoint = codePointToken.toIntOrNull(16)
                require(
                    codePoint != null &&
                        Character.isValidCodePoint(codePoint) &&
                        codePoint !in Character.MIN_SURROGATE.code..Character.MAX_SURROGATE.code,
                ) { "Malformed T9 side symbol" }
                appendCodePoint(codePoint)
            }
        }
    }
}
