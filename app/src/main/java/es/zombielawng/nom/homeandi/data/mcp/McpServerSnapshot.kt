package es.zombielawng.nom.homeandi.data.mcp

import android.net.Uri
import es.zombielawng.nom.homeandi.data.local.McpServerEntity
import java.util.Locale

/**
 * Phase 8: value snapshot of [McpServerEntity] for crossing the
 * repository/UI boundary (iOS `MCPServerSnapshot` parity). The bearer token
 * is NOT part of the snapshot — it lives in the Keystore-backed
 * [es.zombielawng.nom.homeandi.data.security.SecretStore] under
 * `mcp.<id>` (iOS KeychainManager parity) and is fetched at connect time.
 */
data class McpServerSnapshot(
    val id: String,
    val name: String,
    val endpointURLString: String,
    val isEnabled: Boolean,
    val allowSelfSignedTLS: Boolean,
    val disabledToolNames: Set<String> = emptySet()
) {
    companion object {
        fun from(entity: McpServerEntity): McpServerSnapshot = McpServerSnapshot(
            id = entity.id,
            name = entity.name,
            endpointURLString = entity.url,
            isEnabled = entity.enabled,
            allowSelfSignedTLS = entity.allowSelfSigned,
            disabledToolNames = McpDisabledTools.decode(entity.disabledToolNamesJson)
        )
    }

    /**
     * iOS `endpointURL` parity: trimmed, http/https scheme, non-empty host —
     * null when the stored URL is unusable.
     */
    val endpointURL: Uri?
        get() {
            val trimmed = endpointURLString.trim()
            if (trimmed.isEmpty()) return null
            return runCatching { Uri.parse(trimmed) }.getOrNull()?.takeIf { uri ->
                val scheme = uri.scheme?.lowercase(Locale.US)
                (scheme == "http" || scheme == "https") && !uri.host.isNullOrEmpty()
            }
        }

    fun isToolEnabled(toolName: String): Boolean = !disabledToolNames.contains(toolName)
}

/**
 * Phase 8: JSON-array codec for the `disabledToolNamesJson` column
 * (array-on-server-row decision). Encoded sorted, matching the iOS editor's
 * `Array(disabledToolNames).sorted()` save path.
 */
object McpDisabledTools {

    fun encode(names: Collection<String>): String {
        val sorted = names.toSortedSet()
        if (sorted.isEmpty()) return "[]"
        val builder = StringBuilder("[")
        sorted.forEachIndexed { index, name ->
            if (index > 0) builder.append(',')
            builder.append('"').append(escape(name)).append('"')
        }
        builder.append(']')
        return builder.toString()
    }

    fun decode(json: String?): Set<String> {
        if (json.isNullOrBlank()) return emptySet()
        return runCatching {
            val array = org.json.JSONArray(json)
            val names = mutableSetOf<String>()
            for (i in 0 until array.length()) {
                array.optString(i).takeIf { it.isNotEmpty() }?.let(names::add)
            }
            names
        }.getOrDefault(emptySet())
    }

    private fun escape(raw: String): String = raw
        .replace("\\", "\\\\")
        .replace("\"", "\\\"")
        .replace("\n", "\\n")
        .replace("\r", "\\r")
        .replace("\t", "\\t")
}
