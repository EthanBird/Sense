package io.github.ethanbird.senseime.service

import android.view.inputmethod.InputConnection
import io.github.ethanbird.senseime.core.Candidate

/** A single recent, uninterrupted whole-word commit. Opening the chooser is read-only. */
internal class RecentChoice(
    val revision: Long,
    val editor: Long,
    val connection: InputConnection,
    val start: Int,
    val word: String,
    val raw: String,
    val alternatives: List<Candidate>,
    val context: String,
    val expiresAt: Long,
    val learning: io.github.ethanbird.senseime.core.LearnedPhrase? = null,
) {
    val end = start + word.length
    var choosing = false

    fun valid(session: Long, target: InputConnection?, left: Int, right: Int, now: Long): Boolean =
        session == editor && target === connection && left == end && right == end && now <= expiresAt &&
            runCatching { connection.getTextBeforeCursor(word.length, 0)?.toString() == word }.getOrDefault(false)

    /** Never emulate a replace with delete + insert. Some editors ignore selection requests. */
    fun replace(value: String, stillCurrent: () -> Boolean): Boolean = runCatching {
        if (!stillCurrent()) return false
        connection.beginBatchEdit()
        var selected = false
        var changed = false
        try {
            selected = connection.setSelection(start, end)
            if (selected && stillCurrent() && connection.getSelectedText(0)?.toString() == word && stillCurrent()) {
                changed = connection.commitText(value, 1)
            }
            changed
        } finally {
            if (selected && !changed && stillCurrent()) connection.setSelection(end, end)
            connection.endBatchEdit()
        }
    }.getOrDefault(false)
}
