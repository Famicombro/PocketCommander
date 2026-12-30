package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.model.FileItem
import com.famicombro.pocketcommander.ui.theme.pocketColors

// All silhouettes share the same 48-unit drawing space.
internal enum class GridMark(private val data: String) {
    PLAIN(""),
    ARCHIVE("M20 9h5v3h-5z M24 12h5v3h-5z M20 15h5v3h-5z M24 18h5v3h-5z M20 21h5v3h-5z M21 25h6l2 9q0 2 -2 2h-6q-2 0 -2 -2z M22 31h4v2h-4z"),
    IMAGE("M13 34l7 -11 5 7 4 -5 7 9z M28 19a3 3 0 1 0 0 6a3 3 0 1 0 0 -6"),
    VIDEO("M19 18l15 9 -15 9z"),
    AUDIO("M22 18l10 -2v5l-7 1v10a5 4 0 1 1 -3 -4z"),
    APK("M13 32Q13 26 18 23L15 18L17 17L20 22Q24 20.5 28 22L31 17L33 18L30 23Q35 26 35 32Z M18 27h3v3h-3z M27 27h3v3h-3z"),
    TEXT("M15 19h18v3h-18z M15 25h18v3h-18z M15 31h12v3h-12z"),
    ROM(
        "M10 19h28v15H10Z M15 21.5h3V25h3.5v3H18v3.5h-3V28h-3.5v-3H15Z " +
            "M24 26.75a2.75 2.75 0 1 0 5.5 0a2.75 2.75 0 1 0 -5.5 0Z " +
            "M31 26.75a2.75 2.75 0 1 0 5.5 0a2.75 2.75 0 1 0 -5.5 0Z"
    );

    val path by lazy { PathParser().parsePathString(data).toPath().apply { fillType = PathFillType.EvenOdd } }
}

internal fun documentMark(item: FileItem): GridMark = when (item.fileExtension()?.lowercase()) {
    "zip", "7z", "rar", "tar", "gz", "xz", "bz2", "tgz" -> GridMark.ARCHIVE
    "apk" -> GridMark.APK
    "nes", "fds", "sfc", "smc", "gb", "gbc", "gba", "nds", "3ds", "n64", "v64", "z64",
    "gcm", "rvz", "wbfs", "gen", "smd", "sms", "gg", "pce", "ngp", "ngc", "rom" -> GridMark.ROM
    "mp3", "flac", "wav", "aac", "m4a", "opus", "ogg", "wma", "mid", "aiff" -> GridMark.AUDIO
    "txt", "md", "log", "ini", "cfg", "json", "xml", "html", "csv", "rtf", "doc", "docx", "odt", "pdf" -> GridMark.TEXT
    "svg", "tiff", "tif" -> GridMark.IMAGE
    else -> when (previewType(item, Preview.IMAGE.bit or Preview.VIDEO.bit)) {
        Preview.IMAGE -> GridMark.IMAGE
        Preview.VIDEO -> GridMark.VIDEO
        else -> when (item.mimeType?.substringBefore('/')) {
            "audio" -> GridMark.AUDIO
            "text" -> GridMark.TEXT
            else -> GridMark.PLAIN
        }
    }
}

internal fun symbolInk(face: Color) = if (face.luminance() > 0.18f)
    lerp(Color.Black, face, 0.16f) else lerp(Color.White, face, 0.08f)

@Composable
internal fun GridDocumentIcon(item: FileItem, focused: Boolean, iconDp: Int) {
    val mark = remember(item.name, item.mimeType) { documentMark(item) }
    val palette = pocketColors
    val scheme = MaterialTheme.colorScheme
    val background = if (focused) palette.cursor else scheme.surface
    Box(Modifier.size(iconDp.dp).drawWithCache {
        val unit = size.minDimension / 48f
        val base = lerp(palette.fileIcon, scheme.onSurface, 0.35f)
        val bg = background.luminance()
        val fg = base.luminance()
        val face = if ((maxOf(bg, fg) + 0.05f) / (minOf(bg, fg) + 0.05f) >= 3f) base
            else if (focused) palette.onCursor else scheme.onSurface
        val ink = symbolInk(face)
        val paper = PathParser().parsePathString("M12 3H28L40 15V41Q40 45 36 45H12Q8 45 8 41V7Q8 3 12 3Z").toPath()
        val fold = PathParser().parsePathString("M28 3V11Q28 15 32 15H40Z").toPath()
        val fill = Brush.verticalGradient(listOf(face, lerp(face, background, 0.13f)), 3f, 45f)
        onDrawBehind {
            withTransform({ scale(unit, unit, Offset.Zero) }) {
                drawPath(paper, fill)
                drawPath(fold, lerp(face, ink, 0.36f))
                if (mark != GridMark.PLAIN) drawPath(mark.path, ink)
            }
        }
    })
}
