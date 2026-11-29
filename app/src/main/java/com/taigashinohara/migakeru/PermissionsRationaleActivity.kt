package com.taigashinohara.migakeru

import android.app.Activity
import android.os.Bundle
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

class PermissionsRationaleActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val margin = (24 * resources.displayMetrics.density).toInt()
        val policy = TextView(this).apply {
            text = assets.open("privacy_ja.txt").bufferedReader().use { it.readText() }
            textSize = 16f
            setPadding(margin, margin, margin, margin)
        }
        val scroll = ScrollView(this).apply { addView(policy) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
    }
}
