package com.tamagoboro.zukai

import org.json.JSONArray
import org.json.JSONObject

/** 四角（座標はすべて「ボード上の座標」） */
data class Box(
    val id: Long,
    var x: Float,
    var y: Float,
    var w: Float,
    var h: Float,
    var text: String = "",
) {
    val cx get() = x + w / 2
    val cy get() = y + h / 2
    fun contains(px: Float, py: Float) = px >= x && px <= x + w && py >= y && py <= y + h
}

/** 線。端が四角につながっていれば fromBox / toBox にそのIDが入り、四角を動かすと線もついてくる */
data class Line(
    val id: Long,
    var fromBox: Long? = null,
    var toBox: Long? = null,
    var x1: Float = 0f,
    var y1: Float = 0f,
    var x2: Float = 0f,
    var y2: Float = 0f,
)

class Board {
    val boxes = mutableListOf<Box>()
    val lines = mutableListOf<Line>()
    private var nextId = 1L

    fun newId() = nextId++

    fun box(id: Long?) = if (id == null) null else boxes.firstOrNull { it.id == id }

    /** 四角を消すと、そこにつながった線も消す */
    fun removeBox(b: Box) {
        boxes.remove(b)
        lines.removeAll { it.fromBox == b.id || it.toBox == b.id }
    }

    fun toJson(): String {
        val o = JSONObject()
        o.put("v", 1)
        o.put("nextId", nextId)
        o.put("boxes", JSONArray().apply {
            boxes.forEach { b ->
                put(JSONObject().apply {
                    put("id", b.id); put("x", b.x.toDouble()); put("y", b.y.toDouble())
                    put("w", b.w.toDouble()); put("h", b.h.toDouble()); put("text", b.text)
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
                })
            }
        })
        return o.toString()
    }

    fun loadJson(s: String) {
        val o = JSONObject(s)
        boxes.clear(); lines.clear()
        val ba = o.optJSONArray("boxes") ?: JSONArray()
        for (i in 0 until ba.length()) {
            val b = ba.getJSONObject(i)
            boxes += Box(
                b.getLong("id"),
                b.getDouble("x").toFloat(), b.getDouble("y").toFloat(),
                b.getDouble("w").toFloat(), b.getDouble("h").toFloat(),
                b.optString("text", ""),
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
            )
        }
        val maxId = (boxes.map { it.id } + lines.map { it.id }).maxOrNull() ?: 0L
        nextId = maxOf(o.optLong("nextId", 1L), maxId + 1)
    }
}

/** 元に戻す / やり直し。変更する直前の状態をJSONで丸ごと保存する単純な方式 */
class History(private val board: Board, private val limit: Int = 100) {
    private val undo = ArrayDeque<String>()
    private val redo = ArrayDeque<String>()

    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    /** 変更する前に呼ぶ */
    fun record() {
        undo.addLast(board.toJson())
        if (undo.size > limit) undo.removeFirst()
        redo.clear()
    }

    /** record() したけど結局何も変わらなかったとき用 */
    fun dropLast() {
        if (undo.isNotEmpty()) undo.removeLast()
    }

    fun undo(): Boolean {
        val s = undo.removeLastOrNull() ?: return false
        redo.addLast(board.toJson())
        board.loadJson(s)
        return true
    }

    fun redo(): Boolean {
        val s = redo.removeLastOrNull() ?: return false
        undo.addLast(board.toJson())
        board.loadJson(s)
        return true
    }
}
