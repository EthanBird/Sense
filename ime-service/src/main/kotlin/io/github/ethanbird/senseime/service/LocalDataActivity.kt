package io.github.ethanbird.senseime.service

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import io.github.ethanbird.senseime.config.ImePreferencesStore
import io.github.ethanbird.senseime.core.LearnedPhrase
import io.github.ethanbird.senseime.core.PinyinSyllableSegmenter
import java.util.concurrent.Executors

/** Non-exported. Only this screen and the service in :ime hold references to the live index. */
class LocalDataActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val shelf by lazy { ClipShelf(this) }
    private var store: PersistentUserLexicon? = null
    private var segmenter: PinyinSyllableSegmenter? = null
    private var expiry = 24
    private var words = listOf<LearnedPhrase>()
    private var clips = false
    private lateinit var list: ListView
    private lateinit var query: EditText
    private lateinit var status: TextView
    private lateinit var tools: LinearLayout
    private var sequence = 0L
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun button(label: String, click: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        minimumWidth = 0
        minWidth = 0
        setOnClickListener { click() }
    }

    private fun field(label: String) = EditText(this).apply {
        hint = label
        setSingleLine()
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        privateImeOptions = "sense.try"
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        clips = intent.getBooleanExtra("clips", false)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnApplyWindowInsetsListener { v, insets ->
                v.setPadding(dp(14), insets.systemWindowInsetTop + dp(8), dp(14), insets.systemWindowInsetBottom)
                insets
            }
        }
        val tabs = LinearLayout(this)
        tabs.addView(button("返回") { finish() })
        tabs.addView(button("个人词库") { select(false) }, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(button("剪贴板") { select(true) }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(tabs)
        query = field("查找")
        root.addView(query)
        tools = LinearLayout(this)
        root.addView(tools)
        status = TextView(this).apply { textSize = 13f; setPadding(dp(6), dp(6), dp(6), dp(6)) }
        root.addView(status)
        list = ListView(this)
        root.addView(list, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        query.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = refresh()
        })
        status.text = "读取本机记录…"
        io.execute {
            val prefs = ImePreferencesStore(this).load().getOrNull()
            val syllables = runCatching { assets.open("pinyin_syllables.txt").bufferedReader().use { it.readLines() } }.getOrNull()
            val loaded = runCatching { SharedPersonalLexicon.acquire(this) }.getOrNull()
            runOnUiThread {
                if (isDestroyed || isFinishing) {
                    loaded?.let(SharedPersonalLexicon::release)
                    return@runOnUiThread
                }
                store = loaded
                segmenter = syllables?.let { PinyinSyllableSegmenter(it) }
                expiry = prefs?.typing?.clipExpiryHours ?: 24
                select(clips)
            }
        }
    }

    private fun select(showClips: Boolean) {
        clips = showClips
        query.hint = if (clips) "搜索剪贴内容" else "按汉字、全拼或首字母查找"
        query.setText("")
        tools.removeAllViews()
        fun tool(name: String, click: () -> Unit) = tools.addView(button(name, click), LinearLayout.LayoutParams(0, -2, 1f))
        if (clips) {
            tool("清空未固定内容") { confirm("清空最近记录？固定内容将保留。") { shelf.delete(null, expiry); refresh() } }
        } else if (store != null && segmenter != null) {
            tool("添加") { edit(null) }
            tool("导入") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).setType("text/*")
                    .addCategory(Intent.CATEGORY_OPENABLE), 1)
            }
            tool("导出") {
                startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain")
                    .putExtra(Intent.EXTRA_TITLE, "sense-words.txt"), 2)
            }
        }
        refresh()
    }

    private fun refresh() {
        val token = ++sequence
        val filter = query.text.toString().trim()
        if (clips) {
            val rows = shelf.read(expiry).filter { it.text.contains(filter, true) }
            status.text = "剪贴板 · ${rows.size} 条　点按复制、固定或删除"
            list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows.map {
                (if (it.pinned) "★  " else "") + it.text.take(100)
            })
            list.setOnItemClickListener { _, _, pos, _ ->
                val row = rows[pos]
                AlertDialog.Builder(this).setTitle("剪贴板").setMessage(row.text.take(512))
                    .setPositiveButton("复制") { _, _ ->
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sense", row.text))
                        note("已复制")
                    }
                    .setNeutralButton(if (row.pinned) "取消固定" else "固定") { _, _ -> shelf.toggle(row.text, expiry); refresh() }
                    .setNegativeButton("删除") { _, _ -> shelf.delete(row.text, expiry); refresh() }.show()
            }
            return
        }
        val index = store ?: run { status.text = "个人词库暂未就绪"; return }
        io.execute {
            val snapshot = index.personalEntries()
            val rows = snapshot.filter { it.text.contains(filter) || it.fullPinyin.contains(filter, true) ||
                it.initials.contains(filter, true) }.sortedByDescending { it.lastUsedAtMillis }
            runOnUiThread {
                if (isDestroyed || isFinishing || sequence != token) return@runOnUiThread
                words = snapshot
                status.text = "个人词库 · ${rows.size} 条　点按可改读音或删除"
                list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, rows.map { "${it.text}     ${it.fullPinyin}" })
                list.setOnItemClickListener { _, _, pos, _ -> edit(rows[pos]) }
            }
        }
    }

    private fun edit(original: LearnedPhrase?) {
        val group = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), 0, dp(20), 0) }
        val text = field("例如：程彻").apply { setText(original?.text) }
        val spelling = field("全拼，例如：chengche").apply { setText(original?.fullPinyin) }
        group.addView(text)
        group.addView(spelling)
        val builder = AlertDialog.Builder(this).setTitle(if (original == null) "添加个人词" else "编辑个人词")
            .setView(group).setPositiveButton("保存", null).setNegativeButton("取消", null)
        if (original != null) builder.setNeutralButton("删除") { _, _ ->
            confirm("从个人词库移除「${original.text}」？基础词仍会保留。") {
                store?.forget(original.fullPinyin, original.text)
                refresh()
            }
        }
        val dialog = builder.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val item = parseWord(spelling.text.toString(), text.text.toString(), segmenter) ?: run {
                spelling.error = "请填写与汉字数量匹配的全拼"
                return@setOnClickListener
            }
            val duplicate = words.any { it.fullPinyin == item.code && it.text == item.value && it != original }
            fun applyEdit() {
                val index = store ?: return
                if (original?.fullPinyin != item.code || original.text != item.value) {
                    if (!duplicate) index.record(item.code, item.initials, item.value)
                    if (original != null) index.forget(original.fullPinyin, original.text)
                }
                dialog.dismiss()
                refresh()
            }
            if (duplicate) confirm("已存在同音同字的记录，保留已有记录并合并？", ::applyEdit) else applyEdit()
        }
    }

    private fun confirm(text: String, action: () -> Unit) {
        AlertDialog.Builder(this).setMessage(text).setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ -> action() }.show()
    }

    @Deprecated("System document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK || uri.scheme != "content") return
        val index = store ?: return
        val decoder = segmenter ?: return
        io.execute {
            val snapshot = index.personalEntries()
            val result = runCatching {
                if (requestCode == 2) {
                    requireNotNull(contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { out ->
                        for (word in snapshot) out.appendLine("${word.fullPinyin}=${word.text}")
                    }
                    return@runCatching null
                }
                val bytes = requireNotNull(contentResolver.openInputStream(uri)).use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        require(n > 0 && out.size() + n <= 512 * 1024)
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                require(bytes.size <= 512 * 1024)
                val lines = bytes.decodeToString().removePrefix("\uFEFF").lines().filter { it.isNotBlank() }
                require(lines.size <= 2000)
                val existing = snapshot.mapTo(hashSetOf()) { it.fullPinyin to it.text }
                val valid = lines.mapNotNull { parseWord(it.substringBefore('='), it.substringAfter('=', ""), decoder) }
                val fresh = valid.filter { existing.add(it.code to it.value) }
                Triple(fresh, valid.size - fresh.size, lines.size - valid.size)
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (result.isFailure) return@runOnUiThread note("文件操作失败 · 导入限 512 KB、2000 行，每行 全拼=词")
                val preview = result.getOrNull() ?: return@runOnUiThread note("已导出 ${snapshot.size} 条词，不含上下文和频次")
                val (fresh, duplicates, invalid) = preview
                confirm("新增 ${fresh.size} 条 · 跳过重复 $duplicates 条、无效 $invalid 条\n" +
                    fresh.take(5).joinToString("\n") { "${it.value}  ${it.code}" }) {
                    io.execute {
                        val applied = runCatching {
                            for (word in fresh) index.record(word.code, word.initials, word.value)
                        }
                        runOnUiThread {
                            if (!isDestroyed && !isFinishing) {
                                note(if (applied.isSuccess) "导入完成" else "导入中断，请核对记录")
                                refresh()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun note(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()

    override fun onDestroy() {
        val index = store
        store = null
        io.execute { if (index != null) SharedPersonalLexicon.release(index) }
        io.shutdown()
        super.onDestroy()
    }

    internal data class Word(val code: String, val value: String, val initials: String)
    internal companion object {
        fun parseWord(raw: String, text: String, segmenter: PinyinSyllableSegmenter?): Word? {
            val value = text.trim()
            val code = raw.trim().lowercase()
            if (!code.matches(Regex("[a-z]{1,64}")) || value.length !in 1..64 ||
                !value.codePoints().allMatch { Character.UnicodeScript.of(it) == Character.UnicodeScript.HAN }) return null
            val initials = segmenter?.initials(code, value.codePointCount(0, value.length)) ?: return null
            return Word(code, value, initials)
        }
    }
}
