package com.venice.so2esp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import com.google.mediapipe.tasks.components.containers.NormalizedLandmark

class EspView(ctx: Context) : View(ctx) {

    @Volatile private var poses: List<List<NormalizedLandmark>> = emptyList()

    private val line = Paint().apply {
        color = Color.CYAN; style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        isAntiAlias = true
    }
    private val box = Paint().apply {
        color = Color.GREEN; style = Paint.Style.STROKE
        strokeWidth = 2f * resources.displayMetrics.density
        isAntiAlias = true
    }

    private val links = arrayOf(
        intArrayOf(11,12), intArrayOf(11,13), intArrayOf(13,15),
        intArrayOf(12,14), intArrayOf(14,16), intArrayOf(11,23),
        intArrayOf(12,24), intArrayOf(23,24), intArrayOf(23,25),
        intArrayOf(25,27), intArrayOf(24,26), intArrayOf(26,28)
    )

    fun setPoses(p: List<List<NormalizedLandmark>>) { poses = p; postInvalidate() }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        val w = width.toFloat(); val h = height.toFloat()
        for (p in poses) {
            if (p.size < 29) continue
            var minX = w; var minY = h; var maxX = 0f; var maxY = 0f
            for (lm in p) {
                if (lm.visibility().orElse(0f) < 0.5f) continue
                val x = lm.x() * w; val y = lm.y() * h
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
            }
            if (maxX - minX < 12f) continue
            c.drawRect(minX, minY, maxX, maxY, box)
            for (l in links) {
                val a = p[l[0]]; val b = p[l[1]]
                if (a.visibility().orElse(0f) < 0.5f || b.visibility().orElse(0f) < 0.5f) continue
                c.drawLine(a.x()*w, a.y()*h, b.x()*w, b.y()*h, line)
            }
        }
    }
}
