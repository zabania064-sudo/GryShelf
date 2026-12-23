package com.grimm.gryshelf

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Brief #2 palette (Grimm picks 2026-12-23): Black Basalt base, Bone text,
// Glacier Blue accent in exactly 3 spots per screen. See DESIGN.md.
object T {
    // Dark elevation front-lighter: bg darkest, sheet lightest.
    val bg = Color(0xFF121212); val s1 = Color(0xFF1A1A1A); val s2 = Color(0xFF242424)
    val s4 = Color(0xFF2E2E2E)
    val outline = Color(0xFF2E2E2E); val outlineStrong = Color(0xFF3A3A3A)
    // Bone text, tinted muted (never pure grey); Glacier accent; Ember danger.
    val text = Color(0xFFF7F3E8); val text2 = Color(0xFFC9C2B4); val text3 = Color(0xFF9A9484)
    val icon = Color(0xFFC9C2B4)
    val accent = Color(0xFFB8E2F2); val onAccent = Color(0xFF1A1A1A); val danger = Color(0xFFE4632A)
}
// Mockup tokens extracted 2026-12-19 from gryshelf-redesign-mockup.html CSS
// (AniTail Black overrides applied). 1 CSS px = 1 dp/sp. Every screen reads
// these constants; no screen invents its own sizes (token-extraction gate).
// v0.7.5: unreferenced tokens pruned (boxed radii/pads the de-box retired);
// every entry below has at least one live reference.
object Tok {
    val brandTitle = 17; val screenTitle = 24; val brandSub = 10
    val tileGap = 8.dp; val tilePadV = 12.dp; val tileLabel = 11
    val histGap = 14.dp; val histCoverW = 52.dp; val histCoverH = 74.dp
    val histTitle = 14; val histMeta = 11; val progressH = 4.dp
    val libGapX = 12.dp; val libGapY = 14.dp; val coverTitle = 13
    val segBtnPadV = 8.dp
    val editCoverW = 46.dp; val editCoverH = 64.dp
    val editTitle = 14; val editMeta = 11
    val toolBtn = 36.dp
    val formulaText = 13
    val editorTitle = 15; val editorSub = 10
    val navIcon = 24; val navLabel = 12
    val searchPadV = 14.dp; val searchText = 15
}
// mockup .badge[data-t] exact (gryshelf-redesign-mockup.html)
fun typeColor(type: String): Color = when (type) {
    "PDF" -> Color(0xFFC07A6B); "DOCX" -> Color(0xFF7FA8C9); "XLSX" -> Color(0xFF7FB08E)
    "PPTX" -> Color(0xFFC98A6B); "EPUB" -> Color(0xFFA79BC4); "MD" -> Color(0xFF9A9484)
    "TXT" -> Color(0xFFB8B2A4); else -> Color(0xFF9A9484)
}
// legacy aliases (Readers.kt) mapped to tokens
val Ink get() = T.bg; val Paper get() = T.text; val Dim get() = T.text3

@Composable fun SerifTxt(s: String, size: Int = 20, color: Color = T.text, modifier: Modifier = Modifier, maxLines: Int = 1) {
    androidx.compose.foundation.text.BasicText(s, modifier, maxLines = maxLines,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        style = androidx.compose.ui.text.TextStyle(color = color, fontSize = size.sp,
            lineHeight = (size * 1.25).sp, fontWeight = FontWeight.SemiBold,
            fontFamily = androidx.compose.ui.text.font.FontFamily.SansSerif, letterSpacing = (-0.2).sp))
}
@Composable fun SectionLabel(s: String) {
    // small-caps effect: uppercase + letter spacing, neutral grey
    androidx.compose.foundation.text.BasicText(s.uppercase(),
        style = androidx.compose.ui.text.TextStyle(color = T.icon, fontSize = 11.sp,
            fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp))
}
@Composable fun pressScale(): Pair<MutableInteractionSource, Float> {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    return src to if (pressed) 0.97f else 1f
}

// v0.8.1: selection chip, Bone fill selected, raised unselected.
@Composable fun Chip(label: String, selected: Boolean, fillWidth: Boolean = true, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Box((if (fillWidth) Modifier.fillMaxWidth() else Modifier).heightIn(min = 48.dp)
        .graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(999.dp)).background(if (selected) T.text else T.s2)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Tab; this.selected = selected }
        .padding(horizontal = 18.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Txt(label, 14, if (selected) T.onAccent else T.text, bold = selected)
    }
}

// Flat word-tab row over one hairline; no seg container.
@Composable fun SegRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), content = content)
}

@Composable fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(T.outline))
}

// Action chip: primary Glacier 52dp/17sp (same as Btn fill), secondary Bone-on-s4 48dp.
@Composable fun WordAction(label: String, modifier: Modifier = Modifier,
                          primary: Boolean = false, danger: Boolean = false,
                          enabled: Boolean = true, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    val bg = when { !enabled -> T.s1; primary -> T.accent; else -> T.s4 }
    val fg = when { !enabled -> T.text3; danger -> T.danger; primary -> T.onAccent; else -> T.text }
    Box(modifier.heightIn(min = if (primary) 52.dp else 48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(if (primary) 14.dp else 999.dp)).background(bg)
        .clickable(interactionSource = src, indication = null, enabled = enabled) { onClick() }
        .semantics { role = Role.Button; contentDescription = label }
        .padding(horizontal = 14.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Txt(label, if (primary) 17 else 15, fg, bold = primary || danger, maxLines = 1)
    }
}

@Composable fun ToggleChip(label: String, on: Boolean, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Row(Modifier.heightIn(min = 48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(999.dp)).background(T.s2)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Switch; selected = on; contentDescription = "$label ${if (on) "on" else "off"}" }
        .padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt(if (on) "On" else "Off", 14, T.text, bold = true)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(44.dp, 26.dp).clip(RoundedCornerShape(999.dp))
            .background(if (on) T.accent else T.s4)) {
            Box(Modifier.align(if (on) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 3.dp).size(20.dp).clip(RoundedCornerShape(999.dp))
                .background(if (on) T.onAccent else T.text2))
        }
    }
}

// Proper dialogue window (AlertDialog shape): one raised surface, title,
// short body text, then caller content ending in right-aligned word
// actions.
@Composable fun DialogueWindow(title: String, body: String? = null,
                              onDismiss: () -> Unit,
                              content: @Composable ColumnScope.() -> Unit) {
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().widthIn(max = 420.dp)
            .clip(RoundedCornerShape(28.dp)).background(T.s2)
            .padding(horizontal = 24.dp, vertical = 22.dp)) {
            Txt(title, 20, T.text, bold = true, maxLines = 2)
            if (!body.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp)); Txt(body, 14, T.text2)
            }
            content()
        }
    }
}

@Composable fun ProgressBar(pct: Int, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(Tok.progressH).semantics { contentDescription = "Progress $pct percent" }.clip(RoundedCornerShape(999.dp)).background(T.s4)) {
        if (pct > 0) Box(Modifier.fillMaxWidth(pct.coerceIn(0, 100) / 100f).fillMaxHeight()
            .clip(RoundedCornerShape(999.dp)).background(T.accent))
    }
}

fun typeIcon(type: String): GIcon = when (type) {
    "EPUB" -> GIcon.Book; "XLSX" -> GIcon.Sheet; "PPTX" -> GIcon.Slide
    "TXT", "MD" -> GIcon.Text; else -> GIcon.Doc
}
@Composable fun TypeBadge(type: String, compact: Boolean = false,
                           w: androidx.compose.ui.unit.Dp = 48.dp,
                           h: androidx.compose.ui.unit.Dp = 60.dp) {
    // Bone/Glacier duotone page; file type survives as one muted dot.
    Box(Modifier.size(w, h).clip(RoundedCornerShape(8.dp)).background(T.s2)) {
        Box(Modifier.align(Alignment.TopEnd).size(12.dp).background(T.s4))
        if (compact) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Icon(typeIcon(type), T.text, 22)
        } else Column(Modifier.fillMaxSize().padding(vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween) {
            Icon(typeIcon(type), T.text, 22)
            Txt(type.take(4), 9, T.text2, bold = true)
        }
        Box(Modifier.align(Alignment.BottomEnd).padding(5.dp).size(7.dp)
            .clip(RoundedCornerShape(999.dp)).background(typeColor(type)))
    }
}
@Composable fun IconBtn(kind: GIcon, desc: String, tint: Color = T.text2, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Box(Modifier.size(48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Button; contentDescription = desc },
        contentAlignment = Alignment.Center) {
        // v0.8.2: bare glyph, no box/pill; 48dp hit stays invisible.
        Icon(kind, tint, 24)
    }
}


// v0.8.2 editor actions (Grimm: "make it as icon", no boxes): bare Lucide-style
// glyph + tiny caption, selected = Glacier glyph + dot, 48dp invisible hit.
@Composable fun IconAction(kind: GIcon, label: String, selected: Boolean = false,
                          tint: Color? = null, caption: Boolean = true, selectable: Boolean = false,
                          enabled: Boolean = true, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    val fg = when { !enabled -> T.text3; tint != null -> tint
        selected -> T.accent; else -> T.text2 }
    Column(Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp)
        .graphicsLayer(scaleX = scale, scaleY = scale)
        .clickable(interactionSource = src, indication = null, enabled = enabled) { onClick() }
        .semantics(mergeDescendants = true) { role = Role.Button; contentDescription = label; if (selectable) this.selected = selected }
        .padding(horizontal = 4.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Icon(kind, fg, 22)
        if (caption) Txt(label, 10, fg, bold = selected, maxLines = 1)
        Box(Modifier.size(4.dp).clip(RoundedCornerShape(999.dp))
            .background(if (selected) T.accent else Color.Transparent))
    }
}
// Dialogue action: icon + small text, right-aligned row, no pill.
@Composable fun DialogIconAction(kind: GIcon, label: String, tint: Color = T.text,
                                bold: Boolean = false, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Row(Modifier.heightIn(min = 48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics(mergeDescendants = true) { role = Role.Button; contentDescription = label }
        .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(kind, tint, 20); Spacer(Modifier.width(5.dp))
        Txt(label, 14, tint, bold = bold, maxLines = 1)
    }
}

@Composable fun MenuBtn(desc: String, onClick: () -> Unit) {
    // visible equivalent of long-press menus (HCI: no hidden-only actions)
    Box(Modifier.size(48.dp).clickable { onClick() }
        .semantics { role = Role.Button; contentDescription = desc },
        contentAlignment = Alignment.Center) {
        // plain glyph over covers; offset dark copy is a halo, not a pill
        Box(contentAlignment = Alignment.Center) {
            Box(Modifier.offset(x = 1.dp, y = 1.dp)) { Icon(GIcon.More, Color(0xCC000000), 20) }
            Icon(GIcon.More, T.text, 20)
        }
    }
}

@Composable fun EmptyState(title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().heightIn(min = 340.dp).padding(vertical = 32.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(88.dp).clip(RoundedCornerShape(999.dp)).background(T.s2),
            contentAlignment = Alignment.Center) { Icon(GIcon.Book, T.text2, 48) }
        Spacer(Modifier.height(18.dp)); Txt(title, 20, T.text, bold = true)
        if (body.isNotBlank()) { Spacer(Modifier.height(8.dp)); Txt(body, 14, T.text2) }
        if (action != null && onAction != null) {
            Spacer(Modifier.height(20.dp)); Btn(action, Modifier.widthIn(min = 200.dp), fill = true) { onAction() }
        }
    }
}

enum class GIcon { Home, Folder, Book, Plus, Search, Back, Check, Bookmark, Chevron, Refresh, Doc, Sheet, Slide, Text, List, Sun, Rotate, Share, Close, Minus, More, Gear, Pencil, Edit, Clock, Grid, Save, Trash, Note, Ink, Highlight, Sign, Form, Keyboard, Undo, Redo, AlignLeft, AlignCenter, AlignRight, Bullet, Numbered, Copy, Cut, Paste, Backspace, Enter, ZoomIn, ZoomOut, Square }
@Composable fun Icon(kind: GIcon, color: Color, size: Int = 24) {
    Canvas(Modifier.size(size.dp)) {
        val w = this.size.width; val h = this.size.height
        fun p(x: Float, y: Float) = androidx.compose.ui.geometry.Offset(x * w / 24f, y * h / 24f)
        val stroke = Stroke(width = w * 0.075f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun line(vararg pts: Pair<Float, Float>, close: Boolean = false) {
            val path = Path().apply {
                moveTo(p(pts[0].first, pts[0].second).x, p(pts[0].first, pts[0].second).y)
                pts.drop(1).forEach { lineTo(p(it.first, it.second).x, p(it.first, it.second).y) }
                if (close) close()
            }
            drawPath(path, color, style = stroke)
        }
        when (kind) {
            GIcon.Home -> { line(4f to 11f, 12f to 4f, 20f to 11f); line(6f to 9.5f, 6f to 20f, 18f to 20f, 18f to 9.5f); line(10f to 20f, 10f to 14f, 14f to 14f, 14f to 20f) }
            GIcon.Folder -> { line(3f to 7f, 9f to 7f, 11f to 9.5f, 21f to 9.5f, 21f to 19f, 3f to 19f, close = true) }
            GIcon.Book -> { line(5f to 4f, 5f to 20f); line(9f to 4f, 9f to 20f); line(5f to 4f, 9f to 4f); line(5f to 20f, 9f to 20f)
                line(12f to 5f, 16f to 5f, 16f to 20f, 12f to 20f, close = true); line(18.5f to 6f, 21f to 7f, 18f to 20f) }
            GIcon.Plus -> { line(12f to 5f, 12f to 19f); line(5f to 12f, 19f to 12f) }
            GIcon.Search -> { drawCircle(color, w * 0.30f, p(11f, 11f), style = stroke); line(16f to 16f, 21f to 21f) }
            GIcon.Back -> line(15f to 5f, 8f to 12f, 15f to 19f)
            GIcon.Chevron -> line(9f to 5f, 16f to 12f, 9f to 19f)
            GIcon.Check -> line(4f to 12.5f, 9.5f to 18f, 20f to 6f)
            GIcon.Bookmark -> line(7f to 4f, 17f to 4f, 17f to 20f, 12f to 15.5f, 7f to 20f, close = true)
            GIcon.Refresh -> { drawArc(color, -40f, 290f, false, p(5f,5f), androidx.compose.ui.geometry.Size(w*14f/24f,h*14f/24f), style=stroke); line(19f to 3f, 19f to 8f, 14f to 8f) }
            GIcon.Doc -> { line(7f to 3f, 14f to 3f, 18f to 7f, 18f to 21f, 7f to 21f, close=true); line(14f to 3f, 14f to 7f, 18f to 7f); line(10f to 12f, 15f to 12f); line(10f to 16f, 15f to 16f) }
            GIcon.Sheet -> { line(4f to 4f, 20f to 4f, 20f to 20f, 4f to 20f, close=true); line(4f to 9.3f, 20f to 9.3f); line(4f to 14.6f, 20f to 14.6f); line(9.3f to 4f, 9.3f to 20f); line(14.6f to 4f, 14.6f to 20f) }
            GIcon.Slide -> { line(3f to 5f, 21f to 5f, 21f to 16f, 3f to 16f, close=true); line(12f to 16f, 12f to 20f); line(7f to 21f, 17f to 21f) }
            GIcon.Text -> { line(5f to 6f, 19f to 6f); line(5f to 11f, 19f to 11f); line(5f to 16f, 14f to 16f) }
            GIcon.List -> { line(8f to 6f, 20f to 6f); line(8f to 12f, 20f to 12f); line(8f to 18f, 20f to 18f); line(4f to 6f, 4.1f to 6f); line(4f to 12f, 4.1f to 12f); line(4f to 18f, 4.1f to 18f) }
            GIcon.Sun -> { drawCircle(color, w*0.18f, p(12f,12f), style=stroke); line(12f to 3f,12f to 6f); line(12f to 18f,12f to 21f); line(3f to 12f,6f to 12f); line(18f to 12f,21f to 12f) }
            GIcon.Rotate -> { drawArc(color, 40f, 280f, false, p(5f,5f), androidx.compose.ui.geometry.Size(w*14f/24f,h*14f/24f), style=stroke); line(5f to 3f,5f to 8f,10f to 8f) }
            GIcon.Share -> { line(12f to 15f,12f to 4f); line(7f to 8f,12f to 3f,17f to 8f); line(5f to 13f,5f to 20f,19f to 20f,19f to 13f) }
            GIcon.Close -> { line(6f to 6f,18f to 18f); line(18f to 6f,6f to 18f) }
            GIcon.Minus -> line(5f to 12f,19f to 12f)
            GIcon.More -> { drawCircle(color, w*0.055f, p(12f,5f)); drawCircle(color, w*0.055f, p(12f,12f)); drawCircle(color, w*0.055f, p(12f,19f)) }
            GIcon.Gear -> {
                // cog: 8 filled teeth around a ring with a punched center hole
                val cog = Path().apply {
                    fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
                    val cx = w / 2f; val cy = h / 2f
                    val rOut = w * 0.46f; val rValley = w * 0.35f
                    for (i in 0 until 8) {
                        val a = i * Math.PI / 4.0
                        val pts = listOf(
                            a - 0.30 to rValley, a - 0.16 to rOut,
                            a + 0.16 to rOut, a + 0.30 to rValley)
                        for ((ang, r) in pts) {
                            val x = cx + (r * kotlin.math.cos(ang)).toFloat()
                            val y = cy + (r * kotlin.math.sin(ang)).toFloat()
                            if (i == 0 && ang == pts[0].first) moveTo(x, y) else lineTo(x, y)
                        }
                    }
                    close()
                    addOval(androidx.compose.ui.geometry.Rect(
                        cx - w * 0.17f, cy - h * 0.17f, cx + w * 0.17f, cy + h * 0.17f))
                }
                drawPath(cog, color)
            }
            GIcon.Clock -> { drawCircle(color, w*0.36f, p(12f,12f), style=stroke); line(12f to 7f, 12f to 12f, 15.5f to 14f) }
            GIcon.Grid -> { line(4f to 4f, 10.5f to 4f, 10.5f to 10.5f, 4f to 10.5f, close=true); line(13.5f to 4f, 20f to 4f, 20f to 10.5f, 13.5f to 10.5f, close=true); line(4f to 13.5f, 10.5f to 13.5f, 10.5f to 20f, 4f to 20f, close=true); line(13.5f to 13.5f, 20f to 13.5f, 20f to 20f, 13.5f to 20f, close=true) }

            GIcon.Save -> { line(5f to 3f, 16f to 3f, 19f to 6f, 19f to 21f, 5f to 21f, close=true); line(8f to 3f, 8f to 9f, 15f to 9f, 15f to 3f); line(8f to 21f, 8f to 14f, 16f to 14f, 16f to 21f) }
            GIcon.Trash -> { line(4f to 6f, 20f to 6f); line(9f to 6f, 9f to 4f, 15f to 4f, 15f to 6f); line(6f to 6f, 7f to 20f, 17f to 20f, 18f to 6f); line(10f to 10f, 10f to 16f); line(14f to 10f, 14f to 16f) }
            GIcon.Note -> { line(6f to 3f, 15f to 3f, 19f to 7f, 19f to 21f, 6f to 21f, close=true); line(15f to 3f, 15f to 7f, 19f to 7f); line(9.5f to 12f, 15.5f to 12f); line(9.5f to 16f, 13.5f to 16f) }
            GIcon.Ink -> { line(17f to 3f, 21f to 7f, 10f to 18f, 5f to 19f, 6f to 14f, close=true); line(14.5f to 5.5f, 18.5f to 9.5f); line(4f to 21f, 12f to 21f) }
            GIcon.Highlight -> { line(14f to 4f, 20f to 10f, 11f to 19f, 6f to 19f, 6f to 14f, close=true); line(12f to 6f, 18f to 12f); line(4f to 21f, 20f to 21f) }
            GIcon.Sign -> { line(3f to 17f, 7f to 9f, 10f to 15f, 13f to 7f, 15f to 14f, 18f to 10f, 21f to 13f); line(3f to 20.5f, 21f to 20.5f) }
            GIcon.Form -> { line(6f to 4f, 18f to 4f, 18f to 21f, 6f to 21f, close=true); line(9f to 3f, 15f to 3f, 15f to 6f, 9f to 6f, close=true); line(9f to 11f, 10.2f to 12.2f, 12.5f to 9.8f); line(14f to 11f, 16f to 11f); line(9f to 16f, 16f to 16f) }
            GIcon.Keyboard -> { line(2.5f to 6f, 21.5f to 6f, 21.5f to 18f, 2.5f to 18f, close=true); line(6f to 10f, 6.1f to 10f); line(10f to 10f, 10.1f to 10f); line(14f to 10f, 14.1f to 10f); line(18f to 10f, 18.1f to 10f); line(7f to 14.5f, 17f to 14.5f) }
            GIcon.Undo -> { line(8f to 5f, 4f to 9f, 8f to 13f); line(4f to 9f, 14f to 9f); drawArc(color, -90f, 180f, false, p(8f,9f), androidx.compose.ui.geometry.Size(w*12f/24f,h*12f/24f), style=stroke) }
            GIcon.Redo -> { line(16f to 5f, 20f to 9f, 16f to 13f); line(20f to 9f, 10f to 9f); drawArc(color, -90f, -180f, false, p(4f,9f), androidx.compose.ui.geometry.Size(w*12f/24f,h*12f/24f), style=stroke) }
            GIcon.AlignLeft -> { line(4f to 6f, 20f to 6f); line(4f to 10f, 14f to 10f); line(4f to 14f, 20f to 14f); line(4f to 18f, 14f to 18f) }
            GIcon.AlignCenter -> { line(4f to 6f, 20f to 6f); line(7f to 10f, 17f to 10f); line(4f to 14f, 20f to 14f); line(7f to 18f, 17f to 18f) }
            GIcon.AlignRight -> { line(4f to 6f, 20f to 6f); line(10f to 10f, 20f to 10f); line(4f to 14f, 20f to 14f); line(10f to 18f, 20f to 18f) }
            GIcon.Bullet -> { line(9f to 6f, 20f to 6f); line(9f to 12f, 20f to 12f); line(9f to 18f, 20f to 18f); drawCircle(color, w*0.045f, p(4.5f,6f)); drawCircle(color, w*0.045f, p(4.5f,12f)); drawCircle(color, w*0.045f, p(4.5f,18f)) }
            GIcon.Numbered -> { line(10f to 6f, 20f to 6f); line(10f to 12f, 20f to 12f); line(10f to 18f, 20f to 18f); line(4f to 4.5f, 6f to 4.5f, 6f to 7.5f); line(4f to 10.5f, 6f to 10.5f, 4f to 13.5f, 6f to 13.5f); line(4.5f to 16.5f, 6f to 16.5f, 4.5f to 19.5f, 6f to 19.5f) }
            GIcon.Copy -> { line(9f to 9f, 20f to 9f, 20f to 20f, 9f to 20f, close=true); line(5f to 15f, 5f to 4f, 16f to 4f, 16f to 6f) }
            GIcon.Cut -> { drawCircle(color, w*0.13f, p(6f,6f), style=stroke); drawCircle(color, w*0.13f, p(6f,18f), style=stroke); line(8.5f to 7.5f, 20f to 19f); line(8.5f to 16.5f, 20f to 5f) }
            GIcon.Paste -> { line(6f to 5f, 18f to 5f, 18f to 21f, 6f to 21f, close=true); line(9f to 3f, 15f to 3f, 15f to 7f, 9f to 7f, close=true); line(9.5f to 12f, 14.5f to 12f); line(9.5f to 16f, 14.5f to 16f) }
            GIcon.Backspace -> { line(9f to 5f, 20f to 5f, 20f to 19f, 9f to 19f, 3f to 12f, close=true); line(12f to 9.5f, 17f to 14.5f); line(17f to 9.5f, 12f to 14.5f) }
            GIcon.Enter -> { line(20f to 5f, 20f to 13f, 6f to 13f); line(10f to 8f, 5f to 13f, 10f to 18f) }
            GIcon.ZoomIn -> { drawCircle(color, w*0.30f, p(11f,11f), style=stroke); line(16f to 16f, 21f to 21f); line(11f to 8f, 11f to 14f); line(8f to 11f, 14f to 11f) }
            GIcon.ZoomOut -> { drawCircle(color, w*0.30f, p(11f,11f), style=stroke); line(16f to 16f, 21f to 21f); line(8f to 11f, 14f to 11f) }
            GIcon.Square -> line(5f to 5f, 19f to 5f, 19f to 19f, 5f to 19f, close=true)
            GIcon.Pencil, GIcon.Edit -> { line(16.5f to 4.5f,19.5f to 7.5f,8f to 19f,4f to 20f,5f to 16f, close=true); line(14.5f to 6.5f,17.5f to 9.5f) }
        }
    }
}
