/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.vault

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import me.zhanghai.android.files.app.application
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class VaultEntry(
    val id: String,
    val originalPath: String,
    val vaultFileName: String,
    val displayName: String,
    val sizeBytes: Long,
    val lockedAtMillis: Long
)

/**
 * Pure-Kotlin AES-256-GCM encrypted Safe Vault store (100% JVM unit-testable with any SecretKey).
 */
class SafeVaultStore(
    private val rootDir: File,
    private val keyProvider: () -> SecretKey
) {
    private val blobsDir: File get() = File(rootDir, "blobs")
    private val indexFile: File get() = File(rootDir, "vault.tsv")
    private val random = SecureRandom()

    @Synchronized
    fun listEntries(): List<VaultEntry> =
        readIndex()
            .filter { File(blobsDir, it.vaultFileName).exists() }
            .sortedByDescending { it.lockedAtMillis }

    @Synchronized
    fun lockFile(source: File): VaultEntry? {
        if (!source.exists() || !source.isFile) return null
        blobsDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val vaultFileName = "$id.vault"
        val dest = File(blobsDir, vaultFileName)
        val plainBytes = source.readBytes()
        val encrypted = encryptBytes(plainBytes)
        dest.writeBytes(encrypted)

        val entry = VaultEntry(
            id = id,
            originalPath = source.absolutePath,
            vaultFileName = vaultFileName,
            displayName = source.name,
            sizeBytes = plainBytes.size.toLong(),
            lockedAtMillis = System.currentTimeMillis()
        )
        writeIndex(readIndex() + entry)
        source.delete()
        return entry
    }

    @Synchronized
    fun lockBytes(displayName: String, originalPath: String, plainBytes: ByteArray): VaultEntry {
        blobsDir.mkdirs()
        val id = UUID.randomUUID().toString()
        val vaultFileName = "$id.vault"
        val dest = File(blobsDir, vaultFileName)
        val encrypted = encryptBytes(plainBytes)
        dest.writeBytes(encrypted)

        val entry = VaultEntry(
            id = id,
            originalPath = originalPath,
            vaultFileName = vaultFileName,
            displayName = displayName,
            sizeBytes = plainBytes.size.toLong(),
            lockedAtMillis = System.currentTimeMillis()
        )
        writeIndex(readIndex() + entry)
        return entry
    }

    @Synchronized
    fun restoreFile(entry: VaultEntry): File? {
        val blob = File(blobsDir, entry.vaultFileName)
        if (!blob.exists()) {
            writeIndex(readIndex().filterNot { it.id == entry.id })
            return null
        }
        val decrypted = decryptBytes(blob.readBytes())
        val target = resolveUniqueTarget(File(entry.originalPath))
        target.parentFile?.mkdirs()
        target.writeBytes(decrypted)
        blob.delete()
        writeIndex(readIndex().filterNot { it.id == entry.id })
        return target
    }

    @Synchronized
    fun decryptToTempFile(entry: VaultEntry, tempDir: File): File? {
        val blob = File(blobsDir, entry.vaultFileName)
        if (!blob.exists()) return null
        tempDir.mkdirs()
        val decrypted = decryptBytes(blob.readBytes())
        val safeName = entry.displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val out = File(tempDir, "${entry.id}_$safeName")
        out.writeBytes(decrypted)
        return out
    }

    @Synchronized
    fun deletePermanently(entry: VaultEntry): Boolean {
        val blob = File(blobsDir, entry.vaultFileName)
        val ok = !blob.exists() || blob.delete()
        if (ok) {
            writeIndex(readIndex().filterNot { it.id == entry.id })
        }
        return ok
    }

    private fun encryptBytes(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = keyProvider()
        // AndroidKeyStore generates its own random IV on ENCRYPT_MODE; software SecretKey accepts ours
        try {
            cipher.init(Cipher.ENCRYPT_MODE, key)
        } catch (_: Exception) {
            val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        }
        val iv = cipher.iv
        val cipherText = cipher.doFinal(plain)
        val combined = ByteArray(1 + iv.size + cipherText.size)
        combined[0] = iv.size.toByte()
        System.arraycopy(iv, 0, combined, 1, iv.size)
        System.arraycopy(cipherText, 0, combined, 1 + iv.size, cipherText.size)
        return combined
    }

    private fun decryptBytes(combined: ByteArray): ByteArray {
        require(combined.size > 2) { "Corrupted vault blob" }
        val ivLen = combined[0].toInt() and 0xFF
        val iv = combined.copyOfRange(1, 1 + ivLen)
        val cipherText = combined.copyOfRange(1 + ivLen, combined.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keyProvider(), GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(cipherText)
    }

    private fun resolveUniqueTarget(desired: File): File {
        if (!desired.exists()) return desired
        val parent = desired.parentFile ?: return desired
        val dot = desired.name.lastIndexOf('.')
        val base = if (dot > 0) desired.name.substring(0, dot) else desired.name
        val ext = if (dot > 0) desired.name.substring(dot) else ""
        var i = 1
        while (true) {
            val cand = File(parent, "$base ($i)$ext")
            if (!cand.exists()) return cand
            i++
        }
    }

    private fun readIndex(): List<VaultEntry> {
        if (!indexFile.exists()) return emptyList()
        return try {
            indexFile.readLines()
                .asSequence()
                .filter { it.isNotBlank() }
                .mapNotNull { line ->
                    val p = line.split('\t')
                    if (p.size < 6) return@mapNotNull null
                    VaultEntry(
                        id = p[0],
                        originalPath = p[1],
                        vaultFileName = p[2],
                        displayName = p[3],
                        sizeBytes = p[4].toLongOrNull() ?: 0L,
                        lockedAtMillis = p[5].toLongOrNull() ?: 0L
                    )
                }
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeIndex(entries: List<VaultEntry>) {
        rootDir.mkdirs()
        val text = buildString {
            for (e in entries) {
                append(e.id.replace('\t', ' ')).append('\t')
                append(e.originalPath.replace('\t', ' ')).append('\t')
                append(e.vaultFileName.replace('\t', ' ')).append('\t')
                append(e.displayName.replace('\t', ' ')).append('\t')
                append(e.sizeBytes).append('\t')
                append(e.lockedAtMillis).append('\n')
            }
        }
        indexFile.writeText(text)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}

object SafeVaultManager {
    private const val KEYSTORE_ALIAS = "filetalino_safe_vault_aes256"

    private val store: SafeVaultStore by lazy {
        SafeVaultStore(File(application.filesDir, "safe_vault")) { getOrCreateMasterKey() }
    }

    fun listEntries(): List<VaultEntry> = store.listEntries()

    fun lockFile(file: File): VaultEntry? =
        try {
            store.lockFile(file)
        } catch (e: Throwable) {
            e.printStackTrace()
            null
        }

    fun lockBytes(displayName: String, originalPath: String, plainBytes: ByteArray): VaultEntry? =
        try {
            store.lockBytes(displayName, originalPath, plainBytes)
        } catch (e: Throwable) {
            e.printStackTrace()
            null
        }

    fun restoreFile(entry: VaultEntry): File? =
        try {
            store.restoreFile(entry)
        } catch (e: Throwable) {
            e.printStackTrace()
            null
        }

    fun decryptToTempFile(entry: VaultEntry, tempDir: File): File? =
        try {
            store.decryptToTempFile(entry, tempDir)
        } catch (e: Throwable) {
            e.printStackTrace()
            null
        }

    fun deletePermanently(entry: VaultEntry): Boolean = store.deletePermanently(entry)

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }
}
