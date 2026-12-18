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

// GryShelf design tokens (APDK S2 guide 2026-12-18): monochrome ramp + one accent.
// Contrast: textPrimary/bg 18.1, secondary 9.6, tertiary 6.1, accent/bg 10.1 (WCAG computed in guide).
object T {
    val bg = Color(0xFF0A0A0B); val s1 = Color(0xFF121214); val s2 = Color(0xFF17171A)
    val s3 = Color(0xFF1E1E22); val s4 = Color(0xFF26262C)
    val outline = Color(0xFF2A2A30); val outlineStrong = Color(0xFF3A3A42)
    val text = Color(0xFFF5F5F4); val text2 = Color(0xFFB4B4B8); val text3 = Color(0xFF8E8E96)
    val accent = Color(0xFF5EC8D8); val onAccent = Color(0xFF062A30)
    val accentDim = Color(0x295EC8D8); val danger = Color(0xFFF87171)
    val rChip = 8.dp; val rCard = 12.dp; val rHero = 16.dp
}
// legacy aliases (Readers.kt) mapped to tokens
val Ink get() = T.bg; val Paper get() = T.text; val Dim get() = T.text3
val Panel get() = T.s2; val Line get() = T.outline

@Composable fun pressScale(): Pair<MutableInteractionSource, Float> {
    val src = remember { MutableInteractionSource() }
    val pressed by src.collectIsPressedAsState()
    return src to if (pressed) 0.97f else 1f
}

@Composable fun Chip(label: String, selected: Boolean, onClick: () -> Unit) {
    val (src, scale) = pressScale()
    Box(Modifier.heightIn(min = 48.dp).graphicsLayer(scaleX = scale, scaleY = scale)
        .clip(RoundedCornerShape(999.dp)).background(if (selected) T.accentDim else T.s3)
        .clickable(interactionSource = src, indication = null) { onClick() }
        .semantics { role = Role.Tab; this.selected = selected }
        .padding(horizontal = 16.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
        Txt(label, 13, if (selected) T.accent else T.text2, bold = selected)
    }
}

@Composable fun ProgressBar(pct: Int, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).semantics { contentDescription = "Progress $pct percent" }.clip(RoundedCornerShape(999.dp)).background(T.s4)) {
        if (pct > 0) Box(Modifier.fillMaxWidth(pct.coerceIn(0, 100) / 100f).fillMaxHeight()
            .clip(RoundedCornerShape(999.dp)).background(T.accent))
    }
}

@Composable fun TypeBadge(type: String) {
    Box(Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(T.s3),
        contentAlignment = Alignment.Center) {
        Txt(type.take(4), 10, T.accent, bold = true)
    }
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

enum class GIcon { Home, Folder, Book, Plus, Search, Back, Check, Bookmark, Chevron }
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
        }
    }
}
