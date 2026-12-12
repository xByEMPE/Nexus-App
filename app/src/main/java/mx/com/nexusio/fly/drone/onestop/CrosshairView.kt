package mx.com.nexusio.fly.drone.onestop

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Mira en el centro del vídeo para apuntar el sensor de distancia al medir (Foto ID y las 5 medidas).
 * Anillo, cruz con hueco central y punto; cada trazo lleva un contorno oscuro para verse sobre cielo y sobre la pala.
 * El color lo pone la pantalla según la distancia ([setColor]).
 */
class CrosshairView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * density; color = Color.WHITE }
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4f * density; color = 0x99000000.toInt() }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val dotOutline = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x99000000.toInt() }

    fun setColor(color: Int) {
        if (line.color == color) return
        line.color = color
        dot.color = color
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = min(width, height) / 2f - 3f * density
        val gap = r * 0.25f
        val arm = r
        for (p in listOf(outline, line)) {
            canvas.drawCircle(cx, cy, r * 0.6f, p)
            canvas.drawLine(cx - arm, cy, cx - gap, cy, p)
            canvas.drawLine(cx + gap, cy, cx + arm, cy, p)
            canvas.drawLine(cx, cy - arm, cx, cy - gap, p)
            canvas.drawLine(cx, cy + gap, cx, cy + arm, p)
        }
        canvas.drawCircle(cx, cy, 3f * density, dotOutline)
        canvas.drawCircle(cx, cy, 2f * density, dot)
    }
}
