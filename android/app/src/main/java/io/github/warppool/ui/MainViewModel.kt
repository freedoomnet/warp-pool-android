package io.github.warppool.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.warppool.data.AppSettings
import io.github.warppool.data.ExportHelper
import io.github.warppool.data.SecureStore
import io.github.warppool.service.ScanService
import io.github.warppool.service.ScanServiceState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val store = SecureStore(application)

    val scanState: StateFlow<ScanServiceState> = ScanService.state
    val settings: StateFlow<AppSettings> = store.settingsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        AppSettings()
    )
    val hasAccount: StateFlow<Boolean> = store.hasAccountFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        false
    )
    val lastYaml: StateFlow<String?> = store.lastYamlFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        null
    )

    private val _vpnActive = MutableStateFlow(ScanService.isVpnActive(application))
    val vpnActive: StateFlow<Boolean> = _vpnActive.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages = _messages.asSharedFlow()

    fun refreshVpnStatus() {
        _vpnActive.value = ScanService.isVpnActive(getApplication())
    }

    fun startScan() {
        refreshVpnStatus()
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, ScanService::class.java).apply {
            action = ScanService.ACTION_START
        }
        try {
            ContextCompat.startForegroundService(ctx, intent)
        } catch (t: Throwable) {
            _messages.tryEmit("Не удалось запустить сервис: ${t.message ?: t::class.simpleName}")
        }
    }

    fun stopScan() {
        val ctx = getApplication<Application>()
        val intent = Intent(ctx, ScanService::class.java).apply {
            action = ScanService.ACTION_STOP
        }
        runCatching { ctx.startService(intent) }
    }

    fun saveSettings(updated: AppSettings) {
        viewModelScope.launch {
            store.saveSettings(updated)
            _messages.tryEmit("Настройки сохранены")
        }
    }

    fun importAccountJson(raw: String) {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            _messages.tryEmit("Неверный формат JSON аккаунта")
            return
        }
        viewModelScope.launch {
            store.saveAccountJson(trimmed)
            _messages.tryEmit("Аккаунт WARP импортирован")
        }
    }

    fun loadAccountJson(onResult: (String?) -> Unit) {
        viewModelScope.launch {
            onResult(store.getAccountJson())
        }
    }

    fun clearAccount() {
        viewModelScope.launch {
            store.clearAccount()
            _messages.tryEmit("Аккаунт WARP удалён")
        }
    }

    fun saveToDownloads(yamlText: String) {
        viewModelScope.launch {
            val uri = withContext(Dispatchers.IO) {
                ExportHelper.writeToDownloads(getApplication(), yamlText)
            }
            if (uri != null) {
                _messages.tryEmit("Сохранено в Download/warp_pool.yaml")
            } else {
                _messages.tryEmit("Не удалось сохранить файл")
            }
        }
    }

    fun shareYaml(yamlText: String) {
        ExportHelper.shareYamlFile(getApplication(), yamlText)
    }

    fun oneTapFlClash(yamlText: String) {
        ExportHelper.oneTapImportFlClash(getApplication(), yamlText, viewModelScope)
    }
}
