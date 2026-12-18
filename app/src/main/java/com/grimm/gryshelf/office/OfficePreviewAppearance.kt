package com.grimm.gryshelf.office
// Forked from OpenPane v0.1.8 (Apache-2.0).

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** Colors for the viewer chrome and the canvas around the original document. */
@Immutable
data class OfficePreviewColors(
    val canvas: Color,
    val surface: Color,
    val content: Color,
    val secondaryContent: Color,
    val accent: Color,
    val divider: Color,
)

object OfficePreviewDefaults {
    /** The canvas uses a neutral gray suited to the current Material theme. */
    @Composable
    fun colors(
        canvas: Color = if (MaterialTheme.colorScheme.surface.luminance() < 0.35f)
            Color(0xFF2B3038) else Color(0xFFE9ECF0),
        surface: Color = MaterialTheme.colorScheme.surface,
        content: Color = MaterialTheme.colorScheme.onSurface,
        secondaryContent: Color = MaterialTheme.colorScheme.onSurfaceVariant,
        accent: Color = MaterialTheme.colorScheme.primary,
        divider: Color = MaterialTheme.colorScheme.outlineVariant,
    ) = OfficePreviewColors(canvas, surface, content, secondaryContent, accent, divider)
}

/** The currently displayed position and controls for a preview's custom bottom bar. */
class OfficePreviewNavigation internal constructor(
    val index: Int,
    val count: Int,
    val format: OfficeFormat,
    val zoomPercent: Int,
    val sheetName: String?,
    private val navigate: (Int) -> Unit,
    private val reset: () -> Unit,
) {
    /**
     * Selects a zero-based page, slide, or sheet. An out-of-range index has no effect.
     */
    fun goTo(index: Int) = navigate(index)

    fun resetZoom() = reset()
}
