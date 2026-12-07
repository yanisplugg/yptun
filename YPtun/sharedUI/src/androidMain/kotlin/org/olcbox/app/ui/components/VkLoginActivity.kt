package org.olcbox.app.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

private val VK_COOKIE_ORIGINS = listOf(
    "https://vk.com",
    "https://vk.ru",
    "https://m.vk.com",
    "https://m.vk.ru",
    "https://login.vk.ru",
    "https://login.vk.com",
    "https://id.vk.com",
    "https://id.vk.ru",
)

internal fun collectVkCookies(): String {
    val cm = CookieManager.getInstance()
    cm.flush()
    val merged = linkedMapOf<String, String>()
    for (origin in VK_COOKIE_ORIGINS) {
        val raw = cm.getCookie(origin).orEmpty()
        for (part in raw.split(';')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val name = part.substring(0, eq).trim()
            val value = part.substring(eq + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                merged[name] = value
            }
        }
    }
    return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
}

internal fun hasVkSessionCookie(cookieHeader: String): Boolean {
    if (cookieHeader.isBlank()) return false
    val keys = cookieHeader.split(';')
        .mapNotNull { part ->
            val eq = part.indexOf('=')
            if (eq <= 0) null
            else {
                val k = part.substring(0, eq).trim()
                val v = part.substring(eq + 1).trim()
                if (k.isNotEmpty() && v.isNotEmpty() && v != "deleted") k else null
            }
        }
        .toSet()
    // Only remixsid marks a fully authenticated VK session.
    return "remixsid" in keys
}

internal fun handleNonHttpVkUrl(view: WebView?, rawUrl: String?): Boolean {
    val url = rawUrl?.trim().orEmpty()
    if (url.isEmpty()) return false
    val lower = url.lowercase()
    if (lower.startsWith("http://") || lower.startsWith("https://")) return false
    if (lower.startsWith("intent://")) {
        val fallback = Regex("(?:^|;)S\\.browser_fallback_url=([^;]+)").find(url)?.groupValues?.getOrNull(1)
            ?.let { Uri.decode(it) }
        if (!fallback.isNullOrBlank() && (fallback.startsWith("http://") || fallback.startsWith("https://"))) {
            view?.loadUrl(fallback)
        }
    }
    return true
}

class VkLoginActivity : ComponentActivity() {
    private var webView: WebView? = null
    private var captured = false

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun finishIfReady(force: Boolean) {
        if (captured) return
        val wv = webView ?: return
        val cookies = collectVkCookies()
        if ((force && cookies.isNotBlank()) || hasVkSessionCookie(cookies)) {
            captured = true
            val ua = runCatching { wv.settings.userAgentString }.getOrDefault("")
            setResult(
                Activity.RESULT_OK,
                Intent().apply {
                    putExtra(EXTRA_COOKIES, cookies)
                    putExtra(EXTRA_USER_AGENT, ua)
                },
            )
            finish()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#111318"))
            fitsSystemWindows = true
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(8))
            setBackgroundColor(Color.parseColor("#181B22"))
        }

        val titleView = TextView(this).apply {
            text = "Вход в аккаунт VK"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val doneBtn = Button(this).apply {
            text = "Готово"
            isAllCaps = false
            setTextColor(Color.parseColor("#6EA8FE"))
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { finishIfReady(force = true) }
        }

        val closeBtn = Button(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener {
                setResult(Activity.RESULT_CANCELED)
                finish()
            }
        }

        topBar.addView(titleView)
        topBar.addView(doneBtn)
        topBar.addView(closeBtn)

        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
        }

        val wv = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(false)
            settings.userAgentString = settings.userAgentString
                .replace("; wv)", ")")
                .replace("; wv;", ";")
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    return handleNonHttpVkUrl(view, request?.url?.toString())
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    finishIfReady(force = false)
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    finishIfReady(force = false)
                }
            }
            loadUrl("https://m.vk.com/")
        }
        webView = wv

        root.addView(topBar)
        root.addView(progressBar)
        root.addView(wv)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (wv.canGoBack()) {
                    wv.goBack()
                } else {
                    setResult(Activity.RESULT_CANCELED)
                    finish()
                }
            }
        })
    }

    override fun onDestroy() {
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_COOKIES = "vk_cookies"
        const val EXTRA_USER_AGENT = "vk_user_agent"
    }
}
