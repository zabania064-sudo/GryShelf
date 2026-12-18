package com.grimm.gryshelf

// Monitor (kept in v0.5, was the LibreOffice spike monitor): file-backed log
// shared across main + :office processes, PSS/CPU sampling, spike flags.
// No network: app holds no INTERNET permission, so any engine network attempt
// is OS-blocked; TrafficStats UID deltas (must stay 0) are the evidence.
//
// PSS sampler fix (v0.5): the spike used
// ActivityManager.getProcessMemoryInfo(pid)[0].totalPss. That call is
// documented as expensive, is throttled/cached by the system on some OEM
// builds, and can return stale or zeroed values for rapid polling, which
// makes a 2s watchdog untrustworthy. Debug.getMemoryInfo(MemoryInfo) fills
// the same Debug.MemoryInfo for our own process directly, unthrottled;
// totalPss (KB) is the proportional set size. We cross-check with VmRSS
// from /proc/self/status (resident, always >= PSS) so a broken sampler is
// visible in the log instead of silently reading low.
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object SpikeMonitor {
    private fun logFile(ctx: Context) = File(ctx.filesDir, "spike-monitor.log")
    private fun fmt() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    @Synchronized fun log(ctx: Context, tag: String, msg: String) {
        try {
            val f = logFile(ctx)
            if (f.length() > 512 * 1024) f.writeText(f.readText().takeLast(256 * 1024))
            f.appendText("${fmt().format(Date())} pid=${Process.myPid()} [$tag] $msg\n")
        } catch (_: Throwable) {}
    }
    fun read(ctx: Context): String = try { logFile(ctx).readText().takeLast(60_000) } catch (_: Throwable) { "(no monitor log yet)" }
    fun clear(ctx: Context) { try { logFile(ctx).delete() } catch (_: Throwable) {} }

    fun pssKb(): Long = try {
        val mi = Debug.MemoryInfo()
        Debug.getMemoryInfo(mi)
        mi.totalPss.toLong() // KB, own process, unthrottled
    } catch (_: Throwable) { -1 }
    fun rssKb(): Long = try {
        File("/proc/self/status").readLines()
            .firstOrNull { it.startsWith("VmRSS:") }
            ?.filter { it.isDigit() }?.toLong() ?: -1
    } catch (_: Throwable) { -1 }
    fun cpuMs(): Long = Process.getElapsedCpuTime()
    fun netBytes(): Long {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid); val tx = TrafficStats.getUidTxBytes(uid)
        return if (rx < 0 || tx < 0) -1 else rx + tx
    }
    fun sample(ctx: Context, tag: String) {
        log(ctx, tag, "PSS=${pssKb() / 1024}MB RSS=${rssKb() / 1024}MB " +
            "nativeHeap=${Debug.getNativeHeapAllocatedSize() / 1048576}MB cpuMs=${cpuMs()} netBytes=${netBytes()}")
    }

    // Shareable export: MediaStore Downloads (user-visible, no permission on
    // API 29+) instead of the restricted Android/data folder, plus a share
    // intent through FileProvider for sending the log anywhere.
    fun exportToDownloads(ctx: Context): String? {
        val text = read(ctx)
        val name = "gryshelf-monitor-" +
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
        } catch (t: Throwable) { log(ctx, "monitor", "export failed $t"); null }
    }
    fun shareIntent(ctx: Context): Intent? = try {
        val out = File(ctx.cacheDir, "gryshelf-monitor.log")
        out.writeText(read(ctx))
        val uri: Uri = androidx.core.content.FileProvider.getUriForFile(
            ctx, "com.grimm.gryshelf.files", out)
        Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "GryShelf monitor log")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    } catch (t: Throwable) { log(ctx, "monitor", "share failed $t"); null }

    // Watchdog: sample every 2s while office doc open; flag spikes.
    // Generation counter so stop+start cannot leave two samplers running.
    @Volatile private var watchGen = 0
    fun startWatch(ctx: Context) {
        val gen = ++watchGen
        val app = ctx.applicationContext
        Thread {
            var lastPss = 0L; var lastNet = netBytes(); var lastCpu = cpuMs(); var peak = 0L
            log(app, "watch", "start PSS=${pssKb() / 1024}MB RSS=${rssKb() / 1024}MB net=$lastNet")
            while (watchGen == gen) {
                Thread.sleep(2000)
                if (watchGen != gen) break
                val pss = pssKb() / 1024; val rss = rssKb() / 1024
                val net = netBytes(); val cpu = cpuMs()
                if (pss > peak) peak = pss
                if (pss > 700) log(app, "SPIKE", "PSS=${pss}MB exceeds 700MB kill criteria")
                else if (lastPss > 0 && pss - lastPss > 150) log(app, "SPIKE", "PSS jumped ${lastPss}->${pss}MB in 2s")
                if (net >= 0 && lastNet >= 0 && net != lastNet) log(app, "SPIKE", "NETWORK bytes changed $lastNet->$net (should be impossible, no INTERNET perm)")
                if (cpu - lastCpu > 1800) log(app, "SPIKE", "CPU saturated ${cpu - lastCpu}ms/2s")
                log(app, "sample", "PSS=${pss}MB peak=${peak}MB RSS=${rss}MB cpuDelta=${cpu - lastCpu}ms net=$net")
                lastPss = pss; lastNet = net; lastCpu = cpu
            }
            log(app, "watch", "stop peakPSS=${peak}MB")
        }.apply { isDaemon = true; name = "gryshelf-monitor" }.start()
    }
    fun stopWatch() { watchGen++ }
}
