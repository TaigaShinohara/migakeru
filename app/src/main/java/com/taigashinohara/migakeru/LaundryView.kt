package com.taigashinohara.migakeru

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.os.SystemClock
import android.widget.Button
import android.widget.FrameLayout
import androidx.core.graphics.withSave
import kotlin.math.sin
import com.taigashinohara.migakeru.FlameFaceView.Mood

internal enum class Drum(val pillar: String, val tint: Int, val sea: String, val sky: Int, val water: Int) {
    SUN(Item.KARADA, 0xFF9979, "夕焼けの海", 0x993956, 0xFC7651),
    STAR(Item.MITAME, 0x76EFDE, "ガラスの入り江", 0x0A505B, 0x39C8AE),
    MOON(Item.KOKORO, 0xFFD379, "月の海", 0x192254, 0x548FED);

    val symbol get() = when (this) {
        SUN -> "☀︎"
        STAR -> "✦"
        MOON -> "☾"
    }

    companion object {
        fun forPillar(pillar: String) = entries.first { it.pillar == pillar }

        fun counts(ids: Set<String>, customs: List<MigakeruLogic.CustomChallenge> = emptyList()): Map<Drum, Int> =
            ids.asSequence().filterNot { it == MigakeruLogic.OPEN_GOAL_ID }
                .mapNotNull { id -> MigakeruLogic.itemById(id, customs)?.let { forPillar(it.pillar) } }
                .groupingBy { it }.eachCount()
    }
}

internal data class LaundrySky(
    val hour: Int = 5,
    val minute: Int = 0,
    val forecast: MigakeruLogic.DaySky? = null,
) {
    val snow = forecast?.code in listOf(71, 73, 75, 77, 85, 86)
    val rain = !snow && forecast?.let { MigakeruLogic.skyKind(it) } == MigakeruLogic.SkyKind.RAIN
    val wind = (forecast?.windMaxKmh ?: 0.0) >= 36
    val colors = when {
        rain || snow -> 0x242849 to 0x7396B4
        hour in 5..8 -> 0x49397A to 0xFFB794
        hour in 9..15 -> 0x20548B to 0x8AE6E1
        hour in 16..18 -> 0x572C74 to 0xFF8567
        else -> 0x101337 to 0x494388
    }
}

/** Native buttons give each drum a keyboard and TalkBack target. */
internal class LaundryShop(
    context: Context,
    counts: Map<Drum, Int>,
    val sky: LaundrySky = LaundrySky(),
    open: (Drum) -> Unit,
) : FrameLayout(context) {
    constructor(context: Context) : this(context, emptyMap(), open = {})

    private val shop = LaundryView(context, LaundryView.Place.SHOP, counts, sky = sky)
    private val buttons = Drum.entries.map { kind ->
        Button(context).apply {
            contentDescription = "${kind.pillar}の窓、今日${counts.getOrDefault(kind, 0)}件。中を見る"
            setBackgroundResource(android.R.drawable.list_selector_background)
            setOnClickListener { open(kind) }
        }
    }

    fun update(counts: Map<Drum, Int>, mood: Mood) {
        shop.update(counts, mood)
        buttons.forEachIndexed { i, button ->
            val kind = Drum.entries[i]
            val description = "${kind.pillar}の窓、今日${counts.getOrDefault(kind, 0)}件。中を見る"
            if (button.contentDescription != description) button.contentDescription = description
        }
    }

    fun minute(value: Int) {
        shop.minute = value
        shop.invalidate()
    }

    private val targetBounds = Rect()

    fun sendLight(host: FrameLayout, drum: Drum, x: Int, y: Int) {
        val button = buttons[drum.ordinal]
        button.post {
            if (!button.isAttachedToWindow || !button.getLocalVisibleRect(targetBounds)) return@post
            val origin = IntArray(2)
            val end = IntArray(2)
            host.getLocationInWindow(origin)
            button.getLocationInWindow(end)
            val radius = (resources.displayMetrics.density * 7).toInt()
            val spark = View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(drum.tint or 0xff000000.toInt())
                }
                layout(0, 0, radius * 2, radius * 2)
                translationX = (x - origin[0] - radius).toFloat()
                translationY = (y - origin[1] - radius).toFloat()
            }
            host.overlay.add(spark)
            spark.animate().translationX(end[0] + button.width / 2f - origin[0] - radius)
                .translationY(end[1] + button.height / 2f - origin[1] - radius)
                .scaleX(.45f).scaleY(.45f).setDuration(850)
                .withEndAction { host.overlay.remove(spark) }.start()
        }
    }

    init {
        addView(shop, LayoutParams(-1, -2))
        buttons.forEach { addView(it, LayoutParams(0, 0)) }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val scale = shop.height / 150f
        val origin = (width - 360 * scale) / 2
        buttons.forEachIndexed { i, button ->
            val x = origin + (54 + i * 65) * scale
            button.layout(x.toInt(), (44 * scale).toInt(), (x + 65 * scale).toInt(), (121 * scale).toInt())
        }
    }
}

/** One landscape, repeated at three scales: window, voyage and printed shirt. */
internal class LaundryView(
    context: Context,
    private val place: Place,
    private var counts: Map<Drum, Int> = emptyMap(),
    private val drum: Drum = Drum.MOON,
    private val sky: LaundrySky = LaundrySky(),
) : View(context) {
    constructor(context: Context) : this(context, Place.SHOP)

    enum class Place(val units: Int) { SHOP(150), SEA(268), ROOF(156) }

    fun update(counts: Map<Drum, Int>, mood: Mood) {
        if (this.counts == counts && this.mood == mood) return
        this.counts = counts
        this.mood = mood
        invalidate()
    }

    private var mood = Mood.WAIT
    private val complete get() = mood == Mood.PROUD
    private val keeper = Tomoshi()
    var minute = sky.minute
    private var tide = 0f
    private var phase = 0f
    private var visible = false
    private val viewport = Rect()
    private val tick = object : Runnable {
        override fun run() {
            if (!visible || !ValueAnimator.areAnimatorsEnabled()) return
            // ScrollView retains its children when they leave the viewport.
            if (getLocalVisibleRect(viewport)) invalidate() else postDelayed(this, 400)
        }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        visible = isVisible
        removeCallbacks(tick)
        if (visible) invalidate()
    }

    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        textAlign = Paint.Align.CENTER
    }
    private val skyGradient = run {
        val colors = if (place == Place.SEA) 0x101337 to 0x494388 else sky.colors
        LinearGradient(
            0f, 0f, 0f, place.units.toFloat(),
            colors.first or 0xff000000.toInt(),
            colors.second or 0xff000000.toInt(), Shader.TileMode.CLAMP,
        )
    }
    // All optical layers use unit coordinates. Resize them with the canvas,
    // never allocate a shader or a temporary layer on an animation frame.
    private val lens = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = RadialGradient(0f, 0f, 100f,
            intArrayOf(0x00131842, 0x09131842, 0x99131842.toInt()),
            floatArrayOf(0f, .72f, 1f), Shader.TileMode.CLAMP)
    }
    private val glint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val reflection = Paint(Paint.ANTI_ALIAS_FLAG)
    private val floor = Paint().apply {
        shader = LinearGradient(0f, 121f, 0f, 150f, 0xff38325d.toInt(), 0xff0c1131.toInt(), Shader.TileMode.CLAMP)
    }
    private val path = Path()
    private val bounds = RectF()

    // Cache the hundreds of tiny windows at their native pixel-art resolution.
    private val city = if (place == Place.SEA) null else {
        val roof = place == Place.ROOF
        Bitmap.createBitmap(360, place.units, Bitmap.Config.ARGB_8888).also { bitmap ->
            with(Canvas(bitmap)) {
                repeat(21) { i ->
                    val y = (if (roof) 115 else 68) - i * 29 % 40
                    box(i * 18, y, 17, 86, 0x272551)
                    box(i * 18 + 4, y - 5, 7, 6, 0x272551)
                    repeat(20) { j ->
                        box(i * 18 + 3 + j % 3 * 5, y + 5 + j / 3 * 8, 2, 4,
                            if ((j * 7 + i) % 9 == 0) 0xFFBC83 else 0x45457A)
                    }
                }
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = minOf(w * place.units / 360, (place.units * resources.displayMetrics.density).toInt())
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
    }

    private fun ink(rgb: Int): Paint {
        brush.color = rgb or 0xff000000.toInt()
        return brush
    }

    private fun Canvas.box(x: Int, y: Int, w: Int, h: Int, rgb: Int, r: Int = 0) {
        bounds.set(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
        drawRoundRect(bounds, r.toFloat(), r.toFloat(), ink(rgb))
    }

    private fun Canvas.dot(x: Int, y: Int, r: Int, rgb: Int) =
        drawCircle(x.toFloat(), y.toFloat(), r.toFloat(), ink(rgb))

    private fun Canvas.sign(text: String, x: Int, y: Int, size: Int, rgb: Int) {
        brush.textSize = size.toFloat()
        drawText(text, x.toFloat(), y.toFloat(), ink(rgb))
    }

    override fun onDraw(canvas: Canvas) = with(canvas) {
        removeCallbacks(tick)
        if (visible && ValueAnimator.areAnimatorsEnabled()) {
            phase = SystemClock.uptimeMillis().rem(6000L) / 6000f
            tide = 1f - kotlin.math.abs(phase * 2 - 1f)
            postDelayed(tick, if (place == Place.SEA || sky.rain || sky.snow) 83L else 160L)
        }
        val s = height.toFloat() / place.units
        save()
        translate((width - 360 * s) / 2, 0f)
        scale(s, s)
        bounds.set(0f, 0f, 360f, place.units.toFloat())
        path.reset()
        path.addRoundRect(bounds, 16f, 16f, Path.Direction.CW)
        clipPath(path)
        val roof = place == Place.ROOF
        brush.shader = skyGradient
        drawRect(bounds, brush)
        brush.shader = null
        if (place == Place.SEA || sky.hour !in 7..16) repeat(53) { i -> box(i * 73 % 360, i * i * 17 % 120, 1 + i % 2, 1, 0xFFE5BC) }
        if (place == Place.SEA) {
            dot(180, 134, 126, 0x0F102D)
            dot(180, 134, 122, drum.tint)
            dot(180, 134, 114, 0x634663)
            dot(180, 134, 109, 0x121535)
            landscape(180, 134, 100, drum)
            glass(180, 134, 100)
            box(278, 110, 21, 48, 0xFFE7B9, 6)
            box(280, 113, 4, 41, 0xFFF5DA, 2)
            box(293, 113, 3, 41, 0xCB9275, 1)
        } else {
            if (!sky.rain && !sky.snow) {
                dot(286, if (roof) 48 else 17, if (roof) 21 else 11, 0xFFE1A3)
                if (sky.hour !in 6..17) dot(292, if (roof) 42 else 13, if (roof) 18 else 9, sky.colors.first)
            }
            city?.let { drawBitmap(it, 0f, 0f, null) }
            if (roof) clothesline() else shop()
            if (sky.rain || sky.snow) repeat(88) { i ->
                val x = i * 83 % 360
                val y = ((i * 47 + phase * (if (sky.snow) 300 else 900)) % 150).toInt()
                if (roof || x < 42 || x > 319 || y < 32 && x !in 85..241) {
                    if (sky.snow) dot(x, y, 1 + i % 2, 0xE3F8FF)
                    else drawLine(x.toFloat(), y.toFloat(), x - 3f, y + 8f, ink(0xA5BBE1))
                }
            }
        }
        restore()
    }

    private fun Canvas.landscape(x: Int, y: Int, radius: Int, kind: Drum) {
        withSave {
            translate(x.toFloat(), y.toFloat())
            scale(radius / 100f, radius / 100f)
            path.reset()
            path.addCircle(0f, 0f, 100f, Path.Direction.CW)
            clipPath(path)
            box(-100, -100, 200, 200, kind.sky)
            if (radius > 30) repeat(44) { i -> dot(i * 73 % 200 - 100, -i * i % 97, 1, 0xFFE6DA) }
            dot(28, -38, 29, 0xFFDF91)
            when (kind) {
                Drum.MOON -> dot(39, -49, 26, kind.sky)
                Drum.STAR -> {
                    path.reset()
                    path.moveTo(28f, -64f)
                    path.quadTo(28f, -38f, 4f, -38f)
                    path.quadTo(28f, -38f, 28f, -12f)
                    path.quadTo(28f, -38f, 52f, -38f)
                    path.quadTo(28f, -38f, 28f, -64f)
                    drawPath(path, ink(kind.sky))
                }
                Drum.SUN -> Unit
            }
            repeat(4) { i ->
                val level = 10f + 20 * i - tide * (5 - i)
                path.reset()
                path.moveTo(-105f, level)
                repeat(5) { j ->
                    val rise = if ((i + j) % 2 == 0) 22f else -22f
                    path.rQuadTo(21f, rise, 42f, 0f)
                }
                path.lineTo(105f, 105f)
                path.lineTo(-105f, 105f)
                drawPath(path, ink(when (i) {
                    0 -> kind.water
                    1 -> 0x338BA8
                    2 -> 0x244775
                    else -> 0x142550
                }))
            }
            path.reset()
            translate(0f, -5 * tide)
            path.moveTo(-63f, 0f)
            path.lineTo(24f, 0f)
            path.lineTo(3f, 18f)
            path.lineTo(-42f, 18f)
            drawPath(path, ink(0xFFF5D5))
            if (radius > 30) {
                // A folded sail and a tiny flame in the paper boat.
                path.reset()
                path.moveTo(-21f, -18f)
                path.lineTo(-45f, 0f)
                path.lineTo(5f, 0f)
                drawPath(path, ink(0xFFA271))
                withSave {
                    translate(-49f, -41f)
                    rotate((tide - .5f) * 8, 20f, 40f)
                    scale(.42f, .42f)
                    keeper.draw(this, Mood.SMILE, Tomoshi.Activity.SAIL, tide, phase in 0.55f..0.58f)
                }
                repeat(counts.getOrDefault(kind, 0)) { i ->
                    val x = (i * 41 + 68) % 125 - 62
                    val y = 30 + i * 13 % 35
                    when (kind) {
                        Drum.SUN -> {
                            dot(x, y, 6, 0xffa263)
                            dot(x, y, 3, 0xfff9ce)
                            box(x - 7, y + 9, 14, 1, 0xffcd91)
                        }
                        Drum.STAR -> withSave {
                            rotate(45f, x.toFloat(), y.toFloat())
                            box(x - 5, y - 5, 10, 10, 0x52e5d6)
                            box(x - 5, y - 5, 4, 10, 0xe7fff5)
                        }
                        Drum.MOON -> emblem(Drum.STAR, -21 + (i * 37 % 93), -76 + (i * 13 % 28), 7, 0xffe49e, kind.sky)
                    }
                }
            }
        }
    }

    private fun Canvas.emblem(kind: Drum, x: Int, y: Int, radius: Int, color: Int, ground: Int) = withSave {
        translate(x.toFloat(), y.toFloat())
        scale(radius / 10f, radius / 10f)
        when (kind) {
            Drum.SUN -> {
                dot(0, 0, 5, color)
                repeat(8) {
                    box(-1, -10, 2, 4, color)
                    rotate(45f)
                }
            }
            Drum.STAR -> repeat(4) {
                path.reset()
                path.moveTo(0f, -10f)
                path.lineTo(4f, 0f)
                path.lineTo(-4f, 0f)
                path.close()
                drawPath(path, ink(color))
                rotate(90f)
            }
            Drum.MOON -> {
                dot(0, 0, 9, color)
                dot(4, -4, 8, ground)
            }
        }
    }

    private fun Canvas.glass(x: Int, y: Int, radius: Int) = withSave {
        translate(x.toFloat(), y.toFloat())
        scale(radius / 100f, radius / 100f)
        drawCircle(0f, 0f, 100f, lens)
        glint.strokeWidth = if (radius > 30) 5f else 9f
        glint.color = 0xADFFFAEB.toInt()
        drawArc(-86f, -86f, 86f, 86f, 202f, 46f, false, glint)
        drawArc(-86f, -86f, 86f, 86f, 259f, 6f, false, glint)
        glint.color = 0x7084EFFF
        glint.strokeWidth = if (radius > 30) 3f else 6f
        drawArc(-91f, -91f, 91f, 91f, 20f, 48f, false, glint)
        reflection.color = 0x22D5FAFF
        rotate(38f)
        drawOval(-37f, -87f, -14f, 23f, reflection)
        drawOval(-7f, -86f, 1f, -32f, reflection)
    }

    private fun Canvas.spill(x: Float, y: Float, w: Float, h: Float, color: Int, opacity: Int) {
        reflection.color = color or (opacity shl 24)
        drawRoundRect(x, y, x + w, y + h, h / 3, h / 3, reflection)
    }

    private val machineNumbers = arrayOf("01", "02", "03")

    private fun Canvas.shop() {
        drawRect(0f, 121f, 360f, 151f, floor)
        repeat(7) { i -> drawLine(36f + i * 48, 124f, i * 60f, 150f, ink(0x403963)) }
        box(0, 139, 360, 1, 0x26224B)
        val neon = if (complete) 0xFFCA74 else 0x80F6EA
        // Warm exhaust, clock, extractor and a bench under the awning.
        repeat(4) { i ->
            val rise = ((phase * 64 + i * 8) % 32).toInt()
            dot(60 + rise / 2, 31 - rise, 2 + rise / 6, 0xB4C5EA)
        }
        box(49, 25, 20, 10, 0x37356B)
        box(43, 34, 274, 92, 0x151537)
        box(49, 43, 262, 76, 0x535589)
        box(38, 33, 284, 8, 0x26234E)
        box(38, 38, 284, 3, neon)
        spill(40f, 34f, 280f, 15f, neon, 38)
        spill(40f, 38f, 280f, 1f, 0xFFFFEE, 182)
        dot(260, 20, 12, 0x242043)
        dot(260, 20, 10, 0xFFF1CE)
        withSave {
            rotate((sky.hour % 12 + minute / 60f) * 30, 260f, 20f)
            box(259, 14, 2, 7, 0x26234E)
        }
        withSave {
            rotate(minute * 6f, 260f, 20f)
            box(259, 12, 2, 9, 0xC74458)
        }
        dot(314, 24, 10, 0x26234E)
        withSave {
            rotate(phase * 720, 314f, 24f)
            repeat(4) {
                box(314, 16, 3, 7, 0xA6B7D4, 1)
                rotate(90f, 314f, 24f)
            }
        }
        val tube = if (complete) neon else 0xFF86AC
        spill(78f, 0f, 170f, 41f, tube, 30)
        spill(82f, 3f, 162f, 36f, tube, 60)
        box(85, 6, 156, 30, tube, 6)
        box(87, 8, 152, 26, 0x181535, 5)
        spill(88f, 9f, 150f, 24f, tube, 26)
        sign("M I G A K E R U", 163, 26, 14, if (complete) 0xFFE3A8 else 0xFFAACC)
        box(252, 47, 54, 72, 0x162040)
        box(256, 51, 46, 65, 0x265674)
        box(277, 51, 4, 65, 0x192855)
        spill(256f, 62f, 46f, 23f, neon, 58)
        box(259, 65, 40, 17, 0x111633)
        sign(if (complete) "DONE" else "OPEN", 279, 77, 11, neon)
        box(262, 101, 41, 5, 0xFFA177, 2)
        box(266, 106, 3, 12, 0x191839)
        box(296, 106, 3, 12, 0x191839)
        val action = Tomoshi.activity(sky.hour, mood)
        val gesture = (.5f - .5f * kotlin.math.cos(phase * 6.283185f * 2))
        withSave {
            translate(268f, 81f)
            scale(.22f, .22f)
            keeper.draw(this, mood, action, gesture, phase in 0.55f..0.58f)
        }
        when (action) {
            Tomoshi.Activity.TEA -> {
                dot(292, 98, 3, 0xFFF1C5)
                dot(292, 90 - (gesture * 5).toInt(), 1, 0xB5E6FF)
            }
            Tomoshi.Activity.BOOK -> {
                box(291, 98, 9, 3, 0xB99BFF)
                box(290, 95, 8, 3, 0xFFCE78)
            }
            Tomoshi.Activity.NAP -> sign("z", 292, 93 - (gesture * 4).toInt(), 9, 0xA4E3FF)
            Tomoshi.Activity.CHEER -> {
                val y = 89 - (gesture * 5).toInt()
                box(292, y - 3, 2, 8, 0xFFED9A)
                box(289, y, 8, 2, 0xFFED9A)
                dot(265, y + 2, 2, 0xFFF6D8)
            }
            else -> Unit
        }
        box(31, 121, 294, 3, 0x807BA9)
        spill(257f, 125f, 45f, 9f, neon, 42)
        spill(265f, 127f, 28f, 1f, neon, 138)
        for (kind in Drum.entries) {
            val x = 56 + kind.ordinal * 65
            val active = counts.getOrDefault(kind, 0) > 0
            val c = if (active) kind.tint else 0x959AC6
            box(x, 47, 60, 71, c, 3)
            spill(x + 1f, 47f, 58f, 2f, 0xFFFADB, 142)
            spill(x + 1f, 112f, 58f, 6f, 0x180B34, 66)
            box(x + 4, 51, 52, 12, 0x23254C, 2)
            sign(machineNumbers[kind.ordinal], x + 14, 61, 10, kind.tint)
            emblem(kind, x + 46, 57, 5, kind.tint, 0x23254C)
            dot(x + 30, 90, 24, 0x343460)
            dot(x + 30, 90, 21, kind.tint)
            dot(x + 30, 90, 19, 0x121634)
            if (active) {
                landscape(x + 30, 90, 19, kind)
                withSave {
                    rotate(phase * 360, x + 30f, 90f)
                    repeat(3) {
                        dot(x + 30, 68, 2, 0xFFFAEC)
                        rotate(120f, x + 30f, 90f)
                    }
                }
                repeat(if (complete) 8 else 3) { j ->
                    val y = ((phase * 96 + j * 17) % 48).toInt()
                    dot(x + 6 + j * 13 % 46, 109 - y, 1 + j % 2, 0xD2FDFF)
                }
            }
            glass(x + 30, 90, 19)
            val wet = sky.rain
            val opacity = if (active) 120 else 46
            repeat(if (wet) 8 else 5) { j ->
                val w = 52f - 3 * j
                val ripple = sin(phase * 6.283185f + j * 3 + kind.ordinal) * (if (wet) 4f else 1f)
                val left = x + 30 - w / 2 + ripple
                val y = 125f + j * 3
                spill(left, y, w, 3f, c, opacity / (2 + j))
                spill(left + 6 + j * 11 % 19, y, w * .43f, 1f, c, opacity - j * 5)
            }
        }
    }

    private fun Canvas.shirt(kind: Drum, stitches: Int) {
        // Both pegs stay attached to the line. The hem follows the shoulders.
        val beat = phase * 6.283185f + kind.ordinal * .86f
        val gust = if (sky.wind) 1f else .35f
        val lift = sin(beat - .75f) * 4f * gust
        skew(sin(beat) * gust * .19f, 0f)
        path.reset()
        path.moveTo(-20f, 0f)
        path.lineTo(-38f, 8f)
        path.lineTo(-31f, 26f)
        path.lineTo(-21f, 21f)
        path.lineTo(-22f, 67f + lift)
        path.quadTo(0f, 71f, 22f, 67f - lift)
        path.lineTo(21f, 21f)
        path.lineTo(31f, 26f)
        path.lineTo(38f, 8f)
        path.lineTo(20f, 0f)
        path.close()
        drawPath(path, ink(kind.tint))
        drawArc(-10f, -7f, 10f, 14f, 0f, 180f, true, ink(kind.sky))
        glint.strokeWidth = 1.8f
        glint.color = 0xB6FFF5CC.toInt()
        drawArc(-12f, -7f, 12f, 16f, 0f, 180f, false, glint)
        drawLine(-34f, 9f, -29f, 22f, glint)
        drawLine(34f, 9f, 29f, 22f, glint)
        path.reset()
        path.moveTo(-21f, 20f)
        path.lineTo(-14f + lift, 65f)
        path.lineTo(-21f, 66f + lift)
        path.close()
        reflection.color = 0x30221E54
        drawPath(path, reflection)
        glint.strokeWidth = 1f
        drawLine(-19f, 64f + lift, 19f, 64f - lift, glint)
        landscape(0, 33, 16, kind)
        emblem(kind, 13, 12, 5, kind.sky, kind.tint)
        repeat(stitches) { i -> box(-17 + i % 6 * 6, 56 - i / 6 * 5, 4, 3, kind.sky) }
    }

    private fun Canvas.clothesline() {
        box(0, 136, 360, 20, 0x1D1D43)
        box(0, 133, 360, 3, 0xFFBE91)
        box(25, 17, 4, 121, 0x191833)
        box(331, 17, 4, 121, 0x191833)
        path.reset()
        path.moveTo(27f, 25f)
        path.quadTo(180f, 58f, 333f, 25f)
        brush.style = Paint.Style.STROKE
        brush.strokeWidth = 2f
        drawPath(path, ink(0x171839))
        brush.style = Paint.Style.FILL
        brush.strokeWidth = 0f
        for (kind in Drum.entries) {
            val n = counts.getOrDefault(kind, 0)
            withSave {
                translate(87f + kind.ordinal * 93, if (kind == Drum.STAR) 41f else 35f)
                rotate(7f - kind.ordinal * 7)
                if (n > 0) withSave { shirt(kind, n) }
                box(-17, -5, 5, 11, 0xFFDB94)
                box(12, -5, 5, 11, 0xFFDB94)
            }
        }
    }
}
