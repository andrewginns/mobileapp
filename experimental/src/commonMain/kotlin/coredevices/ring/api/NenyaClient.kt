package coredevices.ring.api

import co.touchlab.kermit.Logger
import coredevices.api.ApiClient
import coredevices.indexai.data.MessageContentPartListSerializer
import coredevices.indexai.data.entity.ContentPartType
import coredevices.indexai.data.entity.ConversationMessageDocument
import coredevices.indexai.data.entity.FunctionToolCall
import coredevices.indexai.data.entity.MessageContentPart
import coredevices.indexai.data.entity.MessageRole
import coredevices.indexai.data.entity.ToolCall
import coredevices.ring.agent.ToolDeclaration
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.datetime.TimeZone
import kotlinx.io.IOException
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.time.Duration.Companion.seconds

@Serializable
data class RunResponse(
    val success: Boolean,
    val message: String? = null,
    val conversation: List<OpenAIConversationMessage> = emptyList()
)

@Serializable
data class OpenAIConversationMessage(
    val role: MessageRole,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    @Serializable(with = MessageContentPartListSerializer::class)
    val content: List<MessageContentPart>? = null,
    @SerialName("tool_calls")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val tool_calls: List<ToolCall>? = emptyList(),
    @SerialName("tool_call_id")
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val tool_call_id: String? = null
) {
    fun toConversationMessage() = ConversationMessageDocument(
        role = role,
        content = content
            ?.filter { it.type == ContentPartType.text }
            ?.ifEmpty { null }
            ?.joinToString("\n") { it.text ?: "" },
        tool_calls = tool_calls,
        tool_call_id = tool_call_id
    )
}

fun List<OpenAIConversationMessage>.toConversationMessages() =
    this.map { it.toConversationMessage() }

data class RunResult(val statusCode: HttpStatusCode, val response: RunResponse?)

interface NenyaClient {
    companion object {
        const val RETRY_COUNT = 3
    }

    suspend fun run(
        input: String?,
        conversationHistory: List<ConversationMessageDocument> = emptyList(),
        toolSpecs: List<ToolDeclaration> = emptyList(),
        additionalContext: String = "",
        timezone: TimeZone = TimeZone.currentSystemDefault(),
        searchMode: Boolean = false,
    ): RunResult
}

private val responsesJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
}

private const val OPENAI_TOOL_NAME_SEPARATOR = "__"

private fun encodeToolName(toolName: String): String =
    toolName.replace(".", OPENAI_TOOL_NAME_SEPARATOR)

private fun decodeToolName(toolName: String): String =
    toolName.replace(OPENAI_TOOL_NAME_SEPARATOR, ".")

internal fun buildResponsesRequestBody(
    model: String,
    input: String?,
    conversationHistory: List<ConversationMessageDocument>,
    toolSpecs: List<ToolDeclaration>,
    additionalContext: String,
    timezone: TimeZone,
    searchMode: Boolean
): JsonObject {
    val effectiveHistory = conversationHistory.toMutableList().apply {
        if (!input.isNullOrBlank()) {
            add(
                ConversationMessageDocument(
                    role = MessageRole.user,
                    content = input
                )
            )
        }
    }
    val requestTools = buildJsonArray {
        if (searchMode) {
            add(
                buildJsonObject {
                    put("type", "web_search")
                }
            )
        }
        toolSpecs.forEach { declaration ->
            val function = declaration.function ?: return@forEach
            add(
                buildJsonObject {
                    put("type", declaration.type)
                    put("name", encodeToolName(function.name))
                    put("description", function.description)
                    put("parameters", responsesJson.encodeToJsonElement(function.parameters))
                    put("strict", function.strict)
                }
            )
        }
    }

    return buildJsonObject {
        put("model", model)
        put("store", false)
        put("parallel_tool_calls", true)
        if (additionalContext.isNotBlank()) {
            put("instructions", "$additionalContext\nUser timezone: ${timezone.id}")
        } else {
            put("instructions", "User timezone: ${timezone.id}")
        }
        put("input", buildResponsesInput(effectiveHistory))
        if (requestTools.isNotEmpty()) {
            put("tools", requestTools)
            put("tool_choice", "auto")
        }
    }
}

internal fun buildResponsesInput(
    conversationHistory: List<ConversationMessageDocument>
): JsonArray = buildJsonArray {
    conversationHistory.forEach { message ->
        when (message.role) {
            MessageRole.user -> {
                val text = message.content?.takeIf { it.isNotBlank() } ?: return@forEach
                add(buildMessageInput("user", text))
            }

            MessageRole.assistant -> {
                val text = message.content?.takeIf { it.isNotBlank() }
                if (text != null) {
                    add(buildMessageInput("assistant", text))
                }
                message.tool_calls.orEmpty().forEach { toolCall ->
                    val function = toolCall.function ?: return@forEach
                    add(
                        buildJsonObject {
                            put("type", "function_call")
                            put("call_id", toolCall.id)
                            put("name", encodeToolName(function.name))
                            put("arguments", function.arguments)
                        }
                    )
                }
            }

            MessageRole.tool -> {
                val callId = message.tool_call_id ?: return@forEach
                add(
                    buildJsonObject {
                        put("type", "function_call_output")
                        put("call_id", callId)
                        put("output", message.content ?: "")
                    }
                )
            }
        }
    }
}

private fun buildMessageInput(role: String, text: String): JsonObject =
    buildJsonObject {
        put("type", "message")
        put("role", role)
        put(
            "content",
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("type", "input_text")
                        put("text", text)
                    }
                )
            }
        )
    }

internal fun parseResponsesRunResponse(rawBody: String): RunResponse {
    val root = responsesJson.parseToJsonElement(rawBody).jsonObject
    val output = root["output"]?.jsonArray.orEmpty()

    val assistantTextParts = mutableListOf<String>()
    val toolCalls = mutableListOf<ToolCall>()

    output.forEach { outputItem ->
        val item = outputItem.jsonObject
        when (item["type"]?.jsonPrimitive?.contentOrNull) {
            "message" -> {
                if (item["role"]?.jsonPrimitive?.contentOrNull != "assistant") return@forEach
                item["content"]
                    ?.jsonArray
                    .orEmpty()
                    .mapNotNull { part ->
                        val partObject = part.jsonObject
                        when (partObject["type"]?.jsonPrimitive?.contentOrNull) {
                            "output_text" -> partObject["text"]?.jsonPrimitive?.contentOrNull
                            "refusal" -> partObject["refusal"]?.jsonPrimitive?.contentOrNull
                            else -> null
                        }
                    }
                    .forEach(assistantTextParts::add)
            }

            "function_call" -> {
                val callId = item["call_id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val name = item["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val arguments = item["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
                toolCalls += ToolCall(
                    id = callId,
                    type = "function",
                    function = FunctionToolCall(
                        name = decodeToolName(name),
                        arguments = arguments
                    )
                )
            }
        }
    }

    val content = assistantTextParts
        .joinToString("\n")
        .trim()
        .takeIf { it.isNotEmpty() }
        ?.let {
            listOf(
                MessageContentPart(
                    type = ContentPartType.text,
                    text = it
                )
            )
        }

    val assistantMessage = OpenAIConversationMessage(
        role = MessageRole.assistant,
        content = content,
        tool_calls = toolCalls.ifEmpty { emptyList() }
    )

    return RunResponse(
        success = true,
        message = null,
        conversation = listOf(assistantMessage)
    )
}

private fun JsonArray?.orEmpty(): JsonArray = this ?: JsonArray(emptyList())

private val JsonPrimitive.contentOrNull: String?
    get() = if (this is JsonNull) null else content

private fun parseOpenAiErrorMessage(rawBody: String): String? {
    return runCatching {
        responsesJson.parseToJsonElement(rawBody)
            .jsonObject["error"]
            ?.jsonObject
            ?.get("message")
            ?.jsonPrimitive
            ?.contentOrNull
    }.getOrNull()
}

class NenyaClientImpl(config: ApiConfig) : NenyaClient, ApiClient(config.version) {
    private val baseUrl = config.openAiBaseUrl.trimEnd('/')
    private val model = config.openAiModel
    private val apiKey = config.openAiApiKey?.takeIf { it.isNotBlank() }
    private val logger = Logger.withTag("NenyaClientImpl")

    override suspend fun run(
        input: String?,
        conversationHistory: List<ConversationMessageDocument>,
        toolSpecs: List<ToolDeclaration>,
        additionalContext: String,
        timezone: TimeZone,
        searchMode: Boolean
    ): RunResult {
        require(!apiKey.isNullOrBlank()) {
            "OpenAI API key is not configured. Set the experimental module build config property `openAiApiKey`."
        }

        val requestBody = buildResponsesRequestBody(
            model = model,
            input = input,
            conversationHistory = conversationHistory,
            toolSpecs = toolSpecs,
            additionalContext = additionalContext,
            timezone = timezone,
            searchMode = searchMode
        )

        var retries = 0
        var resp: HttpResponse? = null
        while (retries < NenyaClient.RETRY_COUNT) {
            resp = try {
                client.post("$baseUrl/responses") {
                    contentType(ContentType.Application.Json)
                    header("Authorization", "Bearer $apiKey")
                    setBody(requestBody)
                }
            } catch (e: Exception) {
                retries++
                logger.w(e) { "Error while requesting agent processing, try: $retries" }
                if (retries >= NenyaClient.RETRY_COUNT && e is IOException) {
                    throw e
                }
                delay(1.seconds)
                continue
            }

            val body = resp.body<String>()
            if (resp.status.isSuccess()) {
                return RunResult(resp.status, parseResponsesRunResponse(body))
            } else {
                retries++
                logger.w { "Received error response (try $retries): ${resp.status}, body: $body" }
                if (resp.status.value in 400..499 && resp.status != HttpStatusCode.TooManyRequests) {
                    return RunResult(
                        statusCode = resp.status,
                        response = RunResponse(
                            success = false,
                            message = parseOpenAiErrorMessage(body) ?: "OpenAI request failed"
                        )
                    )
                }
                delay(1.seconds)
            }
        }

        logger.e { "Failed to run agent after $retries attempts" }
        val failureBody = resp?.body<String>()
        return RunResult(
            statusCode = resp?.status ?: HttpStatusCode.InternalServerError,
            response = RunResponse(
                success = false,
                message = failureBody?.let(::parseOpenAiErrorMessage)
            )
        )
    }
}
