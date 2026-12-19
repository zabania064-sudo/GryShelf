package com.grimm.gryshelf

// LibreOffice primary (v0.5): DOCX/XLSX/PPTX via OpenPane (LibreOfficeKit)
// in :office process, killed on close so native heap returns to system.
// Monitor overlay + log kept. Fallback WebView reader stays in main process.
import android.app.Activity
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.openpane.preview.OfficePreview
import com.openpane.preview.OfficePreviewColors
import java.io.File

class OfficeActivity : ComponentActivity() {
    private var startedAt = 0L
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startedAt = System.currentTimeMillis()
        val path = intent.getStringExtra("file") ?: run { finish(); return }
        val title = intent.getStringExtra("title") ?: File(path).name
        val docUri = intent.getStringExtra("uri") ?: ""
        val startPos = intent.getIntExtra("startPos", 0)
        val file = File(path)
        SpikeMonitor.log(this, "office", "open $title size=${file.length()} ext=${file.extension}")
        SpikeMonitor.sample(this, "office-open")
        SpikeMonitor.startWatch(this)
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            SpikeMonitor.log(applicationContext, "CRASH", "${e.javaClass.name}: ${e.message}")
            SpikeMonitor.stopWatch()
            prevHandler?.uncaughtException(t, e) ?: Process.killProcess(Process.myPid())
        }
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                background = T.bg, surface = T.s1, onSurface = T.text,
                primary = T.text, onPrimary = T.bg)) {
                var showLog by remember { mutableStateOf(false) }
                var logText by remember { mutableStateOf("") }
                var msg by remember { mutableStateOf("") }
                // chrome auto-hide 1.2s (top+bottom together); handle recovers it.
                // Scroll/center-tap hide is not exposed by OfficePreview, so the
                // timer + handle are the office chrome path (WebView has all three).
                var chromeVisible by remember { mutableStateOf(true) }
                var chromeTick by remember { mutableStateOf(0) }
                LaunchedEffect(chromeVisible, chromeTick, showLog) {
                    if (chromeVisible && !showLog) { kotlinx.coroutines.delay(1200); chromeVisible = false }
                }
                BackHandler { closeOffice() }
                Box(Modifier.fillMaxSize().background(T.bg)) {
                Column(Modifier.fillMaxSize().padding(8.dp)) {
                    if (chromeVisible) Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        IconBtn(GIcon.Back, "Back") { closeOffice() }
                        Column(Modifier.weight(1f)) {
                            Txt(title, 14, Paper, bold = true, maxLines = 1)
                            Txt("LibreOffice · monitor on", 10, Dim)
                        }
                        Btn(if (showLog) "Hide log" else "Monitor") {
                            showLog = !showLog; chromeTick++
                            if (showLog) logText = SpikeMonitor.read(this@OfficeActivity)
                        }
                    }
                    if (msg.isNotBlank() && chromeVisible) Txt(msg, 12, T.text2)
                    if (showLog) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState())
                            .background(T.s1).padding(8.dp)) {
                            Txt(logText.ifBlank { "(empty)" }, 10, T.text2)
                        }
                        Row {
                            Btn("Refresh") { logText = SpikeMonitor.read(this@OfficeActivity) }
                            Spacer(Modifier.width(8.dp))
                            Btn("Export to Downloads") {
                                val where = SpikeMonitor.exportToDownloads(this@OfficeActivity)
                                msg = if (where != null) "Saved to $where" else "Export failed, see log"
                                logText = SpikeMonitor.read(this@OfficeActivity)
                            }
                            Spacer(Modifier.width(8.dp))
                            Btn("Share log") {
                                val intent = SpikeMonitor.shareIntent(this@OfficeActivity)
                                if (intent != null) startActivity(
                                    android.content.Intent.createChooser(intent, "Share monitor log"))
                                else msg = "Share failed, see log"
                            }
                            Spacer(Modifier.width(8.dp))
                            Btn("Clear") { SpikeMonitor.clear(this@OfficeActivity); logText = "" }
                        }
                    }
                    OfficePreview(
                        file = file,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        colors = OfficePreviewColors(
                            canvas = T.bg, surface = T.s1, content = T.text,
                            secondaryContent = T.text2, accent = T.accent, divider = T.s2),
                        bottomBar = { nav ->
                            // progress bridge: persist position for main process
                            var restored by remember { mutableStateOf(false) }
                            LaunchedEffect(nav.count) {
                                if (!restored && nav.count > 0) {
                                    val target = startPos.coerceIn(0, nav.count - 1)
                                    if (target != nav.index) nav.goTo(target)
                                    if (target != startPos) SpikeMonitor.log(this@OfficeActivity, "office",
                                        "bookmark target $startPos out of range, clamped to $target of ${nav.count}")
                                    restored = true
                                }
                            }
                            LaunchedEffect(nav.index, nav.count) {
                                val pos = if (nav.count > 0) "${nav.index}/${nav.count}" else "${nav.index}"
                                try { File(filesDir, "office-progress.txt").writeText(docUri + "\n" + pos) } catch (_: Throwable) {}
                                SpikeMonitor.log(this@OfficeActivity, "office",
                                    "pos=$pos sheet=${nav.sheetName} zoom=${nav.zoomPercent}% openMs=${System.currentTimeMillis() - startedAt}")
                            }
                            if (chromeVisible) Row(Modifier.fillMaxWidth().padding(6.dp),
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Btn("Prev") { chromeTick++; nav.goTo(nav.index - 1) }
                                Spacer(Modifier.width(8.dp))
                                Txt("${nav.index + 1} / ${nav.count}" + (nav.sheetName?.let { " · $it" } ?: ""), 12, Dim)
                                Spacer(Modifier.width(8.dp))
                                Btn("Next") { chromeTick++; nav.goTo(nav.index + 1) }
                                Spacer(Modifier.weight(1f))
                                Btn("Zoom ${nav.zoomPercent}%") { chromeTick++; nav.resetZoom() }
                            }
                        })
                }
                if (!chromeVisible) Box(Modifier.align(androidx.compose.ui.Alignment.TopCenter)
                    .width(120.dp).height(48.dp)
                    .clickable { chromeVisible = true; chromeTick++ }
                    .semantics {
                        role = androidx.compose.ui.semantics.Role.Button
                        contentDescription = "Show reader controls" },
                    contentAlignment = androidx.compose.ui.Alignment.Center) {
                    Box(Modifier.width(36.dp).height(4.dp)
                        .background(T.s4, androidx.compose.foundation.shape.RoundedCornerShape(999.dp)))
                }
                }
            }
        }
    }
    private fun closeOffice() {
        SpikeMonitor.stopWatch()
        SpikeMonitor.sample(this, "office-close")
        SpikeMonitor.log(this, "office", "close, killing :office process pid=${Process.myPid()}")
        setResult(Activity.RESULT_OK)
        finish()
        // reclaim native heap: this process exists only for the engine
        Thread { Thread.sleep(150); Process.killProcess(Process.myPid()) }.start()
    }
    override fun onDestroy() {
        SpikeMonitor.stopWatch()
        super.onDestroy()
    }
}
