package com.taigashinohara.migakeru

import android.app.Activity
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/** プライバシーポリシー。Health Connect からも直接開かれるので、この画面だけで完結させる。 */
class PermissionsRationaleActivity : Activity() {
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
        }
        page.addView(Button(this).apply {
            text = "‹ もどる"
            textSize = 15f
            setTextColor(getColor(R.color.pale_blue))
            background = null
            minimumHeight = dp(48)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), dp(12), dp(8))
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(-2, -2))

        fun add(text: String, size: Float, color: Int, top: Int, heading: Boolean = false) = page.addView(
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(getColor(color))
                setLineSpacing(dp(3).toFloat(), 1f)
                if (heading) {
                    typeface = Typeface.DEFAULT_BOLD
                    ViewCompat.setAccessibilityHeading(this, true)
                }
            },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) },
        )
        // 1段落目が題名。2行以上の段落で、句点のない1行目は節の見出し。
        val paragraphs = assets.open("privacy_ja.txt").bufferedReader().use { it.readText() }.trim().split(Regex("\n\\s*\n"))
        add(getString(R.string.privacy_policy), 24f, R.color.ink, 8, heading = true)
        for (paragraph in paragraphs.drop(1)) {
            val first = paragraph.substringBefore('\n')
            val section = '\n' in paragraph && '。' !in first
            if (section) add(first, 17f, R.color.ink, 24, heading = true)
            add(if (section) paragraph.substringAfter('\n') else paragraph, 15f, R.color.sub_on_glass, if (section) 6 else 16)
        }

        val scroll = ScrollView(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(getColor(R.color.navy_light), getColor(R.color.navy)),
            )
            addView(page)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
    }
}
