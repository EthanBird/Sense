package io.github.ethanbird.senseime

import android.content.*
import android.os.Bundle
import android.os.IBinder
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.activity.ComponentActivity
import io.github.ethanbird.senseime.brain.runtime.SenseAiBrainService

/** Read-only, not exported. No provider request, secondary writer or journal copy. */
class MemoryReaderActivity : ComponentActivity(), ServiceConnection {
    private val views by lazy { SettingsViewFactory(this) }
    private val channels = linkedMapOf(
        "all" to "最近", "session_evidence" to "会话原文",
        "experience_event" to "经历事件", "action_skill_history" to "技能执行",
    )
    private lateinit var results: LinearLayout
    private lateinit var status: TextView
    private lateinit var query: EditText
    private lateinit var source: Spinner
    private lateinit var next: Button
    private var ticket = 0
    private var bound = false
    private var connected = false
    private var cursor: String? = null
    private var channel = "all"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getColor(R.color.sense_background))
            setPadding(views.dp(18), views.dp(20), views.dp(18), views.dp(16))
            fitsSystemWindows = true
        }
        container.addView(views.text("‹   本机记忆", 22f, R.color.sense_primary, android.graphics.Typeface.BOLD).apply {
            minimumHeight = views.dp(50)
            setOnClickListener { finish() }
            foreground = views.selectableItemBackground()
        })
        source = Spinner(this).apply {
            adapter = ArrayAdapter(this@MemoryReaderActivity, android.R.layout.simple_spinner_dropdown_item, channels.values.toList())
            contentDescription = "记忆来源"
            minimumHeight = views.dp(48)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, v: View?, position: Int, id: Long) {
                    val selected = channels.keys.elementAt(position)
                    if (selected != channel) {
                        channel = selected
                        query.text.clear()
                        load()
                    }
                }
            }
        }
        container.addView(source)
        val bar = LinearLayout(this)
        query = EditText(this).apply {
            hint = "搜索所有来源，留空浏览"
            setSingleLine()
            isSaveEnabled = false
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setOnEditorActionListener { _, _, _ -> load(); true }
        }
        bar.addView(query, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(Button(this).apply { text = "查看"; setOnClickListener { load() } })
        container.addView(bar)
        status = views.text("正在连接本机记录…", 13f, R.color.sense_secondary)
        container.addView(status.withTop(views.dp(8)))
        results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        container.addView(ScrollView(this).apply { addView(results) }, LinearLayout.LayoutParams(-1, 0, 1f))
        next = Button(this).apply {
            text = "下一页"
            visibility = View.GONE
            setOnClickListener { load(cursor) }
        }
        container.addView(next)
        setContentView(container)
        connect()
    }

    private fun connect() {
        if (bound) return
        bound = bindService(Intent(this, SenseAiBrainService::class.java), this, Context.BIND_AUTO_CREATE)
        if (!bound) status.text = "记录服务未连接，点查看重试"
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) { connected = true; load() }
    override fun onServiceDisconnected(name: ComponentName) {
        connected = false
        ticket++
        status.text = "连接已中断，等待恢复"
    }

    private fun load(token: String? = null) {
        if (!connected) { connect(); return }
        val id = ++ticket
        val term = if (token == null) query.text.toString().trim().take(512) else ""
        if (token == null) results.removeAllViews()
        status.text = "正在读取…"
        next.isEnabled = false
        SenseAiBrainService.readLocalMemory(channel, token, term) { result ->
            if (isDestroyed || isFinishing || id != ticket) return@readLocalMemory
            next.isEnabled = true
            val page = result.getOrElse {
                status.text = "读取失败，请点查看重试。原始记录未更改。"
                next.visibility = View.GONE
                return@readLocalMemory
            }
            cursor = page.nextCursor
            next.visibility = if (cursor != null) View.VISIBLE else View.GONE
            page.hits.forEach { hit ->
                val details = views.text(hit.text, 15f, R.color.sense_primary).apply {
                    maxLines = 4
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextIsSelectable(true)
                }
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = views.rounded(getColor(R.color.sense_surface), views.dp(15).toFloat())
                    setPadding(views.dp(15), views.dp(12), views.dp(15), views.dp(12))
                    val recorded = if (hit.occurredAtMs > 0L) " · " +
                        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                            .format(java.util.Date(hit.occurredAtMs)) else ""
                    addView(views.text((channels[hit.channel] ?: hit.channel) + " · " + hit.source.substringBefore(':') + recorded,
                        13f, R.color.sense_accent, android.graphics.Typeface.BOLD))
                    addView(details.withTop(views.dp(7)))
                    val origin = views.text("记录：" + hit.id + "\n来源：" + hit.source + "\n依据：" +
                        hit.evidenceRecordIds.joinToString(), 12f, R.color.sense_secondary).apply {
                        visibility = View.GONE
                        setTextIsSelectable(true)
                    }
                    addView(origin.withTop(views.dp(8)))
                    val sources = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
                    val ids = (listOf(hit.id) + hit.evidenceRecordIds).distinct().take(8)
                    ids.forEach { recordId ->
                        if (recordId.startsWith("journal:") ||
                            (recordId == hit.id && hit.localEvidenceOffset >= 0)) {
                            sources.addView(Button(context).apply {
                                text = if (recordId == hit.id) "查看记录正文" else "查看依据 · $recordId"
                                isAllCaps = false
                                setOnClickListener { readEvidence(recordId, hit.localEvidenceOffset) }
                            })
                        }
                    }
                    addView(sources)
                    addView(Button(context).apply {
                        text = "展开摘录与来源"
                        setOnClickListener {
                            val expand = origin.visibility != View.VISIBLE
                            origin.visibility = if (expand) View.VISIBLE else View.GONE
                            sources.visibility = origin.visibility
                            details.maxLines = if (expand) Int.MAX_VALUE else 4
                            text = if (expand) "收起" else "展开摘录与来源"
                        }
                    })
                }
                results.addView(row.withTop(views.dp(12)))
            }
            val scope = if (term.isEmpty()) channels[channel] else "全局搜索"
            status.text = when {
                term.isBlank() && page.coverage.channels.isEmpty() -> "$scope · 当前来源未开启"
                term.isBlank() && channel == "all" && page.coverage.channels.size < 3 -> "$scope · 部分来源未开启"
                page.coverage.truncated || page.coverage.skippedRecords > 0 -> "$scope · 仅展示已读取的部分记录"
                results.childCount == 0 && term.isNotEmpty() -> "未命中关键词，可清空后查看最近记录"
                results.childCount == 0 && cursor == null -> "$scope · 暂无记录"
                else -> "$scope · 已显示 ${results.childCount} 条摘录"
            }
        }
    }

    private fun readEvidence(recordId: String, offset: Long) {
        val expected = ticket
        SenseAiBrainService.readEvidence(recordId, offset) evidence@{ result ->
            if (isFinishing || isDestroyed || expected != ticket) return@evidence
            val value = result.getOrNull()
            if (value == null) {
                Toast.makeText(this, "原记录暂不可读", Toast.LENGTH_SHORT).show()
            } else {
                val text = views.text(value.ifBlank { "原记录无文字正文" }, 15f, R.color.sense_primary)
                text.setPadding(views.dp(18), views.dp(10), views.dp(18), views.dp(16))
                text.setTextIsSelectable(true)
                val dialog = android.app.AlertDialog.Builder(this)
                    .setTitle(recordId + if (value.length >= 65536) " · 前 65536 字符" else "")
                    .setView(ScrollView(this).apply { addView(text) }).setPositiveButton("关闭", null).create()
                dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                dialog.show()
            }
        }
    }

    override fun onDestroy() {
        ticket++
        if (bound) unbindService(this)
        super.onDestroy()
    }
}
