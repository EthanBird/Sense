package io.github.ethanbird.senseime.service

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/** Lives inside the IME window; it never takes editor focus or opens a second keyboard. */
internal class ImeQuickPanel(
    context: Context,
    dark: Boolean,
    label: String,
    buttons: List<Pair<String, () -> Unit>>,
    close: () -> Unit,
) : LinearLayout(context) {
    init {
        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        orientation = VERTICAL
        isClickable = true
        elevation = dp(5).toFloat()
        setBackgroundColor(if (dark) 0xff20242a.toInt() else 0xfffafbfc.toInt())
        val title = TextView(context).apply {
            text = label
            textSize = 13f
            setSingleLine()
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(14), dp(8), dp(14), 0)
            setTextColor(if (dark) 0xffd3dce6.toInt() else 0xff465568.toInt())
        }
        addView(title)
        val row = LinearLayout(context)
        (buttons + ("关闭" to close)).forEach { (name, action) ->
            row.addView(TextView(context).apply {
                text = name
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = Typeface.DEFAULT_BOLD
                minWidth = dp(54)
                minHeight = dp(46)
                setPadding(dp(13), 0, dp(13), 0)
                setTextColor(if (dark) 0xffa6caff.toInt() else 0xff2057a6.toInt())
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x288294aa), null,
                    android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE),
                )
                setOnClickListener { close(); action() }
            })
        }
        addView(HorizontalScrollView(context).apply { addView(row) })
    }
}
