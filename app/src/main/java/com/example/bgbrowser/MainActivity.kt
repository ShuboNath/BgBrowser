package com.example.bgbrowser

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams
import android.view.inputmethod.EditorInfo
import android.webkit.*
import android.widget.*

// Keeps the page "visible" when the screen turns off, so video is not paused.
class BackgroundWebView(context: Context) : WebView(context) {
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(View.VISIBLE)
    }
}

class MainActivity : Activity() {
    @Volatile private var blocked: Set<String> = emptySet()
    private val prefs by lazy { getSharedPreferences("ui", MODE_PRIVATE) }

    private fun isBlocked(host: String?): Boolean {
        var h = host?.lowercase() ?: return false
        while (h.contains('.')) {
            if (h in blocked) return true
            h = h.substringAfter('.')
        }
        return false
    }

    private fun button(label: String, action: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 22f
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        val d = resources.displayMetrics.density
        minWidth = (40 * d).toInt()
        minHeight = (48 * d).toInt()
        setOnClickListener { action() }
    }

    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = BackgroundWebView(this)
        val address = EditText(this).apply {
            hint = "Search or type address"
            setSingleLine()
            setSelectAllOnFocus(true)
            imeOptions = EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { v, _, _ ->
                val t = v.text.toString().trim()
                web.loadUrl(when {
                    t.startsWith("http://") || t.startsWith("https://") -> t
                    t.contains('.') && !t.contains(' ') -> "https://$t"
                    else -> "https://duckduckgo.com/?q=" + Uri.encode(t)
                })
                web.requestFocus()
                true
            }
        }
        Thread { blocked = assets.open("blocklist.txt").bufferedReader().readLines().toHashSet() }.start()

        val blue = getColor(R.color.deep_blue)
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        val pill = GradientDrawable().apply { cornerRadius = 60f }
        address.background = pill
        address.textSize = 15f
        address.setPadding(36, 20, 36, 20)
        address.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI

        var dark = prefs.getBoolean("dark", true)
        lateinit var column: LinearLayout
        lateinit var mode: TextView
        fun applyTheme() {
            val back = if (dark) Color.BLACK else Color.WHITE
            column.setBackgroundColor(back)
            web.setBackgroundColor(back)
            pill.setColor(if (dark) Color.parseColor("#1C2233") else Color.WHITE)
            address.setTextColor(if (dark) Color.WHITE else Color.BLACK)
            address.setHintTextColor(Color.GRAY)
            mode.text = if (dark) "☀" else "☾"
            if (android.os.Build.VERSION.SDK_INT >= 29)
                web.settings.forceDark = if (dark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
        }
        mode = button("") {
            dark = !dark
            prefs.edit().putBoolean("dark", dark).apply()
            applyTheme()
        }
        val bar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(blue)
            setPadding(8, 12, 8, 12)
            addView(button("‹") { if (web.canGoBack()) web.goBack() })
            addView(address, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(button("↻") { web.reload() })
            addView(mode)
            addView(button("✕") {
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                web.clearCache(true)
                web.clearHistory()
                Toast.makeText(context, "Browsing data cleared", Toast.LENGTH_SHORT).show()
            })
        }
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar)
            addView(progress, LayoutParams.MATCH_PARENT, 8)
            addView(web, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
        window.statusBarColor = blue
        window.navigationBarColor = Color.BLACK
        applyTheme()
        root = FrameLayout(this).apply { addView(column) }
        setContentView(root)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        web.settings.setGeolocationEnabled(false)
        web.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!isBlocked(request.url.host)) return null
                val page = if (request.isForMainFrame) "<h2>Blocked: this site is on the ad/malware list.</h2>" else ""
                return WebResourceResponse("text/html", "utf-8", page.byteInputStream())
            }
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { progress.visibility = View.VISIBLE }
            // Ignore links that try to open other apps
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.url.scheme !in listOf("http", "https")
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (!address.hasFocus()) address.setText(url)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, value: Int) {
                progress.progress = value
                progress.visibility = if (value < 100) View.VISIBLE else View.INVISIBLE
            }
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                fullView = view
                fullCallback = callback
                root.addView(view)
                window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            }
            override fun onHideCustomView() {
                fullView?.let { root.removeView(it) }
                fullView = null
                window.decorView.systemUiVisibility = 0
            }
        }
        web.loadUrl("https://duckduckgo.com")

        PlayService.toggle = {
            web.evaluateJavascript(
                "(function(){var v=document.querySelector('video,audio');" +
                "if(v){v.paused?v.play():v.pause()}})()", null)
        }
        startForegroundService(Intent(this, PlayService::class.java))
    }

    override fun onBackPressed() {
        when {
            fullView != null -> { fullCallback?.onCustomViewHidden(); web.webChromeClient?.onHideCustomView() }
            web.canGoBack() -> web.goBack()
            else -> moveTaskToBack(true)
        }
    }

    override fun onDestroy() {
        PlayService.toggle = null
        stopService(Intent(this, PlayService::class.java))
        web.destroy()
        super.onDestroy()
    }
}
