package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// A heading shares the lazy item with the first file. Only the file is a cursor target.
@Composable
internal inline fun FileGroupRow(
    groups: GroupIndex?, id: String, previous: String?, key: String, navigation: PocketListCursor,
    content: @Composable () -> Unit
) {
    val header = groups?.header(id, previous)
    if (header == null) {
        content()
        return
    }
    DisposableEffect(navigation, key) {
        onDispose { navigation.clearHighlightHeight(key) }
    }
    Column {
        if (previous != null) HorizontalDivider(
            Modifier.padding(top = 4.dp), color = pocketColors.divider
        )
        Text(
            if (header.bucket == Bucket.EXTENSION) header.extension else stringResource(header.bucket.title),
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        Box(Modifier.onSizeChanged { navigation.setHighlightHeight(key, it.height) }) { content() }
    }
}
