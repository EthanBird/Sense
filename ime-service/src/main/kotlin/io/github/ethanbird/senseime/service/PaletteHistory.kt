package io.github.ethanbird.senseime.service

import android.content.Context
import org.json.JSONArray

internal class PaletteHistory(context: Context) {
    private val prefs = context.getSharedPreferences("sense-palettes", Context.MODE_PRIVATE)
    private fun list(emoji: Boolean, pinned: Boolean): List<String> {
        val rows = runCatching { JSONArray(prefs.getString("$emoji:$pinned", "[]")) }.getOrNull() ?: return emptyList()
        return (0 until minOf(rows.length(), 16)).map { rows.optString(it) }.filter { it.length in 1..48 }
    }
    fun items(emoji: Boolean) = (list(emoji, true) + list(emoji, false)).distinct().take(16)
    fun pinned(emoji: Boolean, text: String) = text in list(emoji, true)
    fun change(emoji: Boolean, text: String, pin: Boolean) {
        val old = list(emoji, pin)
        val next = if (pin && text in old) old - text else listOf(text) + (old - text)
        prefs.edit().putString("$emoji:$pin", JSONArray(next.take(if (pin) 8 else 16)).toString()).apply()
    }
    companion object {
        val closes = mapOf("（" to "）", "“" to "”", "‘" to "’", "《" to "》", "【" to "】",
            "「" to "」", "『" to "』", "(" to ")", "[" to "]", "{" to "}")
    }
}
