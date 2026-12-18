package com.grimm.gryshelf

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

data class Doc(
    val uri: String, val name: String, val ext: String, val type: String,
    val size: Long, val mtime: Long, val treeUri: String,
    val title: String, val author: String, val coverPath: String,
    val lastOpened: Long, val progress: String
) {
    val displayTitle: String get() = title.ifBlank { name.removeSuffix(".$ext") }
}

val DOC_TYPES = listOf("PDF", "EPUB", "DOCX", "XLSX", "PPTX", "TXT", "MD")
fun typeOf(name: String): String? {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "pdf" -> "PDF"; "epub" -> "EPUB"; "docx" -> "DOCX"; "xlsx" -> "XLSX"
        "pptx" -> "PPTX"; "txt" -> "TXT"; "md", "markdown" -> "MD"; else -> null
    }
}
fun mimeOf(type: String): String = when (type) {
    "PDF" -> "application/pdf"; "EPUB" -> "application/epub+zip"
    "DOCX" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
    "XLSX" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
    "PPTX" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    "MD" -> "text/markdown"; else -> "text/plain"
}

data class Bookmark(val id: Long, val uri: String, val title: String, val label: String,
    val position: String, val created: Long)

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "gryshelf.db", null, 2) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE docs(uri TEXT PRIMARY KEY, name TEXT, ext TEXT, type TEXT,
            size INTEGER, mtime INTEGER, treeUri TEXT, title TEXT DEFAULT '', author TEXT DEFAULT '',
            coverPath TEXT DEFAULT '', lastOpened INTEGER DEFAULT 0, progress TEXT DEFAULT '')""")
        db.execSQL("CREATE INDEX idx_docs_type ON docs(type)")
        db.execSQL("CREATE INDEX idx_docs_opened ON docs(lastOpened DESC)")
        createV2(db)
    }
    private fun createV2(db: SQLiteDatabase) {
        try { db.execSQL("ALTER TABLE docs ADD COLUMN inLibrary INTEGER DEFAULT 0") } catch (t: Throwable) {}
        db.execSQL("""CREATE TABLE IF NOT EXISTS bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT,
            uri TEXT, title TEXT, label TEXT, position TEXT, created INTEGER)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bm_uri ON bookmarks(uri)")
    }
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) { if (o < 2) createV2(db) }

    fun upsert(d: Doc) {
        val old = get(d.uri)
        val v = ContentValues().apply {
            put("uri", d.uri); put("name", d.name); put("ext", d.ext); put("type", d.type)
            put("size", d.size); put("mtime", d.mtime); put("treeUri", d.treeUri)
            put("title", d.title.ifBlank { old?.title ?: "" })
            put("author", d.author.ifBlank { old?.author ?: "" })
            put("coverPath", d.coverPath.ifBlank { old?.coverPath ?: "" })
            put("lastOpened", old?.lastOpened ?: d.lastOpened)
            put("progress", old?.progress ?: d.progress)
            put("inLibrary", if (old?.uri != null) (if (isInLibrary(d.uri)) 1 else 0) else 0)
        }
        writableDatabase.insertWithOnConflict("docs", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun get(uri: String): Doc? = query("uri=?", arrayOf(uri), null).firstOrNull()
    fun byType(type: String): List<Doc> = query("type=?", arrayOf(type), "name COLLATE NOCASE ASC")
    fun recent(limit: Int = 30): List<Doc> = query("lastOpened>0", null, "lastOpened DESC LIMIT $limit")
    fun library(): List<Doc> = query("type='EPUB' OR inLibrary=1", null, "lastOpened DESC, name COLLATE NOCASE ASC")
    fun isInLibrary(uri: String): Boolean =
        readableDatabase.rawQuery("SELECT inLibrary FROM docs WHERE uri=?", arrayOf(uri)).use {
            it.moveToFirst() && it.getInt(0) == 1 }
    fun setInLibrary(uri: String) { writableDatabase.execSQL("UPDATE docs SET inLibrary=1 WHERE uri=?", arrayOf(uri)) }
    fun addBookmark(uri: String, title: String, label: String, position: String): Long {
        val v = ContentValues().apply { put("uri", uri); put("title", title); put("label", label)
            put("position", position); put("created", System.currentTimeMillis()) }
        return writableDatabase.insert("bookmarks", null, v)
    }
    fun bookmarks(uri: String? = null): List<Bookmark> {
        val out = mutableListOf<Bookmark>()
        val cur = if (uri == null) readableDatabase.query("bookmarks", null, null, null, null, null, "created DESC")
            else readableDatabase.query("bookmarks", null, "uri=?", arrayOf(uri), null, null, "created DESC")
        cur.use { c -> while (c.moveToNext()) out.add(Bookmark(c.getLong(0), c.getString(1) ?: "",
            c.getString(2) ?: "", c.getString(3) ?: "", c.getString(4) ?: "", c.getLong(5))) }
        return out
    }
    fun deleteBookmark(id: Long) { writableDatabase.delete("bookmarks", "id=?", arrayOf(id.toString())) }
    fun counts(): Map<String, Int> {
        val m = mutableMapOf<String, Int>()
        readableDatabase.rawQuery("SELECT type, COUNT(*) FROM docs GROUP BY type", null).use { c ->
            while (c.moveToNext()) m[c.getString(0)] = c.getInt(1)
        }
        return m
    }
    fun touch(uri: String) {
        writableDatabase.execSQL("UPDATE docs SET lastOpened=? WHERE uri=?", arrayOf(System.currentTimeMillis(), uri))
    }
    fun setProgress(uri: String, progress: String) {
        writableDatabase.execSQL("UPDATE docs SET progress=? WHERE uri=?", arrayOf(progress, uri))
    }
    fun setMeta(uri: String, title: String, author: String, coverPath: String) {
        writableDatabase.execSQL("UPDATE docs SET title=?, author=?, coverPath=? WHERE uri=?",
            arrayOf(title, author, coverPath, uri))
    }
    fun pruneTree(treeUri: String, seen: Set<String>) { // treeUri='allfiles' prunes whole-storage scan set
        val existing = query("treeUri=?", arrayOf(treeUri), null).map { it.uri }
        val gone = existing.filter { it !in seen }
        writableDatabase.beginTransaction()
        try {
            gone.forEach { writableDatabase.delete("docs", "uri=?", arrayOf(it)) }
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
    }
    private fun query(where: String?, args: Array<String>?, order: String?): List<Doc> {
        val out = mutableListOf<Doc>()
        readableDatabase.query("docs", null, where, args, null, null, order).use { c ->
            while (c.moveToNext()) {
                out.add(Doc(
                    c.getString(c.getColumnIndexOrThrow("uri")),
                    c.getString(c.getColumnIndexOrThrow("name")) ?: "",
                    c.getString(c.getColumnIndexOrThrow("ext")) ?: "",
                    c.getString(c.getColumnIndexOrThrow("type")) ?: "",
                    c.getLong(c.getColumnIndexOrThrow("size")),
                    c.getLong(c.getColumnIndexOrThrow("mtime")),
                    c.getString(c.getColumnIndexOrThrow("treeUri")) ?: "",
                    c.getString(c.getColumnIndexOrThrow("title")) ?: "",
                    c.getString(c.getColumnIndexOrThrow("author")) ?: "",
                    c.getString(c.getColumnIndexOrThrow("coverPath")) ?: "",
                    c.getLong(c.getColumnIndexOrThrow("lastOpened")),
                    c.getString(c.getColumnIndexOrThrow("progress")) ?: ""
                ))
            }
        }
        return out
    }
}
