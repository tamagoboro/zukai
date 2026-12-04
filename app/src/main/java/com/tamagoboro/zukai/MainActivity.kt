package com.tamagoboro.zukai

import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

class MainActivity : AppCompatActivity() {

    private val board = Board()
    private val history = History(board)
    private lateinit var view: DiagramView
    private lateinit var tools: MaterialButtonToggleGroup
    private lateinit var undoBtn: MaterialButton
    private lateinit var redoBtn: MaterialButton
    private lateinit var deleteBtn: MaterialButton

    private val saveFile get() = File(filesDir, "board.json")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        load()

        view = findViewById(R.id.diagram)
        tools = findViewById(R.id.tools)
        undoBtn = findViewById(R.id.btn_undo)
        redoBtn = findViewById(R.id.btn_redo)
        deleteBtn = findViewById(R.id.btn_delete)

        view.board = board
        view.history = history
        view.onChanged = { save(); updateButtons() }
        view.onSelectionChanged = { updateButtons() }
        view.onShapeCreated = { tools.check(R.id.tool_select) }
        view.onEditText = { editText(it) }

        tools.check(R.id.tool_select)
        tools.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            view.tool = when (id) {
                R.id.tool_rect -> Tool.RECT
                R.id.tool_line -> Tool.LINE
                else -> Tool.SELECT
            }
        }

        undoBtn.setOnClickListener {
            if (history.undo()) { view.refreshAfterReload(); save(); updateButtons() }
        }
        redoBtn.setOnClickListener {
            if (history.redo()) { view.refreshAfterReload(); save(); updateButtons() }
        }
        deleteBtn.setOnClickListener { view.deleteSelection() }
        findViewById<MaterialButton>(R.id.btn_fit).setOnClickListener { view.fitAll() }

        updateButtons()
    }

    private fun updateButtons() {
        undoBtn.isEnabled = history.canUndo
        redoBtn.isEnabled = history.canRedo
        deleteBtn.isEnabled = view.selectedBox != null || view.selectedLine != null
    }

    private fun editText(box: Box) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val input = EditText(this).apply {
            setText(box.text)
            setSelection(text.length)
            hint = "四角に書く文字"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 1
            maxLines = 6
        }
        val wrap = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle("文字")
            .setView(wrap)
            .setPositiveButton("OK") { _, _ ->
                val t = input.text.toString().trimEnd()
                if (t != box.text) {
                    history.record()
                    box.text = t
                    view.invalidate()
                    save(); updateButtons()
                }
            }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    // ---- 保存（変更のたびに自動保存） ----
    private fun load() {
        try {
            if (saveFile.exists()) board.loadJson(saveFile.readText())
        } catch (e: Exception) {
            CrashReport.save(this, "図の読み込み", e)
        }
    }

    private fun save() {
        try {
            val tmp = File(filesDir, "board.json.tmp")
            tmp.writeText(board.toJson())
            if (!tmp.renameTo(saveFile)) {
                saveFile.writeText(board.toJson())
                tmp.delete()
            }
        } catch (e: Exception) {
            CrashReport.save(this, "図の保存", e)
        }
    }

    override fun onPause() {
        super.onPause()
        save()
    }
}
