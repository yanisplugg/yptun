package org.olcbox.app.ui.features.home.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CreateNewFolder
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.SpaceDashboard
import androidx.compose.material.icons.filled.SpaceDashboard
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreenAppBar(
    onHistoryClick: () -> Unit = {},
    showAppSettingsButton: Boolean = false,
    onAppSettingsClick: () -> Unit = {},
    showSplitTunnelingButton: Boolean = false,
    onSplitTunnelingClick: () -> Unit = {},
    onAddClick: () -> Unit = {},
    showOverflowMenu: Boolean = false,
    onDeleteUnreachable: () -> Unit = {},
    onDeleteDuplicates: () -> Unit = {},
    onDeleteAllSubscriptions: () -> Unit = {},
    onDeleteAllConfigs: () -> Unit = {},
    // Settings that change the home screen itself live in this menu, next to the list they affect.
    onListViewClick: (() -> Unit)? = null,
    onCreateGroupClick: (() -> Unit)? = null,
    // Desktop only: a way out of the app from the main window (the tray menu can be unavailable).
    onExitClick: (() -> Unit)? = null,
    simpleMode: Boolean = false,
    onToggleSimpleMode: (() -> Unit)? = null
) {
    var overflowExpanded by remember { mutableStateOf(false) }
    CenterAlignedTopAppBar(
        title = {
            Text(
                text = "YPtun",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        navigationIcon = {
            if (!simpleMode) {
                if (showAppSettingsButton) {
                    IconButton(onClick = onAppSettingsClick) {
                        Icon(
                            imageVector = Icons.Outlined.Settings,
                            contentDescription = "Application settings",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                } else {
                    IconButton(onClick = onHistoryClick) {
                        Icon(
                            imageVector = Icons.Outlined.History,
                            contentDescription = "History",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        actions = {
            if (!simpleMode) {
                if (showSplitTunnelingButton) {
                    IconButton(onClick = onSplitTunnelingClick) {
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = "Split tunneling",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
                IconButton(onClick = onAddClick) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = "Add configuration",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            if (onToggleSimpleMode != null) {
                val simpleLabel = org.olcbox.app.ui.i18n.LocalStrings.current.simpleModeShort
                val tint = if (simpleMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                val labelColor = if (simpleMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                if (onExitClick != null) {
                    val bgModifier = if (simpleMode) {
                        Modifier.background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                    } else {
                        Modifier
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .then(bgModifier)
                            .clickable(onClick = onToggleSimpleMode)
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Dashboard,
                            contentDescription = simpleLabel,
                            tint = tint,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = simpleLabel,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                lineHeight = 11.sp
                            ),
                            color = labelColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    IconButton(
                        onClick = onToggleSimpleMode,
                        colors = if (simpleMode) {
                            IconButtonDefaults.iconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                contentColor = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            IconButtonDefaults.iconButtonColors(
                                contentColor = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    ) {
                        Icon(
                            imageVector = if (simpleMode) Icons.Filled.SpaceDashboard else Icons.Outlined.SpaceDashboard,
                            contentDescription = simpleLabel
                        )
                    }
                }
            }
            if (onExitClick != null) {
                val exitLabel = org.olcbox.app.ui.i18n.LocalStrings.current.exitApp
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClick = onExitClick)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.PowerSettingsNew,
                        contentDescription = exitLabel,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = exitLabel,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            lineHeight = 11.sp
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            val hasViewItems = onListViewClick != null || onCreateGroupClick != null
            if (!simpleMode && (showOverflowMenu || hasViewItems)) {
                IconButton(onClick = { overflowExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "More",
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
                DropdownMenu(
                    expanded = overflowExpanded,
                    onDismissRequest = { overflowExpanded = false }
                ) {
                    val s = org.olcbox.app.ui.i18n.LocalStrings.current
                    onListViewClick?.let { open ->
                        DropdownMenuItem(
                            text = { Text(s.listViewTitle) },
                            leadingIcon = { Icon(Icons.Outlined.GridView, contentDescription = null) },
                            onClick = {
                                overflowExpanded = false
                                open()
                            }
                        )
                    }
                    onCreateGroupClick?.let { create ->
                        DropdownMenuItem(
                            text = { Text(s.createFolder) },
                            leadingIcon = { Icon(Icons.Outlined.CreateNewFolder, contentDescription = null) },
                            onClick = {
                                overflowExpanded = false
                                create()
                            }
                        )
                    }
                    if (showOverflowMenu) {
                        if (hasViewItems) {
                            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                            Text(
                                text = s.menuCleanupSection.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(org.olcbox.app.ui.i18n.LocalStrings.current.menuDeleteUnreachable) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                            onClick = {
                                overflowExpanded = false
                                onDeleteUnreachable()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(org.olcbox.app.ui.i18n.LocalStrings.current.menuDeleteDuplicates) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                            onClick = {
                                overflowExpanded = false
                                onDeleteDuplicates()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(org.olcbox.app.ui.i18n.LocalStrings.current.menuDeleteAllSubscriptions) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                            onClick = {
                                overflowExpanded = false
                                onDeleteAllSubscriptions()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(org.olcbox.app.ui.i18n.LocalStrings.current.menuDeleteAllConfigs) },
                            leadingIcon = { Icon(Icons.Outlined.Delete, contentDescription = null) },
                            onClick = {
                                overflowExpanded = false
                                onDeleteAllConfigs()
                            }
                        )
                    }
                }
            }
        }
    )
}
