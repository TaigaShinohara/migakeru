package com.taigashinohara.migakeru

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.core.graphics.withRotation
import androidx.core.graphics.withSave
import kotlin.math.max

/**
 * 操作と情報のための線アイコン。24×24の座標に同じ太さの線で描く。
 * 色のついた丸（ChallengeIconView）は習慣だけのもので、ここは無彩色で使う。
 */
internal class UiIcon(private val kind: Kind, color: Int, private val sizePx: Int) : Drawable() {
    enum class Kind {
        PLUS, MINUS, SWAP, CLOSE, PREV, NEXT, DOWN, UP, CHECK, PERSON, INFO, TUNE, BOOK, PENCIL, BELL, HEART,
        CLOUD, SUN, RAIN, WIND, HOT, COLD, SHIELD, TRASH, CHAT, SHIRT, WASHER, TARGET, COIN, STREAK, SLOTS,
        CHART, WATCH, MIRROR, CLOCK, BULB,
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        strokeWidth = 2f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    override fun getIntrinsicWidth() = sizePx
    override fun getIntrinsicHeight() = sizePx
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(filter: ColorFilter?) { paint.colorFilter = filter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    override fun draw(canvas: Canvas) = canvas.withSave {
        translate(bounds.left.toFloat(), bounds.top.toFloat())
        scale(bounds.width() / 24f, bounds.height() / 24f)
        stroke()
        glyph()
    }

    private fun stroke() { paint.style = Paint.Style.STROKE }
    private fun fill() { paint.style = Paint.Style.FILL }

    /** x, y を並べた点を順につなぐ。 */
    private fun Canvas.poly(vararg p: Float) {
        val path = android.graphics.Path().apply {
            moveTo(p[0], p[1])
            for (i in 2 until p.size step 2) lineTo(p[i], p[i + 1])
        }
        drawPath(path, paint)
    }

    private fun Canvas.box(l: Float, t: Float, r: Float, b: Float, radius: Float) =
        drawRoundRect(l, t, r, b, radius, radius, paint)

    private fun Canvas.dot(x: Float, y: Float, r: Float) {
        fill()
        drawCircle(x, y, r, paint)
        stroke()
    }

    private fun Canvas.sun(x: Float, y: Float, r: Float) {
        drawCircle(x, y, r, paint)
        repeat(8) { i -> withRotation(i * 45f, x, y) { drawLine(x, y - r - 2.5f, x, y - r - 4f, paint) } }
    }

    private fun Canvas.cloud(dy: Float = 0f) {
        val path = android.graphics.Path().apply {
            moveTo(7f, 18f + dy)
            cubicTo(1.5f, 18f + dy, 1.5f, 11f + dy, 7f, 11f + dy)
            cubicTo(8f, 4.5f + dy, 16.5f, 4.5f + dy, 17.5f, 11f + dy)
            cubicTo(22.5f, 11f + dy, 22.5f, 18f + dy, 17.5f, 18f + dy)
            close()
        }
        drawPath(path, paint)
    }

    private fun Canvas.glyph() {
        when (kind) {
            Kind.PLUS -> { drawLine(12f, 5f, 12f, 19f, paint); drawLine(5f, 12f, 19f, 12f, paint) }
            Kind.MINUS -> drawLine(5f, 12f, 19f, 12f, paint)
            Kind.SWAP -> {
                poly(4f, 8f, 20f, 8f, 16f, 4f)
                poly(20f, 16f, 4f, 16f, 8f, 20f)
            }
            Kind.CLOSE -> { drawLine(6f, 6f, 18f, 18f, paint); drawLine(18f, 6f, 6f, 18f, paint) }
            Kind.PREV -> poly(15f, 5f, 8f, 12f, 15f, 19f)
            Kind.NEXT -> poly(9f, 5f, 16f, 12f, 9f, 19f)
            Kind.DOWN -> poly(5f, 9f, 12f, 16f, 19f, 9f)
            Kind.UP -> poly(5f, 15f, 12f, 8f, 19f, 15f)
            Kind.CHECK -> { drawCircle(12f, 12f, 9f, paint); poly(8f, 12.5f, 11f, 15.5f, 16f, 9f) }
            Kind.PERSON -> {
                drawCircle(12f, 8f, 4f, paint)
                drawArc(4f, 14f, 20f, 28f, 180f, 180f, false, paint)
            }
            Kind.INFO -> {
                drawCircle(12f, 12f, 9f, paint)
                drawLine(12f, 11f, 12f, 16.5f, paint)
                dot(12f, 7.7f, 1.2f)
            }
            Kind.TUNE -> {
                drawLine(4f, 8f, 20f, 8f, paint)
                drawLine(4f, 16f, 20f, 16f, paint)
                dot(9f, 8f, 3f)
                dot(15f, 16f, 3f)
            }
            Kind.BOOK -> {
                poly(12f, 7f, 9f, 5f, 3f, 5f, 3f, 18f, 9f, 18f, 12f, 20f, 15f, 18f, 21f, 18f, 21f, 5f, 15f, 5f, 12f, 7f, 12f, 20f)
            }
            Kind.PENCIL -> {
                poly(4f, 20f, 5f, 15.5f, 16f, 4.5f, 19.5f, 8f, 8.5f, 19f, 4f, 20f)
                drawLine(13.5f, 7f, 17f, 10.5f, paint)
            }
            Kind.BELL -> {
                drawArc(6f, 4f, 18f, 16f, 180f, 180f, false, paint)
                poly(6f, 10f, 6f, 14f, 4f, 17f, 20f, 17f, 18f, 14f, 18f, 10f)
                drawArc(9.5f, 17f, 14.5f, 21.5f, 20f, 140f, false, paint)
            }
            Kind.HEART -> {
                val path = android.graphics.Path().apply {
                    moveTo(12f, 20f)
                    cubicTo(-2f, 11f, 6f, 0f, 12f, 7.5f)
                    cubicTo(18f, 0f, 26f, 11f, 12f, 20f)
                    close()
                }
                drawPath(path, paint)
            }
            Kind.CLOUD -> cloud()
            Kind.SUN -> sun(12f, 12f, 4.5f)
            Kind.RAIN -> {
                cloud(-3f)
                for (x in listOf(8f, 12f, 16f)) drawLine(x, 18.5f, x - 1f, 21.5f, paint)
            }
            Kind.WIND -> {
                drawLine(3f, 9f, 14f, 9f, paint)
                drawArc(11f, 3f, 17f, 9f, 180f, 270f, false, paint)
                drawLine(3f, 14f, 18f, 14f, paint)
                drawArc(15f, 14f, 21f, 20f, 270f, 230f, false, paint)
            }
            Kind.HOT, Kind.COLD -> { // 温度計。目盛りの高さで暑い・寒いを示す
                poly(9f, 14f, 9f, 5f)
                poly(15f, 14f, 15f, 5f)
                drawArc(9f, 2f, 15f, 8f, 180f, 180f, false, paint)
                drawArc(7f, 12.5f, 17f, 22.5f, -53f, 286f, false, paint)
                dot(12f, 17.5f, 2f)
                drawLine(12f, 17f, 12f, if (kind == Kind.HOT) 7f else 14f, paint)
            }
            Kind.SHIELD -> poly(12f, 3f, 20f, 6f, 19f, 14f, 12f, 21f, 5f, 14f, 4f, 6f, 12f, 3f)
            Kind.TRASH -> {
                drawLine(4f, 7f, 20f, 7f, paint)
                poly(9f, 7f, 9f, 4f, 15f, 4f, 15f, 7f)
                poly(6f, 7f, 7f, 20f, 17f, 20f, 18f, 7f)
            }
            Kind.CHAT -> {
                poly(8f, 17f, 7f, 21f, 12f, 17f)
                box(3f, 4f, 21f, 17f, 4f)
            }
            Kind.SHIRT -> poly(
                8f, 4f, 3f, 7f, 5f, 12f, 7f, 11f, 7f, 20f, 17f, 20f, 17f, 11f, 19f, 12f, 21f, 7f, 16f, 4f,
                14f, 6.5f, 10f, 6.5f, 8f, 4f,
            )
            Kind.WASHER -> {
                box(4f, 3f, 20f, 21f, 3f)
                drawCircle(12f, 13.5f, 4.5f, paint)
                dot(8f, 6.5f, 1f)
            }
            Kind.TARGET -> { drawCircle(12f, 12f, 9f, paint); drawCircle(12f, 12f, 4.5f, paint); dot(12f, 12f, 1.3f) }
            Kind.COIN -> { // Ⓟ。縦線だけだと、小さいときに ⓘ と見分けにくい。
                drawCircle(12f, 12f, 10f, paint)
                drawLine(9.8f, 7.5f, 9.8f, 17f, paint)
                drawLine(9.8f, 7.5f, 12.2f, 7.5f, paint)
                drawArc(9.7f, 7.5f, 14.9f, 12.7f, -90f, 180f, false, paint)
                drawLine(12.2f, 12.7f, 9.8f, 12.7f, paint)
            }
            Kind.STREAK -> { // 炎
                val path = android.graphics.Path().apply {
                    moveTo(12f, 3f)
                    cubicTo(13f, 8f, 19f, 9f, 19f, 15f)
                    cubicTo(19f, 23f, 5f, 23f, 5f, 15f)
                    cubicTo(5f, 12f, 7f, 11f, 8f, 8f)
                    cubicTo(9f, 10f, 10f, 10f, 10.5f, 10f)
                    cubicTo(10f, 7f, 11f, 5f, 12f, 3f)
                    close()
                }
                drawPath(path, paint)
            }
            Kind.SLOTS -> {
                box(4f, 4f, 10.5f, 10.5f, 1.5f)
                box(13.5f, 4f, 20f, 10.5f, 1.5f)
                box(4f, 13.5f, 10.5f, 20f, 1.5f)
                drawLine(16.75f, 14f, 16.75f, 19.5f, paint)
                drawLine(14f, 16.75f, 19.5f, 16.75f, paint)
            }
            Kind.CHART -> {
                drawLine(5f, 20f, 5f, 14f, paint)
                drawLine(12f, 20f, 12f, 9f, paint)
                drawLine(19f, 20f, 19f, 4f, paint)
            }
            Kind.WATCH -> {
                drawCircle(12f, 12f, 6f, paint)
                poly(9f, 6.5f, 9.5f, 2.5f, 14.5f, 2.5f, 15f, 6.5f)
                poly(9f, 17.5f, 9.5f, 21.5f, 14.5f, 21.5f, 15f, 17.5f)
                poly(12f, 9.5f, 12f, 12f, 14f, 13f)
            }
            Kind.MIRROR -> {
                drawOval(RectF(6.5f, 2.5f, 17.5f, 16f), paint)
                drawLine(12f, 16f, 12f, 21f, paint)
                drawLine(8f, 21f, 16f, 21f, paint)
            }
            Kind.CLOCK -> { drawCircle(12f, 12f, 9f, paint); poly(12f, 7f, 12f, 12f, 15.5f, 14f) }
            Kind.BULB -> {
                drawArc(6f, 3f, 18f, 15f, 125f, 290f, false, paint)
                poly(8.6f, 14f, 9.5f, 17.5f, 14.5f, 17.5f, 15.4f, 14f)
                drawLine(10f, 21f, 14f, 21f, paint)
            }
        }
    }
}

/** 先頭アイコンと文字をひとまとまりで中央に置くボタン。 */
@SuppressLint("AppCompatCustomView")
internal class IconTextButton(context: Context) : Button(context) {
    override fun onDraw(canvas: Canvas) {
        val icon = compoundDrawablesRelative[0]
        val lines = layout
        if (icon == null || lines == null) return super.onDraw(canvas)
        val textWidth = (0 until lines.lineCount).maxOfOrNull { lines.getLineWidth(it) } ?: 0f
        val free = width - compoundPaddingLeft - compoundPaddingRight - textWidth
        canvas.withSave {
            translate(max(0f, free / 2), 0f)
            super.onDraw(this)
        }
    }
}

/** n個中いくつ、を示す短い帯。null はまだ埋まっていない区切り。 */
internal class SegmentView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var colors: List<Int?> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        if (colors.isEmpty()) return
        val gap = 3 * resources.displayMetrics.density
        val w = (width - gap * (colors.size - 1)) / colors.size
        colors.forEachIndexed { i, color ->
            paint.color = color ?: EMPTY
            val x = i * (w + gap)
            canvas.drawRoundRect(x, 0f, x + w, height.toFloat(), height / 2f, height / 2f, paint)
        }
    }

    companion object {
        const val EMPTY = 0x40DADDF8
    }
}

/** 今日の予定を1件1区切りで示す輪。できた分だけ習慣の色がつき、中央に件数を書く。 */
@SuppressLint("AppCompatCustomView")
internal class ProgressRing(context: Context) : TextView(context) {
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    var segments: List<Int?> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    override fun onDraw(canvas: Canvas) {
        val stroke = 5 * resources.displayMetrics.density
        ring.strokeWidth = stroke
        val inset = stroke / 2
        val parts = segments.ifEmpty { listOf(null) }
        val sweep = 360f / parts.size
        val gap = if (parts.size > 1) 10f else 0f
        parts.forEachIndexed { i, color ->
            ring.color = color ?: SegmentView.EMPTY
            canvas.drawArc(
                inset, inset, width - inset, height - inset,
                -90f + i * sweep + gap / 2, sweep - gap, false, ring,
            )
        }
        super.onDraw(canvas)
    }
}
