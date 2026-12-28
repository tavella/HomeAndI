package es.zombielawng.nom.homeandi.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.mcp.McpToolCallMetadata
import es.zombielawng.nom.homeandi.ui.chat.ActiveToolCallStatus
import com.google.gson.Gson
import kotlinx.coroutines.delay

/**
 * Phase 8.7: tool call status pill (iOS `ToolCallStatusPillView` parity).
 * Renders persisted `role=tool` messages with MCP metadata, and live
 * in-progress tool calls during generation.
 */
@Composable
fun ToolCallStatusPill(
    state: ToolCallPillState,
    modifier: Modifier = Modifier
) {
    var isExpanded by remember { mutableStateOf(false) }
    var isCopied by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current

    val statusTint = when {
        state.isRunning -> MaterialTheme.colorScheme.primary
        state.isError -> MaterialTheme.colorScheme.error
        else -> Color(0xFF00897B) // teal
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
        shape = RoundedCornerShape(if (isExpanded) 14.dp else 16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            // Header row: icon, server badge, tool name, status icon, duration, chevron
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { isExpanded = !isExpanded }
            ) {
                if (state.isRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = statusTint
                    )
                } else {
                    Icon(
                        imageVector = if (state.isError) Icons.Rounded.Warning else Icons.Rounded.Build,
                        contentDescription = null,
                        tint = statusTint,
                        modifier = Modifier.size(14.dp)
                    )
                }

                state.serverName?.let { serverName ->
                    if (serverName.isNotEmpty()) {
                        Text(
                            text = serverName,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = statusTint,
                            modifier = Modifier
                                .background(
                                    color = statusTint.copy(alpha = 0.15f),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Text(
                    text = state.toolName,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.weight(1f, fill = false)
                )

                if (!state.isRunning) {
                    Icon(
                        imageVector = if (state.isError) Icons.Rounded.Close else Icons.Rounded.Check,
                        contentDescription = null,
                        tint = if (state.isError) MaterialTheme.colorScheme.error else Color(0xFF4CAF50),
                        modifier = Modifier.size(14.dp)
                    )
                }

                state.durationMs?.let { duration ->
                    Text(
                        text = "$duration ms",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Icon(
                    imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp)
                )
            }

            // Expanded content: arguments + output
            AnimatedVisibility(
                visible = isExpanded,
                enter = expandVertically(animationSpec = tween(250)) + androidx.compose.animation.fadeIn(),
                exit = shrinkVertically(animationSpec = tween(250)) + androidx.compose.animation.fadeOut()
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp)
                ) {
                    if (state.argumentsText.isNotBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = "Arguments",
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = prettyJSONIfPossible(state.argumentsText),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    }

                    if (state.outputText != null && state.outputText.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "Output",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                TextButton(
                                    onClick = {
                                        clipboardManager.setText(AnnotatedString(state.outputText))
                                        isCopied = true
                                    }
                                ) {
                                    Icon(
                                        imageVector = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = if (isCopied) "Copied" else "Copy Output",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = prettyJSONIfPossible(state.outputText),
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (state.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(8.dp)
                                )
                            }
                        }
                    } else if (state.isRunning) {
                        Text(
                            text = "Executing tool on server...",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    // Auto-reset "Copied" state after 1.5s
    LaunchedEffect(isCopied) {
        if (isCopied) {
            delay(1500)
            isCopied = false
        }
    }
}

/**
 * Phase 8.7: parse a persisted `role=tool` message into pill state.
 * Decodes `groundingMetadataJson` for MCP tool calls; falls back to
 * `name` field for legacy web_search or unknown tools.
 */
fun ChatMessageEntity.toToolCallPillState(): ToolCallPillState {
    val metadata = groundingMetadataJson?.let { json ->
        runCatching {
            Gson().fromJson(json, McpToolCallMetadata::class.java)
        }.getOrNull()
    }

    return if (metadata != null) {
        ToolCallPillState(
            serverName = metadata.serverName,
            toolName = metadata.rawToolName,
            argumentsText = metadata.arguments,
            outputText = content,
            isRunning = false,
            isError = metadata.isError,
            durationMs = metadata.durationMs
        )
    } else {
        // Fallback: use message.name (e.g., "web_search") or default to "tool"
        ToolCallPillState(
            serverName = null,
            toolName = name ?: "tool",
            argumentsText = "",
            outputText = content,
            isRunning = false,
            isError = status == "ERROR",
            durationMs = null
        )
    }
}

/**
 * Phase 8.7: convert live active tool call status into pill state.
 */
fun ActiveToolCallStatus.toToolCallPillState(): ToolCallPillState {
    return ToolCallPillState(
        serverName = null, // iOS passes serverName; we don't have it in ActiveToolCallStatus yet
        toolName = toolName,
        argumentsText = "", // iOS passes arguments; we don't have it yet
        outputText = null,
        isRunning = true,
        isError = false,
        durationMs = null
    )
}

/**
 * Phase 8.7: pill UI state (extracted from message or active status).
 */
data class ToolCallPillState(
    val serverName: String?,
    val toolName: String,
    val argumentsText: String,
    val outputText: String?,
    val isRunning: Boolean,
    val isError: Boolean,
    val durationMs: Int?
)

/**
 * Pretty-print JSON if possible; return raw string otherwise.
 */
private fun prettyJSONIfPossible(raw: String): String {
    val trimmed = raw.trim()
    return runCatching {
        val gson = Gson()
        val jsonElement = gson.fromJson(trimmed, com.google.gson.JsonElement::class.java)
        gson.newBuilder().setPrettyPrinting().create().toJson(jsonElement)
    }.getOrNull() ?: raw
}