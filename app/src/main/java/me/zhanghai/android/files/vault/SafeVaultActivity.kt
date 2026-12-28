/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.vault

import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.provider.OpenableColumns
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.file.isAudio
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.file.isPdf
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.viewer.BuiltInViewerRouter
import java.io.File

class SafeVaultActivity : AppActivity() {
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyStateScroll: ScrollView
    private lateinit var loadingOverlay: FrameLayout
    private lateinit var addFab: ExtendedFloatingActionButton
    private lateinit var vaultCountSubtitle: TextView
    private var isUnlocked = false
    private val tempPreviewDir: File by lazy { File(cacheDir, "vault_preview") }

    private val credentialLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { res ->
        if (res.resultCode == RESULT_OK) {
            onVaultUnlocked()
        } else {
            finish()
        }
    }

    private val pickFilesLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            importUrisToVault(uris)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            fitsSystemWindows = true
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val toolbar = MaterialToolbar(this).apply {
            title = getString(R.string.safe_vault_title)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@SafeVaultActivity,
                cornerRadiusDp = 0f,
                fillAlpha = 210,
                strokeAlpha = 24
            )
        }
        root.addView(toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        val frame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val listWrapper = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        vaultCountSubtitle = TextView(this).apply {
            textSize = 12f
            setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(
                dpToDimensionPixelSize(16),
                dpToDimensionPixelSize(10),
                dpToDimensionPixelSize(16),
                dpToDimensionPixelSize(6)
            )
            isVisible = false
        }
        listWrapper.addView(vaultCountSubtitle)

        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@SafeVaultActivity)
            clipToPadding = false
            setPadding(0, dpToDimensionPixelSize(4), 0, dpToDimensionPixelSize(88))
            isVisible = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        listWrapper.addView(recyclerView)
        frame.addView(listWrapper)

        emptyStateScroll = buildEmptyStateView().apply {
            isVisible = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        frame.addView(emptyStateScroll)

        addFab = ExtendedFloatingActionButton(this).apply {
            text = "Add files"
            setIconResource(R.drawable.add_icon_white_24dp)
            isVisible = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                val m = dpToDimensionPixelSize(16)
                setMargins(m, m, m, m)
            }
            setOnClickListener { launchFilePicker() }
        }
        frame.addView(addFab)

        loadingOverlay = FrameLayout(this).apply {
            isVisible = false
            isClickable = true
            setBackgroundColor(0x66000000)
            addView(ProgressBar(this@SafeVaultActivity).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
            })
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        frame.addView(loadingOverlay)

        root.addView(frame)
        setContentView(root)

        authenticateUser()
    }

    private fun buildEmptyStateView(): ScrollView {
        val pad = dpToDimensionPixelSize(16)
        val primaryColor = getColorByAttr(androidx.appcompat.R.attr.colorPrimary)
        val textPrimary = getColorByAttr(android.R.attr.textColorPrimary)
        val textSecondary = getColorByAttr(android.R.attr.textColorSecondary)
        val km = getSystemService(KeyguardManager::class.java)
        val isDeviceSecure = km?.isDeviceSecure == true

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dpToDimensionPixelSize(20), pad, dpToDimensionPixelSize(24))
        }

        // Hero card
        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val cPad = dpToDimensionPixelSize(22)
            setPadding(cPad, cPad, cPad, cPad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@SafeVaultActivity,
                cornerRadiusDp = 20f,
                fillAlpha = 200,
                strokeAlpha = 32
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpToDimensionPixelSize(14) }
        }

        val iconCircle = FrameLayout(this).apply {
            val sz = dpToDimensionPixelSize(64)
            layoutParams = LinearLayout.LayoutParams(sz, sz).apply {
                bottomMargin = dpToDimensionPixelSize(14)
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor((primaryColor and 0x00FFFFFF) or 0x26000000)
            }
            addView(ImageView(this@SafeVaultActivity).apply {
                setImageResource(R.drawable.lock_icon_white_24dp)
                setColorFilter(primaryColor)
                val iconSz = dpToDimensionPixelSize(28)
                layoutParams = FrameLayout.LayoutParams(iconSz, iconSz, Gravity.CENTER)
            })
        }
        heroCard.addView(iconCircle)

        heroCard.addView(TextView(this).apply {
            text = "Your private storage"
            textSize = 19f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
        })

        heroCard.addView(TextView(this).apply {
            text = "Keep sensitive documents, photos, and files protected inside your encrypted vault."
            textSize = 13.5f
            setTextColor(textSecondary)
            gravity = Gravity.CENTER
            setPadding(0, dpToDimensionPixelSize(8), 0, dpToDimensionPixelSize(16))
        })

        // Encryption badge pill
        val badge = TextView(this).apply {
            text = "AES-256-GCM Encryption"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(primaryColor)
            setPadding(
                dpToDimensionPixelSize(14),
                dpToDimensionPixelSize(6),
                dpToDimensionPixelSize(14),
                dpToDimensionPixelSize(6)
            )
            background = GradientDrawable().apply {
                cornerRadius = dpToDimensionPixelSize(20).toFloat()
                setColor((primaryColor and 0x00FFFFFF) or 0x22000000)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dpToDimensionPixelSize(18) }
        }
        heroCard.addView(badge)

        val addBtn = MaterialButton(this).apply {
            text = "Add files to vault"
            setIconResource(R.drawable.add_icon_white_24dp)
            iconGravity = MaterialButton.ICON_GRAVITY_TEXT_START
            cornerRadius = dpToDimensionPixelSize(14)
            minHeight = dpToDimensionPixelSize(50)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { launchFilePicker() }
        }
        heroCard.addView(addBtn)
        col.addView(heroCard)

        // Biometric protection status card
        val securityCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, dpToDimensionPixelSize(14), pad, dpToDimensionPixelSize(14))
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                this@SafeVaultActivity,
                cornerRadiusDp = 16f,
                fillAlpha = 185,
                strokeAlpha = 26
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val secTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        secTextCol.addView(TextView(this).apply {
            text = "Biometric protection"
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textPrimary)
        })
        secTextCol.addView(TextView(this).apply {
            text = if (isDeviceSecure) {
                "Protected by device biometrics or screen lock."
            } else {
                "Set a device screen lock to require authentication."
            }
            textSize = 12f
            setTextColor(textSecondary)
            setPadding(0, dpToDimensionPixelSize(2), 0, 0)
        })
        securityCard.addView(secTextCol)

        securityCard.addView(TextView(this).apply {
            text = if (isDeviceSecure) "Enabled" else "Off"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (isDeviceSecure) primaryColor else textSecondary)
            setPadding(
                dpToDimensionPixelSize(10),
                dpToDimensionPixelSize(4),
                dpToDimensionPixelSize(10),
                dpToDimensionPixelSize(4)
            )
            background = GradientDrawable().apply {
                cornerRadius = dpToDimensionPixelSize(12).toFloat()
                setColor(
                    if (isDeviceSecure) ((primaryColor and 0x00FFFFFF) or 0x22000000)
                    else 0x22888888
                )
            }
        })
        col.addView(securityCard)

        return ScrollView(this).apply { addView(col) }
    }

    private fun launchFilePicker() {
        try {
            pickFilesLauncher.launch(arrayOf("*/*"))
        } catch (e: Exception) {
            e.printStackTrace()
            showToast("Unable to open file picker")
        }
    }

    private fun importUrisToVault(uris: List<Uri>) {
        loadingOverlay.isVisible = true
        lifecycleScope.launch {
            val defaultRestoreDir = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS
            )
            var imported = 0
            withContext(Dispatchers.IO) {
                for (uri in uris) {
                    try {
                        val name = resolveDisplayName(uri) ?: "vault_file_${System.currentTimeMillis()}"
                        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                            ?: continue
                        val targetRestorePath = File(defaultRestoreDir, name).absolutePath
                        val entry = SafeVaultManager.lockBytes(name, targetRestorePath, bytes)
                        if (entry != null) {
                            imported++
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
            loadingOverlay.isVisible = false
            if (imported > 0) {
                showToast("Encrypted $imported file(s) in Safe Vault")
                refreshEntries()
            } else {
                showToast("Could not add selected files")
            }
        }
    }

    private fun resolveDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (_: Exception) {
            uri.lastPathSegment?.substringAfterLast('/')
        }
    }

    private fun authenticateUser() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km == null || !km.isDeviceSecure) {
            onVaultUnlocked()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val prompt = BiometricPrompt.Builder(this)
                    .setTitle(getString(R.string.safe_vault_unlock_title))
                    .setSubtitle(getString(R.string.safe_vault_unlock_subtitle))
                    .setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or
                            BiometricManager.Authenticators.DEVICE_CREDENTIAL
                    )
                    .build()
                prompt.authenticate(
                    CancellationSignal(),
                    ContextCompat.getMainExecutor(this),
                    object : BiometricPrompt.AuthenticationCallback() {
                        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                            if (!isFinishing && !isDestroyed) {
                                onVaultUnlocked()
                            }
                        }

                        override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                            if (!isFinishing && !isDestroyed) {
                                finish()
                            }
                        }
                    }
                )
                return
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
        try {
            @Suppress("DEPRECATION")
            val intent: Intent? = km.createConfirmDeviceCredentialIntent(
                getString(R.string.safe_vault_unlock_title),
                getString(R.string.safe_vault_unlock_subtitle)
            )
            if (intent != null) {
                credentialLauncher.launch(intent)
            } else {
                onVaultUnlocked()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            onVaultUnlocked()
        }
    }

    private fun onVaultUnlocked() {
        isUnlocked = true
        refreshEntries()
    }

    private fun refreshEntries() {
        if (!isUnlocked) return
        lifecycleScope.launch {
            val entries = withContext(Dispatchers.IO) { SafeVaultManager.listEntries() }
            val hasItems = entries.isNotEmpty()
            emptyStateScroll.isVisible = !hasItems
            recyclerView.isVisible = hasItems
            addFab.isVisible = hasItems
            vaultCountSubtitle.isVisible = hasItems
            if (hasItems) {
                val totalBytes = entries.sumOf { it.sizeBytes }
                vaultCountSubtitle.text =
                    "${entries.size} encrypted file(s) • ${Formatter.formatFileSize(this@SafeVaultActivity, totalBytes)} • AES-256-GCM"
            }
            recyclerView.adapter = VaultAdapter(entries)
        }
    }

    private fun iconForFileName(name: String): Int {
        val mime = MimeType.guessFromPath(name)
        return when {
            mime.isImage -> R.drawable.image_icon_white_24dp
            mime.isVideo -> R.drawable.video_icon_white_24dp
            mime.isAudio -> R.drawable.audio_icon_white_24dp
            mime.isPdf || mime.value.startsWith("text/") -> R.drawable.document_icon_white_24dp
            else -> R.drawable.lock_icon_white_24dp
        }
    }

    private inner class VaultAdapter(private val items: List<VaultEntry>) :
        RecyclerView.Adapter<VaultAdapter.Holder>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = FileItemListBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return Holder(b)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val entry = items[position]
            val b = holder.binding
            b.nameText.text = entry.displayName
            val relTime = DateUtils.getRelativeTimeSpanString(entry.lockedAtMillis)
            val sz = Formatter.formatFileSize(this@SafeVaultActivity, entry.sizeBytes)
            b.descriptionText.text = "$sz • Added $relTime"
            b.iconImage.setImageResource(iconForFileName(entry.displayName))
            b.thumbnailImage.isVisible = false
            b.badgeImage.isVisible = false
            b.appIconBadgeImage.isVisible = false
            b.itemLayout.background = FrostedGlassHelper.createExpressiveListRowDrawable(
                this@SafeVaultActivity,
                isFirst = position == 0,
                isLast = position == items.size - 1,
                isSelected = false
            )
            b.itemLayout.setOnClickListener { previewEntry(entry) }
            b.menuButton.setOnClickListener { anchor ->
                PopupMenu(this@SafeVaultActivity, anchor).apply {
                    menu.add(0, 0, 0, "Open")
                    menu.add(0, 1, 1, "Move out of vault")
                    menu.add(0, 2, 2, R.string.delete)
                    setOnMenuItemClickListener { mi ->
                        when (mi.itemId) {
                            0 -> {
                                previewEntry(entry)
                                true
                            }
                            1 -> {
                                loadingOverlay.isVisible = true
                                lifecycleScope.launch {
                                    withContext(Dispatchers.IO) { SafeVaultManager.restoreFile(entry) }
                                    loadingOverlay.isVisible = false
                                    showToast(R.string.safe_vault_restored_toast)
                                    refreshEntries()
                                }
                                true
                            }
                            2 -> {
                                lifecycleScope.launch {
                                    withContext(Dispatchers.IO) { SafeVaultManager.deletePermanently(entry) }
                                    refreshEntries()
                                }
                                true
                            }
                            else -> false
                        }
                    }
                    show()
                }
            }
        }

        inner class Holder(val binding: FileItemListBinding) : RecyclerView.ViewHolder(binding.root)
    }

    private fun previewEntry(entry: VaultEntry) {
        loadingOverlay.isVisible = true
        lifecycleScope.launch {
            val tempFile = withContext(Dispatchers.IO) {
                SafeVaultManager.decryptToTempFile(entry, tempPreviewDir)
            }
            loadingOverlay.isVisible = false
            if (tempFile == null) {
                showToast("Failed to decrypt file")
                return@launch
            }
            val p = Paths.get(tempFile.absolutePath)
            val mime = MimeType.guessFromPath(p.toString())
            val builtIn = BuiltInViewerRouter.createBuiltInIntent(p, mime)
            if (builtIn != null) {
                startActivitySafe(builtIn)
            } else {
                showToast("Move file out of vault to open with external app")
            }
        }
    }

    override fun onDestroy() {
        tempPreviewDir.deleteRecursively()
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            android.R.id.home -> {
                finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
}
