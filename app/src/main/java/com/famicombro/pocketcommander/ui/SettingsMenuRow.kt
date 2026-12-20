package com.famicombro.pocketcommander.ui

import com.famicombro.pocketcommander.ui.theme.pocketColors

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsMenuRow(
    label: String, icon: Int?, focused: Boolean, modifier: Modifier = Modifier,
    detail: String? = null, checked: Boolean? = null, selected: Boolean = false,
    trailing: String? = null, singleChoice: Boolean = false, onChoose: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val ink = if (focused) pocketColors.onCursor else colors.onSurface
    val action = when {
        onChoose == null -> Modifier
        checked != null -> Modifier.toggleable(checked, role = Role.Checkbox) { onChoose() }
        singleChoice -> Modifier.selectable(selected, role = Role.RadioButton) { onChoose() }
        else -> Modifier.clickable(role = Role.Button, onClick = onChoose)
    }
    Row(
        modifier.fillMaxWidth()
            .then(action).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(label, color = ink, style = if (onChoose == null) MaterialTheme.typography.titleSmall
                else MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, color = ink, style = MaterialTheme.typography.bodySmall)
        }
        if (trailing != null) {
            Text(trailing, color = ink, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 8.dp).widthIn(max = 180.dp),
                maxLines = LocalFontSize.current.detailLines, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        if (checked != null || selected) {
            Box(Modifier.padding(start = 8.dp).size(28.dp), contentAlignment = Alignment.Center) {
                if (checked != null) Checkbox(checked, onCheckedChange = null)
                else Text("✓", color = ink)
            }
        }
    }
}
