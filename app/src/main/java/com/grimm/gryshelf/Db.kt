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

data class Group(val id: Long, val label: String, val coverUri: String, val created: Long, val count: Int)

data class Bookmark(val id: Long, val uri: String, val title: String, val label: String,
    val position: String, val created: Long)

class Db(ctx: Context) : SQLiteOpenHelper(ctx, "gryshelf.db", null, 3) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE docs(uri TEXT PRIMARY KEY, name TEXT, ext TEXT, type TEXT,
            size INTEGER, mtime INTEGER, treeUri TEXT, title TEXT DEFAULT '', author TEXT DEFAULT '',
            coverPath TEXT DEFAULT '', lastOpened INTEGER DEFAULT 0, progress TEXT DEFAULT '')""")
        db.execSQL("CREATE INDEX idx_docs_type ON docs(type)")
        db.execSQL("CREATE INDEX idx_docs_opened ON docs(lastOpened DESC)")
        createV2(db); createV3(db)
    }
    private fun createV2(db: SQLiteDatabase) {
        try { db.execSQL("ALTER TABLE docs ADD COLUMN inLibrary INTEGER DEFAULT 0") } catch (t: Throwable) {}
        db.execSQL("""CREATE TABLE IF NOT EXISTS bookmarks(id INTEGER PRIMARY KEY AUTOINCREMENT,
            uri TEXT, title TEXT, label TEXT, position TEXT, created INTEGER)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_bm_uri ON bookmarks(uri)")
    }
    private fun createV3(db: SQLiteDatabase) {
        // v0.5 Library groups: cover = first book added (cover_doc_id holds its uri,
        // the docs PK); group_books.added_order preserves that order.
        db.execSQL("""CREATE TABLE IF NOT EXISTS groups(id INTEGER PRIMARY KEY AUTOINCREMENT,
            label TEXT, cover_doc_id TEXT DEFAULT '', created INTEGER)""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS group_books(group_id INTEGER, doc_id TEXT,
            added_order INTEGER, PRIMARY KEY(group_id, doc_id))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_gb_doc ON group_books(doc_id)")
    }
    override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) { if (o < 2) createV2(db); if (o < 3) createV3(db) }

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
            put("inLibrary", if (old?.uri != null) libraryFlag(d.uri) else 0)
        }
        writableDatabase.insertWithOnConflict("docs", null, v, SQLiteDatabase.CONFLICT_REPLACE)
    }
    fun get(uri: String): Doc? = query("uri=?", arrayOf(uri), null).firstOrNull()
    fun byType(type: String): List<Doc> = query("type=?", arrayOf(type), "name COLLATE NOCASE ASC")
    fun recent(limit: Int = 30): List<Doc> = query("lastOpened>0", null, "lastOpened DESC LIMIT $limit")
    fun search(q: String): List<Doc> {
        if (q.isBlank()) return recent(50)
        val esc = q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
        return query("name LIKE ? ESCAPE '\\' OR title LIKE ? ESCAPE '\\'",
            arrayOf("%$esc%", "%$esc%"), "lastOpened DESC, name COLLATE NOCASE ASC LIMIT 100")
    }
    fun library(): List<Doc> = query("(type='EPUB' AND inLibrary>=0) OR inLibrary=1", null, "lastOpened DESC, name COLLATE NOCASE ASC")
    fun libraryFlag(uri: String): Int =
        readableDatabase.rawQuery("SELECT inLibrary FROM docs WHERE uri=?", arrayOf(uri)).use {
            if (it.moveToFirst()) it.getInt(0) else 0 }
    fun isInLibrary(uri: String): Boolean = libraryFlag(uri) == 1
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
    fun groups(): List<Group> {
        val out = mutableListOf<Group>()
        readableDatabase.rawQuery(
            "SELECT g.id,g.label,g.cover_doc_id,g.created,(SELECT COUNT(*) FROM group_books gb JOIN docs d ON d.uri=gb.doc_id WHERE gb.group_id=g.id) FROM groups g ORDER BY g.label COLLATE NOCASE ASC", null).use { c ->
            while (c.moveToNext()) out.add(Group(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", c.getLong(3), c.getInt(4)))
        }
        return out
    }
    fun createGroup(label: String, firstUri: String? = null): Long {
        val v = ContentValues().apply { put("label", label.trim().ifBlank { "Untitled group" })
            put("cover_doc_id", firstUri ?: ""); put("created", System.currentTimeMillis()) }
        val id = writableDatabase.insert("groups", null, v)
        if (id > 0 && firstUri != null) addToGroup(id, firstUri)
        return id
    }
    fun renameGroup(id: Long, label: String) {
        writableDatabase.execSQL("UPDATE groups SET label=? WHERE id=?",
            arrayOf(label.trim().ifBlank { "Untitled group" }, id))
    }
    fun deleteGroup(id: Long) {
        writableDatabase.beginTransaction()
        try {
            writableDatabase.delete("group_books", "group_id=?", arrayOf(id.toString()))
            writableDatabase.delete("groups", "id=?", arrayOf(id.toString()))
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
    }
    fun addToGroup(groupId: Long, uri: String) {
        setInLibrary(uri)
        val next = readableDatabase.rawQuery(
            "SELECT COALESCE(MAX(added_order),0)+1 FROM group_books WHERE group_id=?",
            arrayOf(groupId.toString())).use { if (it.moveToFirst()) it.getLong(0) else 1L }
        val v = ContentValues().apply { put("group_id", groupId); put("doc_id", uri); put("added_order", next) }
        writableDatabase.insertWithOnConflict("group_books", null, v, SQLiteDatabase.CONFLICT_IGNORE)
        // cover stays the first book ever added; only fill when empty
        writableDatabase.execSQL(
            "UPDATE groups SET cover_doc_id=? WHERE id=? AND (cover_doc_id='' OR cover_doc_id IS NULL)",
            arrayOf(uri, groupId))
    }
    fun removeFromGroup(groupId: Long, uri: String) {
        writableDatabase.delete("group_books", "group_id=? AND doc_id=?", arrayOf(groupId.toString(), uri))
        // if the cover book left, cover falls to the next-earliest remaining book
        writableDatabase.execSQL(
            """UPDATE groups SET cover_doc_id=COALESCE((SELECT doc_id FROM group_books
               WHERE group_id=? ORDER BY added_order ASC LIMIT 1),'')
               WHERE id=? AND cover_doc_id=?""", arrayOf(groupId, groupId, uri))
    }
    fun groupDocs(groupId: Long): List<Doc> {
        val uris = mutableListOf<String>()
        readableDatabase.rawQuery(
            "SELECT doc_id FROM group_books WHERE group_id=? ORDER BY added_order ASC",
            arrayOf(groupId.toString())).use { c -> while (c.moveToNext()) uris.add(c.getString(0)) }
        return uris.mapNotNull { get(it) }
    }
    fun removeFromLibrary(uri: String) {
        // -1 = explicitly removed: hides even EPUBs (auto-included by type at 0)
        // from the All listing. Group memberships, progress and bookmarks are
        // deliberately KEPT; removing from a group is its own explicit action.
        writableDatabase.execSQL("UPDATE docs SET inLibrary=-1 WHERE uri=?", arrayOf(uri))
    }
    fun pruneTree(treeUri: String, seen: Set<String>) { // treeUri='allfiles' prunes whole-storage scan set
        if (seen.isEmpty()) return // empty-walk guard: never prune on an empty scan
        val existing = query("treeUri=?", arrayOf(treeUri), null).map { it.uri }
        val gone = existing.filter { it !in seen }
        writableDatabase.beginTransaction()
        try {
            gone.forEach { uri ->
                // no orphans: memberships/bookmarks die with the doc, covers re-point
                val gids = mutableListOf<Long>()
                readableDatabase.rawQuery("SELECT group_id FROM group_books WHERE doc_id=?", arrayOf(uri))
                    .use { c -> while (c.moveToNext()) gids.add(c.getLong(0)) }
                writableDatabase.delete("group_books", "doc_id=?", arrayOf(uri))
                writableDatabase.delete("bookmarks", "uri=?", arrayOf(uri))
                writableDatabase.delete("docs", "uri=?", arrayOf(uri))
                gids.forEach { gid ->
                    writableDatabase.execSQL(
                        """UPDATE groups SET cover_doc_id=COALESCE((SELECT gb.doc_id FROM group_books gb
                           JOIN docs d ON d.uri=gb.doc_id WHERE gb.group_id=? ORDER BY gb.added_order ASC LIMIT 1),'')
                           WHERE id=? AND cover_doc_id=?""", arrayOf(gid, gid, uri))
                }
            }
            cleanupOrphans()
            writableDatabase.setTransactionSuccessful()
        } finally { writableDatabase.endTransaction() }
    }
    fun cleanupOrphans() {
        // heal rows orphaned by older prunes; covers fall to earliest live member
        writableDatabase.execSQL("DELETE FROM group_books WHERE doc_id NOT IN (SELECT uri FROM docs)")
        writableDatabase.execSQL("DELETE FROM bookmarks WHERE uri NOT IN (SELECT uri FROM docs)")
        writableDatabase.execSQL(
            """UPDATE groups SET cover_doc_id=COALESCE((SELECT gb.doc_id FROM group_books gb
               JOIN docs d ON d.uri=gb.doc_id WHERE gb.group_id=groups.id ORDER BY gb.added_order ASC LIMIT 1),'')
               WHERE cover_doc_id<>'' AND cover_doc_id NOT IN (SELECT uri FROM docs)""")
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
