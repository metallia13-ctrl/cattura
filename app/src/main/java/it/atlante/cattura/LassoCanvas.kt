package it.atlante.cattura

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View

/**
 * Mostra lo screenshot "congelato" e lascia disegnare il lazo.
 * I punti vengono salvati in coordinate dello screenshot, quindi il ritaglio
 * è corretto anche se la finestra non coincide al pixel con lo schermo.
 * Se mentre disegni col dito/palmo arriva la S Pen, il tratto passa alla penna.
 */
@SuppressLint("ViewConstructor")
class LassoCanvas(
    context: Context,
    private val shot: Bitmap,
    private val regionMode: Boolean
) : View(context) {

    /** Punti del lazo in pixel dello screenshot. */
    val points = ArrayList<PointF>()
    var onChange: (() -> Unit)? = null

    private val toView = Matrix()
    private val toBmp = Matrix()
    private val path = Path()
    private var closed = false
    private var drawing = false
    private var activeId = -1
    private var activeTool = MotionEvent.TOOL_TYPE_UNKNOWN

    private val density = resources.displayMetrics.density
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint().apply { color = 0x99000000.toInt() }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f * density
        color = Color.BLACK
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        color = 0xFF00E5FF.toInt()
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }

    fun hasSelection(): Boolean = closed && points.size >= 3

    /**
     * Se il tratto è ancora "aperto" (Android non ha mandato il sollevamento della
     * penna, capita con S Pen e palm rejection), lo chiude adesso.
     */
    fun commit() {
        if (drawing) finish()
    }

    fun debugState(): String = "punti=${points.size} chiuso=$closed disegno=$drawing"

    fun reset() {
        points.clear()
        path.reset()
        closed = false
        drawing = false
        activeId = -1
        invalidate()
        onChange?.invoke()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        toView.setRectToRect(
            RectF(0f, 0f, shot.width.toFloat(), shot.height.toFloat()),
            RectF(0f, 0f, w.toFloat(), h.toFloat()),
            Matrix.ScaleToFit.CENTER
        )
        toView.invert(toBmp)
        rebuildPath()
    }

    private fun rebuildPath() {
        path.reset()
        if (points.isEmpty()) return
        val a = FloatArray(2)
        points.forEachIndexed { i, p ->
            a[0] = p.x
            a[1] = p.y
            toView.mapPoints(a)
            if (i == 0) path.moveTo(a[0], a[1]) else path.lineTo(a[0], a[1])
        }
        if (closed) closeShape()
    }

    private fun closeShape() {
        if (regionMode) {
            val b = RectF()
            path.computeBounds(b, true)
            path.reset()
            path.addRect(b, Path.Direction.CW)
        } else {
            path.close()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(shot, toView, bmpPaint)
        if (closed) {
            canvas.save()
            canvas.clipOutPath(path)
            canvas.drawPaint(dimPaint)
            canvas.restore()
        }
        if (!path.isEmpty) {
            canvas.drawPath(path, shadowPaint)
            canvas.drawPath(path, linePaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> start(e, 0)
            MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                if (e.getToolType(i) == MotionEvent.TOOL_TYPE_STYLUS &&
                    activeTool != MotionEvent.TOOL_TYPE_STYLUS
                ) start(e, i)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!drawing) return true
                val i = e.findPointerIndex(activeId)
                if (i < 0) return true
                for (h in 0 until e.historySize) {
                    add(e.getHistoricalX(i, h), e.getHistoricalY(i, h))
                }
                add(e.getX(i), e.getY(i))
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (drawing && e.getPointerId(e.actionIndex) == activeId) finish()
            }
            MotionEvent.ACTION_UP -> if (drawing) finish()
            // Il sistema può annullare il tratto (palm rejection): se c'è un lazo valido lo teniamo
            MotionEvent.ACTION_CANCEL -> if (drawing && points.size >= 3) finish() else reset()
        }
        return true
    }

    private fun start(e: MotionEvent, i: Int) {
        points.clear()
        path.reset()
        closed = false
        drawing = true
        activeId = e.getPointerId(i)
        activeTool = e.getToolType(i)
        val x = e.getX(i)
        val y = e.getY(i)
        path.moveTo(x, y)
        points.add(toBitmap(x, y))
        invalidate()
    }

    private fun add(x: Float, y: Float) {
        path.lineTo(x, y)
        points.add(toBitmap(x, y))
    }

    private fun toBitmap(x: Float, y: Float): PointF {
        val a = floatArrayOf(x, y)
        toBmp.mapPoints(a)
        return PointF(
            a[0].coerceIn(0f, shot.width.toFloat()),
            a[1].coerceIn(0f, shot.height.toFloat())
        )
    }

    private fun finish() {
        drawing = false
        activeId = -1
        if (points.size >= 3) {
            closed = true
            closeShape()
        } else {
            points.clear()
            path.reset()
        }
        invalidate()
        onChange?.invoke()
    }
}
