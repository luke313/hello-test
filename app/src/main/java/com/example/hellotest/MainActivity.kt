package com.example.hellotest

import android.app.Activity
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/**
 * اپ تستی حداقلی: فقط برای اطمینان از اینکه ساخت ابری APK و نصب روی گوشی کار می‌کند.
 * هیچ کتابخانه اضافه‌ای ندارد.
 */
class MainActivity : Activity() {

    private var taps = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val title = TextView(this).apply {
            text = "سلام! ساخت ابری کار می‌کند ✅"
            textSize = 24f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor("#1B1B1F"))
        }

        val info = TextView(this).apply {
            text = "Android ${Build.VERSION.RELEASE} • ${Build.MANUFACTURER} ${Build.MODEL}"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.GRAY)
            setPadding(0, 24, 0, 48)
        }

        val counter = TextView(this).apply {
            text = "تعداد لمس: 0"
            textSize = 20f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }

        val button = Button(this).apply {
            text = "بزن!"
            setOnClickListener {
                taps++
                counter.text = "تعداد لمس: $taps"
            }
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
            setBackgroundColor(Color.WHITE)
            fitsSystemWindows = true
            addView(title)
            addView(info)
            addView(counter)
            addView(button)
        }

        setContentView(root)
    }
}
