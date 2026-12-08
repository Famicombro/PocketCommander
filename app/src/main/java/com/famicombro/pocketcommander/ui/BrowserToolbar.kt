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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.famicombro.pocketcommander.R
import androidx.compose.ui.res.stringResource

@Composable
internal fun BrowserToolbar(
    active: PanelId,
    focused: ToolbarItem?,
    panelsEnabled: Boolean = true,
    onSources: () -> Unit,
    onDisplay: () -> Unit,
    onSettings: () -> Unit,
    onPanel: (PanelId) -> Unit
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val actions: @Composable (Modifier) -> Unit = { modifier ->
            Row(modifier, verticalAlignment = Alignment.CenterVertically) {
                ToolbarAction(R.string.browser_sources, Modifier.weight(1f), focused == ToolbarItem.SOURCES, onSources)
                ToolbarAction(R.string.browser_display, Modifier.weight(1f), focused == ToolbarItem.DISPLAY, onDisplay)
                ToolbarAction(R.string.browser_settings, Modifier.weight(1f), focused == ToolbarItem.SETTINGS, onSettings)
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
                            .selectable(selected, enabled = panelsEnabled, role = Role.Tab, onClick = { onPanel(id) })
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

        if (maxWidth >= 248.dp) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                actions(Modifier.weight(1f))
                panels()
            }
        } else {
            Column {
                actions(Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { panels() }
            }
        }
    }
}

@Composable
private fun ToolbarAction(label: Int, modifier: Modifier, focused: Boolean, onClick: () -> Unit) {
    Box(
        modifier.sizeIn(minHeight = 48.dp).clickable(role = Role.Button, onClick = onClick)
            .toolbarFocus(focused)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            stringResource(label), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium
        )
    }
}

@Composable
private fun Modifier.toolbarFocus(focused: Boolean): Modifier =
    if (focused) border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
    else this
