package io.github.warppool.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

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

    fun renderMihomoEntry(template: String, name: String, ip: String, port: Int, mtu: Int = 1280): String {
        var body = template.trim().replace(Regex("(?m)^proxies:[ \\t]*\\r?\\n"), "")
        body = body.replaceFirst(Regex("(?m)^(\\s*-\\s+name:\\s*).*$"), "$1\"$name\"")
        body = body.replaceFirst(Regex("(?m)^(\\s*(?:-\\s+)?server:\\s*).*$"), "$1$ip")
        body = body.replaceFirst(Regex("(?m)^(\\s*port:\\s*).*$"), "$1$port")
        if (body.contains("type: wireguard") && !Regex("(?m)^\\s*mtu:\\s*").containsMatchIn(body)) {
            body = body.replaceFirst(Regex("(?m)^(\\s*)(ip:\\s*.*)$"), "$1$2\n$1mtu: $mtu")
        }
        // Indent top-level item properly under `proxies:` if missing
        if (!body.startsWith("  ")) {
            body = body.lines().joinToString("\n") { if (it.isBlank()) it else "  $it" }
        }
        return body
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

    fun buildYaml(
        picked: List<ProbeCandidate>,
        mtu: Int = 1280,
        proxiesOnly: Boolean = false,
        personalProxyYaml: String = "",
        routeAiViaPersonal: Boolean = true
    ): String {
        val entries = mutableListOf<String>()
        val warpNames = mutableListOf<String>()

        val personal = if (!proxiesOnly) normalizePersonalProxy(personalProxyYaml) else null
        if (personal != null) {
            entries.add(personal.second)
        }

        picked.forEachIndexed { idx, item ->
            val ep = item.endpoint
            val node = ep.node.orEmpty().ifBlank { "UNK" }
            val seen = ep.seenAs.orEmpty().ifBlank { "XX" }
            val ip = ep.ip.ifBlank { ep.endpoint.substringBeforeLast(":").trim('[', ']') }
            val port = if (ep.port > 0) ep.port else ep.endpoint.substringAfterLast(":").toIntOrNull() ?: 2408
            val tag = "%02d_%s_%s_%s_%s_%d".format(idx + 1, node, seen, item.presetName, ip, port)
            warpNames.add(tag)
            entries.add(renderMihomoEntry(item.mihomoTemplate, tag, ip, port, mtu))
        }

        val sb = StringBuilder()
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
        if (personal != null && routeAiViaPersonal) {
            AI_DOMAIN_SUFFIXES.forEach { domain ->
                sb.append("  - DOMAIN-SUFFIX,$domain,${personal.first}\n")
            }
        }
        sb.append("  - DOMAIN-SUFFIX,ru,DIRECT\n")
        sb.append("  - GEOIP,RU,DIRECT,no-resolve\n")
        sb.append("  - MATCH,WARP-Select\n")
        return sb.toString()
    }
}
