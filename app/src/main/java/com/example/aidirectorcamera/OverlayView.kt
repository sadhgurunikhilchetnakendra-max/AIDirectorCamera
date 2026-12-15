package com.example.aidirectorcamera

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View

class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    var showGrid = true
    var offsetX = 0f          // -1.0 (left) to +1.0 (right)
    var offsetY = 0f          // -1.0 (up) to +1.0 (down)
    var tiltErrorDeg = 0f     // Difference from preset's ideal angle
    var isAligned = false
    var guidanceText = "Point camera at subject"
    var countdownText = ""
    var posePoints: List<PointF> = emptyList()

    private val gridPaint = Paint().apply {
        color = Color.argb(70, 255, 255, 255)
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 6f
        style = Paint.Style.STROKE
    }

    private val targetDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val landmarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 0, 255, 204)
        style = Paint.Style.FILL
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(185, 15, 15, 20)
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 44f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val countdownPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00FF88")
        textSize = 160f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val cy = h / 2f

        // 1. Rule-of-Thirds Grid
        if (showGrid) {
            canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
            canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
            canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
            canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
        }

        // 2. Subtle AI Pose Landmarks
        for (pt in posePoints) {
            canvas.drawCircle(pt.x * w, pt.y * h, 8f, landmarkPaint)
        }

        // 3. Center Alignment Ring & Moving Guide Bubble
        val activeColor = if (isAligned) Color.parseColor("#00FF88") else Color.parseColor("#FFD600")
        ringPaint.color = activeColor
        targetDotPaint.color = activeColor

        // Fixed center target ring
        canvas.drawCircle(cx, cy, 58f, ringPaint)

        // Moving bubble showing where the subject/tilt currently sits relative to center
        val bubbleX = (cx + (offsetX * w * 0.45f)).coerceIn(80f, w - 80f)
        val bubbleY = (cy + ((tiltErrorDeg / 45f) * h * 0.35f)).coerceIn(160f, h - 220f)
        canvas.drawCircle(bubbleX, bubbleY, 24f, targetDotPaint)

        // Line connecting bubble to center ring when misaligned
        if (!isAligned) {
            canvas.drawLine(cx, cy, bubbleX, bubbleY, ringPaint)
        }

        // 4. Floating Directional Instruction Pill
        val pillWidth = (textPaint.measureText(guidanceText) + 80f).coerceAtMost(w - 60f)
        val pillTop = 60f
        val pillBottom = 150f
        canvas.drawRoundRect(
            cx - pillWidth / 2f, pillTop, cx + pillWidth / 2f, pillBottom,
            45f, 45f, pillBgPaint
        )
        textPaint.color = activeColor
        canvas.drawText(guidanceText, cx, pillTop + 60f, textPaint)

        // 5. Big Auto-Shutter Countdown Number
        if (countdownText.isNotEmpty()) {
            canvas.drawText(countdownText, cx, cy - 110f, countdownPaint)
        }
    }
}
