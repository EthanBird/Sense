package io.github.ethanbird.senseime.brain.runtime

import android.content.Context
import io.github.ethanbird.senseime.brain.api.ActionSkillInvocation
import io.github.ethanbird.senseime.brain.api.ActionSkillResult
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

/** Append-only, app-private raw evidence ledger for direct Action Skill calls. */
class ActionHistoryStore private constructor(private val root: File) {
    constructor(context: Context) : this(File(context.applicationContext.filesDir, STORE_DIRECTORY))
    private val file = File(root, STORE_FILE)
    private val lockFile = File(root, LOCK_FILE)

    fun appendStarted(invocation: ActionSkillInvocation, occurredAtEpochMs: Long): Result<Unit> =
        append(
            JSONObject()
                .put("schema", SCHEMA)
                .put("event_id", UUID.randomUUID().toString())
                .put("occurred_at_epoch_ms", occurredAtEpochMs)
                .put("request_id", invocation.requestId)
                .put("skill_id", invocation.skillId)
                .put("phase", "started")
                .put("arguments", JSONObject(invocation.arguments))
                .put("lexical_text", "${invocation.skillId} action started ${invocation.arguments}"),
        )

    fun appendSucceeded(result: ActionSkillResult): Result<Unit> = append(
        JSONObject()
            .put("schema", SCHEMA)
            .put("event_id", UUID.randomUUID().toString())
            .put("occurred_at_epoch_ms", result.observedAtEpochMs)
            .put("request_id", result.requestId)
            .put("skill_id", result.skillId)
            .put("phase", "succeeded")
            .put("title", result.title)
            .put("primary_value", result.primaryValue)
            .put("secondary_value", result.secondaryValue)
            .put("insert_text", result.insertText)
            .put("source_label", result.sourceLabel)
            .put("source_url", result.sourceUrl)
            .put("attributes", JSONObject(result.attributes))
            .put("raw_payload", result.rawPayload)
            .put(
                "lexical_text",
                listOf(
                    result.skillId,
                    result.title,
                    result.primaryValue,
                    result.secondaryValue,
                    result.insertText,
                    result.sourceLabel,
                    result.rawPayload,
                ).joinToString("\n"),
            ),
    )

    fun appendFailed(
        requestId: String,
        skillId: String,
        failure: Throwable,
        occurredAtEpochMs: Long,
    ): Result<Unit> = append(
        JSONObject()
            .put("schema", SCHEMA)
            .put("event_id", UUID.randomUUID().toString())
            .put("occurred_at_epoch_ms", occurredAtEpochMs)
            .put("request_id", requestId)
            .put("skill_id", skillId)
            .put("phase", "failed")
            .put("error_type", failure::class.java.name)
            .put("error_message", failure.message.orEmpty())
            .put("lexical_text", "$skillId action failed ${failure.message.orEmpty()}"),
    )

    fun search(query: String, maxResults: Int): ActionHistorySearchPage {
        require(maxResults in 1..20)
        val normalized = query.lowercase(Locale.ROOT).trim()
        if (normalized.isEmpty()) return ActionHistorySearchPage(emptyList(), 0, 0L, false)
        val terms = lexicalTerms(normalized)
        if (terms.isEmpty()) return ActionHistorySearchPage(emptyList(), 0, 0L, false)
        return withStoreLock {
            if (!file.exists()) return@withStoreLock ActionHistorySearchPage(emptyList(), 0, 0L, false)
            RandomAccessFile(file, "r").use { input ->
                val length = input.length()
                val start = (length - MAX_SEARCH_BYTES).coerceAtLeast(0L)
                input.seek(start)
                val bytes = ByteArray((length - start).toInt())
                input.readFully(bytes)
                var text = bytes.toString(StandardCharsets.UTF_8)
                val truncated = start > 0L
                if (truncated) text = text.substringAfter('\n', "")
                var scanned = 0
                val hits = ArrayList<ActionHistorySearchHit>(maxResults)
                var recordStart = length
                text.split('\n').asReversed().forEach { line ->
                    if (line.isEmpty() && recordStart == length) return@forEach
                    recordStart -= line.toByteArray(StandardCharsets.UTF_8).size + 1L
                    if (line.isBlank()) return@forEach
                    if (scanned >= MAX_SEARCH_RECORDS || hits.size >= maxResults) return@forEach
                    scanned += 1
                    runCatching { JSONObject(line) }.getOrNull()?.let { record ->
                        val candidate = record.optString("lexical_text").lowercase(Locale.ROOT)
                        val matched = terms.count(candidate::contains)
                        if (matched > 0) {
                            hits += ActionHistorySearchHit(
                                id = "action:${record.getString("event_id")}",
                                text = record.optString("lexical_text").take(MAX_EXCERPT_CHARS),
                                source = "ACTION_SKILL:${record.optString("skill_id")}",
                                requestId = record.optString("request_id"),
                                evidenceOffset = recordStart,
                                occurredAtMs = record.optLong("occurred_at_epoch_ms"),
                                score = matched * 100 + if (candidate.contains(normalized)) 1_000 else 0,
                            )
                        }
                    }
                }
                ActionHistorySearchPage(
                    hits = hits.sortedByDescending(ActionHistorySearchHit::score).take(maxResults),
                    scannedRecords = scanned,
                    scannedBytes = bytes.size.toLong(),
                    truncated = truncated || scanned >= MAX_SEARCH_RECORDS,
                )
            }
        }
    }

    private fun append(record: JSONObject): Result<Unit> = runCatching {
        val encoded = (record.toString() + "\n").toByteArray(StandardCharsets.UTF_8)
        require(encoded.size <= MAX_RECORD_BYTES)
        withStoreLock {
            RandomAccessFile(file, "rw").use { output ->
                output.seek(output.length())
                output.write(encoded)
                output.fd.sync()
            }
        }
    }

    /** Local evidence reader only. Seeks a remembered record boundary and validates its id. */
    internal fun evidence(id: String, offset: Long): String? = withStoreLock {
        if (!file.exists() || offset < 0L) return@withStoreLock null
        RandomAccessFile(file, "r").use { input ->
            if (offset >= input.length()) return@withStoreLock null
            if (offset > 0) {
                input.seek(offset - 1)
                if (input.read() != 10) return@withStoreLock null
            }
            val size = minOf(input.length() - offset, MAX_RECORD_BYTES.toLong() + 1).toInt()
            val bytes = ByteArray(size)
            input.seek(offset)
            input.readFully(bytes)
            val n = bytes.indexOf(10.toByte()).takeIf { it >= 0 } ?: size
            require(n <= MAX_RECORD_BYTES)
            val record = JSONObject(bytes.decodeToString(0, n))
            if ("action:" + record.optString("event_id") != id) return@withStoreLock null
            record.optString("lexical_text").take(65_536)
        }
    }

    /** Read backwards by byte cursor, not by searching for invented wildcard keywords. */
    fun browse(
        maxResults: Int,
        beforeByte: Long? = null,
        includeTrace: Boolean = false,
        excludeRequestId: String? = null,
    ): ActionHistoryBrowsePage {
        require(maxResults in 1..20)
        return withStoreLock {
            if (!file.exists()) {
                require(beforeByte == null) { "Action history cursor has no backing store" }
                return@withStoreLock ActionHistoryBrowsePage(emptyList(), 0, 0, null, false, 0)
            }
            RandomAccessFile(file, "r").use { input ->
                val end = beforeByte ?: input.length()
                require(end in 0..input.length()) { "Action history cursor is outside retained history" }
                if (beforeByte != null && end > 0) {
                    input.seek(end - 1)
                    require(input.read() == 10) { "Action history cursor must be a record boundary" }
                }
                val start = (end - MAX_SEARCH_BYTES).coerceAtLeast(0)
                input.seek(start)
                val bytes = ByteArray((end - start).toInt())
                input.readFully(bytes)
                var floor = 0
                if (start > 0) {
                    input.seek(start - 1)
                    if (input.read() != 10) {
                        floor = bytes.indexOf(10.toByte()) + 1
                        require(floor > 0) { "Action history record exceeds the bounded read window" }
                    }
                }
                var position = bytes.size
                var scanned = 0
                var skipped = 0
                val hits = ArrayList<ActionHistorySearchHit>()
                while (position > floor && scanned < MAX_SEARCH_RECORDS && hits.size < maxResults) {
                    while (position > floor && bytes[position - 1] == 10.toByte()) position--
                    if (position <= floor) break
                    val lineEnd = position
                    while (position > floor && bytes[position - 1] != 10.toByte()) position--
                    val line = String(bytes, position, lineEnd - position, StandardCharsets.UTF_8)
                    scanned++
                    val record = runCatching { JSONObject(line) }.getOrNull()
                    if (record == null || record.optString("event_id").isBlank()) { skipped++; continue }
                    if (record.optString("request_id") == excludeRequestId) continue
                    if (!includeTrace && record.optString("phase") == "started") continue
                    hits += ActionHistorySearchHit(
                        id = "action:${record.getString("event_id")}",
                        text = record.optString("lexical_text").memoryExcerpt(MAX_EXCERPT_CHARS),
                        source = "ACTION_SKILL:${record.optString("skill_id")}",
                        requestId = record.optString("request_id"),
                        score = 0,
                        evidenceOffset = start + position,
                        occurredAtMs = record.optLong("occurred_at_epoch_ms"),
                    )
                }
                val next = (start + position).takeIf { it > 0 }
                ActionHistoryBrowsePage(
                    hits, scanned, bytes.size.toLong(), next,
                    scanLimitReached = next != null && (position <= floor || scanned >= MAX_SEARCH_RECORDS),
                    skippedRecords = skipped,
                )
            }
        }
    }

    private fun <T> withStoreLock(block: () -> T): T = synchronized(STORE_MUTEX) {
        if (!root.exists() && !root.mkdirs() && !root.isDirectory) {
            error("Action history directory could not be created")
        }
        RandomAccessFile(lockFile, "rw").channel.use { channel ->
            channel.lock().use { block() }
        }
    }

    private fun lexicalTerms(value: String): List<String> {
        val terms = ArrayList<String>()
        val latin = StringBuilder()
        val han = ArrayList<Int>()
        fun flushLatin() {
            if (latin.isNotEmpty()) {
                terms += latin.toString()
                latin.setLength(0)
            }
        }
        fun flushHan() {
            if (han.isEmpty()) return
            if (han.size <= 8) terms += buildString { han.forEach { appendCodePoint(it) } }
            for (index in 0 until han.lastIndex) {
                terms += buildString {
                    appendCodePoint(han[index])
                    appendCodePoint(han[index + 1])
                }
            }
            han.clear()
        }
        var offset = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            when {
                Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.HAN -> {
                    flushLatin()
                    han += codePoint
                }
                Character.isLetterOrDigit(codePoint) -> {
                    flushHan()
                    latin.appendCodePoint(codePoint)
                }
                else -> {
                    flushLatin()
                    flushHan()
                }
            }
            offset += Character.charCount(codePoint)
        }
        flushLatin()
        flushHan()
        return terms.distinct().take(16)
    }

    companion object {
        internal fun openForTest(filesDir: File): ActionHistoryStore =
            ActionHistoryStore(File(filesDir, STORE_DIRECTORY))

        private const val SCHEMA = "sense.action.history.v1"
        private const val STORE_DIRECTORY = "agent/action-history"
        private const val STORE_FILE = "events.jsonl"
        private const val LOCK_FILE = "events.lock"
        private const val MAX_RECORD_BYTES = 256 * 1_024
        private const val MAX_SEARCH_BYTES = 2L * 1_024L * 1_024L
        private const val MAX_SEARCH_RECORDS = 2_000
        private const val MAX_EXCERPT_CHARS = 1_000
        private val STORE_MUTEX = Any()
    }
}

data class ActionHistorySearchHit(
    val id: String,
    val text: String,
    val source: String,
    val requestId: String,
    val score: Int,
    val occurredAtMs: Long = 0L,
    val evidenceOffset: Long = -1L,
)

data class ActionHistorySearchPage(
    val hits: List<ActionHistorySearchHit>,
    val scannedRecords: Int,
    val scannedBytes: Long,
    val truncated: Boolean,
)

data class ActionHistoryBrowsePage(
    val hits: List<ActionHistorySearchHit>,
    val scannedRecords: Int,
    val scannedBytes: Long,
    val nextBeforeByte: Long?,
    val scanLimitReached: Boolean,
    val skippedRecords: Int,
)
