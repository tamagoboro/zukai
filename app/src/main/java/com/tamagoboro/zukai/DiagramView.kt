package com.tamagoboro.zukai

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class Tool { SELECT, RECT, LINE }

/**
 * 図を描く無限キャンバス。
 * - 1本指：道具に応じて「選択・移動」「四角を描く」「線を引く」。何もない所をなぞるとスクロール
 * - 2本指：いつでもスクロール＋ピンチでズーム
 */
class DiagramView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    lateinit var board: Board
    lateinit var history: History

    var tool = Tool.SELECT
        set(v) { field = v; cancelDraft(); invalidate() }

    var selectedBox: Box? = null
        private set
    var selectedLine: Line? = null
        private set

    /** 図が変わったとき（保存・ボタン更新用） */
    var onChanged: () -> Unit = {}
    /** 選択が変わったとき */
    var onSelectionChanged: () -> Unit = {}
    /** 四角や線を1つ描き終えたとき（道具を「選択」に戻す用） */
    var onShapeCreated: () -> Unit = {}
    /** 四角の文字を編集したいとき */
    var onEditText: (Box) -> Unit = {}

    // ---- 表示位置（画面 = ボード × scale + t） ----
    private var scale = 1f
    private var tx = 0f
    private var ty = 0f
    private var needsInitialFit = true

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // ---- 色とペン ----
    private fun color(id: Int) = ContextCompat.getColor(context, id)
    private val bgColor = color(R.color.canvas_bg)
    private val accent = color(R.color.brand)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.grid_dot) }
    private val boxFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.box_fill) }
    private val boxStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2f; color = color(R.color.box_stroke)
    }
    private val selStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = accent
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f; strokeCap = Paint.Cap.ROUND
        color = color(R.color.line)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.line) }
    private val draftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = accent
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = color(R.color.box_fill) }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.box_text); textSize = 16f
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.box_hint); textSize = 16f
    }
    private val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = color(R.color.box_hint); textSize = 15 * dp; textAlign = Paint.Align.CENTER
    }

    private val tmpRect = RectF()
    private val tmpPath = Path()
    private val layoutCache = HashMap<Long, Pair<String, StaticLayout>>()

    companion object {
        const val DEFAULT_W = 160f
        const val DEFAULT_H = 80f
        const val MIN_SIZE = 40f
        const val MIN_SCALE = 0.15f
        const val MAX_SCALE = 4f
    }

    // ================= 座標変換 =================
    private fun wx(sx: Float) = (sx - tx) / scale
    private fun wy(sy: Float) = (sy - ty) / scale
    private fun sx(wx: Float) = wx * scale + tx
    private fun sy(wy: Float) = wy * scale + ty

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (needsInitialFit && w > 0 && h > 0) {
            needsInitialFit = false
            fitAll()
        }
    }

    /** 全体が画面に収まるように表示する */
    fun fitAll() {
        if (width == 0 || height == 0) { needsInitialFit = true; return }
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        fun add(x: Float, y: Float) {
            minX = min(minX, x); minY = min(minY, y); maxX = max(maxX, x); maxY = max(maxY, y)
        }
        board.boxes.forEach { add(it.x, it.y); add(it.x + it.w, it.y + it.h) }
        board.lines.forEach { l -> val (a, b) = endpoints(l); add(a.x, a.y); add(b.x, b.y) }
        if (minX == Float.MAX_VALUE) {
            scale = 1f; tx = width / 2f; ty = height / 2f
        } else {
            val pad = 32 * dp
            val cw = max(maxX - minX, 1f); val ch = max(maxY - minY, 1f)
            scale = min((width - pad * 2) / cw, (height - pad * 2) / ch).coerceIn(MIN_SCALE, 2f)
            tx = width / 2f - (minX + cw / 2) * scale
            ty = height / 2f - (minY + ch / 2) * scale
        }
        invalidate()
    }

    /** 画面の真ん中（ボード座標） */
    fun viewCenter() = PointF(wx(width / 2f), wy(height / 2f))

    // ================= 選択 =================
    fun select(box: Box?, line: Line? = null) {
        selectedBox = box
        selectedLine = if (box != null) null else line
        onSelectionChanged()
        invalidate()
    }

    fun clearSelection() = select(null, null)

    /** Undoなどで中身が入れ替わったあと、選択を付け直す */
    fun refreshAfterReload() {
        selectedBox = board.box(selectedBox?.id)
        selectedLine = selectedLine?.let { s -> board.lines.firstOrNull { it.id == s.id } }
        layoutCache.clear()
        onSelectionChanged()
        invalidate()
    }

    fun deleteSelection() {
        val b = selectedBox; val l = selectedLine
        if (b == null && l == null) return
        history.record()
        if (b != null) board.removeBox(b)
        if (l != null) board.lines.remove(l)
        clearSelection()
        changed()
    }

    private fun changed() {
        invalidate()
        onChanged()
    }

    // ================= 当たり判定 =================
    private fun hitBox(x: Float, y: Float): Box? {
        val m = 6 / scale // 少しだけ外側も当たりにする
        return board.boxes.lastOrNull { x >= it.x - m && x <= it.x + it.w + m && y >= it.y - m && y <= it.y + it.h + m }
    }

    private fun hitLine(x: Float, y: Float): Line? {
        val tol = 14 * dp / scale
        return board.lines.lastOrNull { l ->
            val (a, b) = endpoints(l)
            distToSegment(x, y, a.x, a.y, b.x, b.y) <= tol
        }
    }

    private fun distToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (x1 + t * dx), py - (y1 + t * dy))
    }

    /** 選択中の四角の右下にある、大きさを変えるつまみに触れたか（画面座標で判定） */
    private fun onResizeHandle(sxp: Float, syp: Float): Boolean {
        val b = selectedBox ?: return false
        return hypot(sxp - sx(b.x + b.w), syp - sy(b.y + b.h)) <= 24 * dp
    }

    // ================= 線の端点 =================
    /** 四角の中心から target へ向かう線が、四角のふちと交わる点 */
    private fun edgePoint(b: Box, targetX: Float, targetY: Float): PointF {
        val dx = targetX - b.cx; val dy = targetY - b.cy
        if (dx == 0f && dy == 0f) return PointF(b.cx, b.cy)
        val tX = if (dx == 0f) Float.MAX_VALUE else (b.w / 2) / abs(dx)
        val tY = if (dy == 0f) Float.MAX_VALUE else (b.h / 2) / abs(dy)
        val t = min(tX, tY)
        return PointF(b.cx + dx * t, b.cy + dy * t)
    }

    private fun endpoints(l: Line): Pair<PointF, PointF> {
        val fb = board.box(l.fromBox); val tb = board.box(l.toBox)
        val aRaw = if (fb != null) PointF(fb.cx, fb.cy) else PointF(l.x1, l.y1)
        val bRaw = if (tb != null) PointF(tb.cx, tb.cy) else PointF(l.x2, l.y2)
        val a = if (fb != null) edgePoint(fb, bRaw.x, bRaw.y) else aRaw
        val b = if (tb != null) edgePoint(tb, aRaw.x, aRaw.y) else bRaw
        return a to b
    }

    // ================= タッチ操作 =================
    private enum class Mode { NONE, PAN, PINCH, MOVE_BOX, RESIZE, DRAW_RECT, DRAW_LINE, TAP_LINE }

    private var mode = Mode.NONE
    private var activeId = -1
    private var lastX = 0f; private var lastY = 0f
    private var downX = 0f; private var downY = 0f
    private var dragged = false
    private var recorded = false
    private var tapOnSelected = false
    private var grabDx = 0f; private var grabDy = 0f
    private var pinchDist = 0f
    private var pinchMidX = 0f; private var pinchMidY = 0f

    // 描きかけの図形（ボード座標）
    private var draftStart: PointF? = null
    private var draftEnd: PointF? = null
    private var draftFromBox: Box? = null
    private var pendingLine: Line? = null

    private fun cancelDraft() {
        draftStart = null; draftEnd = null; draftFromBox = null; pendingLine = null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> onDown(e)
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) startPinch(e)
            MotionEvent.ACTION_MOVE -> onMove(e)
            MotionEvent.ACTION_POINTER_UP -> onPointerUp(e)
            MotionEvent.ACTION_UP -> onUp(e)
            MotionEvent.ACTION_CANCEL -> {
                finishDragHistory(); cancelDraft(); mode = Mode.NONE; invalidate()
            }
        }
        return true
    }

    private fun onDown(e: MotionEvent) {
        activeId = e.getPointerId(0)
        downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
        dragged = false; recorded = false; tapOnSelected = false
        val px = wx(e.x); val py = wy(e.y)

        when (tool) {
            Tool.SELECT -> {
                if (onResizeHandle(e.x, e.y)) {
                    mode = Mode.RESIZE
                    return
                }
                val b = hitBox(px, py)
                if (b != null) {
                    tapOnSelected = b === selectedBox
                    // 触った四角を一番手前に
                    board.boxes.remove(b); board.boxes.add(b)
                    select(b)
                    grabDx = px - b.x; grabDy = py - b.y
                    mode = Mode.MOVE_BOX
                    return
                }
                val l = hitLine(px, py)
                if (l != null) {
                    select(null, l)
                    mode = Mode.TAP_LINE
                    return
                }
                mode = Mode.PAN
            }
            Tool.RECT -> {
                mode = Mode.DRAW_RECT
                draftStart = PointF(px, py); draftEnd = PointF(px, py)
            }
            Tool.LINE -> {
                mode = Mode.DRAW_LINE
                draftFromBox = hitBox(px, py)
                draftStart = PointF(px, py); draftEnd = PointF(px, py)
            }
        }
        invalidate()
    }

    private fun startPinch(e: MotionEvent) {
        // 1本指の操作は打ち切ってズームへ（描きかけは捨てる、動かした分は残す）
        finishDragHistory()
        cancelDraft()
        mode = Mode.PINCH
        pinchDist = max(hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)), 1f)
        pinchMidX = (e.getX(0) + e.getX(1)) / 2
        pinchMidY = (e.getY(0) + e.getY(1)) / 2
        invalidate()
    }

    private fun onMove(e: MotionEvent) {
        if (mode == Mode.PINCH) {
            if (e.pointerCount < 2) return
            val d = max(hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1)), 1f)
            val mx = (e.getX(0) + e.getX(1)) / 2
            val my = (e.getY(0) + e.getY(1)) / 2
            // 前の指の中点にあったボード上の点が、新しい中点に来るように
            val bx = wx(pinchMidX); val by = wy(pinchMidY)
            scale = (scale * d / pinchDist).coerceIn(MIN_SCALE, MAX_SCALE)
            tx = mx - bx * scale; ty = my - by * scale
            pinchDist = d; pinchMidX = mx; pinchMidY = my
            invalidate()
            return
        }

        val i = e.findPointerIndex(activeId)
        if (i < 0) return
        val x = e.getX(i); val y = e.getY(i)
        if (!dragged && hypot(x - downX, y - downY) > touchSlop) dragged = true
        val px = wx(x); val py = wy(y)

        when (mode) {
            Mode.PAN, Mode.TAP_LINE -> if (dragged) {
                mode = Mode.PAN
                tx += x - lastX; ty += y - lastY
                invalidate()
            }
            Mode.MOVE_BOX -> if (dragged) {
                val b = selectedBox ?: return
                if (!recorded) { history.record(); recorded = true }
                b.x = px - grabDx; b.y = py - grabDy
                invalidate()
            }
            Mode.RESIZE -> if (dragged) {
                val b = selectedBox ?: return
                if (!recorded) { history.record(); recorded = true }
                b.w = max(MIN_SIZE, px - b.x)
                b.h = max(MIN_SIZE, py - b.y)
                invalidate()
            }
            Mode.DRAW_RECT, Mode.DRAW_LINE -> {
                draftEnd = PointF(px, py)
                invalidate()
            }
            else -> {}
        }
        lastX = x; lastY = y
    }

    private fun onPointerUp(e: MotionEvent) {
        if (mode != Mode.PINCH) return
        // 2本→1本になったら、残った指でそのままスクロールを続ける
        if (e.pointerCount == 2) {
            val remain = if (e.actionIndex == 0) 1 else 0
            activeId = e.getPointerId(remain)
            lastX = e.getX(remain); lastY = e.getY(remain)
            downX = lastX; downY = lastY
            dragged = true
            mode = Mode.PAN
        }
    }

    private fun onUp(e: MotionEvent) {
        val px = wx(e.x); val py = wy(e.y)
        when (mode) {
            Mode.MOVE_BOX -> {
                val b = selectedBox
                if (recorded) changed()
                else if (tapOnSelected && b != null) onEditText(b)
            }
            Mode.RESIZE -> if (recorded) changed()
            Mode.PAN -> if (!dragged) clearSelection()
            Mode.DRAW_RECT -> createRect()
            Mode.DRAW_LINE -> createLine(px, py)
            else -> {}
        }
        recorded = false
        mode = Mode.NONE
        invalidate()
    }

    /** ドラッグの途中で打ち切ったとき、動かした分を保存する */
    private fun finishDragHistory() {
        if (recorded) { recorded = false; changed() }
    }

    private fun createRect() {
        val s = draftStart; val en = draftEnd
        cancelDraft()
        if (s == null || en == null) return
        val dragW = abs(en.x - s.x) * scale; val dragH = abs(en.y - s.y) * scale
        history.record()
        val b = if (dragW < 24 * dp && dragH < 24 * dp) {
            // タップだけなら標準サイズで、指の位置を中心に置く
            Box(board.newId(), s.x - DEFAULT_W / 2, s.y - DEFAULT_H / 2, DEFAULT_W, DEFAULT_H)
        } else {
            Box(
                board.newId(), min(s.x, en.x), min(s.y, en.y),
                max(abs(en.x - s.x), MIN_SIZE), max(abs(en.y - s.y), MIN_SIZE),
            )
        }
        board.boxes += b
        select(b)
        changed()
        onShapeCreated()
        onEditText(b)
    }

    private fun createLine(px: Float, py: Float) {
        val s = draftStart; val from = draftFromBox
        cancelDraft()
        if (s == null) return
        val to = hitBox(px, py)
        val lenOnScreen = hypot(px - s.x, py - s.y) * scale
        // 短すぎる線や、同じ四角の中だけの線は作らない
        if (lenOnScreen < 16 * dp) return
        if (from != null && to === from) return
        history.record()
        val l = Line(board.newId(), from?.id, to?.id, s.x, s.y, px, py)
        board.lines += l
        select(null, l)
        changed()
        onShapeCreated()
    }

    // ================= 描画 =================
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(bgColor)
        drawGrid(canvas)

        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)

        board.lines.forEach { l ->
            val (a, b) = endpoints(l)
            val sel = l === selectedLine
            drawArrow(canvas, a.x, a.y, b.x, b.y, if (sel) selPaintForLine() else linePaint, sel)
        }
        board.boxes.forEach { drawBox(canvas, it) }

        // 描きかけ
        val s = draftStart; val en = draftEnd
        if (s != null && en != null) {
            draftPaint.strokeWidth = 2 * dp / scale
            if (tool == Tool.RECT) {
                canvas.drawRect(min(s.x, en.x), min(s.y, en.y), max(s.x, en.x), max(s.y, en.y), draftPaint)
            } else if (tool == Tool.LINE) {
                val target = hitBox(en.x, en.y)
                if (target != null && target !== draftFromBox) {
                    selStroke.strokeWidth = 2 * dp / scale
                    tmpRect.set(target.x, target.y, target.x + target.w, target.y + target.h)
                    canvas.drawRoundRect(tmpRect, 10f, 10f, selStroke)
                }
                val from = draftFromBox
                val a = if (from != null) edgePoint(from, en.x, en.y) else s
                canvas.drawLine(a.x, a.y, en.x, en.y, draftPaint)
            }
        }
        canvas.restore()

        // 大きさ変更のつまみ（画面上で一定の大きさ）
        selectedBox?.let { b ->
            val hx = sx(b.x + b.w); val hy = sy(b.y + b.h)
            canvas.drawCircle(hx, hy, 9 * dp, handleRing)
            canvas.drawCircle(hx, hy, 7 * dp, handleFill)
        }

        if (board.boxes.isEmpty() && board.lines.isEmpty() && draftStart == null) {
            canvas.drawText("下の「四角」を選んで、タップかドラッグで置けます", width / 2f, height / 2f, emptyPaint)
            canvas.drawText("2本指でスクロール・ズーム", width / 2f, height / 2f + 24 * dp, emptyPaint)
        }
    }

    private fun selPaintForLine(): Paint {
        selStroke.strokeWidth = 4f
        return selStroke
    }

    private fun drawGrid(canvas: Canvas) {
        var step = 40f
        while (step * scale < 16 * dp) step *= 2
        val r = max(1.2f * dp, 1f)
        val startX = Math.floor((wx(0f) / step).toDouble()).toFloat() * step
        val startY = Math.floor((wy(0f) / step).toDouble()).toFloat() * step
        var y = startY
        while (sy(y) <= height) {
            var x = startX
            while (sx(x) <= width) {
                canvas.drawCircle(sx(x), sy(y), r, gridPaint)
                x += step
            }
            y += step
        }
    }

    private fun drawBox(canvas: Canvas, b: Box) {
        tmpRect.set(b.x, b.y, b.x + b.w, b.y + b.h)
        canvas.drawRoundRect(tmpRect, 10f, 10f, boxFill)
        if (b === selectedBox) {
            selStroke.strokeWidth = max(3f, 2 * dp / scale)
            canvas.drawRoundRect(tmpRect, 10f, 10f, selStroke)
        } else {
            canvas.drawRoundRect(tmpRect, 10f, 10f, boxStroke)
        }

        val pad = 8f
        val innerW = (b.w - pad * 2).toInt().coerceAtLeast(1)
        val empty = b.text.isEmpty()
        val text = if (empty) "タップで文字" else b.text
        val key = "$innerW|$empty|$text"
        val cached = layoutCache[b.id]
        val layout = if (cached != null && cached.first == key) cached.second else {
            StaticLayout.Builder.obtain(text, 0, text.length, if (empty) hintPaint else textPaint, innerW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build()
                .also { layoutCache[b.id] = key to it }
        }
        if (empty && b !== selectedBox) return
        canvas.save()
        canvas.clipRect(tmpRect)
        val top = b.y + max(pad, (b.h - layout.height) / 2)
        canvas.translate(b.x + pad, top)
        layout.draw(canvas)
        canvas.restore()
    }

    private fun drawArrow(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, p: Paint, selected: Boolean) {
        canvas.drawLine(x1, y1, x2, y2, p)
        val ang = atan2(y2 - y1, x2 - x1)
        val size = 14f
        val spread = 0.45f
        tmpPath.reset()
        tmpPath.moveTo(x2, y2)
        tmpPath.lineTo(x2 - size * cos(ang - spread), y2 - size * sin(ang - spread))
        tmpPath.lineTo(x2 - size * cos(ang + spread), y2 - size * sin(ang + spread))
        tmpPath.close()
        arrowPaint.color = if (selected) accent else linePaint.color
        canvas.drawPath(tmpPath, arrowPaint)
    }
}
