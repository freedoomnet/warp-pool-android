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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import io.github.warppool.MainActivity
import io.github.warppool.data.AppSettings
import io.github.warppool.data.ProbeCandidate
import io.github.warppool.data.ScanProgressState
import io.github.warppool.data.SecureStore
import io.github.warppool.data.WarpscoutResult
import io.github.warppool.data.YamlBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import mobileapi.Mobileapi
import mobileapi.ProgressListener
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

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
    private val userCancelled = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                userCancelled.set(true)
                cancelScan("Сканирование остановлено")
                return START_NOT_STICKY
            }
            ACTION_START, null -> {
                userCancelled.set(false)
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
        userCancelled.set(true)
        cancelScan("Ограничение времени фоновой службы Android")
    }

    override fun onDestroy() {
        runCatching { Mobileapi.cancelCurrent() }
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cancelScan(reason: String) {
        runCatching { Mobileapi.cancelCurrent() }
        scanJob?.cancel()
        _state.update { it.copy(isRunning = false, statusText = reason) }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private suspend fun runCascade() {
        _state.update {
            it.copy(
                isRunning = true,
                progress = ScanProgressState(),
                statusText = "Инициализация...",
                errorText = null
            )
        }

        var store: SecureStore? = null
        var accountFile: File? = null

        try {
            val s = SecureStore(applicationContext).also { store = it }
            val settings = s.getSettings()
            val acc = s.prepareAccountFile().also { accountFile = it }

            if (!acc.exists()) {
                updateProgress(ScanProgressState(presetLabel = "Регистрация WARP"), "Регистрация аккаунта WARP...")
                val regRun = runWarpscout(
                    args = listOf("register", "-account", acc.absolutePath),
                    timeoutMs = 30_000L,
                    presetLabel = "register"
                )
                if (!acc.exists()) {
                    val detail = when {
                        regRun.timedOut -> "Таймаут регистрации WARP"
                        regRun.cancelled -> "Регистрация отменена"
                        else -> regRun.error ?: regRun.output.lines().lastOrNull { it.isNotBlank() } ?: "файл аккаунта не создан"
                    }
                    _state.update {
                        it.copy(
                            isRunning = false,
                            statusText = "Ошибка регистрации WARP",
                            errorText = detail
                        )
                    }
                    return
                }
            }

            val candidates = mutableListOf<Pair<String, Pair<WarpscoutResult, String>>>()
            val uniqueEndpoints = hashSetOf<String>()
            var presetsWithNodes = 0
            var lastError: String? = null

            val awg31Presets = listOf("quic", "stun", "sip", "random")
            for (preset in awg31Presets) {
                if (userCancelled.get()) break
                val label = "AWG 3.1 ($preset)"
                updateProgress(ScanProgressState(presetLabel = label), "Сканирование $label...")
                val (resPair, err) = runScanPreset(
                    proto = "awg31",
                    genI1 = preset,
                    extraJunkArgs = emptyList(),
                    accountFile = acc,
                    settings = settings,
                    label = label
                )
                if (err != null && resPair == null) {
                    lastError = err
                    Log.w(TAG, "$label failed: $err")
                }
                if (resPair != null && resPair.first.working.isNotEmpty()) {
                    val shortTag = if (preset == "random") "rand" else preset
                    candidates.add(shortTag to resPair)
                    presetsWithNodes++
                    resPair.first.working.forEach { uniqueEndpoints.add(it.endpoint) }
                }
                if (presetsWithNodes >= 2 && uniqueEndpoints.size >= settings.count) {
                    break
                }
            }

            if (!userCancelled.get() && uniqueEndpoints.size < settings.count) {
                updateProgress(ScanProgressState(presetLabel = "find-junk"), "Подбор junk-параметров AWG 2.0...")
                val junkRun = runWarpscout(
                    args = listOf("find-junk", "-account", acc.absolutePath, "-sample", "6"),
                    timeoutMs = FIND_JUNK_TIMEOUT_MS,
                    presetLabel = "find-junk"
                )
                val junkArgs = YamlBuilder.parseFindJunkFlags(junkRun.output)
                if (junkRun.error != null || junkRun.timedOut || junkRun.cancelled || junkArgs.isEmpty()) {
                    val reason = when {
                        junkRun.cancelled -> "find-junk отменён"
                        junkRun.timedOut -> "Таймаут find-junk (5 мин)"
                        junkRun.error != null -> "find-junk: ${junkRun.error}"
                        else -> "find-junk не подобрал junk-параметры — AWG 2.0 пропущен"
                    }
                    Log.w(TAG, reason)
                    if (candidates.isEmpty()) {
                        lastError = reason
                    }
                } else {
                    for (preset in listOf("stun", "random")) {
                        if (userCancelled.get()) break
                        val label = "AWG 2.0 ($preset)"
                        updateProgress(ScanProgressState(presetLabel = label), "Сканирование $label...")
                        val (resPair, err) = runScanPreset(
                            proto = "awg",
                            genI1 = if (junkArgs.contains("-i1")) null else preset,
                            extraJunkArgs = junkArgs,
                            accountFile = acc,
                            settings = settings,
                            label = label
                        )
                        if (err != null && resPair == null) {
                            lastError = err
                            Log.w(TAG, "$label failed: $err")
                        }
                        if (resPair != null && resPair.first.working.isNotEmpty()) {
                            val shortTag = if (preset == "random") "awg2_rand" else "awg2_$preset"
                            candidates.add(shortTag to resPair)
                            resPair.first.working.forEach { uniqueEndpoints.add(it.endpoint) }
                        }
                        if (uniqueEndpoints.size >= settings.count) break
                    }
                }
            }

            if (userCancelled.get()) {
                _state.update { it.copy(isRunning = false, statusText = "Сканирование отменено") }
                return
            }

            var finalCandidates: List<Pair<String, Pair<WarpscoutResult, String>>> = candidates
            var wiwWarning: String? = null
            if (!userCancelled.get() && settings.warpInWarpEnabled) {
                val outerEp = settings.warpInWarpOuter.trim().ifBlank {
                    YamlBuilder.pickDiverse(candidates, 1).firstOrNull()?.endpoint?.endpoint.orEmpty()
                }
                if (outerEp.isNotBlank()) {
                    val wiwCandidates = mutableListOf<Pair<String, Pair<WarpscoutResult, String>>>()
                    val wiwLabel = "WARP-in-WARP (quic)"
                    updateProgress(ScanProgressState(presetLabel = wiwLabel), "Внутренний скан $wiwLabel через $outerEp...")
                    val (wwPair, wwErr) = runScanPreset(
                        proto = "awg31",
                        genI1 = "quic",
                        extraJunkArgs = emptyList(),
                        accountFile = acc,
                        settings = settings,
                        label = wiwLabel,
                        throughEndpoint = outerEp
                    )
                    if (wwPair != null && wwPair.first.working.isNotEmpty()) {
                        wiwCandidates.add("wwarp" to wwPair)
                        finalCandidates = wiwCandidates
                    } else {
                        wiwWarning = "WARP-in-WARP не нашёл узлов (${wwErr ?: "пустой ответ"}) — сохранён обычный пул"
                        Log.w(TAG, wiwWarning)
                    }
                } else {
                    wiwWarning = "WARP-in-WARP пропущен: не найден внешний узел"
                }
            }

            val picked = YamlBuilder.pickDiverse(finalCandidates, settings.count)
            if (picked.isEmpty()) {
                _state.update {
                    it.copy(
                        isRunning = false,
                        statusText = "Рабочие узлы не найдены",
                        errorText = lastError ?: "Не удалось найти рабочие эндпоинты WARP. Попробуйте отключить активный VPN или увеличить таймаут."
                    )
                }
            } else {
                val yaml = YamlBuilder.buildYaml(
                    picked = picked,
                    mtu = settings.mtu,
                    proxiesOnly = settings.proxiesOnly,
                    personalProxyYaml = settings.personalProxyYaml,
                    routeAiViaPersonal = settings.routeAiViaPersonal,
                    customDnsEnabled = settings.customDnsEnabled,
                    defaultDns = settings.defaultDns,
                    routeAiViaSmartDns = settings.routeAiViaSmartDns,
                    aiSmartDns = settings.aiSmartDns,
                    cachedRemoteDomains = settings.cachedRemoteDomains,
                    customAiDomains = settings.customAiDomains
                )
                s.saveLastYaml(yaml)
                _state.update {
                    it.copy(
                        isRunning = false,
                        picked = picked,
                        yamlText = yaml,
                        statusText = "Готово: выбрано ${picked.size} узлов",
                        errorText = wiwWarning
                    )
                }
            }
        } catch (ce: CancellationException) {
            _state.update { it.copy(isRunning = false, statusText = "Сканирование отменено") }
            throw ce
        } catch (t: Throwable) {
            Log.e(TAG, "runCascade failed", t)
            _state.update {
                it.copy(
                    isRunning = false,
                    statusText = "Ошибка сканирования",
                    errorText = "${t::class.simpleName}: ${t.message ?: "неизвестная ошибка"}"
                )
            }
        } finally {
            val acc = accountFile
            val s = store
            if (acc != null && s != null) {
                runCatching { s.persistAccountFile(acc) }
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private suspend fun runScanPreset(
        proto: String,
        genI1: String?,
        extraJunkArgs: List<String>,
        accountFile: File,
        settings: AppSettings,
        label: String,
        throughEndpoint: String? = null
    ): Pair<Pair<WarpscoutResult, String>?, String?> {
        val tplFile = File(cacheDir, "warp_tpl_${proto}_${genI1 ?: "junk"}.yaml")
        runCatching { if (tplFile.exists()) tplFile.delete() }

        val args = buildList {
            add("scan")
            add("-p")
            add(proto)
            if (!genI1.isNullOrBlank()) {
                add("-gen-i1")
                add(genI1)
            }
            addAll(extraJunkArgs)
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
            if (!throughEndpoint.isNullOrBlank()) {
                add("-through")
                add(throughEndpoint.trim())
            }
            add("-mtu")
            add(settings.mtu.toString())
            add("-stream-json")
            add("-conf")
            add(tplFile.absolutePath)
            add("-conf-type")
            add("mihomo")
            add("-no-report")
        }

        val run = runWarpscout(args, settings.presetTimeoutSec * 1000L, label)
        var parsedResult: WarpscoutResult? = null
        var streamError: String? = null
        var progress = ScanProgressState(presetLabel = label)
        for (line in run.output.lines()) {
            val trimmed = line.trim()
            if (trimmed.startsWith("{")) {
                val (next, res) = YamlBuilder.parseStreamLine(trimmed, progress)
                progress = next
                if (next.lastError != null) streamError = next.lastError
                if (res != null) parsedResult = res
            }
        }
        val tpl = runCatching { if (tplFile.exists()) tplFile.readText().trim() else "" }.getOrDefault("")
        runCatching { if (tplFile.exists()) tplFile.delete() }

        val err = when {
            run.cancelled -> null
            run.timedOut -> "Таймаут пресета $label (${settings.presetTimeoutSec} с)"
            else -> streamError ?: run.error
        }
        val res = parsedResult ?: return null to err
        return (res to tpl) to err
    }

    private data class GoRunResult(
        val output: String,
        val error: String?,
        val timedOut: Boolean = false,
        val cancelled: Boolean = false
    )

    private suspend fun runWarpscout(
        args: List<String>,
        timeoutMs: Long,
        presetLabel: String
    ): GoRunResult {
        val argsJson = Json.encodeToString(ListSerializer(String.serializer()), args)
        val tmpDir = cacheDir.absolutePath
        var localProgress = ScanProgressState(presetLabel = presetLabel)
        val timedOut = AtomicBoolean(false)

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

        val timeoutJob = serviceScope.launch {
            delay(timeoutMs)
            timedOut.set(true)
            runCatching { Mobileapi.cancelCurrent() }
        }

        return try {
            val out = Mobileapi.runArgs(argsJson, tmpDir, listener)
            GoRunResult(
                output = out,
                error = null,
                timedOut = timedOut.get(),
                cancelled = userCancelled.get()
            )
        } catch (t: Throwable) {
            GoRunResult(
                output = "",
                error = if (timedOut.get() || userCancelled.get()) null else "${t::class.simpleName}: ${t.message ?: "ошибка Go-ядра"}",
                timedOut = timedOut.get(),
                cancelled = userCancelled.get()
            )
        } finally {
            timeoutJob.cancel()
        }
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
        private const val TAG = "WarpPoolScan"
        private const val FIND_JUNK_TIMEOUT_MS = 300_000L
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
