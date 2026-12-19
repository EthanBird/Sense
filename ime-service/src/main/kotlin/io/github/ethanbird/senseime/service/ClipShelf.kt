package io.github.ethanbird.senseime.service

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Single process (:ime) store. Activity and service always read the same preference snapshot. */
internal class ClipShelf(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("sense_clipboard_history", Context.MODE_PRIVATE)
    data class Entry(val text: String, val at: Long, val pinned: Boolean = false)

    fun read(hours: Int, now: Long = System.currentTimeMillis()): List<Entry> {
        val encoded = prefs.getString("items", null) ?: return emptyList()
        val rows = runCatching { JSONArray(encoded) }.getOrNull() ?: return emptyList()
        var rewrite = false
        val entries = buildList {
            for (i in 0 until minOf(rows.length(), 30)) {
                val item = rows.optJSONObject(i)
                if (item == null) rewrite = true
                val text = (item?.optString("value") ?: rows.optString(i)).take(4096)
                val at = item?.optLong("time", now) ?: now
                val pinned = item?.optBoolean("pin") == true
                if (!TypingPolicy.keepClip(text, false) || expired(at, now, hours, pinned)) {
                    rewrite = true
                } else add(Entry(text, at, pinned))
            }
        }.distinctBy { it.text }.sortedByDescending { it.pinned }
        if (rewrite) save(entries)
        return entries
    }

    fun capture(value: String, timestamp: Long, sensitive: Boolean, hours: Int, now: Long = System.currentTimeMillis()) {
        val text = value.take(4096)
        if (!TypingPolicy.keepClip(text, sensitive)) return
        val at = timestamp.takeIf { it in 1..now } ?: now
        if (at <= prefs.getLong("dismissed_at", -1) || expired(at, now, hours, false)) return
        val old = read(hours, now)
        val existing = old.find { it.text == text }
        if (existing != null && (existing.at >= at || timestamp <= 0)) return
        val entries = listOf(Entry(text, at, existing?.pinned == true)) + old.filterNot { it.text == text }
        save(entries.sortedByDescending { it.pinned }.take(30))
    }

    fun toggle(text: String, hours: Int) {
        save(read(hours).map { if (it.text == text) it.copy(pinned = !it.pinned) else it })
    }

    fun delete(text: String?, hours: Int) {
        val current = read(hours)
        val next = if (text == null) current.filter { it.pinned } else current.filterNot { it.text == text }
        save(next, System.currentTimeMillis())
    }

    private fun save(entries: List<Entry>, dismissed: Long? = null) {
        val data = JSONArray()
        for (item in entries) data.put(JSONObject().put("value", item.text).put("time", item.at).put("pin", item.pinned))
        val edit = prefs.edit().putString("items", data.toString())
        if (dismissed != null) edit.putLong("dismissed_at", dismissed)
        edit.apply()
    }

    companion object {
        fun expired(at: Long, now: Long, hours: Int, pinned: Boolean): Boolean =
            !pinned && hours > 0 && now - at >= hours * 3_600_000L
    }
}
