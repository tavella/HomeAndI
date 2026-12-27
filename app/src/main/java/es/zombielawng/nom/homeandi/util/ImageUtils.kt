package es.zombielawng.nom.homeandi.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Log
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.util.UUID

/**
 * Image attachment pipeline (Phase 3.1), ported from iOS
 * `ImageProcessingHelper.swift`: longest edge <= 1568 px, JPEG quality 0.8
 * stepping down (by 0.1) while the result exceeds 1 MB, floor 0.35.
 */
object ImageUtils {

    const val MAX_DIMENSION = 1568
    private const val DEFAULT_QUALITY = 0.8f
    private const val TARGET_MAX_BYTES = 1_000_000 // 1 MB target
    private const val QUALITY_STEP = 0.1f
    private const val MIN_QUALITY = 0.35f

    private const val TAG = "ImageUtils"

    /**
     * Converts a local file path or Content URI into a Base64 Data URI string
     * formatted for OpenAI Multimodal Vision APIs (e.g. "data:image/jpeg;base64,...").
     * Images are downsampled/compressed first (iOS parity); if decoding fails
     * the raw bytes are passed through unchanged.
     *
     * Returns null when the source cannot be read at all (e.g. a photo-picker
     * grant revoked by a reinstall). Callers must never fall back to sending
     * the raw path: the server rejects non-data-URI images with HTTP 400, which
     * would fail the turn and poison every future send in the session.
     */
    fun pathToBase64DataUrl(context: Context?, pathOrUriString: String): String? {
        return try {
            val bytes = readBytes(context, pathOrUriString)?.use { it.readBytes() }
                ?: return null

            val processed = processImageBytes(context, pathOrUriString, bytes)
            val (outBytes, mime) = if (processed != null) {
                processed to "image/jpeg"
            } else {
                // Not decodable as a bitmap (or decode failed): send raw bytes.
                val mimeFromExt = when {
                    pathOrUriString.contains(".png", ignoreCase = true) -> "image/png"
                    pathOrUriString.contains(".webp", ignoreCase = true) -> "image/webp"
                    pathOrUriString.contains(".gif", ignoreCase = true) -> "image/gif"
                    else -> "image/jpeg"
                }
                bytes to mimeFromExt
            }

            val encoded = Base64.encodeToString(outBytes, Base64.NO_WRAP)
            "data:$mime;base64,$encoded"
        } catch (e: Exception) {
            Log.w(TAG, "Could not read image for base64 encoding: $pathOrUriString", e)
            null
        }
    }

    /**
     * Phase 3 durability fix: copies a picked photo into app-private storage
     * (`filesDir/attachments/<uuid>.<ext>`) and builds an [AttachmentRecord]
     * pointing at the copy. Photo-picker content URIs only carry a temporary
     * read grant; once it is lost (reinstall, backup restore) neither Coil
     * thumbnails nor the wire pipeline can read them any more. iOS stores
     * picked images as local files, so this matches its durability model.
     *
     * Returns null when the source cannot be read or the copy fails.
     */
    fun persistPickedImage(context: Context, uri: Uri): AttachmentRecord? {
        return try {
            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return null
            if (bytes.isEmpty()) return null

            val dir = File(context.filesDir, "attachments").apply { mkdirs() }
            val ext = extensionFor(context, uri)
            val file = File(dir, "${UUID.randomUUID()}.$ext")
            file.writeBytes(bytes)

            AttachmentRecord(
                path = file.absolutePath,
                type = AttachmentRecord.TYPE_IMAGE,
                fileName = displayNameFor(context, uri) ?: file.name,
                sizeBytes = file.length()
            )
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist picked image", e)
            null
        }
    }

    private fun extensionFor(context: Context, uri: Uri): String {
        val mimeExt = when (runCatching { context.contentResolver.getType(uri) }.getOrNull()) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/heif", "image/heic" -> "heic"
            else -> null
        }
        if (mimeExt != null) return mimeExt
        return uri.lastPathSegment?.substringAfterLast('.', "")
            ?.takeIf { it.isNotBlank() && it.length <= 5 }
            ?: "jpg"
    }

    private fun displayNameFor(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
                } else null
            }
    }.getOrNull()

    /**
     * Downsamples to <= [MAX_DIMENSION] px longest edge and compresses to JPEG
     * (quality 0.8, stepping down toward 0.35) targeting under 1 MB.
     * Returns null when the input is not a decodable image.
     */
    fun processImageBytes(context: Context?, pathOrUriString: String, bytes: ByteArray): ByteArray? {
        return try {
            // 1. Bounds-only decode to pick a power-of-two inSampleSize.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            var sampleSize = 1
            var largestEdge = maxOf(bounds.outWidth, bounds.outHeight)
            while (largestEdge / (sampleSize * 2) >= MAX_DIMENSION) {
                sampleSize *= 2
            }

            var bitmap = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sampleSize }
            ) ?: return null

            // 2. Apply EXIF orientation (camera photos), then exact-scale.
            bitmap = applyExifOrientation(context, pathOrUriString, bitmap)
            bitmap = scaleToMaxDimension(bitmap)

            // 3. Flatten alpha onto white, then quality-step JPEG compress.
            val flattened = flattenAlpha(bitmap)
            val jpeg = compressSteppingToTarget(flattened)

            if (bitmap !== flattened && !flattened.isRecycled) flattened.recycle()
            if (!bitmap.isRecycled) bitmap.recycle()

            Log.d(TAG, "Processed image ${bytes.size} -> ${jpeg?.size ?: -1} bytes")
            jpeg
        } catch (e: Exception) {
            Log.w(TAG, "Image processing failed, sending raw bytes", e)
            null
        }
    }

    private fun scaleToMaxDimension(bitmap: Bitmap): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= MAX_DIMENSION) return bitmap
        val ratio = MAX_DIMENSION.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * ratio).toInt().coerceAtLeast(1),
            (bitmap.height * ratio).toInt().coerceAtLeast(1),
            true
        )
        if (scaled !== bitmap && !bitmap.isRecycled) bitmap.recycle()
        return scaled
    }

    private fun flattenAlpha(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        val flattened = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(flattened)
        canvas.drawColor(android.graphics.Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return flattened
    }

    private fun compressSteppingToTarget(bitmap: Bitmap): ByteArray? {
        var quality = DEFAULT_QUALITY
        var jpeg = compressJpeg(bitmap, quality) ?: return null

        // iOS parity: while over target and quality above the floor, step down.
        while (jpeg.size > TARGET_MAX_BYTES && quality > MIN_QUALITY) {
            quality -= QUALITY_STEP
            compressJpeg(bitmap, quality)?.let { jpeg = it }
        }
        return jpeg
    }

    private fun compressJpeg(bitmap: Bitmap, quality: Float): ByteArray? {
        val stream = java.io.ByteArrayOutputStream()
        return if (bitmap.compress(Bitmap.CompressFormat.JPEG, (quality * 100).toInt(), stream)) {
            stream.toByteArray()
        } else {
            null
        }
    }

    private fun applyExifOrientation(context: Context?, pathOrUriString: String, bitmap: Bitmap): Bitmap {
        val transform = try {
            when {
                pathOrUriString.startsWith("content://") && context != null -> {
                    context.contentResolver.openInputStream(Uri.parse(pathOrUriString))?.use { stream ->
                        ExifInterface(stream).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                        )
                    }
                }
                else -> {
                    val file = File(pathOrUriString)
                    if (file.exists()) {
                        ExifInterface(file).getAttributeInt(
                            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                        )
                    } else null
                }
            }
        } catch (e: Exception) {
            null
        }

        if (transform == null || transform == ExifInterface.ORIENTATION_NORMAL) return bitmap

        val rotation = when (transform) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rotation == 0f) return bitmap

        val matrix = Matrix().apply { postRotate(rotation) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap && !bitmap.isRecycled) bitmap.recycle()
        return rotated
    }

    private fun readBytes(context: Context?, pathOrUriString: String): InputStream? = when {
        pathOrUriString.startsWith("content://") && context != null ->
            context.contentResolver.openInputStream(Uri.parse(pathOrUriString))
        pathOrUriString.startsWith("file://") -> {
            val file = File(Uri.parse(pathOrUriString).path ?: pathOrUriString)
            if (file.exists()) FileInputStream(file) else null
        }
        else -> {
            val file = File(pathOrUriString)
            if (file.exists()) FileInputStream(file) else null
        }
    }
}