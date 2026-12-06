package com.frmatta.library

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.text.InputType
import android.util.LruCache
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class PdfViewerActivity : AppCompatActivity() {

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private lateinit var list: RecyclerView
    private lateinit var lm: LinearLayoutManager
    private lateinit var file: File
    private var pageCount = 0
    private var targetWidth = 1080
    private val cache = object : LruCache<Int, Bitmap>((Runtime.getRuntime().maxMemory() / 5).toInt()) {
        override fun sizeOf(key: Int, value: Bitmap): Int = value.byteCount
    }
    private val aspect = HashMap<Int, Float>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        file = File(intent.getStringExtra("path") ?: "")
        supportActionBar?.title = intent.getStringExtra("title") ?: ""
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd!!)
            pageCount = renderer!!.pageCount
        } catch (e: Exception) {
            Toast.makeText(this, "تعذّر عرض الملف هنا، سيتم فتحه في تطبيق آخر", Toast.LENGTH_LONG).show()
            openExternal()
            finish()
            return
        }

        targetWidth = minOf(resources.displayMetrics.widthPixels, 1600)
        list = RecyclerView(this)
        list.setBackgroundColor(Color.rgb(90, 90, 90))
        lm = LinearLayoutManager(this)
        list.layoutManager = lm
        list.adapter = PageAdapter()
        list.setItemViewCacheSize(4)
        setContentView(list)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) = updateSubtitle()
        })

        val start = intent.getIntExtra("page", 1).coerceIn(1, maxOf(1, pageCount))
        lm.scrollToPositionWithOffset(start - 1, 0)
        updateSubtitle(start)
        val q = intent.getStringExtra("query")
        if (!q.isNullOrBlank()) {
            Toast.makeText(this, "صفحة $start: تحتوي على «$q»", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateSubtitle(p: Int = lm.findFirstVisibleItemPosition() + 1) {
        if (p > 0) supportActionBar?.subtitle = "صفحة $p من $pageCount"
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "انتقال إلى صفحة")
        menu.add(0, 2, 1, "فتح في تطبيق آخر (تكبير وبحث)")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            android.R.id.home -> { finish(); return true }
            1 -> { askPage(); return true }
            2 -> { openExternal(); return true }
        }
        return super.onOptionsItemSelected(item)
    }

    private fun askPage() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1 - $pageCount"
        }
        AlertDialog.Builder(this).setTitle("انتقال إلى صفحة").setView(input)
            .setPositiveButton("انتقال") { _, _ ->
                val p = input.text.toString().toIntOrNull()
                if (p != null && p in 1..pageCount) { lm.scrollToPositionWithOffset(p - 1, 0); updateSubtitle(p) }
            }
            .setNegativeButton("إلغاء", null).show()
    }

    private fun openExternal() {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", file)
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "فتح باستخدام"))
        } catch (e: Exception) {
            Toast.makeText(this, "لا يوجد تطبيق لعرض ملفات PDF", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        val r = renderer
        val f = pfd
        worker.execute {
            try { r?.close() } catch (_: Exception) {}
            try { f?.close() } catch (_: Exception) {}
        }
        worker.shutdown()
    }

    private inner class Holder(val img: ImageView) : RecyclerView.ViewHolder(img) {
        var page = -1
    }

    private inner class PageAdapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = pageCount

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val iv = ImageView(parent.context)
            iv.scaleType = ImageView.ScaleType.FIT_XY
            iv.setBackgroundColor(Color.WHITE)
            val lp = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            lp.bottomMargin = (resources.displayMetrics.density * 6).toInt()
            iv.layoutParams = lp
            return Holder(iv)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            h.page = position
            val w = list.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val a = aspect[position] ?: 1.414f
            h.img.layoutParams.height = (w * a).toInt()
            val cached = cache.get(position)
            if (cached != null) { h.img.setImageBitmap(cached); return }
            h.img.setImageBitmap(null)
            worker.execute {
                if (h.page != position) return@execute
                val r = renderer ?: return@execute
                var rendered: Bitmap? = null
                try {
                    val p = r.openPage(position)
                    try {
                        val bw = targetWidth
                        val bh = maxOf(1, (bw.toLong() * p.height / maxOf(1, p.width)).toInt())
                        val b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
                        b.eraseColor(Color.WHITE)
                        p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        rendered = b
                    } finally {
                        p.close()
                    }
                } catch (e: Throwable) {
                    rendered = null
                }
                val bmp: Bitmap = rendered ?: return@execute
                main.post {
                    cache.put(position, bmp)
                    val newAspect = bmp.height.toFloat() / bmp.width
                    if (aspect[position] != newAspect) aspect[position] = newAspect
                    if (h.page == position) {
                        val ww = list.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
                        h.img.layoutParams.height = (ww * newAspect).toInt()
                        h.img.requestLayout()
                        h.img.setImageBitmap(bmp)
                    }
                }
            }
        }
    }
}
