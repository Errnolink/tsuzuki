package dev.errnolink.tsuzuki.polish

import android.graphics.Canvas
import android.graphics.Paint

/** A chat in another app, drawn plainly, with the link that was tapped. */
internal fun chatBehind(window: Window, dark: Boolean): (Canvas) -> Unit = { canvas ->
    val d = window.density
    val width = canvas.width.toFloat()
    canvas.drawColor(if (dark) 0xFF101512.toInt() else 0xFFECE5DB.toInt())
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = if (dark) 0xFF1D2A24.toInt() else 0xFF1F6F5C.toInt()
    canvas.drawRect(0f, 0f, width, 84 * d, paint)
    paint.color = 0xFFFFFFFF.toInt()
    paint.textSize = 19 * d
    canvas.drawText("Reading club", 72 * d, 62 * d, paint)
    canvas.drawCircle(38 * d, 56 * d, 17 * d, paint)
    val lines = listOf(
        "Morning! Anyone up for something new?" to false, "Always" to true, "This one is lovely:" to false,
        "https://mangadex.org/title/0a1b2c3d" to false, "Opening it now" to true, "Tell me what you think" to false, "Will do" to true,
        "The harbour chapters are my favourite" to false, "No spoilers please" to true,
    )
    lines.forEachIndexed { index, (text, mine) ->
        paint.textSize = 16 * d
        val wide = paint.measureText(text) + 24 * d
        val top = (104 + index * 62) * d
        val left = if (mine) width - wide - 14 * d else 14 * d
        paint.color = if (mine) (if (dark) 0xFF0B5344.toInt() else 0xFFD6F5C8.toInt()) else if (dark) 0xFF26332D.toInt() else 0xFFFFFFFF.toInt()
        canvas.drawRoundRect(left, top, left + wide, top + 46 * d, 12 * d, 12 * d, paint)
        paint.color = if ("https" in text) (if (dark) 0xFF6FB7FF.toInt() else 0xFF0B63C5.toInt()) else if (dark) 0xFFE8EEEA.toInt() else 0xFF17201C.toInt()
        canvas.drawText(text, left + 12 * d, top + 29 * d, paint)
    }
}
