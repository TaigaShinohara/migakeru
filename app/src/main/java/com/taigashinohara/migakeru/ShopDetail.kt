package com.taigashinohara.migakeru

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.graphics.withSave

/** 見出しに添える店の小物。3色はカテゴリの意味を持つので、ここでは淡い青の濃淡だけを使う。 */
internal class ShopDetail(context: Context, private val kind: Kind, val active: Boolean = false) : View(context) {
    constructor(context: Context) : this(context, Kind.SWITCH)
    enum class Kind { VENDING, MAGAZINES, LOCKERS, FOLDED, SWITCH, PERFORATION }

    private val tones = listOf(0xDADDF8, 0xA9AEDB, 0x8086BD)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun Canvas.tile(x: Int, y: Int, w: Int, h: Int, rgb: Int, radius: Float = 1f) {
        paint.color = rgb or 0xff000000.toInt()
        drawRoundRect(x.toFloat(), y.toFloat(), x + w.toFloat(), y + h.toFloat(), radius, radius, paint)
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        val navy = 0x171C41
        if (kind == Kind.PERFORATION) {
            val unit = resources.displayMetrics.density
            paint.color = 0xff6d74ab.toInt()
            repeat((width / (unit * 8)).toInt()) {
                drawRect(it * unit * 8, height / 2f, (it * 8 + 4) * unit, height / 2f + unit, paint)
            }
            return@with
        }
        save()
        scale(width / 48f, height / 40f)
        when (kind) {
            Kind.VENDING -> {
                tile(2, 1, 44, 38, 0xA9AEDB, 4f)
                tile(5, 4, 38, 19, navy)
                repeat(5) {
                    tile(8 + it * 7, 8, 5, 10, tones[it % 3])
                    tile(9 + it * 7, 6, 3, 2, 0xFFF4E4)
                    tile(9 + it * 7, 19, 3, 2, 0xFFF4E4)
                }
                tile(7, 28, 22, 7, navy)
                tile(33, 26, 9, 9, 0xFFF4E4, 5f)
                tile(37, 28, 1, 5, navy)
            }
            Kind.MAGAZINES -> {
                repeat(3) { i ->
                    withSave {
                        rotate((i - 1) * 15f, 24f, 36f)
                        tile(10 + i * 4, 5, 24, 32, tones[i])
                        tile(13 + i * 4, 8, 18, 4, navy)
                        tile(13 + i * 4, 15, 12, 2, navy)
                        tile(13 + i * 4, 21, 14, 12, 0x5A609A, 8f)
                    }
                }
                tile(2, 34, 44, 5, 0xC4C8E9)
            }
            Kind.LOCKERS -> repeat(3) {
                val x = 2 + it * 15
                tile(x, 2, 14, 36, tones[it])
                repeat(3) { j -> tile(x + 3, 6 + j * 3, 8, 1, navy) }
                tile(x + 3, 21, 2, 6, navy)
                tile(x + 6, 31, 5, 3, 0xFFF4E4)
            }
            Kind.FOLDED -> repeat(3) {
                val x = 4 + it * 2
                tile(x, 26 - it * 10, 38 - it * 2, 9, tones[it], 4f)
                tile(x + 5, 30 - it * 10, 17, 1, navy)
                tile(x + 22, 28 - it * 10, 5, 5, 0xFFF4E4)
            }
            Kind.SWITCH -> {
                tile(1, 7, 46, 26, if (active) 0xFFF4E4 else 0x8688AF, 13f)
                tile(if (active) 24 else 4, 10, 20, 20, navy, 10f)
            }
            Kind.PERFORATION -> Unit
        }
        restore()
    }
}
