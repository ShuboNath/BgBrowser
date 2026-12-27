package com.example.bgbrowser

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.os.Environment
import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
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
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import java.io.File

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
        if (!prefs.getBoolean("adblock", true)) return false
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
    private val tabs = mutableListOf<WebView>()
    // Video files each tab has requested, including from embedded players
    private val seen = java.util.concurrent.ConcurrentHashMap<WebView, MutableSet<String>>()
    // Applied to the full address, because some streams name their format in the query
    private val streamExt = Regex("(?i)\\.(m3u8|mpd)(?:[?#]|$)")
    private val streamHint = Regex("(?i)[?&](format|type|mime)=[^&#]*(m3u8|mpegurl|mpd|hls(?![a-z])|dash(?![a-z]))")
    private val mediaExt = Regex("(?i)\\.(mp4|webm|m4v)(?:[?#]|$)")
    private val dashMark = Regex("(?i)(\\.mpd(?:[?#]|$)|[?&](format|type|mime)=[^&#]*(mpd|dash(?![a-z])))")

    private fun isStream(url: String) = streamExt.containsMatchIn(url) || streamHint.containsMatchIn(url)
    private fun isMediaUrl(url: String) = mediaExt.containsMatchIn(url) || isStream(url)

    private lateinit var root: FrameLayout
    private var fullView: View? = null
    private var fullCallback: WebChromeClient.CustomViewCallback? = null

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_LONG).show()
    private fun isYouTube(url: String?): Boolean {
        val h = Uri.parse(url ?: "").host ?: return false
        return listOf("youtube.com", "youtu.be", "googlevideo.com", "youtube-nocookie.com")
            .any { h == it || h.endsWith(".$it") }
    }

    // Offers only the main video: playing first, then longest, then largest
    private fun findVideos() {
        val page = web.url
        if (isYouTube(page)) return toast("Downloads are not supported on YouTube")
        val js = """(function(){
            var all=Array.from(document.querySelectorAll('video')).filter(function(v){return v.currentSrc&&v.offsetWidth>0});
            function score(v){return (v.paused?0:1e12)+(isFinite(v.duration)?v.duration:0)*1e6+v.offsetWidth*v.offsetHeight}
            all.sort(function(a,b){return score(b)-score(a)});
            var m=all[0], out=[];
            if(m){
              var len=isFinite(m.duration)?Math.floor(m.duration/60)+'m '+Math.floor(m.duration%60)+'s':'unknown length';
              out.push([m.currentSrc,(m.videoHeight?m.videoHeight+'p':'Current')+' · '+len]);
              m.querySelectorAll('source').forEach(function(s){
                if(s.src!=m.currentSrc) out.push([s.src,(s.getAttribute('label')||s.getAttribute('size')||s.getAttribute('res')||'Other version')+' · '+len]);});
            } else if(!document.querySelector('iframe')){
              document.querySelectorAll('a[href]').forEach(function(a){out.push([a.href,'Link: '+a.textContent.trim().slice(0,30)])});
            }
            return out;})()"""
        web.evaluateJavascript(js) { result ->
            val found = LinkedHashMap<String, String>()
            val list = org.json.JSONTokener(result).nextValue() as? org.json.JSONArray
            for (i in 0 until (list?.length() ?: 0)) {
                val item = list!!.getJSONArray(i)
                val url = item.getString(0)
                val uri = Uri.parse(url)
                if (uri.scheme == "https" && isMediaUrl(url) && !isYouTube(url) && !isBlocked(uri.host))
                    found.putIfAbsent(url, item.getString(1))
            }
            seen[web]?.toList()?.forEach { url ->
                val uri = Uri.parse(url)
                if (uri.scheme == "https" && !isYouTube(url))
                    found.putIfAbsent(url, (if (isStream(url)) "Stream: " else "Detected: ") + (uri.lastPathSegment ?: "video"))
            }
            downloadScreen(found, page)
        }
    }

    // URL box, preview window and video list on one panel
    private fun downloadScreen(found: Map<String, String>, page: String?) {
        var chosen: String? = null
        val player = VideoView(this)
        val info = label(if (found.isEmpty()) "No videos detected on this page" else "Tap a video to preview it", 13f, faded())
        val input = EditText(this).apply {
            hint = "Paste a video or stream address"
            setSingleLine()
            textSize = 14f
            setTextColor(ink())
            setHintTextColor(faded())
            background = rounded(cardColor(), 24)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        fun select(url: String) {
            val uri = Uri.parse(url)
            if (uri.scheme != "https" || !isMediaUrl(url) || isYouTube(url) || isBlocked(uri.host))
                return toast("This address can't be downloaded. Use a direct https video address or HLS/DASH stream.")
            chosen = url
            player.stopPlayback()
            if (dashMark.containsMatchIn(url)) {
                info.text = "DASH stream: no preview. It will be saved as MP4."
                return
            }
            info.text = "Loading preview…"
            player.setVideoURI(uri, mapOf(
                "Referer" to (page ?: ""),
                "Cookie" to (CookieManager.getInstance().getCookie(url) ?: ""),
                "User-Agent" to web.settings.userAgentString))
        }
        player.setOnPreparedListener {
            val secs = it.duration / 1000
            info.text = "Quality: ${minOf(it.videoWidth, it.videoHeight)}p · ${secs / 60}m ${secs % 60}s"
            it.start()
        }
        player.setOnErrorListener { _, _, _ -> info.text = "Preview not available for this video"; true }
        web.evaluateJavascript("document.querySelectorAll('video').forEach(function(v){v.pause()})", null)

        sheet("Download video") { dialog, panel ->
            panel.add(input, 14)
            panel.add(action("Preview this address") { select(input.text.toString().trim()) })
            val frame = FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(player, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            }
            panel.addView(frame, LinearLayout.LayoutParams(-1, dp(180)).apply { topMargin = dp(12) })
            panel.add(info, 8)
            found.forEach { (url, name) -> panel.add(action(name) { select(url) }, 8) }
            panel.add(action("Download", true) {
                val url = chosen
                if (url == null) toast("Choose a video first") else { dialog.dismiss(); download(url, page) }
            }, 16)
            panel.add(action("My downloads") { showDownloads() }, 8)
            dialog.setOnDismissListener { player.stopPlayback() }
        }
    }

    private fun download(url: String, page: String?) {
        val guess = URLUtil.guessFileName(url, null, null)
        val ext = if (isStream(url)) "mp4" else guess.substringAfterLast('.', "mp4")
        val title = web.title.orEmpty().replace(Regex("[\\\\/:*?\"<>|%]"), "_").trim().take(100)
            .ifEmpty { guess.substringBeforeLast('.') }
        val input = EditText(this).apply {
            setSingleLine()
            setText(title)
            setSelectAllOnFocus(true)
        }
        val dialog = AlertDialog.Builder(this).setTitle("Name this video").setView(input)
            .setPositiveButton("Download") { _, _ ->
                val typed = input.text.toString().replace(Regex("[\\\\/:*?\"<>|%]"), "_").trim().take(100)
                val name = typed.ifEmpty { title } + "." + ext
                if (isStream(url)) downloadStream(url, page, name) else downloadFile(url, page, name)
            }
            .setNegativeButton("Cancel", null).create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun downloadFile(url: String, page: String?, name: String) {
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_MOVIES, "BG Browser Movies/$name")
        CookieManager.getInstance().getCookie(url)?.let { request.addRequestHeader("Cookie", it) }
        page?.let { request.addRequestHeader("Referer", it) }
        request.addRequestHeader("User-Agent", web.settings.userAgentString)
        getSystemService(DownloadManager::class.java).enqueue(request)
        toast("Download started")
    }

    // HLS/DASH: join the stream into a private temp file, then publish it through MediaStore
    private fun downloadStream(url: String, page: String?, wanted: String) {
        var name = wanted
        var n = 2
        val used = getSharedPreferences("jobs", MODE_PRIVATE)
        while (used.contains(name)) name = wanted.removeSuffix(".mp4") + " (${n++}).mp4"
        val temp = File(getExternalFilesDir(Environment.DIRECTORY_MOVIES), name)
        fun clean(v: String) = v.replace("\r", "").replace("\n", "")
        // Some servers require an Origin that matches the Referer
        val pageUri = Uri.parse(page ?: "")
        val origin = if (pageUri.scheme != null && pageUri.authority != null)
            "Origin: ${clean("${pageUri.scheme}://${pageUri.authority}")}\r\n" else ""
        val headers = origin + "Accept: */*\r\n" + "Referer: ${clean(page ?: "")}\r\n" +
            "Cookie: ${clean(CookieManager.getInstance().getCookie(url) ?: "")}\r\n"
        // Each value is a separate argument, so a web address cannot add FFmpeg options.
        // The protocol list stops a playlist from reading files on the phone.
        val args = arrayOf(
            "-protocol_whitelist", "https,tls,tcp,hls,crypto,data",
            "-user_agent", clean(web.settings.userAgentString),
            "-headers", headers,
            "-i", url, "-c", "copy", temp.absolutePath)
        toast("Download started. See My downloads for progress.")
        prefs.edit().putBoolean("converting", true).commit()
        try {
        val app = applicationContext
        Jobs.update(app, name, status = "Downloading")
        Jobs.running[name] = 0L
        val running = FFmpegKit.executeWithArgumentsAsync(args, { session ->
            prefs.edit().putBoolean("converting", false).apply()
            val message: String
            if (ReturnCode.isSuccess(session.returnCode)) {
                message = try {
                    publish(temp, name)
                    Jobs.update(app, name, status = "Completed")
                    "Saved: $name"
                } catch (e: Exception) {
                    Jobs.update(app, name, status = "Saved in the app's own folder only")
                    "Downloaded, but kept in the app's own folder"
                }
            } else {
                temp.delete()
                if (ReturnCode.isCancel(session.returnCode)) {
                    Jobs.update(app, name, status = "Cancelled")
                    message = "Download cancelled"
                } else {
                    Jobs.update(app, name, status = "Failed")
                    message = "Stream download failed: " + session.allLogsAsString?.takeLast(400).orEmpty()
                }
            }
            Jobs.running.remove(name)
            Jobs.duration.remove(name)
            runOnUiThread { toast(message) }
        }, { log -> Jobs.readDuration(name, log.message) },
           { stats -> Jobs.progress(app, name, stats.time.toDouble(), stats.size.toLong()) })
        Jobs.running.replace(name, running.sessionId)
        } catch (e: Throwable) {
            temp.delete()
            Jobs.running.remove(name)
            Jobs.update(applicationContext, name, status = "Failed")
            prefs.edit().putBoolean("converting", false).apply()
            report("FFmpeg could not start:\n" + e.stackTraceToString())
        }
    }

    private fun report(text: String) {
        AlertDialog.Builder(this).setTitle("Error report")
            .setMessage(text.take(1500)).setPositiveButton("OK", null).show()
    }

    // Keep the last crash so it can be shown on the next launch
    private fun showLastCrash() {
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            prefs.edit().putString("crash", e.stackTraceToString()).commit()
            old?.uncaughtException(thread, e)
        }
        val crash = prefs.getString("crash", null)
        val converting = prefs.getBoolean("converting", false)
        prefs.edit().remove("crash").remove("converting").apply()
        if (crash != null) report(crash)
        else if (converting) report("The app closed during a stream download without a Java error. " +
            "This suggests a crash inside FFmpeg's native code.")
    }

    private fun publish(file: File, name: String) {
        if (android.os.Build.VERSION.SDK_INT < 29) error("Needs Android 10")
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/BG Browser Movies")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)!!
        try {
            contentResolver.openOutputStream(uri)!!.use { out -> file.inputStream().use { it.copyTo(out) } }
        } catch (e: Exception) {
            contentResolver.delete(uri, null, null)
            throw e
        }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        file.delete()
        Jobs.update(applicationContext, name, uri = uri.toString())
        val saved = prefs.getStringSet("streams", emptySet())!! + "$uri|$name"
        prefs.edit().putStringSet("streams", saved).apply()
    }

    private fun showDownloads() = showDownloadList()

    private var restoring = false
    private val started = mutableSetOf<WebView>()

    // Remember open tabs and write sign-in cookies to storage
    private fun saveSession() {
        if (restoring || tabs.isEmpty()) return
        val urls = org.json.JSONArray(tabs.map { it.url ?: (it.tag as? String) ?: "https://duckduckgo.com" })
        prefs.edit().putString("tabs", urls.toString()).putInt("current", tabs.indexOf(web)).apply()
    }

    private val idleHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var idleChecks = 0
    private val idleCheck = object : Runnable {
        override fun run() {
            val playing = getSystemService(android.media.AudioManager::class.java).isMusicActive
            idleChecks = if (playing || Jobs.running.isNotEmpty()) 0 else idleChecks + 1
            if (idleChecks >= 2) {
                tabs.forEach { it.onPause() }
                tabs.firstOrNull()?.pauseTimers()
                stopService(Intent(this@MainActivity, PlayService::class.java))
            } else idleHandler.postDelayed(this, 30000)
        }
    }

    override fun onStart() {
        super.onStart()
        idleHandler.removeCallbacks(idleCheck)
        tabs.forEach { it.onResume() }
        tabs.firstOrNull()?.resumeTimers()
        startForegroundService(Intent(this, PlayService::class.java))
    }

    override fun onStop() {
        idleChecks = 0
        idleHandler.postDelayed(idleCheck, 30000)
        saveSession()
        CookieManager.getInstance().flush()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showLastCrash()
        val holder = FrameLayout(this)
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
        Thread { blocked = assets.open("blocklist.txt").bufferedReader().readLines().toHashSet() +
            listOf("imasdk.googleapis.com", "imrworldwide.com", "springserve.com", "spotxchange.com") }.start()

        val blue = getColor(R.color.deep_blue)
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        lateinit var tabButton: TextView
        val pill = GradientDrawable().apply { cornerRadius = 60f }
        address.background = pill
        address.textSize = 15f
        address.setPadding(dp(18), 0, dp(18), 0)
        address.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI

        var dark = prefs.getBoolean("dark", true)
        lateinit var column: LinearLayout
        lateinit var topBar: LinearLayout
        lateinit var bottomBar: LinearLayout
        val icons = mutableListOf<ImageView>()
        fun applyTheme() {
            column.setBackgroundColor(surface())
            topBar.setBackgroundColor(surface())
            bottomBar.setBackgroundColor(surface())
            tabs.forEach { it.setBackgroundColor(surface()) }
            pill.setColor(cardColor())
            address.setTextColor(ink())
            address.setHintTextColor(faded())
            icons.forEach { it.setColorFilter(ink()) }
            tabButton.setTextColor(ink())
            tabButton.background = rounded(Color.TRANSPARENT, 6).apply { setStroke(dp(2), ink()) }
            if (android.os.Build.VERSION.SDK_INT >= 29)
                tabs.forEach { it.settings.forceDark = if (dark) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF }
        }
        fun icon(res: Int, name: String, onTap: () -> Unit) = ImageView(this).apply {
            setImageResource(res)
            contentDescription = name
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { onTap() }
            icons.add(this)
        }
        fun showSettings() {
            sheet("Settings") { dialog, panel ->
                fun toggle(name: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
                    text = name
                    isChecked = on
                    textSize = 15f
                    setTextColor(ink())
                    background = rounded(cardColor())
                    setPadding(dp(16), dp(14), dp(16), dp(14))
                    setOnCheckedChangeListener { _, value -> change(value) }
                }
                panel.add(toggle("Dark mode", dark) {
                    dark = it
                    prefs.edit().putBoolean("dark", it).apply()
                    applyTheme()
                    dialog.dismiss()
                    showSettings()
                }, 14)
                panel.add(toggle("Block ads and malware sites", prefs.getBoolean("adblock", true)) {
                    prefs.edit().putBoolean("adblock", it).apply()
                    web.reload()
                })
                panel.add(action("My downloads") { showDownloads() })
                panel.add(action("Clear browsing data") {
                    CookieManager.getInstance().removeAllCookies(null)
                    WebStorage.getInstance().deleteAllData()
                    tabs.forEach { it.clearCache(true); it.clearHistory() }
                    toast("Browsing data cleared")
                })
                panel.add(action("Done", true) { dialog.dismiss() }, 16)
            }
        }
        fun show(tab: WebView) {
            web = tab
            tabs.forEach { it.visibility = if (it == tab) View.VISIBLE else View.GONE }
            address.clearFocus()
            // Restored tabs load only when first shown
            val saved = tab.tag as? String
            if (saved != null && started.add(tab)) tab.loadUrl(saved)
            address.setText(tab.url ?: saved ?: "")
            progress.visibility = View.INVISIBLE
            tabButton.text = "${tabs.size}"
        }
        fun newTab(saved: String? = null) {
            val tab = BackgroundWebView(this)
            CookieManager.getInstance().setAcceptThirdPartyCookies(tab, false)
        tab.settings.javaScriptEnabled = true
        tab.settings.domStorageEnabled = true
        tab.settings.allowFileAccess = false
        tab.settings.allowContentAccess = false
        tab.settings.setGeolocationEnabled(false)
        tab.settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    var fx = 0f
            var fy = 0f
            tab.setOnTouchListener { v, e ->
                fx = e.x / v.width
                fy = e.y / v.height
                if (e.action == android.view.MotionEvent.ACTION_DOWN && !v.hasFocus()) v.requestFocus()
                false
            }
            fun menu(url: String, video: Boolean) {
                val items = mutableListOf("Open in new tab", "Copy address")
                if (video && isMediaUrl(url)) items.add("Download video")
                AlertDialog.Builder(this).setTitle(url.take(80))
                    .setItems(items.toTypedArray()) { _, i ->
                        when (i) {
                            0 -> { newTab(); web.loadUrl(url) }
                            1 -> {
                                getSystemService(android.content.ClipboardManager::class.java)
                                    .setPrimaryClip(android.content.ClipData.newPlainText("address", url))
                                toast("Copied")
                            }
                            else -> if (isYouTube(url) || isYouTube(tab.url)) toast("Downloads are not supported on YouTube")
                                else download(url, tab.url)
                        }
                    }.show()
            }
            tab.setOnLongClickListener {
                val hit = tab.hitTestResult
                when (hit.type) {
                    WebView.HitTestResult.SRC_ANCHOR_TYPE -> { hit.extra?.let { menu(it, false) }; true }
                    WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                        val message = android.os.Handler(android.os.Looper.getMainLooper()) { m ->
                            m.data.getString("url")?.let { menu(it, false) }
                            true
                        }.obtainMessage()
                        tab.requestFocusNodeHref(message)
                        true
                    }
                    WebView.HitTestResult.EDIT_TEXT_TYPE -> false
                    else -> {
                        val js = "(function(){var e=document.elementsFromPoint($fx*innerWidth,$fy*innerHeight)" +
                            ".find(function(x){return x.tagName=='VIDEO'});return e?e.currentSrc:''})()"
                        tab.evaluateJavascript(js) { result ->
                            val src = org.json.JSONTokener(result).nextValue() as? String ?: ""
                            if (src.startsWith("https://")) menu(src, true)
                            else if (src.isNotEmpty()) toast("This video has no address that can be copied")
                        }
                        false
                    }
                }
            }
            tab.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (!isBlocked(request.url.host)) {
                    if (isMediaUrl(request.url.toString()))
                        seen.getOrPut(view) { java.util.Collections.synchronizedSet(LinkedHashSet()) }
                            .add(request.url.toString())
                    return null
                }
                val page = if (request.isForMainFrame) "<h2>Blocked: this site is on the ad/malware list.</h2>" else ""
                return WebResourceResponse("text/html", "utf-8", page.byteInputStream())
            }
            override fun onPageFinished(view: WebView, url: String) {
                    CookieManager.getInstance().flush()
                }
                override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { if (view == web) progress.visibility = View.VISIBLE; seen.remove(view) }
            // Ignore links that try to open other apps
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                when (request.url.scheme) {
                    "https" -> false
                    "http" -> { view.loadUrl(request.url.buildUpon().scheme("https").build().toString()); true }
                    else -> true
                }
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (view == web && !address.hasFocus()) address.setText(url)
                    saveSession()
            }
        }
        tab.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, value: Int) {
                if (view != web) return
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

            tabs.add(tab)
            holder.addView(tab)
            if (saved == null) {
                show(tab)
                tab.loadUrl("https://duckduckgo.com")
                saveSession()
            } else {
                tab.tag = saved
                tab.visibility = View.GONE
            }
            applyTheme()
        }
        fun closeTab(old: WebView) {
            val current = web
            val i = tabs.indexOf(old)
            tabs.remove(old)
            holder.removeView(old)
            seen.remove(old)
            started.remove(old)
            old.destroy()
            if (tabs.isEmpty()) newTab() else if (old == current) show(tabs[maxOf(0, i - 1)])
            else show(current)
            saveSession()
        }
        fun showTabs() {
            sheet("Tabs") { dialog, panel ->
                tabs.forEach { tab ->
                    val name = tab.title?.takeIf { it.isNotEmpty() }
                        ?: (tab.tag as? String)?.let { Uri.parse(it).host } ?: "New tab"
                    val row = LinearLayout(this).apply {
                        gravity = Gravity.CENTER_VERTICAL
                        background = rounded(cardColor()).apply { if (tab == web) setStroke(dp(2), ACCENT) }
                        setOnClickListener { show(tab); saveSession(); dialog.dismiss() }
                    }
                    row.addView(label(name).apply {
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(dp(16), dp(16), dp(8), dp(16))
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(label("✕", 18f, faded()).apply {
                        setPadding(dp(16), dp(14), dp(16), dp(14))
                        setOnClickListener { closeTab(tab); dialog.dismiss(); showTabs() }
                    })
                    panel.add(row)
                }
                panel.add(action("+  New tab", true) { newTab(); dialog.dismiss() }, 16)
            }
        }
        tabButton = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13f
            paint.isFakeBoldText = true
            contentDescription = "Tabs"
        }
        topBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(4), dp(8))
            addView(address, LinearLayout.LayoutParams(0, dp(44), 1f))
            addView(icon(R.drawable.ic_reload, "Reload") { web.reload() }, LinearLayout.LayoutParams(dp(48), dp(44)))
        }
        bottomBar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            fun slot(v: View) = addView(FrameLayout(context).apply {
                addView(v, FrameLayout.LayoutParams(if (v == tabButton) dp(24) else -1,
                    if (v == tabButton) dp(24) else -1, Gravity.CENTER))
                if (v == tabButton) setOnClickListener { showTabs() }
            }, LinearLayout.LayoutParams(0, dp(54), 1f))
            slot(icon(R.drawable.ic_back, "Back") { if (web.canGoBack()) web.goBack() })
            slot(icon(R.drawable.ic_forward, "Forward") { if (web.canGoForward()) web.goForward() })
            slot(icon(R.drawable.ic_download, "Download") { findVideos() })
            slot(tabButton)
            slot(icon(R.drawable.ic_settings, "Settings") { showSettings() })
        }
        tabButton.setOnClickListener { showTabs() }
        progress.progressTintList = android.content.res.ColorStateList.valueOf(ACCENT)
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar)
            addView(progress, LayoutParams.MATCH_PARENT, dp(3))
            addView(holder, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bottomBar)
        }
        window.statusBarColor = blue
        window.navigationBarColor = Color.BLACK
        val urls = org.json.JSONArray(prefs.getString("tabs", "[]"))
        val last = prefs.getInt("current", 0)
        if (urls.length() == 0) newTab() else {
            restoring = true
            for (i in 0 until urls.length()) newTab(urls.getString(i))
            show(tabs[last.coerceIn(0, tabs.size - 1)])
            restoring = false
        }
        root = FrameLayout(this).apply { addView(column) }
        setContentView(root)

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
        idleHandler.removeCallbacks(idleCheck)
        PlayService.toggle = null
        stopService(Intent(this, PlayService::class.java))
        tabs.forEach { it.destroy() }
        super.onDestroy()
    }
}
