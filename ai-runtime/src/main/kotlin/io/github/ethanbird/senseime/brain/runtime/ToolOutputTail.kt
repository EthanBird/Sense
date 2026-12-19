package io.github.ethanbird.senseime.brain.runtime

/** Bounded, best-effort transient UI preview; independent of full execution evidence. */
internal class ToolOutputTail(private val show: (String) -> Unit) {
    private var last = 0L
    private val tail = StringBuilder()
    private var closed = false
    @Synchronized fun append(bytes: ByteArray, count: Int) {
        if (closed) return
        tail.append(bytes.decodeToString(0, count))
        if (tail.length > 1024) tail.delete(0, tail.length - 1024)
        val now = System.nanoTime()
        if (last == 0L || now - last >= 200_000_000L) {
            last = now
            emit()
        }
    }
    @Synchronized fun finish() { emit(); closed = true }
    private fun emit() {
        val safe = tail.lineSequence().map { line ->
            if (secret.containsMatchIn(line)) "••••" else line.takeLast(90)
        }.toList().takeLast(5).joinToString("\n").trim().takeLast(240)
        if (safe.isNotEmpty()) runCatching { show(safe) }
    }
    private companion object {
        val secret = Regex("""(?i)(password|passphrase|secret|token|authorization|api[-_]?key|cookie|bearer|private key|sk-[a-z0-9]|[a-z0-9_/+=-]{32,})""")
    }
}
