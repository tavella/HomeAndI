package es.zombielawng.nom.homeandi.ui.trash

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import es.zombielawng.nom.homeandi.data.local.ChatSessionEntity
import es.zombielawng.nom.homeandi.ui.components.SearchDateFormatter

/**
 * Phase 4.4: Deleted Chats screen (iOS `DeletedChatsView` parity).
 *
 * Rows show the session title, when it was trashed and how long until the
 * automatic 30-day purge ("N days left" / "Expiring today"). Actions:
 * restore, delete now, and delete-all behind a confirmation dialog.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeletedChatsScreen(
    viewModel: TrashViewModel,
    onBack: () -> Unit
) {
    val trashedSessions by viewModel.trashedSessions.collectAsState()
    var showDeleteAllDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Deleted Chats") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                },
                actions = {
                    if (trashedSessions.isNotEmpty()) {
                        IconButton(onClick = { showDeleteAllDialog = true }) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteForever,
                                contentDescription = "Delete All",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(modifier = Modifier.padding(padding)) {
            if (trashedSessions.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "No deleted chats",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(trashedSessions, key = { it.id }) { session ->
                        TrashedSessionRow(
                            session = session,
                            onRestore = { viewModel.restoreSession(session.id) },
                            onDeleteNow = { viewModel.deleteSessionPermanently(session.id) }
                        )
                    }
                    item {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Deleted chats are permanently removed after 30 days.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showDeleteAllDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteAllDialog = false },
            title = { Text("Delete All Deleted Chats?") },
            text = {
                Text("This permanently removes all ${trashedSessions.size} deleted chat(s). This cannot be undone.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteAll()
                        showDeleteAllDialog = false
                    }
                ) {
                    Text("Delete All", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun TrashedSessionRow(
    session: ChatSessionEntity,
    onRestore: () -> Unit,
    onDeleteNow: () -> Unit
) {
    Card {
        Row(
            modifier = Modifier
                .padding(12.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = session.trashedAt?.let { trashedAtLabel(it) }
                        ?: "Trashed ${SearchDateFormatter.format(session.trashedAt ?: session.updatedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onRestore) {
                Icon(
                    imageVector = Icons.Rounded.RestoreFromTrash,
                    contentDescription = "Restore",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
            IconButton(onClick = onDeleteNow) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Delete Now",
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

/**
 * iOS `DeletedChatsView.daysRemainingDescription` parity:
 * expiration = trashedAt + 30 calendar days; the label counts whole calendar
 * days between today's start-of-day and the expiration's start-of-day
 * (iOS: `calendar.dateComponents([.day], from: startOfToday, to:)`).
 */
internal fun trashedAtLabel(trashedAtMillis: Long, nowMillis: Long = System.currentTimeMillis()): String {
    val expiration = java.util.Calendar.getInstance().apply {
        timeInMillis = trashedAtMillis
        add(java.util.Calendar.DAY_OF_MONTH, 30)
        truncateToStartOfDay()
    }.timeInMillis
    val today = java.util.Calendar.getInstance().apply {
        timeInMillis = nowMillis
        truncateToStartOfDay()
    }.timeInMillis
    // Round (not floor) so 23h/25h DST days still count as whole days,
    // matching iOS's calendar-day components.
    val days = Math
        .round((expiration - today).toDouble() / 86_400_000.0)
        .toInt()
        .coerceAtLeast(0)
    return when {
        days == 0 -> "Expiring today"
        days == 1 -> "1 day left"
        else -> "$days days left"
    }
}

private fun java.util.Calendar.truncateToStartOfDay() {
    set(java.util.Calendar.HOUR_OF_DAY, 0)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
}