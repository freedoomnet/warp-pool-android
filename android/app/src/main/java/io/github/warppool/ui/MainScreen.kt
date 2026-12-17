package io.github.warppool.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.warppool.data.AppSettings

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun MainScreen(vm: MainViewModel = viewModel()) {
    val scanState by vm.scanState.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val hasAccount by vm.hasAccount.collectAsStateWithLifecycle()
    val lastYaml by vm.lastYaml.collectAsStateWithLifecycle()
    val vpnActive by vm.vpnActive.collectAsStateWithLifecycle()
    val isFetchingDomains by vm.isFetchingDomains.collectAsStateWithLifecycle()
    val availablePresets by vm.availablePresets.collectAsStateWithLifecycle()
    val isFetchingCatalog by vm.isFetchingCatalog.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by remember { mutableIntStateOf(0) }
    val context = LocalContext.current

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        vm.startScan()
    }

    LaunchedEffect(Unit) {
        vm.messages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val activeYaml = scanState.yamlText.ifBlank { lastYaml.orEmpty() }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("WARP Pool") })
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Rounded.Radar, contentDescription = null) },
                    label = { Text("Скан") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Rounded.Settings, contentDescription = null) },
                    label = { Text("Настройки") }
                )
            }
        }
    ) { innerPadding ->
        if (selectedTab == 0) {
            ScanTab(
                innerPadding = innerPadding,
                vpnActive = vpnActive,
                scanRunning = scanState.isRunning,
                statusText = scanState.statusText,
                errorText = scanState.errorText,
                done = scanState.progress.done,
                total = scanState.progress.total,
                okCount = scanState.progress.okCount,
                picked = scanState.picked,
                activeYaml = activeYaml,
                onRefreshVpn = vm::refreshVpnStatus,
                onStartScan = {
                    if (Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        vm.startScan()
                    }
                },
                onStopScan = vm::stopScan,
                onOneTapFlClash = { vm.oneTapFlClash(activeYaml) },
                onSaveDownloads = { vm.saveToDownloads(activeYaml) },
                onShare = { vm.shareYaml(activeYaml) },
                onExportAmnezia = vm::exportAmneziaConf
            )
        } else {
            SettingsTab(
                innerPadding = innerPadding,
                settings = settings,
                hasAccount = hasAccount,
                onSaveSettings = vm::saveSettings,
                onImportAccount = vm::importAccountJson,
                onCopyAccount = {
                    vm.loadAccountJson { json ->
                        if (!json.isNullOrBlank()) {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("warpscout-account", json))
                        }
                    }
                },
                onClearAccount = vm::clearAccount,
                isFetchingDomains = isFetchingDomains,
                onFetchDomains = vm::fetchDomainList,
                availablePresets = availablePresets,
                isFetchingCatalog = isFetchingCatalog,
                onRefreshCatalog = vm::refreshPresetCatalog
            )
        }
    }
}

@Composable
private fun ScanTab(
    innerPadding: PaddingValues,
    vpnActive: Boolean,
    scanRunning: Boolean,
    statusText: String,
    errorText: String?,
    done: Int,
    total: Int,
    okCount: Int,
    picked: List<io.github.warppool.data.ProbeCandidate>,
    activeYaml: String,
    onRefreshVpn: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onOneTapFlClash: () -> Unit,
    onSaveDownloads: () -> Unit,
    onShare: () -> Unit,
    onExportAmnezia: (io.github.warppool.data.ProbeCandidate) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = innerPadding.calculateTopPadding() + 8.dp,
            bottom = innerPadding.calculateBottomPadding() + 16.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (vpnActive) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Rounded.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Обнаружен активный VPN",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Text(
                                "Отключите VPN (FlClash / системный) перед сканированием, иначе будут измерены узлы внутри туннеля.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                        }
                        TextButton(onClick = onRefreshVpn) {
                            Text("Обновить")
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(statusText, style = MaterialTheme.typography.titleMedium)
                    if (scanRunning) {
                        if (total > 0) {
                            LinearProgressIndicator(
                                progress = { (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                        Text(
                            "Найдено рабочих: $okCount",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (!errorText.isNullOrBlank()) {
                        Text(
                            errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (!scanRunning) {
                            Button(onClick = onStartScan, modifier = Modifier.weight(1f)) {
                                Text("Запустить скан")
                            }
                        } else {
                            Button(
                                onClick = onStopScan,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("Остановить")
                            }
                        }
                    }
                }
            }
        }

        if (activeYaml.isNotBlank()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            if (picked.isNotEmpty()) "Конфиг готов (${picked.size} узлов)" else "Сохранённый конфиг",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Button(
                            onClick = onOneTapFlClash,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Rounded.OpenInNew, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("Импорт в FlClash")
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onSaveDownloads,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("В Загрузки")
                            }
                            if (picked.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = { onExportAmnezia(picked.first()) },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("AWG .conf")
                                }
                            }
                            IconButton(onClick = onShare) {
                                Icon(Icons.Rounded.Share, contentDescription = "Поделиться")
                            }
                        }
                    }
                }
            }
        }

        if (picked.isNotEmpty()) {
            item {
                Text(
                    "Выбранные узлы",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            items(picked) { item ->
                val ep = item.endpoint
                Card(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                "${ep.node} (${ep.seenAs}) · ${item.presetName}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Text(
                                ep.endpoint,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        val pingStr = ep.tunPingMs?.let { "${it.toInt()} ms" } ?: ep.pingMs?.let { "${it.toInt()} ms" } ?: "—"
                        val lossStr = ep.lossPct?.let { "${it.toInt()}%" } ?: "0%"
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                "$pingStr / $lossStr",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            TextButton(onClick = { onExportAmnezia(item) }) {
                                Text(".conf", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsTab(
    innerPadding: PaddingValues,
    settings: AppSettings,
    hasAccount: Boolean,
    onSaveSettings: (AppSettings) -> Unit,
    onImportAccount: (String) -> Unit,
    onCopyAccount: () -> Unit,
    onClearAccount: () -> Unit,
    isFetchingDomains: Boolean,
    onFetchDomains: (String) -> Unit,
    availablePresets: List<io.github.warppool.data.DomainListPreset>,
    isFetchingCatalog: Boolean,
    onRefreshCatalog: () -> Unit
) {
    var countStr by remember(settings) { mutableStateOf(settings.count.toString()) }
    var sampleStr by remember(settings) { mutableStateOf(settings.sample.toString()) }
    var mtuStr by remember(settings) { mutableStateOf(settings.mtu.toString()) }
    var timeoutStr by remember(settings) { mutableStateOf(settings.presetTimeoutSec.toString()) }
    var excludeCountry by remember(settings) { mutableStateOf(settings.excludeCountry) }
    var excludeNode by remember(settings) { mutableStateOf(settings.excludeNode) }
    var proxiesOnly by remember(settings) { mutableStateOf(settings.proxiesOnly) }
    var routeAiViaPersonal by remember(settings) { mutableStateOf(settings.routeAiViaPersonal) }
    var personalProxyYaml by remember(settings) { mutableStateOf(settings.personalProxyYaml) }
    var customDnsEnabled by remember(settings) { mutableStateOf(settings.customDnsEnabled) }
    var defaultDns by remember(settings) { mutableStateOf(settings.defaultDns) }
    var routeAiViaSmartDns by remember(settings) { mutableStateOf(settings.routeAiViaSmartDns) }
    var aiSmartDns by remember(settings) { mutableStateOf(settings.aiSmartDns) }
    var domainListUrl by remember(settings) { mutableStateOf(settings.domainListUrl) }
    var customAiDomains by remember(settings) { mutableStateOf(settings.customAiDomains) }
    var warpInWarpEnabled by remember(settings) { mutableStateOf(settings.warpInWarpEnabled) }
    var warpInWarpOuter by remember(settings) { mutableStateOf(settings.warpInWarpOuter) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }

    if (showImportDialog) {
        AlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = { Text("Импорт warpscout-account.json") },
            text = {
                OutlinedTextField(
                    value = importText,
                    onValueChange = { importText = it },
                    label = { Text("JSON аккаунта") },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onImportAccount(importText)
                    showImportDialog = false
                }) {
                    Text("Сохранить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showImportDialog = false }) {
                    Text("Отмена")
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = innerPadding.calculateTopPadding() + 8.dp,
            bottom = innerPadding.calculateBottomPadding() + 24.dp
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Параметры сканирования", style = MaterialTheme.typography.titleMedium)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = countStr,
                    onValueChange = { countStr = it },
                    label = { Text("Узлов (count)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = sampleStr,
                    onValueChange = { sampleStr = it },
                    label = { Text("Выборка (sample)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = mtuStr,
                    onValueChange = { mtuStr = it },
                    label = { Text("MTU") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = timeoutStr,
                    onValueChange = { timeoutStr = it },
                    label = { Text("Таймаут пресета (с)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = excludeCountry,
                    onValueChange = { excludeCountry = it },
                    label = { Text("Исключить страну") },
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = excludeNode,
                    onValueChange = { excludeNode = it },
                    label = { Text("Исключить узел") },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Только блок proxies:", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Без proxy-groups и rules (для Throne / ПК)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = proxiesOnly, onCheckedChange = { proxiesOnly = it })
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("WARP-in-WARP (-through)", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Двойной туннель через dialer-proxy в FlClash (обход RU/DME без Smart DNS, выше пинг)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = warpInWarpEnabled, onCheckedChange = { warpInWarpEnabled = it })
            }
        }
        if (warpInWarpEnabled) {
            item {
                OutlinedTextField(
                    value = warpInWarpOuter,
                    onValueChange = { warpInWarpOuter = it },
                    label = { Text("Внешний узел (ip:port, пусто = авто)") },
                    placeholder = { Text("162.159.192.1:2408") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        item {
            Spacer(Modifier.height(4.dp))
            Text("Личный прокси и AI-маршрутизация", style = MaterialTheme.typography.titleMedium)
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("AI-домены через личный прокси", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Встроенные правила DOMAIN-SUFFIX (ChatGPT, Claude, Gemini, Cursor и др.)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = routeAiViaPersonal, onCheckedChange = { routeAiViaPersonal = it })
            }
        }
        item {
            OutlinedTextField(
                value = personalProxyYaml,
                onValueChange = { personalProxyYaml = it },
                label = { Text("YAML-блок личного прокси (необязательно)") },
                placeholder = { Text("- name: \"Personal-Proxy\"\n  type: vless\n  server: ...") },
                minLines = 4,
                maxLines = 8,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Spacer(Modifier.height(4.dp))
            Text("Редактор DNS (в подписку)", style = MaterialTheme.typography.titleMedium)
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Добавить блок dns: в YAML", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        "Встроенный DNS с default-nameserver и nameserver",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = customDnsEnabled, onCheckedChange = { customDnsEnabled = it })
            }
        }
        if (customDnsEnabled) {
            item {
                OutlinedTextField(
                    value = defaultDns,
                    onValueChange = { defaultDns = it },
                    label = { Text("Основные DNS (через запятую или с новой строки)") },
                    placeholder = { Text("1.1.1.1\n8.8.8.8") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("AI-домены через Smart DNS (DIRECT)", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Пишет nameserver-policy и отправляет AI-домены в DIRECT (если не задан личный прокси)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = routeAiViaSmartDns, onCheckedChange = { routeAiViaSmartDns = it })
                }
            }
            if (routeAiViaSmartDns) {
                item {
                    OutlinedTextField(
                        value = aiSmartDns,
                        onValueChange = { aiSmartDns = it },
                        label = { Text("Smart DNS для AI (IP или https://.../dns-query)") },
                        placeholder = { Text("https://example.com/dns-query") },
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        item {
            Spacer(Modifier.height(4.dp))
            Text("Списки доменов для AI", style = MaterialTheme.typography.titleMedium)
        }
        item {
            val cachedCount = remember(settings.cachedRemoteDomains) {
                io.github.warppool.data.YamlBuilder.parseDomainList(settings.cachedRemoteDomains).size
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "Готовые списки (${availablePresets.size})",
                        style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        enabled = !isFetchingCatalog,
                        onClick = onRefreshCatalog
                    ) {
                        Text(if (isFetchingCatalog) "Загрузка..." else "Обновить каталог")
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    availablePresets.forEach { preset ->
                        val activeUrls = io.github.warppool.data.YamlBuilder.parseUrlList(domainListUrl)
                        val selected = activeUrls.contains(preset.url)
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val next = if (selected) activeUrls - preset.url else activeUrls + preset.url
                                domainListUrl = next.joinToString("\n")
                            },
                            label = { Text(preset.label) }
                        )
                    }
                }
                OutlinedTextField(
                    value = domainListUrl,
                    onValueChange = { domainListUrl = it },
                    label = { Text("URL списков (по одному на строку)") },
                    placeholder = { Text("https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Services/google_ai.lst") },
                    minLines = 2,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (cachedCount > 0) "Загружено: $cachedCount доменов (+ встроенные)"
                        else "Используется встроенный список (+ ваши)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(
                        enabled = !isFetchingDomains && domainListUrl.isNotBlank(),
                        onClick = { onFetchDomains(domainListUrl) }
                    ) {
                        Text(if (isFetchingDomains) "Загрузка..." else "Обновить списки")
                    }
                }
                OutlinedTextField(
                    value = customAiDomains,
                    onValueChange = { customAiDomains = it },
                    label = { Text("Свои домены (через запятую или с новой строки)") },
                    placeholder = { Text("my-ai.example.com\nchat.internal.org") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        item {
            Button(
                onClick = {
                    onSaveSettings(
                        settings.copy(
                            count = countStr.toIntOrNull()?.coerceIn(1, 50) ?: settings.count,
                            sample = sampleStr.toIntOrNull()?.coerceIn(1, 40) ?: settings.sample,
                            mtu = mtuStr.toIntOrNull()?.coerceIn(1200, 1420) ?: settings.mtu,
                            presetTimeoutSec = timeoutStr.toIntOrNull()?.coerceIn(15, 180) ?: settings.presetTimeoutSec,
                            excludeCountry = excludeCountry.trim(),
                            excludeNode = excludeNode.trim(),
                            proxiesOnly = proxiesOnly,
                            routeAiViaPersonal = routeAiViaPersonal,
                            personalProxyYaml = personalProxyYaml,
                            customDnsEnabled = customDnsEnabled,
                            defaultDns = defaultDns.trim(),
                            routeAiViaSmartDns = routeAiViaSmartDns,
                            aiSmartDns = aiSmartDns.trim(),
                            domainListUrl = domainListUrl.trim(),
                            customAiDomains = customAiDomains.trim(),
                            warpInWarpEnabled = warpInWarpEnabled,
                            warpInWarpOuter = warpInWarpOuter.trim()
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Сохранить настройки")
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Аккаунт WARP (Tink AES256-GCM)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        if (hasAccount) "Статус: сохранён в зашифрованном хранилище"
                        else "Статус: не создан (зарегистрируется автоматически)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            importText = ""
                            showImportDialog = true
                        }) {
                            Text("Импорт JSON")
                        }
                        if (hasAccount) {
                            OutlinedButton(onClick = onCopyAccount) {
                                Text("Копировать")
                            }
                            TextButton(onClick = onClearAccount) {
                                Text("Сбросить")
                            }
                        }
                    }
                }
            }
        }
    }
}
