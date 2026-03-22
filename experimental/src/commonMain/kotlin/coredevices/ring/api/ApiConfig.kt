package coredevices.ring.api

import CommonApiConfig
import kotlinx.serialization.Serializable

@Serializable
data class ApiConfig(
    val agentBackend: AgentBackend,
    val nenyaUrl: String,
    val openAiBaseUrl: String,
    val openAiModel: String,
    val openAiApiKey: String? = null,
    val notionOAuthBackendUrl: String,
    val notionApiUrl: String,
    override val bugUrl: String?,
    override val version: String,
    override val tokenUrl: String?,
) : CommonApiConfig
