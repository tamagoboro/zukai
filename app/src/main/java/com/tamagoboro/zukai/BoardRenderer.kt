package com.tamagoboro.zukai

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** 色の一覧（ライト / ダークで変える） */
class Palette(context: Context) {
    private val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

    private fun c(vararg hex: Long) = hex.map { it.toInt() }

    val boxFills = if (!night) c(
        0xFFFFFFFF, 0xFFFFF1A8, 0xFFFFD8B0, 0xFFFFC9D2, 0xFFC8EFCF, 0xFFC6DFFF, 0xFFDCCCFF, 0xFFE3E4E8,
    ) else c(
        0xFF24262C, 0xFF4A4222, 0xFF4D3520, 0xFF4D2A33, 0xFF23402A, 0xFF22364F, 0xFF37304F, 0xFF33353C,
    )
    val boxStrokes = if (!night) c(
        0xFF8A8C96, 0xFFC9A800, 0xFFE08A3C, 0xFFE0607A, 0xFF4CAF63, 0xFF4A8FE0, 0xFF8E6BE0, 0xFF9A9CA6,
    ) else c(
        0xFF6C6F7A, 0xFFB8A040, 0xFFC07838, 0xFFC05A70, 0xFF4C9A60, 0xFF4A80C8, 0xFF8A70C8, 0xFF7C7F8A,
    )
    val lineColors = if (!night) c(
        0xFF55575F, 0xFFE0453A, 0xFF2F7BE0, 0xFF2E9E4F, 0xFFE08A1F, 0xFF8E5BE0,
    ) else c(
        0xFFB8BAC4, 0xFFFF7A70, 0xFF6FA8FF, 0xFF6FCF8A, 0xFFFFB060, 0xFFB490FF,
    )

    /** 付箋をはじめて置くときの色（黄色） */
    val noteDefault = 1

    fun boxFill(i: Int) = boxFills[i.coerceIn(0, boxFills.lastIndex)]
    fun boxStroke(i: Int) = boxStrokes[i.coerceIn(0, boxStrokes.lastIndex)]
    fun lineColor(i: Int) = lineColors[i.coerceIn(0, lineColors.lastIndex)]
}

/**
 * ボードの中身を Canvas に描く係。画面表示と画像書き出し・サムネイルの両方で使う。
 * draw() を呼ぶ前に、Canvas はボード座標で描ける状態（translate・scale済み）にしておく。
 */
class BoardRenderer(private val context: Context) {
    val palette = Palette(context)
    private val density = context.resources.displayMetrics.density

    private fun color(id: Int) = ContextCompat.getColor(context, id)

    val bgColor = color(R.color.canvas_bg)
    val accent = color(R.color.brand)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.5f }
    // ぼかした影（Android 9以降。古い端末は影なし）
    private val softShadow = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.shadow)
        maskFilter = BlurMaskFilter(6f, BlurMaskFilter.Blur.NORMAL)
    }
    private val noteShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x30000000
        maskFilter = BlurMaskFilter(9f, BlurMaskFilter.Blur.NORMAL)
    }
    private val selStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = accent }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 2.5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val dash = DashPathEffect(floatArrayOf(12f, 9f), 0f)
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textColor = color(R.color.box_text)
    private val hintColor = color(R.color.box_hint)
    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f; color = textColor }
    private val labelStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1f }

    private val tmpRect = RectF()
    private val tmpPath = Path()
    private val layoutCache = HashMap<Long, Pair<String, StaticLayout>>()
    private val textPaints = HashMap<String, TextPaint>()

    companion object {
        val TEXT_SIZES = floatArrayOf(12f, 16f, 22f, 32f)
        const val CORNER = 10f
    }

    fun clearCache() = layoutCache.clear()

    // ================= 形と線の位置 =================

    /** 図形の中心から target へ向かう線が、図形のふちと交わる点 */
    fun edgePoint(b: Box, targetX: Float, targetY: Float): PointF {
        val dx = targetX - b.cx; val dy = targetY - b.cy
        if (dx == 0f && dy == 0f) return PointF(b.cx, b.cy)
        val a = b.w / 2; val h = b.h / 2
        val t = when (b.shape) {
            Shape.ELLIPSE -> 1f / sqrt((dx / a) * (dx / a) + (dy / h) * (dy / h))
            Shape.DIAMOND -> 1f / (abs(dx) / a + abs(dy) / h)
            else -> {
                val tX = if (dx == 0f) Float.MAX_VALUE else a / abs(dx)
                val tY = if (dy == 0f) Float.MAX_VALUE else h / abs(dy)
                min(tX, tY)
            }
        }
        return PointF(b.cx + dx * t, b.cy + dy * t)
    }

    fun endpoints(board: Board, l: Line): Pair<PointF, PointF> {
        val fb = board.box(l.fromBox); val tb = board.box(l.toBox)
        val aRaw = if (fb != null) PointF(fb.cx, fb.cy) else PointF(l.x1, l.y1)
        val bRaw = if (tb != null) PointF(tb.cx, tb.cy) else PointF(l.x2, l.y2)
        val a = if (fb != null) edgePoint(fb, bRaw.x, bRaw.y) else aRaw
        val b = if (tb != null) edgePoint(tb, aRaw.x, aRaw.y) else bRaw
        return a to b
    }

    /** 全体を囲む四角。何もなければ null */
    fun bounds(board: Board): RectF? {
        if (board.isEmpty) return null
        val r = RectF(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        fun add(x: Float, y: Float) {
            r.left = min(r.left, x); r.top = min(r.top, y); r.right = max(r.right, x); r.bottom = max(r.bottom, y)
        }
        board.boxes.forEach { add(it.x, it.y); add(it.x + it.w, it.y + it.h) }
        board.lines.forEach { l ->
            val (a, b) = endpoints(board, l)
            add(a.x, a.y); add(b.x, b.y)
            if (l.label.isNotEmpty()) {
                val mx = (a.x + b.x) / 2; val my = (a.y + b.y) / 2
                val w = labelPaint.measureText(l.label) / 2 + 8
                add(mx - w, my - 14); add(mx + w, my + 14)
            }
        }
        return r
    }

    // ================= 描画 =================

    /**
     * @param scale 今の表示倍率（選択の枠の太さを画面上で一定にするため）
     * @param showHints 空の図形に「タップで文字」を出すか
     */
    fun draw(
        canvas: Canvas,
        board: Board,
        scale: Float = 1f,
        selectedBox: Box? = null,
        selectedLine: Line? = null,
        showHints: Boolean = false,
    ) {
        board.lines.forEach { drawLine(canvas, board, it, it === selectedLine, scale) }
        board.boxes.forEach { drawBox(canvas, it, it === selectedBox, scale, showHints) }
    }

    private fun shapePath(b: Box, inset: Float = 0f): Path {
        tmpPath.reset()
        val l = b.x + inset; val t = b.y + inset; val r = b.x + b.w - inset; val bt = b.y + b.h - inset
        when (b.shape) {
            Shape.RECT -> { tmpRect.set(l, t, r, bt); tmpPath.addRoundRect(tmpRect, 8f, 8f, Path.Direction.CW) }
            Shape.ROUND -> {
                val rad = min(b.w, b.h) / 2
                tmpRect.set(l, t, r, bt); tmpPath.addRoundRect(tmpRect, rad, rad, Path.Direction.CW)
            }
            Shape.ELLIPSE -> { tmpRect.set(l, t, r, bt); tmpPath.addOval(tmpRect, Path.Direction.CW) }
            Shape.DIAMOND -> {
                tmpPath.moveTo(b.cx, t); tmpPath.lineTo(r, b.cy); tmpPath.lineTo(b.cx, bt); tmpPath.lineTo(l, b.cy)
                tmpPath.close()
            }
            Shape.NOTE -> { tmpRect.set(l, t, r, bt); tmpPath.addRoundRect(tmpRect, 4f, 4f, Path.Direction.CW) }
        }
        return tmpPath
    }

    /** 文字を置ける幅の割合（楕円・ひし形は内側が狭い） */
    private fun textWidthRatio(s: Shape) = when (s) {
        Shape.ELLIPSE -> 0.74f
        Shape.DIAMOND -> 0.56f
        else -> 1f
    }

    fun drawBox(canvas: Canvas, b: Box, selected: Boolean, scale: Float, showHints: Boolean) {
        if (softShadow) {
            canvas.save()
            if (b.shape == Shape.NOTE) {
                canvas.translate(1f, 5f); canvas.drawPath(shapePath(b), noteShadow)
            } else {
                canvas.translate(0f, 2f); canvas.drawPath(shapePath(b), shadow)
            }
            canvas.restore()
        }
        fill.color = palette.boxFill(b.color)
        canvas.drawPath(shapePath(b), fill)
        if (b.shape != Shape.NOTE) {
            stroke.color = palette.boxStroke(b.color)
            canvas.drawPath(shapePath(b), stroke)
        }
        if (selected) {
            selStroke.strokeWidth = max(3f, 2 * density / scale)
            if (b.shape == Shape.ELLIPSE || b.shape == Shape.DIAMOND) {
                // 形のふちと、つかめる範囲（外枠）の両方を見せる
                canvas.drawPath(shapePath(b), selStroke)
                selStroke.alpha = 90
                tmpRect.set(b.x, b.y, b.x + b.w, b.y + b.h)
                canvas.drawRect(tmpRect, selStroke)
                selStroke.alpha = 255
            } else {
                canvas.drawPath(shapePath(b), selStroke)
            }
        }
        drawBoxText(canvas, b, selected && showHints)
    }

    private fun paintFor(size: Int, hint: Boolean): TextPaint {
        val key = "$size|$hint"
        return textPaints.getOrPut(key) {
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = TEXT_SIZES[size.coerceIn(0, TEXT_SIZES.lastIndex)]
                color = if (hint) hintColor else textColor
                if (!hint && size >= 2) typeface = Typeface.DEFAULT_BOLD
            }
        }
    }

    private fun drawBoxText(canvas: Canvas, b: Box, showHint: Boolean) {
        val empty = b.text.isEmpty()
        if (empty && !showHint) return
        val pad = 8f
        val innerW = ((b.w - pad * 2) * textWidthRatio(b.shape)).toInt().coerceAtLeast(1)
        val text = if (empty) "タップで文字" else b.text
        val key = "$innerW|$empty|${b.textSize}|$text"
        val cached = layoutCache[b.id]
        val layout = if (cached != null && cached.first == key) cached.second else {
            StaticLayout.Builder.obtain(text, 0, text.length, paintFor(b.textSize, empty), innerW)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false)
                .build()
                .also { layoutCache[b.id] = key to it }
        }
        canvas.save()
        tmpRect.set(b.x, b.y, b.x + b.w, b.y + b.h)
        canvas.clipRect(tmpRect)
        val top = b.y + max(pad, (b.h - layout.height) / 2)
        canvas.translate(b.cx - innerW / 2f, top)
        layout.draw(canvas)
        canvas.restore()
    }

    fun drawLine(canvas: Canvas, board: Board, l: Line, selected: Boolean, scale: Float) {
        val (a, b) = endpoints(board, l)
        val col = if (selected) accent else palette.lineColor(l.color)
        linePaint.color = col
        linePaint.strokeWidth = if (selected) max(3.5f, 2.5f * density / scale) else 2.5f
        linePaint.pathEffect = if (l.dashed) dash else null
        arrowPaint.color = col

        val size = 14f
        // 矢印がある側は、線を矢印の根元までで止める（先がとがって見えるように）
        val ang = atan2(b.y - a.y, b.x - a.x)
        val endX = if (l.arrow >= 1) b.x - cos(ang) * size * 0.8f else b.x
        val endY = if (l.arrow >= 1) b.y - sin(ang) * size * 0.8f else b.y
        val stX = if (l.arrow == 2) a.x + cos(ang) * size * 0.8f else a.x
        val stY = if (l.arrow == 2) a.y + sin(ang) * size * 0.8f else a.y
        canvas.drawLine(stX, stY, endX, endY, linePaint)
        if (l.arrow >= 1) arrowHead(canvas, b.x, b.y, ang, size)
        if (l.arrow == 2) arrowHead(canvas, a.x, a.y, ang + Math.PI.toFloat(), size)

        if (l.label.isNotEmpty()) {
            val mx = (a.x + b.x) / 2; val my = (a.y + b.y) / 2
            val w = labelPaint.measureText(l.label)
            labelBg.color = palette.boxFill(0)
            labelStroke.color = col
            labelStroke.alpha = 110
            tmpRect.set(mx - w / 2 - 8, my - 12, mx + w / 2 + 8, my + 12)
            canvas.drawRoundRect(tmpRect, 12f, 12f, labelBg)
            canvas.drawRoundRect(tmpRect, 12f, 12f, labelStroke)
            labelPaint.color = if (selected) accent else textColor
            canvas.drawText(l.label, mx - w / 2, my + 4.5f, labelPaint)
        }
    }

    private fun arrowHead(canvas: Canvas, x: Float, y: Float, ang: Float, size: Float) {
        val spread = 0.42f
        tmpPath.reset()
        tmpPath.moveTo(x, y)
        tmpPath.lineTo(x - size * cos(ang - spread), y - size * sin(ang - spread))
        tmpPath.lineTo(x - size * cos(ang + spread), y - size * sin(ang + spread))
        tmpPath.close()
        canvas.drawPath(tmpPath, arrowPaint)
    }

    // ================= 画像にする =================

    /** 図全体を画像にする（書き出し用） */
    fun renderImage(board: Board, maxSide: Int = 3000, transparent: Boolean = false): Bitmap? {
        val r = bounds(board) ?: return null
        val pad = 40f
        r.inset(-pad, -pad)
        val s = min(2.5f, maxSide / max(r.width(), r.height()))
        val w = (r.width() * s).toInt().coerceAtLeast(1)
        val h = (r.height() * s).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(if (transparent) Color.TRANSPARENT else bgColor)
        c.scale(s, s)
        c.translate(-r.left, -r.top)
        draw(c, board)
        return bmp
    }

    /** 一覧に出す小さい画像 */
    fun renderThumb(board: Board, w: Int, h: Int): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bgColor)
        val r = bounds(board) ?: return bmp
        r.inset(-30f, -30f)
        val s = min(1.2f, min(w / r.width(), h / r.height()))
        c.translate(w / 2f, h / 2f)
        c.scale(s, s)
        c.translate(-r.centerX(), -r.centerY())
        draw(c, board)
        return bmp
    }
}
