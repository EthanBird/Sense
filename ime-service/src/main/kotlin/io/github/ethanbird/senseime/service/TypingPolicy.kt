package io.github.ethanbird.senseime.service

import io.github.ethanbird.senseime.core.AssociationSuggestion
import io.github.ethanbird.senseime.core.AssociationSuggestionSource
import io.github.ethanbird.senseime.core.Candidate
import io.github.ethanbird.senseime.core.CandidateMatchKind
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Keyboard-only input policy. Never sends or retains the text passed to these functions. */
internal object TypingPolicy {
    private val otp = Regex("""(?i)(?:验证码|动态码|校验码|一次性密码|\botp\b|verification code|security code)""")
    private val digits = Regex("""[0-9]{4,8}""")
    fun keepClip(text: String, sensitive: Boolean): Boolean =
        !sensitive && text.isNotBlank() && !digits.matches(text.trim()) && !otp.containsMatchIn(text)

    /** Positive rules come first, negative rules move a base word to the tail without deleting it. */
    fun rules(current: String, code: String, text: String, pin: Boolean?): String {
        val remaining = current.lineSequence().filter { line ->
            line.isNotEmpty() && !(line.substringBefore('=').removePrefix("!").equals(code, true) &&
                line.substringAfter('=', "") == text)
        }
        val rule = when (pin) {
            true -> sequenceOf("$code=$text")
            false -> sequenceOf("!$code=$text")
            null -> emptySequence()
        }
        return (rule + remaining).joinToString("\n")
    }

    fun <T> reorder(values: List<T>, shortcuts: String, code: String, label: (T) -> String): List<T> {
        if ('!' !in shortcuts) return values
        val demoted = shortcuts.lineSequence().filter { it.substringBefore('=').equals("!$code", true) }
            .map { it.substringAfter('=', "") }.toSet()
        return if (demoted.isEmpty()) values else values.sortedBy { label(it) in demoted }
    }

    /** Break a narrow homophone tie only. Never displace personal, corrected or English ranks. */
    fun contextOrder(values: List<Candidate>, code: String, context: String,
                     suggest: (String) -> List<AssociationSuggestion>): List<Candidate> {
        if (values.size < 3 || code.length !in 4..24 || context.length < 2 ||
            !context.takeLast(2).all { it.code in 0x3400..0x9fff }) return values
        fun eligible(c: Candidate) = c.matchKind == CandidateMatchKind.BASE_EXACT &&
            c.canonicalPinyin == code && c.text.length in 2..6 && c.text.all { it.code in 0x3400..0x9fff }
        if (!eligible(values[0]) || !eligible(values[1])) return values
        val pool = values.take(6).takeWhile(::eligible)
        if (pool.size < 3) return values
        val hit = suggest(context.takeLast(8)).firstOrNull { hint ->
            hint.source != AssociationSuggestionSource.STATIC_CHARACTER_BIGRAM &&
                pool.any { it.text == hint.text }
        } ?: return values
        val index = pool.indexOfFirst { it.text == hit.text }
        val target = if (hit.source == AssociationSuggestionSource.USER_HISTORY) 0 else 1
        if (index <= target) return values
        return values.toMutableList().apply { add(target, removeAt(index)) }
    }

    private val time = DateTimeFormatter.ofPattern("HH:mm")
    fun expand(shortcuts: String, code: String, now: LocalDateTime = LocalDateTime.now()): List<String> {
        if (shortcuts.isEmpty() || code.isEmpty()) return emptyList()
        return shortcuts.lineSequence().filter { it.substringBefore('=').equals(code, true) }
            .map { it.substringAfter('=', "").replace("{日期}", now.toLocalDate().toString())
                .replace("{时间}", now.format(time))
                .replace("{星期}", "星期" + "一二三四五六日"[now.dayOfWeek.value - 1]) }
            .filter { it.isNotBlank() }.distinct().take(8).toList()
    }
}

/** One extended grapheme, not one UTF-16 unit. Handles emoji chains on old ICU versions too. */
internal object GraphemeDeletion {
    fun length(before: String): Int {
        if (before.isEmpty()) return 0
        var i = before.length
        fun previous() = Character.codePointBefore(before, i)
        fun take(): Int = previous().also { i -= Character.charCount(it) }
        fun modifier(cp: Int) = cp in 0x1f3fb..0x1f3ff || cp in 0xfe00..0xfe0f ||
            cp in 0xe0020..0xe007f || cp in 0xe0100..0xe01ef ||
            Character.getType(cp) == Character.NON_SPACING_MARK.toInt() ||
            Character.getType(cp) == Character.COMBINING_SPACING_MARK.toInt() ||
            Character.getType(cp) == Character.ENCLOSING_MARK.toInt()
        if (previous() in 0x1f1e6..0x1f1ff) {
            var flags = 0
            while (i > 0 && previous() in 0x1f1e6..0x1f1ff) { take(); flags++ }
            return if (flags % 2 == 0) 4 else 2
        }
        if (before.endsWith("\r\n")) return 2
        while (i > 0) {
            var cp = take()
            while (i > 0 && modifier(cp)) cp = take()
            if (i == 0 || previous() != 0x200d || cp < 0x2000) break
            take()
        }
        return before.length - i
    }
}

internal object FlyPinyin {
    private val initials = mapOf('v' to "zh", 'i' to "ch", 'u' to "sh")
    private val finals = mapOf(
        'q' to "iu", 'w' to "ei", 'r' to "uan", 't' to "ue", 'y' to "un", 'p' to "ie",
        'd' to "ai", 'f' to "en", 'g' to "eng", 'h' to "ang", 'j' to "an", 'k' to "ing",
        'z' to "ou", 'c' to "ao", 'v' to "ui", 'b' to "in", 'm' to "ian", 'n' to "iao",
    )
    private val zero = mapOf("aa" to "a", "ee" to "e", "oo" to "o", "ah" to "ang",
        "eg" to "eng", "ai" to "ai", "an" to "an", "ao" to "ao", "ei" to "ei",
        "en" to "en", "er" to "er", "ou" to "ou")
    fun decode(code: String): String = code.split('\'').joinToString("'") { part ->
        part.chunked(2).joinToString("") { pair ->
            zero[pair] ?: run {
                val first = pair.first()
                val initial = initials[first] ?: first.toString()
                if (pair.length == 1) initial else initial + when (val last = pair.last()) {
                    's' -> if (first in "jqx") "iong" else "ong"
                    'l' -> if (first in "bpmfndtljqx") "iang" else "uang"
                    'x' -> if (first in "jqxdl") "ia" else "ua"
                    'o' -> if (first in "bpmf") "o" else "uo"
                    'k' -> if (first in "gkhviu") "uai" else "ing"
                    'v' -> if (first in "nl") "v" else "ui"
                    else -> finals[last] ?: last.toString()
                }
            }
        }
    }
}
