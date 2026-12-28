package es.zombielawng.nom.homeandi.data.remote

import com.google.gson.annotations.SerializedName

/**
 * OpenAI Chat Completions Request Payload
 */
data class ChatCompletionRequest(
    @SerializedName("model") val model: String,
    @SerializedName("messages") val messages: List<ApiMessage>,
    @SerializedName("temperature") val temperature: Double = 0.7,
    @SerializedName("max_tokens") val maxTokens: Int? = null,
    @SerializedName("stream") val stream: Boolean = false,
    @SerializedName("stream_options") val streamOptions: StreamOptions? = null,
    /**
     * Phase 8.6: tools list — either typed [ChatToolDefinition] entries or a
     * raw [com.google.gson.JsonArray] when MCP tools with arbitrary JSON
     * schemas need to be merged. Gson serializes both correctly.
     */
    @SerializedName("tools") val tools: Any? = null,
    @SerializedName("tool_choice") val toolChoice: String? = null,
    // Phase 6.2: oMLX per-model inference settings (iOS
    // `streamChatEvents` "Apply Model-specific Inference Settings"). Gson
    // omits nulls, so unset fields never appear on the wire.
    @SerializedName("top_p") val topP: Double? = null,
    @SerializedName("top_k") val topK: Int? = null,
    @SerializedName("min_p") val minP: Double? = null,
    @SerializedName("repetition_penalty") val repetitionPenalty: Double? = null,
    @SerializedName("presence_penalty") val presencePenalty: Double? = null,
    /** Phase 8.8: server-side tool-result token cap (oMLX setting). */
    @SerializedName("max_tool_result_tokens") val maxToolResultTokens: Int? = null
)

/**
 * SSE streaming options (OpenAI `stream_options`). `include_usage` makes the
 * server emit a final usage chunk when the stream completes.
 */
data class StreamOptions(
    @SerializedName("include_usage") val includeUsage: Boolean = true
)

/**
 * Message object within API request payload.
 * [content] can be a String or a List<ContentPart> for multimodal input.
 */
data class ApiMessage(
    @SerializedName("role") val role: String,
    @SerializedName("content") val content: Any,
    @SerializedName("tool_call_id") val toolCallId: String? = null,
    @SerializedName("name") val name: String? = null,
    @SerializedName("tool_calls") val toolCalls: List<ChatToolCall>? = null
)

/**
 * Text Content Part for Multimodal Prompts
 */
data class TextContentPart(
    @SerializedName("type") val type: String = "text",
    @SerializedName("text") val text: String
)

/**
 * Image Content Part for Multimodal Prompts (OpenAI Vision standard)
 */
data class ImageUrlContentPart(
    @SerializedName("type") val type: String = "image_url",
    @SerializedName("image_url") val imageUrl: ImageUrlDetail
)

data class ImageUrlDetail(
    @SerializedName("url") val url: String // Data URI scheme: data:image/png;base64,...
)

/**
 * OpenAI Chat Completion Response Payload
 */
data class ChatCompletionResponse(
    @SerializedName("id") val id: String?,
    @SerializedName("created") val created: Long?,
    @SerializedName("model") val model: String?,
    @SerializedName("choices") val choices: List<Choice>?,
    @SerializedName("usage") val usage: Usage?
)

data class Choice(
    @SerializedName("index") val index: Int,
    @SerializedName("message") val message: ResponseMessage,
    @SerializedName("finish_reason") val finishReason: String?
)

data class ResponseMessage(
    @SerializedName("role") val role: String,
    @SerializedName("content") val content: String?,
    @SerializedName("tool_calls") val toolCalls: List<ChatToolCall>? = null
)

data class Usage(
    @SerializedName("prompt_tokens") val promptTokens: Int,
    @SerializedName("completion_tokens") val completionTokens: Int,
    @SerializedName("total_tokens") val totalTokens: Int
)

/**
 * SSE streaming chunk (OpenAI Chat Completions with `stream: true`).
 * Mirrors iOS `ChatCompletionChunk` in OpenAIModels.swift.
 */
data class ChatCompletionChunk(
    @SerializedName("id") val id: String? = null,
    @SerializedName("model") val model: String? = null,
    @SerializedName("choices") val choices: List<StreamChoice>? = null,
    @SerializedName("usage") val usage: Usage? = null
)

data class StreamChoice(
    @SerializedName("index") val index: Int = 0,
    @SerializedName("delta") val delta: MessageDelta? = null,
    @SerializedName("finish_reason") val finishReason: String? = null
)

data class MessageDelta(
    @SerializedName("role") val role: String? = null,
    @SerializedName("content") val content: String? = null,
    /** Reasoning trace for thinking models (oMLX/DeepSeek-style `reasoning_content`). */
    @SerializedName("reasoning_content") val reasoningContent: String? = null,
    @SerializedName("tool_calls") val toolCalls: List<ToolCallDelta>? = null
)

/** Incremental tool-call chunk; [index] groups argument fragments of one call. */
data class ToolCallDelta(
    @SerializedName("index") val index: Int? = null,
    @SerializedName("id") val id: String? = null,
    @SerializedName("type") val type: String? = null,
    @SerializedName("function") val function: FunctionDelta? = null
)

data class FunctionDelta(
    @SerializedName("name") val name: String? = null,
    @SerializedName("arguments") val arguments: String? = null
)

data class ChatToolDefinition(
    @SerializedName("type") val type: String = "function",
    @SerializedName("function") val function: ChatFunctionDefinition
) {
    companion object {
        /**
         * Phase 8.6: raw-JSON variant for MCP tools whose `inputSchema` is an
         * arbitrary JSON Schema (not just flat type/description properties).
         * [parametersJson] is serialized verbatim into the `parameters` field.
         */
        fun fromRawJson(name: String, description: String?, parametersJson: String): ChatToolDefinition =
            ChatToolDefinition(
                function = ChatFunctionDefinition(
                    name = name,
                    description = description ?: "",
                    parameters = ChatFunctionParameters(
                        properties = emptyMap(),
                        required = emptyList()
                    )
                )
            )
    }
}

data class ChatFunctionDefinition(
    @SerializedName("name") val name: String,
    @SerializedName("description") val description: String,
    @SerializedName("parameters") val parameters: ChatFunctionParameters
)

data class ChatFunctionParameters(
    @SerializedName("type") val type: String = "object",
    @SerializedName("properties") val properties: Map<String, ChatFunctionProperty>,
    @SerializedName("required") val required: List<String>
) {
    /**
     * Phase 8.6: override the serialized `properties` with a raw JSON object
     * (MCP `inputSchema` passthrough). Gson serializes this as-is.
     */
    @Transient
    var rawPropertiesJson: com.google.gson.JsonObject? = null
}

data class ChatFunctionProperty(
    @SerializedName("type") val type: String,
    @SerializedName("description") val description: String
)

data class ChatToolCall(
    @SerializedName("id") val id: String,
    @SerializedName("type") val type: String = "function",
    @SerializedName("function") val function: ChatToolCallFunction
)

data class ChatToolCallFunction(
    @SerializedName("name") val name: String,
    @SerializedName("arguments") val arguments: String
)

/**
 * Model Discovery / Ping Response Payload
 */
data class ModelListResponse(
    @SerializedName("models") val models: List<ModelData>? = null,
    @SerializedName("data") val data: List<ModelData>? = null
)

data class ModelData(
    @SerializedName("key") private val _key: String? = null,
    @SerializedName("id") private val _id: String? = null,
    @SerializedName("display_name") val displayName: String? = null,
    @SerializedName("format") val format: String? = null,
    @SerializedName("architecture") val architecture: String? = null,
    @SerializedName("size_bytes") val sizeBytes: Long? = null,
    @SerializedName("max_context_length") val maxContextLength: Int? = null,
    @SerializedName("loaded_instances") val loadedInstances: List<LoadedInstance>? = null,
    val _isOmlxLoaded: Boolean? = null
) {
    constructor(
        id: String,
        displayName: String? = null,
        format: String? = null,
        architecture: String? = null,
        sizeBytes: Long? = null,
        maxContextLength: Int? = null,
        loadedInstances: List<LoadedInstance>? = null
    ) : this(
        _key = id,
        _id = null,
        displayName = displayName,
        format = format,
        architecture = architecture,
        sizeBytes = sizeBytes,
        maxContextLength = maxContextLength,
        loadedInstances = loadedInstances,
        _isOmlxLoaded = null
    )

    val id: String
        get() = _id ?: _key ?: ""

    val isLoaded: Boolean
        get() = if (_isOmlxLoaded != null) _isOmlxLoaded else (!loadedInstances.isNullOrEmpty() || _id != null)

    val supportsManagement: Boolean
        get() = true // Set to true to allow showing the table for all backends
}

data class LoadedInstance(
    @SerializedName("id") val id: String,
    @SerializedName("config") val config: Map<String, Any>? = null
)

data class ModelLoadRequest(
    @SerializedName("model") val model: String
)

data class ModelUnloadRequest(
    @SerializedName("instance_id") val instanceId: String
)


