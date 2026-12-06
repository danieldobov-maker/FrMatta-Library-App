package com.frmatta.library

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Downloads a book's PDF from Google Drive on demand and opens it. */
object PdfOpener {

    fun dir(ctx: Context): File = File(ctx.filesDir, "pdfs").apply { mkdirs() }

    fun file(ctx: Context, doc: Doc): File = File(dir(ctx), doc.driveId + ".pdf")

    fun isSaved(ctx: Context, doc: Doc): Boolean = file(ctx, doc).let { it.exists() && it.length() > 0 }

    fun mb(bytes: Long): String = String.format(Locale.US, "%.1f ميجابايت", bytes / 1048576.0)

    fun open(act: Activity, doc: Doc, page: Int, query: String?) {
        if (isSaved(act, doc)) {
            launch(act, doc, page, query)
            return
        }
        val size = if (doc.size > 0) " (" + mb(doc.size) + ")" else ""
        AlertDialog.Builder(act)
            .setTitle(doc.title)
            .setMessage("سيتم تنزيل الملف من جوجل درايف$size وحفظه على الجهاز لفتحه بعد ذلك بدون إنترنت.")
            .setPositiveButton("تنزيل") { _, _ -> download(act, doc, page, query) }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun launch(act: Activity, doc: Doc, page: Int, query: String?) {
        act.startActivity(
            Intent(act, PdfViewerActivity::class.java)
                .putExtra("path", file(act, doc).path)
                .putExtra("title", doc.title)
                .putExtra("page", page)
                .putExtra("query", query)
        )
    }

    private fun download(act: Activity, doc: Doc, page: Int, query: String?) {
        val pad = (act.resources.displayMetrics.density * 20).toInt()
        val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            isIndeterminate = doc.size <= 0
        }
        val label = TextView(act).apply { text = "جارٍ الاتصال…" }
        val box = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            addView(label)
        }
        val cancel = java.util.concurrent.atomic.AtomicBoolean(false)
        val dlg = AlertDialog.Builder(act)
            .setTitle(doc.title)
            .setView(box)
            .setCancelable(false)
            .setNegativeButton("إلغاء") { _, _ -> cancel.set(true) }
            .show()
        val main = Handler(Looper.getMainLooper())
        Thread {
            val dest = file(act, doc)
            val tmp = File(dest.path + ".part")
            var error: String? = null
            try {
                var uuid: String? = null
                var done = false
                var tries = 0
                while (!done && tries < 3 && !cancel.get()) {
                    tries++
                    var u = "https://drive.usercontent.google.com/download?id=" + doc.driveId + "&export=download&confirm=t"
                    if (uuid != null) u += "&uuid=$uuid"
                    val conn = URL(u).openConnection() as HttpURLConnection
                    conn.connectTimeout = 30000
                    conn.readTimeout = 60000
                    conn.instanceFollowRedirects = true
                    val code = conn.responseCode
                    val type = conn.contentType ?: ""
                    if (code != 200) { conn.disconnect(); error = "خطأ من الخادم ($code)"; break }
                    if (type.startsWith("text/html")) {
                        val html = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
                        conn.disconnect()
                        val m = Regex("name=\"uuid\" value=\"([^\"]+)\"").find(html)
                        if (m != null && uuid == null) { uuid = m.groupValues[1]; continue }
                        error = "تعذّر تنزيل الملف. تأكد أن ملفات جوجل درايف مشاركة لأي شخص لديه الرابط."
                        break
                    }
                    val total = if (conn.contentLength > 0) conn.contentLength.toLong() else doc.size
                    conn.inputStream.use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(1 shl 16)
                            var got = 0L
                            var lastUi = 0L
                            while (!cancel.get()) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                got += n
                                val now = System.currentTimeMillis()
                                if (now - lastUi > 250) {
                                    lastUi = now
                                    val g = got
                                    main.post {
                                        if (total > 0) {
                                            bar.isIndeterminate = false
                                            bar.progress = (g * 100 / total).toInt()
                                            label.text = mb(g) + " من " + mb(total)
                                        } else label.text = mb(g)
                                    }
                                }
                            }
                        }
                    }
                    conn.disconnect()
                    done = true
                }
                if (cancel.get()) tmp.delete()
                else if (done) {
                    if (tmp.length() < 1024) error = "الملف الذي تم تنزيله غير صالح."
                    else { dest.delete(); tmp.renameTo(dest) }
                } else if (error == null) error = "تعذّر تنزيل الملف."
            } catch (e: Exception) {
                tmp.delete()
                error = "تعذّر التنزيل. تأكد من الاتصال بالإنترنت.\n" + (e.message ?: "")
            }
            main.post {
                try { dlg.dismiss() } catch (_: Exception) {}
                if (act.isFinishing) return@post
                when {
                    cancel.get() -> {}
                    error != null -> AlertDialog.Builder(act).setTitle(doc.title).setMessage(error)
                        .setPositiveButton("حسنًا", null).show()
                    else -> {
                        Toast.makeText(act, "تم حفظ الملف على الجهاز", Toast.LENGTH_SHORT).show()
                        launch(act, doc, page, query)
                    }
                }
            }
        }.start()
    }
}
