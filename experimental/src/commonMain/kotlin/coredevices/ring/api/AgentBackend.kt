package coredevices.ring.api

enum class AgentBackend {
    Nenya,
    OpenAiResponses;

    val storageKey: String
        get() = when (this) {
            Nenya -> "nenya"
            OpenAiResponses -> "openai_responses"
        }

    val title: String
        get() = when (this) {
            Nenya -> "Nenya"
            OpenAiResponses -> "OpenAI Responses"
        }

    companion object {
        fun fromConfig(value: String): AgentBackend =
            when (value.trim().lowercase()) {
                "nenya" -> Nenya
                "openairesponses", "openai_responses", "openai-responses" -> OpenAiResponses
                else -> error("Unsupported agent backend: $value")
            }

        fun fromStorageKey(value: String?): AgentBackend? =
            entries.firstOrNull { it.storageKey == value }
    }
}
