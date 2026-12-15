package com.example.aidirectorcamera

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs

class OverlayView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    var showGrid = true
    var targetNormX = 0.5f
    var offsetX = 0f
    var tiltErrorDeg = 0f
    var rollDegrees = 0f
    var isAligned = false
    var guidanceText = "Point camera at subject"
    var countdownText = ""
    var posePoints: List<PointF> = emptyList()

    var poseSilhouetteMode = 0 // 0=Off, 1=Standing, 2=Portrait, 3=S-Curve
    var aspectMode = 0         // 0=Full, 1=3:4, 2=1:1, 3=9:16
    var filmTintColor = Color.TRANSPARENT

    private val gridPaint = Paint().apply {
        color = Color.argb(60, 255, 255, 255)
        strokeWidth = 2f
        style = Paint.Style.STROKE
    }

    private val horizonPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 4f
        style = Paint.Style.STROKE
    }

    private val silhouettePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(135, 0, 255, 204)
        strokeWidth = 5f
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private val maskPaint = Paint().apply {
        color = Color.argb(190, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 5f
        style = Paint.Style.STROKE
    }

    private val targetDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val landmarkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(165, 0, 255, 204)
        style = Paint.Style.FILL
    }

    private val pillBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 14, 15, 20)
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 37f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private val countdownPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00FF88")
        textSize = 150f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val targetX = w * targetNormX
        val cy = h * 0.47f

        if (filmTintColor != Color.TRANSPARENT) {
            canvas.drawColor(filmTintColor)
        }

        // Aspect Ratio Crop Bars
        when (aspectMode) {
            1 -> {
                val barH = ((h - w * (4f / 3f)) / 2f).coerceAtLeast(0f)
                canvas.drawRect(0f, 0f, w, barH, maskPaint)
                canvas.drawRect(0f, h - barH, w, h, maskPaint)
            }
            2 -> {
                val barH = ((h - w) / 2f).coerceAtLeast(0f)
                canvas.drawRect(0f, 0f, w, barH, maskPaint)
                canvas.drawRect(0f, h - barH, w, h, maskPaint)
            }
            3 -> {
                val barW = ((w - h * (9f / 16f)) / 2f).coerceAtLeast(0f)
                canvas.drawRect(0f, 0f, barW, h, maskPaint)
                canvas.drawRect(w - barW, 0f, w, h, maskPaint)
            }
        }

        if (showGrid) {
            canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
            canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
            canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
            canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
        }

        // Live Horizon Leveler Line (Turns green when phone is level)
        val isLevel = abs(rollDegrees) < 2.0f
        horizonPaint.color = if (isLevel) Color.argb(170, 0, 255, 136) else Color.argb(140, 255, 214, 0)
        canvas.save()
        canvas.rotate(-rollDegrees, w / 2f, cy)
        canvas.drawLine(w * 0.25f, cy, w * 0.38f, cy, horizonPaint)
        canvas.drawLine(w * 0.62f, cy, w * 0.75f, cy, horizonPaint)
        canvas.restore()

        drawPoseSilhouette(canvas, w, h)

        for (pt in posePoints) {
            canvas.drawCircle(pt.x * w, pt.y * h, 6f, landmarkPaint)
        }

        val activeColor = if (isAligned) Color.parseColor("#00FF88") else Color.parseColor("#FFD600")
        ringPaint.color = activeColor
        targetDotPaint.color = activeColor

        canvas.drawCircle(targetX, cy, 48f, ringPaint)

        val bubbleX = (targetX + (offsetX * w * 0.45f)).coerceIn(70f, w - 70f)
        val bubbleY = (cy + ((tiltErrorDeg / 45f) * h * 0.35f)).coerceIn(220f, h - 240f)
        canvas.drawCircle(bubbleX, bubbleY, 20f, targetDotPaint)

        if (!isAligned) {
            canvas.drawLine(targetX, cy, bubbleX, bubbleY, ringPaint)
        }

        val pillWidth = (textPaint.measureText(guidanceText) + 68f).coerceAtMost(w - 48f)
        val pillTop = h - 315f
        val pillBottom = h - 240f
        canvas.drawRoundRect(
            (w / 2f) - pillWidth / 2f, pillTop, (w / 2f) + pillWidth / 2f, pillBottom,
            38f, 38f, pillBgPaint
        )
        textPaint.color = activeColor
        canvas.drawText(guidanceText, w / 2f, pillTop + 49f, textPaint)

        if (countdownText.isNotEmpty()) {
            canvas.drawText(countdownText, w / 2f, cy - 90f, countdownPaint)
        }
    }

    private fun drawPoseSilhouette(canvas: Canvas, w: Float, h: Float) {
        if (poseSilhouetteMode == 0) return
        val cx = w * targetNormX
        when (poseSilhouetteMode) {
            1 -> {
                canvas.drawCircle(cx, h * 0.23f, w * 0.08f, silhouettePaint)
                val body = Path().apply {
                    moveTo(cx - w * 0.16f, h * 0.35f); lineTo(cx + w * 0.16f, h * 0.35f)
                    lineTo(cx + w * 0.12f, h * 0.56f); lineTo(cx + w * 0.15f, h * 0.80f)
                    moveTo(cx - w * 0.16f, h * 0.35f); lineTo(cx - w * 0.12f, h * 0.56f)
                    lineTo(cx - w * 0.10f, h * 0.80f)
                }
                canvas.drawPath(body, silhouettePaint)
            }
            2 -> {
                canvas.drawCircle(cx, h * 0.33f, w * 0.12f, silhouettePaint)
                val shoulders = RectF(cx - w * 0.28f, h * 0.47f, cx + w * 0.28f, h * 0.72f)
                canvas.drawArc(shoulders, 180f, 180f, false, silhouettePaint)
            }
            3 -> {
                canvas.drawCircle(cx + w * 0.03f, h * 0.24f, w * 0.08f, silhouettePaint)
                val posePath = Path().apply {
                    moveTo(cx - w * 0.14f, h * 0.36f); lineTo(cx + w * 0.17f, h * 0.34f)
                    lineTo(cx + w * 0.23f, h * 0.46f); lineTo(cx + w * 0.12f, h * 0.55f)
                    lineTo(cx + w * 0.14f, h * 0.79f)
                    moveTo(cx - w * 0.14f, h * 0.36f); lineTo(cx - w * 0.11f, h * 0.56f)
                    lineTo(cx - w * 0.15f, h * 0.79f)
                }
                canvas.drawPath(posePath, silhouettePaint)
            }
        }
    }
}
