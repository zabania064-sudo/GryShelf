package com.grimm.gryshelf

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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

// Palette D round 2 (Director 2026-12-19): ink bg w/ slate top-depth gradient,
// layered S1/S2 surfaces + hairline slate borders, serif display titles,
// small-caps section labels. Amber disciplined to <=3% of pixels: progress
// fill + active nav dot + selection ring ONLY. Everything else slate/paper.
object T {
    // AniTail Black (Director 2026-12-19): pure black, neutral grey surfaces,
    // white text; covers/thumbnails and colored file icons carry the color.
    val bg = Color(0xFF000000); val s1 = Color(0xFF0A0A0B); val s2 = Color(0xFF161618)
    val s3 = Color(0xFF1F1F22); val s4 = Color(0xFF2A2A2E)
    val outline = Color(0xFF26262A); val outlineStrong = Color(0xFF3A3A40)
    val text = Color(0xFFFFFFFF); val text2 = Color(0xFFC9C9CE); val text3 = Color(0xFF8E8E96)
    val slate = Color(0xFF2A2A2E); val icon = Color(0xFFB9B9C0)
    val accent = Color(0xFFFFFFFF); val onAccent = Color(0xFF000000)
    val accentDim = Color(0x33FFFFFF); val danger = Color(0xFFF87171)
    val rChip = 8.dp; val rCard = 12.dp; val rHero = 16.dp
}
fun typeColor(type: String): Color = when (type) {
    "PDF" -> Color(0xFFE5484D); "DOCX" -> Color(0xFF2F6FDE); "XLSX" -> Color(0xFF1F9D55)
    "PPTX" -> Color(0xFFF0762B); "EPUB" -> Color(0xFF8B5CF6); "MD" -> Color(0xFF3A3A40)
    "TXT" -> Color(0xFF6E6E76); else -> Color(0xFF55555E)
}
// legacy aliases (Readers.kt) mapped to tokens
val Ink get() = T.bg; val Paper get() = T.text; val Dim get() = T.text3
val Panel get() = T.s2; val Line get() = T.outline

@Composable fun SerifTxt(s: String, size: Int = 20, color: Color = T.text, modifier: Modifier = Modifier, maxLines: Int = 1) {
    androidx.compose.foundation.text.BasicText(s, modifier, maxLines = maxLines,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        style = androidx.compose.ui.text.TextStyle(color = color, fontSize = size.sp,
            lineHeight = (size * 1.25).sp, fontWeight = FontWeight.SemiBold,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Serif))
}
@Composable fun SectionLabel(s: String) {
    // small-caps effect: uppercase + letter spacing, slate, never amber
    androidx.compose.foundation.text.BasicText(s.uppercase(),
        style = androidx.compose.ui.text.TextStyle(color = T.icon, fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold, letterSpacing = 2.2.sp))
}
@Composable fun pressScale(): Pair<MutableInteractionSource, Float> {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    return src to if (pressed) 0.97f else 1f
}

@Composable fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Box(Modifier.heightIn(min = 48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(999.dp)).background(if (selected) T.s4 else T.s1)
        .border(1.dp, if (selected) T.outlineStrong else T.outline, RoundedCornerShape(999.dp))
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Tab; this.selected = selected }
        .padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (selected) { Box(Modifier.size(5.dp).clip(RoundedCornerShape(999.dp)).background(T.accent)); Spacer(Modifier.width(7.dp)) }
            Txt(label, 13, if (selected) T.text else T.text2, bold = selected)
        }
    }
}

@Composable fun ProgressBar(pct: Int, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).semantics { contentDescription = "Progress $pct percent" }.clip(RoundedCornerShape(999.dp)).background(T.s4)) {
        if (pct > 0) Box(Modifier.fillMaxWidth(pct.coerceIn(0, 100) / 100f).fillMaxHeight()
            .clip(RoundedCornerShape(999.dp)).background(T.accent))
    }
}

fun typeIcon(type: String): GIcon = when (type) {
    "EPUB" -> GIcon.Book; "XLSX" -> GIcon.Sheet; "PPTX" -> GIcon.Slide
    "TXT", "MD" -> GIcon.Text; else -> GIcon.Doc
}
@Composable fun TypeBadge(type: String) {
    // WPS-style colored page badge, drawn, no trademark logos
    Box(Modifier.size(48.dp, 60.dp).clip(RoundedCornerShape(6.dp)).background(typeColor(type))) {
        Box(Modifier.align(Alignment.TopEnd).size(12.dp).background(Color(0x55FFFFFF)))
        Column(Modifier.fillMaxSize().padding(vertical = 7.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween) {
            Icon(typeIcon(type), Color.White, 22)
            Txt(type.take(4), 9, Color.White, bold = true)
        }
    }
}
@Composable fun IconBtn(kind: GIcon, desc: String, tint: Color = T.text2, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Column(Modifier.widthIn(min=48.dp).heightIn(min=48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(12.dp))
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Button; contentDescription = desc }
        .padding(horizontal=4.dp, vertical=4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(kind, tint, 20); Txt(desc, 9, tint, maxLines=1)
    }
}

@Composable fun MenuBtn(desc: String, onClick: () -> Unit) {
    // visible equivalent of long-press menus (HCI: no hidden-only actions)
    Box(Modifier.size(48.dp).clip(RoundedCornerShape(999.dp)).background(Color(0xB3000000))
        .clickable { onClick() }
        .semantics { role = Role.Button; contentDescription = desc },
        contentAlignment = Alignment.Center) { Icon(GIcon.More, T.text, 22) }
}

@Composable fun EmptyState(title: String, body: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(vertical = 40.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(GIcon.Book, T.text3, 44)
        Spacer(Modifier.height(16.dp)); Txt(title, 20, T.text, bold = true)
        Spacer(Modifier.height(8.dp)); Txt(body, 14, T.text2)
        if (action != null && onAction != null) {
            Spacer(Modifier.height(20.dp)); Btn(action, fill = true) { onAction() }
        }
    }
}

enum class GIcon { Home, Folder, Book, Plus, Search, Back, Check, Bookmark, Chevron, Refresh, Doc, Sheet, Slide, Text, List, Sun, Rotate, Share, Close, Minus, More, Gear, Pencil, Edit }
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
            GIcon.Gear -> { drawCircle(color, w*0.16f, p(12f,12f), style=stroke)
                line(12f to 3f,12f to 6f); line(12f to 18f,12f to 21f); line(3f to 12f,6f to 12f); line(18f to 12f,21f to 12f)
                line(5.6f to 5.6f,7.8f to 7.8f); line(16.2f to 16.2f,18.4f to 18.4f); line(18.4f to 5.6f,16.2f to 7.8f); line(7.8f to 16.2f,5.6f to 18.4f) }
            GIcon.Pencil, GIcon.Edit -> { line(16.5f to 4.5f,19.5f to 7.5f,8f to 19f,4f to 20f,5f to 16f, close=true); line(14.5f to 6.5f,17.5f to 9.5f) }
        }
    }
}
