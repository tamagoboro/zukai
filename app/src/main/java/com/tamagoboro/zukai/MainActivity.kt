package com.tamagoboro.zukai

import android.graphics.Bitmap
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.card.MaterialCardView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import java.util.concurrent.Executors

/** 図の一覧（アプリを開いたときの画面） */
class MainActivity : AppCompatActivity() {

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var list: LinearLayout
    private val worker = Executors.newSingleThreadExecutor()
    private var thumbRenderer: BoardRenderer? = null
    private var generation = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (16 * dp).toInt()

        val root = FrameLayout(this)
        val scroll = ScrollView(this).apply { clipToPadding = false }
        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (96 * dp).toInt())
        }
        scroll.addView(list)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val fab = ExtendedFloatingActionButton(this).apply {
            text = "新しい図"
            setOnClickListener { newBoard() }
        }
        root.addView(fab, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            setMargins(pad, pad, pad, (24 * dp).toInt())
        })
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
    }

    private fun refresh() {
        val gen = ++generation
        list.removeAllViews()
        list.addView(TextView(this).apply {
            text = "図解"
            textSize = 28f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding((4 * dp).toInt(), (8 * dp).toInt(), 0, (16 * dp).toInt())
        })

        val entries = try { BoardStore.list(this) } catch (e: Exception) {
            CrashReport.save(this, "一覧の読み込み", e); emptyList()
        }
        if (entries.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "まだ図がありません。\n右下の「新しい図」から作りましょう。"
                textSize = 15f
                alpha = 0.7f
                gravity = Gravity.CENTER
                setPadding(0, (80 * dp).toInt(), 0, 0)
            })
            return
        }

        // 2列に並べる
        var row: LinearLayout? = null
        entries.forEachIndexed { i, entry ->
            if (i % 2 == 0) {
                row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                list.addView(row)
            }
            row!!.addView(card(entry, gen), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                val m = (5 * dp).toInt()
                setMargins(m, m, m, m)
            })
        }
        if (entries.size % 2 == 1) {
            row!!.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f).apply {
                val m = (5 * dp).toInt(); setMargins(m, m, m, m)
            })
        }
    }

    private fun card(entry: BoardStore.Entry, gen: Int): View {
        val thumbW = (resources.displayMetrics.widthPixels / 2.3f).toInt().coerceAtLeast(100)
        val thumbH = (thumbW * 0.7f).toInt()

        val image = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val name = TextView(this).apply {
            text = entry.name
            textSize = 15f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), 0)
        }
        val date = TextView(this).apply {
            text = DateUtils.getRelativeTimeSpanString(entry.updated, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            textSize = 12f
            alpha = 0.6f
            setPadding((12 * dp).toInt(), (2 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH))
            addView(name)
            addView(date)
        }
        val card = MaterialCardView(this).apply {
            radius = 16 * dp
            cardElevation = 0f
            strokeWidth = (1 * dp).toInt()
            addView(inner)
            setOnClickListener { EditorActivity.start(this@MainActivity, entry.id) }
            setOnLongClickListener { boardMenu(entry); true }
        }

        // サムネイルは裏で描く
        worker.execute {
            try {
                val r = thumbRenderer ?: BoardRenderer(this).also { thumbRenderer = it }
                val b = BoardStore.load(this, entry.id)
                val bmp: Bitmap = r.renderThumb(b, thumbW, thumbH)
                runOnUiThread { if (gen == generation) image.setImageBitmap(bmp) }
            } catch (e: Throwable) {
                // サムネイルが描けなくても一覧は使えるようにする
            }
        }
        return card
    }

    private fun boardMenu(entry: BoardStore.Entry) {
        MaterialAlertDialogBuilder(this)
            .setTitle(entry.name)
            .setItems(arrayOf("名前を変更", "複製", "削除")) { _, which ->
                when (which) {
                    0 -> nameDialog("名前を変更", entry.name) { BoardStore.rename(this, entry.id, it); refresh() }
                    1 -> { BoardStore.duplicate(this, entry.id); refresh() }
                    2 -> MaterialAlertDialogBuilder(this)
                        .setTitle("「${entry.name}」を削除しますか？")
                        .setMessage("元に戻せません。")
                        .setPositiveButton("削除") { _, _ -> BoardStore.delete(this, entry.id); refresh() }
                        .setNegativeButton("キャンセル", null)
                        .show()
                }
            }
            .show()
    }

    private fun newBoard() {
        val n = BoardStore.list(this).size + 1
        nameDialog("新しい図", "図 $n") { name ->
            val id = BoardStore.create(this, name)
            EditorActivity.start(this, id)
        }
    }

    private fun nameDialog(title: String, initial: String, onOk: (String) -> Unit) {
        val pad = (20 * dp).toInt()
        val input = EditText(this).apply {
            setText(initial)
            selectAll()
            inputType = InputType.TYPE_CLASS_TEXT
            hint = "名前"
        }
        val wrap = FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("OK") { _, _ -> onOk(input.text.toString().trim().ifBlank { "無題の図" }) }
            .setNegativeButton("キャンセル", null)
            .show()
        input.requestFocus()
    }
}
