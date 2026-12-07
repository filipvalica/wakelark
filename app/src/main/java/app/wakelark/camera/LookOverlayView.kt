package app.wakelark.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * The assistant's drawing on the frozen frame: a box per item with a label chip, dashed with a "?" when
 * he is unsure, and an optional arrow. Coordinates arrive in frame pixels and go
 * through [mapping], which is the frozen ImageView's own image matrix, so they land where the
 * picture is drawn whatever the orientation.
 */
class LookOverlayView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val dp = resources.displayMetrics.density

    /** Amber reads against any shelf, sky or engine bay, where the app's own colours can vanish; pick is green and avoid red (BoxStyle). */
    private val colour = BoxStyle.AMBER

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dp; color = colour
    }
    private val dashEffect = DashPathEffect(floatArrayOf(8 * dp, 6 * dp), 0f)
    private val dashed = Paint(stroke).apply { pathEffect = dashEffect }
    /** A dark halo under every stroke and chip, so a box holds its edge on a bright frame. */
    private val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 5 * dp; color = Color.argb(0xB0, 0, 0, 0)
    }
    private val haloDashed = Paint(halo).apply { pathEffect = dashEffect }
    private val chip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colour }
    private val chipEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; color = Color.argb(0xD0, 0, 0, 0) }
    private val chipText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 14 * dp; isFakeBoldText = true }
    private val arrowPaint = Paint(stroke).apply { strokeWidth = 4 * dp; strokeCap = Paint.Cap.ROUND }

    private var answer: LookAnswer? = null
    private var mapping = FrameMapping.IDENTITY
    private var frame = 1

    /** [frame]: which picture of a burst look is on screen (counted from 1); only its boxes are drawn. */
    fun show(a: LookAnswer?, m: FrameMapping, frame: Int = 1) {
        answer = a
        mapping = m
        this.frame = frame
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val a = answer ?: return
        val shown = a.boxes.filter { it.frame == frame }
        val rects = shown.map { b -> mapping.map(b.box).let { r -> LabelPlacement.R(r.x1, r.y1, r.x2, r.y2) } }
        val taken = ArrayList<LabelPlacement.R>()
        for ((i, b) in shown.withIndex()) {
            val box = rects[i]
            val rect = RectF(box.l, box.t, box.r, box.b)
            val roleColour = BoxStyle.colour(b.role)
            stroke.color = roleColour
            dashed.color = roleColour
            canvas.drawRect(rect, if (b.unsure) haloDashed else halo)
            canvas.drawRect(rect, if (b.unsure) dashed else stroke)
            val label = BoxStyle.chipLabel(b.shownLabel, b.role)
            if (label.isBlank()) continue
            val pad = 4 * dp
            val tw = chipText.measureText(label)
            val th = chipText.textSize
            // Outside the box edge and clear of the other boxes and chips (LabelPlacement), not over the box it names.
            val others = rects.filterIndexed { j, _ -> j != i } + taken
            val c = LabelPlacement.place(box, tw + 2 * pad, th + 2 * pad, width.toFloat(), height.toFloat(), others, gap = 2 * dp)
            taken += c
            val chipRect = RectF(c.l, c.t, c.r, c.b)
            chip.color = roleColour
            chipText.color = BoxStyle.chipTextColour(b.role)
            canvas.drawRoundRect(chipRect, 4 * dp, 4 * dp, chip)
            canvas.drawRoundRect(chipRect, 4 * dp, 4 * dp, chipEdge)
            canvas.drawText(label, c.l + pad, c.t + pad + th * 0.85f, chipText)
        }
        // The arrow is on the first picture of a burst, where the model's coordinates start.
        a.arrow?.takeIf { frame == 1 }?.let { ar ->
            val fx = mapping.x(ar.fromX, ar.fromY); val fy = mapping.y(ar.fromX, ar.fromY)
            val tx = mapping.x(ar.toX, ar.toY); val ty = mapping.y(ar.toX, ar.toY)
            canvas.drawLine(fx, fy, tx, ty, arrowPaint)
            val angle = atan2(ty - fy, tx - fx)
            val head = 16 * dp
            val path = Path().apply {
                moveTo(tx, ty)
                lineTo(tx - head * cos(angle - 0.5f), ty - head * sin(angle - 0.5f))
                moveTo(tx, ty)
                lineTo(tx - head * cos(angle + 0.5f), ty - head * sin(angle + 0.5f))
            }
            canvas.drawPath(path, arrowPaint)
        }
    }
}
