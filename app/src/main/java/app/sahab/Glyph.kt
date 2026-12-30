package app.sahab

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** Small line icons drawn for this app: alerts, advice and the place of a check. */
class Glyph(ctx: Context, var kind: String, var color: Int, private val fill: Int = 0) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        val s = minOf(width, height).toFloat()
        if (fill != 0) {
            p.style = Paint.Style.FILL; p.color = fill
            c.drawCircle(width / 2f, height / 2f, s / 2f, p)
        }
        // Icons are drawn on a 24-unit grid, inset when sitting in a circle.
        val inset = if (fill != 0) s * 0.2f else 0f
        val u = (s - 2 * inset) / 24f
        c.save()
        c.translate((width - s) / 2f + inset, (height - s) / 2f + inset)
        c.scale(u, u)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.9f; p.color = color
        p.strokeCap = Paint.Cap.ROUND; p.strokeJoin = Paint.Join.ROUND
        shape(c)
        c.restore()
    }

    private fun line(c: Canvas, vararg v: Float) {
        var i = 0
        while (i + 3 < v.size) { c.drawLine(v[i], v[i + 1], v[i + 2], v[i + 3], p); i += 4 }
    }

    private fun poly(c: Canvas, close: Boolean, vararg v: Float) {
        val path = Path()
        path.moveTo(v[0], v[1])
        var i = 2
        while (i + 1 < v.size) { path.lineTo(v[i], v[i + 1]); i += 2 }
        if (close) path.close()
        c.drawPath(path, p)
    }

    private fun drop(c: Canvas, x: Float, y: Float) {
        val path = Path()
        path.moveTo(x, y)
        path.cubicTo(x - 3.5f, y + 4.6f, x - 3f, y + 7f, x, y + 7f)
        path.cubicTo(x + 3f, y + 7f, x + 3.5f, y + 4.6f, x, y)
        c.drawPath(path, p)
    }

    private fun thermometer(c: Canvas) {
        c.drawRoundRect(RectF(10f, 2.5f, 14f, 16f), 2f, 2f, p)
        c.drawCircle(12f, 17.8f, 3.6f, p)
    }

    private fun shape(c: Canvas) {
        when (kind) {
            "share" -> { line(c, 12f, 15f, 12f, 3.5f); poly(c, false, 7.5f, 8f, 12f, 3.5f, 16.5f, 8f); poly(c, false, 5f, 11.5f, 5f, 20.5f, 19f, 20.5f, 19f, 11.5f) }
            "snow" -> {
                line(c, 12f, 2.5f, 12f, 21.5f, 3.8f, 7.25f, 20.2f, 16.75f, 3.8f, 16.75f, 20.2f, 7.25f)
                poly(c, false, 9.5f, 4f, 12f, 6f, 14.5f, 4f)
                poly(c, false, 9.5f, 20f, 12f, 18f, 14.5f, 20f)
            }
            "rain" -> { drop(c, 7f, 3.5f); drop(c, 16.5f, 7f); drop(c, 9.5f, 13.5f) }
            "storm" -> poly(c, true, 13f, 2f, 5f, 13.5f, 11f, 13.5f, 10f, 22f, 18f, 10f, 12f, 10f)
            "heat" -> { thermometer(c); line(c, 12f, 8f, 12f, 16f, 17.5f, 4f, 20.5f, 4f, 17.5f, 8f, 20.5f, 8f) }
            "frost" -> { thermometer(c); line(c, 12f, 14f, 12f, 16f, 18f, 5f, 21f, 8f, 21f, 5f, 18f, 8f) }
            "wind" -> {
                line(c, 3f, 8.5f, 14f, 8.5f, 3f, 12.5f, 18.5f, 12.5f, 3f, 16.5f, 10f, 16.5f)
                c.drawArc(RectF(11f, 2.5f, 17f, 8.5f), 90f, -270f, false, p)
                c.drawArc(RectF(15.5f, 12.5f, 21.5f, 18.5f), 270f, 270f, false, p)
            }
            "ok" -> { c.drawCircle(12f, 12f, 9f, p); poly(c, false, 8f, 12.5f, 10.8f, 15.3f, 16.5f, 9.5f) }
            "coat" -> {
                poly(c, true, 9f, 3f, 12f, 5.5f, 15f, 3f, 19.5f, 5.5f, 18f, 10f, 18f, 21f, 6f, 21f, 6f, 10f, 4.5f, 5.5f)
                line(c, 12f, 5.5f, 12f, 21f, 9f, 13f, 10.5f, 13f, 13.5f, 13f, 15f, 13f)
            }
            "umbrella" -> {
                val path = Path()
                path.arcTo(RectF(3f, 3f, 21f, 21f), 180f, 180f)
                path.close()
                c.drawPath(path, p)
                line(c, 12f, 3f, 12f, 2.5f, 12f, 12f, 12f, 18.5f)
                c.drawArc(RectF(12f, 16.5f, 16f, 20.5f), 180f, -180f, false, p)
            }
            "sun" -> {
                c.drawRoundRect(RectF(3.5f, 9f, 11.5f, 21f), 2f, 2f, p)
                poly(c, false, 5.5f, 9f, 5.5f, 6.5f, 9.5f, 6.5f, 9.5f, 9f)
                line(c, 5.5f, 14f, 9.5f, 14f)
                c.drawCircle(17.5f, 6.5f, 2.4f, p)
                line(c, 17.5f, 1.8f, 17.5f, 2.6f, 17.5f, 10.4f, 17.5f, 11.2f, 12.8f, 6.5f, 13.6f, 6.5f, 21.4f, 6.5f, 22.2f, 6.5f,
                    14.2f, 3.2f, 14.8f, 3.8f, 20.2f, 9.2f, 20.8f, 9.8f, 20.8f, 3.2f, 20.2f, 3.8f)
            }
            "pin" -> {
                val path = Path()
                path.moveTo(12f, 21f)
                path.cubicTo(12f, 21f, 5.5f, 14.8f, 5.5f, 9.8f)
                path.arcTo(RectF(5.5f, 3.3f, 18.5f, 16.3f), 180f, 180f)
                path.cubicTo(18.5f, 14.8f, 12f, 21f, 12f, 21f)
                c.drawPath(path, p)
                c.drawCircle(12f, 9.8f, 2.3f, p)
            }
        }
    }
}
