package es.zombielawng.nom.homeandi.util

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * Document attachment extraction (Phase 3.3), mirroring iOS
 * `ChatViewModel.addDocumentAttachment` plus plan D7 (PdfBox-Android):
 *
 *  - PDFs -> text via PdfBox-Android
 *  - valid UTF-8 files -> plain text
 *  - anything else -> `[Binary file context omitted]` (iOS parity)
 *
 * Documents are capped at 50 MB (iOS parity).
 */
object DocumentTextExtractor {

    const val MAX_SIZE_BYTES = 50L * 1024 * 1024
    const val BINARY_FALLBACK = "[Binary file context omitted]"

    /**
     * PdfBox-Android ships its font/glyph resources inside the APK's assets
     * tree, but its classes look them up on the classpath first. The library
     * provides [PDFBoxResourceLoader.init] to bridge asset loading; without
     * it, e.g. GlyphList's static initializer fails with an
     * ExceptionInInitializerError on the first PDFTextStripper use.
     */
    fun initAndroidResources(context: Context) {
        runCatching {
            com.tom_roush.pdfbox.android.PDFBoxResourceLoader.init(context.applicationContext)
        }
    }

    private val TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "csv", "tsv", "log", "xml", "yaml", "yml",
        "html", "htm", "css", "js", "ts", "py", "java", "kt", "kts", "sh", "bat",
        "conf", "ini", "toml", "properties", "sql", "rst", "text"
    )

    /**
     * Reads metadata + text for a picked document URI and builds an
     * [AttachmentRecord]. Fails with a user-facing message when the file is
     * too large or unreadable.
     */
    fun attachFromUri(context: Context, uri: Uri): Result<AttachmentRecord> {
        return try {
            val fileName = resolveFileName(context, uri)
            val sizeBytes = querySizeBytes(context, uri)
            if (sizeBytes > MAX_SIZE_BYTES) {
                return Result.failure(IllegalArgumentException("Document file size exceeds the 50 MB limit."))
            }

            initAndroidResources(context)

            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
            val bytes = readBytesCapped(context, uri)
                ?: return Result.failure(IllegalArgumentException("Could not read the selected file."))

            if (bytes.size > MAX_SIZE_BYTES) {
                return Result.failure(IllegalArgumentException("Document file size exceeds the 50 MB limit."))
            }

            val text = extractText(bytes, mime, fileName)
            Result.success(
                AttachmentRecord(
                    path = uri.toString(),
                    type = AttachmentRecord.TYPE_DOCUMENT,
                    fileName = fileName,
                    sizeBytes = if (sizeBytes > 0) sizeBytes else bytes.size.toLong(),
                    extractedText = text
                )
            )
        } catch (e: IllegalArgumentException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("Could not read the selected file."))
        }
    }

    /** PDF via PdfBox-Android, strict UTF-8 for text, binary fallback otherwise. */
    fun extractText(bytes: ByteArray, mime: String?, fileName: String): String {
        val isPdf = mime?.equals("application/pdf", ignoreCase = true) == true ||
            fileName.endsWith(".pdf", ignoreCase = true)
        if (isPdf) {
            return extractPdfText(bytes)
        }

        // iOS parity: String(data:, encoding: .utf8) — strict decode; on
        // failure fall back to the binary placeholder.
        return try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            BINARY_FALLBACK
        }
    }

    private fun extractPdfText(bytes: ByteArray): String {
        return try {
            // PdfBox-Android repackages PdfBox under com.tom_roush.*. Text
            // extraction of unencrypted PDFs needs no JCE provider juggling;
            // anything PdfBox cannot parse falls back to the binary placeholder.
            com.tom_roush.pdfbox.pdmodel.PDDocument
                .load(java.io.ByteArrayInputStream(bytes))
                .use { document ->
                    com.tom_roush.pdfbox.text.PDFTextStripper().getText(document)
                }
        } catch (e: Throwable) {
            // Throwable, not Exception: pdfbox class initialization can raise
            // ExceptionInInitializerError/NoClassDefFoundError; an unparseable
            // PDF must degrade to the binary placeholder, never crash the app.
            BINARY_FALLBACK
        }
    }

    /** Best-effort display name from the SAF metadata, else a generic fallback. */
    fun resolveFileName(context: Context, uri: Uri): String {
        var cursor: Cursor? = null
        try {
            cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) {
                    val name = cursor.getString(index)
                    if (!name.isNullOrBlank()) return name
                }
            }
        } catch (e: Exception) {
            // fall through
        } finally {
            cursor?.close()
        }
        return FileDownloadHelper.getFileName(uri.toString())
    }

    /** Declared size from SAF metadata, or -1 when unknown. */
    fun querySizeBytes(context: Context, uri: Uri): Long {
        var cursor: Cursor? = null
        try {
            cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            if (cursor != null && cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.SIZE)
                if (index >= 0 && !cursor.isNull(index)) {
                    return cursor.getLong(index)
                }
            }
        } catch (e: Exception) {
            // fall through
        } finally {
            cursor?.close()
        }
        return -1L
    }

    /** Reads at most MAX_SIZE_BYTES + 1 so oversized files are rejected early. */
    private fun readBytesCapped(context: Context, uri: Uri): ByteArray? {
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val buffer = ByteArrayOutputStream()
                val chunk = ByteArray(16 * 1024)
                var total = 0
                while (true) {
                    val read = input.read(chunk)
                    if (read == -1) break
                    total += read
                    if (total > MAX_SIZE_BYTES) return null
                    buffer.write(chunk, 0, read)
                }
                buffer.toByteArray()
            }
        } catch (e: Exception) {
            null
        }
    }
}