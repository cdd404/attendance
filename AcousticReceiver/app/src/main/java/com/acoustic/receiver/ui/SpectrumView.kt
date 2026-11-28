package com.acoustic.receiver.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.acoustic.receiver.R

/**
 * Custom View for displaying real-time FFT frequency spectrum analysis.
 * Highlights the target Binary 0 (18.5 kHz) and Binary 1 (19.2 kHz) frequency channels.
 */
class SpectrumView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var magnitudes: FloatArray = FloatArray(0)
    private var sampleRate: Int = 48000
    private var windowSize: Int = 2048
    private var freq0: Double = 18500.0
    private var freq1: Double = 19200.0

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.spectrum_bar)
        style = Paint.Style.FILL
    }

    private val markerPaint0 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.spectrum_freq0)
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val markerPaint1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.spectrum_freq1)
        strokeWidth = 3f
        style = Paint.Style.STROKE
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.spectrum_grid)
        strokeWidth = 1f
        style = Paint.Style.STROKE
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = 26f
    }

    fun updateSpectrum(
        newMagnitudes: FloatArray,
        sampleRate: Int,
        windowSize: Int,
        freq0: Double,
        freq1: Double
    ) {
        this.magnitudes = newMagnitudes
        this.sampleRate = sampleRate
        this.windowSize = windowSize
        this.freq0 = freq0
        this.freq1 = freq1
        postInvalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        val nyquist = sampleRate / 2.0

        if (w <= 0 || h <= 0 || magnitudes.isEmpty() || nyquist <= 0) {
            canvas.drawText("No spectrum data available", 30f, h / 2f, textPaint)
            return
        }

        // Draw horizontal grid lines
        canvas.drawLine(0f, h * 0.25f, w, h * 0.25f, gridPaint)
        canvas.drawLine(0f, h * 0.50f, w, h * 0.50f, gridPaint)
        canvas.drawLine(0f, h * 0.75f, w, h * 0.75f, gridPaint)

        // Find max magnitude for normalization
        var maxMag = 0.001f
        for (m in magnitudes) {
            if (m > maxMag) maxMag = m
        }

        val totalBins = magnitudes.size
        val barWidth = maxOf(1f, w / totalBins.toFloat())

        // Draw spectrum bars
        for (i in 0 until totalBins) {
            val mag = magnitudes[i]
            val normalizedHeight = (mag / maxMag).coerceIn(0f, 1f) * (h - 30f)
            val left = i * (w / totalBins)
            val top = h - 20f - normalizedHeight
            val right = left + barWidth
            val bottom = h - 20f

            canvas.drawRect(left, top, right, bottom, barPaint)
        }

        // Draw frequency markers for 18.5 kHz and 19.2 kHz
        val x0 = (freq0 / nyquist * w).toFloat().coerceIn(0f, w)
        val x1 = (freq1 / nyquist * w).toFloat().coerceIn(0f, w)

        canvas.drawLine(x0, 0f, x0, h - 20f, markerPaint0)
        canvas.drawText("0", x0 - 8f, 25f, textPaint)

        canvas.drawLine(x1, 0f, x1, h - 20f, markerPaint1)
        canvas.drawText("1", x1 - 8f, 25f, textPaint)

        // Draw frequency axis labels
        canvas.drawText("0 kHz", 8f, h - 4f, textPaint)
        canvas.drawText("${(nyquist / 2000).toInt()} kHz", w / 2f - 30f, h - 4f, textPaint)
        canvas.drawText("${(nyquist / 1000).toInt()} kHz", w - 75f, h - 4f, textPaint)
    }
}
