package io.github.warppool.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.warppool.MainActivity
import io.github.warppool.data.AppSettings
import io.github.warppool.data.ProbeCandidate
import io.github.warppool.data.ScanProgressState
import io.github.warppool.data.SecureStore
import io.github.warppool.data.WarpscoutResult
import io.github.warppool.data.YamlBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import mobileapi.Mobileapi
import mobileapi.ProgressListener
import java.io.File

data class ScanServiceState(
    val isRunning: Boolean = false,
    val progress: ScanProgressState = ScanProgressState(),
    val statusText: String = "Готов к сканированию",
    val picked: List<ProbeCandidate> = emptyList(),
    val yamlText: String = "",
    val errorText: String? = null
)

class ScanService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var scanJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cancelScan("Сканирование остановлено")
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                ensureChannel()
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification("Подготовка сканирования WARP..."),
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    } else 0
                )
                if (scanJob?.isActive != true) {
                    scanJob = serviceScope.launch { runCascade() }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelScan("Ограничение времени фоновой службы Android")
    }

    override fun onDestroy() {
        Mobileapi.cancelCurrent()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cancelScan(reason: String) {
        Mobileapi.cancelCurrent()
        scanJob?.cancel()
        _state.update { it.copy(isRunning = false, statusText = reason) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun runCascade() {
        val store = SecureStore(applicationContext)
        val settings = store.getSettings()
        val accountFile = store.prepareAccountFile()

        _state.update {
            it.copy(
                isRunning = true,
                progress = ScanProgressState(),
                statusText = "Инициализация...",
                errorText = null
            )
        }

        try {
            if (!accountFile.exists()) {
                updateProgress(ScanProgressState(presetLabel = "Регистрация WARP"), "Регистрация аккаунта WARP...")
                runWarpscout(
                    args = listOf("register", "-account", accountFile.absolutePath, "-no-color"),
                    timeoutMs = 30_000L,
                    presetLabel = "register"
                )
            }

            val candidates = mutableListOf<Pair<String, Pair<WarpscoutResult, String>>>()
            val uniqueEndpoints = hashSetOf<String>()
            var presetsWithNodes = 0

            val awg31Presets = listOf("quic", "stun", "sip", "rand")
            for (preset in awg31Presets) {
                val label = "AWG 3.1 ($preset)"
                updateProgress(ScanProgressState(presetLabel = label), "Сканирование $label...")
                val res = runScanPreset(
                    modeFlag = "-awg31",
                    preset = preset,
                    accountFile = accountFile,
                    settings = settings,
                    label = label
                )
                if (res != null && res.first.working.isNotEmpty()) {
                    candidates.add(preset to res)
                    presetsWithNodes++
                    res.first.working.forEach { uniqueEndpoints.add(it.endpoint) }
                }
                if (presetsWithNodes >= 2 && uniqueEndpoints.size >= settings.count) {
                    break
                }
            }

            if (uniqueEndpoints.size < settings.count) {
                updateProgress(ScanProgressState(presetLabel = "find-junk"), "Подбор junk-параметров AWG 2.0...")
                runWarpscout(
                    args = listOf(
                        "-find-junk",
                        "-account", accountFile.absolutePath,
                        "-sample", "6",
                        "-no-color"
                    ),
                    timeoutMs = settings.presetTimeoutSec * 1000L,
                    presetLabel = "find-junk"
                )

                for (preset in listOf("stun", "rand")) {
                    val label = "AWG 2.0 ($preset)"
                    updateProgress(ScanProgressState(presetLabel = label), "Сканирование $label...")
                    val res = runScanPreset(
                        modeFlag = "-awg",
                        preset = preset,
                        accountFile = accountFile,
                        settings = settings,
                        label = label
                    )
                    if (res != null && res.first.working.isNotEmpty()) {
                        candidates.add("awg2_$preset" to res)
                        res.first.working.forEach { uniqueEndpoints.add(it.endpoint) }
                    }
                    if (uniqueEndpoints.size >= settings.count) break
                }
            }

            val picked = YamlBuilder.pickDiverse(candidates, settings.count)
            if (picked.isEmpty()) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        statusText = "Рабочие узлы не найдены",
                        errorText = "Не удалось найти рабочие эндпоинты WARP. Попробуйте отключить активный VPN или увеличить таймаут."
                    )
                }
            } else {
                val yaml = YamlBuilder.buildYaml(
                    picked = picked,
                    mtu = settings.mtu,
                    proxiesOnly = settings.proxiesOnly,
                    personalProxyYaml = settings.personalProxyYaml,
                    routeAiViaPersonal = settings.routeAiViaPersonal
                )
                store.saveLastYaml(yaml)
                _state.update {
                    it.copy(
                        isRunning = false,
                        picked = picked,
                        yamlText = yaml,
                        statusText = "Готово: выбрано ${picked.size} узлов"
                    )
                }
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isRunning = false,
                    statusText = "Ошибка сканирования",
                    errorText = e.message ?: "Неизвестная ошибка"
                )
            }
        } finally {
            store.persistAccountFile(accountFile)
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private suspend fun runScanPreset(
        modeFlag: String,
        preset: String,
        accountFile: File,
        settings: AppSettings,
        label: String
    ): Pair<WarpscoutResult, String>? {
        val args = buildList {
            add(modeFlag)
            add("-preset")
            add(preset)
            add("-account")
            add(accountFile.absolutePath)
            add("-sample")
            add(settings.sample.toString())
            if (settings.excludeCountry.isNotBlank()) {
                add("-exclude-country")
                add(settings.excludeCountry.trim())
            }
            if (settings.excludeNode.isNotBlank()) {
                add("-exclude-node")
                add(settings.excludeNode.trim())
            }
            add("-stream-json")
            add("-format")
            add("mihomo")
            add("-no-color")
        }
        val output = runWarpscout(args, settings.presetTimeoutSec * 1000L, label)
        var parsedResult: WarpscoutResult? = null
        val yamlLines = mutableListOf<String>()
        var inYaml = false
        for (line in output.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("{")) {
                val (_, res) = YamlBuilder.parseStreamLine(trimmed, _state.value.progress)
                if (res != null) parsedResult = res
            } else {
                if (trimmed.startsWith("proxies:") || trimmed.startsWith("- name:")) {
                    inYaml = true
                }
                if (inYaml) {
                    yamlLines.add(line)
                }
            }
        }
        val tpl = yamlLines.joinToString("\n").trim()
        val res = parsedResult ?: return null
        return res to tpl
    }

    private suspend fun runWarpscout(
        args: List<String>,
        timeoutMs: Long,
        presetLabel: String
    ): String {
        val argsJson = Json.encodeToString(ListSerializer(String.serializer()), args)
        val tmpDir = cacheDir.absolutePath
        var localProgress = ScanProgressState(presetLabel = presetLabel)
        val listener = object : ProgressListener {
            override fun onLine(line: String) {
                val (next, _) = YamlBuilder.parseStreamLine(line, localProgress)
                if (next != localProgress) {
                    localProgress = next
                    val pct = if (next.total > 0) "${next.done}/${next.total}" else "..."
                    updateProgress(next, "$presetLabel: $pct (OK: ${next.okCount})")
                }
            }
        }
        val result = withTimeoutOrNull(timeoutMs) {
            runCatching { Mobileapi.runArgs(argsJson, tmpDir, listener) }.getOrDefault("")
        }
        if (result == null) {
            Mobileapi.cancelCurrent()
            return ""
        }
        return result
    }

    private fun updateProgress(progress: ScanProgressState, statusText: String) {
        _state.update { it.copy(progress = progress, statusText = statusText) }
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(statusText))
    }

    private fun ensureChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Сканирование WARP",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("WARP Pool")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pendingOpen)
            .build()
    }

    companion object {
        const val ACTION_START = "io.github.warppool.action.START"
        const val ACTION_STOP = "io.github.warppool.action.STOP"
        private const val CHANNEL_ID = "warp_pool_scan"
        private const val NOTIFICATION_ID = 1001

        private val _state = MutableStateFlow(ScanServiceState())
        val state: StateFlow<ScanServiceState> = _state.asStateFlow()

        fun isVpnActive(context: Context): Boolean {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(network) ?: return false
            return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }
}
