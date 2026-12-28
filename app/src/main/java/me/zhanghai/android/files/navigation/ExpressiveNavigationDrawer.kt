/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.navigation

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.GitHubUpdater
import me.zhanghai.android.files.localshare.LocalShareManager
import me.zhanghai.android.files.recyclebin.RecycleBinManager
import me.zhanghai.android.files.storage.analyzer.StorageAnalyzerActivity
import me.zhanghai.android.files.ui.compose.FiletalinoExpressiveTheme
import me.zhanghai.android.files.util.createIntent

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun ExpressiveNavigationDrawerContent(
    listener: NavigationItem.Listener,
    currentPath: Path?,
    isPersistentTablet: Boolean = false
) {
    FiletalinoExpressiveTheme {
        val context = LocalContext.current
        // Observe live data ticks so drawer updates immediately when storage/cloud/trash/links change
        val navTick by NavigationItemListLiveData.observeAsState()
        val recycleCount by RecycleBinManager.itemCountLiveData.observeAsState(0)
        val activeLinks by LocalShareManager.linksLiveData.observeAsState(emptyList())
        val availableUpdate by GitHubUpdater.availableUpdateLiveData.observeAsState()

        val sections = remember(navTick, currentPath, recycleCount, activeLinks.size, availableUpdate) {
            buildExpressiveDrawerSections()
        }

        val isDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val drawerShape = if (isPersistentTablet) {
            RoundedCornerShape(0.dp)
        } else {
            RoundedCornerShape(topEnd = 28.dp, bottomEnd = 28.dp)
        }
        val drawerSurfaceColor = MaterialTheme.colorScheme.surfaceContainerLow.copy(
            alpha = if (isDark) 0.94f else 0.96f
        )
        val glassBorder = if (isDark) Color(0x28FFFFFF) else Color(0x55FFFFFF)

        Surface(
            modifier = Modifier
                .width(304.dp)
                .fillMaxHeight(),
            shape = drawerShape,
            color = drawerSurfaceColor,
            border = if (isPersistentTablet) null else BorderStroke(1.dp, glassBorder)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                // Scrollable body
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    // 1. Tonal Header Card with Filetalino logo + Storage summary bar
                    item(key = "header_card") {
                        val subtitle = sections.header.getSubtitle(context)
                        val progress = sections.header.getQuotaProgress() ?: 0
                        DrawerHeaderCard(
                            title = sections.header.getTitle(context),
                            subtitle = subtitle,
                            usedPercent = progress,
                            onClick = {
                                listener.launchIntent(StorageAnalyzerActivity::class.createIntent())
                                listener.closeNavigationDrawer()
                            }
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    // 2. Quick-Access 3-Chip Row (Downloads, Vault, Trash w/ count badge)
                    item(key = "quick_row") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QuickPillChip(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.Download,
                                label = "Downloads",
                                badgeCount = 0,
                                onClick = {
                                    sections.downloadsItem?.onClick(listener)
                                }
                            )
                            QuickPillChip(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.Lock,
                                label = "Vault",
                                badgeCount = 0,
                                onClick = {
                                    sections.safeVaultItem.onClick(listener)
                                }
                            )
                            QuickPillChip(
                                modifier = Modifier.weight(1f),
                                icon = Icons.Rounded.DeleteOutline,
                                label = "Trash",
                                badgeCount = recycleCount,
                                onClick = {
                                    sections.recycleBinItem.onClick(listener)
                                }
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // 3. STORAGE Section
                    item(key = "sec_storage") {
                        DrawerSectionLabel("Storage")
                    }
                    items(sections.storageItems, key = { "st_${it.id}" }) { item ->
                        val checked = currentPath != null && item.isChecked(listener)
                        DrawerPillRow(
                            item = item,
                            checked = checked,
                            listener = listener
                        )
                    }

                    // 4. CLOUD Section
                    item(key = "sec_cloud") {
                        DrawerSectionLabel("Cloud")
                    }
                    items(sections.cloudItems, key = { "cl_${it.id}" }) { item ->
                        val checked = currentPath != null && item.isChecked(listener)
                        DrawerPillRow(
                            item = item,
                            checked = checked,
                            listener = listener,
                            showQuotaBar = true
                        )
                    }
                    item(key = "add_storage_btn") {
                        AddStorageExpressiveRow(
                            label = sections.addStorageItem.getTitle(context),
                            onClick = { sections.addStorageItem.onClick(listener) }
                        )
                    }

                    // 5. CATEGORIES 2-Column Expressive Tile Grid
                    if (sections.categoryItems.isNotEmpty()) {
                        item(key = "sec_categories") {
                            DrawerSectionLabel("Categories")
                        }
                        val chunked = sections.categoryItems.chunked(2)
                        items(chunked, key = { row -> "cat_${row.first().id}" }) { pair ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                for (cat in pair) {
                                    val checked = currentPath != null && cat.isChecked(listener)
                                    CategoryExpressiveTile(
                                        modifier = Modifier.weight(1f),
                                        item = cat,
                                        checked = checked,
                                        listener = listener
                                    )
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    // 6. BOOKMARKS Section (if present)
                    if (sections.bookmarkItems.isNotEmpty()) {
                        item(key = "sec_bookmarks") {
                            DrawerSectionLabel("Bookmarks")
                        }
                        items(sections.bookmarkItems, key = { "bm_${it.id}" }) { item ->
                            val checked = currentPath != null && item.isChecked(listener)
                            DrawerPillRow(
                                item = item,
                                checked = checked,
                                listener = listener
                            )
                        }
                    }

                    // 7. TOOLS & SHARING Section
                    item(key = "sec_tools") {
                        DrawerSectionLabel("Tools & Sharing")
                    }
                    items(sections.toolItems, key = { "tool_${it.id}" }) { item ->
                        DrawerPillRow(
                            item = item,
                            checked = false,
                            listener = listener
                        )
                    }
                    items(sections.sharingItems, key = { "share_${it.id}" }) { item ->
                        DrawerPillRow(
                            item = item,
                            checked = false,
                            listener = listener,
                            badgeText = if (item == sections.sharingItems.firstOrNull() && activeLinks.isNotEmpty()) {
                                activeLinks.size.toString()
                            } else {
                                null
                            }
                        )
                    }
                }

                // 8. Pinned Footer (Settings & About) outside scroll area
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    FooterPillButton(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.Settings,
                        label = sections.settingsItem.getTitle(context),
                        hasUpdateDot = false,
                        onClick = { sections.settingsItem.onClick(listener) }
                    )
                    FooterPillButton(
                        modifier = Modifier.weight(1f),
                        icon = Icons.Rounded.Info,
                        label = sections.aboutItem.getTitle(context),
                        hasUpdateDot = availableUpdate != null,
                        onClick = { sections.aboutItem.onClick(listener) }
                    )
                }
            }
        }
    }
}

@Composable
private fun DrawerHeaderCard(
    title: String,
    subtitle: String?,
    usedPercent: Int,
    onClick: () -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val container = MaterialTheme.colorScheme.surfaceContainerHigh

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        shape = RoundedCornerShape(20.dp),
        color = container
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Brand folder-with-spark mini emblem
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    primary,
                                    primary.copy(alpha = 0.72f)
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painter = painterResource(id = R.drawable.ic_filetalino_foreground),
                        contentDescription = null,
                        tint = Color.Unspecified,
                        modifier = Modifier.size(44.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            LinearProgressIndicator(
                progress = { (usedPercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape),
                color = primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                strokeCap = StrokeCap.Round
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuickPillChip(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    badgeCount: Int,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Box {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                if (badgeCount > 0) {
                    Badge(
                        modifier = Modifier.align(Alignment.TopEnd),
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ) {
                        Text(
                            text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                            fontSize = 9.sp
                        )
                    }
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DrawerSectionLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp
        ),
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.88f),
        modifier = Modifier.padding(start = 10.dp, top = 12.dp, bottom = 4.dp)
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrawerPillRow(
    item: NavigationItem,
    checked: Boolean,
    listener: NavigationItem.Listener,
    showQuotaBar: Boolean = false,
    badgeText: String? = null
) {
    val context = LocalContext.current
    val title = remember(item, context) { item.getTitle(context) }
    val subtitle = remember(item, context) { item.getSubtitle(context) }
    val quotaProgress = remember(item) { item.getQuotaProgress() }
    val iconRes = item.iconDrawableRes

    val containerColor = if (checked) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        Color.Transparent
    }
    val contentColor = if (checked) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val iconTint = if (checked) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { item.onClick(listener) },
                onLongClick = { item.onLongClick(listener) }
            ),
        shape = RoundedCornerShape(14.dp),
        color = containerColor
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (iconRes != null) {
                    Icon(
                        painter = painterResource(id = iconRes),
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (checked) {
                                contentColor.copy(alpha = 0.8f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (!badgeText.isNullOrBlank()) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            if (showQuotaBar && quotaProgress != null) {
                Spacer(modifier = Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = { (quotaProgress / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 34.dp)
                        .height(4.dp)
                        .clip(CircleShape),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    strokeCap = StrokeCap.Round
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AddStorageExpressiveRow(
    label: String,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CategoryExpressiveTile(
    modifier: Modifier,
    item: NavigationItem,
    checked: Boolean,
    listener: NavigationItem.Listener
) {
    val context = LocalContext.current
    val title = remember(item, context) { item.getTitle(context) }
    val iconRes = item.iconDrawableRes

    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { item.onClick(listener) },
                onLongClick = { item.onLongClick(listener) }
            ),
        shape = RoundedCornerShape(16.dp),
        color = if (checked) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(id = iconRes),
                    contentDescription = null,
                    tint = if (checked) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Medium
                ),
                color = if (checked) {
                    MaterialTheme.colorScheme.onSecondaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FooterPillButton(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    hasUpdateDot: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Box {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
                if (hasUpdateDot) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .align(Alignment.TopEnd)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
