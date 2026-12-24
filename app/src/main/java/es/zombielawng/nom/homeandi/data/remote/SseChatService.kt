package es.zombielawng.nom.homeandi.data.remote

import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Events emitted while a streamed chat completion runs.
 * Mirrors iOS `SSEStreamEvent` (SSEParser.swift) with an added [Reasoning]
 * event for thinking models that emit `reasoning_content` deltas.
 */
sealed class SseEvent {
    data class Content(val text: String) : SseEvent()
    data class Reasoning(val text: String) : SseEvent()
    data class UsageEvent(
        val promptTokens: Int,
        val completionTokens: Int,
        val totalTokens: Int
    ) : SseEvent()

    /** Emitted once per tool call after the stream ends, with fully accumulated arguments. */
    data class ToolCallCompleted(val id: String, val name: String, val arguments: String) : SseEvent()
    data object Done : SseEvent()
}

/** Non-2xx HTTP response received while opening (or reading) the stream. */
class SseStreamException(
    val statusCode: Int,
    message: String
) : IOException("SSE stream failed with HTTP $statusCode: $message")

/**
 * Pure, thread-confined parser for Server-Sent Events chat chunks.
 *
 * Kotlin port of iOS `SSEParser` + the tool-call accumulation loop in
 * `HomeAIClient.streamChatEvents`. Deliberately free of Android/OkHttp types
 * so it can be unit-tested in isolation.
 */
class SseChunkAccumulator(private val gson: Gson = Gson()) {

    private class ToolCallAccumulator(
        var id: String,
        var name: String = "",
        var arguments: String = ""
    )

    private val toolCallAccumulators = sortedMapOf<Int, ToolCallAccumulator>()
    private var nextFallbackIndex = 0
    private var sawDone = false

    /** Maximum accepted `data:` line length (1 MB), ported from iOS SSEParser.maxLineLength. */
    fun acceptLine(line: String): List<SseEvent> {
        if (sawDone) return emptyList()
        if (line.length > MAX_LINE_LENGTH) {
            Log.w(TAG, "SseChunkAccumulator rejected line exceeding maximum length limit")
            return emptyList()
        }
        val trimmed = line.trim()
        if (!trimmed.startsWith("data:")) return emptyList()

        val payload = trimmed.substring(5).trim()
        if (payload == "[DONE]") {
            sawDone = true
            return listOf(SseEvent.Done)
        }
        if (payload.isEmpty()) return emptyList()

        val chunk = try {
            gson.fromJson(payload, ChatCompletionChunk::class.java)
        } catch (e: JsonSyntaxException) {
            Log.d(TAG, "SSE chunk decode failure: ${e.javaClass.simpleName}")
            return emptyList()
        } ?: return emptyList()

        val events = mutableListOf<SseEvent>()

        chunk.usage?.let { usage ->
            events.add(
                SseEvent.UsageEvent(
                    promptTokens = usage.promptTokens,
                    completionTokens = usage.completionTokens,
                    totalTokens = usage.totalTokens
                )
            )
        }

        val choice = chunk.choices?.firstOrNull() ?: return events
        val delta = choice.delta ?: return events

        delta.content?.takeIf { it.isNotEmpty() }?.let { events.add(SseEvent.Content(it)) }
        delta.reasoningContent?.takeIf { it.isNotEmpty() }?.let { events.add(SseEvent.Reasoning(it)) }

        delta.toolCalls?.forEach { toolCallDelta ->
            val idx = toolCallDelta.index ?: nextFallbackIndex.also { nextFallbackIndex++ }
            val entry = toolCallAccumulators.getOrPut(idx) {
                ToolCallAccumulator(id = toolCallDelta.id?.takeIf { it.isNotEmpty() } ?: "call_$idx")
            }
            toolCallDelta.id?.takeIf { it.isNotEmpty() }?.let { entry.id = it }
            toolCallDelta.function?.name?.takeIf { it.isNotEmpty() }?.let { entry.name += it }
            toolCallDelta.function?.arguments?.takeIf { it.isNotEmpty() }?.let { entry.arguments += it }
        }

        return events
    }

    /**
     * Flushes accumulated tool calls in index order. Call once after the
     * stream terminates normally (iOS emits these only when not cancelled).
     */
    fun drainToolCalls(): List<SseEvent> = toolCallAccumulators.values
        .filter { it.name.isNotEmpty() }
        .map { SseEvent.ToolCallCompleted(id = it.id, name = it.name, arguments = it.arguments) }

    companion object {
        const val MAX_LINE_LENGTH = 1_048_576
        private const val TAG = "SseChunkAccumulator"
    }
}

/**
 * Streams OpenAI-compatible `/v1/chat/completions` responses as SSE.
 *
 * Reads `data:` frames line-by-line directly off the response body instead of
 * using okhttp-sse's EventSource: this mirrors the iOS reference
 * (`HomeAIClient.streamChatEvents` reads raw lines), tolerates servers that do
 * not label the content type `text/event-stream`, and keeps `[DONE]`/retry
 * semantics under our control (one deliberate reconnect per tool turn lives in
 * the repository, not here).
 *
 * URL rewriting and Bearer auth come from the shared OkHttpClient's
 * DynamicUrlInterceptor, so the request is built against the same dummy base
 * URL Retrofit uses.
 */
class SseChatService(
    private val client: OkHttpClient,
    private val baseUrl: String = DUMMY_BASE_URL
) {

    private val gson = Gson()

    /** Streaming client: 180 s idle timeout between chunks (iOS timeoutInterval = 180). */
    private val sseClient: OkHttpClient by lazy {
        client.newBuilder()
            .readTimeout(STREAM_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .build()
    }

    fun streamChatCompletion(request: ChatCompletionRequest): Flow<SseEvent> = callbackFlow {
        val streamed = request.copy(
            stream = true,
            streamOptions = request.streamOptions ?: StreamOptions(includeUsage = true)
        )
        val httpRequest = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/v1/chat/completions")
            .post(gson.toJson(streamed).toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "text/event-stream")
            .build()

        val call = sseClient.newCall(httpRequest)

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!call.isCanceled()) {
                    close(e)
                } else {
                    close()
                }
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        val errorBody = runCatching {
                            resp.peekBody(MAX_ERROR_BODY_BYTES).string()
                        }.getOrNull()
                        val message = parseStreamErrorMessage(errorBody) ?: resp.message
                        close(SseStreamException(resp.code, message))
                        return
                    }

                    val source = resp.body?.source()
                    if (source == null) {
                        close(IOException("SSE stream has no body"))
                        return
                    }

                    val accumulator = SseChunkAccumulator(gson)
                    try {
                        while (!call.isCanceled()) {
                            val line = source.readUtf8Line() ?: break
                            for (event in accumulator.acceptLine(line)) {
                                if (event is SseEvent.Done) {
                                    for (toolEvent in accumulator.drainToolCalls()) trySend(toolEvent)
                                    trySend(SseEvent.Done)
                                    close()
                                    return
                                }
                                trySend(event)
                            }
                        }
                        // Stream ended without [DONE]: still flush tool calls.
                        if (!call.isCanceled()) {
                            for (toolEvent in accumulator.drainToolCalls()) trySend(toolEvent)
                            trySend(SseEvent.Done)
                        }
                        close()
                    } catch (e: IOException) {
                        if (!call.isCanceled()) close(e) else close()
                    }
                }
            }
        })

        awaitClose { call.cancel() }
    }

    companion object {
        /** Mirrors the Retrofit dummy base; DynamicUrlInterceptor rewrites host/port/scheme. */
        const val DUMMY_BASE_URL = "http://localhost:8000/"
        const val STREAM_READ_TIMEOUT_SECONDS = 180L
        private const val MAX_ERROR_BODY_BYTES = 16_384L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val TAG = "SseChatService"

        /**
         * Extracts a human-readable message from an error payload, mirroring
         * iOS `HomeAIClient.parseErrorMessage` (error.message / error string /
         * detail / message / truncated raw text).
         */
        fun parseStreamErrorMessage(errorBody: String?): String? {
            if (errorBody.isNullOrBlank()) return null
            return try {
                val obj = com.google.gson.JsonParser.parseString(errorBody).asJsonObject
                when {
                    obj.has("error") && obj.get("error").isJsonObject ->
                        obj.getAsJsonObject("error").get("message")?.asString
                    obj.has("error") && obj.get("error").isJsonPrimitive ->
                        obj.get("error").asString
                    obj.has("detail") -> obj.get("detail").asString
                    obj.has("message") -> obj.get("message").asString
                    else -> null
                }
            } catch (e: Exception) {
                errorBody.trim().take(250).let { if (errorBody.trim().length > 250) "$it..." else it }
            }?.takeIf { it.isNotBlank() }
        }
    }
}