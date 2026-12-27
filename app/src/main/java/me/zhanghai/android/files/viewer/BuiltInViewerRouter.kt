/*
 * Copyright (c) 2026 Filetalino
 */

package me.zhanghai.android.files.viewer

import android.content.Intent
import java8.nio.file.Path
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.file.isMedia
import me.zhanghai.android.files.file.isPdf
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.viewer.image.ImageViewerActivity
import me.zhanghai.android.files.viewer.media.MediaPlayerActivity
import me.zhanghai.android.files.viewer.pdf.PdfViewerActivity
import me.zhanghai.android.files.viewer.text.TextEditorActivity
import java.util.Locale

/**
 * Routes supported file types directly to Filetalino's built-in viewers and editors
 * (Image, Video, Audio, PDF, Markdown, Text & Code) instead of handing off to external apps.
 */
object BuiltInViewerRouter {
    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "xml", "csv", "tsv", "log", "ini", "conf", "cfg",
        "yaml", "yml", "toml", "properties", "gradle", "kts", "kt", "java", "py", "js", "ts",
        "jsx", "tsx", "html", "htm", "css", "scss", "sql", "sh", "bash", "bat", "ps1",
        "c", "cpp", "h", "hpp", "rs", "go", "rb", "php", "swift", "dart", "gitignore", "env"
    )
    private val VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mkv", "webm", "mov", "3gp", "avi", "ts")
    private val AUDIO_EXTENSIONS = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr")

    fun createBuiltInIntent(
        path: Path,
        mimeType: MimeType,
        imageExtrasPopulator: ((Intent) -> Unit)? = null
    ): Intent? {
        val fileName = path.fileName?.toString().orEmpty()
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)

        if (mimeType.isImage) {
            return ImageViewerActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply {
                    extraPath = path
                    imageExtrasPopulator?.invoke(this)
                }
        }

        if (mimeType.isMedia || ext in VIDEO_EXTENSIONS || ext in AUDIO_EXTENSIONS) {
            return MediaPlayerActivity.createIntent(path, mimeType)
        }

        if (mimeType.isPdf || ext == "pdf") {
            return PdfViewerActivity.createIntent(path)
        }

        if (isTextOrCode(mimeType, ext, fileName)) {
            return TextEditorActivity::class.createIntent()
                .setAction(Intent.ACTION_VIEW)
                .apply { extraPath = path }
        }

        return null
    }

    private fun isTextOrCode(mimeType: MimeType, ext: String, fileName: String): Boolean {
        val raw = mimeType.value.lowercase(Locale.ROOT)
        if (raw.startsWith("text/")) return true
        if (raw == "application/json" || raw == "application/xml" ||
            raw == "application/javascript" || raw == "application/x-sh" ||
            raw.endsWith("+json") || raw.endsWith("+xml")
        ) {
            return true
        }
        if (ext in TEXT_EXTENSIONS) return true
        val lowerName = fileName.lowercase(Locale.ROOT)
        return lowerName == "dockerfile" || lowerName == "makefile" || lowerName == "license" || lowerName == "readme"
    }
}
