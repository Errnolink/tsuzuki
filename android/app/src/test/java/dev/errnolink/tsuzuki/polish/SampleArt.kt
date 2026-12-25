package dev.errnolink.tsuzuki.polish

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private data class Color(val red: Int, val green: Int, val blue: Int, val alpha: Int = 255) {
    val argb get() = (alpha shl 24) or (red shl 16) or (green shl 8) or blue
    fun darker() = Color((red * 0.7).toInt(), (green * 0.7).toInt(), (blue * 0.7).toInt(), alpha)
    fun brighter() = Color((red / 0.7).toInt().coerceAtMost(255), (green / 0.7).toInt().coerceAtMost(255), (blue / 0.7).toInt().coerceAtMost(255), alpha)
}

private val White = Color(255, 255, 255)

private class Shape {
    val path = Path()
    fun moveTo(x: Double, y: Double) = path.moveTo(x.toFloat(), y.toFloat())
    fun lineTo(x: Double, y: Double) = path.lineTo(x.toFloat(), y.toFloat())
    fun curveTo(a: Double, b: Double, c: Double, d: Double, x: Double, y: Double) =
        path.cubicTo(a.toFloat(), b.toFloat(), c.toFloat(), d.toFloat(), x.toFloat(), y.toFloat())
    fun closePath() = path.close()
}

private fun shape(block: Shape.() -> Unit) = Shape().apply(block)

private class Pen(w: Int, h: Int, top: Color, bottom: Color) {
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    var color: Color = White
    var stroke: Float = 1f

    init { fade(0f, top, h.toFloat(), bottom, 0, w, h) }

    private fun fillPaint() = paint.apply { shader = null; style = Paint.Style.FILL; color = this@Pen.color.argb }
    private fun linePaint() = paint.apply { shader = null; style = Paint.Style.STROKE; strokeWidth = stroke; color = this@Pen.color.argb }
    private fun box(x: Double, y: Double, w: Double, h: Double) = RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())

    fun fade(y0: Float, from: Color, y1: Float, to: Color, top: Int, w: Int, h: Int) {
        paint.style = Paint.Style.FILL
        paint.color = White.argb
        paint.shader = LinearGradient(0f, y0, 0f, y1, from.argb, to.argb, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, top.toFloat(), w.toFloat(), (top + h).toFloat(), paint)
        paint.shader = null
    }
    fun oval(x: Double, y: Double, w: Double, h: Double) = canvas.drawOval(box(x, y, w, h), fillPaint())
    fun ring(x: Double, y: Double, w: Double, h: Double) = canvas.drawOval(box(x, y, w, h), linePaint())
    fun frame(x: Double, y: Double, w: Double, h: Double) = canvas.drawRect(box(x, y, w, h), linePaint())
    fun roundRect(x: Double, y: Double, w: Double, h: Double, r: Double) = canvas.drawRoundRect(box(x, y, w, h), r.toFloat(), r.toFloat(), fillPaint())
    fun fillRect(x: Int, y: Int, w: Int, h: Int) = canvas.drawRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat(), fillPaint())
    fun fill(shape: Shape) = canvas.drawPath(shape.path, fillPaint())
    fun drawLine(x0: Int, y0: Int, x1: Int, y1: Int) = canvas.drawLine(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), linePaint())
    fun font(face: Typeface, size: Float) { paint.typeface = face; paint.textSize = size }
    val ascent get() = -paint.ascent()
    fun widthOf(text: String) = paint.measureText(text).toInt()
    fun drawString(text: String, x: Int, y: Int) = canvas.drawText(text, x.toFloat(), y.toFloat(), fillPaint())
    fun save(file: File) { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }; bitmap.recycle() }
}

/** Generated covers and pages for the renders. Everything is drawn here: no real title, no real artwork. */
internal class SampleArt(private val dir: File) {
    init {
        dir.mkdirs()
    }

    private val display: Typeface = font("inter_extrabold.ttf")
    private val medium: Typeface = font("inter_semibold.ttf")

    private fun font(name: String): Typeface {
        val file = listOf("../designsystem/src/main/res/font/$name", "designsystem/src/main/res/font/$name")
            .map(::File).firstOrNull(File::exists)
        return file?.let(Typeface::createFromFile) ?: Typeface.DEFAULT_BOLD
    }

    private val palettes = listOf(
        listOf(0x0F1B3D, 0x35508F, 0xF4B860, 0xF7E9D0),
        listOf(0x7A1E2C, 0xD9483B, 0xF6C28B, 0xFFF3E2),
        listOf(0x143B36, 0x2F7D6B, 0xA9D6A0, 0xF4F1DE),
        listOf(0x2B1B4B, 0x7A4BB5, 0xF08CAE, 0xFDE9EF),
        listOf(0xE8E0D2, 0xC3A57E, 0x6B4A35, 0x23201D),
        listOf(0x05324A, 0x1187A8, 0x9BE0E3, 0xFFF7D6),
        listOf(0xF3C13A, 0xE8772E, 0x8C2F1B, 0x24130F),
        listOf(0x1A1A1F, 0x47474F, 0xE04F5F, 0xF2F2F2),
        listOf(0xDDE9F2, 0x8FB3CF, 0x3F6485, 0x14283C),
        listOf(0x3A2A1A, 0x8A6A2F, 0xE6CC80, 0xFBF4DF),
    ).map { row -> row.map { Color(it shr 16 and 255, it shr 8 and 255, it and 255) } }

    fun cover(index: Int, title: String): File {
        val file = File(dir, "cover-$index.png")
        if (file.exists()) return file
        val w = 420
        val h = 630
        val random = Random(index * 7919L + 11)
        val p = palettes[(index * 3 + index / 7) % palettes.size]
        val g = Pen(w, h, p[0], p[1])
        when (index % 9) {
            0 -> moonAndSea(g, w, h, p, random)
            1 -> skyline(g, w, h, p, random)
            2 -> ridges(g, w, h, p, random)
            3, 8 -> bust(g, w, h, p, random)
            4 -> leaves(g, w, h, p, random)
            5 -> speed(g, w, h, p, random)
            6 -> window(g, w, h, p, random)
            else -> planets(g, w, h, p, random)
        }
        lettering(g, w, h, p, title, index)
        g.save(file)
        return file
    }

    /** An app-style icon for a sample source. */
    fun icon(index: Int, name: String): Drawable {
        val p = palettes[(index * 3 + 1) % palettes.size]
        val g = Pen(96, 96, p[1], p[1])
        g.color = p[3]
        g.font(display, 54f)
        g.drawString(name.take(1), (96 - g.widthOf(name.take(1))) / 2, 67)
        return BitmapDrawable(Resources.getSystem(), g.bitmap)
    }

    private fun moonAndSea(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        val moon = 210 + r.nextInt(80)
        g.color = p[2]
        g.oval((w - moon) / 2.0 + r.nextInt(80) - 40, 110.0, moon.toDouble(), moon.toDouble())
        repeat(6) { row ->
            g.color = if (row % 2 == 0) p[0] else p[1].darker()
            val y = h * 0.58 + row * 44
            val wave = shape {
                moveTo(0.0, h.toDouble()); lineTo(0.0, y)
                var x = 0.0
                while (x <= w) { lineTo(x, y + sin(x / 34.0 + row * 1.7) * 13); x += 6 }
                lineTo(w.toDouble(), h.toDouble()); closePath()
            }
            g.fill(wave)
        }
        g.color = p[3]
        g.fill(shape {
            moveTo(w * 0.3, h * 0.60); lineTo(w * 0.62, h * 0.60); lineTo(w * 0.56, h * 0.655); lineTo(w * 0.36, h * 0.655); closePath()
        })
        g.fill(shape { moveTo(w * 0.45, h * 0.59); lineTo(w * 0.45, h * 0.44); lineTo(w * 0.6, h * 0.59); closePath() })
    }

    private fun skyline(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        g.color = p[2]
        g.oval(w * 0.56, 60.0, 130.0, 130.0)
        for (layer in 0..1) {
            var x = -10
            while (x < w) {
                val bw = 46 + r.nextInt(46)
                val bh = (if (layer == 0) 330 else 200) + r.nextInt(130)
                g.color = if (layer == 0) p[1].darker() else p[0].darker()
                g.fillRect(x, h - bh, bw, bh)
                g.color = p[3]
                for (wy in (h - bh + 16) until h step 24) for (wx in (x + 9) until (x + bw - 10) step 16) {
                    if (r.nextInt(100) < 34) g.fillRect(wx, wy, 7, 11)
                }
                x += bw + 4
            }
        }
    }

    private fun ridges(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        g.color = p[3]
        g.oval(w * 0.12, 90.0, 190.0, 190.0)
        for (layer in 0..4) {
            val mix = layer / 4f
            g.color = blend(p[2], p[0].darker(), mix)
            val base = h * (0.42 + layer * 0.12)
            val path = shape { moveTo(0.0, h.toDouble()); lineTo(0.0, base) }
            var x = 0
            while (x < w + 60) { x += 40 + r.nextInt(50); path.lineTo(x.toDouble(), base - r.nextInt(120) + 40) }
            path.lineTo(w.toDouble() + 60, h.toDouble()); path.closePath()
            g.fill(path)
        }
    }

    private fun bust(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        g.color = p[2]
        g.oval(w * 0.08, h * 0.12, w * 0.84, w * 0.84)
        val cx = w * 0.5
        val head = h * 0.42
        g.color = p[0].darker()
        g.fill(shape {
            moveTo(w * 0.06, h.toDouble()); curveTo(w * 0.12, h * 0.68, w * 0.36, h * 0.66, cx, h * 0.64)
            curveTo(w * 0.64, h * 0.66, w * 0.88, h * 0.68, w * 0.94, h.toDouble()); closePath()
        })
        g.color = p[3]
        g.oval(cx - 72, head - 88, 144.0, 184.0)
        g.fillRect((cx - 26).toInt(), (head + 70).toInt(), 52, 60)
        g.color = p[1].darker()
        g.fill(shape {
            moveTo(cx - 96, head + 40 + r.nextInt(60)); curveTo(cx - 130, head - 150, cx + 130, head - 150, cx + 96, head + 40 + r.nextInt(60))
            lineTo(cx + 66, head - 20); lineTo(cx + 34, head - 46); lineTo(cx + 12, head - 12); lineTo(cx - 14, head - 50)
            lineTo(cx - 44, head - 8); lineTo(cx - 66, head - 26); closePath()
        })
        g.color = p[0]
        g.oval(cx - 42, head + 8, 18.0, 24.0)
        g.oval(cx + 24, head + 8, 18.0, 24.0)
    }

    private fun leaves(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        repeat(26) {
            val x = r.nextInt(w).toDouble()
            val y = h * 0.2 + r.nextInt((h * 0.8).toInt())
            val len = 90.0 + r.nextInt(120)
            val a = r.nextDouble() * PI
            g.color = blend(p[1], p[r.nextInt(3)], r.nextFloat())
            g.fill(shape {
                val tx = x + cos(a) * len; val ty = y - sin(a) * len
                moveTo(x, y)
                curveTo(x + cos(a + 0.6) * len * 0.6, y - sin(a + 0.6) * len * 0.6, tx, ty, tx, ty)
                curveTo(x + cos(a - 0.6) * len * 0.6, y - sin(a - 0.6) * len * 0.6, x, y, x, y)
            })
        }
        g.color = p[3]
        g.oval(w * 0.34, h * 0.36, w * 0.32, w * 0.32)
    }

    private fun speed(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        g.color = p[3]
        repeat(60) {
            val a = r.nextDouble() * 2 * PI
            val s = 0.02 + r.nextDouble() * 0.02
            g.fill(shape {
                moveTo(w * 0.5 + cos(a) * 130, h * 0.5 + sin(a) * 130)
                lineTo(w * 0.5 + cos(a - s) * 800, h * 0.5 + sin(a - s) * 800)
                lineTo(w * 0.5 + cos(a + s) * 800, h * 0.5 + sin(a + s) * 800); closePath()
            })
        }
        g.color = p[2]
        g.oval(w * 0.5 - 104, h * 0.5 - 104, 208.0, 208.0)
        g.color = p[0]
        g.stroke = 9f
        g.ring(w * 0.5 - 104, h * 0.5 - 104, 208.0, 208.0)
        g.drawLine((w * 0.5 - 104).toInt(), h / 2, (w * 0.5 + 104).toInt(), h / 2)
    }

    private fun window(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        g.color = p[2]
        g.roundRect(w * 0.16, h * 0.16, w * 0.68, h * 0.5, 100.0)
        g.color = p[3]
        repeat(24) { g.oval(w * 0.2 + r.nextInt((w * 0.58).toInt()), h * 0.22 + r.nextInt((h * 0.3).toInt()), 5.0, 5.0) }
        g.color = p[0].darker()
        g.fillRect(0, (h * 0.66).toInt(), w, 24)
        g.oval(w * 0.36, h * 0.47, 130.0, 132.0)
        g.oval(w * 0.44, h * 0.385, 84.0, 78.0)
        g.fill(shape { moveTo(w * 0.45, h * 0.42); lineTo(w * 0.455, h * 0.35); lineTo(w * 0.53, h * 0.39); closePath() })
        g.fill(shape { moveTo(w * 0.56, h * 0.39); lineTo(w * 0.635, h * 0.35); lineTo(w * 0.635, h * 0.42); closePath() })
    }

    private fun planets(g: Pen, w: Int, h: Int, p: List<Color>, r: Random) {
        g.color = p[3]
        repeat(90) { val s = 1.0 + r.nextInt(4); g.oval(r.nextInt(w).toDouble(), r.nextInt(h).toDouble(), s, s) }
        g.color = p[2]
        g.oval(w * 0.22, h * 0.26, 240.0, 240.0)
        g.color = p[3]
        g.stroke = 12f
        g.ring(w * 0.02, h * 0.40, w * 0.96, 66.0)
        g.color = p[1].brighter()
        g.oval(w * 0.7, h * 0.7, 74.0, 74.0)
    }

    private fun lettering(g: Pen, w: Int, h: Int, p: List<Color>, title: String, index: Int) {
        val top = index % 3 == 0
        val clear = Color(p[0].red, p[0].green, p[0].blue, 0)
        val half = Color(p[0].red, p[0].green, p[0].blue, 128)
        if (top) g.fade(0f, half, 230f, clear, 0, w, 260) else g.fade(h - 260f, clear, h.toFloat(), half, h - 260, w, 260)
        var size = 58f
        var lines: List<String>
        do {
            g.font(display, size)
            lines = wrap(g, title.uppercase(), w - 56)
            size -= 3f
        } while ((lines.size > 3 || lines.any { g.widthOf(it) > w - 50 }) && size > 20)
        val lh = (g.ascent * 0.98).toInt()
        val light = if (luma(p[0]) > 140) p[3] else White
        g.color = light
        var y = if (top) 26 + lh else h - 30 - lh * (lines.size - 1) - 22
        lines.forEach { g.drawString(it, 28, y); y += lh }
        g.font(medium, 17f)
        g.drawString("VOL. ${1 + index % 6}", 30, if (top) h - 26 else h - 24)
    }

    private fun wrap(g: Pen, text: String, width: Int): List<String> {
        val out = mutableListOf<String>()
        var line = ""
        text.split(' ').forEach { word ->
            val next = if (line.isEmpty()) word else "$line $word"
            if (g.widthOf(next) <= width || line.isEmpty()) line = next else { out += line; line = word }
        }
        return out + line
    }

    /** A black-and-white comic page: panels, tones, figures and empty speech balloons. */
    fun page(index: Int): File {
        val file = File(dir, "page-$index.png")
        if (file.exists()) return file
        val w = 900
        val h = 1300
        val r = Random(index * 31L + 5)
        val g = Pen(w, h, White, White)
        val rows = if (index % 3 == 0) listOf(0.42, 0.28, 0.30) else listOf(0.3, 0.4, 0.3)
        var y = 34.0
        rows.forEachIndexed { row, share ->
            val ph = (h - 68 - 32) * share
            val split = if ((row + index) % 2 == 0) listOf(1.0) else listOf(0.42 + r.nextDouble() * 0.16).let { it + (1 - it[0]) }
            var x = 34.0
            split.forEach { part ->
                val pw = (w - 68) * part - if (split.size > 1) 8 else 0
                panel(g, x, y, pw, ph, r)
                x += pw + 16
            }
            y += ph + 16
        }
        g.save(file)
        return file
    }

    /** One image of a long strip in colour: some are shorter than a screen, some many screens long. */
    fun strip(index: Int): File {
        val file = File(dir, "strip-$index.png")
        if (file.exists()) return file
        val w = 900
        val h = StripHeights[index % StripHeights.size]
        val r = Random(index * 53L + 17)
        val p = palettes[(index * 3 + 2) % palettes.size]
        val g = Pen(w, h, if (index % 2 == 0) White else p[0], if (index % 3 == 0) p[3] else White)
        var y = 0
        var scene = index
        while (y < h) {
            val ph = minOf(420 + r.nextInt(900), h - y)
            val q = palettes[(scene * 7 + index) % palettes.size]
            g.canvas.save()
            g.canvas.clipRect(0, y, w, y + ph)
            g.canvas.translate(0f, y.toFloat())
            g.fade(0f, q[0], ph.toFloat(), q[1], 0, w, ph)
            when (scene % 7) {
                0 -> moonAndSea(g, w, ph, q, r)
                1 -> bust(g, w, ph, q, r)
                2 -> skyline(g, w, ph, q, r)
                3 -> window(g, w, ph, q, r)
                4 -> ridges(g, w, ph, q, r)
                5 -> planets(g, w, ph, q, r)
                else -> speed(g, w, ph, q, r)
            }
            g.color = White
            val bw = 260.0 + r.nextInt(120)
            val bx = if (scene % 2 == 0) 50.0 else w - bw - 50
            if (ph > 380) {
                g.roundRect(bx, 40.0, bw, 130.0, 65.0)
                g.color = Color(60, 60, 66)
                g.roundRect(bx + 50, 84.0, bw - 100, 12.0, 6.0)
                g.roundRect(bx + 70, 112.0, bw - 140, 12.0, 6.0)
            }
            g.canvas.restore()
            y += ph + 60 + r.nextInt(240)
            scene++
        }
        g.save(file)
        return file
    }

    private fun panel(g: Pen, x: Double, y: Double, w: Double, h: Double, r: Random) {
        g.canvas.save()
        g.canvas.clipRect(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
        g.color = Color(235 - r.nextInt(80), 0, 0).let { Color(it.red, it.red, it.red) }
        g.fillRect(x.toInt(), y.toInt(), w.toInt() + 1, h.toInt() + 1)
        g.color = Color(0, 0, 0, 40)
        var ty = y
        while (ty < y + h * 0.5) { var tx = x; while (tx < x + w) { g.oval(tx, ty, 4.0, 4.0); tx += 10 }; ty += 10 }
        val cx = x + w * (0.3 + r.nextDouble() * 0.4)
        val s = h * 0.32
        g.color = Color(30, 30, 34)
        g.oval(cx - s * 0.9, y + h * 0.62, s * 1.8, h * 0.9)
        g.color = White
        g.oval(cx - s * 0.42, y + h * 0.28, s * 0.84, s * 1.05)
        g.color = Color(20, 20, 22)
        g.fill(shape {
            moveTo(cx - s * 0.52, y + h * 0.5); curveTo(cx - s * 0.7, y + h * 0.1, cx + s * 0.7, y + h * 0.1, cx + s * 0.52, y + h * 0.5)
            lineTo(cx + s * 0.2, y + h * 0.38); lineTo(cx, y + h * 0.44); lineTo(cx - s * 0.2, y + h * 0.36); closePath()
        })
        g.color = White
        val bw = w * 0.3
        val bx = if (cx > x + w / 2) x + 18 else x + w - bw - 18
        g.oval(bx, y + 18, bw, h * 0.26)
        g.color = Color(0, 0, 0)
        g.stroke = 3f
        g.ring(bx, y + 18, bw, h * 0.26)
        repeat(3) { g.drawLine((bx + bw * 0.25).toInt(), (y + 18 + h * (0.09 + it * 0.045)).toInt(), (bx + bw * (0.75 - it * 0.08)).toInt(), (y + 18 + h * (0.09 + it * 0.045)).toInt()) }
        g.canvas.restore()
        g.stroke = 6f
        g.frame(x, y, w, h)
    }

    private fun luma(c: Color) = (c.red * 299 + c.green * 587 + c.blue * 114) / 1000
    private fun blend(a: Color, b: Color, t: Float) = Color(
        (a.red + (b.red - a.red) * t).toInt(), (a.green + (b.green - a.green) * t).toInt(), (a.blue + (b.blue - a.blue) * t).toInt(),
    )
}

private val StripHeights = listOf(760, 5200, 1500, 3400, 420, 2300)
