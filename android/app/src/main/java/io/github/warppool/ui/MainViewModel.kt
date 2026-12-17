package io.github.warppool.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.warppool.data.AppSettings
import io.github.warppool.data.DomainListPreset
import io.github.warppool.data.ExportHelper
import io.github.warppool.data.ProbeCandidate
import io.github.warppool.data.SecureStore
import io.github.warppool.data.YamlBuilder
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
import java.net.HttpURLConnection
import java.net.URL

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

    private val _availablePresets = MutableStateFlow(YamlBuilder.BUILTIN_DOMAIN_PRESETS)
    val availablePresets: StateFlow<List<DomainListPreset>> = _availablePresets.asStateFlow()

    private val _isFetchingCatalog = MutableStateFlow(false)
    val isFetchingCatalog: StateFlow<Boolean> = _isFetchingCatalog.asStateFlow()

    private val _isFetchingDomains = MutableStateFlow(false)
    val isFetchingDomains: StateFlow<Boolean> = _isFetchingDomains.asStateFlow()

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

    private fun httpGet(urlStr: String, acceptHeader: String? = null): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 15_000
            requestMethod = "GET"
            setRequestProperty("User-Agent", "WARP-Pool-Android")
            if (acceptHeader != null) setRequestProperty("Accept", acceptHeader)
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    fun refreshPresetCatalog() {
        if (_isFetchingCatalog.value) return
        viewModelScope.launch {
            _isFetchingCatalog.value = true
            try {
                val dynamicList = withContext(Dispatchers.IO) {
                    val sources = listOf(
                        "Services" to "https://api.github.com/repos/itdoginfo/allow-domains/contents/Services",
                        "Categories" to "https://api.github.com/repos/itdoginfo/allow-domains/contents/Categories"
                    )
                    val merged = linkedMapOf<String, DomainListPreset>()
                    YamlBuilder.BUILTIN_DOMAIN_PRESETS.forEach { merged[it.url] = it }
                    for ((label, apiUrl) in sources) {
                        runCatching {
                            val body = httpGet(apiUrl, "application/vnd.github+json")
                            YamlBuilder.parseGitHubContentsCatalog(body, label)
                        }.getOrDefault(emptyList()).forEach { merged[it.url] = it }
                    }
                    merged.values.toList()
                }
                _availablePresets.value = dynamicList
                _messages.tryEmit("Каталог обновлён: ${dynamicList.size} списков")
            } catch (t: Throwable) {
                _messages.tryEmit("Ошибка обновления каталога: ${t.message ?: t::class.simpleName}")
            } finally {
                _isFetchingCatalog.value = false
            }
        }
    }

    fun fetchDomainList(urlsRaw: String) {
        val urls = YamlBuilder.parseUrlList(urlsRaw)
        if (urls.isEmpty()) {
            _messages.tryEmit("Укажите хотя бы один корректный URL (https://...)")
            return
        }
        if (_isFetchingDomains.value) return
        viewModelScope.launch {
            _isFetchingDomains.value = true
            try {
                val (domains, okCount, failedCount) = withContext(Dispatchers.IO) {
                    val merged = linkedSetOf<String>()
                    var ok = 0
                    var fail = 0
                    for (url in urls) {
                        try {
                            val body = httpGet(url)
                            val parsed = YamlBuilder.parseDomainList(body)
                            if (parsed.isNotEmpty()) {
                                merged.addAll(parsed)
                                ok++
                            } else {
                                fail++
                            }
                        } catch (_: Throwable) {
                            fail++
                        }
                    }
                    Triple(merged.toList(), ok, fail)
                }
                if (domains.isEmpty()) {
                    _messages.tryEmit("Не удалось загрузить домены ни по одному из ${urls.size} URL")
                } else {
                    val current = store.getSettings()
                    store.saveSettings(
                        current.copy(
                            domainListUrl = urls.joinToString("\n"),
                            cachedRemoteDomains = domains.joinToString("\n")
                        )
                    )
                    val note = if (failedCount > 0) " (ошибок: $failedCount)" else ""
                    _messages.tryEmit("Загружено ${domains.size} доменов из $okCount/${urls.size} URL$note")
                }
            } catch (t: Throwable) {
                _messages.tryEmit("Ошибка загрузки списков: ${t.message ?: t::class.simpleName}")
            } finally {
                _isFetchingDomains.value = false
            }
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

    fun exportAmneziaConf(candidate: ProbeCandidate) {
        viewModelScope.launch {
            val s = store.getSettings()
            val dnsRaw = if (s.routeAiViaSmartDns && s.aiSmartDns.isNotBlank()) s.aiSmartDns else s.defaultDns
            val conf = YamlBuilder.buildAmneziaConf(candidate, mtu = s.mtu, dnsRaw = dnsRaw)
            val savedUri = withContext(Dispatchers.IO) {
                ExportHelper.writeAmneziaConfToDownloads(getApplication(), conf)
            }
            ExportHelper.shareAmneziaConf(getApplication(), conf)
            if (savedUri != null) {
                _messages.tryEmit("AmneziaWG профиль сохранён в Download/warp_awg.conf")
            }
        }
    }
}
