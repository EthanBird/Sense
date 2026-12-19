package io.github.ethanbird.senseime

import android.app.Activity
import android.widget.*
import io.github.ethanbird.senseime.brain.api.ActionSkillAuthMode
import io.github.ethanbird.senseime.brain.runtime.*
import java.util.UUID

internal class ApiShortcutEditor(
    host: Activity,
    private val views: SettingsViewFactory,
    private val tasks: SettingsTaskRunner,
) : LinearLayout(host) {
    private val repository = ApiShortcuts(host.applicationContext)
    private val list = LinearLayout(host).apply { orientation = VERTICAL }
    private val fields = LinearLayout(host).apply { orientation = VERTICAL; visibility = GONE }
    private val feedback = views.text("", 13f, R.color.sense_secondary)
    private val title = field("名称，例如：黄金现价")
    private val endpoint = field("https://…  固定 GET 地址")
    private val path = field("字段路径，例如 data.0.price")
    private val format = field("展示格式").apply { setText("{值}") }
    private val auth = Spinner(host).apply {
        adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, listOf("无需认证", "Bearer Token", "X-API-Key"))
        contentDescription = "认证方式"
    }
    private val secret = views.secretField(R.string.action_new_api, "单独填写令牌，无需认证则留空")
    private var key = 'a'
    private val keyMap = LinearLayout(host).apply { orientation = VERTICAL }
    private val keySummary = views.text("", 14f, R.color.sense_accent)
    private val discover = Button(host).apply {
        text = "访问服务，点选返回字段"
        setOnClickListener { execute(false, selecting = true) }
    }
    private val fieldPicker = LinearLayout(host).apply { orientation = VERTICAL }

    private fun keyboard() {
        keyMap.removeAllViews()
        keySummary.text = "长按 ${key.uppercaseChar()} 后上滑"
        listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").forEach { letters ->
            val row = LinearLayout(context).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL }
            val margin = views.dp((10 - letters.length) * 7)
            row.setPadding(margin, views.dp(3), margin, 0)
            letters.forEach { letter ->
                row.addView(TextView(context).apply {
                    val selected = key == letter
                    text = letter.uppercase()
                    gravity = android.view.Gravity.CENTER
                    isFocusable = true
                    isSelected = selected
                    contentDescription = "绑定到 " + text
                    background = views.rounded(context.getColor(if (selected) R.color.sense_accent else R.color.sense_background), views.dp(6).toFloat())
                    foreground = views.selectableItemBackground()
                    setTextColor(if (selected) android.graphics.Color.WHITE else context.getColor(R.color.sense_primary))
                    setOnClickListener { key = letter; keyboard() }
                }, LayoutParams(0, views.dp(43), 1f).apply { setMargins(2, 0, 2, 0) })
            }
            keyMap.addView(row)
        }
    }
    private val trial = views.secondaryButton(R.string.action_test_api) { execute(false) }
    private val save = views.primaryButton(R.string.action_save_api) { execute(true) }

    init {
        orientation = VERTICAL
        addView(list)
        addView(views.secondaryButton(R.string.action_new_api) {
            fields.visibility = if (fields.visibility == VISIBLE) GONE else VISIBLE
            if (fields.visibility == GONE) secret.text.clear()
        })
        addView(fields)
        fields.addView(views.text("参数写在地址中，密钥只填令牌框。试运行会直接访问该服务。正式调用把所选字段写入本机技能历史，不保存整份响应。", 13f, R.color.sense_secondary))
        keyboard()
        listOf(title, endpoint, auth, secret, discover, fieldPicker, path, format, keySummary, keyMap, trial, save).forEach {
            fields.addView(it.withTop(views.dp(8)))
        }
        addView(feedback.withTop(views.dp(6)))
        refresh()
    }

    private fun field(label: String) = EditText(context).apply {
        hint = label
        setSingleLine()
        textSize = 14f
        contentDescription = label
        isSaveEnabled = false
        imeOptions = android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    private fun execute(persist: Boolean, selecting: Boolean = false) {
        fieldPicker.removeAllViews()
        val item = runCatching {
            ApiShortcut("api-" + UUID.randomUUID(), title.text.toString().trim().ifEmpty { if (persist) "" else "试运行" }, key,
                endpoint.text.toString().trim(), if (selecting) "value" else path.text.toString().trim(), format.text.toString(),
                ActionSkillAuthMode.entries[auth.selectedItemPosition])
        }.getOrElse { feedback.text = "请检查名称、HTTPS 地址、字段路径和格式中的 {值}"; return }
        val token = secret.text.toString().toCharArray()
        if ((item.credential() == null) != token.isEmpty() || token.any { it == '\n' || it == '\r' }) {
            token.fill(0.toChar())
            feedback.text = "请检查认证方式与令牌是否一致"
            return
        }
        discover.isEnabled = false
        trial.isEnabled = false
        save.isEnabled = false
        feedback.text = if (persist) "正在保存…" else "正在访问 ${item.uri.host}…"
        var fieldsFound = emptyList<String>()
        val accepted = tasks.execute({
            try {
                if (persist) {
                    val catalog = AgentSkillStore(context.applicationContext).loadCatalog().getOrThrow()
                    require(catalog.bindings.none { it.slot.keyCode == item.key.code && it.slot.direction.name == "UP" })
                    repository.save(item, token)
                    "已保存 · 返回键盘后长按 ${item.key.uppercaseChar()} 上滑"
                } else {
                    item.credential()?.let { ActionCredentialMaterial(it, token) }.use {
                        if (selecting) {
                            fieldsFound = item.discover(it)
                            if (fieldsFound.isEmpty()) "未发现可用字段" else "点选一个字段，再试运行查看结果"
                        } else {
                            val response = item.request(UUID.randomUUID().toString(), it)
                            response.insertText + " · " + item.uri.host + " · " +
                                java.text.DateFormat.getTimeInstance().format(java.util.Date(response.observedAtEpochMs))
                        }
                    }
                }
            } finally { token.fill(0.toChar()) }
        }) { result ->
            discover.isEnabled = true
            trial.isEnabled = true
            save.isEnabled = true
            feedback.text = result.getOrElse { if (persist) "保存失败，请检查绑定冲突或凭据" else "试运行失败，请检查服务、认证和字段路径" }
            if (selecting && result.isSuccess) fieldsFound.forEach { candidate ->
                fieldPicker.addView(Button(context).apply {
                    isAllCaps = false
                    text = candidate
                    setOnClickListener {
                        path.setText(candidate)
                        fieldPicker.removeAllViews()
                        feedback.text = "已选 $candidate"
                    }
                })
            }
            if (persist && result.isSuccess) {
                secret.text.clear()
                fields.visibility = GONE
                refresh()
            }
        }
        if (!accepted) {
            token.fill(0.toChar())
            discover.isEnabled = true
            trial.isEnabled = true
            save.isEnabled = true
            feedback.text = "任务未启动，请重试"
        }
    }

    private fun refresh() {
        tasks.refresh("api-shortcuts", { repository.list() }) { result ->
            list.removeAllViews()
            result.onFailure { feedback.text = "读取 API 技能失败" }.getOrNull()?.forEach { item ->
                list.addView(LinearLayout(context).apply {
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    addView(views.text("${item.name} · ${item.key.uppercaseChar()} ↑\n${item.uri.host} · ${item.path}", 14f, R.color.sense_primary),
                        LayoutParams(0, -2, 1f))
                    addView(Button(context).apply {
                        text = "移除"
                        setOnClickListener {
                            tasks.execute({ repository.remove(item.id) }) {
                                if (it.isFailure) feedback.text = "移除失败，请重试"
                                refresh()
                            }
                        }
                    })
                })
            }
        }
    }
}
