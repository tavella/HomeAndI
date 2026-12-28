package es.zombielawng.nom.homeandi.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class StarterPrompt(
    val icon: ImageVector,
    val title: String,
    val subtitle: String,
    val prompt: String
)

/**
 * Empty-chat starter prompts (iOS `ChatDetailView` starter cards parity).
 * Tapping a card sends the prompt immediately.
 */
@Composable
fun StarterPrompts(onPrompt: (String) -> Unit) {
    val prompts = listOf(
        StarterPrompt(
            icon = Icons.Rounded.Code,
            title = "Code & Architecture",
            subtitle = "Review concurrency, layouts, or debug an issue",
            prompt = "Help me review an architecture for a multi-column foldable device layout."
        ),
        StarterPrompt(
            icon = Icons.Rounded.Description,
            title = "Summarize & Analyze",
            subtitle = "Extract key findings and action items from notes or docs",
            prompt = "Summarize the key points and action items from the following text:\n\n"
        ),
        StarterPrompt(
            icon = Icons.Rounded.Lightbulb,
            title = "Brainstorm Strategy",
            subtitle = "Outline milestones, trade-offs, and next steps",
            prompt = "Let's outline a technical roadmap and risk analysis for our upcoming release."
        ),
        StarterPrompt(
            icon = Icons.Rounded.Memory,
            title = "System Diagnostics",
            subtitle = "Inspect logs, performance metrics, or local model settings",
            prompt = "Analyze these system metrics and suggest performance optimizations:"
        )
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "Start Chatting with HomeAndI",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Select a quick prompt below or type your own message to begin.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))
        prompts.forEach { starter ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp)
                    .clickable { onPrompt(starter.prompt) },
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape),
                        color = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Icon(
                            imageVector = starter.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(8.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = starter.title,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = starter.subtitle,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
