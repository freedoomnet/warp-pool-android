package io.github.warppool.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

data class DomainListPreset(
    val id: String,
    val label: String,
    val url: String
)

@Serializable
private data class GitHubContentItem(
    val name: String = "",
    val type: String = "",
    @SerialName("download_url") val downloadUrl: String? = null
)

@Serializable
data class WarpscoutEndpoint(
    val endpoint: String = "",
    val ip: String = "",
    val port: Int = 0,
    val node: String? = "UNK",
    @SerialName("seen_as") val seenAs: String? = "XX",
    @SerialName("tun_ping_ms") val tunPingMs: Double? = null,
    @SerialName("ping_ms") val pingMs: Double? = null,
    @SerialName("loss_pct") val lossPct: Double? = null,
    val torn: Boolean = false
)

@Serializable
data class WarpscoutResult(
    val working: List<WarpscoutEndpoint> = emptyList()
)

@Serializable
data class StreamEvent(
    val event: String = "",
    val phase: String? = null,
    val done: Int? = null,
    val total: Int? = null,
    val endpoint: WarpscoutEndpoint? = null,
    val error: String? = null,
    val result: WarpscoutResult? = null
)

data class ProbeCandidate(
    val presetName: String,
    val endpoint: WarpscoutEndpoint,
    val mihomoTemplate: String
)

data class ScanProgressState(
    val presetLabel: String = "",
    val phase: String = "init",
    val done: Int = 0,
    val total: Int = 0,
    val okCount: Int = 0,
    val lastError: String? = null
)

object YamlBuilder {
    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    val AI_DOMAIN_SUFFIXES = listOf(
        "openai.com",
        "chatgpt.com",
        "oaistatic.com",
        "oaiusercontent.com",
        "anthropic.com",
        "claude.ai",
        "claudeusercontent.com",
        "gemini.google.com",
        "aistudio.google.com",
        "generativelanguage.googleapis.com",
        "alkalimakersuite-pa.clients6.google.com",
        "notebooklm.google.com",
        "jules.google.com",
        "openrouter.ai",
        "perplexity.ai",
        "cursor.sh",
        "cursor.com",
        "copilot.microsoft.com",
        "githubcopilot.com",
        "grok.com",
        "x.ai",
        "api.nvidia.com",
        "nvcf.nvidia.com",
        "clerk.accounts.dev",
        "elevenlabs.io",
        "midjourney.com",
        "huggingface.co"
    )

    val BUILTIN_DOMAIN_PRESETS = listOf(
        DomainListPreset(
            id = "google_ai",
            label = "Google AI (itdoginfo)",
            url = "https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Services/google_ai.lst"
        ),
        DomainListPreset(
            id = "geoblock",
            label = "GeoBlock (itdoginfo)",
            url = "https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Categories/geoblock.lst"
        ),
        DomainListPreset(
            id = "discord",
            label = "Discord (itdoginfo)",
            url = "https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Services/discord.lst"
        ),
        DomainListPreset(
            id = "hodca",
            label = "HODCA (itdoginfo)",
            url = "https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Categories/hodca.lst"
        ),
        DomainListPreset(
            id = "russia_inside",
            label = "Russia Inside (itdoginfo)",
            url = "https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Russia/inside-raw.lst"
        )
    )

    fun parseUrlList(raw: String): List<String> =
        raw.split(Regex("[,;\r\n]+"))
            .map { it.trim() }
            .filter { it.startsWith("https://") || it.startsWith("http://") }
            .distinct()

    fun parseGitHubContentsCatalog(jsonArray: String, groupLabel: String): List<DomainListPreset> {
        val items = runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(GitHubContentItem.serializer()), jsonArray)
        }.getOrDefault(emptyList())
        return items
            .filter { it.type == "file" && it.name.endsWith(".lst") && !it.downloadUrl.isNullOrBlank() }
            .map { item ->
                val base = item.name.removeSuffix(".lst")
                DomainListPreset(
                    id = "${groupLabel.lowercase()}_$base",
                    label = "$base ($groupLabel)",
                    url = item.downloadUrl!!
                )
            }
            .sortedBy { it.label.lowercase() }
    }

    fun parseDnsList(raw: String): List<String> =
        raw.split(Regex("[,;\\r\\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    /**
     * Parses plain-text (.lst/.txt), Clash/Mihomo YAML payload, or DOMAIN-SUFFIX lines into clean domain suffixes.
     */
    fun parseDomainList(raw: String): List<String> =
        raw.lineSequence()
            .map { it.substringBefore("#").trim() }
            .flatMap { line ->
                when {
                    line.isEmpty() || line.equals("payload:", ignoreCase = true) -> emptySequence()
                    else -> line.split(",").let { parts ->
                        if (parts.size >= 2 && parts[0].trim().startsWith("DOMAIN", ignoreCase = true)) {
                            sequenceOf(parts[1])
                        } else {
                            line.split(Regex("[\\s,;]+")).asSequence()
                        }
                    }
                }
            }
            .map { token ->
                token.trim()
                    .removePrefix("-")
                    .trim()
                    .trim('"', '\'')
                    .removePrefix("+.")
                    .removePrefix("*.")
                    .removePrefix(".")
                    .lowercase()
            }
            .filter { it.contains('.') && !it.contains('/') && !it.contains(' ') && it.matches(Regex("^[a-z0-9.-]+$")) }
            .distinct()
            .toList()

    fun resolveAiDomains(cachedRemoteDomains: String = "", customAiDomains: String = ""): List<String> {
        val merged = linkedSetOf<String>()
        merged.addAll(AI_DOMAIN_SUFFIXES)
        merged.addAll(parseDomainList(cachedRemoteDomains))
        merged.addAll(parseDomainList(customAiDomains))
        return merged.toList()
    }

    fun parseStreamLine(line: String, current: ScanProgressState): Pair<ScanProgressState, WarpscoutResult?> {
        val trimmed = line.trim()
        if (!trimmed.startsWith("{")) return current to null
        val ev = runCatching { json.decodeFromString(StreamEvent.serializer(), trimmed) }.getOrNull()
            ?: return current to null
        return when (ev.event) {
            "progress" -> current.copy(
                phase = ev.phase ?: current.phase,
                done = ev.done ?: current.done,
                total = ev.total ?: current.total
            ) to null
            "endpoint" -> {
                val ep = ev.endpoint
                val inc = if (ep != null && !ep.torn) 1 else 0
                current.copy(okCount = current.okCount + inc) to null
            }
            "error" -> current.copy(lastError = ev.error ?: current.lastError) to null
            "done" -> current to ev.result
            else -> current to null
        }
    }

    fun parseFindJunkFlags(output: String): List<String> {
        val flags = mutableListOf<String>()
        for (flagName in listOf("-jc", "-jmin", "-jmax")) {
            val m = Regex("""$flagName\s+(\d+)""").find(output)
            if (m != null) {
                flags.add(flagName)
                flags.add(m.groupValues[1])
            }
        }
        val i1Match = Regex("""-i1\s+(?:"([^"]+)"|'([^']+)'|(\S+))""").find(output)
        if (i1Match != null) {
            val valStr = i1Match.groupValues.drop(1).firstOrNull { it.isNotEmpty() }
            if (!valStr.isNullOrBlank()) {
                flags.add("-i1")
                flags.add(valStr)
            }
        }
        return if (flags.contains("-jc") || flags.contains("-jmin") || flags.contains("-jmax") || flags.contains("-i1")) {
            flags
        } else {
            emptyList()
        }
    }

    fun pickDiverse(candidates: List<Pair<String, Pair<WarpscoutResult, String>>>, count: Int): List<ProbeCandidate> {
        val pool = candidates.flatMap { (preset, pair) ->
            val (res, tpl) = pair
            if (tpl.isBlank()) emptyList()
            else res.working.map { ep -> ProbeCandidate(preset, ep, tpl) }
        }.sortedWith(
            compareBy<ProbeCandidate>(
                { it.endpoint.lossPct ?: 999.0 },
                { it.endpoint.tunPingMs ?: 9999.0 },
                { it.endpoint.pingMs ?: 9999.0 }
            )
        )

        val buckets = linkedMapOf<String, MutableList<ProbeCandidate>>()
        val seen = hashSetOf<String>()
        for (item in pool) {
            val addr = item.endpoint.endpoint
            if (addr.isNotBlank() && seen.add(addr)) {
                val node = item.endpoint.node.orEmpty().ifBlank { "UNK" }
                buckets.getOrPut(node) { mutableListOf() }.add(item)
            }
        }

        val picked = mutableListOf<ProbeCandidate>()
        while (picked.size < count && buckets.values.any { it.isNotEmpty() }) {
            for (list in buckets.values) {
                if (list.isNotEmpty()) {
                    picked.add(list.removeAt(0))
                    if (picked.size >= count) break
                }
            }
        }
        return picked
    }

    fun splitMihomoProxies(template: String): List<String> {
        val body = template.trim().replace(Regex("(?m)^proxies:[ \t]*\r?\n"), "")
        val starts = Regex("(?m)^[ \t]*-\\s+name:").findAll(body).map { it.range.first }.toList()
        if (starts.size <= 1) return if (body.isBlank()) emptyList() else listOf(body)
        return starts.mapIndexed { i, start ->
            val end = if (i + 1 < starts.size) starts[i + 1] else body.length
            body.substring(start, end).trimEnd()
        }
    }

    fun renderMihomoEntry(
        template: String,
        name: String,
        ip: String,
        port: Int,
        mtu: Int = 1280,
        dialerProxy: String? = null
    ): String {
        val sourceLines = template
            .replace(Regex("(?m)^proxies:[ \\t]*\\r?\\n"), "")
            .lines()
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isBlank() }
        val baseIndent = sourceLines
            .filter { it.isNotBlank() }
            .minOfOrNull { line -> line.takeWhile { it == ' ' || it == '\t' }.length } ?: 0
        var body = sourceLines.joinToString("\n") { line ->
            if (line.isBlank()) "" else line.drop(baseIndent)
        }
        body = body.replaceFirst(Regex("(?m)^(\\s*-\\s+name:\\s*).*$"), "$1\"$name\"")
        body = body.replaceFirst(Regex("(?m)^(\\s*(?:-\\s+)?server:\\s*).*$"), "$1$ip")
        body = body.replaceFirst(Regex("(?m)^(\\s*port:\\s*).*$"), "$1$port")
        if (dialerProxy != null) {
            body = body.replaceFirst(Regex("(?m)^(\\s*dialer-proxy:\\s*).*$"), "$1\"$dialerProxy\"")
        }
        if (body.contains("type: wireguard") && !Regex("(?m)^\\s*mtu:\\s*").containsMatchIn(body)) {
            body = body.replaceFirst(Regex("(?m)^(\\s*)(ip:\\s*.*)$"), "$1$2\n$1mtu: $mtu")
        }
        return body.lines().joinToString("\n") { if (it.isBlank()) it else "  $it" }
    }

    fun normalizePersonalProxy(rawYaml: String): Pair<String, String>? {
        val trimmed = rawYaml.trim()
        if (trimmed.isBlank()) return null
        val cleaned = trimmed.replace(Regex("(?m)^proxies:[ \\t]*\\r?\\n"), "")
        val nameMatch = Regex("(?m)^\\s*-\\s+name:\\s*[\"']?([^\"'\\r\\n]+)[\"']?").find(cleaned)
            ?: return null
        if (!Regex("(?m)^\\s*type:\\s*\\S+").containsMatchIn(cleaned)) return null
        val name = nameMatch.groupValues[1].trim()
        val indented = if (cleaned.startsWith("  -")) cleaned else cleaned.lines().joinToString("\n") {
            if (it.isBlank()) it else "  $it"
        }
        return name to indented
    }

    private fun extractYamlValue(text: String, key: String): String? =
        Regex("""(?m)^\s*(?:-\s+)?${Regex.escape(key)}:\s*(.+?)\s*$""")
            .find(text)
            ?.groupValues?.get(1)
            ?.trim()
            ?.trim('"', '\'')
            ?.takeIf { it.isNotEmpty() }

    /**
     * Converts a single WARP ProbeCandidate (Mihomo YAML template from warpscout) into an AmneziaWG .conf profile.
     */
    fun buildAmneziaConf(candidate: ProbeCandidate, mtu: Int = 1280, dnsRaw: String = "1.1.1.1, 8.8.8.8"): String {
        val tpl = candidate.mihomoTemplate
        val ep = candidate.endpoint
        val ip = ep.ip.ifBlank { ep.endpoint.substringBeforeLast(":").trim('[', ']') }
        val port = if (ep.port > 0) ep.port else ep.endpoint.substringAfterLast(":").toIntOrNull() ?: 2408
        val endpointHost = if (ip.contains(":")) "[$ip]:$port" else "$ip:$port"

        val privateKey = extractYamlValue(tpl, "private-key").orEmpty()
        val publicKey = extractYamlValue(tpl, "public-key").orEmpty()
        val addrV4 = extractYamlValue(tpl, "ip") ?: "172.16.0.2"
        val addrV6 = extractYamlValue(tpl, "ipv6")
        val keepalive = extractYamlValue(tpl, "persistent-keepalive") ?: "25"
        val addressLine = buildList {
            add(if (addrV4.contains('/')) addrV4 else "$addrV4/32")
            if (!addrV6.isNullOrBlank()) add(if (addrV6.contains('/')) addrV6 else "$addrV6/128")
        }.joinToString(", ")

        val dnsIps = parseDnsList(dnsRaw).filter { !it.startsWith("http://") && !it.startsWith("https://") && !it.startsWith("tls://") }
        val dnsLine = dnsIps.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }.joinToString(", ")

        val awgMap = listOf(
            "jc" to "Jc",
            "jmin" to "Jmin",
            "jmax" to "Jmax",
            "s1" to "S1",
            "s2" to "S2",
            "s3" to "S3",
            "s4" to "S4",
            "h1" to "H1",
            "h2" to "H2",
            "h3" to "H3",
            "h4" to "H4",
            "i1" to "I1",
            "i2" to "I2",
            "i3" to "I3",
            "i4" to "I4",
            "i5" to "I5",
            "content-padding-addition" to "ContentPaddingAddition",
            "random-trailers" to "RandomTrailers"
        )

        val sb = StringBuilder()
        sb.append("[Interface]\n")
        sb.append("PrivateKey = ").append(privateKey).append('\n')
        sb.append("Address = ").append(addressLine).append('\n')
        sb.append("DNS = ").append(dnsLine).append('\n')
        sb.append("MTU = ").append(mtu).append('\n')
        for ((yamlKey, confKey) in awgMap) {
            val v = extractYamlValue(tpl, yamlKey)
            if (!v.isNullOrBlank()) {
                sb.append(confKey).append(" = ").append(v).append('\n')
            }
        }
        sb.append("\n[Peer]\n")
        sb.append("PublicKey = ").append(publicKey).append('\n')
        sb.append("AllowedIPs = 0.0.0.0/0, ::/0\n")
        sb.append("Endpoint = ").append(endpointHost).append('\n')
        sb.append("PersistentKeepalive = ").append(keepalive).append('\n')
        return sb.toString()
    }

    fun buildYaml(
        picked: List<ProbeCandidate>,
        mtu: Int = 1280,
        proxiesOnly: Boolean = false,
        personalProxyYaml: String = "",
        routeAiViaPersonal: Boolean = true,
        customDnsEnabled: Boolean = false,
        defaultDns: String = "",
        routeAiViaSmartDns: Boolean = false,
        aiSmartDns: String = "",
        cachedRemoteDomains: String = "",
        customAiDomains: String = ""
    ): String {
        val entries = mutableListOf<String>()
        val warpNames = mutableListOf<String>()

        val personal = if (!proxiesOnly) normalizePersonalProxy(personalProxyYaml) else null
        if (personal != null) {
            entries.add(personal.second)
        }

        val addedOuters = linkedMapOf<String, String>()
        picked.forEachIndexed { idx, item ->
            val ep = item.endpoint
            val node = ep.node.orEmpty().ifBlank { "UNK" }
            val seen = ep.seenAs.orEmpty().ifBlank { "XX" }
            val ip = ep.ip.ifBlank { ep.endpoint.substringBeforeLast(":").trim('[', ']') }
            val port = if (ep.port > 0) ep.port else ep.endpoint.substringAfterLast(":").toIntOrNull() ?: 2408
            val tag = "%02d_%s_%s_%s_%s_%d".format(idx + 1, node, seen, item.presetName, ip, port)
            val blocks = splitMihomoProxies(item.mihomoTemplate)
            if (blocks.size >= 2 && blocks.any { it.contains("dialer-proxy:") }) {
                val innerBlock = blocks.first { it.contains("dialer-proxy:") }
                val outerBlock = blocks.first { it !== innerBlock }
                val outerIp = extractYamlValue(outerBlock, "server") ?: "outer"
                val outerPort = extractYamlValue(outerBlock, "port")?.toIntOrNull() ?: 2408
                val outerKey = "${item.presetName}_${outerIp}_$outerPort"
                val outerTag = addedOuters.getOrPut(outerKey) {
                    val name = "outer_${item.presetName}_${outerIp}_$outerPort"
                    entries.add(renderMihomoEntry(outerBlock, name, outerIp, outerPort, mtu))
                    name
                }
                warpNames.add(tag)
                entries.add(renderMihomoEntry(innerBlock, tag, ip, port, mtu, dialerProxy = outerTag))
            } else {
                warpNames.add(tag)
                entries.add(renderMihomoEntry(item.mihomoTemplate, tag, ip, port, mtu))
            }
        }

        val aiDomains = resolveAiDomains(cachedRemoteDomains, customAiDomains)
        val usePersonalForAi = personal != null && routeAiViaPersonal
        val smartDnsServers = if (customDnsEnabled && routeAiViaSmartDns && !usePersonalForAi) {
            parseDnsList(aiSmartDns)
        } else emptyList()
        val defaultDnsServers = if (customDnsEnabled) {
            parseDnsList(defaultDns)
        } else emptyList()

        val sb = StringBuilder()
        if (!proxiesOnly && customDnsEnabled && (defaultDnsServers.isNotEmpty() || smartDnsServers.isNotEmpty())) {
            sb.append("dns:\n")
            sb.append("  enable: true\n")
            sb.append("  enhanced-mode: fake-ip\n")
            sb.append("  default-nameserver:\n")
            sb.append("    - \"77.88.8.8\"\n")
            sb.append("    - \"1.1.1.1\"\n")
            if (defaultDnsServers.isNotEmpty()) {
                sb.append("  nameserver:\n")
                defaultDnsServers.forEach { sb.append("    - \"$it\"\n") }
            }
            if (smartDnsServers.isNotEmpty()) {
                val formatted = smartDnsServers.joinToString(", ") { "\"$it\"" }
                sb.append("  nameserver-policy:\n")
                aiDomains.forEach { domain ->
                    sb.append("    \"+.$domain\": [$formatted]\n")
                }
            }
            sb.append("\n")
        }

        sb.append("proxies:\n")
        entries.forEach { sb.append(it).append('\n') }

        if (proxiesOnly || warpNames.isEmpty()) {
            return sb.toString()
        }

        sb.append("\nproxy-groups:\n")
        sb.append("  - name: \"WARP-Select\"\n    type: select\n    proxies:\n      - \"WARP-Auto\"\n")
        warpNames.forEach { sb.append("      - \"$it\"\n") }
        sb.append("  - name: \"WARP-Auto\"\n    type: url-test\n")
        sb.append("    url: \"https://www.gstatic.com/generate_204\"\n    interval: 300\n    tolerance: 150\n    proxies:\n")
        warpNames.forEach { sb.append("      - \"$it\"\n") }

        sb.append("\nrules:\n")
        if (usePersonalForAi) {
            aiDomains.forEach { domain ->
                sb.append("  - DOMAIN-SUFFIX,$domain,${personal!!.first}\n")
            }
        } else if (smartDnsServers.isNotEmpty()) {
            aiDomains.forEach { domain ->
                sb.append("  - DOMAIN-SUFFIX,$domain,DIRECT\n")
            }
        }
        sb.append("  - DOMAIN-SUFFIX,ru,DIRECT\n")
        sb.append("  - GEOIP,RU,DIRECT,no-resolve\n")
        sb.append("  - MATCH,WARP-Select\n")
        return sb.toString()
    }
}
