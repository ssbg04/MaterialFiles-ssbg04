/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.vault

import android.app.KeyguardManager
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import java8.nio.file.Paths
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.guessFromPath
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.viewer.BuiltInViewerRouter
import java.io.File

class SafeVaultActivity : AppActivity() {
    private lateinit var recyclerView: RecyclerView
    private lateinit var emptyView: TextView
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

        recyclerView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@SafeVaultActivity)
            isVisible = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        frame.addView(recyclerView)

        emptyView = TextView(this).apply {
            text = getString(R.string.safe_vault_empty)
            gravity = Gravity.CENTER
            val pad = dpToDimensionPixelSize(24)
            setPadding(pad, pad, pad, pad)
            setTextColor(getColorByAttr(android.R.attr.textColorSecondary))
            isVisible = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        }
        frame.addView(emptyView)
        root.addView(frame)
        setContentView(root)

        authenticateUser()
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
            emptyView.isVisible = entries.isEmpty()
            recyclerView.isVisible = entries.isNotEmpty()
            recyclerView.adapter = VaultAdapter(entries)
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
            b.descriptionText.text = "$sz • Locked $relTime"
            b.iconImage.setImageResource(R.drawable.lock_icon_white_24dp)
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
                    menu.add(0, 1, 0, "Restore to original folder")
                    menu.add(0, 2, 1, R.string.delete)
                    setOnMenuItemClickListener { mi ->
                        when (mi.itemId) {
                            1 -> {
                                lifecycleScope.launch {
                                    withContext(Dispatchers.IO) { SafeVaultManager.restoreFile(entry) }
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
        lifecycleScope.launch {
            val tempFile = withContext(Dispatchers.IO) {
                SafeVaultManager.decryptToTempFile(entry, tempPreviewDir)
            }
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
                showToast("Restore file to open with external app")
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
