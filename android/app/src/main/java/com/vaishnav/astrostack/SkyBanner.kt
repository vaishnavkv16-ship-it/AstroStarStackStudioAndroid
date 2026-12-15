package com.vaishnav.astrostack

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import java.util.Random

/** Header drawn in code: night sky, star trails around the pole, stars, app name and tagline. */
class SkyBanner(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rnd = Random(7)
    private val stars = Array(140) { floatArrayOf(rnd.nextFloat(), rnd.nextFloat(), 0.4f + rnd.nextFloat() * 1.4f, 0.3f + rnd.nextFloat() * 0.7f) }
    private val arcs = Array(26) { floatArrayOf(0.05f + it * 0.04f, rnd.nextFloat() * 360f, 40f + rnd.nextFloat() * 130f, 0.25f + rnd.nextFloat() * 0.6f) }
    private val d = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        paint.shader = LinearGradient(0f, 0f, 0f, h, Color.rgb(3, 6, 22), Color.rgb(44, 36, 96), Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = null

        // star trails around the pole (top right)
        val cx = w * 0.78f
        val cy = h * 0.30f
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        for (a in arcs) {
            val r = a[0] * w * 0.9f
            paint.strokeWidth = (1f + a[3] * 1.6f) * d
            paint.color = Color.argb((a[3] * 255).toInt(), 205, 220, 255)
            canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), a[1], a[2], false, paint)
        }

        // stars
        paint.style = Paint.Style.FILL
        for (s in stars) {
            paint.color = Color.argb((s[3] * 255).toInt(), 255, 255, 255)
            canvas.drawCircle(s[0] * w, s[1] * h, s[2] * d * 0.6f, paint)
        }

        // dark fade at the bottom so the text stays readable
        paint.shader = LinearGradient(0f, h * 0.45f, 0f, h, Color.TRANSPARENT, Color.argb(235, 8, 12, 30), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, h * 0.45f, w, h, paint)
        paint.shader = null

        paint.color = Color.WHITE
        paint.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        paint.textSize = 25f * d
        canvas.drawText("Astro Star Stack Studio", 18f * d, h - 38f * d, paint)
        paint.typeface = Typeface.DEFAULT
        paint.color = Color.rgb(255, 216, 138)
        paint.textSize = 13f * d
        canvas.drawText("Star trails & timelapses from your night-sky photos", 18f * d, h - 16f * d, paint)
    }
}
