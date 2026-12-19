package io.github.ethanbird.senseime

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.*
import io.github.ethanbird.senseime.brain.runtime.AndroidActionCredentialVault
import org.json.JSONArray
import java.util.UUID
import java.util.concurrent.Executors

/** Explicit user-to-remote flow, separate from the inbound agent-channel service. */
class RemoteChatsActivity : Activity() {
    private val views by lazy { SettingsViewFactory(this) }
    private val profiles by lazy { getSharedPreferences("remote-chat-profiles", MODE_PRIVATE) }
    private val vault by lazy { AndroidActionCredentialVault(this) }
    private val worker = Executors.newSingleThreadExecutor()
    private val targets = mutableListOf<RemoteChannel>()
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private var active: RemoteChannel? = null
    private var busy = false
    private val drafts = hashMapOf<String, String>()
    private val attempts = hashMapOf<String, Pair<String, UUID>>()
    private val repeat = android.os.Handler(android.os.Looper.getMainLooper())
    private var editor: EditText? = null
    private var refresh: (() -> Unit)? = null
    private val poll = object : Runnable {
        override fun run() {
            if (!busy && hasWindowFocus()) refresh?.invoke()
            repeat.postDelayed(this, 15000)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(views.dp(18), views.dp(22), views.dp(18), views.dp(22))
        }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(root) })
        val stored = runCatching { JSONArray(profiles.getString("targets", "[]")) }.getOrElse { JSONArray() }
        for (i in 0 until stored.length()) runCatching {
            targets.add(RemoteChannel.read(stored.getJSONObject(i)))
        }
        home()
    }

    private fun persist() {
        val records = JSONArray()
        targets.forEach { records.put(it.encode()) }
        profiles.edit().putString("targets", records.toString()).apply()
    }

    private fun line(label: String, size: Float = 14f) = views.text(label, size, R.color.sense_secondary)
    private fun button(name: String, action: () -> Unit) = Button(this).apply {
        text = name
        isAllCaps = false
        minHeight = views.dp(48)
        setOnClickListener { if (!busy) action() }
    }
    private fun title(label: String) {
        root.removeAllViews()
        val header = LinearLayout(this)
        header.addView(button("返回") { onBackPressed() })
        header.addView(views.text(label, 20f, R.color.sense_primary, Typeface.BOLD), LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        status = line("")
        root.addView(status)
        (root.parent as? ScrollView)?.scrollTo(0, 0)
    }

    private fun home() {
        active?.let { target -> editor?.let { drafts[target.id] = it.text.toString() } }
        editor = null
        refresh = null
        active = null
        title("我的远程会话")
        status.text = "本机 Agent 不读取远程聊天。Telegram 在独立网页内登录、收发；飞书使用个人令牌访问指定会话。"
        targets.forEach { item ->
            val row = LinearLayout(this)
            row.addView(button("${item.label}\n${item.identity} · ${item.target}") {
                if (item.profile == 0) chat(item) else {
                    val activity = if (item.profile == 1) TelegramWebFirst::class.java else TelegramWebSecond::class.java
                    startActivity(Intent(this, activity).putExtra("username", item.target))
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(button("管理") {
                val options = if (item.profile == 0) arrayOf("更新用户令牌", "移除会话") else arrayOf("移除书签")
                AlertDialog.Builder(this).setTitle(item.label).setItems(options) { _, i ->
                    if (i == 0 && item.profile == 0) form(item) else remove(item)
                }.show()
            })
            root.addView(row.withTop(views.dp(8)))
        }
        root.addView(button("＋ 添加机器人或会话") { form(null) }.withTop(views.dp(18)))
        root.addView(line("Telegram 账号 1 与 2 使用独立的网页存储。同账号、同一机器人对应同一对话。移除书签不会退出账号，请在 Telegram 网页内退出。"))
    }

    private fun remove(item: RemoteChannel) {
        AlertDialog.Builder(this).setMessage("从 Sense 移除「${item.label}」？远端消息保持不变。")
            .setPositiveButton("移除") { _, _ ->
                runJob("正在移除…", { if (item.profile == 0) vault.revoke(item.ref.handle).getOrThrow() }, {
                    targets.remove(item)
                    drafts.remove(item.id)
                    attempts.remove(item.id)
                    persist()
                    home()
                })
            }.setNegativeButton("取消", null).show()
    }

    private fun form(old: RemoteChannel?) {
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(views.dp(18), views.dp(6), views.dp(18), 0)
        }
        fun field(hint: String) = views.editField(R.string.settings_agent_channels, hint).apply {
            isSaveEnabled = false
            privateImeOptions = "sense.try"
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        val name = field("自定义名称，如：研究助手").apply { setText(old?.label) }
        val to = field("@机器人用户名").apply { setText(old?.target); isEnabled = old == null }
        val token = views.secretField(R.string.settings_agent_channels, "飞书 user_access_token")
        val platform = Spinner(this).apply {
            adapter = ArrayAdapter(this@RemoteChatsActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("飞书 · 用户身份", "Telegram Web · 账号 1", "Telegram Web · 账号 2"))
            setSelection(old?.profile ?: 1)
            isEnabled = old == null
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, i: Int, id: Long) {
                    to.hint = if (i == 0) "已有会话 chat_id（oc_…）" else "@机器人用户名"
                    token.visibility = if (i == 0) View.VISIBLE else View.GONE
                    if (i != 0) token.text.clear()
                }
            }
        }
        listOf(platform, name, to, token).forEach { group.addView(it.withTop(views.dp(6))) }
        group.addView(line("飞书保存前会读取用户身份。令牌加密保存在本机，过期后可在管理中更新。"))
        val dialog = AlertDialog.Builder(this).setTitle("远程会话").setView(group)
            .setNegativeButton("取消", null).setPositiveButton("保存", null).show()
        dialog.setOnDismissListener { token.text.clear() }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val profile = platform.selectedItemPosition
            val target = to.text.toString().trim().removePrefix("@")
            val label = name.text.toString().trim()
            val secret = token.text.toString().trim().toCharArray()
            val id = old?.id ?: UUID.randomUUID().toString()
            if (label.isBlank() || label.length > 48 || (profile == 0 &&
                (!target.matches(Regex("oc_[a-zA-Z0-9_-]{4,120}")) || secret.isEmpty() || secret.any { it.isWhitespace() })) ||
                (profile > 0 && !RemoteChannel.validUsername(target))) {
                secret.fill(0.toChar())
                to.error = "请检查名称、目标和认证信息"
                return@setOnClickListener
            }
            dialog.dismiss()
            runJob("正在验证身份…", {
                try {
                    val owner = if (profile == 0) FeishuUserChat.who(mapOf("Authorization" to "Bearer " + secret.concatToString())) else ""
                    check(old == null || old.owner == owner)
                    val item = RemoteChannel(id, label, profile, target, owner)
                    require(targets.none { it.id != id && it.profile == profile && it.target.equals(target, true) && it.owner == owner })
                    if (profile == 0) vault.store(item.ref, secret).getOrThrow()
                    item
                } finally { secret.fill(0.toChar()) }
            }, { item ->
                targets.removeAll { it.id == id }
                targets.add(item)
                persist()
                home()
            }, "保存失败，请检查账号身份、重复目标或令牌权限")
        }
    }

    private fun chat(item: RemoteChannel) {
        active = item
        title(item.label)
        root.addView(line("${item.identity} → ${item.target}\n最近 20 条 · 前台每 15 秒刷新 · # 表示平台消息编号末八位"))
        val transcript = line("", 16f).apply { setTextIsSelectable(true) }
        val body = ScrollView(this).apply { addView(transcript) }
        root.addView(body, LinearLayout.LayoutParams(-1, views.dp(290)))
        val draft = EditText(this).apply {
            setText(drafts[item.id])
            hint = "发往该飞书会话"
            isSaveEnabled = false
            maxLines = 5
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        editor = draft
        refresh = {
            runJob("读取中…", {
                vault.lease(item.ref).getOrThrow().use { secret ->
                    FeishuUserChat.messages(item, requireNotNull(secret).requestHeaders())
                }
            }, { text ->
                if (text != transcript.text.toString()) {
                    transcript.text = text
                    body.post { body.fullScroll(View.FOCUS_DOWN) }
                }
                status.text = "已更新 · " + java.text.DateFormat.getTimeInstance().format(java.util.Date())
            }, "读取失败，可手动刷新；若已过期，请在管理中更新令牌")
        }
        root.addView(draft)
        val bar = LinearLayout(this)
        bar.addView(button("刷新") { refresh?.invoke() })
        bar.addView(button("以我的身份发送") {
            val message = draft.text.toString().trim()
            if (message.isBlank() || message.toByteArray().size > 12000) {
                draft.error = "请填写 1–12000 字节的消息"
                return@button
            }
            val uuid = attempts[item.id]?.takeIf { it.first == message }?.second ?: UUID.randomUUID()
            attempts[item.id] = message to uuid
            runJob("发送中…", {
                vault.lease(item.ref).getOrThrow().use { secret ->
                    FeishuUserChat.send(item, requireNotNull(secret).requestHeaders(), message, uuid)
                }
            }, { id ->
                attempts.remove(item.id)
                if (draft.text.toString().trim() == message) draft.text.clear()
                status.text = "已发送 #${id.takeLast(8)}"
                refresh?.invoke()
            }, "发送状态未确认，请先刷新检查；相同内容重试沿用原请求编号")
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        refresh?.invoke()
    }

    private fun <T> runJob(message: String, work: () -> T, success: (T) -> Unit, error: String = "操作失败，请重试") {
        if (busy) return
        busy = true
        status.text = message
        worker.execute {
            val result = runCatching(work)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false
                result.onSuccess(success).onFailure { status.text = error }
            }
        }
    }

    override fun onResume() { super.onResume(); repeat.postDelayed(poll, 15000) }
    override fun onPause() { repeat.removeCallbacks(poll); super.onPause() }

    @Deprecated("System back")
    override fun onBackPressed() {
        if (busy) { status.text = "请求处理中…"; return }
        if (active != null) home() else finish()
    }

    override fun onDestroy() {
        repeat.removeCallbacks(poll)
        worker.shutdown()
        super.onDestroy()
    }
}
