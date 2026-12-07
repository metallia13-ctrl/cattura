package it.atlante.cattura

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

object Imaging {

    fun lassoPath(pts: List<PointF>): Path {
        val p = Path()
        pts.forEachIndexed { i, pt ->
            if (i == 0) p.moveTo(pt.x, pt.y) else p.lineTo(pt.x, pt.y)
        }
        p.close()
        return p
    }

    /** Rettangolo (in pixel dello screenshot) che contiene il lazo, o null se troppo piccolo. */
    fun boundsOf(pts: List<PointF>, w: Int, h: Int): Rect? {
        if (pts.size < 3) return null
        val b = RectF()
        lassoPath(pts).computeBounds(b, true)
        val r = Rect(
            floor(b.left).toInt().coerceIn(0, w),
            floor(b.top).toInt().coerceIn(0, h),
            ceil(b.right).toInt().coerceIn(0, w),
            ceil(b.bottom).toInt().coerceIn(0, h)
        )
        return if (r.width() >= 8 && r.height() >= 8) r else null
    }

    /** Ritaglia lo screenshot seguendo il lazo. */
    fun crop(src: Bitmap, pts: List<PointF>, mode: Int): Bitmap? {
        val r = boundsOf(pts, src.width, src.height) ?: return null
        if (mode == Prefs.MASK_RECT) {
            return Bitmap.createBitmap(src, r.left, r.top, r.width(), r.height())
        }
        val out = Bitmap.createBitmap(r.width(), r.height(), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val path = lassoPath(pts)
        path.offset(-r.left.toFloat(), -r.top.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.BLACK
        c.drawPath(path, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        c.drawBitmap(src, -r.left.toFloat(), -r.top.toFloat(), paint)
        if (mode == Prefs.MASK_WHITE) {
            val white = Bitmap.createBitmap(r.width(), r.height(), Bitmap.Config.ARGB_8888)
            val c2 = Canvas(white)
            c2.drawColor(Color.WHITE)
            c2.drawBitmap(out, 0f, 0f, null)
            out.recycle()
            return white
        }
        return out
    }

    fun cropRect(src: Bitmap, r: Rect): Bitmap {
        val rr = Rect(r)
        if (!rr.intersect(0, 0, src.width, src.height) || rr.width() < 1 || rr.height() < 1) return src
        return Bitmap.createBitmap(src, rr.left, rr.top, rr.width(), rr.height())
    }

    /** "Impronta" 32x32 per capire se la pagina è cambiata dopo lo scorrimento. */
    fun signature(b: Bitmap): IntArray {
        val s = Bitmap.createScaledBitmap(b, 32, 32, true)
        val px = IntArray(32 * 32)
        s.getPixels(px, 0, 32, 0, 0, 32, 32)
        return px
    }

    fun similar(a: IntArray, b: IntArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            val d = abs(((x shr 16) and 255) - ((y shr 16) and 255)) +
                abs(((x shr 8) and 255) - ((y shr 8) and 255)) +
                abs((x and 255) - (y and 255))
            if (d > 40) diff++
        }
        return diff <= 10
    }
}
