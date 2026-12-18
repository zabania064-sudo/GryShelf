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

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "gryshelf.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE docs(uri TEXT PRIMARY KEY, name TEXT, ext TEXT, type TEXT,
            size INTEGER, mtime INTEGER, treeUri TEXT, title TEXT DEFAULT '', author TEXT DEFAULT '',
            coverPath TEXT DEFAULT '', lastOpened INTEGER DEFAULT 0, progress TEXT DEFAULT '')""")
        db.execSQL("CREATE INDEX idx_docs_type ON docs(type)")
        db.execSQL("CREATE INDEX idx_docs_opened ON docs(lastOpened DESC)")
    }
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) {}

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
        }
        writableDatabase.insertWithOnConflict("docs", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun get(uri: String): Doc? = query("uri=?", arrayOf(uri), null).firstOrNull()
    fun byType(type: String): List<Doc> = query("type=?", arrayOf(type), "name COLLATE NOCASE ASC")
    fun recent(limit: Int = 30): List<Doc> = query("lastOpened>0", null, "lastOpened DESC LIMIT $limit")
    fun library(): List<Doc> = query("type='EPUB'", null, "lastOpened DESC, name COLLATE NOCASE ASC")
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
    fun pruneTree(treeUri: String, seen: Set<String>) {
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
