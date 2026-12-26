package com.grimm.gryshelf

// Quiet background diagnostics (Director 2026-12-19): event-only append ring
// file capped 2MB, single background writer thread, no polling/sampling, no
// in-memory list, no document content or clear filenames. Surfaced only in
// Settings > Diagnostics; export goes to Downloads.
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

object BgLog {
    private const val CAP = 2L * 1024 * 1024
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, "gryshelf-bglog").apply { isDaemon = true }
    }
    @Volatile private var enabledCache: Boolean? = null
    @Volatile private var appCtx: Context? = null

    // Context-free logging for engine callbacks/paint (EditBus, OfficePreview)
    // which hold no Context. init() is called at OfficeActivity/OfficeRenderer
    // entry; before init, log(tag,msg) is a no-op rather than a crash.
    fun init(ctx: Context) { appCtx = ctx.applicationContext }
    fun log(tag: String, msg: String) { appCtx?.let { log(it, tag, msg) } }
    // Synchronous breadcrumb for native-crash-prone stages (saveAs):
    // async writer would lose the last stage on process death.
    fun logSync(tag: String, msg: String) { appCtx?.let { logSync(it, tag, msg) } }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("gryshelf", Context.MODE_PRIVATE)
    fun enabled(ctx: Context): Boolean =
        enabledCache ?: prefs(ctx).getBoolean("bglog", true).also { enabledCache = it }
    fun setEnabled(ctx: Context, on: Boolean) {
        enabledCache = on; prefs(ctx).edit().putBoolean("bglog", on).apply()
    }
    private fun logFile(ctx: Context) = File(ctx.filesDir, "bg.log")

    fun log(ctx: Context, tag: String, msg: String) {
        if (!enabled(ctx)) return
        val app = ctx.applicationContext
        val line = "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} pid=${Process.myPid()} [$tag] $msg\n"
        writer.execute {
            try {
                val f = logFile(app)
                if (f.length() > CAP) {
                    val tail = f.readBytes().takeLast((CAP / 2).toInt())
                    val nl = tail.indexOf('\n'.code.toByte())
                    f.writeBytes(if (nl >= 0) tail.drop(nl + 1).toByteArray() else tail.toByteArray())
                }
                f.appendText(line)
            } catch (_: Throwable) {}
        }
    }
    // Synchronous write for crash path: async writer races process death.
    fun logSync(ctx: Context, tag: String, msg: String) {
        try {
            val line = "${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())} pid=${Process.myPid()} [$tag] $msg\n"
            logFile(ctx).appendText(line)
        } catch (_: Throwable) {}
    }
    fun clear(ctx: Context) { writer.execute { try { logFile(ctx).delete() } catch (_: Throwable) {} } }

    fun exportToDownloads(ctx: Context): String? {
        val text = try { logFile(ctx).readText() } catch (_: Throwable) { "" }
        val name = "gryshelf-log-" +
            SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".log"
        return try {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/GryShelf")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return null
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                    ?: return null
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                ctx.contentResolver.update(uri, values, null, null)
                "Downloads/GryShelf/$name"
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS), "GryShelf").apply { mkdirs() }
                File(dir, name).writeText(text); "Downloads/GryShelf/$name"
            }
        } catch (_: Throwable) { null }
    }
}
