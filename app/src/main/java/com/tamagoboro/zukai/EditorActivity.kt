package com.tamagoboro.zukai

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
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
    private lateinit var toolButtons: Map<Tool, MaterialButton>
    private lateinit var undoBtn: MaterialButton
    private lateinit var redoBtn: MaterialButton
    private lateinit var zoomBtn: MaterialButton
    private lateinit var titleView: TextView
    private lateinit var propsCard: MaterialCardView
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
        toolButtons = mapOf(
            Tool.SELECT to findViewById(R.id.tool_select),
            Tool.SHAPE to findViewById(R.id.tool_shape),
            Tool.NOTE to findViewById(R.id.tool_note),
            Tool.LINE to findViewById(R.id.tool_line),
        )
        undoBtn = findViewById(R.id.btn_undo)
        redoBtn = findViewById(R.id.btn_redo)
        zoomBtn = findViewById(R.id.btn_zoom)
        titleView = findViewById(R.id.title)
        propsCard = findViewById(R.id.props_card)
        props = findViewById(R.id.props)

        view.board = board
        view.history = history
        view.snap = prefs.getBoolean("snap", true)
        view.onChanged = { save(); updateButtons() }
        view.onSelectionChanged = { buildProps(); updateButtons() }
        view.onShapeCreated = { setTool(Tool.SELECT) }
        view.onEditText = { editBoxText(it) }
        view.onEditLabel = { editLineLabel(it) }
        view.onZoomChanged = { zoomBtn.text = "${(it * 100).roundToInt()}%" }

        toolButtons.forEach { (t, btn) -> btn.setOnClickListener { setTool(t) } }
        setTool(Tool.SELECT)
        // 下に浮かんでいるバーの分だけ、全体表示などで避ける
        findViewById<View>(R.id.bottom_overlay).addOnLayoutChangeListener { v, _, top, _, bottom, _, _, _, _ ->
            view.bottomInset = (bottom - top).toFloat()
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

    private fun setTool(t: Tool) {
        view.tool = t
        toolButtons.forEach { (k, btn) -> btn.isChecked = k == t }
        if (t != Tool.SELECT) view.clearSelection()
    }

    private fun updateButtons() {
        undoBtn.isEnabled = history.canUndo
        redoBtn.isEnabled = history.canRedo
    }

    // ================= 選んだものの設定バー =================

    private fun buildProps() {
        props.removeAllViews()
        val b = view.selectedBox
        val l = view.selectedLine
        if (b == null && l == null) {
            propsCard.visibility = View.GONE
            return
        }
        propsCard.visibility = View.VISIBLE
        val pal = view.renderer.palette

        if (b != null) {
            chip("文字", R.drawable.ic_text) { editBoxText(b) }
            chip(b.shape.label + " ▾") { anchor ->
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
            iconChip(R.drawable.ic_copy, "複製") { view.duplicateSelection() }
            iconChip(R.drawable.ic_delete, "削除") { view.deleteSelection() }
        } else if (l != null) {
            chip("ラベル", R.drawable.ic_text) { editLineLabel(l) }
            val arrowName = when (l.arrow) { 0 -> "―"; 1 -> "→"; else -> "↔" }
            chip("矢印：$arrowName") { view.editSelected { l.arrow = (l.arrow + 1) % 3 } }
            chip(if (l.dashed) "点線" else "実線") { view.editSelected { l.dashed = !l.dashed } }
            iconChip(R.drawable.ic_swap, "向きを反転") {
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
            iconChip(R.drawable.ic_delete, "削除") { view.deleteSelection() }
        }
    }

    private fun chip(text: String, icon: Int = 0, enabled: Boolean = true, onClick: (View) -> Unit) {
        val btn = layoutInflater.inflate(R.layout.prop_chip, props, false) as MaterialButton
        btn.text = text
        if (icon != 0) btn.setIconResource(icon)
        btn.isEnabled = enabled
        btn.setOnClickListener { onClick(it) }
        addProp(btn)
    }

    private fun iconChip(icon: Int, desc: String, onClick: (View) -> Unit) {
        val btn = layoutInflater.inflate(R.layout.prop_icon, props, false) as MaterialButton
        btn.setIconResource(icon)
        btn.contentDescription = desc
        btn.setOnClickListener { onClick(it) }
        addProp(btn)
    }

    private fun addProp(v: View) {
        val lp = v.layoutParams as? LinearLayout.LayoutParams
            ?: LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (36 * dp).toInt())
        lp.marginEnd = (6 * dp).toInt()
        props.addView(v, lp)
    }

    private fun swatch(fill: Int, ring: Int, selected: Boolean, onClick: () -> Unit) {
        val size = (28 * dp).toInt()
        val v = View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(fill)
                setStroke(((if (selected) 3f else 1f) * dp).toInt().coerceAtLeast(1), if (selected) view.renderer.accent else ring)
            }
            contentDescription = "色"
            setOnClickListener { onClick() }
        }
        props.addView(v, LinearLayout.LayoutParams(size, size).apply { marginEnd = (8 * dp).toInt() })
    }

    private fun divider() {
        val v = View(this).apply { setBackgroundColor(0x33888888) }
        props.addView(v, LinearLayout.LayoutParams((1 * dp).toInt().coerceAtLeast(1), (26 * dp).toInt()).apply {
            marginStart = (2 * dp).toInt(); marginEnd = (8 * dp).toInt()
            gravity = Gravity.CENTER_VERTICAL
        })
    }

    // ================= 文字の入力 =================

    private fun textDialog(title: String, initial: String, hint: String, multiLine: Boolean, onOk: (String) -> Unit) {
        val content = layoutInflater.inflate(R.layout.dialog_text, null)
        val layout = content.findViewById<TextInputLayout>(R.id.input_layout)
        val input = content.findViewById<TextInputEditText>(R.id.input)
        layout.hint = hint
        input.inputType = if (multiLine) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        else InputType.TYPE_CLASS_TEXT
        input.setText(initial)
        input.setSelection(initial.length)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(content)
            .setPositiveButton("OK") { _, _ -> onOk(input.text.toString().trimEnd()) }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun editBoxText(box: Box) {
        textDialog("文字", box.text, "図形に書く文字", true) { t ->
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
