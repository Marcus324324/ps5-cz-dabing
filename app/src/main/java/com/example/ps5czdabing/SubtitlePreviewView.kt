package com.example.ps5czdabing

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View

class SubtitlePreviewView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var subCenterXRatio = 0.50f
    var subCenterYRatio = 0.85f
    var subWidthRatio = 0.75f
    var isLocked = false
    var onPositionChanged: ((xRatio: Float, yRatio: Float) -> Unit)? = null

    private val screenBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#29B6F6")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val screenBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#121A2B")
        style = Paint.Style.FILL
    }

    private val subBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4CAF50")
        style = Paint.Style.FILL
    }

    private val subBoxLockedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2E7D32")
        style = Paint.Style.FILL
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#80FFFFFF")
        textSize = 26f
        textAlign = Paint.Align.CENTER
    }

    private val boxRect = RectF()
    private val screenRect = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val pad = 8f
        screenRect.set(pad, pad, width - pad, height - pad)
        canvas.drawRoundRect(screenRect, 20f, 20f, screenBgPaint)
        canvas.drawRoundRect(screenRect, 20f, 20f, screenBorderPaint)

        canvas.drawText("Náhled obrazovky TV (16:9)", width / 2f, height * 0.42f, hintPaint)

        val boxW = (width - 2 * pad) * subWidthRatio
        val boxH = 54f
        val cx = pad + (width - 2 * pad) * subCenterXRatio
        val cy = pad + (height - 2 * pad) * subCenterYRatio

        val left = (cx - boxW / 2f).coerceIn(pad + 6f, width - pad - boxW - 6f)
        val top = (cy - boxH / 2f).coerceIn(pad + 6f, height - pad - boxH - 6f)
        boxRect.set(left, top, left + boxW, top + boxH)

        canvas.drawRoundRect(boxRect, 14f, 14f, if (isLocked) subBoxLockedPaint else subBoxPaint)
        val label = if (isLocked) "Titulky (Zamčeno)" else "České titulky"
        canvas.drawText(label, boxRect.centerX(), boxRect.centerY() + 10f, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isLocked) return false
        when (event.action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val pad = 8f
                val usableW = (width - 2 * pad).coerceAtLeast(1f)
                val usableH = (height - 2 * pad).coerceAtLeast(1f)
                subCenterXRatio = ((event.x - pad) / usableW).coerceIn(0.15f, 0.85f)
                subCenterYRatio = ((event.y - pad) / usableH).coerceIn(0.10f, 0.92f)
                invalidate()
                onPositionChanged?.invoke(subCenterXRatio, subCenterYRatio)
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }
}
