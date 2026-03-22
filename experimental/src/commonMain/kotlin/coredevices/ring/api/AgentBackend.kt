package coredevices.ring.api

enum class AgentBackend {
    Nenya,
    OpenAiResponses;

    companion object {
        fun fromConfig(value: String): AgentBackend =
            when (value.trim().lowercase()) {
                "nenya" -> Nenya
                "openairesponses", "openai_responses", "openai-responses" -> OpenAiResponses
                else -> error("Unsupported agent backend: $value")
            }
    }
}
