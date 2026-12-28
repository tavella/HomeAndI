package es.zombielawng.nom.homeandi.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import es.zombielawng.nom.homeandi.data.local.ChatMessageEntity
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.data.remote.ModelData
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Session inspector (iOS `ChatInspectorView` parity): per-session metrics
 * (message counts, server-reported token totals), rename, and the loaded /
 * unloaded model lists for the current server.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SessionInspectorSheet(
    session: ChatSessionEntity,
    messages: List<ChatMessageEntity>,
    loadedModels: List<ModelData>,
    availableModels: List<ModelData>,
    onRename: (sessionId: String, newTitle: String) -> Unit,
    onDismiss: () -> Unit
) {
    var editedTitle by remember(session.id) { mutableStateOf(session.title) }
    val dateFormat = remember { SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault()) }

    val userCount = messages.count { it.role.equals("user", ignoreCase = true) }
    val assistantCount = messages.count { it.role.equals("assistant", ignoreCase = true) }
    val promptTokens = messages.mapNotNull { it.promptTokens }.sum()
    val completionTokens = messages.mapNotNull { it.completionTokens }.sum()
    val hasUsage = messages.any { it.completionTokens != null }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Session Inspector",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = session.modelName,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))

            // Rename (iOS inspector quick action).
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = editedTitle,
                    onValueChange = { editedTitle = it },
                    label = { Text("Title") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = {
                        if (editedTitle.isNotBlank()) onRename(session.id, editedTitle)
                    }
                ) {
                    Text("Rename")
                }
            }
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))

            StatRow("Messages", messages.size.toString())
            StatRow("User", userCount.toString())
            StatRow("Assistant", assistantCount.toString())
            if (hasUsage) {
                StatRow("Prompt tokens", promptTokens.toString())
                StatRow("Completion tokens", completionTokens.toString())
            } else {
                StatRow("Tokens", "Not reported by server")
            }
            StatRow("Created", dateFormat.format(Date(session.createdAt)))
            StatRow("Last updated", dateFormat.format(Date(session.updatedAt)))

            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(12.dp))

            Text(
                text = "Loaded models (${loadedModels.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (loadedModels.isEmpty()) {
                Text(
                    text = "No models in memory.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                loadedModels.forEach { model ->
                    ModelRow(model, loaded = true)
                }
            }

            Spacer(Modifier.height(12.dp))
            Text(
                text = "Unloaded models (${availableModels.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (availableModels.isEmpty()) {
                Text(
                    text = "No other models discovered.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                availableModels.forEach { model ->
                    ModelRow(model, loaded = false)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ModelRow(model: ModelData, loaded: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (loaded) "●" else "○",
            color = if (loaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.width(8.dp))
        Text(
            text = model.displayName?.takeIf { it.isNotBlank() } ?: model.id,
            style = MaterialTheme.typography.bodyMedium
        )
    }
}
