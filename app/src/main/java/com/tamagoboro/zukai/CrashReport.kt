package com.tamagoboro.zukai

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import kotlin.system.exitProcess

/** アプリが落ちたときに原因を保存して、次の画面で見られるようにする */
object CrashReport {
    private fun file(c: Context) = File(c.filesDir, "last_error.txt")

    fun install(app: Application) {
        if (isCrashProcess()) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                save(app, "アプリが停止しました", e)
                app.startActivity(
                    Intent(app, CrashActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                Process.killProcess(Process.myPid())
                exitProcess(10)
            } catch (t: Throwable) {
                previous?.uncaughtException(thread, e)
            }
        }
    }

    fun save(c: Context, where: String, e: Throwable) {
        val sw = StringWriter()
        e.printStackTrace(PrintWriter(sw))
        val info = "場所：$where\n" +
            "バージョン：${try { c.packageManager.getPackageInfo(c.packageName, 0).versionName } catch (x: Exception) { "?" }}\n" +
            "端末：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n" +
            sw.toString()
        try { file(c).writeText(info) } catch (x: Exception) {}
    }

    fun read(c: Context): String? = file(c).takeIf { it.exists() }?.readText()
    fun clear(c: Context) { file(c).delete() }

    private fun isCrashProcess(): Boolean =
        Build.VERSION.SDK_INT >= 28 && Application.getProcessName().endsWith(":crash")
}

/** エラー内容を表示する画面（Material に頼らない素の画面・別プロセス） */
class CrashActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val report = CrashReport.read(this) ?: "エラーの記録はありません"
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad * 2, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "エラーが起きました"
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "下の内容をコピーして開発者に送ってください。"
            textSize = 14f
            setPadding(0, pad / 2, 0, pad / 2)
        })
        root.addView(Button(this).apply {
            text = "エラー内容をコピー"
            isAllCaps = false
            setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Zukai error", report))
                Toast.makeText(this@CrashActivity, "コピーしました", Toast.LENGTH_SHORT).show()
            }
        })
        root.addView(Button(this).apply {
            text = "もう一度開く"
            isAllCaps = false
            setOnClickListener {
                CrashReport.clear(this@CrashActivity)
                startActivity(
                    Intent(this@CrashActivity, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                )
                finish()
            }
        })
        root.addView(ScrollView(this).apply {
            addView(TextView(this@CrashActivity).apply {
                text = report
                textSize = 11f
                typeface = Typeface.MONOSPACE
                setTextIsSelectable(true)
                setPadding(0, pad, 0, pad)
            })
        })
        setContentView(root)
    }
}
