/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.clipboardManager
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.provider.cloud.client.Client
import me.zhanghai.android.files.provider.cloud.client.CloudAccessInfo
import me.zhanghai.android.files.provider.cloud.client.CloudAccessLevel
import me.zhanghai.android.files.provider.cloud.client.CloudProvider
import me.zhanghai.android.files.provider.cloud.client.CloudSharingManager
import me.zhanghai.android.files.util.FrostedGlassHelper
import me.zhanghai.android.files.util.copyText
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.showToast

object CloudManageAccessBottomSheet {
    fun show(
        context: Context,
        scope: LifecycleCoroutineScope,
        file: FileItem
    ) {
        val cloudPath = file.path as? Client.Path ?: return
        val dialog = BottomSheetDialog(context)
        val pad = context.dpToDimensionPixelSize(20)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = FrostedGlassHelper.createFrostedGlassDrawable(
                context,
                cornerRadiusDp = -1f,
                fillAlpha = 215,
                strokeAlpha = 28
            )
        }

        val titleView = TextView(context).apply {
            text = "${context.getString(R.string.cloud_access_title)} • ${file.name}"
            textSize = 17f
            setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
        }
        root.addView(titleView)

        val statusText = TextView(context).apply {
            text = context.getString(R.string.cloud_access_loading)
            textSize = 13f
            setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            setPadding(0, context.dpToDimensionPixelSize(6), 0, context.dpToDimensionPixelSize(12))
        }
        root.addView(statusText)

        val loadingBar = ProgressBar(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = context.dpToDimensionPixelSize(12)
            }
        }
        root.addView(loadingBar)

        val contentContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        val scroll = ScrollView(context).apply {
            addView(contentContainer)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(scroll)

        fun renderInfo(info: CloudAccessInfo) {
            loadingBar.visibility = View.GONE
            statusText.text = info.provider.displayName
            contentContainer.visibility = View.VISIBLE
            contentContainer.removeAllViews()

            val generalHeader = TextView(context).apply {
                text = context.getString(R.string.cloud_access_general_label)
                textSize = 13f
                setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
            }
            contentContainer.addView(generalHeader)

            var programmatic = true
            val radioGroup = RadioGroup(context).apply {
                orientation = RadioGroup.VERTICAL
            }
            val rbRestricted = RadioButton(context).apply {
                id = View.generateViewId()
                text = context.getString(R.string.cloud_access_restricted)
            }
            val rbView = RadioButton(context).apply {
                id = View.generateViewId()
                text = context.getString(R.string.cloud_access_anyone_view)
            }
            val rbEdit = RadioButton(context).apply {
                id = View.generateViewId()
                text = context.getString(R.string.cloud_access_anyone_edit)
                visibility = if (info.provider == CloudProvider.DROPBOX) View.GONE else View.VISIBLE
            }
            radioGroup.addView(rbRestricted)
            radioGroup.addView(rbView)
            radioGroup.addView(rbEdit)
            when (info.accessLevel) {
                CloudAccessLevel.RESTRICTED -> radioGroup.check(rbRestricted.id)
                CloudAccessLevel.ANYONE_VIEW -> radioGroup.check(rbView.id)
                CloudAccessLevel.ANYONE_EDIT -> radioGroup.check(rbEdit.id)
            }
            programmatic = false

            radioGroup.setOnCheckedChangeListener { _, checkedId ->
                if (programmatic) return@setOnCheckedChangeListener
                val newLevel = when (checkedId) {
                    rbView.id -> CloudAccessLevel.ANYONE_VIEW
                    rbEdit.id -> CloudAccessLevel.ANYONE_EDIT
                    else -> CloudAccessLevel.RESTRICTED
                }
                loadingBar.visibility = View.VISIBLE
                scope.launch {
                    try {
                        val updated = withContext(Dispatchers.IO) {
                            CloudSharingManager.setAccessLevel(cloudPath, newLevel)
                        }
                        context.showToast(R.string.cloud_access_updated)
                        renderInfo(updated)
                    } catch (e: Exception) {
                        loadingBar.visibility = View.GONE
                        context.showToast(
                            context.getString(
                                R.string.cloud_access_failed,
                                e.localizedMessage ?: e.toString()
                            )
                        )
                    }
                }
            }
            contentContainer.addView(radioGroup)

            if (info.supportsDirectInvite) {
                contentContainer.addView(createDivider(context))
                val inviteRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val emailLayout = TextInputLayout(context).apply {
                    hint = context.getString(R.string.cloud_access_invite_hint)
                    layoutParams = LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                    ).apply { marginEnd = context.dpToDimensionPixelSize(8) }
                }
                val emailEdit = TextInputEditText(context).apply {
                    setSingleLine(true)
                }
                emailLayout.addView(emailEdit)
                val inviteBtn = MaterialButton(context).apply {
                    text = context.getString(R.string.cloud_access_invite_button)
                    minHeight = context.dpToDimensionPixelSize(48)
                    setOnClickListener {
                        val email = emailEdit.text?.toString()?.trim().orEmpty()
                        if (email.isEmpty()) return@setOnClickListener
                        loadingBar.visibility = View.VISIBLE
                        scope.launch {
                            try {
                                val updated = withContext(Dispatchers.IO) {
                                    CloudSharingManager.inviteCollaborator(cloudPath, email, asEditor = false)
                                }
                                context.showToast(R.string.cloud_access_updated)
                                renderInfo(updated)
                            } catch (e: Exception) {
                                loadingBar.visibility = View.GONE
                                context.showToast(
                                    context.getString(
                                        R.string.cloud_access_failed,
                                        e.localizedMessage ?: e.toString()
                                    )
                                )
                            }
                        }
                    }
                }
                inviteRow.addView(emailLayout)
                inviteRow.addView(inviteBtn)
                contentContainer.addView(inviteRow)
            }

            contentContainer.addView(createDivider(context))
            val peopleHeader = TextView(context).apply {
                text = context.getString(R.string.cloud_access_people_label)
                textSize = 13f
                setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
                setPadding(0, 0, 0, context.dpToDimensionPixelSize(6))
            }
            contentContainer.addView(peopleHeader)

            if (info.permissions.isEmpty()) {
                val empty = TextView(context).apply {
                    text = context.getString(R.string.cloud_access_people_empty)
                    textSize = 14f
                    setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
                }
                contentContainer.addView(empty)
            } else {
                for (perm in info.permissions) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, context.dpToDimensionPixelSize(4), 0, context.dpToDimensionPixelSize(4))
                    }
                    val labelCol = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                        )
                    }
                    labelCol.addView(TextView(context).apply {
                        text = perm.label
                        textSize = 14f
                        setTextColor(context.getColorByAttr(android.R.attr.textColorPrimary))
                    })
                    labelCol.addView(TextView(context).apply {
                        text = perm.role
                        textSize = 12f
                        setTextColor(context.getColorByAttr(android.R.attr.textColorSecondary))
                    })
                    row.addView(labelCol)
                    if (perm.canRevoke) {
                        val revokeBtn = MaterialButton(
                            context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle
                        ).apply {
                            text = context.getString(R.string.cloud_access_revoke)
                            setOnClickListener {
                                loadingBar.visibility = View.VISIBLE
                                scope.launch {
                                    try {
                                        val updated = withContext(Dispatchers.IO) {
                                            CloudSharingManager.revokePermission(cloudPath, perm)
                                        }
                                        context.showToast(R.string.cloud_access_updated)
                                        renderInfo(updated)
                                    } catch (e: Exception) {
                                        loadingBar.visibility = View.GONE
                                        context.showToast(
                                            context.getString(
                                                R.string.cloud_access_failed,
                                                e.localizedMessage ?: e.toString()
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        row.addView(revokeBtn)
                    }
                    contentContainer.addView(row)
                }
            }

            contentContainer.addView(createDivider(context))
            val copyLinkBtn = MaterialButton(context).apply {
                text = context.getString(R.string.cloud_action_copy_link)
                minHeight = context.dpToDimensionPixelSize(48)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    scope.launch {
                        try {
                            val link = info.shareLink ?: withContext(Dispatchers.IO) {
                                CloudSharingManager.getOrCreateShareLink(cloudPath)
                            }
                            clipboardManager.copyText(link, context)
                            context.showToast(R.string.cloud_link_copied)
                        } catch (e: Exception) {
                            context.showToast(
                                context.getString(
                                    R.string.cloud_link_failed,
                                    e.localizedMessage ?: e.toString()
                                )
                            )
                        }
                    }
                }
            }
            contentContainer.addView(copyLinkBtn)
        }

        dialog.setContentView(root)
        FrostedGlassHelper.applyBottomSheetBlur(dialog)
        dialog.show()

        scope.launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    CloudSharingManager.getAccessInfo(cloudPath)
                }
                if (dialog.isShowing) {
                    renderInfo(info)
                }
            } catch (e: Exception) {
                loadingBar.visibility = View.GONE
                statusText.text = context.getString(
                    R.string.cloud_access_failed,
                    e.localizedMessage ?: e.toString()
                )
            }
        }
    }

    private fun createDivider(context: Context): View =
        MaterialDivider(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dpToDimensionPixelSize(10)
                bottomMargin = context.dpToDimensionPixelSize(10)
            }
        }
}
