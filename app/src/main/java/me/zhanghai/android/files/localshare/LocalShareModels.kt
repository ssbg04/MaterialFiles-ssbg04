/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.localshare

import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom

enum class LocalShareRole {
    VIEWER,
    COMMENTER,
    EDITOR
}

enum class LocalShareAccess {
    ANYONE_WITH_LINK,
    RESTRICTED
}

enum class ShareAction {
    VIEW,
    COMMENT,
    EDIT
}

data class LocalShareComment(
    val id: String,
    val author: String,
    val text: String,
    val createdAtMillis: Long
)

data class LocalShareLink(
    val token: String,
    val hostKey: String,
    val targetPath: String,
    val displayName: String,
    val isDirectory: Boolean,
    val role: LocalShareRole,
    val access: LocalShareAccess,
    val pin: String,
    val expiresAtMillis: Long, // 0L means never expires
    val createdAtMillis: Long,
    val publicRelayEnabled: Boolean,
    val viewCount: Int = 0,
    val downloadCount: Int = 0,
    val maxDownloads: Int = 0 // 0 means unlimited
)

/**
 * Pure security and policy helpers (deterministic & JVM unit-testable).
 */
object LocalShareSecurity {
    private const val TOKEN_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-"
    private val random = SecureRandom()

    fun generateToken(length: Int = 22): String = buildString(length) {
        repeat(length) {
            append(TOKEN_CHARS[random.nextInt(TOKEN_CHARS.length)])
        }
    }

    fun generatePin(digits: Int = 6): String = buildString(digits) {
        repeat(digits) {
            append(random.nextInt(10))
        }
    }

    fun computeSessionToken(linkToken: String, pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$linkToken:$pin:mf-local-share-v1".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    fun isExpired(link: LocalShareLink, nowMillis: Long = System.currentTimeMillis()): Boolean =
        (link.expiresAtMillis > 0L && nowMillis >= link.expiresAtMillis) ||
            (link.maxDownloads > 0 && link.downloadCount >= link.maxDownloads)

    fun canPerform(role: LocalShareRole, action: ShareAction): Boolean =
        when (action) {
            ShareAction.VIEW -> true
            ShareAction.COMMENT -> role == LocalShareRole.COMMENTER || role == LocalShareRole.EDITOR
            ShareAction.EDIT -> role == LocalShareRole.EDITOR
        }

    /**
     * Resolves [relativePath] strictly inside [root]. Returns null if the path escapes [root]
     * via `..`, symlinks, or invalid segments.
     */
    fun resolveSafeChild(root: File, relativePath: String): File? {
        val cleaned = relativePath.trim().trimStart('/')
        if (cleaned.isEmpty()) {
            return root
        }
        val canonicalRoot = root.canonicalFile
        val candidate = File(canonicalRoot, cleaned).canonicalFile
        val rootPath = canonicalRoot.path
        val candPath = candidate.path
        val isInside = candPath == rootPath ||
            candPath.startsWith(rootPath + File.separator)
        return if (isInside) candidate else null
    }
}
