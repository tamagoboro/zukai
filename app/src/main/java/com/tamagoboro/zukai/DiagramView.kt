package com.tamagoboro.zukai

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.text.TextPaint
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class Tool { SELECT, SHAPE, NOTE, LINE }

/**
 * 図を描く無限キャンバス。
 * - 1本指：道具に応じて「選択・移動」「図形を置く」「付箋を置く」「線を引く」
 *   （選択中は、何もない所をなぞるとスクロール・ダブルタップで図形を置く）
 * - 2本指：いつでもスクロール＋ピンチでズーム
 * - 選んだ図形のまわりの「＋」：タップでつながった図形を追加、ドラッグで好きな所へ線を伸ばす
 */
class DiagramView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    lateinit var board: Board
    lateinit var history: History
    val renderer = BoardRenderer(context)

    var tool = Tool.SELECT
        set(v) { field = v; cancelDraft(); invalidate() }

    /** 下に重なっているバーの高さ（全体表示などでよける） */
    var bottomInset = 0f

    /** 移動・大きさ変更をグリッドにそろえる */
    var snap = true

    var selectedBox: Box? = null
        private set
    var selectedLine: Line? = null
        private set

    /** 図が変わったとき（保存・ボタン更新用） */
    var onChanged: () -> Unit = {}
    /** 選択が変わったとき */
    var onSelectionChanged: () -> Unit = {}
    /** 図形や線を1つ置き終えたとき（道具を「選択」に戻す用） */
    var onShapeCreated: () -> Unit = {}
    /** 図形の文字を編集したいとき */
    var onEditText: (Box) -> Unit = {}
    /** 線のラベルを編集したいとき */
    var onEditLabel: (Line) -> Unit = {}
    /** 倍率が変わったとき */
    var onZoomChanged: (Float) -> Unit = {}

    // ---- 表示位置（画面 = ボード × scale + t） ----
    var scale = 1f
        private set
    private var tx = 0f
    private var ty = 0f
    private var needsInitialView = true

    private val dp = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // ---- 画面上に重ねて描くもの ----
    private val accent = ContextCompat.getColor(context, R.color.brand)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.grid_dot) }
    private val draftPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = accent
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }
    private val targetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = accent }
    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.box_fill) }
    private val handleRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dp; color = accent
    }
    private val handleShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.shadow) }
    private val plusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2 * dp; strokeCap = Paint.Cap.ROUND; color = accent
    }
    private val emptyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.box_hint); textSize = 15 * dp; textAlign = Paint.Align.CENTER
    }
    private val tmpRect = RectF()

    companion object {
        const val DEFAULT_W = 160f
        const val DEFAULT_H = 80f
        const val NOTE_SIZE = 150f
        const val MIN_SIZE = 30f
        const val MIN_SCALE = 0.1f
        const val MAX_SCALE = 5f
        const val GRID = 20f
        const val GAP = 90f
    }

    // ================= 座標変換 =================
    private fun wx(sx: Float) = (sx - tx) / scale
    private fun wy(sy: Float) = (sy - ty) / scale
    private fun sx(wx: Float) = wx * scale + tx
    private fun sy(wy: Float) = wy * scale + ty

    private fun snapV(v: Float) = if (snap) (v / GRID).roundToInt() * GRID else v

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w == 0 || h == 0) return
        if (needsInitialView) {
            needsInitialView = false
            val s = board.viewScale; val cx = board.viewCx; val cy = board.viewCy
            if (s != null && cx != null && cy != null) {
                scale = s.coerceIn(MIN_SCALE, MAX_SCALE)
                tx = w / 2f - cx * scale; ty = h / 2f - cy * scale
                onZoomChanged(scale)
            } else fitAll()
        } else {
            // キーボードなどで大きさが変わっても、真ん中の位置を保つ
            tx += (w - oldw) / 2f; ty += (h - oldh) / 2f
        }
    }

    /** 今の表示位置をボードに覚えさせる（保存前に呼ぶ） */
    fun storeViewport() {
        if (width == 0 || height == 0 || needsInitialView) return
        board.viewCx = wx(width / 2f); board.viewCy = wy(height / 2f); board.viewScale = scale
    }

    /** 全体が画面に収まるように表示する */
    fun fitAll() {
        if (width == 0 || height == 0) { needsInitialView = true; return }
        val r = renderer.bounds(board)
        if (r == null) {
            scale = 1f; tx = width / 2f; ty = height / 2f
        } else {
            val pad = 32 * dp
            val usableH = height - bottomInset - 48 * dp
            val cw = max(r.width(), 1f); val ch = max(r.height(), 1f)
            scale = min((width - pad * 2) / cw, (usableH - pad * 2) / ch).coerceIn(MIN_SCALE, 1.5f)
            tx = width / 2f - r.centerX() * scale
            ty = 48 * dp + usableH / 2f - r.centerY() * scale
        }
        onZoomChanged(scale)
        invalidate()
    }

    /** 倍率100%に戻す（画面の真ん中を中心に） */
    fun resetZoom() = zoomTo(1f, width / 2f, height / 2f)

    private fun zoomTo(newScale: Float, px: Float, py: Float) {
        val bx = wx(px); val by = wy(py)
        scale = newScale.coerceIn(MIN_SCALE, MAX_SCALE)
        tx = px - bx * scale; ty = py - by * scale
        onZoomChanged(scale)
        invalidate()
    }

    /** ボード上の点が画面に見えるようにする */
    private fun ensureVisible(b: Box) {
        val m = 48 * dp
        var dx = 0f; var dy = 0f
        if (sx(b.x) < m) dx = m - sx(b.x)
        else if (sx(b.x + b.w) > width - m) dx = (width - m) - sx(b.x + b.w)
        if (sy(b.y) < m) dy = m - sy(b.y)
        else if (sy(b.y + b.h) > height - bottomInset - m) dy = (height - bottomInset - m) - sy(b.y + b.h)
        tx += dx; ty += dy
    }

    // ================= 選択と編集 =================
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
        renderer.clearCache()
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

    /** 選んだ図形を少しずらして複製 */
    fun duplicateSelection() {
        val b = selectedBox ?: return
        history.record()
        val c = b.copy(id = board.newId(), x = b.x + GRID * 2, y = b.y + GRID * 2)
        board.boxes += c
        select(c)
        changed()
    }

    /** 選んだものの見た目を変える（Undoできる） */
    fun editSelected(action: () -> Unit) {
        if (selectedBox == null && selectedLine == null) return
        history.record()
        action()
        changed()
        onSelectionChanged()
    }

    /** 外から図形を追加する（画面の真ん中に） */
    fun addShapeAtCenter(note: Boolean) {
        createBoxAt(wx(width / 2f), wy(height / 2f), note)
    }

    fun changed() {
        invalidate()
        onChanged()
    }

    private fun buzz() = performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

    // ================= 当たり判定 =================
    private fun hitBox(x: Float, y: Float, except: Box? = null): Box? {
        val m = 6 / scale
        return board.boxes.lastOrNull {
            it !== except && x >= it.x - m && x <= it.x + it.w + m && y >= it.y - m && y <= it.y + it.h + m
        }
    }

    private fun hitLine(x: Float, y: Float): Line? {
        val tol = 14 * dp / scale
        return board.lines.lastOrNull { l ->
            val (a, b) = renderer.endpoints(board, l)
            distToSegment(x, y, a.x, a.y, b.x, b.y) <= tol
        }
    }

    private fun distToSegment(px: Float, py: Float, x1: Float, y1: Float, x2: Float, y2: Float): Float {
        val dx = x2 - x1; val dy = y2 - y1
        val len2 = dx * dx + dy * dy
        val t = if (len2 == 0f) 0f else (((px - x1) * dx + (py - y1) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (x1 + t * dx), py - (y1 + t * dy))
    }

    private fun near(sxp: Float, syp: Float, hx: Float, hy: Float) = hypot(sxp - hx, syp - hy) <= 22 * dp

    /** 選択中の図形の右下のつまみ（画面座標） */
    private fun resizeHandle(b: Box) = PointF(sx(b.x + b.w), sy(b.y + b.h))

    /** 選択中の図形のまわりの「＋」4つ（画面座標）。順に 右・下・左・上 */
    private fun plusHandles(b: Box): List<PointF> {
        val off = 22 * dp
        return listOf(
            PointF(sx(b.x + b.w) + off, sy(b.cy)),
            PointF(sx(b.cx), sy(b.y + b.h) + off),
            PointF(sx(b.x) - off, sy(b.cy)),
            PointF(sx(b.cx), sy(b.y) - off),
        )
    }

    private fun showHandles() = tool == Tool.SELECT && mode != Mode.MOVE_BOX && mode != Mode.RESIZE

    // ================= タッチ操作 =================
    private enum class Mode { NONE, PAN, PINCH, MOVE_BOX, RESIZE, DRAW_BOX, DRAW_LINE, TAP_LINE, LINE_END, CONNECT }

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
    private var lastEmptyTapTime = 0L
    private var lastEmptyTapX = 0f; private var lastEmptyTapY = 0f

    // 描きかけ（ボード座標）
    private var draftStart: PointF? = null
    private var draftEnd: PointF? = null
    private var draftFromBox: Box? = null
    private var connectDir = 0
    private var draggingEnd = 0 // 1=始点 2=終点

    private fun cancelDraft() {
        draftStart = null; draftEnd = null; draftFromBox = null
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
        parent?.requestDisallowInterceptTouchEvent(true)
        activeId = e.getPointerId(0)
        downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
        dragged = false; recorded = false; tapOnSelected = false
        val px = wx(e.x); val py = wy(e.y)

        when (tool) {
            Tool.SELECT -> {
                val sel = selectedBox
                if (sel != null) {
                    val rh = resizeHandle(sel)
                    if (near(e.x, e.y, rh.x, rh.y)) { mode = Mode.RESIZE; return }
                    plusHandles(sel).forEachIndexed { i, p ->
                        if (near(e.x, e.y, p.x, p.y)) {
                            mode = Mode.CONNECT; connectDir = i; draftFromBox = sel
                            draftStart = PointF(sel.cx, sel.cy); draftEnd = PointF(px, py)
                            invalidate(); return
                        }
                    }
                }
                val selL = selectedLine
                if (selL != null) {
                    val (a, b) = renderer.endpoints(board, selL)
                    if (near(e.x, e.y, sx(b.x), sy(b.y))) { mode = Mode.LINE_END; draggingEnd = 2; return }
                    if (near(e.x, e.y, sx(a.x), sy(a.y))) { mode = Mode.LINE_END; draggingEnd = 1; return }
                }
                val b = hitBox(px, py)
                if (b != null) {
                    tapOnSelected = b === selectedBox
                    // 触った図形を一番手前に
                    board.boxes.remove(b); board.boxes.add(b)
                    select(b)
                    grabDx = px - b.x; grabDy = py - b.y
                    mode = Mode.MOVE_BOX
                    return
                }
                val l = hitLine(px, py)
                if (l != null) {
                    tapOnSelected = l === selectedLine
                    select(null, l)
                    mode = Mode.TAP_LINE
                    return
                }
                mode = Mode.PAN
            }
            Tool.SHAPE, Tool.NOTE -> {
                mode = Mode.DRAW_BOX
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
            onZoomChanged(scale)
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
                b.x = snapV(px - grabDx); b.y = snapV(py - grabDy)
                invalidate()
            }
            Mode.RESIZE -> if (dragged) {
                val b = selectedBox ?: return
                if (!recorded) { history.record(); recorded = true }
                b.w = max(MIN_SIZE, snapV(px) - b.x)
                b.h = max(MIN_SIZE, snapV(py) - b.y)
                invalidate()
            }
            Mode.LINE_END -> if (dragged) {
                val l = selectedLine ?: return
                if (!recorded) { history.record(); recorded = true }
                // 動かしている間は自由な点にして、離したときにつなぐ先を決める
                if (draggingEnd == 1) { l.fromBox = null; l.x1 = px; l.y1 = py }
                else { l.toBox = null; l.x2 = px; l.y2 = py }
                draftEnd = PointF(px, py)
                invalidate()
            }
            Mode.DRAW_BOX, Mode.DRAW_LINE, Mode.CONNECT -> {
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
            Mode.TAP_LINE -> {
                val l = selectedLine
                if (tapOnSelected && l != null) onEditLabel(l)
            }
            Mode.LINE_END -> finishLineEnd(px, py)
            Mode.PAN -> if (!dragged) onEmptyTap(e.x, e.y, px, py)
            Mode.DRAW_BOX -> createDrawnBox()
            Mode.DRAW_LINE -> createLine(px, py)
            Mode.CONNECT -> finishConnect(px, py)
            else -> {}
        }
        recorded = false
        mode = Mode.NONE
        cancelDraft()
        invalidate()
    }

    /** ドラッグの途中で打ち切ったとき、動かした分を保存する */
    private fun finishDragHistory() {
        if (mode == Mode.LINE_END && recorded) {
            // 端点を動かしている途中でズームに移ったら、その場所で確定
            val p = draftEnd
            if (p != null) attachEnd(p.x, p.y)
        }
        if (recorded) { recorded = false; changed() }
    }

    private fun onEmptyTap(sxp: Float, syp: Float, px: Float, py: Float) {
        val now = System.currentTimeMillis()
        if (now - lastEmptyTapTime < 350 && hypot(sxp - lastEmptyTapX, syp - lastEmptyTapY) < 40 * dp) {
            // ダブルタップ：その場所に図形を置く
            lastEmptyTapTime = 0
            createBoxAt(px, py, false)
            return
        }
        lastEmptyTapTime = now; lastEmptyTapX = sxp; lastEmptyTapY = syp
        clearSelection()
    }

    private fun newBox(cx: Float, cy: Float, note: Boolean, like: Box? = null): Box {
        val w = like?.w ?: if (note) NOTE_SIZE else DEFAULT_W
        val h = like?.h ?: if (note) NOTE_SIZE else DEFAULT_H
        return Box(
            board.newId(), snapV(cx - w / 2), snapV(cy - h / 2), w, h,
            shape = like?.shape ?: if (note) Shape.NOTE else Shape.RECT,
            color = like?.color ?: if (note) renderer.palette.noteDefault else 0,
            textSize = like?.textSize ?: 1,
        )
    }

    private fun createBoxAt(px: Float, py: Float, note: Boolean) {
        history.record()
        val b = newBox(px, py, note)
        board.boxes += b
        select(b)
        buzz()
        changed()
        onEditText(b)
    }

    private fun createDrawnBox() {
        val s = draftStart; val en = draftEnd
        if (s == null || en == null) return
        val note = tool == Tool.NOTE
        val dragW = abs(en.x - s.x) * scale; val dragH = abs(en.y - s.y) * scale
        if (dragW < 24 * dp && dragH < 24 * dp) {
            // タップだけなら標準サイズで、指の位置を中心に置く
            onShapeCreated()
            createBoxAt(s.x, s.y, note)
            return
        }
        history.record()
        val l = snapV(min(s.x, en.x)); val t = snapV(min(s.y, en.y))
        val b = newBox(0f, 0f, note).apply {
            x = l; y = t
            w = max(snapV(max(s.x, en.x)) - l, MIN_SIZE)
            h = max(snapV(max(s.y, en.y)) - t, MIN_SIZE)
        }
        board.boxes += b
        select(b)
        buzz()
        changed()
        onShapeCreated()
        onEditText(b)
    }

    private fun createLine(px: Float, py: Float) {
        val s = draftStart ?: return
        val from = draftFromBox
        val to = hitBox(px, py)
        val lenOnScreen = hypot(px - s.x, py - s.y) * scale
        // 短すぎる線や、同じ図形の中だけの線は作らない
        if (lenOnScreen < 16 * dp) return
        if (from != null && to === from) return
        history.record()
        val l = Line(board.newId(), from?.id, to?.id, s.x, s.y, px, py)
        board.lines += l
        select(null, l)
        buzz()
        changed()
        onShapeCreated()
    }

    /** 「＋」から：タップなら隣に図形を追加、ドラッグなら離した所の図形とつなぐ（なければ作る） */
    private fun finishConnect(px: Float, py: Float) {
        val from = draftFromBox ?: return
        if (!dragged) {
            history.record()
            val (dx, dy) = when (connectDir) {
                0 -> from.w + GAP to 0f
                1 -> 0f to from.h + GAP
                2 -> -(from.w + GAP) to 0f
                else -> 0f to -(from.h + GAP)
            }
            var nb = newBox(from.cx + dx, from.cy + dy, false, like = from)
            // 置く場所がふさがっていたら、少しずつずらす
            var tries = 0
            while (tries < 8 && board.boxes.any { overlaps(it, nb) }) {
                val step = if (connectDir % 2 == 0) from.h + GRID * 2 else from.w + GRID * 2
                nb = if (connectDir % 2 == 0) nb.copy(y = nb.y + step) else nb.copy(x = nb.x + step)
                tries++
            }
            nb.text = ""
            board.boxes += nb
            board.lines += Line(board.newId(), from.id, nb.id, arrow = 1)
            select(nb)
            ensureVisible(nb)
            buzz()
            changed()
            onEditText(nb)
            return
        }
        history.record()
        val target = hitBox(px, py, except = from)
        val to = target ?: newBox(px, py, false, like = from).also { it.text = ""; board.boxes += it }
        board.lines += Line(board.newId(), from.id, to.id, arrow = 1)
        select(to)
        buzz()
        changed()
        if (target == null) onEditText(to)
    }

    private fun overlaps(a: Box, b: Box) =
        a.x < b.x + b.w && b.x < a.x + a.w && a.y < b.y + b.h && b.y < a.y + a.h

    private fun finishLineEnd(px: Float, py: Float) {
        if (!recorded) return
        attachEnd(px, py)
        changed()
    }

    /** 動かした線の端を、離した所の図形につなぐ（なければその点のまま） */
    private fun attachEnd(px: Float, py: Float) {
        val l = selectedLine ?: return
        val other = if (draggingEnd == 1) board.box(l.toBox) else board.box(l.fromBox)
        val target = hitBox(px, py, except = other)
        if (draggingEnd == 1) { l.fromBox = target?.id; l.x1 = px; l.y1 = py }
        else { l.toBox = target?.id; l.x2 = px; l.y2 = py }
        if (target != null) buzz()
    }

    // ================= 描画 =================
    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(renderer.bgColor)
        drawGrid(canvas)

        canvas.save()
        canvas.translate(tx, ty)
        canvas.scale(scale, scale)
        renderer.draw(canvas, board, scale, selectedBox, selectedLine, showHints = true)
        drawDraft(canvas)
        canvas.restore()

        drawHandles(canvas)

        if (board.isEmpty && draftStart == null) {
            val cy = (height - bottomInset) / 2f
            canvas.drawText("下の「図形」か「付箋」を選んで置けます", width / 2f, cy - 12 * dp, emptyPaint)
            canvas.drawText("何もない所をダブルタップしても置けます", width / 2f, cy + 14 * dp, emptyPaint)
            canvas.drawText("2本指でスクロール・ズーム", width / 2f, cy + 40 * dp, emptyPaint)
        }
    }

    private fun drawDraft(canvas: Canvas) {
        val s = draftStart; val en = draftEnd
        draftPaint.strokeWidth = 2 * dp / scale
        targetPaint.strokeWidth = 3 * dp / scale
        when (mode) {
            Mode.DRAW_BOX -> if (s != null && en != null) {
                canvas.drawRect(min(s.x, en.x), min(s.y, en.y), max(s.x, en.x), max(s.y, en.y), draftPaint)
            }
            Mode.DRAW_LINE, Mode.CONNECT -> if (s != null && en != null && (mode == Mode.DRAW_LINE || dragged)) {
                val from = draftFromBox
                val target = hitBox(en.x, en.y, except = from)
                if (target != null) highlight(canvas, target)
                val a = if (from != null) renderer.edgePoint(from, en.x, en.y) else s
                canvas.drawLine(a.x, a.y, en.x, en.y, draftPaint)
            }
            Mode.LINE_END -> if (recorded && en != null) {
                val l = selectedLine
                val other = if (l == null) null else if (draggingEnd == 1) board.box(l.toBox) else board.box(l.fromBox)
                hitBox(en.x, en.y, except = other)?.let { highlight(canvas, it) }
            }
            else -> {}
        }
    }

    private fun highlight(canvas: Canvas, b: Box) {
        tmpRect.set(b.x, b.y, b.x + b.w, b.y + b.h)
        tmpRect.inset(-4 / scale, -4 / scale)
        canvas.drawRoundRect(tmpRect, 10f, 10f, targetPaint)
    }

    /** 白い丸に色の縁どり（つまみ） */
    private fun knob(canvas: Canvas, x: Float, y: Float, r: Float) {
        canvas.drawCircle(x, y + 1 * dp, r + 1 * dp, handleShadow)
        canvas.drawCircle(x, y, r, handleFill)
        canvas.drawCircle(x, y, r, handleRing)
    }

    private fun drawHandles(canvas: Canvas) {
        if (!showHandles()) return
        selectedBox?.let { b ->
            val rh = resizeHandle(b)
            knob(canvas, rh.x, rh.y, 7 * dp)
            if (mode != Mode.CONNECT) {
                val r = 4 * dp
                plusHandles(b).forEach { p ->
                    knob(canvas, p.x, p.y, 10 * dp)
                    canvas.drawLine(p.x - r, p.y, p.x + r, p.y, plusPaint)
                    canvas.drawLine(p.x, p.y - r, p.x, p.y + r, plusPaint)
                }
            }
        }
        selectedLine?.let { l ->
            if (mode == Mode.LINE_END) return
            val (a, b) = renderer.endpoints(board, l)
            for (p in listOf(a, b)) knob(canvas, sx(p.x), sy(p.y), 6.5f * dp)
        }
    }

    private fun drawGrid(canvas: Canvas) {
        var step = GRID * 2
        while (step * scale < 18 * dp) step *= 2
        val r = max(1.1f * dp, 1f)
        val startX = floor(wx(0f) / step) * step
        val startY = floor(wy(0f) / step) * step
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
}
