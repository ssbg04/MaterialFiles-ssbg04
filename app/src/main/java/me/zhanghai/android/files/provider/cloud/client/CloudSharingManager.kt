/*
 * Copyright (c) 2026 Material Files Fork
 */

package me.zhanghai.android.files.provider.cloud.client

import me.zhanghai.android.files.util.RetryBackoff
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

enum class CloudAccessLevel {
    RESTRICTED,
    ANYONE_VIEW,
    ANYONE_EDIT
}

data class CloudPermissionItem(
    val id: String,
    val label: String,
    val role: String,
    val isAnyoneLink: Boolean,
    val canRevoke: Boolean
)

data class CloudAccessInfo(
    val provider: CloudProvider,
    val accessLevel: CloudAccessLevel,
    val shareLink: String?,
    val permissions: List<CloudPermissionItem>,
    val supportsDirectInvite: Boolean
)

/**
 * Pure parser/helper functions for cloud sharing responses (JVM unit-testable without Android).
 */
object CloudSharingParser {
    fun buildGDriveFallbackLink(fileId: String, isDirectory: Boolean): String =
        if (isDirectory) {
            "https://drive.google.com/drive/folders/$fileId"
        } else {
            "https://drive.google.com/file/d/$fileId/view"
        }

    fun resolveAccessLevelFromRoles(anyoneRoles: List<String>): CloudAccessLevel {
        val normalized = anyoneRoles.map { it.lowercase() }
        return when {
            normalized.any { it == "writer" || it == "write" || it == "edit" || it == "editor" } ->
                CloudAccessLevel.ANYONE_EDIT
            normalized.isNotEmpty() -> CloudAccessLevel.ANYONE_VIEW
            else -> CloudAccessLevel.RESTRICTED
        }
    }
}

object CloudSharingManager {
    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

    @Throws(IOException::class)
    suspend fun getOrCreateShareLink(path: Client.Path): String =
        RetryBackoff.execute(maxAttempts = 2, baseDelayMs = 300L) {
            when (path.authority.provider) {
                CloudProvider.GDRIVE -> getGDriveShareLink(path)
                CloudProvider.ONEDRIVE -> getOrCreateOneDriveShareLink(path, edit = false)
                CloudProvider.DROPBOX -> getOrCreateDropboxShareLink(path)
            }
        }

    @Throws(IOException::class)
    suspend fun getAccessInfo(path: Client.Path): CloudAccessInfo =
        RetryBackoff.execute(maxAttempts = 2, baseDelayMs = 300L) {
            when (path.authority.provider) {
                CloudProvider.GDRIVE -> getGDriveAccessInfo(path)
                CloudProvider.ONEDRIVE -> getOneDriveAccessInfo(path)
                CloudProvider.DROPBOX -> getDropboxAccessInfo(path)
            }
        }

    @Throws(IOException::class)
    suspend fun setAccessLevel(path: Client.Path, level: CloudAccessLevel): CloudAccessInfo {
        when (path.authority.provider) {
            CloudProvider.GDRIVE -> setGDriveAccessLevel(path, level)
            CloudProvider.ONEDRIVE -> setOneDriveAccessLevel(path, level)
            CloudProvider.DROPBOX -> setDropboxAccessLevel(path, level)
        }
        return getAccessInfo(path)
    }

    @Throws(IOException::class)
    suspend fun inviteCollaborator(
        path: Client.Path,
        email: String,
        asEditor: Boolean
    ): CloudAccessInfo {
        val trimmed = email.trim()
        if (trimmed.isEmpty()) {
            throw IOException("Email is empty")
        }
        when (path.authority.provider) {
            CloudProvider.GDRIVE -> inviteGDriveUser(path, trimmed, asEditor)
            CloudProvider.ONEDRIVE -> inviteOneDriveUser(path, trimmed, asEditor)
            CloudProvider.DROPBOX ->
                throw IOException("Direct email invite requires shared folder on Dropbox")
        }
        return getAccessInfo(path)
    }

    @Throws(IOException::class)
    suspend fun revokePermission(path: Client.Path, permission: CloudPermissionItem): CloudAccessInfo {
        when (path.authority.provider) {
            CloudProvider.GDRIVE -> deleteGDrivePermission(path, permission.id)
            CloudProvider.ONEDRIVE -> deleteOneDrivePermission(path, permission.id)
            CloudProvider.DROPBOX -> revokeDropboxSharedLink(path, permission.id)
        }
        return getAccessInfo(path)
    }

    // ---- Google Drive ----

    private fun getGDriveShareLink(path: Client.Path): String {
        val meta = Client.getMetadata(path)
        val client = Client.getHttpClient(path.authority)
        val request = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/${meta.id}?fields=webViewLink")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                val link = JSONObject(response.body.string()).optString("webViewLink")
                if (link.isNotEmpty()) return link
            }
        }
        return CloudSharingParser.buildGDriveFallbackLink(meta.id, meta.isDirectory)
    }

    private fun getGDriveAccessInfo(path: Client.Path): CloudAccessInfo {
        val meta = Client.getMetadata(path)
        val client = Client.getHttpClient(path.authority)
        val request = Request.Builder()
            .url(
                "https://www.googleapis.com/drive/v3/files/${meta.id}/permissions" +
                    "?fields=permissions(id,type,role,emailAddress,displayName)"
            )
            .get()
            .build()
        val permissions = mutableListOf<CloudPermissionItem>()
        val anyoneRoles = mutableListOf<String>()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Google Drive API ${response.code}")
            }
            val array = JSONObject(response.body.string()).optJSONArray("permissions") ?: JSONArray()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val type = obj.optString("type")
                val role = obj.optString("role")
                val isAnyone = type.equals("anyone", ignoreCase = true)
                if (isAnyone) {
                    anyoneRoles.add(role)
                }
                val label = when {
                    isAnyone -> "Anyone with link"
                    obj.optString("emailAddress").isNotEmpty() -> obj.optString("emailAddress")
                    obj.optString("displayName").isNotEmpty() -> obj.optString("displayName")
                    else -> type
                }
                val isOwner = role.equals("owner", ignoreCase = true)
                permissions.add(
                    CloudPermissionItem(
                        id = id,
                        label = label,
                        role = role,
                        isAnyoneLink = isAnyone,
                        canRevoke = !isOwner
                    )
                )
            }
        }
        val level = CloudSharingParser.resolveAccessLevelFromRoles(anyoneRoles)
        val link = getGDriveShareLink(path)
        return CloudAccessInfo(
            provider = CloudProvider.GDRIVE,
            accessLevel = level,
            shareLink = link,
            permissions = permissions,
            supportsDirectInvite = true
        )
    }

    private fun setGDriveAccessLevel(path: Client.Path, level: CloudAccessLevel) {
        val info = getGDriveAccessInfo(path)
        for (perm in info.permissions.filter { it.isAnyoneLink }) {
            deleteGDrivePermission(path, perm.id)
        }
        if (level == CloudAccessLevel.RESTRICTED) return
        val meta = Client.getMetadata(path)
        val role = if (level == CloudAccessLevel.ANYONE_EDIT) "writer" else "reader"
        val body = JSONObject().apply {
            put("type", "anyone")
            put("role", role)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/${meta.id}/permissions")
            .post(body)
            .build()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Google Drive permission update failed (${response.code})")
            }
        }
    }

    private fun inviteGDriveUser(path: Client.Path, email: String, asEditor: Boolean) {
        val meta = Client.getMetadata(path)
        val body = JSONObject().apply {
            put("type", "user")
            put("role", if (asEditor) "writer" else "reader")
            put("emailAddress", email)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/${meta.id}/permissions")
            .post(body)
            .build()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Google Drive invite failed (${response.code})")
            }
        }
    }

    private fun deleteGDrivePermission(path: Client.Path, permissionId: String) {
        val meta = Client.getMetadata(path)
        val request = Request.Builder()
            .url("https://www.googleapis.com/drive/v3/files/${meta.id}/permissions/$permissionId")
            .delete()
            .build()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 404) {
                throw IOException("Google Drive revoke failed (${response.code})")
            }
        }
    }

    // ---- OneDrive ----

    private fun getOrCreateOneDriveShareLink(path: Client.Path, edit: Boolean): String {
        val meta = Client.getMetadata(path)
        val client = Client.getHttpClient(path.authority)
        val body = JSONObject().apply {
            put("type", if (edit) "edit" else "view")
            put("scope", "anonymous")
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("https://graph.microsoft.com/v1.0/me/drive/items/${meta.id}/createLink")
            .post(body)
            .build()
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                val webUrl = JSONObject(response.body.string())
                    .optJSONObject("link")
                    ?.optString("webUrl")
                if (!webUrl.isNullOrEmpty()) return webUrl
            }
        }
        val fallbackReq = Request.Builder()
            .url("https://graph.microsoft.com/v1.0/me/drive/items/${meta.id}?%24select=webUrl")
            .get()
            .build()
        client.newCall(fallbackReq).execute().use { response ->
            if (response.isSuccessful) {
                val webUrl = JSONObject(response.body.string()).optString("webUrl")
                if (webUrl.isNotEmpty()) return webUrl
            }
            throw IOException("OneDrive link error (${response.code})")
        }
    }

    private fun getOneDriveAccessInfo(path: Client.Path): CloudAccessInfo {
        val meta = Client.getMetadata(path)
        val client = Client.getHttpClient(path.authority)
        val request = Request.Builder()
            .url("https://graph.microsoft.com/v1.0/me/drive/items/${meta.id}/permissions")
            .get()
            .build()
        val permissions = mutableListOf<CloudPermissionItem>()
        val anyoneRoles = mutableListOf<String>()
        var foundLink: String? = null
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("OneDrive API ${response.code}")
            }
            val array = JSONObject(response.body.string()).optJSONArray("value") ?: JSONArray()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id")
                val rolesArr = obj.optJSONArray("roles")
                val role = rolesArr?.optString(0).orEmpty().ifEmpty { "read" }
                val linkObj = obj.optJSONObject("link")
                val isAnonymous = linkObj?.optString("scope").equals("anonymous", ignoreCase = true)
                if (linkObj != null && foundLink == null) {
                    foundLink = linkObj.optString("webUrl").takeIf { it.isNotEmpty() }
                }
                if (isAnonymous) {
                    anyoneRoles.add(linkObj?.optString("type").orEmpty().ifEmpty { role })
                }
                val grantedUser = obj.optJSONObject("grantedToV2")
                    ?.optJSONObject("user")
                    ?: obj.optJSONObject("grantedTo")?.optJSONObject("user")
                val label = when {
                    isAnonymous -> "Anyone with link"
                    grantedUser != null -> grantedUser.optString("email")
                        .ifEmpty { grantedUser.optString("displayName") }
                        .ifEmpty { "Shared user" }
                    else -> "Shared link"
                }
                val isOwner = role.equals("owner", ignoreCase = true)
                permissions.add(
                    CloudPermissionItem(
                        id = id,
                        label = label,
                        role = role,
                        isAnyoneLink = isAnonymous,
                        canRevoke = !isOwner && id.isNotEmpty()
                    )
                )
            }
        }
        return CloudAccessInfo(
            provider = CloudProvider.ONEDRIVE,
            accessLevel = CloudSharingParser.resolveAccessLevelFromRoles(anyoneRoles),
            shareLink = foundLink,
            permissions = permissions,
            supportsDirectInvite = true
        )
    }

    private fun setOneDriveAccessLevel(path: Client.Path, level: CloudAccessLevel) {
        val info = getOneDriveAccessInfo(path)
        for (perm in info.permissions.filter { it.isAnyoneLink }) {
            deleteOneDrivePermission(path, perm.id)
        }
        when (level) {
            CloudAccessLevel.RESTRICTED -> {}
            CloudAccessLevel.ANYONE_VIEW -> getOrCreateOneDriveShareLink(path, edit = false)
            CloudAccessLevel.ANYONE_EDIT -> getOrCreateOneDriveShareLink(path, edit = true)
        }
    }

    private fun inviteOneDriveUser(path: Client.Path, email: String, asEditor: Boolean) {
        val meta = Client.getMetadata(path)
        val body = JSONObject().apply {
            put("recipients", JSONArray().put(JSONObject().put("email", email)))
            put("roles", JSONArray().put(if (asEditor) "write" else "read"))
            put("requireSignIn", true)
            put("sendInvitation", true)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("https://graph.microsoft.com/v1.0/me/drive/items/${meta.id}/invite")
            .post(body)
            .build()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("OneDrive invite failed (${response.code})")
            }
        }
    }

    private fun deleteOneDrivePermission(path: Client.Path, permissionId: String) {
        val meta = Client.getMetadata(path)
        val request = Request.Builder()
            .url("https://graph.microsoft.com/v1.0/me/drive/items/${meta.id}/permissions/$permissionId")
            .delete()
            .build()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code != 404) {
                throw IOException("OneDrive revoke failed (${response.code})")
            }
        }
    }

    // ---- Dropbox ----

    private fun getOrCreateDropboxShareLink(path: Client.Path): String {
        val existing = listDropboxLinks(path)
        existing.firstOrNull()?.let { return it.id }
        val body = JSONObject().apply {
            put("path", path.pathString)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("https://api.dropboxapi.com/2/sharing/create_shared_link_with_settings")
            .post(body)
            .build()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Dropbox create link failed (${response.code})")
            }
            val url = JSONObject(response.body.string()).optString("url")
            if (url.isEmpty()) throw IOException("Dropbox returned empty link")
            return url
        }
    }

    private fun listDropboxLinks(path: Client.Path): List<CloudPermissionItem> {
        val body = JSONObject().apply {
            put("path", path.pathString)
            put("direct_only", true)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("https://api.dropboxapi.com/2/sharing/list_shared_links")
            .post(body)
            .build()
        val result = mutableListOf<CloudPermissionItem>()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Dropbox list links failed (${response.code})")
            }
            val links = JSONObject(response.body.string()).optJSONArray("links") ?: JSONArray()
            for (i in 0 until links.length()) {
                val obj = links.optJSONObject(i) ?: continue
                val url = obj.optString("url")
                val visibility = obj.optJSONObject("link_permissions")
                    ?.optJSONObject("resolved_visibility")
                    ?.optString(".tag")
                    .orEmpty()
                    .ifEmpty { "public" }
                if (url.isNotEmpty()) {
                    result.add(
                        CloudPermissionItem(
                            id = url,
                            label = "Shared link ($visibility)",
                            role = "viewer",
                            isAnyoneLink = true,
                            canRevoke = true
                        )
                    )
                }
            }
        }
        return result
    }

    private fun getDropboxAccessInfo(path: Client.Path): CloudAccessInfo {
        val links = listDropboxLinks(path)
        val level = if (links.isNotEmpty()) CloudAccessLevel.ANYONE_VIEW else CloudAccessLevel.RESTRICTED
        return CloudAccessInfo(
            provider = CloudProvider.DROPBOX,
            accessLevel = level,
            shareLink = links.firstOrNull()?.id,
            permissions = links,
            supportsDirectInvite = false
        )
    }

    private fun setDropboxAccessLevel(path: Client.Path, level: CloudAccessLevel) {
        if (level == CloudAccessLevel.RESTRICTED) {
            for (link in listDropboxLinks(path)) {
                revokeDropboxSharedLink(path, link.id)
            }
        } else {
            getOrCreateDropboxShareLink(path)
        }
    }

    private fun revokeDropboxSharedLink(path: Client.Path, url: String) {
        val body = JSONObject().put("url", url).toString().toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("https://api.dropboxapi.com/2/sharing/revoke_shared_link")
            .post(body)
            .build()
        Client.getHttpClient(path.authority).newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("Dropbox revoke link failed (${response.code})")
            }
        }
    }
}
