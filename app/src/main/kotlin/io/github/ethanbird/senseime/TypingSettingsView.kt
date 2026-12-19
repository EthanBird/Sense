package io.github.ethanbird.senseime

import android.app.Activity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import io.github.ethanbird.senseime.config.*

/** Reuses the real IME; no preview keyboard or duplicate input pipeline. */
internal class TypingSettingsView(
    private val host: Activity,
    private val views: SettingsViewFactory,
    private val save: (TypingOptions) -> Unit,
) : LinearLayout(host) {
    private val controls = mutableListOf<(TypingOptions) -> Unit>()
    private var model: TypingOptions? = null
    private var rendering = false
    private var initial: TypingOptions? = null
    private val examples = EditText(host).apply {
        hint = "试试打字、长按和滑动空格"
        minLines = 2
        maxLines = 5
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        privateImeOptions = "sense.try"
        isSaveEnabled = false
        setAutofillHints(null)
    }
    private val phrases = EditText(host).apply {
        hint = "dz=稍后把地址发给你\nchengche=程彻"
        minLines = 2
        maxLines = 6
        filters = arrayOf(android.text.InputFilter.LengthFilter(8192))
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    init {
        orientation = VERTICAL
        addView(views.text("试打与手感", 18f, R.color.sense_primary, android.graphics.Typeface.BOLD))
        addView(examples)
        addView(views.text("试打不学习。点击试打框使用当前输入法；需要先切换到 Sense。", 12f, R.color.sense_secondary))
        choice("触感", listOf("跟随系统", "仅操作", "关闭"), { it.feedback.ordinal }) { m, i -> m.copy(feedback = FeedbackMode.entries[i]) }
        choice("外观", listOf("跟随系统", "浅色", "深色", "高对比"), { it.theme.ordinal }) { m, i -> m.copy(theme = KeyboardTheme.entries[i]) }
        choice("键盘位置", listOf("全宽", "左手", "右手"), { it.hand.ordinal }) { m, i -> m.copy(hand = HandLayout.entries[i]) }
        choice("键区额外边距", listOf("默认", "4 dp", "8 dp", "12 dp"), { it.edgeDp / 4 }) { m, i -> m.copy(edgeDp = i * 4) }
        toggle("符号面板 · 自动补齐成对标点", { it.pairSymbols }) { m, v -> m.copy(pairSymbols = v) }
        addView(views.text("符号和表情在首组显示最近使用项，长按可固定或取消。", 12f, R.color.sense_secondary))
        toggle("按键音", { it.sound }) { m, v -> m.copy(sound = v) }
        toggle("键帽预览", { it.preview }) { m, v -> m.copy(preview = v) }
        toggle("减少动画", { it.reduceMotion }) { m, v -> m.copy(reduceMotion = v) }
        toggle("数字行 · 空间足够时显示", { it.numberRow }) { m, v -> m.copy(numberRow = v) }
        toggle("横滑空格移动光标", { it.spaceCursor }) { m, v -> m.copy(spaceCursor = v) }
        if ((host.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            toggle("实验 · 离线词级对照（不改首选）", { it.wordShadow }) { m, v -> m.copy(wordShadow = v) }
            addView(views.text("仅统计排序差异与耗时，不保存输入内容。关闭后释放实验模型。", 12f, R.color.sense_secondary))
        }
        toggle("上屏后联想", { it.associations }) { m, v -> m.copy(associations = v) }
        toggle("语音结束后先校改 · 点写入才上屏", { it.voiceReview }) { m, v -> m.copy(voiceReview = v) }
        toggle("保存剪贴板历史", { it.clipboard }) { m, v -> m.copy(clipboard = v) }
        val expiry = listOf(1, 24, 168, 0)
        choice("未固定内容保留", listOf("1 小时", "1 天", "7 天", "长期"), {
            expiry.indexOf(it.clipExpiryHours).coerceAtLeast(0)
        }) { m, i -> m.copy(clipExpiryHours = expiry[i]) }
        toggle("隐私输入 · 暂停学习和剪贴记录", { it.privateMode }) { m, v -> m.copy(privateMode = v) }
        addView(android.widget.Button(host).apply {
            text = "管理个人词库与剪贴板"
            setOnClickListener {
                host.startActivity(android.content.Intent().setClassName(host,
                    "io.github.ethanbird.senseime.service.LocalDataActivity"))
            }
        })
        addView(views.text("内置专业词表 · 关闭即移出候选，不清除个人学习", 14f, R.color.sense_secondary))
        toggle("软件开发与人工智能", { it.technicalTerms }) { m, v -> m.copy(technicalTerms = v) }
        toggle("金融与交易", { it.financeTerms }) { m, v -> m.copy(financeTerms = v) }
        toggle("小鹤双拼 · 26 键中文", { it.doublePinyin }) { m, v -> m.copy(doublePinyin = v) }
        addView(views.text("声母  zh V · ch I · sh U　零声母按韵母首字母起键\nQ iu　W ei　E e　R uan　T üe　Y un　U u　I i　O uo/o　P ie\nA a　S ong/iong　D ai　F en　G eng　H ang　J an　K ing/uai　L iang/uang\nZ ou　X ia/ua　C ao　V ui/ü　B in　N iao　M ian", 12f, R.color.sense_secondary))
        addView(views.secondaryButton(R.string.typing_restore) {
            val before = initial ?: return@secondaryButton
            change(before.copy(shortcuts = model?.shortcuts.orEmpty()))
        }.withTop(views.dp(8)))
        addView(views.text("置顶词与快捷短语", 17f, R.color.sense_primary, android.graphics.Typeface.BOLD).withTop(views.dp(18)))
        addView(views.text("每行一个：全拼或缩写=正文。可用 {日期}、{时间}、{星期}，用 {光标} 标出待填位置。!拼音=词 表示少推荐。删除行可恢复。", 13f, R.color.sense_secondary))
        addView(phrases)
        addView(views.primaryButton(R.string.typing_save_phrases) {
            val rows = phrases.text.toString().lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (rows.any { !it.matches(Regex("!?[a-zA-Z]{1,64}=.{1,512}")) || it.substringAfter('=').replace("{光标}", "").isBlank() }) {
                phrases.error = "请按 字母=正文 填写，每行正文最多 512 字"
            } else {
                model?.let { change(it.copy(shortcuts = rows.distinct().joinToString("\n"))) }
                phrases.clearFocus()
            }
        })
        addView(views.text("输入方案与高度", 17f, R.color.sense_primary, android.graphics.Typeface.BOLD).withTop(views.dp(22)))
    }

    private fun change(next: TypingOptions) {
        if (rendering || model == next) return
        save(next)
        bind(next)
    }

    fun bind(value: TypingOptions) {
        if (initial == null) initial = value
        rendering = true
        if (!phrases.hasFocus() && (model == null || model?.shortcuts != value.shortcuts)) phrases.setText(value.shortcuts)
        model = value
        controls.forEach { it(value) }
        rendering = false
    }

    fun refreshTrial() {
        if (examples.hasFocus()) host.getSystemService(InputMethodManager::class.java).restartInput(examples)
    }

    private fun toggle(label: String, read: (TypingOptions) -> Boolean, edit: (TypingOptions, Boolean) -> TypingOptions) {
        val field = Switch(host).apply {
            text = label
            textSize = 15f
            minimumHeight = views.dp(48)
            isEnabled = false
            setOnCheckedChangeListener { _, checked -> model?.let { change(edit(it, checked)) } }
        }
        controls += { field.isEnabled = true; field.isChecked = read(it) }
        addView(field)
    }

    private fun choice(label: String, values: List<String>, read: (TypingOptions) -> Int, edit: (TypingOptions, Int) -> TypingOptions) {
        val field = Spinner(host).apply {
            contentDescription = label
            minimumHeight = views.dp(48)
            isEnabled = false
            adapter = ArrayAdapter(host, android.R.layout.simple_spinner_dropdown_item, values)
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (position == selectedItemPosition) model?.let { change(edit(it, position)) }
                }
            }
        }
        controls += { field.isEnabled = true; if (field.selectedItemPosition != read(it)) field.setSelection(read(it), false) }
        addView(LinearLayout(host).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(views.text(label, 15f, R.color.sense_primary), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(field, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.5f))
        })
    }
}
