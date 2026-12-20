package com.taigashinohara.migakeru

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.graphics.withSave

/** Small fittings in the same enamel palette as the three drums. */
internal class ShopDetail(context: Context, private val kind: Kind, private val active: Boolean = false) : View(context) {
    constructor(context: Context) : this(context, Kind.WINDOW)
    enum class Kind { VENDING, MAGAZINES, LOCKERS, FOLDED, WINDOW, SWITCH, PERFORATION }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun Canvas.tile(x: Int, y: Int, w: Int, h: Int, rgb: Int, radius: Float = 1f) {
        paint.color = rgb or 0xff000000.toInt()
        drawRoundRect(x.toFloat(), y.toFloat(), x + w.toFloat(), y + h.toFloat(), radius, radius, paint)
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        val navy = 0x171C41
        if (kind == Kind.PERFORATION) {
            val unit = resources.displayMetrics.density
            paint.color = 0xff958bb1.toInt()
            repeat((width / (unit * 8)).toInt()) {
                drawRect(it * unit * 8, height / 2f, (it * 8 + 4) * unit, height / 2f + unit, paint)
            }
            return@with
        }
        save()
        scale(width / 48f, height / 40f)
        when (kind) {
            Kind.VENDING -> {
                tile(2, 1, 44, 38, 0xFF9679, 4f)
                tile(5, 4, 38, 19, navy)
                repeat(5) {
                    tile(8 + it * 7, 8, 5, 10, Drum.entries[it % 3].tint)
                    tile(9 + it * 7, 6, 3, 2, 0xFFF1CB)
                    tile(9 + it * 7, 19, 3, 2, 0xB1FCEF)
                }
                tile(7, 28, 22, 7, navy)
                tile(33, 26, 9, 9, 0xFFDE86, 5f)
                tile(37, 28, 1, 5, navy)
            }
            Kind.MAGAZINES -> {
                repeat(3) { i ->
                    withSave {
                        rotate((i - 1) * 15f, 24f, 36f)
                        tile(10 + i * 4, 5, 24, 32, Drum.entries[i].tint)
                        tile(13 + i * 4, 8, 18, 4, navy)
                        tile(13 + i * 4, 15, 12, 2, navy)
                        tile(13 + i * 4, 21, 14, 12, 0xB35A79, 8f)
                    }
                }
                tile(2, 34, 44, 5, 0x9CA7EE)
            }
            Kind.LOCKERS -> repeat(3) {
                val x = 2 + it * 15
                tile(x, 2, 14, 36, Drum.entries[it].tint)
                repeat(3) { j -> tile(x + 3, 6 + j * 3, 8, 1, navy) }
                tile(x + 3, 21, 2, 6, navy)
                tile(x + 6, 31, 5, 3, 0xFFF7D1)
            }
            Kind.FOLDED -> repeat(3) {
                val x = 4 + it * 2
                tile(x, 26 - it * 10, 38 - it * 2, 9, Drum.entries[it].tint, 4f)
                tile(x + 5, 30 - it * 10, 17, 1, navy)
                tile(x + 22, 28 - it * 10, 5, 5, 0xFFF1D3)
            }
            Kind.WINDOW -> {
                tile(4, 1, 40, 38, 0x96EFE3, 5f)
                tile(7, 4, 34, 32, 0x35629A)
                tile(27, 7, 10, 10, 0xFFDB85, 5f)
                tile(10, 23, 19, 6, 0xFFEAD6, 3f)
                tile(15, 18, 9, 9, 0xFFEAD6, 5f)
                tile(22, 4, 3, 32, 0x96EFE3)
            }
            Kind.SWITCH -> {
                tile(1, 7, 46, 26, if (active) 0x76EFDE else 0x8688AF, 13f)
                tile(if (active) 24 else 4, 10, 20, 20, navy, 10f)
            }
            Kind.PERFORATION -> Unit
        }
        restore()
    }
}
