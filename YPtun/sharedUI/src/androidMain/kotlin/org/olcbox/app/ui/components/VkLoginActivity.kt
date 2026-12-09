package org.olcbox.app.ui.components

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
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
    if (lower.startsWith("http://") ||
        lower.startsWith("https://") ||
        lower.startsWith("about:") ||
        lower.startsWith("blob:") ||
        lower.startsWith("data:") ||
        lower.startsWith("javascript:")
    ) {
        return false
    }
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
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cookiePoll = object : Runnable {
        override fun run() {
            if (!captured && !isFinishing && !isDestroyed) {
                finishIfReady(force = false)
                if (!captured) {
                    mainHandler.postDelayed(this, 1000L)
                }
            }
        }
    }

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

        val reloadBtn = Button(this).apply {
            text = "↻"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { webView?.reload() }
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
        topBar.addView(reloadBtn)
        topBar.addView(doneBtn)
        topBar.addView(closeBtn)

        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
        }

        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        if (!hasVkSessionCookie(collectVkCookies())) {
            cm.removeAllCookies(null)
            cm.flush()
        }

        val wv = WebView(this).apply {
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowContentAccess = true
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            settings.javaScriptCanOpenWindowsAutomatically = true
            settings.setSupportMultipleWindows(true)
            settings.mediaPlaybackRequiresUserGesture = false
            settings.userAgentString = settings.userAgentString
                .replace(Regex(""";\s*wv\b""", RegexOption.IGNORE_CASE), "")
            cm.setAcceptThirdPartyCookies(this, true)
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progressBar.progress = newProgress
                    progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
                }

                override fun onPermissionRequest(request: PermissionRequest?) {
                    request?.deny()
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?,
                ): Boolean {
                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                    val popup = WebView(this@VkLoginActivity).apply {
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                pView: WebView?,
                                request: WebResourceRequest?,
                            ): Boolean {
                                val targetUrl = request?.url?.toString().orEmpty()
                                if (targetUrl.isNotBlank() && !handleNonHttpVkUrl(view, targetUrl)) {
                                    view?.loadUrl(targetUrl)
                                }
                                pView?.destroy()
                                return true
                            }
                        }
                    }
                    transport.webView = popup
                    resultMsg.sendToTarget()
                    return true
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    if (request?.isForMainFrame == false) return false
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

                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    if (view != null && !isFinishing && !isDestroyed) {
                        view.reload()
                        return true
                    }
                    return super.onRenderProcessGone(view, detail)
                }
            }
            loadUrl("https://m.vk.com/")
        }
        webView = wv
        mainHandler.postDelayed(cookiePoll, 1000L)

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
        mainHandler.removeCallbacks(cookiePoll)
        webView?.destroy()
        webView = null
        super.onDestroy()
    }

    companion object {
        const val EXTRA_COOKIES = "vk_cookies"
        const val EXTRA_USER_AGENT = "vk_user_agent"
    }
}
