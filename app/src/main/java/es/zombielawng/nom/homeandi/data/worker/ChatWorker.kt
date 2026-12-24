package es.zombielawng.nom.homeandi.data.worker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.*
import es.zombielawng.nom.homeandi.HomeAndIApplication
import es.zombielawng.nom.homeandi.data.AttachmentCodec
import es.zombielawng.nom.homeandi.data.AttachmentRecord
import es.zombielawng.nom.homeandi.data.GenerationBus
import es.zombielawng.nom.homeandi.data.GenerationEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ChatWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val sessionId = inputData.getString(KEY_SESSION_ID) ?: return@withContext Result.failure()
        val userPrompt = inputData.getString(KEY_USER_PROMPT) ?: ""
        val attachments = AttachmentCodec.decode(inputData.getString(KEY_ATTACHMENTS_JSON))
        val regenerateMessageId = inputData.getString(KEY_REGENERATE_MESSAGE_ID)

        val app = applicationContext as HomeAndIApplication
        val repository = app.repository

        setForeground(createForegroundInfo())

        val isWebSearchActive = inputData.getBoolean(KEY_WEB_SEARCH_ACTIVE, false)

        // Phase 2.4: collect the SSE stream and relay every event to the
        // GenerationBus so the UI can render tokens live. The repository
        // persists partial output on cancel/error; terminal events are
        // emitted here because only the worker knows the work lifecycle.
        try {
            val flow = if (regenerateMessageId != null) {
                // Phase 2.8: re-run the last user turn after deleting the
                // targeted assistant response (and anything after it).
                repository.regenerateResponse(
                    sessionId = sessionId,
                    assistantMessageId = regenerateMessageId,
                    isWebSearchActive = isWebSearchActive
                )
            } else {
                repository.streamSendMessage(
                    sessionId = sessionId,
                    userPrompt = userPrompt,
                    attachments = attachments,
                    isWebSearchActive = isWebSearchActive
                )
            }
            flow.collect { event ->
                GenerationBus.emit(event)
            }
            GenerationBus.emit(GenerationEvent.Done(sessionId))
            Result.success()
        } catch (e: CancellationException) {
            // User pressed Stop (workManager.cancelUniqueWork) or the work was
            // replaced; the repository already persisted the partial text.
            GenerationBus.emit(GenerationEvent.Cancelled(sessionId))
            Result.success()
        } catch (e: Exception) {
            val message = e.localizedMessage ?: "Generation failed"
            GenerationBus.emit(GenerationEvent.Error(sessionId, message))
            Result.failure(workDataOf(KEY_ERROR_MESSAGE to message))
        }
    }

    private fun createForegroundInfo(): ForegroundInfo {
        val channelId = "chat_generation_channel"
        val notificationId = 101

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "Chat Generation"
            val descriptionText = "Shows progress of LLM response generation"
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(channelId, name, importance).apply {
                description = descriptionText
            }
            val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }

        val app = applicationContext as HomeAndIApplication
        val model = app.preferencesManager.getModelSync()
        val cleanModelName = getCleanModelName(model)

        val notification: Notification = NotificationCompat.Builder(applicationContext, channelId)
            .setContentTitle("$cleanModelName is Thinking")
            .setContentText("Generating response...")
            .setSmallIcon(android.R.drawable.ic_menu_send)
            .setOngoing(true)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notificationId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notificationId, notification)
        }
    }

    companion object {
        const val KEY_SESSION_ID = "session_id"
        const val KEY_USER_PROMPT = "user_prompt"
        const val KEY_ATTACHMENTS_JSON = "attachments_json"
        const val KEY_ERROR_MESSAGE = "error_message"
        const val KEY_WEB_SEARCH_ACTIVE = "web_search_active"
        const val KEY_REGENERATE_MESSAGE_ID = "regenerate_message_id"

        fun enqueue(context: Context, sessionId: String, userPrompt: String, attachments: List<AttachmentRecord>, isWebSearchActive: Boolean) {
            val data = workDataOf(
                KEY_SESSION_ID to sessionId,
                KEY_USER_PROMPT to userPrompt,
                KEY_ATTACHMENTS_JSON to AttachmentCodec.encode(attachments),
                KEY_WEB_SEARCH_ACTIVE to isWebSearchActive
            )

            val request = OneTimeWorkRequestBuilder<ChatWorker>()
                .setInputData(data)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                "send_message_$sessionId",
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request
            )
        }
    }

    private fun getCleanModelName(modelId: String?): String {
        if (modelId.isNullOrBlank()) return "AI"
        val name = modelId.substringAfterLast('/')
        val cleaned = name.replace("-4bit", "", ignoreCase = true)
                          .replace("-instruct", "", ignoreCase = true)
                          .replace("-it", "", ignoreCase = true)
                          .replace("-preview", "", ignoreCase = true)
                          .replace("-chat", "", ignoreCase = true)
        
        val parts = cleaned.split('-').filter { it.isNotBlank() }
        if (parts.isEmpty()) return "AI"
        
        if (parts.size >= 2 && parts[0].equals("meta", ignoreCase = true) && parts[1].equals("llama", ignoreCase = true)) {
            return "Llama"
        }
        
        return parts[0].replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    }
}
