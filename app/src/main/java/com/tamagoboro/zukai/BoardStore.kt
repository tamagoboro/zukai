package com.tamagoboro.zukai

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File

/** 図の保存場所（アプリ内の boards フォルダに 1図 = 1ファイル） */
object BoardStore {

    data class Entry(val id: String, val name: String, val updated: Long, val file: File)

    private fun dir(c: Context) = File(c.filesDir, "boards").apply { mkdirs() }

    fun file(c: Context, id: String) = File(dir(c), "$id.json")

    fun list(c: Context): List<Entry> {
        migrateOld(c)
        return dir(c).listFiles { f -> f.name.endsWith(".json") }.orEmpty().map { f ->
            val name = try { JSONObject(f.readText()).optString("name", "無題の図") } catch (e: Exception) { "（読めない図）" }
            Entry(f.nameWithoutExtension, name, f.lastModified(), f)
        }.sortedByDescending { it.updated }
    }

    fun load(c: Context, id: String): Board {
        val b = Board()
        val f = file(c, id)
        if (f.exists()) b.loadJson(f.readText())
        return b
    }

    fun save(c: Context, id: String, board: Board) {
        val f = file(c, id)
        val tmp = File(f.parentFile, "$id.tmp")
        tmp.writeText(board.toJson())
        if (!tmp.renameTo(f)) {
            f.writeText(board.toJson())
            tmp.delete()
        }
    }

    fun create(c: Context, name: String): String {
        val id = System.currentTimeMillis().toString(36)
        val b = Board().apply { this.name = name }
        save(c, id, b)
        return id
    }

    fun duplicate(c: Context, id: String): String {
        val b = load(c, id)
        b.name = b.name + " のコピー"
        val nid = System.currentTimeMillis().toString(36)
        save(c, nid, b)
        return nid
    }

    fun rename(c: Context, id: String, name: String) {
        val b = load(c, id)
        b.name = name
        save(c, id, b)
    }

    fun delete(c: Context, id: String) {
        file(c, id).delete()
    }

    /** 最初の版（1枚だけ board.json に保存していた頃）のデータを引っ越す */
    private fun migrateOld(c: Context) {
        val old = File(c.filesDir, "board.json")
        if (!old.exists()) return
        try {
            old.renameTo(file(c, "first"))
        } catch (e: Exception) {}
    }
}

/** 画像の書き出し */
object ImageExport {

    private fun safeName(name: String) =
        name.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").take(40).ifBlank { "zukai" }

    /** 共有シートで送る */
    fun share(c: Context, bmp: Bitmap, name: String) {
        val dir = File(c.cacheDir, "images").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val f = File(dir, safeName(name) + ".png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(c, c.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        c.startActivity(Intent.createChooser(send, "図を送る"))
    }

    /** 端末の「ピクチャ/Zukai」に保存する（Android 10以降）。保存できたら true */
    fun saveToGallery(c: Context, bmp: Bitmap, name: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, safeName(name) + "_" + System.currentTimeMillis() + ".png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Zukai")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = c.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        return try {
            resolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } ?: return false
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            true
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            false
        }
    }
}
