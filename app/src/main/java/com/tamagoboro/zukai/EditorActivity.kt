package com.tamagoboro.zukai

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

class EditorActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_ID = "id"
        fun start(c: Context, id: String) {
            c.startActivity(Intent(c, EditorActivity::class.java).putExtra(EXTRA_ID, id))
        }
    }

    private lateinit var boardId: String
    private lateinit var board: Board
    private lateinit var history: History
    private lateinit var view: DiagramView
    private lateinit var tools: MaterialButtonToggleGroup
    private lateinit var undoBtn: MaterialButton
    private lateinit var redoBtn: MaterialButton
    private lateinit var zoomBtn: MaterialButton
    private lateinit var titleView: TextView
    private lateinit var propsScroll: HorizontalScrollView
    private lateinit var props: LinearLayout

    private val prefs by lazy { getSharedPreferences("settings", MODE_PRIVATE) }
    private val dp by lazy { resources.displayMetrics.density }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        boardId = intent.getStringExtra(EXTRA_ID) ?: run { finish(); return }
        board = try {
            BoardStore.load(this, boardId)
        } catch (e: Exception) {
            CrashReport.save(this, "図の読み込み", e)
            Toast.makeText(this, "図を読み込めませんでした", Toast.LENGTH_LONG).show()
            finish(); return
        }
        history = History(board)
        setContentView(R.layout.activity_editor)

        view = findViewById(R.id.diagram)
        tools = findViewById(R.id.tools)
        undoBtn = findViewById(R.id.btn_undo)
        redoBtn = findViewById(R.id.btn_redo)
        zoomBtn = findViewById(R.id.btn_zoom)
        titleView = findViewById(R.id.title)
        propsScroll = findViewById(R.id.props_scroll)
        props = findViewById(R.id.props)

        view.board = board
        view.history = history
        view.snap = prefs.getBoolean("snap", true)
        view.onChanged = { save(); updateButtons() }
        view.onSelectionChanged = { buildProps(); updateButtons() }
        view.onShapeCreated = { tools.check(R.id.tool_select) }
        view.onEditText = { editBoxText(it) }
        view.onEditLabel = { editLineLabel(it) }
        view.onZoomChanged = { zoomBtn.text = "${(it * 100).roundToInt()}%" }

        tools.check(R.id.tool_select)
        tools.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            view.tool = when (id) {
                R.id.tool_shape -> Tool.SHAPE
                R.id.tool_note -> Tool.NOTE
                R.id.tool_line -> Tool.LINE
                else -> Tool.SELECT
            }
            if (view.tool != Tool.SELECT) view.clearSelection()
        }

        titleView.text = board.name
        titleView.setOnClickListener { rename() }
        findViewById<View>(R.id.btn_back).setOnClickListener { finish() }
        undoBtn.setOnClickListener {
            if (history.undo()) { view.refreshAfterReload(); save(); updateButtons() }
        }
        redoBtn.setOnClickListener {
            if (history.redo()) { view.refreshAfterReload(); save(); updateButtons() }
        }
        zoomBtn.setOnClickListener { v ->
            PopupMenu(this, v).apply {
                menu.add(0, 1, 0, "全体を表示")
                menu.add(0, 2, 1, "100%にする")
                setOnMenuItemClickListener {
                    if (it.itemId == 1) view.fitAll() else view.resetZoom()
                    true
                }
            }.show()
        }
        findViewById<View>(R.id.btn_menu).setOnClickListener { showMenu(it) }

        updateButtons()
        if (!prefs.getBoolean("help_shown", false)) {
            prefs.edit().putBoolean("help_shown", true).apply()
            showHelp()
        }
    }

    override fun onPause() {
        super.onPause()
        if (::view.isInitialized) {
            view.storeViewport()
            save()
        }
    }

    private fun save() {
        try {
            BoardStore.save(this, boardId, board)
        } catch (e: Exception) {
            CrashReport.save(this, "図の保存", e)
            Toast.makeText(this, "保存できませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateButtons() {
        undoBtn.isEnabled = history.canUndo
        redoBtn.isEnabled = history.canRedo
        undoBtn.alpha = if (history.canUndo) 1f else 0.35f
        redoBtn.alpha = if (history.canRedo) 1f else 0.35f
    }

    // ================= 選んだものの設定バー =================

    private fun buildProps() {
        props.removeAllViews()
        val b = view.selectedBox
        val l = view.selectedLine
        if (b == null && l == null) {
            propsScroll.visibility = View.GONE
            return
        }
        propsScroll.visibility = View.VISIBLE
        val pal = view.renderer.palette

        if (b != null) {
            chip("文字") { editBoxText(b) }
            chip("形：${b.shape.label}") { anchor ->
                PopupMenu(this, anchor).apply {
                    Shape.entries.forEachIndexed { i, s -> menu.add(0, i, i, s.label) }
                    setOnMenuItemClickListener { item ->
                        val s = Shape.entries[item.itemId]
                        view.editSelected {
                            if (s == Shape.NOTE && b.shape != Shape.NOTE && b.color == 0) b.color = pal.noteDefault
                            b.shape = s
                        }
                        true
                    }
                }.show()
            }
            divider()
            pal.boxFills.forEachIndexed { i, c ->
                swatch(c, pal.boxStroke(i), b.color == i) { view.editSelected { b.color = i } }
            }
            divider()
            chip("A−", enabled = b.textSize > 0) { view.editSelected { b.textSize-- } }
            chip("A＋", enabled = b.textSize < BoardRenderer.TEXT_SIZES.lastIndex) { view.editSelected { b.textSize++ } }
            divider()
            chip("複製") { view.duplicateSelection() }
            chip("削除") { view.deleteSelection() }
        } else if (l != null) {
            chip("ラベル") { editLineLabel(l) }
            val arrowName = when (l.arrow) { 0 -> "―"; 1 -> "→"; else -> "↔" }
            chip("矢印：$arrowName") { view.editSelected { l.arrow = (l.arrow + 1) % 3 } }
            chip(if (l.dashed) "点線" else "実線") { view.editSelected { l.dashed = !l.dashed } }
            chip("⇄ 向き") {
                view.editSelected {
                    val f = l.fromBox; l.fromBox = l.toBox; l.toBox = f
                    val x = l.x1; val y = l.y1
                    l.x1 = l.x2; l.y1 = l.y2; l.x2 = x; l.y2 = y
                }
            }
            divider()
            pal.lineColors.forEachIndexed { i, c ->
                swatch(c, c, l.color == i) { view.editSelected { l.color = i } }
            }
            divider()
            chip("削除") { view.deleteSelection() }
        }
    }

    private fun chip(text: String, enabled: Boolean = true, onClick: (View) -> Unit) {
        val btn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text
            isAllCaps = false
            textSize = 13f
            minWidth = 0
            minimumWidth = 0
            insetTop = 0; insetBottom = 0
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            isEnabled = enabled
            setOnClickListener { onClick(it) }
        }
        props.addView(btn, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (38 * dp).toInt()).apply {
            marginEnd = (6 * dp).toInt()
        })
    }

    private fun swatch(fill: Int, ring: Int, selected: Boolean, onClick: () -> Unit) {
        val size = (30 * dp).toInt()
        val v = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                setStroke(((if (selected) 3f else 1.5f) * dp).toInt().coerceAtLeast(1), if (selected) view.renderer.accent else ring)
            }
            contentDescription = "色"
            setOnClickListener { onClick() }
        }
        props.addView(v, LinearLayout.LayoutParams(size, size).apply { marginEnd = (6 * dp).toInt() })
    }

    private fun divider() {
        val v = View(this).apply { setBackgroundColor(0x33888888) }
        props.addView(v, LinearLayout.LayoutParams((1 * dp).toInt().coerceAtLeast(1), (26 * dp).toInt()).apply {
            marginStart = (4 * dp).toInt(); marginEnd = (10 * dp).toInt()
            gravity = Gravity.CENTER_VERTICAL
        })
    }

    // ================= 文字の入力 =================

    private fun textDialog(title: String, initial: String, hint: String, multiLine: Boolean, onOk: (String) -> Unit) {
        val pad = (20 * dp).toInt()
        val input = EditText(this).apply {
            setText(initial)
            setSelection(text.length)
            this.hint = hint
            inputType = if (multiLine) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            else InputType.TYPE_CLASS_TEXT
            maxLines = 8
        }
        val wrap = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("OK") { _, _ -> onOk(input.text.toString().trimEnd()) }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun editBoxText(box: Box) {
        textDialog("文字", box.text, "図形に書く文字（改行できます）", true) { t ->
            if (t != box.text) {
                history.record()
                box.text = t
                view.changed()
            }
        }
    }

    private fun editLineLabel(line: Line) {
        textDialog("線のラベル", line.label, "例：はい / いいえ", false) { t ->
            if (t != line.label) {
                history.record()
                line.label = t.replace("\n", " ")
                view.changed()
            }
        }
    }

    private fun rename() {
        textDialog("図の名前", board.name, "名前", false) { t ->
            board.name = t.ifBlank { "無題の図" }
            titleView.text = board.name
            save()
        }
    }

    // ================= メニュー =================

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "画像で送る")
            menu.add(0, 2, 1, "画像を保存")
            menu.add(0, 3, 2, "名前を変更")
            menu.add(0, 4, 3, "グリッドにそろえる").apply {
                isCheckable = true
                isChecked = view.snap
            }
            menu.add(0, 5, 4, "全部消す")
            menu.add(0, 6, 5, "使い方")
            setOnMenuItemClickListener {
                when (it.itemId) {
                    1 -> exportImage(share = true)
                    2 -> exportImage(share = false)
                    3 -> rename()
                    4 -> {
                        view.snap = !view.snap
                        prefs.edit().putBoolean("snap", view.snap).apply()
                        Toast.makeText(this@EditorActivity, if (view.snap) "グリッドにそろえます" else "自由に動かせます", Toast.LENGTH_SHORT).show()
                    }
                    5 -> clearAll()
                    6 -> showHelp()
                }
                true
            }
        }.show()
    }

    private fun exportImage(share: Boolean) {
        val bmp = try {
            view.renderer.renderImage(board)
        } catch (e: OutOfMemoryError) {
            Toast.makeText(this, "図が大きすぎて画像にできませんでした", Toast.LENGTH_LONG).show()
            return
        }
        if (bmp == null) {
            Toast.makeText(this, "まだ何も描かれていません", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            if (share) {
                ImageExport.share(this, bmp, board.name)
            } else if (ImageExport.saveToGallery(this, bmp, board.name)) {
                Toast.makeText(this, "「ピクチャ/Zukai」に保存しました", Toast.LENGTH_SHORT).show()
            } else {
                // 古いAndroidでは保存の代わりに共有シートで
                ImageExport.share(this, bmp, board.name)
            }
        } catch (e: Exception) {
            CrashReport.save(this, "画像の書き出し", e)
            Toast.makeText(this, "書き出せませんでした", Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearAll() {
        if (board.isEmpty) return
        MaterialAlertDialogBuilder(this)
            .setTitle("全部消しますか？")
            .setMessage("「戻す」で元に戻せます。")
            .setPositiveButton("消す") { _, _ ->
                history.record()
                board.boxes.clear(); board.lines.clear()
                view.clearSelection()
                view.changed()
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun showHelp() {
        MaterialAlertDialogBuilder(this)
            .setTitle("使い方")
            .setMessage(
                "■ 置く\n" +
                    "・「図形」「付箋」：タップで置く／ドラッグで大きさを決めて置く\n" +
                    "・何もない所をダブルタップしても置けます\n\n" +
                    "■ つなぐ\n" +
                    "・図形を選ぶと周りに「＋」が出ます。タップで隣につながった図形を追加、ドラッグで好きな図形へ線を引けます\n" +
                    "・「線」の道具でも、図形から図形へなぞるとつながります\n" +
                    "・線を選ぶと両端の丸をドラッグしてつなぎ替えられます\n\n" +
                    "■ 編集\n" +
                    "・選んだ図形をもう一度タップで文字、線ならラベルを編集\n" +
                    "・右下の丸で大きさ変更\n" +
                    "・下のバーで形・色・文字の大きさ・矢印・点線を変更\n\n" +
                    "■ 見る\n" +
                    "・2本指でスクロールとズーム（選択中は1本指でもスクロール）\n" +
                    "・上の「%」で全体表示・100%表示",
            )
            .setPositiveButton("OK", null)
            .show()
    }
}
