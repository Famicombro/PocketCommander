package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import com.famicombro.pocketcommander.filesystem.SharedVolume

internal data class SearchScopeOption(
    val id: String, val label: String, val icon: Int, val roots: List<BrowserLocation.Shared>
)

internal fun searchScopeOptions(
    entries: List<HomeEntry>, mounted: List<SharedVolume>, allLabel: String
): List<SearchScopeOption> {
    val drives = entries.filter { it.group == HomeGroup.DRIVES }.map { entry ->
        val volume = (entry.location as? BrowserLocation.Shared)?.volume
        val root = mounted.firstOrNull { volume != null && it.matches(volume) }?.let { BrowserLocation.Shared(it) }
        val icon = when (entry.id) {
            "primary" -> R.drawable.ic_toolbar_sources
            "sd" -> R.drawable.ic_search_sd
            else -> R.drawable.ic_search_usb
        }
        SearchScopeOption(entry.id, entry.name, icon, listOfNotNull(root))
    }
    val all = mounted.distinctBy { it.root }.map { BrowserLocation.Shared(it) }
    return drives + SearchScopeOption("all", allLabel, R.drawable.ic_toolbar_search, all)
}

@Composable
internal fun SearchScopeMenu(
    scope: SearchSession.Scope, options: List<SearchScopeOption>,
    onCancel: () -> Unit, onNavigation: (PocketListCursor?) -> Unit, onChoose: (SearchScopeOption) -> Unit
) {
    val cursor = options.indexOfFirst { it.id == scope.focusedId }.coerceAtLeast(0)
    val list = rememberLazyListState()
    val navigation = rememberPocketListCursor(list, cursor.takeIf { options.isNotEmpty() })
    ReportPocketListCursor(navigation, onNavigation)
    Column(Modifier.fillMaxSize().padding(horizontal = 8.dp).pocketEnter(PocketMotion.Screen)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.browser_search_scope), Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge)
            TextButton(onClick = onCancel) { Text(stringResource(android.R.string.cancel)) }
        }
        LazyColumn(Modifier.weight(1f).pocketEdge(navigation, pocketColors.cursor).pocketScrollIndicator(list, sideGutter = 4.dp), state = list) {
            itemsIndexed(options, key = { _, option -> option.id }) { index, option ->
                val enabled = option.roots.isNotEmpty()
                val colors = MaterialTheme.colorScheme
                val color = if (navigation.accepts(index)) pocketColors.onCursor else colors.onSurface
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(enabled = enabled, role = Role.Button) { onChoose(option) }.padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(painterResource(option.icon), contentDescription = null, tint = color.copy(alpha = if (enabled) 1f else 0.5f))
                    Column {
                        Text(option.label, color = color)
                        if (!enabled) Text(stringResource(R.string.favorite_unavailable),
                            style = MaterialTheme.typography.bodySmall, color = color)
                    }
                }
            }
        }
    }
}
