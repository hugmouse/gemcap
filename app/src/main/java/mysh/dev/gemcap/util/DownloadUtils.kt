package mysh.dev.gemcap.util

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets

object DownloadUtils {

    fun saveToDownloads(
        context: Context,
        data: ByteArray,
        fileName: String,
        mimeType: String
    ): Result<String> = writeToMediaStore(context, fileName, mimeType) { outputStream ->
        outputStream.write(data)
    }

    fun saveToDownloads(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String
    ): Result<String> = writeToMediaStore(context, fileName, mimeType) { outputStream ->
        sourceFile.inputStream().buffered().use { input ->
            input.copyTo(outputStream)
        }
    }

    private fun writeToMediaStore(
        context: Context,
        fileName: String,
        mimeType: String,
        writeContent: (java.io.OutputStream) -> Unit
    ): Result<String> {
        var pendingUri: Uri? = null
        return try {
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                ?: return Result.failure(Exception("Failed to create download entry"))
            pendingUri = uri

            resolver.openOutputStream(uri)?.use { outputStream ->
                writeContent(outputStream)
            } ?: run {
                resolver.delete(uri, null, null)
                return Result.failure(Exception("Failed to open output stream"))
            }

            contentValues.clear()
            contentValues.put(MediaStore.Downloads.IS_PENDING, 0)
            val updated = resolver.update(uri, contentValues, null, null)
            if (updated == 0) {
                resolver.delete(uri, null, null)
                return Result.failure(Exception("Failed to finalize download entry"))
            }

            Result.success("Downloads/$fileName")
        } catch (e: Exception) {
            pendingUri?.let { context.contentResolver.delete(it, null, null) }
            Result.failure(e)
        }
    }

    fun suggestFileName(url: String, mimeType: String): String {
        val urlFileName = decodedPathSegment(url)

        if (urlFileName != null && urlFileName.contains(".")) {
            return urlFileName
        }

        val extension = mimeTypeToExtension(mimeType)
        val baseName = urlFileName ?: "download_${System.currentTimeMillis()}"

        return if (baseName.contains(".")) baseName else "$baseName.$extension"
    }

    /**
     * Percent-decoded final path segment of [url] (query and fragment
     * stripped first), or null when there is no usable name (blank, "."
     * or ".."). Decoding is UTF-8 %XX only — '+' stays a literal plus in
     * a path segment, so URLDecoder is deliberately not used. Decoded
     * path separators are flattened to '_' so a %2F cannot smuggle a
     * directory into the display name.
     */
    private fun decodedPathSegment(url: String): String? {
        // Parsed URI path when available (so a host-only URL yields no
        // segment rather than its hostname); manual query/fragment
        // stripping as the fallback for unparseable strings.
        val parsedPath = try {
            URI(url).rawPath
        } catch (_: Exception) {
            null
        }
        val pathOnly = parsedPath ?: run {
            val cut = url.indexOfFirst { it == '?' || it == '#' }
            if (cut >= 0) url.substring(0, cut) else url
        }
        val decoded = percentDecodeUtf8(pathOnly.substringAfterLast('/'))
            .replace('/', '_')
            .replace('\\', '_')
        return decoded.takeIf { it.isNotBlank() && it != "." && it != ".." }
    }

    private fun percentDecodeUtf8(segment: String): String {
        val bytes = ByteArrayOutputStream(segment.length)
        var i = 0
        while (i < segment.length) {
            val c = segment[i]
            if (c == '%' && i + 2 < segment.length) {
                val hi = Character.digit(segment[i + 1], 16)
                val lo = Character.digit(segment[i + 2], 16)
                if (hi >= 0 && lo >= 0) {
                    bytes.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            // Literal char (possibly one half of a surrogate pair): keep
            // its UTF-8 bytes so the final decode round-trips it.
            val end = if (c.isHighSurrogate() && i + 1 < segment.length &&
                segment[i + 1].isLowSurrogate()
            ) {
                i + 2
            } else {
                i + 1
            }
            bytes.write(segment.substring(i, end).toByteArray(StandardCharsets.UTF_8))
            i = end
        }
        return String(bytes.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun mimeTypeToExtension(mimeType: String): String {
        val normalized = mimeType.lowercase()
        val ext = try {
            MimeTypeMap.getSingleton().getExtensionFromMimeType(normalized)
        } catch (_: Exception) {
            // MimeTypeMap is unavailable (e.g. local unit tests); fall back
            // to the common-type table below.
            null
        }
        if (ext != null) return ext
        return COMMON_MIME_EXTENSIONS[normalized] ?: "bin"
    }

    private val COMMON_MIME_EXTENSIONS = mapOf(
        "image/png" to "png",
        "image/jpeg" to "jpg",
        "image/gif" to "gif",
        "image/bmp" to "bmp",
        "image/webp" to "webp",
        "image/svg+xml" to "svg",
        "image/x-icon" to "ico",
        "image/avif" to "avif",
        "audio/mpeg" to "mp3",
        "audio/ogg" to "ogg",
        "audio/wav" to "wav",
        "audio/x-wav" to "wav",
        "audio/flac" to "flac",
        "audio/aac" to "aac",
        "audio/mp4" to "m4a",
        "audio/opus" to "opus",
        "video/webm" to "webm",
        "video/mp4" to "mp4",
        "video/ogg" to "ogv",
        "video/x-msvideo" to "avi",
        "video/quicktime" to "mov",
        "video/x-matroska" to "mkv",
        "video/x-flv" to "flv",
        "video/x-ms-wmv" to "wmv",
        "text/plain" to "txt",
        "text/gemini" to "gmi",
        "application/octet-stream" to "bin"
    )
}
