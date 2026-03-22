package coredevices.ring.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coredevices.ring.api.AgentBackend
import coredevices.ring.api.AgentBackendSettingsRepository
import coredevices.ring.api.OpenAiApiKeySource
import coredevices.ring.data.NoteShortcutType
import coredevices.ring.database.MusicControlMode
import coredevices.ring.database.Preferences
import coredevices.ring.database.SecondaryMode
import coredevices.ring.service.RingSync
import coredevices.ui.ModelType
import coredevices.util.CommonBuildKonfig
import coredevices.util.emailOrNull
import dev.gitlive.firebase.Firebase
import dev.gitlive.firebase.auth.auth
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SettingsViewModel(
    private val ringSync: RingSync,
    private val preferences: Preferences,
    private val agentBackendSettingsRepository: AgentBackendSettingsRepository,
): ViewModel() {
    sealed class OpenAiApiKeyTestState {
        data object Idle : OpenAiApiKeyTestState()
        data object Testing : OpenAiApiKeyTestState()
        data class Success(val message: String) : OpenAiApiKeyTestState()
        data class Error(val message: String) : OpenAiApiKeyTestState()
    }

    val version = CommonBuildKonfig.GIT_HASH
    val username = Firebase.auth.authStateChanged
        .map { it?.emailOrNull }
        .stateIn(viewModelScope, SharingStarted.Lazily, Firebase.auth.currentUser?.email)
    private val _useCactusAgent = MutableStateFlow(false)
    val useCactusAgent = _useCactusAgent.asStateFlow()
    private val _showModelDownloadDialog = MutableStateFlow<ModelType?>(null)
    val showModelDownloadDialog = _showModelDownloadDialog.asStateFlow()
    private val _showMusicControlDialog = MutableStateFlow(false)
    val showMusicControlDialog = _showMusicControlDialog.asStateFlow()
    val musicControlMode = preferences.musicControlMode
    val debugDetailsEnabled = preferences.debugDetailsEnabled
    private val _showContactsDialog = MutableStateFlow(false)
    val showContactsDialog = _showContactsDialog.asStateFlow()
    private val _showSecondaryModeDialog = MutableStateFlow(false)
    val showSecondaryModeDialog = _showSecondaryModeDialog.asStateFlow()
    val secondaryMode = preferences.secondaryMode
    private val _showNoteShortcutDialog = MutableStateFlow(false)
    val showNoteShortcutDialog = _showNoteShortcutDialog.asStateFlow()
    val noteShortcut = preferences.noteShortcut
    private val currentRing = ringSync.lastRing
    val ringPaired = preferences.ringPaired
    val currentRingFirmware = currentRing.flatMapLatest { it?.state ?: emptyFlow() }
        .map { it?.firmwareVersion }
        .stateIn(
            viewModelScope,
            started = SharingStarted.Lazily,
            initialValue = null
        )

    val currentRingName = currentRing
        .map { it?.name }
        .stateIn(
            viewModelScope,
            started = SharingStarted.Lazily,
            initialValue = null
        )
    private val _showAgentBackendDialog = MutableStateFlow(false)
    val showAgentBackendDialog = _showAgentBackendDialog.asStateFlow()
    private val _showOpenAiApiKeyDialog = MutableStateFlow(false)
    val showOpenAiApiKeyDialog = _showOpenAiApiKeyDialog.asStateFlow()
    private val _userOpenAiApiKey = MutableStateFlow<String?>(null)
    val userOpenAiApiKey = _userOpenAiApiKey.asStateFlow()
    val agentBackendOverride = agentBackendSettingsRepository.backendOverride
        .stateIn(viewModelScope, SharingStarted.Lazily, null)
    val defaultAgentBackend = agentBackendSettingsRepository.defaultBackend()
    val effectiveAgentBackend = agentBackendSettingsRepository.effectiveBackend
        .stateIn(viewModelScope, SharingStarted.Lazily, defaultAgentBackend)
    val openAiApiKeySource = _userOpenAiApiKey
        .map(agentBackendSettingsRepository::resolveOpenAiApiKeySource)
        .stateIn(viewModelScope, SharingStarted.Lazily, OpenAiApiKeySource.Missing)
    val openAiConfigSummary = combine(effectiveAgentBackend, openAiApiKeySource) { backend, source ->
        when {
            backend != AgentBackend.OpenAiResponses ->
                "Switch to OpenAI Responses to use a direct OpenAI connection."
            source == OpenAiApiKeySource.UserProvided ->
                "Using your saved API key stored securely on this device."
            source == OpenAiApiKeySource.BuildConfig ->
                "No user key saved. Falling back to the bundled build-config key."
            else ->
                "No OpenAI API key configured."
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.Lazily,
        "Switch to OpenAI Responses to use a direct OpenAI connection."
    )
    private val _openAiApiKeyTestState = MutableStateFlow<OpenAiApiKeyTestState>(OpenAiApiKeyTestState.Idle)
    val openAiApiKeyTestState = _openAiApiKeyTestState.asStateFlow()

    init {
        viewModelScope.launch {
            preferences.useCactusAgent.collectLatest { useCactus ->
                _useCactusAgent.value = useCactus
            }
        }
        viewModelScope.launch {
            _userOpenAiApiKey.value = agentBackendSettingsRepository.getUserOpenAiApiKey()
        }
    }

    fun onModelDownloadDialogDismissed(success: Boolean) {
        val wasDownloading = _showModelDownloadDialog.value ?: return
        _showModelDownloadDialog.value = null
        viewModelScope.launch {
            when (wasDownloading) {
                is ModelType.Agent -> preferences.setUseCactusAgent(success)
                is ModelType.STT -> preferences.setUseCactusTranscription(success)
            }
        }
    }
    
    fun toggleCactusAgent() {
        viewModelScope.launch {
            if (!_useCactusAgent.value) {
                _showModelDownloadDialog.value = ModelType.Agent(CommonBuildKonfig.CACTUS_LM_MODEL_NAME)
            } else {
                preferences.setUseCactusAgent(false)
            }
        }
    }

    fun showMusicControlDialog() {
        _showMusicControlDialog.value = true
    }

    fun closeMusicControlDialog() {
        _showMusicControlDialog.value = false
    }

    fun setMusicControlMode(mode: MusicControlMode) {
        preferences.setMusicControlMode(mode)
    }

    fun showSecondaryModeDialog() {
        _showSecondaryModeDialog.value = true
    }

    fun closeSecondaryModeDialog() {
        _showSecondaryModeDialog.value = false
    }

    fun showAgentBackendDialog() {
        _showAgentBackendDialog.value = true
    }

    fun closeAgentBackendDialog() {
        _showAgentBackendDialog.value = false
    }

    fun setAgentBackendOverride(backend: AgentBackend?) {
        viewModelScope.launch {
            agentBackendSettingsRepository.setBackendOverride(backend)
        }
    }

    fun showOpenAiApiKeyDialog() {
        _showOpenAiApiKeyDialog.value = true
        resetOpenAiApiKeyTestState()
    }

    fun closeOpenAiApiKeyDialog() {
        _showOpenAiApiKeyDialog.value = false
        resetOpenAiApiKeyTestState()
    }

    fun saveOpenAiApiKey(apiKey: String) {
        viewModelScope.launch {
            agentBackendSettingsRepository.saveUserOpenAiApiKey(apiKey)
            _userOpenAiApiKey.value = agentBackendSettingsRepository.getUserOpenAiApiKey()
        }
    }

    fun clearOpenAiApiKey() {
        viewModelScope.launch {
            agentBackendSettingsRepository.saveUserOpenAiApiKey(null)
            _userOpenAiApiKey.value = null
        }
    }

    fun testOpenAiApiKey(apiKey: String) {
        viewModelScope.launch {
            _openAiApiKeyTestState.value = OpenAiApiKeyTestState.Testing
            _openAiApiKeyTestState.value = agentBackendSettingsRepository.testOpenAiApiKey(apiKey)
                .fold(
                    onSuccess = { OpenAiApiKeyTestState.Success("Connected successfully. Model replied: $it") },
                    onFailure = { OpenAiApiKeyTestState.Error(it.message ?: "OpenAI request failed.") }
                )
        }
    }

    fun resetOpenAiApiKeyTestState() {
        _openAiApiKeyTestState.value = OpenAiApiKeyTestState.Idle
    }

    fun setSecondaryMode(mode: SecondaryMode) {
        preferences.setSecondaryMode(mode)
    }

    fun toggleDebugDetailsEnabled() {
        viewModelScope.launch {
            val newValue = !debugDetailsEnabled.value
            preferences.setDebugDetailsEnabled(newValue)
        }
    }

    fun showNoteShortcutDialog() {
        _showNoteShortcutDialog.value = true
    }

    fun closeNoteShortcutDialog() {
        _showNoteShortcutDialog.value = false
    }

    fun setNoteShortcut(shortcut: NoteShortcutType) {
        preferences.setNoteShortcut(shortcut)
    }

    fun showContactsDialog() {
        _showContactsDialog.value = true
    }
    
    fun closeContactsDialog() {
        _showContactsDialog.value = false
    }
}
