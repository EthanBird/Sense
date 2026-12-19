package io.github.ethanbird.senseime

import android.app.Activity
import android.os.Bundle
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class TelegramWebFirst : TelegramWeb(1)
class TelegramWebSecond : TelegramWeb(2)

/** Separate process and WebView storage for each user. No bridge, script injection or bot credentials. */
abstract class TelegramWeb(private val profile: Int) : Activity() {
    private var browser: WebView? = null
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val username = intent.getStringExtra("username").orEmpty()
        if (!RemoteChannel.validUsername(username)) { finish(); return }
        if (!directoryReady) {
            if (runCatching { WebView.setDataDirectorySuffix("tg-profile-$profile") }.isFailure) {
                setContentView(TextView(this).apply { text = "独立账号存储启动失败，请关闭重试。" })
                return
            }
            directoryReady = true
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fitsSystemWindows = true }
        val nav = LinearLayout(this)
        nav.addView(Button(this).apply { text = "返回"; setOnClickListener { finish() } })
        nav.addView(TextView(this).apply {
            text = "Telegram $profile · @$username\n未定位时请在网页内搜索该用户名"
            textSize = 12f
            setTextIsSelectable(true)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        nav.addView(Button(this).apply { text = "重开"; setOnClickListener { open(username) } })
        root.addView(nav)
        val web = WebView(this)
        browser = web
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                return request.isForMainFrame &&
                    (url.scheme != "https" || url.host != "web.telegram.org" || url.port !in listOf(-1, 443))
            }
        }
        root.addView(web, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        open(username)
    }

    private fun open(username: String) { browser?.loadUrl("https://web.telegram.org/k/#@$username") }

    override fun onDestroy() {
        browser?.let { (it.parent as? android.view.ViewGroup)?.removeView(it); it.stopLoading(); it.destroy() }
        browser = null
        super.onDestroy()
    }

    private companion object { var directoryReady = false }
}
