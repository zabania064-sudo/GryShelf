package com.grimm.gryshelf

object Native {
    @Volatile var loadError: String? = null
    init {
        try { System.loadLibrary("gryshelf_core") }
        catch (t: Throwable) { loadError = "${t.javaClass.name}: ${t.message}"; ErrLog.add("native-load", t) }
    }
    external fun nativeVersion(): String
    external fun nativeEpubMeta(path: String): String
    external fun nativeEpubChapter(path: String, href: String): String
    external fun nativeExtractEntry(path: String, entry: String, out: String): Boolean
    external fun nativeDocx(path: String): String
    external fun nativeXlsx(path: String): String
    external fun nativePptx(path: String): String
    external fun nativeMakeEpub(spec: String, out: String): String
    fun version(): String = if (loadError != null) "core FAILED: $loadError" else try { nativeVersion() } catch (t: Throwable) { ErrLog.add("native-version", t); "core error: ${t.message}" }
}

object ErrLog {
    private val items = mutableListOf<String>()
    @Synchronized fun add(source: String, t: Throwable) {
        val trace = t.stackTrace.take(6).joinToString("\n") { "  at $it" }
        items.add("[${System.currentTimeMillis()}] $source: ${t.javaClass.name}: ${t.message}\n$trace")
        if (items.size > 100) items.removeAt(0)
    }
    @Synchronized fun add(source: String, msg: String) { items.add("[${System.currentTimeMillis()}] $source: $msg"); if (items.size > 100) items.removeAt(0) }
    @Synchronized fun all(): String = if (items.isEmpty()) "(no errors logged)" else items.joinToString("\n\n")
    @Synchronized fun count(): Int = items.size
}
