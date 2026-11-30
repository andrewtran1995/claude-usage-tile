package dev.usagewidget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/** The same "time blocks" gauge as the notification, for the app screen. */
class TimeBlocksView(context: Context) : View(context) {
    var blocks = 5
    var pct = 0f
    var elapsed = 0f          // 0..1 of the window that has passed
    var fillColor = 0
    var passedColor = 0
    var trackColor = 0

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val rect = RectF()

    fun set(blocks: Int, pct: Float, elapsed: Float, fill: Int, passed: Int, track: Int) {
        this.blocks = blocks; this.pct = pct; this.elapsed = elapsed
        fillColor = fill; passedColor = passed; trackColor = track
        contentDescription = "${pct.toInt()} percent used"
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (12 * density).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        if (blocks <= 0) return
        val gap = 4 * density
        val r = 4 * density
        val bw = (width - gap * (blocks - 1)) / blocks
        val h = height.toFloat()
        for (i in 0 until blocks) {
            val left = i * (bw + gap)
            val used = ((pct / 100f) * blocks - i).coerceIn(0f, 1f)
            val passed = (elapsed * blocks - i).coerceIn(0f, 1f)
            canvas.save()
            clip.reset()
            rect.set(left, 0f, left + bw, h)
            clip.addRoundRect(rect, r, r, Path.Direction.CW)
            canvas.clipPath(clip)
            paint.color = trackColor
            canvas.drawRect(rect, paint)
            if (passed > 0f) {
                paint.color = passedColor
                canvas.drawRect(left, 0f, left + bw * passed, h, paint)
            }
            if (used > 0f) {
                paint.color = fillColor
                canvas.drawRect(left, 0f, left + bw * used, h, paint)
            }
            canvas.restore()
        }
    }
}
