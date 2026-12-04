package com.tamagoboro.zukai

import android.graphics.Bitmap
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import android.content.res.ColorStateList
import android.graphics.Typeface
import androidx.core.content.ContextCompat
import com.google.android.material.R as MR
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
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
            setPadding((10 * dp).toInt(), pad, (10 * dp).toInt(), (104 * dp).toInt())
        }
        scroll.addView(list)
        root.addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val fab = ExtendedFloatingActionButton(this).apply {
            text = "新しい図"
            setIconResource(R.drawable.ic_add)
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
        val entries = try { BoardStore.list(this) } catch (e: Exception) {
            CrashReport.save(this, "一覧の読み込み", e); emptyList()
        }

        list.addView(TextView(this).apply {
            text = "図解"
            textSize = 30f
            setTypeface(Typeface.DEFAULT_BOLD)
            setPadding((6 * dp).toInt(), (20 * dp).toInt(), 0, 0)
        })
        list.addView(TextView(this).apply {
            text = if (entries.isEmpty()) "思いついたことを、四角と矢印で。" else "${entries.size}個の図"
            textSize = 14f
            setTextColor(MaterialColors.getColor(list, MR.attr.colorOnSurfaceVariant))
            setPadding((6 * dp).toInt(), (2 * dp).toInt(), 0, (18 * dp).toInt())
        })

        if (entries.isEmpty()) {
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, (72 * dp).toInt(), 0, 0)
            }
            box.addView(ImageView(this).apply {
                setImageResource(R.drawable.ic_diagram)
                imageTintList = ColorStateList.valueOf(MaterialColors.getColor(list, androidx.appcompat.R.attr.colorPrimary))
                alpha = 0.8f
            }, LinearLayout.LayoutParams((72 * dp).toInt(), (72 * dp).toInt()))
            box.addView(TextView(this).apply {
                text = "まだ図がありません"
                textSize = 17f
                setTypeface(Typeface.DEFAULT_BOLD)
                gravity = Gravity.CENTER
                setPadding(0, (16 * dp).toInt(), 0, (6 * dp).toInt())
            })
            box.addView(TextView(this).apply {
                text = "右下の「新しい図」から作りましょう"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(MaterialColors.getColor(list, MR.attr.colorOnSurfaceVariant))
            })
            list.addView(box)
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
                val m = (6 * dp).toInt()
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

        val image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(ContextCompat.getColor(this@MainActivity, R.color.canvas_bg))
        }
        val name = TextView(this).apply {
            text = entry.name
            textSize = 15f
            setTypeface(Typeface.DEFAULT_BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), 0)
        }
        val date = TextView(this).apply {
            text = DateUtils.getRelativeTimeSpanString(entry.updated, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
            textSize = 12f
            setTextColor(MaterialColors.getColor(list, MR.attr.colorOnSurfaceVariant))
            setPadding((12 * dp).toInt(), (2 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(image, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, thumbH))
            addView(name)
            addView(date)
        }
        val card = MaterialCardView(this).apply {
            radius = 18 * dp
            cardElevation = 0f
            strokeWidth = (1 * dp).toInt()
            strokeColor = MaterialColors.getColor(list, MR.attr.colorOutlineVariant)
            setCardBackgroundColor(MaterialColors.getColor(list, MR.attr.colorSurfaceContainerLow))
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
        val content = layoutInflater.inflate(R.layout.dialog_text, null)
        content.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.input_layout).hint = "名前"
        val input = content.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.input)
        input.inputType = InputType.TYPE_CLASS_TEXT
        input.setText(initial)
        input.selectAll()
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setView(content)
            .setPositiveButton("OK") { _, _ -> onOk(input.text.toString().trim().ifBlank { "無題の図" }) }
            .setNegativeButton("キャンセル", null)
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }
}
