package com.frmatta.library

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Inflater

data class Doc(
    val id: Int, val cat: String, val title: String, val driveId: String,
    val size: Long, val pages: Int, val year: Int
)

data class Hit(val pageId: Int, val doc: Doc, val page: Int)

data class Article(
    val year: Int, val month: String, val mpage: String, val title: String,
    val docId: Int, val page: Int, val found: Boolean
)

class LibraryDb private constructor(private val db: SQLiteDatabase) {

    companion object {
        private const val NAME = "library.db"
        @Volatile private var instance: LibraryDb? = null

        fun needsPrepare(ctx: Context): Boolean {
            val prefs = ctx.getSharedPreferences("db", Context.MODE_PRIVATE)
            return prefs.getInt("version", -1) != BuildConfig.VERSION_CODE || !ctx.getDatabasePath(NAME).exists()
        }

        /** Copies the bundled index out of the APK (first run / after update). */
        fun prepare(ctx: Context, progress: (Int) -> Unit) {
            if (!needsPrepare(ctx)) return
            val total = try {
                ctx.assets.open("library.json").use { JSONObject(it.readBytes().toString(Charsets.UTF_8)).getLong("size") }
            } catch (e: Exception) { 0L }
            val dest = ctx.getDatabasePath(NAME)
            dest.parentFile?.mkdirs()
            val tmp = File(dest.path + ".tmp")
            ctx.assets.open(NAME).use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var done = 0L
                    var last = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != last) { last = pct; progress(pct) }
                        }
                    }
                }
            }
            synchronized(this) {
                instance?.db?.close()
                instance = null
                dest.delete()
                tmp.renameTo(dest)
            }
            ctx.getSharedPreferences("db", Context.MODE_PRIVATE).edit()
                .putInt("version", BuildConfig.VERSION_CODE).apply()
        }

        fun get(ctx: Context): LibraryDb = instance ?: synchronized(this) {
            instance ?: LibraryDb(
                SQLiteDatabase.openDatabase(
                    ctx.getDatabasePath(NAME).path, null,
                    SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS
                )
            ).also { instance = it }
        }

        fun inflate(b: ByteArray): String {
            val inf = Inflater()
            inf.setInput(b)
            val out = ByteArrayOutputStream(b.size * 4)
            val buf = ByteArray(8192)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
            }
            inf.end()
            return String(out.toByteArray(), Charsets.UTF_8)
        }
    }

    private val docCache = HashMap<Int, Doc>()

    private fun loadDocs() {
        if (docCache.isNotEmpty()) return
        db.rawQuery("SELECT id,cat,title,drive_id,size,pages,year FROM docs ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                val d = Doc(c.getInt(0), c.getString(1), c.getString(2), c.getString(3),
                    c.getLong(4), c.getInt(5), c.getInt(6))
                docCache[d.id] = d
            }
        }
    }

    @Synchronized
    fun docs(cat: String): List<Doc> {
        loadDocs()
        return docCache.values.filter { it.cat == cat }.sortedBy { it.id }
    }

    @Synchronized
    fun doc(id: Int): Doc? { loadDocs(); return docCache[id] }

    @Synchronized
    fun articles(): List<Article> {
        val out = ArrayList<Article>()
        db.rawQuery("SELECT year,month,mpage,title,IFNULL(doc,0),page,found FROM articles ORDER BY id", null).use { c ->
            while (c.moveToNext()) {
                out.add(Article(c.getInt(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getString(3) ?: "",
                    c.getInt(4), c.getInt(5), c.getInt(6) == 1))
            }
        }
        return out
    }

    /** scope: "" for all, otherwise a docs.cat value. */
    @Synchronized
    fun search(match: String, scope: String, limit: Int = 2000): List<Hit> {
        loadDocs()
        val out = ArrayList<Hit>()
        val sql = "SELECT p.id, p.doc, p.page FROM fts JOIN pages p ON p.id = fts.docid " +
            "JOIN docs d ON d.id = p.doc WHERE fts MATCH ?" +
            (if (scope.isNotEmpty()) " AND d.cat = ?" else "") + " ORDER BY p.id LIMIT $limit"
        val args = if (scope.isNotEmpty()) arrayOf(match, scope) else arrayOf(match)
        db.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                val d = docCache[c.getInt(1)] ?: continue
                if (scope.isNotEmpty() && d.cat != scope) continue
                out.add(Hit(c.getInt(0), d, c.getInt(2)))
            }
        }
        return out
    }

    @Synchronized
    fun pageText(pageId: Int): String {
        db.rawQuery("SELECT z FROM pages WHERE id=?", arrayOf(pageId.toString())).use { c ->
            if (c.moveToFirst()) return inflate(c.getBlob(0))
        }
        return ""
    }

    @Synchronized
    fun meta(key: String): String? {
        db.rawQuery("SELECT v FROM meta WHERE k=?", arrayOf(key)).use { c ->
            return if (c.moveToFirst()) c.getString(0) else null
        }
    }
}
