package com.grimm.gryshelf

// TEMPORARY spike monitor (libreoffice-spike branch only, removable):
// file-backed log shared across main + :office processes, PSS/CPU sampling,
// spike flags. No network: app holds no INTERNET permission, so any engine
// network attempt is OS-blocked; we log TrafficStats deltas (must stay 0)
// and open-socket count from /proc/self/net/tcp{,6} as attempt evidence.
import android.app.ActivityManager
import android.content.Context
import android.net.TrafficStats
import android.os.Debug
import android.os.Process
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
    fun pssKb(ctx: Context): Long = try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        am.getProcessMemoryInfo(intArrayOf(Process.myPid()))[0].totalPss.toLong()
    } catch (_: Throwable) { Debug.getPss() }
    fun cpuMs(): Long = Process.getElapsedCpuTime()
    fun netBytes(): Long {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid); val tx = TrafficStats.getUidTxBytes(uid)
        return if (rx < 0 || tx < 0) -1 else rx + tx
    }
    fun openSockets(): Int = try {
        listOf("/proc/self/net/tcp", "/proc/self/net/tcp6").sumOf { p ->
            File(p).readLines().drop(1).count { it.isNotBlank() }
        }
    } catch (_: Throwable) { -1 }
    fun sample(ctx: Context, tag: String) {
        log(ctx, tag, "PSS=${pssKb(ctx) / 1024}MB cpuMs=${cpuMs()} netBytes=${netBytes()} sockets=${openSockets()}")
    }
    // Watchdog: sample every 2s while office doc open; flag spikes.
    @Volatile var watching = false
    fun startWatch(ctx: Context) {
        if (watching) return; watching = true
        val app = ctx.applicationContext
        Thread {
            var lastPss = 0L; var lastNet = netBytes(); var lastCpu = cpuMs(); var peak = 0L
            log(app, "watch", "start PSS=${pssKb(app) / 1024}MB net=$lastNet sockets=${openSockets()}")
            while (watching) {
                Thread.sleep(2000)
                val pss = pssKb(app) / 1024; val net = netBytes(); val cpu = cpuMs(); val sock = openSockets()
                if (pss > peak) peak = pss
                if (pss > 700) log(app, "SPIKE", "PSS=${pss}MB exceeds 700MB kill criteria")
                else if (lastPss > 0 && pss - lastPss > 150) log(app, "SPIKE", "PSS jumped ${lastPss}->${pss}MB in 2s")
                if (net >= 0 && lastNet >= 0 && net != lastNet) log(app, "SPIKE", "NETWORK bytes changed $lastNet->$net (should be impossible, no INTERNET perm)")
                // sockets count is netns-wide, informational only; TrafficStats UID delta is network evidence
                if (cpu - lastCpu > 1800) log(app, "SPIKE", "CPU saturated ${cpu - lastCpu}ms/2s")
                log(app, "sample", "PSS=${pss}MB peak=${peak}MB cpuDelta=${cpu - lastCpu}ms net=$net sockets=$sock")
                lastPss = pss; lastNet = net; lastCpu = cpu
            }
            log(app, "watch", "stop peakPSS=${peak}MB")
        }.apply { isDaemon = true; name = "spike-monitor" }.start()
    }
    fun stopWatch() { watching = false }
}
