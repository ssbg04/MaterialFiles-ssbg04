/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.storage.StorageVolume
import android.text.format.Formatter
import androidx.annotation.DrawableRes
import androidx.annotation.Size
import androidx.annotation.StringRes
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.about.AboutActivity
import me.zhanghai.android.files.app.GitHubUpdater
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.compat.getDescriptionCompat
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.pathCompat
import me.zhanghai.android.files.file.JavaFile
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.ftpserver.FtpServerActivity
import me.zhanghai.android.files.localshare.LocalShareManager
import me.zhanghai.android.files.localshare.SharedLinksActivity
import me.zhanghai.android.files.provider.cloud.client.CloudQuotaCache
import me.zhanghai.android.files.recyclebin.RecycleBinActivity
import me.zhanghai.android.files.recyclebin.RecycleBinManager
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.settings.SettingsActivity
import me.zhanghai.android.files.settings.StandardDirectoryListActivity
import me.zhanghai.android.files.storage.AddStorageDialogActivity
import me.zhanghai.android.files.storage.CloudServer
import me.zhanghai.android.files.storage.FileSystemRoot
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.storage.analyzer.StorageAnalyzerActivity
import me.zhanghai.android.files.vault.SafeVaultActivity
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.isMounted
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.util.valueCompat

data class ExpressiveDrawerSections(
    val header: NavigationItem,
    val storageItems: List<NavigationItem>,
    val cloudItems: List<NavigationItem>,
    val addStorageItem: NavigationItem,
    val categoryItems: List<NavigationItem>,
    val bookmarkItems: List<NavigationItem>,
    val toolItems: List<NavigationItem>,
    val sharingItems: List<NavigationItem>,
    val recycleBinItem: NavigationItem,
    val settingsItem: NavigationItem,
    val aboutItem: NavigationItem,
    val downloadsItem: NavigationItem?,
    val safeVaultItem: NavigationItem
)

fun buildExpressiveDrawerSections(): ExpressiveDrawerSections {
    val allStorages = Settings.STORAGES.valueCompat.filter { it.isVisible }
    val localStorages = mutableListOf<NavigationItem>()
    allStorages.filter { it.linuxPath != null }.mapTo(localStorages) {
        if (it.path != null) PathStorageItem(it) else IntentStorageItem(it)
    }
    if (Environment::class.supportsExternalStorageManager()) {
        localStorages.addAll(storageVolumeItems)
    }
    val remoteStorages = allStorages.filter { it.linuxPath == null }.map {
        if (it.path != null) PathStorageItem(it) else IntentStorageItem(it)
    }
    val stdDirs = standardDirectoryItems
    val downloads = stdDirs.firstOrNull {
        it is StandardDirectoryItem && it.id == R.string.navigation_standard_directory_downloads.toLong()
    } ?: stdDirs.firstOrNull()
    val tools = toolMenuItems
    val sharing = sharingMenuItems
    val sys = systemMenuItems
    return ExpressiveDrawerSections(
        header = DrawerHeaderItem(),
        storageItems = localStorages,
        cloudItems = remoteStorages,
        addStorageItem = AddStorageItem(),
        categoryItems = stdDirs,
        bookmarkItems = bookmarkDirectoryItems,
        toolItems = tools,
        sharingItems = sharing,
        recycleBinItem = sys[0],
        settingsItem = sys[1],
        aboutItem = sys[2],
        downloadsItem = downloads,
        safeVaultItem = tools[1]
    )
}

val navigationItems: List<NavigationItem?>
    get() =
        mutableListOf<NavigationItem?>().apply {
            add(DrawerHeaderItem())

            val allStorages = Settings.STORAGES.valueCompat.filter { it.isVisible }
            val localStorages = allStorages.filter { it.linuxPath != null }.map {
                if (it.path != null) PathStorageItem(it) else IntentStorageItem(it)
            }
            val remoteStorages = allStorages.filter { it.linuxPath == null }.map {
                if (it.path != null) PathStorageItem(it) else IntentStorageItem(it)
            }

            // Storage section (Internal storage, Root, SD/USB)
            add(SectionHeaderItem("Storage"))
            addAll(localStorages)
            if (Environment::class.supportsExternalStorageManager()) {
                addAll(storageVolumeItems)
            }

            // Cloud & Network section
            add(null)
            add(SectionHeaderItem("Cloud"))
            addAll(remoteStorages)
            add(AddStorageItem())

            // Categories section
            val standardDirectoryItems = standardDirectoryItems
            if (standardDirectoryItems.isNotEmpty()) {
                add(null)
                add(SectionHeaderItem("Categories"))
                addAll(standardDirectoryItems)
            }

            // Bookmarks section (if any)
            val bookmarkDirectoryItems = bookmarkDirectoryItems
            if (bookmarkDirectoryItems.isNotEmpty()) {
                add(null)
                add(SectionHeaderItem("Bookmarks"))
                addAll(bookmarkDirectoryItems)
            }

            // Tools section
            add(null)
            add(SectionHeaderItem("Tools"))
            addAll(toolMenuItems)

            // File sharing section
            add(null)
            add(SectionHeaderItem("File sharing"))
            addAll(sharingMenuItems)

            // System section
            add(null)
            add(SectionHeaderItem("System"))
            addAll(systemMenuItems)
        }

private class DrawerHeaderItem : NavigationItem() {
    override val id: Long = -1001L
    override val isDrawerHeader: Boolean = true
    override val iconRes: Int? = null

    override fun getTitle(context: Context): String = context.getString(R.string.app_name)

    override fun getSubtitle(context: Context): String? {
        val path = Environment.getExternalStorageDirectory().path
        return getStorageSubtitle(path, context)
    }

    override fun getQuotaProgress(): Int? {
        val path = Environment.getExternalStorageDirectory().path
        val total = JavaFile.getTotalSpace(path)
        if (total <= 0L) return null
        val free = JavaFile.getFreeSpace(path)
        val used = (total - free).coerceAtLeast(0L)
        return ((used * 100L) / total).toInt().coerceIn(0, 100)
    }

    override fun onClick(listener: Listener) {}
}

private class SectionHeaderItem(private val title: String) : NavigationItem() {
    override val id: Long = -2000L - title.hashCode().toLong()
    override val isSectionHeader: Boolean = true
    override val iconRes: Int? = null

    override fun getTitle(context: Context): String = title

    override fun onClick(listener: Listener) {}
}

private val storageItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        Settings.STORAGES.valueCompat.filter { it.isVisible }.map {
            if (it.path != null) PathStorageItem(it) else IntentStorageItem(it)
        }

private abstract class PathItem(val path: Path) : NavigationItem() {
    override fun isChecked(listener: Listener): Boolean = listener.currentPath == path

    override fun onClick(listener: Listener) {
        if (this is NavigationRoot) {
            listener.navigateToRoot(path)
        } else {
            listener.navigateTo(path)
        }
        listener.closeNavigationDrawer()
    }
}

private class PathStorageItem(
    private val storage: Storage
) : PathItem(storage.path!!), NavigationRoot {
    init {
        require(storage.isVisible)
    }

    override val id: Long
        get() = storage.id

    override val iconRes: Int
        @DrawableRes
        get() = storage.iconRes

    override fun getTitle(context: Context): String = storage.getName(context)

    override fun getSubtitle(context: Context): String? {
        if (storage is CloudServer) {
            val quota = CloudQuotaCache.getCached(storage.authority)
            if (quota != null && quota.usedBytes >= 0L) {
                val usedString = Formatter.formatShortFileSize(context, quota.usedBytes)
                return if (quota.totalBytes > 0L) {
                    val totalString = Formatter.formatShortFileSize(context, quota.totalBytes)
                    context.getString(R.string.cloud_storage_quota_format, usedString, totalString)
                } else {
                    context.getString(R.string.cloud_storage_quota_used_only_format, usedString)
                }
            }
            CloudQuotaCache.fetchAsync(storage.authority) {
                NavigationItemListLiveData.value = navigationItems
            }
            return null
        }
        return storage.linuxPath?.let { getStorageSubtitle(it, context) }
    }

    override fun getQuotaProgress(): Int? =
        if (storage is CloudServer) {
            CloudQuotaCache.getCached(storage.authority)?.progressPercent?.takeIf { it >= 0 }
        } else {
            null
        }

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(storage.createEditIntent())
        return true
    }

    override fun getName(context: Context): String = getTitle(context)
}

private class IntentStorageItem(
    private val storage: Storage
) : NavigationItem() {
    init {
        require(storage.isVisible)
    }

    override val id: Long
        get() = storage.id

    override val iconRes: Int
        @DrawableRes
        get() = storage.iconRes

    override fun getTitle(context: Context): String = storage.getName(context)

    override fun onClick(listener: Listener) {
        listener.launchIntent(storage.createIntent()!!)
        listener.closeNavigationDrawer()
    }

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(storage.createEditIntent())
        return true
    }
}

private val storageVolumeItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        StorageVolumeListLiveData.valueCompat.filter { !it.isPrimaryCompat && it.isMounted }
            .map { StorageVolumeItem(it) }

private class StorageVolumeItem(
    private val storageVolume: StorageVolume
) : PathItem(Paths.get(storageVolume.pathCompat)), NavigationRoot {
    override val id: Long
        get() = storageVolume.hashCode().toLong()

    override val iconRes: Int
        @DrawableRes
        get() = R.drawable.sd_card_icon_white_24dp

    override fun getTitle(context: Context): String = storageVolume.getDescriptionCompat(context)

    override fun getSubtitle(context: Context): String? =
        getStorageSubtitle(storageVolume.pathCompat, context)

    override fun getName(context: Context): String = getTitle(context)
}

private fun getStorageSubtitle(linuxPath: String, context: Context): String? {
    var totalSpace = JavaFile.getTotalSpace(linuxPath)
    val freeSpace: Long
    when {
        totalSpace != 0L -> freeSpace = JavaFile.getFreeSpace(linuxPath)
        linuxPath == FileSystemRoot.LINUX_PATH -> {
            // Root directory may not be an actual partition on legacy Android versions (can be
            // a ramdisk instead). On modern Android the system partition will be mounted as
            // root instead so let's try with the system partition again.
            // @see https://source.android.com/devices/bootloader/system-as-root
            val systemPath = Environment.getRootDirectory().path
            totalSpace = JavaFile.getTotalSpace(systemPath)
            freeSpace = JavaFile.getFreeSpace(systemPath)
        }
        else -> freeSpace = 0
    }
    if (totalSpace == 0L) {
        return null
    }
    val freeSpaceString = freeSpace.asFileSize().formatHumanReadable(context)
    val totalSpaceString = totalSpace.asFileSize().formatHumanReadable(context)
    return context.getString(
        R.string.navigation_storage_subtitle_format, freeSpaceString, totalSpaceString
    )
}

private class AddStorageItem : NavigationItem() {
    override val id: Long = R.string.navigation_add_storage.toLong()

    @DrawableRes
    override val iconRes: Int = R.drawable.add_icon_white_24dp

    override fun getTitle(context: Context): String =
        context.getString(R.string.navigation_add_storage)

    override fun onClick(listener: Listener) {
        listener.launchIntent(AddStorageDialogActivity::class.createIntent())
    }
}

private val standardDirectoryItems: List<NavigationItem>
    @Size(min = 0)
    get() =
        StandardDirectoriesLiveData.valueCompat
            .filter { it.isEnabled }
            .map { StandardDirectoryItem(it) }

private class StandardDirectoryItem(
    private val standardDirectory: StandardDirectory
) : PathItem(Paths.get(getExternalStorageDirectory(standardDirectory.relativePath))) {
    init {
        require(standardDirectory.isEnabled)
    }

    override val id: Long
        get() = standardDirectory.id

    override val iconRes: Int
        @DrawableRes
        get() = standardDirectory.iconRes

    override fun getTitle(context: Context): String = standardDirectory.getTitle(context)

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(StandardDirectoryListActivity::class.createIntent())
        return true
    }
}

val standardDirectories: List<StandardDirectory>
    get() {
        val settingsMap = Settings.STANDARD_DIRECTORY_SETTINGS.valueCompat.associateBy { it.id }
        return defaultStandardDirectories.map {
            val settings = settingsMap[it.key]
            if (settings != null) it.withSettings(settings) else it
        }
    }

private const val relativePathSeparator = ":"

private val defaultStandardDirectories: List<StandardDirectory>
    // HACK: Show QQ, TIM and WeChat standard directories based on whether the directory exists.
    get() =
        DEFAULT_STANDARD_DIRECTORIES.mapNotNull {
            when (it.iconRes) {
                R.drawable.qq_icon_white_24dp, R.drawable.tim_icon_white_24dp,
                R.drawable.wechat_icon_white_24dp -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        // Direct access to Android/data is blocked since Android 11.
                        null
                    } else {
                        for (relativePath in it.relativePath.split(relativePathSeparator)) {
                            val path = getExternalStorageDirectory(relativePath)
                            if (JavaFile.isDirectory(path)) {
                                return@mapNotNull it.copy(relativePath = relativePath)
                            }
                        }
                        null
                    }
                }
                else -> it
            }
        }

// @see android.os.Environment#STANDARD_DIRECTORIES
private val DEFAULT_STANDARD_DIRECTORIES = listOf(
    StandardDirectory(
        R.drawable.alarm_icon_white_24dp, R.string.navigation_standard_directory_alarms,
        Environment.DIRECTORY_ALARMS, false
    ),
    StandardDirectory(
        R.drawable.camera_icon_white_24dp, R.string.navigation_standard_directory_dcim,
        Environment.DIRECTORY_DCIM, true
    ),
    StandardDirectory(
        R.drawable.document_icon_white_24dp, R.string.navigation_standard_directory_documents,
        Environment.DIRECTORY_DOCUMENTS, false),
    StandardDirectory(
        R.drawable.download_icon_white_24dp, R.string.navigation_standard_directory_downloads,
        Environment.DIRECTORY_DOWNLOADS, true
    ),
    StandardDirectory(
        R.drawable.video_icon_white_24dp, R.string.navigation_standard_directory_movies,
        Environment.DIRECTORY_MOVIES, true
    ),
    StandardDirectory(
        R.drawable.audio_icon_white_24dp, R.string.navigation_standard_directory_music,
        Environment.DIRECTORY_MUSIC, true
    ),
    StandardDirectory(
        R.drawable.notification_icon_white_24dp,
        R.string.navigation_standard_directory_notifications, Environment.DIRECTORY_NOTIFICATIONS,
        false
    ),
    StandardDirectory(
        R.drawable.image_icon_white_24dp, R.string.navigation_standard_directory_pictures,
        Environment.DIRECTORY_PICTURES, true
    ),
    StandardDirectory(
        R.drawable.podcast_icon_white_24dp, R.string.navigation_standard_directory_podcasts,
        Environment.DIRECTORY_PODCASTS, false
    ),
    StandardDirectory(
        R.drawable.ringtone_icon_white_24dp, R.string.navigation_standard_directory_ringtones,
        Environment.DIRECTORY_RINGTONES, false
    ),
    StandardDirectory(
        R.drawable.qq_icon_white_24dp, R.string.navigation_standard_directory_qq,
        listOf("Android/data/com.tencent.mobileqq/Tencent/QQfile_recv", "Tencent/QQfile_recv")
            .joinToString(relativePathSeparator), true
    ),
    StandardDirectory(
        R.drawable.tim_icon_white_24dp, R.string.navigation_standard_directory_tim,
        listOf("Android/data/com.tencent.tim/Tencent/TIMfile_recv", "Tencent/TIMfile_recv")
            .joinToString(relativePathSeparator), true
    ),
    StandardDirectory(
        R.drawable.wechat_icon_white_24dp, R.string.navigation_standard_directory_wechat,
        listOf("Android/data/com.tencent.mm/MicroMsg/Download", "Tencent/MicroMsg/Download")
            .joinToString(relativePathSeparator), true
    )
)

internal fun getExternalStorageDirectory(relativePath: String): String =
    @Suppress("DEPRECATION")
    Environment.getExternalStoragePublicDirectory(relativePath).path

private val bookmarkDirectoryItems: List<NavigationItem>
    @Size(min = 0)
    get() = Settings.BOOKMARK_DIRECTORIES.valueCompat.map { BookmarkDirectoryItem(it) }

private class BookmarkDirectoryItem(
    private val bookmarkDirectory: BookmarkDirectory
) : PathItem(bookmarkDirectory.path) {
    // We cannot simply use super.getId() because different bookmark directories may have
    // the same path.
    override val id: Long
        get() = bookmarkDirectory.id

    @DrawableRes
    override val iconRes: Int = R.drawable.directory_icon_white_24dp

    override fun getTitle(context: Context): String = bookmarkDirectory.name

    override fun onLongClick(listener: Listener): Boolean {
        listener.launchIntent(
            EditBookmarkDirectoryDialogActivity::class.createIntent()
                .putArgs(EditBookmarkDirectoryDialogFragment.Args(bookmarkDirectory))
        )
        return true
    }
}

private val toolMenuItems: List<NavigationItem>
    get() = listOf(
        IntentMenuItem(
            R.drawable.device_icon_white_24dp, R.string.storage_analyzer_title,
            StorageAnalyzerActivity::class.createIntent(),
            subtitleProvider = { context -> context.getString(R.string.storage_analyzer_subtitle) }
        ),
        IntentMenuItem(
            R.drawable.lock_icon_white_24dp, R.string.safe_vault_title,
            SafeVaultActivity::class.createIntent(),
            subtitleProvider = { context -> context.getString(R.string.safe_vault_subtitle) }
        )
    )

private val sharingMenuItems: List<NavigationItem>
    get() = listOf(
        IntentMenuItem(
            R.drawable.shared_directory_icon_white_24dp, R.string.shared_links_title,
            SharedLinksActivity::class.createIntent(),
            subtitleProvider = { context -> LocalShareManager.getSummaryCount(context) }
        ),
        IntentMenuItem(
            R.drawable.shared_directory_icon_white_24dp, R.string.navigation_ftp_server,
            FtpServerActivity::class.createIntent()
        )
    )

private val systemMenuItems: List<NavigationItem>
    get() = listOf(
        IntentMenuItem(
            R.drawable.delete_icon_control_normal_24dp, R.string.recycle_bin_title,
            RecycleBinActivity::class.createIntent(),
            subtitleProvider = { context -> RecycleBinManager.getSummaryCount(context) }
        ),
        IntentMenuItem(
            R.drawable.settings_icon_white_24dp, R.string.navigation_settings,
            SettingsActivity::class.createIntent()
        ),
        IntentMenuItem(
            R.drawable.about_icon_white_24dp, R.string.navigation_about,
            AboutActivity::class.createIntent(),
            subtitleProvider = { context ->
                GitHubUpdater.availableUpdateLiveData.value?.let {
                    context.getString(R.string.update_badge_format, it.versionName)
                }
            }
        )
    )

private val tabNavigationItems: List<NavigationItem>
    @Size(min = 0)
    get() {
        val tabs = Settings.OPEN_TABS.valueCompat
        val canClose = tabs.size > 1
        return tabs.map { TabNavigationItem(it, canClose) }
    }

private class TabNavigationItem(
    private val tab: TabItem,
    private val canClose: Boolean
) : NavigationItem() {
    override val id: Long
        get() = TAB_ID_SALT xor tab.id

    @DrawableRes
    override val iconRes: Int = R.drawable.directory_icon_white_24dp

    override fun getTitle(context: Context): String = tab.title

    override fun getSubtitle(context: Context): String {
        val pathText = tab.path.toUserFriendlyString()
        return if (TabManager.activeTabId == tab.id) {
            context.getString(R.string.navigation_tab_active_subtitle, pathText)
        } else {
            pathText
        }
    }

    override val trailingActionIconRes: Int?
        get() = if (canClose) R.drawable.close_icon_control_normal_24dp else null

    override fun getTrailingActionContentDescription(context: Context): String? =
        if (canClose) context.getString(R.string.navigation_tab_close) else null

    override fun onTrailingActionClick(listener: Listener) {
        if (canClose) {
            listener.closeTab(tab)
        }
    }

    override fun isChecked(listener: Listener): Boolean = TabManager.activeTabId == tab.id

    override fun onClick(listener: Listener) {
        listener.openTab(tab)
        listener.closeNavigationDrawer()
    }

    companion object {
        private const val TAB_ID_SALT = 0x54414253L
    }
}

private class NewTabNavigationItem : NavigationItem() {
    override val id: Long = NewTabNavigationItem::class.java.hashCode().toLong()

    @DrawableRes
    override val iconRes: Int = R.drawable.add_icon_white_24dp

    override fun getTitle(context: Context): String = context.getString(R.string.navigation_new_tab)

    override fun onClick(listener: Listener) {
        listener.openNewTab()
        listener.closeNavigationDrawer()
    }
}

private abstract class MenuItem(
    @DrawableRes override val iconRes: Int,
    @StringRes val titleRes: Int
) : NavigationItem() {
    override fun getTitle(context: Context): String = context.getString(titleRes)
}

private class IntentMenuItem(
    @DrawableRes iconRes: Int,
    @StringRes titleRes: Int,
    private val intent: Intent,
    private val subtitleProvider: ((Context) -> String?)? = null
) : MenuItem(iconRes, titleRes) {
    override val id: Long
        get() = intent.component.hashCode().toLong()

    override fun getSubtitle(context: Context): String? = subtitleProvider?.invoke(context)

    override fun onClick(listener: Listener) {
        listener.launchIntent(intent)
        listener.closeNavigationDrawer()
    }
}
