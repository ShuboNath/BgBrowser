package com.example.bgbrowser

import android.app.Activity
import android.content.Context
import android.content.Intent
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
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(address, LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(web, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
        root = FrameLayout(this).apply { addView(column) }
        setContentView(root)

        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            // Ignore links that try to open other apps
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.url.scheme !in listOf("http", "https")
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (!address.hasFocus()) address.setText(url)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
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
