package es.zombielawng.nom.homeandi.ui.components

import androidx.compose.foundation.BorderStroke

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import android.widget.Toast
import kotlinx.coroutines.launch
import es.zombielawng.nom.homeandi.util.FileDownloadHelper
import es.zombielawng.nom.homeandi.util.stripThinkingTags
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import es.zombielawng.nom.homeandi.data.AttachmentCodec
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import androidx.compose.material.icons.rounded.Description
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ChatBubble(
    message: ChatMessageEntity,
    onAttachmentClick: (AttachmentRecord) -> Unit = {},
    /** Phase 2.8: re-run the turn this assistant message answered. */
    onRegenerate: () -> Unit = {},
    /** Live reasoning text (from `reasoning_content` deltas); ephemeral, not persisted. */
    reasoning: String = "",
    /** True while this bubble is being streamed — thinking section starts expanded. */
    isStreaming: Boolean = false,
    /** Phase 4.3: jump-to-message flash — tints the bubble yellow while true. */
    highlight: Boolean = false,
    modifier: Modifier = Modifier
) {
    val isUser = message.role.lowercase() == "user"
    val alignment = if (isUser) Alignment.CenterEnd else Alignment.CenterStart

    val bubbleShape = if (isUser) {
        RoundedCornerShape(topStart = 16.dp, topEnd = 4.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
    } else {
        RoundedCornerShape(topStart = 4.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 16.dp)
    }

    val baseBubbleBg = if (isUser) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }

    // Phase 4.3: yellow tint while the jump highlight is active; ChatScreen
    // clears the target after 2 s, so the tint appears and fades with it.
    val bubbleBg = if (highlight) {
        androidx.compose.ui.graphics.lerp(baseBubbleBg, Color(0xFFFFEB3B), 0.40f)
    } else {
        baseBubbleBg
    }

    val contentColor = if (isUser) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val formattedTime = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp))
    val attachments = AttachmentCodec.decode(message.attachmentPathsJson)

    var showMenu by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp, horizontal = 12.dp),
        contentAlignment = alignment
    ) {
        Row(
            horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
            verticalAlignment = Alignment.Top,
            modifier = Modifier.fillMaxWidth(0.92f)
        ) {
            if (!isUser) {
                Surface(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(16.dp)),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Android,
                        contentDescription = "Assistant Icon",
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(6.dp)
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
            }

            Box {
                Surface(
                    shape = bubbleShape,
                    color = bubbleBg,
                    shadowElevation = 1.dp,
                    modifier = Modifier.combinedClickable(
                        onClick = {},
                        onLongClick = { showMenu = true }
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        if (attachments.isNotEmpty()) {
                            LazyRow(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(bottom = 8.dp)
                            ) {
                                items(attachments) { record ->
                                    if (record.isImage) {
                                        AsyncImage(
                                            model = record.path,
                                            contentDescription = "Attachment Thumbnail",
                                            modifier = Modifier
                                                .size(100.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onAttachmentClick(record) },
                                            contentScale = ContentScale.Crop
                                        )
                                    } else {
                                        // Document attachment chip (Phase 3.3)
                                        Surface(
                                            modifier = Modifier
                                                .height(48.dp)
                                                .widthIn(max = 180.dp)
                                                .clip(RoundedCornerShape(8.dp))
                                                .clickable { onAttachmentClick(record) },
                                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier.padding(horizontal = 10.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Rounded.Description,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(20.dp)
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    text = record.fileName,
                                                    fontSize = 12.sp,
                                                    maxLines = 2,
                                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Reasoning section (phase 2.6): collapsible, fed by live
                        // reasoning_content deltas; expanded by default while streaming.
                        if (!isUser && reasoning.isNotBlank()) {
                            ThinkingSection(
                                text = reasoning,
                                isStreaming = isStreaming,
                                modifier = Modifier.padding(bottom = 6.dp)
                            )
                        }

                        // Rich Text & Markdown Rendering
                        // (<think>/<thought> blocks are stripped — iOS parity)
                        val displayContent = if (isUser) message.content else stripThinkingTags(message.content)
                        if (displayContent.isNotBlank()) {
                            // Phase 9.2: User message collapse for long messages (iOS parity)
                            if (isUser) {
                                UserMessageContent(
                                    content = displayContent,
                                    contentColor = contentColor,
                                    isStreaming = isStreaming
                                )
                            } else {
                                // Phase 9.1: Parse into blocks for code block cards vs text
                                val blocks = remember(displayContent) { parseMarkdownBlocks(displayContent) }
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (block in blocks) {
                                        when (block) {
                                            is MarkdownBlock.CodeBlock -> {
                                                CodeBlockCard(
                                                    language = block.language,
                                                    code = block.code
                                                )
                                            }
                                            is MarkdownBlock.TextBlock -> {
                                                MarkdownRenderer(
                                                    markdown = block.text,
                                                    textColor = contentColor,
                                                    isStreaming = isStreaming
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Phase 7.4: grounding badge — shown when the inference
                        // server made a web call (iOS MessageBubbleView parity).
                        if (!isUser) {
                            GroundingBadge(groundingMetadataJson = message.groundingMetadataJson)
                        }

                        Spacer(modifier = Modifier.height(4.dp))

                        Row(
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            if (message.status == "ERROR") {
                                Icon(
                                    imageVector = Icons.Rounded.Error,
                                    contentDescription = "Error Sending",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                            }

                            // Token tracking (iOS tokenCount parity): server-reported
                            // usage, shown only when the server sent it.
                            if (!isUser && message.completionTokens != null) {
                                Text(
                                    text = if (message.promptTokens != null) {
                                        "↑${message.promptTokens} ↓${message.completionTokens}"
                                    } else {
                                        "↓${message.completionTokens} tokens"
                                    },
                                    fontSize = 10.sp,
                                    color = contentColor.copy(alpha = 0.6f)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                            }

                            Text(
                                text = formattedTime,
                                fontSize = 10.sp,
                                color = contentColor.copy(alpha = 0.6f)
                            )
                        }
                    }
                }

                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text("Copy Text") },
                        onClick = {
                            clipboardManager.setText(AnnotatedString(message.content))
                            Toast.makeText(context, "Text copied", Toast.LENGTH_SHORT).show()
                            showMenu = false
                        }
                    )
                    // Phase 9.2: Share message via Android Sharesheet
                    DropdownMenuItem(
                        text = { Text("Share") },
                        onClick = {
                            showMenu = false
                            val sendIntent = android.content.Intent().apply {
                                action = android.content.Intent.ACTION_SEND
                                putExtra(android.content.Intent.EXTRA_TEXT, message.content)
                                type = "text/plain"
                            }
                            val shareIntent = android.content.Intent.createChooser(sendIntent, "Share message")
                            context.startActivity(shareIntent)
                        }
                    )
                    if (!isUser) {
                        DropdownMenuItem(
                            text = { Text("Regenerate Response") },
                            onClick = {
                                showMenu = false
                                onRegenerate()
                            }
                        )
                    }
                    if (attachments.isNotEmpty()) {
                        val fileRecords = attachments.filter { it.path.isNotBlank() }
                        DropdownMenuItem(
                            text = { Text("Copy Attachment URI(s)") },
                            onClick = {
                                val pathsText = fileRecords.joinToString("\n") { it.path }
                                clipboardManager.setText(AnnotatedString(pathsText))
                                Toast.makeText(context, "Attachment links copied", Toast.LENGTH_SHORT).show()
                                showMenu = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Save Attachments to Downloads") },
                            onClick = {
                                scope.launch {
                                    var allSaved = true
                                    for (record in fileRecords) {
                                        val success = FileDownloadHelper.saveAttachmentToDownloads(context, record.path)
                                        if (!success) allSaved = false
                                    }
                                    if (allSaved) {
                                        Toast.makeText(context, "All attachments saved to Downloads", Toast.LENGTH_LONG).show()
                                    } else {
                                        Toast.makeText(context, "Some attachments failed to save", Toast.LENGTH_LONG).show()
                                    }
                                }
                                showMenu = false
                            }
                        )
                        val hasMedia = fileRecords.any { record ->
                            val mime = FileDownloadHelper.getMimeType(record.path)
                            mime?.startsWith("image") == true || mime?.startsWith("video") == true
                        }
                        if (hasMedia) {
                            DropdownMenuItem(
                                text = { Text("Save Media to Gallery") },
                                onClick = {
                                    scope.launch {
                                        var allSaved = true
                                        for (record in fileRecords) {
                                            val mime = FileDownloadHelper.getMimeType(record.path)
                                            if (mime?.startsWith("image") == true || mime?.startsWith("video") == true) {
                                                val success = FileDownloadHelper.saveAttachmentToGallery(context, record.path)
                                                if (!success) allSaved = false
                                            }
                                        }
                                        if (allSaved) {
                                            Toast.makeText(context, "Media saved to Gallery", Toast.LENGTH_LONG).show()
                                        } else {
                                            Toast.makeText(context, "Failed to save some media", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                    showMenu = false
                                }
                            )
                        }
                    }
                }
            }

            if (isUser) {
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(16.dp)),
                    color = MaterialTheme.colorScheme.primary
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Person,
                        contentDescription = "User Icon",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.padding(6.dp)
                    )
                }
            }
        }
    }
}

@Composable
fun MarkdownMessage(
    text: String,
    contentColor: Color
) {
    val parts = remember(text) { text.split("```") }
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (i in parts.indices) {
            val part = parts[i]
            if (i % 2 == 1) {
                // Code block
                val lines = part.split("\n")
                val hasLang = lines.firstOrNull()?.trim()?.matches(Regex("^[a-zA-Z\\+\\#]+$")) ?: false
                val codeText = if (hasLang) {
                    lines.drop(1).joinToString("\n").trim()
                } else {
                    part.trim()
                }

                Surface(
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.25f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.15f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = codeText,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        color = contentColor,
                        modifier = Modifier
                            .padding(12.dp)
                            .horizontalScroll(rememberScrollState())
                    )
                }
            } else {
                // Standard markdown text
                if (part.isNotBlank()) {
                    val annotatedString = remember(part) { parseMarkdown(part.trim()) }
                    Text(
                        text = annotatedString,
                        style = MaterialTheme.typography.bodyLarge,
                        color = contentColor
                    )
                }
            }
        }
    }
}

fun parseMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    val lines = text.split("\n")
    for ((index, line) in lines.withIndex()) {
        if (index > 0) {
            append("\n")
        }

        when {
            line.startsWith("# ") -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 21.sp)) {
                    append(parseInlineMarkdown(line.substring(2)))
                }
            }
            line.startsWith("## ") -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 18.sp)) {
                    append(parseInlineMarkdown(line.substring(3)))
                }
            }
            line.startsWith("### ") -> {
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, fontSize = 16.sp)) {
                    append(parseInlineMarkdown(line.substring(4)))
                }
            }
            line.trimStart().startsWith("- ") || line.trimStart().startsWith("* ") -> {
                val indent = line.takeWhile { it.isWhitespace() }
                append(indent)
                append("• ")
                val content = line.trimStart().substring(2)
                append(parseInlineMarkdown(content))
            }
            else -> {
                append(parseInlineMarkdown(line))
            }
        }
    }
}

private fun parseInlineMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) && text.indexOf("**", i + 2) != -1 -> {
                val end = text.indexOf("**", i + 2)
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(text.substring(i + 2, end))
                }
                i = end + 2
            }
            text.startsWith("*", i) && text.indexOf("*", i + 1) != -1 -> {
                val end = text.indexOf("*", i + 1)
                withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) {
                    append(text.substring(i + 1, end))
                }
                i = end + 1
            }
            text.startsWith("`", i) && text.indexOf("`", i + 1) != -1 -> {
                val end = text.indexOf("`", i + 1)
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color.LightGray.copy(alpha = 0.2f))) {
                    append(text.substring(i + 1, end))
                }
                i = end + 1
            }
            text.startsWith("<b>", i) && text.indexOf("</b>", i + 3) != -1 -> {
                val end = text.indexOf("</b>", i + 3)
                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                    append(text.substring(i + 3, end))
                }
                i = end + 5
            }
            text.startsWith("<i>", i) && text.indexOf("</i>", i + 3) != -1 -> {
                val end = text.indexOf("</i>", i + 3)
                withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) {
                    append(text.substring(i + 3, end))
                }
                i = end + 5
            }
            text.startsWith("<code>", i) && text.indexOf("</code>", i + 6) != -1 -> {
                val end = text.indexOf("</code>", i + 6)
                withStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = Color.LightGray.copy(alpha = 0.2f))) {
                    append(text.substring(i + 6, end))
                }
                i = end + 7
            }
            else -> {
                append(text[i].toString())
                i++
            }
        }
    }
}

/**
 * Phase 9.2: User message content with collapse for long messages (iOS MarkdownContentView parity).
 *
 * Shows preview when message is long (>1500 chars or >25 lines), with "Show Full Content" button.
 */
@Composable
private fun UserMessageContent(
    content: String,
    contentColor: Color,
    isStreaming: Boolean
) {
    var isExpanded by remember { mutableStateOf(false) }
    val trimmed = content.trim()
    val lines = trimmed.split("\n")
    val isLong = trimmed.length > 1500 || lines.size > 25

    if (isLong && !isExpanded) {
        // Collapsed view: show preview
        val previewText = if (lines.size > 15) {
            lines.take(15).joinToString("\n") + "\n..."
        } else {
            trimmed.take(800) + "..."
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = previewText,
                style = MaterialTheme.typography.bodyLarge,
                color = contentColor
            )

            // Show Full Content button
            Surface(
                onClick = { isExpanded = true },
                shape = RoundedCornerShape(50),
                color = contentColor.copy(alpha = 0.2f)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "Show Full Content (${lines.size} lines)",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor.copy(alpha = 0.9f)
                    )
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = contentColor.copy(alpha = 0.9f),
                        modifier = Modifier.size(14.dp)
                    )
                }
            }
        }
    } else {
        // Expanded or short message: show full content
        Text(
            text = trimmed,
            style = MaterialTheme.typography.bodyLarge,
            color = contentColor
        )
    }
}

/**
 * Phase 7.4: grounding badge chip (iOS `MessageBubbleView` parity). Rendered
 * under assistant bubbles whose message carries `groundingMetadataJson`
 * (`{title, urls, isWeather}`): a blue capsule with a weather or globe icon
 * plus the search title.
 */
@Composable
fun GroundingBadge(
    groundingMetadataJson: String?,
    modifier: Modifier = Modifier
) {
    if (groundingMetadataJson.isNullOrBlank()) return

    val title: String?
    val isWeather: Boolean
    try {
        val json = org.json.JSONObject(groundingMetadataJson)
        title = json.optString("title", "").takeIf { it.isNotEmpty() }
        isWeather = json.optBoolean("isWeather", false)
        if (title == null) return
    } catch (e: Exception) {
        return
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .padding(top = 6.dp)
            .clip(CircleShape)
            .background(Color(0x1F2196F3)) // blue 12% (iOS Color.blue.opacity(0.12))
            .padding(horizontal = 8.dp, vertical = 3.dp)
    ) {
        Icon(
            imageVector = if (isWeather) Icons.Rounded.WbSunny else Icons.Rounded.Language,
            contentDescription = null,
            tint = Color(0xFF2196F3),
            modifier = Modifier.size(12.dp)
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = title,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF2196F3),
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
        )
    }
}

/**
 * Collapsible "Thinking" section for assistant bubbles (Phase 2.6). Shows the
 * model's live `reasoning_content`; starts expanded while the response is still
 * streaming so thinking models visibly work, and can be collapsed any time.
 */
@Composable
fun ThinkingSection(
    text: String,
    isStreaming: Boolean,
    modifier: Modifier = Modifier
) {
    var expanded by remember(isStreaming) { mutableStateOf(isStreaming) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .clickable { expanded = !expanded }
                .padding(vertical = 2.dp)
        ) {
            Text(
                text = if (isStreaming) "Thinking…" else "Thought process",
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse thinking" else "Expand thinking",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                modifier = Modifier.size(16.dp)
            )
        }

        if (expanded) {
            Text(
                text = text,
                fontSize = 12.sp,
                fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}
