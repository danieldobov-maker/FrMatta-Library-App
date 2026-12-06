package com.frmatta.library

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import java.util.concurrent.Executors

class Row(
    val title: CharSequence,
    val subtitle: CharSequence? = null,
    val lazySubtitle: (() -> CharSequence)? = null,
    val onClick: (() -> Unit)? = null,
    val onLongClick: (() -> Unit)? = null,
    val header: Boolean = false
)

class MainActivity : AppCompatActivity() {

    private lateinit var tabs: TabLayout
    private lateinit var input: EditText
    private lateinit var searchBtn: Button
    private lateinit var options: LinearLayout
    private lateinit var phrase: CheckBox
    private lateinit var scope: Spinner
    private lateinit var status: TextView
    private lateinit var list: RecyclerView
    private val rowAdapter = RowAdapter()
    private var db: LibraryDb? = null
    private val bg = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private var tab = 0
    private var markosYear = 0
    private var searchQuery = ""
    private var searchRows: List<Row> = emptyList()
    private var searchStatus = ""
    private var articlesCache: List<Article>? = null
    private var ignoreText = false

    private val scopes = arrayOf("" to "كل المكتبة", "books" to "الكتب فقط", "markos" to "مجلة مرقس فقط", "about" to "عن الأب متى فقط")

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.decorView.layoutDirection = View.LAYOUT_DIRECTION_RTL
        supportActionBar?.title = "كتابات الأب متى المسكين"
        supportActionBar?.subtitle = "ومجلة مرقس"
        buildUi()
        prepareDb()
    }

    // ------------------------------------------------------------------ UI
    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        tabs = TabLayout(this).apply {
            tabMode = TabLayout.MODE_FIXED
            tabGravity = TabLayout.GRAVITY_FILL
            for (t in arrayOf("بحث في النص", "الكتب", "مجلة مرقس", "عن الأب متى")) addTab(newTab().setText(t))
        }
        root.addView(tabs)

        val searchRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        input = EditText(this).apply {
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            textDirection = View.TEXT_DIRECTION_RTL
        }
        searchBtn = Button(this).apply { text = "بحث" }
        searchRow.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(searchBtn)
        root.addView(searchRow)

        options = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), 0, dp(8), 0)
            gravity = Gravity.CENTER_VERTICAL
        }
        phrase = CheckBox(this).apply { text = "عبارة مطابقة" }
        scope = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, scopes.map { it.second })
        }
        options.addView(phrase)
        options.addView(scope, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(options)

        status = TextView(this).apply {
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.GRAY)
        }
        root.addView(status)

        list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@MainActivity)
            adapter = rowAdapter
            addItemDecoration(DividerItemDecoration(this@MainActivity, DividerItemDecoration.VERTICAL))
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)

        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) = switchTab(t.position)
            override fun onTabUnselected(t: TabLayout.Tab) {}
            override fun onTabReselected(t: TabLayout.Tab) {
                if (t.position == 2 && markosYear != 0) { markosYear = 0; refresh() }
            }
        })
        searchBtn.setOnClickListener { runSearch() }
        input.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) { if (tab == 0) runSearch() else hideKeyboard(); true } else false
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) { if (!ignoreText && tab != 0) refresh() }
        })
        scope.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (searchQuery.isNotEmpty()) runSearch()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        phrase.setOnCheckedChangeListener { _, _ -> if (searchQuery.isNotEmpty()) runSearch() }
        switchTab(0)
    }

    private fun switchTab(t: Int) {
        tab = t
        ignoreText = true
        input.setText(if (t == 0) searchQuery else "")
        ignoreText = false
        input.hint = when (t) {
            0 -> "كلمة أو عبارة للبحث داخل الكتب"
            1 -> "تصفية الكتب بالعنوان"
            2 -> "بحث في عناوين مقالات الأب متى"
            else -> "تصفية بالعنوان"
        }
        searchBtn.visibility = if (t == 0) View.VISIBLE else View.GONE
        options.visibility = if (t == 0) View.VISIBLE else View.GONE
        refresh()
    }

    private fun hideKeyboard() {
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(input.windowToken, 0)
    }

    // ------------------------------------------------------------------ data
    private fun prepareDb() {
        if (!LibraryDb.needsPrepare(this)) { db = LibraryDb.get(this); refresh(); return }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100 }
        val box = LinearLayout(this).apply {
            setPadding(dp(20), dp(20), dp(20), dp(8))
            addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dlg = AlertDialog.Builder(this).setTitle("جارٍ تجهيز فهرس البحث…").setView(box).setCancelable(false).show()
        bg.execute {
            var err: String? = null
            try {
                LibraryDb.prepare(this) { p -> main.post { bar.progress = p } }
            } catch (e: Exception) { err = e.message ?: e.toString() }
            main.post {
                try { dlg.dismiss() } catch (_: Exception) {}
                if (err != null) {
                    AlertDialog.Builder(this).setTitle("خطأ").setMessage("تعذّر تجهيز الفهرس: $err")
                        .setPositiveButton("حسنًا", null).show()
                } else {
                    db = LibraryDb.get(this)
                    refresh()
                }
            }
        }
    }

    private fun refresh() {
        val d = db
        if (d == null) { rowAdapter.set(emptyList()); status.text = ""; return }
        val filter = ArabicNorm.mapChars(input.text.toString()).trim().replace(Regex(" +"), " ")
        when (tab) {
            0 -> {
                rowAdapter.set(searchRows)
                status.text = if (searchQuery.isEmpty()) searchHelp(d) else searchStatus
            }
            1, 3 -> {
                val docs = d.docs(if (tab == 1) "books" else "about")
                    .filter { filter.isEmpty() || ArabicNorm.mapChars(it.title).contains(filter) }
                rowAdapter.set(docs.map { docRow(it) })
                status.text = "${docs.size} ملف — اضغط للفتح، واضغط مطولًا لحذف النسخة المحفوظة"
            }
            2 -> showMarkos(d, filter)
        }
    }

    private fun searchHelp(d: LibraryDb): String {
        val pages = d.meta("pages") ?: "?"
        val built = d.meta("built") ?: ""
        return "ابحث في نص $pages صفحة بدون إنترنت. أضف * في آخر الكلمة للبحث ببدايتها. (فهرس $built)"
    }

    private fun savedMark(doc: Doc): String = if (PdfOpener.isSaved(this, doc)) "✓ محفوظ على الجهاز" else
        (if (doc.size > 0) "يُنزَّل عند الفتح — " + PdfOpener.mb(doc.size) else "يُنزَّل عند الفتح")

    private fun docRow(doc: Doc) = Row(
        title = doc.title,
        subtitle = "${doc.pages} صفحة  •  " + savedMark(doc),
        onClick = { PdfOpener.open(this, doc, 1, null) },
        onLongClick = { askDelete(doc) }
    )

    private fun showMarkos(d: LibraryDb, filter: String) {
        val arts = articlesCache ?: d.articles().also { articlesCache = it }
        val vols = d.docs("markos")
        val byId = vols.associateBy { it.id }
        fun artRow(a: Article): Row {
            val vol = byId[a.docId]
            return Row(
                title = a.title,
                subtitle = "${a.month} ${a.year}" + (if (a.mpage.isNotEmpty()) " — ص ${a.mpage}" else "") +
                    (if (vol == null) "  (المجلد غير متاح)" else ""),
                onClick = vol?.let { v -> { PdfOpener.open(this, v, a.page.coerceAtLeast(1), null) } }
            )
        }
        when {
            filter.isNotEmpty() -> {
                val rows = arts.filter { ArabicNorm.mapChars(it.title).contains(filter) }.map { artRow(it) }
                rowAdapter.set(rows)
                status.text = "${rows.size} مقال للأب متى"
            }
            markosYear != 0 -> {
                val vol = vols.firstOrNull { it.year == markosYear }
                val rows = ArrayList<Row>()
                if (vol != null) rows.add(Row(
                    title = "📖 فتح مجلد سنة $markosYear كاملًا",
                    subtitle = "${vol.pages} صفحة  •  " + savedMark(vol),
                    onClick = { PdfOpener.open(this, vol, 1, null) },
                    onLongClick = { askDelete(vol) }, header = true))
                arts.filter { it.year == markosYear }.forEach { rows.add(artRow(it)) }
                rowAdapter.set(rows)
                status.text = "مجلة مرقس $markosYear — مقالات الأب متى (رجوع لقائمة السنوات)"
            }
            else -> {
                val counts = arts.groupingBy { it.year }.eachCount()
                rowAdapter.set(vols.map { v ->
                    Row(title = v.title,
                        subtitle = "${counts[v.year] ?: 0} مقال للأب متى  •  " + savedMark(v),
                        onClick = { markosYear = v.year; refresh(); list.scrollToPosition(0) },
                        onLongClick = { askDelete(v) })
                })
                status.text = "${vols.size} مجلد — اختر سنة لعرض مقالات الأب متى"
            }
        }
    }

    private fun askDelete(doc: Doc) {
        if (!PdfOpener.isSaved(this, doc)) return
        AlertDialog.Builder(this).setTitle(doc.title).setMessage("حذف النسخة المحفوظة على الجهاز؟")
            .setPositiveButton("حذف") { _, _ -> PdfOpener.file(this, doc).delete(); refresh() }
            .setNegativeButton("إلغاء", null).show()
    }

    private fun runSearch() {
        val d = db ?: return
        val q = input.text.toString().trim()
        hideKeyboard()
        searchQuery = q
        if (q.isEmpty()) { searchRows = emptyList(); refresh(); return }
        val match = ArabicNorm.buildMatch(q, phrase.isChecked)
        if (match == null) { searchRows = emptyList(); searchStatus = "اكتب كلمة صحيحة للبحث"; refresh(); return }
        val sc = scopes[scope.selectedItemPosition.coerceAtLeast(0)].first
        status.text = "جارٍ البحث…"
        bg.execute {
            val hits = try { d.search(match, sc) } catch (e: Exception) { emptyList() }
            val rows = ArrayList<Row>()
            var lastDoc = -1
            val perDoc = hits.groupingBy { it.doc.id }.eachCount()
            for (h in hits) {
                if (h.doc.id != lastDoc) {
                    lastDoc = h.doc.id
                    rows.add(Row(title = h.doc.title, subtitle = "${perDoc[h.doc.id]} صفحة", header = true,
                        onClick = { PdfOpener.open(this, h.doc, h.page, q) }))
                }
                rows.add(Row(
                    title = "صفحة ${h.page}",
                    lazySubtitle = { snippet(d.pageText(h.pageId), q) },
                    onClick = { PdfOpener.open(this, h.doc, h.page, q) }
                ))
            }
            val docsCount = perDoc.size
            val msg = when {
                hits.isEmpty() -> "لا توجد نتائج لـ «$q»"
                hits.size >= 2000 -> "أكثر من 2000 صفحة في $docsCount ملف — حدد البحث أكثر"
                else -> "${hits.size} صفحة في $docsCount ملف"
            }
            main.post {
                if (searchQuery != q) return@post
                searchRows = rows
                searchStatus = msg
                if (tab == 0) { refresh(); list.scrollToPosition(0) }
            }
        }
    }

    private fun snippet(text: String, q: String): CharSequence {
        val clean = q.replace("*", " ")
        val targets = ArabicNorm.words(clean)
        if (targets.isEmpty() || text.isEmpty()) return text.take(160)
        val prefix = q.contains("*")
        val first = targets[0]
        for (m in Regex("\\S+").findAll(text)) {
            val ws = ArabicNorm.words(m.value)
            if (ws.any { it == first || (prefix && it.startsWith(first)) }) {
                val s = maxOf(0, m.range.first - 80)
                val e = minOf(text.length, m.range.last + 81)
                val pre = if (s > 0) "…" else ""
                val body = text.substring(s, e).replace('\n', ' ')
                val sp = SpannableString(pre + body + (if (e < text.length) "…" else ""))
                val hs = pre.length + (m.range.first - s)
                val he = hs + m.value.length
                if (he <= sp.length) {
                    sp.setSpan(StyleSpan(Typeface.BOLD), hs, he, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sp.setSpan(BackgroundColorSpan(Color.argb(90, 255, 200, 0)), hs, he, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                return sp
            }
        }
        return text.take(160).replace('\n', ' ')
    }

    // ------------------------------------------------------------------ menu / back
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(0, 1, 0, "حذف كل الملفات المحفوظة")
        menu.add(0, 2, 1, "حول البرنامج")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            1 -> {
                val files = PdfOpener.dir(this).listFiles() ?: emptyArray()
                val total = files.sumOf { it.length() }
                AlertDialog.Builder(this).setTitle("الملفات المحفوظة")
                    .setMessage("${files.size} ملف (${PdfOpener.mb(total)}). حذفها كلها؟")
                    .setPositiveButton("حذف") { _, _ -> files.forEach { it.delete() }; refresh() }
                    .setNegativeButton("إلغاء", null).show()
                return true
            }
            2 -> {
                val d = db
                AlertDialog.Builder(this).setTitle("كتابات الأب متى المسكين ومجلة مرقس")
                    .setMessage("الإصدار ${BuildConfig.VERSION_NAME}\n" +
                        "عدد الملفات: ${d?.meta("docs") ?: "?"}\nعدد الصفحات المفهرسة: ${d?.meta("pages") ?: "?"}\n" +
                        "تاريخ الفهرس: ${d?.meta("built") ?: "?"}\n\n" +
                        "البحث يعمل بدون إنترنت، ويتم تنزيل الكتاب من جوجل درايف عند فتحه لأول مرة فقط.")
                    .setPositiveButton("حسنًا", null).show()
                return true
            }
        }
        return super.onOptionsItemSelected(item)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tab == 2 && markosYear != 0 && input.text.isEmpty()) { markosYear = 0; refresh(); return }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onResume() {
        super.onResume()
        if (db != null && tab != 0) refresh() // update "saved" marks after downloads
    }

    // ------------------------------------------------------------------ adapter
    inner class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {
        private var rows: List<Row> = emptyList()
        private val sub = HashMap<Int, CharSequence>()

        fun set(r: List<Row>) { rows = r; sub.clear(); notifyDataSetChanged() }

        inner class VH(val box: LinearLayout, val t1: TextView, val t2: TextView) : RecyclerView.ViewHolder(box)

        override fun getItemCount() = rows.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val box = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                val tv = TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                setBackgroundResource(tv.resourceId)
            }
            val t1 = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                textDirection = View.TEXT_DIRECTION_RTL
            }
            val t2 = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Color.GRAY)
                textDirection = View.TEXT_DIRECTION_RTL
            }
            box.addView(t1)
            box.addView(t2)
            return VH(box, t1, t2)
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val r = rows[position]
            h.t1.text = r.title
            h.t1.setTypeface(null, if (r.header) Typeface.BOLD else Typeface.NORMAL)
            h.t1.setTextColor(if (r.header) Color.rgb(93, 58, 26) else Color.rgb(33, 33, 33))
            val s = r.subtitle ?: r.lazySubtitle?.let { f -> sub.getOrPut(position) { try { f() } catch (e: Exception) { "" } } }
            h.t2.text = s ?: ""
            h.t2.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
            h.box.setOnClickListener(r.onClick?.let { f -> View.OnClickListener { f() } })
            h.box.setOnLongClickListener(r.onLongClick?.let { f -> View.OnLongClickListener { f(); true } })
            if (r.header) h.box.setBackgroundColor(Color.argb(25, 184, 134, 11)) else {
                val tv = TypedValue()
                h.box.context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                h.box.setBackgroundResource(tv.resourceId)
            }
        }
    }
}
