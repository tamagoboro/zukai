package com.tamagoboro.zukai

import org.json.JSONArray
import org.json.JSONObject

/** 図形の種類 */
enum class Shape(val label: String) {
    RECT("四角"), ROUND("角丸"), ELLIPSE("楕円"), DIAMOND("ひし形"), NOTE("付箋");

    fun next() = entries[(ordinal + 1) % entries.size]
}

/** 図形（座標はすべて「ボード上の座標」） */
data class Box(
    val id: Long,
    var x: Float,
    var y: Float,
    var w: Float,
    var h: Float,
    var text: String = "",
    var shape: Shape = Shape.RECT,
    var color: Int = 0,
    var textSize: Int = 1,
) {
    val cx get() = x + w / 2
    val cy get() = y + h / 2
}

/** 線。端が図形につながっていれば fromBox / toBox にIDが入り、図形を動かすと線もついてくる */
data class Line(
    val id: Long,
    var fromBox: Long? = null,
    var toBox: Long? = null,
    var x1: Float = 0f,
    var y1: Float = 0f,
    var x2: Float = 0f,
    var y2: Float = 0f,
    /** 0=矢印なし 1=終点に矢印 2=両端に矢印 */
    var arrow: Int = 1,
    var dashed: Boolean = false,
    var color: Int = 0,
    var label: String = "",
)

class Board {
    var name = "無題の図"
    val boxes = mutableListOf<Box>()
    val lines = mutableListOf<Line>()
    private var nextId = 1L

    /** 最後に見ていた位置（画面の中心のボード座標と倍率） */
    var viewCx: Float? = null
    var viewCy: Float? = null
    var viewScale: Float? = null

    fun newId() = nextId++

    fun box(id: Long?) = if (id == null) null else boxes.firstOrNull { it.id == id }

    /** 図形を消すと、そこにつながった線も消す */
    fun removeBox(b: Box) {
        boxes.remove(b)
        lines.removeAll { it.fromBox == b.id || it.toBox == b.id }
    }

    val isEmpty get() = boxes.isEmpty() && lines.isEmpty()

    // ---- 中身（図形と線）だけのJSON。元に戻す用 ----
    fun contentJson(): JSONObject {
        val o = JSONObject()
        o.put("nextId", nextId)
        o.put("boxes", JSONArray().apply {
            boxes.forEach { b ->
                put(JSONObject().apply {
                    put("id", b.id); put("x", b.x.toDouble()); put("y", b.y.toDouble())
                    put("w", b.w.toDouble()); put("h", b.h.toDouble()); put("text", b.text)
                    put("shape", b.shape.name); put("color", b.color); put("ts", b.textSize)
                })
            }
        })
        o.put("lines", JSONArray().apply {
            lines.forEach { l ->
                put(JSONObject().apply {
                    put("id", l.id)
                    l.fromBox?.let { put("from", it) }
                    l.toBox?.let { put("to", it) }
                    put("x1", l.x1.toDouble()); put("y1", l.y1.toDouble())
                    put("x2", l.x2.toDouble()); put("y2", l.y2.toDouble())
                    put("arrow", l.arrow); put("dashed", l.dashed); put("color", l.color)
                    put("label", l.label)
                })
            }
        })
        return o
    }

    fun loadContent(o: JSONObject) {
        boxes.clear(); lines.clear()
        val ba = o.optJSONArray("boxes") ?: JSONArray()
        for (i in 0 until ba.length()) {
            val b = ba.getJSONObject(i)
            boxes += Box(
                b.getLong("id"),
                b.getDouble("x").toFloat(), b.getDouble("y").toFloat(),
                b.getDouble("w").toFloat(), b.getDouble("h").toFloat(),
                b.optString("text", ""),
                runCatching { Shape.valueOf(b.optString("shape", "RECT")) }.getOrDefault(Shape.RECT),
                b.optInt("color", 0),
                b.optInt("ts", 1),
            )
        }
        val la = o.optJSONArray("lines") ?: JSONArray()
        for (i in 0 until la.length()) {
            val l = la.getJSONObject(i)
            lines += Line(
                l.getLong("id"),
                if (l.has("from")) l.getLong("from") else null,
                if (l.has("to")) l.getLong("to") else null,
                l.getDouble("x1").toFloat(), l.getDouble("y1").toFloat(),
                l.getDouble("x2").toFloat(), l.getDouble("y2").toFloat(),
                l.optInt("arrow", 1), l.optBoolean("dashed", false), l.optInt("color", 0),
                l.optString("label", ""),
            )
        }
        val maxId = (boxes.map { it.id } + lines.map { it.id }).maxOrNull() ?: 0L
        nextId = maxOf(o.optLong("nextId", 1L), maxId + 1)
    }

    // ---- ファイル保存用（名前・表示位置つき） ----
    fun toJson(): String {
        val o = contentJson()
        o.put("v", 2)
        o.put("name", name)
        if (viewScale != null) {
            o.put("vx", viewCx!!.toDouble()); o.put("vy", viewCy!!.toDouble()); o.put("vs", viewScale!!.toDouble())
        }
        return o.toString()
    }

    fun loadJson(s: String) {
        val o = JSONObject(s)
        loadContent(o)
        name = o.optString("name", "無題の図").ifBlank { "無題の図" }
        if (o.has("vs")) {
            viewCx = o.getDouble("vx").toFloat(); viewCy = o.getDouble("vy").toFloat()
            viewScale = o.getDouble("vs").toFloat()
        } else {
            viewCx = null; viewCy = null; viewScale = null
        }
    }
}

/** 元に戻す / やり直し。変更する直前の中身をJSONで丸ごと覚えておく単純な方式 */
class History(private val board: Board, private val limit: Int = 200) {
    private val undo = ArrayDeque<String>()
    private val redo = ArrayDeque<String>()

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    /** 変更する前に呼ぶ */
    fun record() {
        undo.addLast(board.contentJson().toString())
        if (undo.size > limit) undo.removeFirst()
        redo.clear()
    }

    fun undo(): Boolean {
        val s = undo.removeLastOrNull() ?: return false
        redo.addLast(board.contentJson().toString())
        board.loadContent(JSONObject(s))
        return true
    }

    fun redo(): Boolean {
        val s = redo.removeLastOrNull() ?: return false
        undo.addLast(board.contentJson().toString())
        board.loadContent(JSONObject(s))
        return true
    }
}
