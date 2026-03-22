package coredevices.ring.api

import coredevices.ring.database.Preferences
import coredevices.util.integrations.IntegrationTokenStorage
import io.ktor.http.isSuccess
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class OpenAiApiKeySource {
    UserProvided,
    BuildConfig,
    Missing,
}

class AgentBackendSettingsRepository(
    private val preferences: Preferences,
    private val tokenStorage: IntegrationTokenStorage,
    private val defaultConfig: ApiConfig,
) {
    val backendOverride: Flow<AgentBackend?> = preferences.agentBackendOverride
    val effectiveBackend: Flow<AgentBackend> = backendOverride.map { it ?: defaultConfig.agentBackend }

    fun defaultBackend(): AgentBackend = defaultConfig.agentBackend

    fun hasBuildConfigOpenAiApiKey(): Boolean = !defaultConfig.openAiApiKey.isNullOrBlank()

    suspend fun getUserOpenAiApiKey(): String? =
        tokenStorage.getToken(OPENAI_API_KEY_STORAGE_KEY)?.takeIf { it.isNotBlank() }

    suspend fun getEffectiveBackend(): AgentBackend =
        preferences.agentBackendOverride.value ?: defaultConfig.agentBackend

    suspend fun setBackendOverride(backend: AgentBackend?) {
        preferences.setAgentBackendOverride(backend)
    }

    suspend fun saveUserOpenAiApiKey(apiKey: String?) {
        val normalized = apiKey?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized == null) {
            tokenStorage.deleteToken(OPENAI_API_KEY_STORAGE_KEY)
        } else {
            tokenStorage.saveToken(OPENAI_API_KEY_STORAGE_KEY, normalized)
        }
    }

    suspend fun resolveApiConfig(
        backend: AgentBackend = getEffectiveBackend(),
        openAiApiKeyOverride: String? = null,
    ): ApiConfig {
        val userKey = openAiApiKeyOverride?.trim()?.takeIf { it.isNotEmpty() } ?: getUserOpenAiApiKey()
        return defaultConfig.copy(
            agentBackend = backend,
            openAiApiKey = userKey ?: defaultConfig.openAiApiKey?.takeIf { it.isNotBlank() }
        )
    }

    fun resolveOpenAiApiKeySource(userProvidedKey: String?): OpenAiApiKeySource =
        when {
            !userProvidedKey.isNullOrBlank() -> OpenAiApiKeySource.UserProvided
            hasBuildConfigOpenAiApiKey() -> OpenAiApiKeySource.BuildConfig
            else -> OpenAiApiKeySource.Missing
        }

    suspend fun testOpenAiApiKey(candidateKey: String): Result<String> {
        val normalized = candidateKey.trim()
        if (normalized.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter an OpenAI API key first."))
        }
        val client = OpenAiResponsesClient(
            resolveApiConfig(
                backend = AgentBackend.OpenAiResponses,
                openAiApiKeyOverride = normalized
            )
        )
        val result = client.run(
            input = "Reply with exactly: OK",
            additionalContext = "This is an API connectivity test. Return exactly OK.",
        )
        if (result.statusCode.isSuccess() && result.response?.success == true) {
            val message = result.response?.conversation
                .orEmpty()
                .lastOrNull()
                ?.toConversationMessage()
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "OK"
            return Result.success(message)
        }
        return Result.failure(
            IllegalStateException(
                result.response?.message ?: "OpenAI request failed (${result.statusCode.value})."
            )
        )
    }

    companion object {
        const val OPENAI_API_KEY_STORAGE_KEY = "openai_api_key"
    }
}

class RuntimeAgentClient(
    private val defaultConfig: ApiConfig,
    private val backendSettingsRepository: AgentBackendSettingsRepository,
) : NenyaClient {
    private val nenyaClient by lazy {
        NenyaClientImpl(defaultConfig.copy(agentBackend = AgentBackend.Nenya))
    }

    override suspend fun run(
        input: String?,
        conversationHistory: List<coredevices.indexai.data.entity.ConversationMessageDocument>,
        toolSpecs: List<coredevices.ring.agent.ToolDeclaration>,
        additionalContext: String,
        timezone: kotlinx.datetime.TimeZone,
        searchMode: Boolean,
    ): RunResult {
        val config = backendSettingsRepository.resolveApiConfig()
        return when (config.agentBackend) {
            AgentBackend.Nenya -> nenyaClient.run(
                input = input,
                conversationHistory = conversationHistory,
                toolSpecs = toolSpecs,
                additionalContext = additionalContext,
                timezone = timezone,
                searchMode = searchMode
            )

            AgentBackend.OpenAiResponses -> OpenAiResponsesClient(config).run(
                input = input,
                conversationHistory = conversationHistory,
                toolSpecs = toolSpecs,
                additionalContext = additionalContext,
                timezone = timezone,
                searchMode = searchMode
            )
        }
    }
}
