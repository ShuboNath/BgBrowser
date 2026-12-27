package com.example.bgbrowser

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

val ACCENT = Color.parseColor("#2563EB")

fun Activity.dark() = getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("dark", true)
fun Activity.dp(v: Int) = (v * resources.displayMetrics.density).toInt()
fun Activity.surface() = Color.parseColor(if (dark()) "#0E1424" else "#FFFFFF")
fun Activity.cardColor() = Color.parseColor(if (dark()) "#1A2338" else "#EEF2FA")
fun Activity.ink() = Color.parseColor(if (dark()) "#F3F6FF" else "#0B1F4D")
fun Activity.faded() = Color.parseColor(if (dark()) "#97A3C0" else "#5B6785")

fun Activity.rounded(color: Int, radius: Int = 16) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
}

fun Activity.label(value: CharSequence, size: Float = 15f, color: Int = ink()) = TextView(this).apply {
    text = value
    textSize = size
    setTextColor(color)
}

fun Activity.action(value: String, primary: Boolean = false, onTap: () -> Unit) =
    label(value, 15f, if (primary) Color.WHITE else ink()).apply {
        gravity = Gravity.CENTER
        background = rounded(if (primary) ACCENT else cardColor(), 24)
        setPadding(dp(16), dp(13), dp(16), dp(13))
        setOnClickListener { onTap() }
    }

fun LinearLayout.add(view: View, top: Int = 10) {
    val p = LinearLayout.LayoutParams(-1, -2)
    p.topMargin = (top * resources.displayMetrics.density).toInt()
    addView(view, p)
}

// A rounded panel that slides up from the bottom
fun Activity.sheet(title: String, build: (Dialog, LinearLayout) -> Unit): Dialog {
    val style = if (dark()) android.R.style.Theme_DeviceDefault_Dialog
        else android.R.style.Theme_DeviceDefault_Light_Dialog
    val dialog = Dialog(this, style)
    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val panel = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(20))
    }
    panel.add(label(title, 20f).apply { paint.isFakeBoldText = true }, 0)
    build(dialog, panel)
    dialog.setContentView(ScrollView(this).apply {
        background = rounded(surface(), 24)
        addView(panel)
    })
    dialog.show()
    dialog.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(-1, -2)
        setGravity(Gravity.BOTTOM)
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    return dialog
}
