package es.zombielawng.nom.homeandi.ui.components

import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.noties.markwon.AbstractMarkwonPlugin
import io.noties.markwon.Markwon
import io.noties.markwon.core.MarkwonTheme
import io.noties.markwon.ext.strikethrough.StrikethroughPlugin
import io.noties.markwon.ext.tables.TablePlugin
import io.noties.markwon.ext.tasklist.TaskListPlugin

/**
 * Markdown renderer using Markwon (Phase 9.1).
 *
 * Supports GFM features: bold, italic, inline code, fenced code blocks, bullet/numbered lists,
 * links, strikethrough, task lists, and tables (via TablePlugin).
 *
 * Uses AndroidView to wrap a TextView so Markwon's Spannable rendering works natively.
 */
@Composable
fun MarkdownRenderer(
    markdown: String,
    textColor: Color,
    modifier: Modifier = Modifier,
    isStreaming: Boolean = false
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val linkColor = colors.primary.toArgb()
    val codeBackgroundColor = colors.surfaceVariant.toArgb()
    val codeTextColor = colors.onSurfaceVariant.toArgb()
    val quoteColor = colors.primary.copy(alpha = 0.6f).toArgb()

    val markwon = remember(context) {
        Markwon.builder(context)
            .usePlugin(StrikethroughPlugin.create())
            .usePlugin(TablePlugin.create(context))
            .usePlugin(TaskListPlugin.create(context))
            .usePlugin(object : AbstractMarkwonPlugin() {
                override fun configureTheme(builder: MarkwonTheme.Builder) {
                    builder
                        .codeTextColor(codeTextColor)
                        .codeBlockTextColor(codeTextColor)
                        .codeBackgroundColor(codeBackgroundColor)
                        .codeBlockBackgroundColor(codeBackgroundColor)
                        .linkColor(linkColor)
                        .blockQuoteColor(quoteColor)
                }
            })
            .build()
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextView(ctx).apply {
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
                setTextIsSelectable(!isStreaming)
                linksClickable = true
                includeFontPadding = false
                setPadding(0, 0, 0, 0)
                setLineSpacing(0f, 1.2f)
            }
        },
        update = { textView ->
            textView.setTextColor(textColor.toArgb())
            textView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
            if (textView.tag != markdown) {
                textView.tag = markdown
                markwon.setMarkdown(textView, markdown)
            }
        }
    )
}

/**
 * Code block card with language label and copy button (iOS CodeBlockCardView parity).
 */
@Composable
fun CodeBlockCard(
    language: String,
    code: String,
    modifier: Modifier = Modifier
) {
    var isCopied by remember { mutableStateOf(false) }
    val clipboardManager = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = colors.surfaceVariant.copy(alpha = 0.3f)
        )
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Header bar with language label and copy button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.surfaceVariant.copy(alpha = 0.2f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = language.uppercase(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = colors.onSurfaceVariant
                )

                TextButton(
                    onClick = {
                        clipboardManager.setText(AnnotatedString(code))
                        isCopied = true
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = if (isCopied) colors.primary else colors.onSurfaceVariant
                    )
                ) {
                    Icon(
                        imageVector = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                        contentDescription = if (isCopied) "Copied" else "Copy",
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isCopied) "Copied" else "Copy",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Divider(color = colors.outline.copy(alpha = 0.1f))

            // Code content
            HorizontalScrollContainer {
                Text(
                    text = code,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    color = colors.onSurface,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }
    }

    // Reset copied state after 2 seconds
    LaunchedEffect(isCopied) {
        if (isCopied) {
            kotlinx.coroutines.delay(2000)
            isCopied = false
        }
    }
}

/**
 * Horizontal scroll container for code blocks.
 */
@Composable
private fun HorizontalScrollContainer(
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
    ) {
        content()
    }
}

/**
 * Parse markdown and split into blocks (code blocks vs text).
 * Mirrors iOS MarkdownContentView.parseBlocks().
 */
sealed class MarkdownBlock {
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock()
    data class TextBlock(val text: String) : MarkdownBlock()
}

fun parseMarkdownBlocks(text: String): List<MarkdownBlock> {
    val blocks = mutableListOf<MarkdownBlock>()
    val codeBlockRegex = Regex("```([a-zA-Z0-9_#+.-]*)\\n?([\\s\\S]*?)(?:```|$)")

    var lastIndex = 0
    codeBlockRegex.findAll(text).forEach { match ->
        // Add text before code block
        if (match.range.first > lastIndex) {
            val textChunk = text.substring(lastIndex, match.range.first)
            if (textChunk.isNotBlank()) {
                blocks.add(MarkdownBlock.TextBlock(textChunk.trim()))
            }
        }

        // Add code block
        val language = match.groupValues[1].ifEmpty { "code" }
        val code = match.groupValues[2].trim('\n')
        if (match.value.length > 3) {
            blocks.add(MarkdownBlock.CodeBlock(language.trim(), code))
        }

        lastIndex = match.range.last + 1
    }

    // Add remaining text
    if (lastIndex < text.length) {
        val remaining = text.substring(lastIndex)
        if (remaining.isNotBlank()) {
            blocks.add(MarkdownBlock.TextBlock(remaining.trim()))
        }
    }

    return blocks.ifEmpty {
        if (text.isNotBlank()) listOf(MarkdownBlock.TextBlock(text.trim()))
        else emptyList()
    }
}