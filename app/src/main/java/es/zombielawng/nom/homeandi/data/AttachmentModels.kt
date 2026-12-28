package es.zombielawng.nom.homeandi.data

import com.google.gson.Gson
import com.google.gson.JsonParser

/**
 * A single chat attachment (Phase 3). Images carry a [path] (file path or
 * content:// URI) that is base64-encoded into an OpenAI `image_url` part at
 * request time; documents carry [extractedText] instead of being re-read.
 *
 * Serialized into `chat_messages.attachmentPathsJson` as a JSON object array
 * by [AttachmentCodec], which also parses the legacy plain-string-array format
 * written before Phase 3.
 */
data class AttachmentRecord(
    /** File path or content:// URI. Empty for pasted-text attachments. */
    @com.google.gson.annotations.SerializedName("path")
    val path: String,
    /** "image" or "document". */
    @com.google.gson.annotations.SerializedName("type")
    val type: String,
    @com.google.gson.annotations.SerializedName("fileName")
    val fileName: String,
    @com.google.gson.annotations.SerializedName("sizeBytes")
    val sizeBytes: Long = 0,
    /** Extracted/plain text for document attachments; null for images. */
    @com.google.gson.annotations.SerializedName("extractedText")
    val extractedText: String? = null
) {
    val isImage: Boolean get() = type == "image"

    companion object {
        const val TYPE_IMAGE = "image"
        const val TYPE_DOCUMENT = "document"
    }
}

/**
 * Encode/decode [AttachmentRecord] lists for the `attachmentPathsJson` column.
 *
 * Backward compatibility: rows written before Phase 3 store a plain JSON array
 * of path strings (all photos). Those decode into image records so existing
 * transcripts keep rendering and sending.
 */
object AttachmentCodec {

    private val gson = Gson()

    fun encode(records: List<AttachmentRecord>): String = gson.toJson(records)

    fun decode(json: String?): List<AttachmentRecord> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val element = JsonParser.parseString(json)
            if (!element.isJsonArray) return emptyList()
            element.asJsonArray.mapNotNull { item ->
                when {
                    // Legacy format: bare path string -> photo attachment.
                    item.isJsonPrimitive -> {
                        val path = item.asString
                        if (path.isBlank()) {
                            null
                        } else {
                            AttachmentRecord(
                                path = path,
                                type = AttachmentRecord.TYPE_IMAGE,
                                fileName = path.substringAfterLast('/')
                            )
                        }
                    }
                    item.isJsonObject -> {
                        val obj = item.asJsonObject
                        val path = obj.stringOr("path", "") ?: ""
                        val type = obj.stringOr("type", AttachmentRecord.TYPE_DOCUMENT)
                            ?: AttachmentRecord.TYPE_DOCUMENT
                        val fileName = obj.stringOr("fileName", null) ?: path.substringAfterLast('/')
                        val sizeBytes = obj.longOr("sizeBytes", 0L)
                        val extractedText = obj.stringOr("extractedText", null)
                        if (path.isBlank() && extractedText.isNullOrBlank()) {
                            null
                        } else {
                            AttachmentRecord(path, type, fileName, sizeBytes, extractedText)
                        }
                    }
                    else -> null
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun com.google.gson.JsonObject.stringOr(name: String, default: String?): String? =
        get(name)?.takeIf { it.isJsonPrimitive }?.asString ?: default

    private fun com.google.gson.JsonObject.longOr(name: String, default: Long): Long =
        get(name)?.takeIf { it.isJsonPrimitive }?.asLong ?: default
}