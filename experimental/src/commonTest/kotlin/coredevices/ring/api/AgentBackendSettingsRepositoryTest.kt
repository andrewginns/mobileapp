package coredevices.ring.api

import com.russhwolf.settings.MapSettings
import coredevices.ring.database.Preferences
import coredevices.ring.database.PreferencesImpl
import coredevices.util.integrations.IntegrationTokenStorage
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AgentBackendSettingsRepositoryTest {
    @Test
    fun resolveApiConfigPrefersSavedRuntimeOverrides() = runBlocking {
        val prefs: Preferences = PreferencesImpl(MapSettings())
        val tokenStorage = FakeIntegrationTokenStorage()
        val repo = AgentBackendSettingsRepository(
            preferences = prefs,
            tokenStorage = tokenStorage,
            defaultConfig = defaultConfig()
        )

        repo.setBackendOverride(AgentBackend.OpenAiResponses)
        repo.saveUserOpenAiApiKey("sk-user")

        val config = repo.resolveApiConfig()

        assertEquals(AgentBackend.OpenAiResponses, config.agentBackend)
        assertEquals("sk-user", config.openAiApiKey)
    }

    @Test
    fun resolveApiConfigFallsBackToBuildConfigDefaults() = runBlocking {
        val prefs: Preferences = PreferencesImpl(MapSettings())
        val repo = AgentBackendSettingsRepository(
            preferences = prefs,
            tokenStorage = FakeIntegrationTokenStorage(),
            defaultConfig = defaultConfig()
        )

        val config = repo.resolveApiConfig()

        assertEquals(AgentBackend.Nenya, config.agentBackend)
        assertEquals("sk-build", config.openAiApiKey)
    }

    @Test
    fun clearingUserKeyRemovesStoredSecret() = runBlocking {
        val prefs: Preferences = PreferencesImpl(MapSettings())
        val tokenStorage = FakeIntegrationTokenStorage()
        val repo = AgentBackendSettingsRepository(
            preferences = prefs,
            tokenStorage = tokenStorage,
            defaultConfig = defaultConfig()
        )

        repo.saveUserOpenAiApiKey("sk-user")
        repo.saveUserOpenAiApiKey(null)

        assertNull(tokenStorage.getToken(AgentBackendSettingsRepository.OPENAI_API_KEY_STORAGE_KEY))
    }

    private fun defaultConfig() = ApiConfig(
        agentBackend = AgentBackend.Nenya,
        nenyaUrl = "https://nenya.example",
        openAiBaseUrl = "https://api.openai.com/v1",
        openAiModel = "gpt-5",
        openAiApiKey = "sk-build",
        notionOAuthBackendUrl = "https://notion.example",
        notionApiUrl = "https://api.notion.com/v1",
        bugUrl = null,
        version = "test",
        tokenUrl = null
    )

    private class FakeIntegrationTokenStorage : IntegrationTokenStorage {
        private val storage = mutableMapOf<String, String>()

        override suspend fun saveToken(key: String, token: String) {
            storage[key] = token
        }

        override suspend fun getToken(key: String): String? = storage[key]

        override suspend fun deleteToken(key: String) {
            storage.remove(key)
        }
    }
}
