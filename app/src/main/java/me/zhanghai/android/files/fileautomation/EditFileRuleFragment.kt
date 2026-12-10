/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.fileautomation

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuProvider
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.EditFileRuleFragmentBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableParceler
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.launchSafe
import me.zhanghai.android.files.util.showToast

class EditFileRuleFragment : Fragment() {

    private val args by args<Args>()

    private val openSourceDirectoryLauncher =
        registerForActivityResult(FileListActivity.OpenDirectoryContract()) { onOpenSourceDirectoryResult(it) }

    private val openTargetDirectoryLauncher =
        registerForActivityResult(FileListActivity.OpenDirectoryContract()) { onOpenTargetDirectoryResult(it) }

    private lateinit var binding: EditFileRuleFragmentBinding

    private var sourceDirectory: Path? = null
    private var targetDirectory: Path? = null
    private var isSyncingExtensions = false
    private var initialSnapshot: RuleFormSnapshot? = null
    private var isSavedOrDeleted = false

    private data class RuleFormSnapshot(
        val name: String,
        val enabled: Boolean,
        val autoRunOnOpen: Boolean,
        val includeSubdirectories: Boolean,
        val sourceDirectory: Path?,
        val targetDirectory: Path?,
        val extensions: String,
        val namePattern: String,
        val isRegex: Boolean,
        val action: RuleAction
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        EditFileRuleFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        val isEditing = args.rule != null
        activity.setTitle(
            if (isEditing) R.string.file_rule_edit_title_edit else R.string.file_rule_edit_title_add
        )
        binding.saveButton.setText(
            if (isEditing) R.string.file_rule_action_save_rule else R.string.file_rule_action_add_rule
        )
        binding.saveButton.setOnClickListener { save() }

        activity.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.edit_file_rule, menu)
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean =
                    when (menuItem.itemId) {
                        android.R.id.home -> {
                            handleNavigateBack()
                            true
                        }
                        R.id.action_save -> {
                            save()
                            true
                        }
                        else -> false
                    }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED
        )

        activity.onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleNavigateBack()
                }
            }
        )

        val existingRule = args.rule
        if (existingRule != null) {
            sourceDirectory = existingRule.sourceDirectory
            targetDirectory = existingRule.targetDirectory
            binding.nameEdit.setText(existingRule.name)
            binding.enabledSwitch.isChecked = existingRule.enabled
            binding.autoRunOnOpenSwitch.isChecked = existingRule.autoRunOnOpen
            binding.includeSubdirectoriesSwitch.isChecked = existingRule.includeSubdirectories
            binding.extensionsEdit.setText(existingRule.extensions)
            binding.namePatternEdit.setText(existingRule.namePattern)
            binding.isRegexCheckBox.isChecked = existingRule.isRegex
            if (existingRule.action == RuleAction.MOVE) {
                binding.actionMoveRadio.isChecked = true
            } else {
                binding.actionCopyRadio.isChecked = true
            }
            binding.deleteButton.visibility = View.VISIBLE
            binding.deleteButton.setOnClickListener { onDelete() }
        } else {
            sourceDirectory = args.initialSourceDirectory
            binding.deleteButton.visibility = View.GONE
        }

        updateDirectoryTexts()
        syncChipsFromExtensionsEdit()

        binding.sourcePathEdit.setOnClickListener { onPickSourceDirectory() }
        binding.sourcePathLayout.setEndIconOnClickListener { onPickSourceDirectory() }

        binding.targetPathEdit.setOnClickListener { onPickTargetDirectory() }
        binding.targetPathLayout.setEndIconOnClickListener { onPickTargetDirectory() }

        binding.previewButton.setOnClickListener { onPreviewMatches() }
        binding.runNowButton.setOnClickListener { onRunNow() }
        initialSnapshot = captureSnapshot()
    }

    private fun captureSnapshot(): RuleFormSnapshot = RuleFormSnapshot(
        name = binding.nameEdit.text?.toString()?.trim().orEmpty(),
        enabled = binding.enabledSwitch.isChecked,
        autoRunOnOpen = binding.autoRunOnOpenSwitch.isChecked,
        includeSubdirectories = binding.includeSubdirectoriesSwitch.isChecked,
        sourceDirectory = sourceDirectory,
        targetDirectory = targetDirectory,
        extensions = binding.extensionsEdit.text?.toString()?.trim().orEmpty(),
        namePattern = binding.namePatternEdit.text?.toString()?.trim().orEmpty(),
        isRegex = binding.isRegexCheckBox.isChecked,
        action = if (binding.actionMoveRadio.isChecked) RuleAction.MOVE else RuleAction.COPY
    )

    private fun hasUnsavedChanges(): Boolean =
        !isSavedOrDeleted && initialSnapshot != null && captureSnapshot() != initialSnapshot

    private fun handleNavigateBack() {
        if (!hasUnsavedChanges()) {
            finish()
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.file_rule_discard_title)
            .setMessage(R.string.file_rule_discard_message)
            .setPositiveButton(R.string.file_rule_discard_positive) { _, _ ->
                isSavedOrDeleted = true
                finish()
            }
            .setNegativeButton(R.string.file_rule_discard_negative, null)
            .show()
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)

        syncChipsFromExtensionsEdit()
        for ((chip, presetExtensions) in getPresetChipExtensions()) {
            chip.setOnCheckedChangeListener { _, isChecked ->
                if (!isSyncingExtensions) {
                    onPresetChipToggled(presetExtensions, isChecked)
                }
            }
        }
        binding.extensionsEdit.doAfterTextChanged {
            syncChipsFromExtensionsEdit()
        }
    }

    private fun getPresetChipExtensions(): List<Pair<Chip, List<String>>> = listOf(
        binding.chipImages to IMAGES_EXTENSIONS,
        binding.chipDocuments to DOCUMENTS_EXTENSIONS,
        binding.chipAudio to AUDIO_EXTENSIONS,
        binding.chipVideos to VIDEOS_EXTENSIONS,
        binding.chipApks to APKS_EXTENSIONS,
        binding.chipArchives to ARCHIVES_EXTENSIONS
    )

    private fun parseExtensions(text: String): List<String> =
        text.split(',', ';', ' ', '\t')
            .map { it.trim().trimStart('*').trimStart('.').lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()

    private fun syncChipsFromExtensionsEdit() {
        if (isSyncingExtensions) {
            return
        }
        isSyncingExtensions = true
        try {
            val currentExtensions = parseExtensions(
                binding.extensionsEdit.text?.toString().orEmpty()
            ).toSet()
            for ((chip, presetExtensions) in getPresetChipExtensions()) {
                val allPresent = presetExtensions.all { it in currentExtensions }
                if (chip.isChecked != allPresent) {
                    chip.isChecked = allPresent
                }
            }
        } finally {
            isSyncingExtensions = false
        }
    }

    private fun onPresetChipToggled(presetExtensions: List<String>, isChecked: Boolean) {
        isSyncingExtensions = true
        try {
            val current = parseExtensions(
                binding.extensionsEdit.text?.toString().orEmpty()
            ).toMutableList()
            if (isChecked) {
                for (ext in presetExtensions) {
                    if (ext !in current) {
                        current.add(ext)
                    }
                }
            } else {
                val presetSet = presetExtensions.toSet()
                current.removeAll { it in presetSet }
            }
            val newText = current.joinToString(", ")
            binding.extensionsEdit.setText(newText)
            binding.extensionsEdit.setSelection(newText.length)
        } finally {
            isSyncingExtensions = false
        }
    }

    private fun onMenuItemClick(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_save -> {
                save()
                true
            }
            else -> false
        }

    private fun onPickSourceDirectory() {
        openSourceDirectoryLauncher.launchSafe(sourceDirectory, this)
    }

    private fun onOpenSourceDirectoryResult(result: Path?) {
        result ?: return
        sourceDirectory = result
        binding.sourcePathLayout.error = null
        updateDirectoryTexts()
    }

    private fun onPickTargetDirectory() {
        openTargetDirectoryLauncher.launchSafe(targetDirectory, this)
    }

    private fun onOpenTargetDirectoryResult(result: Path?) {
        result ?: return
        targetDirectory = result
        binding.targetPathLayout.error = null
        updateDirectoryTexts()
    }

    private fun updateDirectoryTexts() {
        binding.sourcePathEdit.setText(sourceDirectory?.toUserFriendlyString().orEmpty())
        binding.targetPathEdit.setText(targetDirectory?.toUserFriendlyString().orEmpty())
    }

    private fun buildRule(): FileRule? {
        val src = sourceDirectory
        if (src == null) {
            binding.sourcePathLayout.error = getString(R.string.file_rule_error_source_required)
            return null
        }
        val tgt = targetDirectory
        if (tgt == null) {
            binding.targetPathLayout.error = getString(R.string.file_rule_error_target_required)
            return null
        }
        if (src == tgt) {
            binding.targetPathLayout.error = getString(R.string.file_rule_error_same_directory)
            return null
        }
        return buildRuleWithDirectories(src, tgt)
    }

    private fun buildRuleForPreview(): FileRule? {
        val src = sourceDirectory
        if (src == null) {
            binding.sourcePathLayout.error = getString(R.string.file_rule_error_source_required)
            return null
        }
        return buildRuleWithDirectories(src, targetDirectory ?: src)
    }

    private fun buildRuleWithDirectories(src: Path, tgt: Path): FileRule {
        val name = binding.nameEdit.text.toString().trim()
        val ruleName = name.ifEmpty { "${src.name} → ${tgt.name}" }
        val enabled = binding.enabledSwitch.isChecked
        val autoRun = binding.autoRunOnOpenSwitch.isChecked
        val includeSubdirs = binding.includeSubdirectoriesSwitch.isChecked
        val extensions = binding.extensionsEdit.text.toString().trim()
        val namePattern = binding.namePatternEdit.text.toString().trim()
        val isRegex = binding.isRegexCheckBox.isChecked
        val action = if (binding.actionMoveRadio.isChecked) RuleAction.MOVE else RuleAction.COPY

        val id = args.rule?.id ?: java.util.Random().nextLong()
        return FileRule(
            id = id,
            name = ruleName,
            enabled = enabled,
            sourceDirectory = src,
            includeSubdirectories = includeSubdirs,
            extensions = extensions,
            namePattern = namePattern,
            isRegex = isRegex,
            action = action,
            targetDirectory = tgt,
            autoRunOnOpen = autoRun
        )
    }

    private fun save() {
        val rule = buildRule() ?: return
        isSavedOrDeleted = true
        FileRules.replace(rule)
        showToast(R.string.file_rule_saved)
        finish()
    }

    private fun onDelete() {
        val existingRule = args.rule ?: return
        isSavedOrDeleted = true
        FileRules.remove(existingRule)
        showToast(R.string.file_rule_deleted)
        finish()
    }

    private fun onPreviewMatches() {
        val rule = buildRuleForPreview() ?: return
        binding.previewButton.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val matches = FileRuleEngine.findMatchingFiles(rule)
                if (!isAdded) {
                    return@launch
                }
                val message = if (matches.isEmpty()) {
                    getString(R.string.file_rule_preview_empty)
                } else {
                    val shownNames = matches.take(PREVIEW_MAX_FILES).map { it.name }
                    buildString {
                        append(shownNames.joinToString("\n"))
                        if (matches.size > PREVIEW_MAX_FILES) {
                            append("\n\n")
                            append(
                                getString(
                                    R.string.file_rule_preview_more,
                                    matches.size - PREVIEW_MAX_FILES
                                )
                            )
                        }
                    }
                }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle(getString(R.string.file_rule_preview_title, matches.size))
                    .setMessage(message)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            } finally {
                binding.previewButton.isEnabled = true
            }
        }
    }

    private fun onRunNow() {
        val rule = buildRule() ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            showToast(R.string.file_rule_running)
            val count = FileRuleEngine.runRule(rule, requireContext())
            if (count > 0) {
                showToast(getString(R.string.file_rule_matched_files, count, rule.displayName))
            } else {
                showToast(getString(R.string.file_rule_no_files_matched, rule.displayName))
            }
        }
    }

    @Parcelize
    class Args(
        val rule: FileRule? = null,
        val initialSourceDirectory: @WriteWith<ParcelableParceler> Path? = null
    ) : ParcelableArgs

    companion object {
        private const val PREVIEW_MAX_FILES = 50
        private val IMAGES_EXTENSIONS = listOf("jpg", "jpeg", "png", "webp", "gif", "heic")
        private val DOCUMENTS_EXTENSIONS = listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md")
        private val AUDIO_EXTENSIONS = listOf("mp3", "flac", "wav", "m4a", "ogg", "aac")
        private val VIDEOS_EXTENSIONS = listOf("mp4", "mkv", "webm", "mov", "avi")
        private val APKS_EXTENSIONS = listOf("apk", "apks", "xapk")
        private val ARCHIVES_EXTENSIONS = listOf("zip", "rar", "7z", "tar", "gz")
    }
}
