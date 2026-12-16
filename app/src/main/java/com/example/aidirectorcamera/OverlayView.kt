package com.example.aidirectorcamera

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    var showGrid = true
    var aspectMode = 0 // 0=3:4, 1=4:5, 2=1:1, 3=9:16
    var rollDegrees = 0f
    var filmWashColor = Color.TRANSPARENT

    // Interactive Framed Target Rectangle (Normalized 0..1)
    var targetRectNorm: RectF? = null
    var subjectRectNorm: RectF? = null
    var isFrameAligned = false

    // Minimalist White Pose Guide Lines (0 = Off, 1..5 = Editorial Poses)
    var poseGuideIndex = 0

    // iOS Tap-to-Focus Yellow Reticle
    var focusTapPoint: PointF? = null
    var focusTapTimestamp = 0L

    private val maskPaint = Paint().apply {
        color = Color.argb(215, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val gridPaint = Paint().apply {
        color = Color.argb(55, 255, 255, 255)
        strokeWidth = 1.5f
        style = Paint.Style.STROKE
    }

    private val levelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.5f
        style = Paint.Style.STROKE
    }

    private val frameReticlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }

    private val subjectGuidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        strokeWidth = 2f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }

    private val poseSilhouettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(150, 255, 255, 255)
        strokeWidth = 3.5f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }

    private val focusSquarePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FFD60A")
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()

        if (filmWashColor != Color.TRANSPARENT) {
            canvas.drawColor(filmWashColor)
        }

        // Aspect Ratio Framing Bars (3:4, 4:5, 1:1, 9:16)
        val activeBounds = getActiveCropBounds(w, h)
        if (activeBounds.top > 0f) {
            canvas.drawRect(0f, 0f, w, activeBounds.top, maskPaint)
            canvas.drawRect(0f, activeBounds.bottom, w, h, maskPaint)
        }
        if (activeBounds.left > 0f) {
            canvas.drawRect(0f, 0f, activeBounds.left, h, maskPaint)
            canvas.drawRect(activeBounds.right, 0f, w, h, maskPaint)
        }

        // Subtle iOS Rule-of-Thirds Grid & Center Horizon Level
        if (showGrid) {
            val cw = activeBounds.width()
            val ch = activeBounds.height()
            canvas.drawLine(activeBounds.left + cw / 3f, activeBounds.top, activeBounds.left + cw / 3f, activeBounds.bottom, gridPaint)
            canvas.drawLine(activeBounds.left + 2f * cw / 3f, activeBounds.top, activeBounds.left + 2f * cw / 3f, activeBounds.bottom, gridPaint)
            canvas.drawLine(activeBounds.left, activeBounds.top + ch / 3f, activeBounds.right, activeBounds.top + ch / 3f, gridPaint)
            canvas.drawLine(activeBounds.left, activeBounds.top + 2f * ch / 3f, activeBounds.right, activeBounds.top + 2f * ch / 3f, gridPaint)

            val cx = activeBounds.centerX()
            val cy = activeBounds.centerY()
            val isLevel = abs(rollDegrees) < 1.5f
            levelPaint.color = if (isLevel) Color.parseColor("#FFD60A") else Color.argb(110, 255, 255, 255)
            canvas.save()
            canvas.rotate(-rollDegrees, cx, cy)
            canvas.drawLine(cx - 75f, cy, cx - 22f, cy, levelPaint)
            canvas.drawLine(cx + 22f, cy, cx + 75f, cy, levelPaint)
            canvas.restore()
        }

        // Minimalist Editorial Pose Guide Outline
        drawEditorialPoseGuide(canvas, activeBounds)

        // Live Subject Box (Dashed) vs. Target Composition Frame (Solid Corner Brackets)
        subjectRectNorm?.let { s ->
            val sr = RectF(s.left * w, s.top * h, s.right * w, s.bottom * h)
            canvas.drawRoundRect(sr, 16f, 16f, subjectGuidePaint)
        }

        targetRectNorm?.let { t ->
            val tr = RectF(t.left * w, t.top * h, t.right * w, t.bottom * h)
            frameReticlePaint.color = if (isFrameAligned) Color.parseColor("#FFD60A") else Color.WHITE
            drawCornerBrackets(canvas, tr, 36f, frameReticlePaint)
        }

        // iOS Tap-to-Focus Square (Fades after 2.2 seconds)
        focusTapPoint?.let { pt ->
            if (System.currentTimeMillis() - focusTapTimestamp < 2200) {
                val size = 56f
                canvas.drawRect(pt.x - size, pt.y - size, pt.x + size, pt.y + size, focusSquarePaint)
            }
        }
    }

    fun getActiveCropBounds(w: Float, h: Float): RectF {
        return when (aspectMode) {
            0 -> { // 3:4
                val targetH = w * (4f / 3f)
                val top = ((h - targetH) / 2f).coerceAtLeast(0f)
                RectF(0f, top, w, h - top)
            }
            1 -> { // 4:5 Instagram Portrait
                val targetH = w * (5f / 4f)
                val top = ((h - targetH) / 2f).coerceAtLeast(0f)
                RectF(0f, top, w, h - top)
            }
            2 -> { // 1:1 Square
                val top = ((h - w) / 2f).coerceAtLeast(0f)
                RectF(0f, top, w, h - top)
            }
            else -> RectF(0f, 0f, w, h) // 9:16 Full
        }
    }

    private fun drawCornerBrackets(canvas: Canvas, r: RectF, len: Float, paint: Paint) {
        // Top-Left
        canvas.drawLine(r.left, r.top + len, r.left, r.top, paint)
        canvas.drawLine(r.left, r.top, r.left + len, r.top, paint)
        // Top-Right
        canvas.drawLine(r.right - len, r.top, r.right, r.top, paint)
        canvas.drawLine(r.right, r.top, r.right, r.top + len, paint)
        // Bottom-Left
        canvas.drawLine(r.left, r.bottom - len, r.left, r.bottom, paint)
        canvas.drawLine(r.left, r.bottom, r.left + len, r.bottom, paint)
        // Bottom-Right
        canvas.drawLine(r.right - len, r.bottom, r.right, r.bottom, paint)
        canvas.drawLine(r.right, r.bottom - len, r.right, r.bottom, paint)
    }

    private fun drawEditorialPoseGuide(canvas: Canvas, b: RectF) {
        if (poseGuideIndex == 0) return
        val cx = b.centerX()
        val cy = b.centerY()
        val w = b.width()
        val h = b.height()

        when (poseGuideIndex) {
            1 -> { // Editorial Portrait (Head & Shoulders Rule-of-Thirds)
                canvas.drawCircle(cx, b.top + h * 0.30f, w * 0.11f, poseSilhouettePaint)
                val arc = RectF(cx - w * 0.27f, b.top + h * 0.44f, cx + w * 0.27f, b.top + h * 0.72f)
                canvas.drawArc(arc, 180f, 180f, false, poseSilhouettePaint)
            }
            2 -> { // Full-Body Editorial Stance
                canvas.drawCircle(cx, b.top + h * 0.18f, w * 0.075f, poseSilhouettePaint)
                val p = Path().apply {
                    moveTo(cx - w * 0.15f, b.top + h * 0.30f); lineTo(cx + w * 0.15f, b.top + h * 0.30f)
                    lineTo(cx + w * 0.11f, b.top + h * 0.54f); lineTo(cx + w * 0.14f, b.top + h * 0.84f)
                    moveTo(cx - w * 0.15f, b.top + h * 0.30f); lineTo(cx - w * 0.11f, b.top + h * 0.54f)
                    lineTo(cx - w * 0.09f, b.top + h * 0.84f)
                }
                canvas.drawPath(p, poseSilhouettePaint)
            }
            3 -> { // Walking Candid (Off-center Left Third)
                val px = b.left + w * 0.38f
                canvas.drawCircle(px, b.top + h * 0.22f, w * 0.075f, poseSilhouettePaint)
                val p = Path().apply {
                    moveTo(px - w * 0.13f, b.top + h * 0.34f); lineTo(px + w * 0.14f, b.top + h * 0.34f)
                    lineTo(px + w * 0.18f, b.top + h * 0.82f)
                    moveTo(px - w * 0.13f, b.top + h * 0.34f); lineTo(px - w * 0.16f, b.top + h * 0.82f)
                }
                canvas.drawPath(p, poseSilhouettePaint)
            }
            4 -> { // Seated Cafe / Low-Angle
                canvas.drawCircle(cx + w * 0.04f, cy - h * 0.12f, w * 0.09f, poseSilhouettePaint)
                val p = Path().apply {
                    moveTo(cx - w * 0.16f, cy + h * 0.02f); lineTo(cx + w * 0.18f, cy)
                    lineTo(cx + w * 0.10f, cy + h * 0.24f); lineTo(cx - w * 0.18f, cy + h * 0.24f)
                    lineTo(cx - w * 0.14f, cy + h * 0.40f)
                }
                canvas.drawPath(p, poseSilhouettePaint)
            }
        }
    }
}
