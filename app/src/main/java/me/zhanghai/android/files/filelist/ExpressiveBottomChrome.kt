/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.filelist

import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.NoteAdd
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingActionButtonMenu
import androidx.compose.material3.FloatingActionButtonMenuItem
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleFloatingActionButton
import androidx.compose.material3.ToggleFloatingActionButtonDefaults.animateIcon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import me.zhanghai.android.files.ui.compose.FiletalinoExpressiveTheme

enum class ExpressiveBottomTab(val label: String, val icon: ImageVector) {
    BROWSE("Browse", Icons.Rounded.Folder),
    CLOUD("Cloud", Icons.Rounded.Cloud),
    RULES("Rules", Icons.Rounded.AutoAwesome),
    SEARCH("Search", Icons.Rounded.Search)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun ExpressiveBottomChrome(
    selectedTab: ExpressiveBottomTab,
    showNavBar: Boolean,
    showFab: Boolean,
    isBarVisible: Boolean,
    hasActiveTransfers: Boolean,
    fabExpanded: Boolean,
    onFabExpandedChange: (Boolean) -> Unit,
    onTabClick: (ExpressiveBottomTab) -> Unit,
    onCreateFolder: () -> Unit,
    onCreateFile: () -> Unit,
    onAddCloudStorage: () -> Unit
) {
    FiletalinoExpressiveTheme {
        val context = LocalContext.current
        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val glassBorder = if (isDark) Color(0x33FFFFFF) else Color(0x66FFFFFF)
        val toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(
            alpha = if (isDark) 0.88f else 0.90f
        )

        Box(modifier = Modifier.fillMaxSize()) {
            // Dismiss scrim only when FAB menu is open; otherwise touches pass through to RecyclerView
            if (fabExpanded) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = if (isDark) 0.28f else 0.14f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) { onFabExpandedChange(false) }
                )
            }

            // Floating M3 Expressive HorizontalFloatingToolbar (Bottom-Start)
            AnimatedVisibility(
                visible = showNavBar && isBarVisible && !fabExpanded,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, bottom = 14.dp, end = 92.dp),
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
            ) {
                HorizontalFloatingToolbar(
                    expanded = true,
                    shape = CircleShape,
                    colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                        toolbarContainerColor = toolbarContainerColor,
                        toolbarContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier.border(
                        border = BorderStroke(1.dp, glassBorder),
                        shape = CircleShape
                    )
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 4.dp)
                    ) {
                        for (tab in ExpressiveBottomTab.entries) {
                            val isSelected = tab == selectedTab
                            ExpressiveToolbarTabItem(
                                tab = tab,
                                selected = isSelected,
                                showBadgeDot = tab == ExpressiveBottomTab.CLOUD && hasActiveTransfers,
                                onClick = { onTabClick(tab) }
                            )
                        }
                    }
                }
            }

            // Expressive FloatingActionButtonMenu + ToggleFloatingActionButton (Bottom-End)
            AnimatedVisibility(
                visible = showFab && (isBarVisible || fabExpanded || !showNavBar),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 12.dp, bottom = 10.dp),
                enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
                exit = slideOutVertically(targetOffsetY = { it }) + fadeOut()
            ) {
                FloatingActionButtonMenu(
                    expanded = fabExpanded,
                    button = {
                        ToggleFloatingActionButton(
                            checked = fabExpanded,
                            onCheckedChange = { onFabExpandedChange(it) }
                        ) {
                            val imageVector by remember {
                                derivedStateOf {
                                    if (checkedProgress > 0.5f) Icons.Rounded.Close else Icons.Rounded.Add
                                }
                            }
                            Icon(
                                painter = rememberVectorPainter(imageVector),
                                contentDescription = if (fabExpanded) "Close actions" else "Create",
                                modifier = Modifier.animateIcon({ checkedProgress })
                            )
                        }
                    }
                ) {
                    FloatingActionButtonMenuItem(
                        onClick = {
                            onFabExpandedChange(false)
                            onCreateFolder()
                        },
                        icon = {
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = null)
                        },
                        text = { Text("New folder") }
                    )
                    FloatingActionButtonMenuItem(
                        onClick = {
                            onFabExpandedChange(false)
                            onCreateFile()
                        },
                        icon = {
                            Icon(Icons.Rounded.NoteAdd, contentDescription = null)
                        },
                        text = { Text("New file") }
                    )
                    FloatingActionButtonMenuItem(
                        onClick = {
                            onFabExpandedChange(false)
                            onAddCloudStorage()
                        },
                        icon = {
                            Icon(Icons.Rounded.CloudUpload, contentDescription = null)
                        },
                        text = { Text("Add cloud storage") }
                    )
                }
            }
        }
    }
}

@Composable
private fun ExpressiveToolbarTabItem(
    tab: ExpressiveBottomTab,
    selected: Boolean,
    showBadgeDot: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (selected) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = Modifier
            .clip(CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (selected) 14.dp else 11.dp,
                vertical = 10.dp
            ),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                Icon(
                    imageVector = tab.icon,
                    contentDescription = tab.label,
                    tint = contentColor,
                    modifier = Modifier.size(22.dp)
                )
                if (showBadgeDot) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .align(Alignment.TopEnd)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
            AnimatedVisibility(
                visible = selected,
                enter = expandHorizontally() + fadeIn(),
                exit = shrinkHorizontally() + fadeOut()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = contentColor,
                        maxLines = 1
                    )
                }
            }
        }
    }
}
