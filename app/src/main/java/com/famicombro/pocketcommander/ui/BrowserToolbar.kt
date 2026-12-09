package com.famicombro.pocketcommander.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource

private data class ToolbarAction(val item: ToolbarItem, val label: Int, val icon: Int)

private val toolbarActions = listOf(
    ToolbarAction(ToolbarItem.HOME, R.string.home_title, R.drawable.ic_home),
    ToolbarAction(ToolbarItem.FAVORITES, R.string.favorite_menu, R.drawable.ic_favorite_star),
    ToolbarAction(ToolbarItem.SEARCH, R.string.browser_search, R.drawable.ic_toolbar_search),
    ToolbarAction(ToolbarItem.DISPLAY, R.string.browser_display, R.drawable.ic_toolbar_display),
    ToolbarAction(ToolbarItem.SETTINGS, R.string.browser_settings, R.drawable.ic_toolbar_settings)
)

@Composable
internal fun BrowserToolbar(
    active: PanelId,
    focused: ToolbarItem?,
    panelsEnabled: Boolean,
    showLabels: Boolean,
    folderPicker: Boolean = false,
    favoriteFocus: FocusRequester? = null,
    onAction: (ToolbarItem) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth
        val targetWidth = if (showLabels) (64 * LocalDensity.current.fontScale).coerceAtLeast(64f).dp else 48.dp
        val actions: @Composable (List<ToolbarAction>, Modifier) -> Unit = { group, modifier ->
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                group.forEach { action ->
                    val modifier = Modifier.weight(1f)
                    val button = if (action.item == ToolbarItem.FAVORITES && favoriteFocus != null) {
                        modifier.focusRequester(favoriteFocus)
                    } else modifier
                    ToolbarIcon(action, button, focused == action.item, showLabels,
                        enabled = !folderPicker || action.item != ToolbarItem.SEARCH
                    ) { onAction(action.item) }
                }
            }
        }
        val panels: @Composable () -> Unit = {
            Row {
                PanelId.entries.forEach { id ->
                    val label = stringResource(R.string.browser_panel_number, id.number)
                    val selected = active == id
                    val routedFocus = focused == if (id == PanelId.FIRST) ToolbarItem.FIRST else ToolbarItem.SECOND
                    val shape = RoundedCornerShape(6.dp)
                    Box(
                        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .selectable(selected, enabled = panelsEnabled, role = Role.Tab, onClick = {
                                onAction(if (id == PanelId.FIRST) ToolbarItem.FIRST else ToolbarItem.SECOND)
                            })
                            .semantics { contentDescription = label }
                            .toolbarFocus(routedFocus)
                            .padding(3.dp)
                            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, shape)
                            .border(if (selected) 2.dp else 1.dp, panelColor(id), shape)
                            .padding(horizontal = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(id.number.toString(), style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }

        Column {
            if (width >= targetWidth * toolbarActions.size + 96.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    actions(toolbarActions, Modifier.weight(1f))
                    panels()
                }
            } else {
                val columns = when {
                    width >= targetWidth * toolbarActions.size -> toolbarActions.size
                    width >= targetWidth * 3 -> 3
                    else -> 2
                }
                toolbarActions.chunked(columns).forEach { actions(it, Modifier.fillMaxWidth()) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { panels() }
            }
            val focusedAction = toolbarActions.firstOrNull { it.item == focused }
            if (focusedAction != null && showLabels && width < targetWidth * 2) {
                Text(stringResource(focusedAction.label), Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ToolbarIcon(action: ToolbarAction, modifier: Modifier, focused: Boolean, showLabel: Boolean,
    enabled: Boolean, onClick: () -> Unit
) {
    val label = stringResource(action.label)
    Column(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .toolbarFocus(focused)
            .semantics { contentDescription = label }
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        val ink = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.38f)
        Icon(painterResource(action.icon), contentDescription = null, modifier = Modifier.size(24.dp), tint = ink)
        if (showLabel) Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Modifier.toolbarFocus(focused: Boolean): Modifier =
    if (focused) border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
    else this
