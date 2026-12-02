package com.steminist.rovercam.camera

import android.content.Context
import android.graphics.Canvas
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

/** Kotak deteksi di atas preview layar HP rover (PreviewView memakai FIT_CENTER). */
class DetectionView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private var dets: List<Det> = emptyList()
    private var aspect = 4f / 3f

    fun update(d: List<Det>, frameW: Int, frameH: Int) {
        dets = d
        if (frameW > 0 && frameH > 0) aspect = frameW.toFloat() / frameH
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (dets.isEmpty() || width == 0 || height == 0) return
        val vw = width.toFloat(); val vh = height.toFloat()
        val r = if (vw / vh > aspect) {
            val w = vh * aspect; RectF((vw - w) / 2, 0f, (vw + w) / 2, vh)
        } else {
            val h = vw / aspect; RectF(0f, (vh - h) / 2, vw, (vh + h) / 2)
        }
        Overlay.drawDetections(c, r, dets, r.height() / 720f * 1.6f)
    }
}
