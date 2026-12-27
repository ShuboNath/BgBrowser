package com.example.bgbrowser

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.text.format.DateFormat
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.content.res.ColorStateList
import android.widget.Toast
import com.arthenica.ffmpegkit.FFmpegKit
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

// Records of stream downloads (normal files are tracked by Android's DownloadManager)
object Jobs {
    val running = ConcurrentHashMap<String, Long>()   // file name -> FFmpeg session
    val duration = ConcurrentHashMap<String, Long>()  // file name -> length in ms

    private fun store(c: Context) = c.getSharedPreferences("jobs", Context.MODE_PRIVATE)

    @Synchronized
    fun update(c: Context, name: String, status: String? = null, detail: String? = null, uri: String? = null) {
        val job = JSONObject(store(c).getString(name, null)
            ?: JSONObject().put("time", System.currentTimeMillis()).toString())
        status?.let { job.put("status", it) }
        detail?.let { job.put("detail", it) }
        uri?.let { job.put("uri", it) }
        store(c).edit().putString(name, job.toString()).apply()
    }

    fun readDuration(name: String, line: String) {
        val m = Regex("Duration: (\\d+):(\\d\\d):(\\d\\d)").find(line) ?: return
        val (h, min, s) = m.destructured
        duration[name] = (h.toLong() * 3600 + min.toLong() * 60 + s.toLong()) * 1000
    }

    fun progress(c: Context, name: String, doneMs: Double, bytes: Long) {
        val total = duration[name] ?: 0L
        val amount = if (total > 0) "${(doneMs * 100 / total).toInt().coerceIn(0, 100)}%"
            else "${(doneMs / 60000).toInt()} min of video"
        update(c, name, detail = "$amount · ${bytes / 1048576} MB")
    }

    fun all(c: Context): List<Pair<String, JSONObject>> =
        store(c).all.map { it.key to JSONObject(it.value as String) }

    fun remove(c: Context, name: String) = store(c).edit().remove(name).apply()
}

private class Row(val time: Long, val name: String, val status: String, val tap: () -> Unit)

private fun Activity.open(uri: Uri) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(this, "No video player found", Toast.LENGTH_LONG).show()
    }
}

private fun Activity.confirm(question: String, action: () -> Unit) {
    AlertDialog.Builder(this).setMessage(question)
        .setPositiveButton("Yes") { _, _ -> action() }
        .setNegativeButton("No", null).show()
}

private fun Activity.rows(): List<Row> {
    val manager = getSystemService(DownloadManager::class.java)
    val rows = mutableListOf<Row>()

    manager.query(DownloadManager.Query()).use { c ->
        fun long(col: String) = c.getLong(c.getColumnIndexOrThrow(col))
        while (c.moveToNext()) {
            val id = long(DownloadManager.COLUMN_ID)
            val name = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TITLE))
            val done = long(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
            val total = long(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
            val time = long(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP)
            val state = long(DownloadManager.COLUMN_STATUS).toInt()
            val amount = if (total > 0) "${done * 100 / total}% of ${total / 1048576} MB" else "${done / 1048576} MB"
            val status = when (state) {
                DownloadManager.STATUS_SUCCESSFUL -> "Completed · ${done / 1048576} MB"
                DownloadManager.STATUS_RUNNING -> "Downloading · $amount"
                DownloadManager.STATUS_PAUSED -> "Paused, waiting for network · $amount"
                DownloadManager.STATUS_PENDING -> "Waiting to start"
                else -> "Failed"
            }
            rows.add(Row(time, name, status) {
                when (state) {
                    DownloadManager.STATUS_SUCCESSFUL -> manager.getUriForDownloadedFile(id)?.let { open(it) }
                    DownloadManager.STATUS_FAILED -> confirm("Remove from list?") { manager.remove(id) }
                    else -> confirm("Cancel this download?") { manager.remove(id) }
                }
            })
        }
    }

    Jobs.all(this).forEach { (name, job) ->
        val time = job.optLong("time")
        var state = job.optString("status")
        if (state == "Downloading" && !Jobs.running.containsKey(name)) state = "Stopped before finishing"
        val detail = job.optString("detail")
        val status = if (detail.isEmpty()) state else "$state · $detail"
        rows.add(Row(time, name, status) {
            val uri = job.optString("uri")
            val session = Jobs.running[name]
            when {
                uri.isNotEmpty() -> open(Uri.parse(uri))
                session != null -> confirm("Cancel this download?") { FFmpegKit.cancel(session) }
                else -> confirm("Remove from list?") { Jobs.remove(this, name) }
            }
        })
    }

    // Streams saved by the previous version
    getSharedPreferences("ui", Context.MODE_PRIVATE).getStringSet("streams", emptySet())!!.forEach {
        val name = it.substringAfter('|')
        if (!getSharedPreferences("jobs", Context.MODE_PRIVATE).contains(name)) {
            val time = name.substringAfterLast('-').substringBefore('.').toLongOrNull() ?: 0L
            rows.add(Row(time, name, "Completed") { open(Uri.parse(it.substringBefore('|'))) })
        }
    }
    return rows.sortedByDescending { it.time }
}

fun Activity.showDownloadList() {
    sheet("Downloads") { dialog, panel ->
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.add(list, 4)
        panel.add(action("Close") { dialog.dismiss() }, 14)
        val handler = Handler(Looper.getMainLooper())
        val refresh = object : Runnable {
            override fun run() {
                list.removeAllViews()
                val all = rows()
                if (all.isEmpty()) list.add(label("No downloads yet", 14f, faded()), 12)
                all.forEach { row ->
                    val card = LinearLayout(this@showDownloadList).apply {
                        orientation = LinearLayout.VERTICAL
                        background = rounded(cardColor())
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        setOnClickListener { row.tap() }
                    }
                    card.add(label(row.name).apply { maxLines = 2 }, 0)
                    card.add(label(row.status, 13f, ACCENT), 4)
                    val percent = Regex("(\\d+)%").find(row.status)?.groupValues?.get(1)?.toInt()
                    if (percent != null && !row.status.startsWith("Completed")) {
                        val bar = ProgressBar(this@showDownloadList, null, android.R.attr.progressBarStyleHorizontal)
                        bar.progress = percent
                        bar.progressTintList = ColorStateList.valueOf(ACCENT)
                        card.add(bar, 6)
                    }
                    card.add(label(DateFormat.format("MMM d, yyyy  h:mm a", row.time), 12f, faded()), 4)
                    list.add(card, 10)
                }
                handler.postDelayed(this, 1000)
            }
        }
        dialog.setOnDismissListener { handler.removeCallbacks(refresh) }
        refresh.run()
    }
}
