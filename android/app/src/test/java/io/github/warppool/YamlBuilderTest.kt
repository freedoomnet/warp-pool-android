package io.github.warppool

import io.github.warppool.data.ProbeCandidate
import io.github.warppool.data.ScanProgressState
import io.github.warppool.data.WarpscoutEndpoint
import io.github.warppool.data.WarpscoutResult
import io.github.warppool.data.YamlBuilder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YamlBuilderTest {

    // Matches warpscout v0.19.0 renderMihomoConf output with nested peers:
    private val sampleTemplate = """
        proxies:
          - name: "WARP-AWG31"
            type: wireguard
            ip: 172.16.0.2
            private-key: "TEST_PRIVATE_KEY"
            udp: true
            mtu: 1280
            peers:
              - server: 162.159.192.1
                port: 2408
                public-key: "TEST_PUBLIC_KEY"
                persistent-keepalive: 25
            amnezia-wg-option:
              version: 3
              jc: 4
              jmin: 40
              jmax: 70
              i1: "<b 0xc6><r 23>"
              content-padding-addition: 16-128
              random-trailers: true
    """.trimIndent()

    @Test
    fun parseDomainList_handlesPlainTextYamlAndRuleLines() {
        val raw = """
            # comment line
            payload:
              - '+.example.ai'
              - DOMAIN-SUFFIX,chat.test.org,DIRECT
            custom.dev, api.custom.dev
            OPENAI.COM
        """.trimIndent()
        val parsed = YamlBuilder.parseDomainList(raw)
        assertEquals(
            listOf("example.ai", "chat.test.org", "custom.dev", "api.custom.dev", "openai.com"),
            parsed
        )
    }

    @Test
    fun buildAmneziaConf_rendersValidSingleProfileWithAwgParamsAndDns() {
        val candidate = ProbeCandidate(
            presetName = "quic",
            endpoint = WarpscoutEndpoint("162.159.195.10:500", "162.159.195.10", 500, "AMS", "NL", tunPingMs = 40.0, lossPct = 0.0),
            mihomoTemplate = sampleTemplate
        )
        val conf = YamlBuilder.buildAmneziaConf(candidate, mtu = 1280, dnsRaw = "https://doh.example/dns-query\n9.9.9.9\n1.1.1.1")
        assertTrue(conf.contains("[Interface]"))
        assertTrue(conf.contains("PrivateKey = TEST_PRIVATE_KEY"))
        assertTrue(conf.contains("Address = 172.16.0.2/32"))
        assertTrue(conf.contains("DNS = 9.9.9.9, 1.1.1.1"))
        assertTrue(conf.contains("MTU = 1280"))
        assertTrue(conf.contains("Jc = 4"))
        assertTrue(conf.contains("Jmin = 40"))
        assertTrue(conf.contains("Jmax = 70"))
        assertTrue(conf.contains("I1 = <b 0xc6><r 23>"))
        assertTrue(conf.contains("ContentPaddingAddition = 16-128"))
        assertTrue(conf.contains("RandomTrailers = true"))
        assertTrue(conf.contains("[Peer]"))
        assertTrue(conf.contains("PublicKey = TEST_PUBLIC_KEY"))
        assertTrue(conf.contains("Endpoint = 162.159.195.10:500"))
        assertTrue(conf.contains("AllowedIPs = 0.0.0.0/0, ::/0"))
    }

    @Test
    fun parseStreamLine_handlesRealFloatPingFromV019() {
        val init = ScanProgressState(presetLabel = "AWG 3.1 (quic)")
        val realEndpointLine = """{"event":"endpoint","endpoint":{"endpoint":"8.39.204.34:2408","ip":"8.39.204.34","port":2408,"seen_as":"RU","node":"FRA","node_city":"Frankfurt-am-Main","node_country":"DE","ping_ms":48.859,"tun_ping_ms":null,"loss_pct":null,"speed_mbps":null,"measured":false,"torn":false}}"""
        val (p1, _) = YamlBuilder.parseStreamLine(realEndpointLine, init)
        assertEquals(1, p1.okCount)

        val realDoneLine = """{"event":"done","result":{"working":[{"endpoint":"8.39.204.34:2408","ip":"8.39.204.34","port":2408,"seen_as":"RU","node":"FRA","ping_ms":48.859,"tun_ping_ms":20.824,"loss_pct":0.0}]}}"""
        val (_, res) = YamlBuilder.parseStreamLine(realDoneLine, p1)
        assertNotNull(res)
        assertEquals(1, res!!.working.size)
        assertEquals(48.859, res.working[0].pingMs!!, 0.001)
        assertEquals(20.824, res.working[0].tunPingMs!!, 0.001)
    }

    @Test
    fun parseStreamLine_handlesNullNodeAndErrorEvent() {
        val init = ScanProgressState(presetLabel = "AWG 3.1 (quic)")
        val (p1, r1) = YamlBuilder.parseStreamLine(
            """{"event":"progress","phase":"tunnels","done":3,"total":12}""",
            init
        )
        assertEquals("tunnels", p1.phase)
        assertEquals(3, p1.done)
        assertEquals(12, p1.total)
        assertEquals(null, r1)

        val (p2, _) = YamlBuilder.parseStreamLine(
            """{"event":"endpoint","endpoint":{"endpoint":"162.159.192.1:2408","node":null,"seen_as":null,"torn":false}}""",
            p1
        )
        assertEquals(1, p2.okCount)

        val (pErr, _) = YamlBuilder.parseStreamLine(
            """{"event":"error","error":"network unreachable"}""",
            p2
        )
        assertEquals("network unreachable", pErr.lastError)

        val (_, r3) = YamlBuilder.parseStreamLine(
            """{"event":"done","result":{"working":[{"endpoint":"162.159.192.1:2408","ip":"162.159.192.1","port":2408,"node":null,"seen_as":null,"tun_ping_ms":42.5,"loss_pct":0.0}]}}""",
            pErr
        )
        assertNotNull(r3)
        assertEquals(1, r3!!.working.size)
    }

    @Test
    fun parseFindJunkFlags_extractsFlagsAndRejectsEmpty() {
        val out = "./warpscout scan -proto awg -jc 6 -jmin 27 -jmax 74 -i1 \"<b 0xc6><r 23>\""
        assertEquals(
            listOf("-jc", "6", "-jmin", "27", "-jmax", "74", "-i1", "<b 0xc6><r 23>"),
            YamlBuilder.parseFindJunkFlags(out)
        )
        assertTrue(YamlBuilder.parseFindJunkFlags("Stopped before any junk set finished").isEmpty())
    }

    @Test
    fun pickDiverse_balancesNodesAndDeduplicates() {
        val res = WarpscoutResult(
            working = listOf(
                WarpscoutEndpoint("1.1.1.1:2408", "1.1.1.1", 2408, "FRA", "DE", tunPingMs = 30.0, lossPct = 0.0),
                WarpscoutEndpoint("1.1.1.2:2408", "1.1.1.2", 2408, "FRA", "DE", tunPingMs = 35.0, lossPct = 0.0),
                WarpscoutEndpoint("1.1.1.1:2408", "1.1.1.1", 2408, "FRA", "DE", tunPingMs = 30.0, lossPct = 0.0),
                WarpscoutEndpoint("2.2.2.2:500", "2.2.2.2", 500, "AMS", "NL", tunPingMs = 50.0, lossPct = 0.0)
            )
        )
        val picked = YamlBuilder.pickDiverse(listOf("quic" to (res to sampleTemplate)), count = 3)
        assertEquals(3, picked.size)
        assertEquals("FRA", picked[0].endpoint.node)
        assertEquals("AMS", picked[1].endpoint.node)
        assertEquals("FRA", picked[2].endpoint.node)
    }

    @Test
    fun buildYaml_replacesNestedPeerServerPortAndIncludesAiRules() {
        val candidate = ProbeCandidate(
            presetName = "quic",
            endpoint = WarpscoutEndpoint("162.159.195.10:500", "162.159.195.10", 500, "AMS", "NL", tunPingMs = 40.0, lossPct = 0.0),
            mihomoTemplate = sampleTemplate
        )
        val personal = """
            - name: "My-VLESS"
              type: vless
              server: example.com
              port: 443
        """.trimIndent()

        val yaml = YamlBuilder.buildYaml(
            picked = listOf(candidate),
            mtu = 1280,
            proxiesOnly = false,
            personalProxyYaml = personal,
            routeAiViaPersonal = true,
            customDnsEnabled = true,
            defaultDns = "1.1.1.1",
            routeAiViaSmartDns = true,
            aiSmartDns = "https://dns.example/dns-query"
        )
        assertTrue(yaml.contains("name: \"My-VLESS\""))
        assertTrue(yaml.contains("- server: 162.159.195.10"))
        assertTrue(yaml.contains("port: 500"))
        assertTrue(yaml.contains("mtu: 1280"))
        assertTrue(yaml.contains("type: url-test"))
        assertTrue(yaml.contains("DOMAIN-SUFFIX,openai.com,My-VLESS"))
        assertFalse(yaml.contains("DOMAIN-SUFFIX,openai.com,DIRECT"))
        assertFalse(yaml.contains("nameserver-policy:"))
        assertTrue(yaml.contains("dns:\n"))
        assertTrue(yaml.contains("- \"1.1.1.1\""))
        assertTrue(yaml.contains("MATCH,WARP-Select"))
        assertFalse(yaml.contains("GEOSITE,"))
    }

    @Test
    fun buildYaml_smartDnsMergesRemoteAndCustomDomains() {
        val candidate = ProbeCandidate(
            presetName = "quic",
            endpoint = WarpscoutEndpoint("162.159.195.10:500", "162.159.195.10", 500, "AMS", "NL", tunPingMs = 40.0, lossPct = 0.0),
            mihomoTemplate = sampleTemplate
        )
        val yaml = YamlBuilder.buildYaml(
            picked = listOf(candidate),
            customDnsEnabled = true,
            defaultDns = "1.1.1.1\n8.8.8.8",
            routeAiViaSmartDns = true,
            aiSmartDns = "https://smart.example/dns-query, 9.9.9.9",
            cachedRemoteDomains = "remote-ai.example",
            customAiDomains = "my-custom.ai"
        )
        assertTrue(yaml.contains("dns:\n"))
        assertTrue(yaml.contains("enhanced-mode: fake-ip"))
        assertTrue(yaml.contains("nameserver-policy:"))
        assertTrue(yaml.contains("\"+.openai.com\": [\"https://smart.example/dns-query\", \"9.9.9.9\"]"))
        assertTrue(yaml.contains("\"+.remote-ai.example\": [\"https://smart.example/dns-query\", \"9.9.9.9\"]"))
        assertTrue(yaml.contains("\"+.my-custom.ai\": [\"https://smart.example/dns-query\", \"9.9.9.9\"]"))
        assertTrue(yaml.contains("DOMAIN-SUFFIX,remote-ai.example,DIRECT"))
        assertTrue(yaml.contains("DOMAIN-SUFFIX,my-custom.ai,DIRECT"))
    }

    @Test
    fun buildYaml_proxiesOnlyOmitsGroupsAndRules() {
        val candidate = ProbeCandidate(
            presetName = "stun",
            endpoint = WarpscoutEndpoint("162.159.195.11:500", "162.159.195.11", 500, null, null, tunPingMs = 25.0, lossPct = 0.0),
            mihomoTemplate = sampleTemplate
        )
        val yaml = YamlBuilder.buildYaml(picked = listOf(candidate), proxiesOnly = true, customDnsEnabled = true, defaultDns = "1.1.1.1")
        assertTrue(yaml.startsWith("proxies:\n"))
        assertFalse(yaml.contains("dns:"))
        assertTrue(yaml.contains("01_UNK_XX_stun_162.159.195.11_500"))
        assertFalse(yaml.contains("proxy-groups:"))
        assertFalse(yaml.contains("rules:"))
    }

    @Test
    fun parseUrlList_handlesMultipleUrlsAndDeduplicates() {
        val raw = """
            https://example.com/a.lst
            https://example.com/b.lst, https://example.com/a.lst
            invalid-url
            http://example.org/c.txt
        """.trimIndent()
        assertEquals(
            listOf("https://example.com/a.lst", "https://example.com/b.lst", "http://example.org/c.txt"),
            YamlBuilder.parseUrlList(raw)
        )
    }

    @Test
    fun parseGitHubContentsCatalog_filtersLstFiles() {
        val jsonArr = """
            [
              {"name":"google_ai.lst","type":"file","download_url":"https://raw.githubusercontent.com/itdoginfo/allow-domains/main/Services/google_ai.lst"},
              {"name":"README.md","type":"file","download_url":"https://raw.githubusercontent.com/itdoginfo/allow-domains/main/README.md"},
              {"name":"subdir","type":"dir","download_url":null}
            ]
        """.trimIndent()
        val res = YamlBuilder.parseGitHubContentsCatalog(jsonArr, "Services")
        assertEquals(1, res.size)
        assertEquals("google_ai (Services)", res[0].label)
    }

    @Test
    fun buildYaml_handlesWarpInWarpTwoProxyChainAndDeduplicatesOuter() {
        val wiwTemplate = """
            proxies:
              - name: "WARP-AWG31-outer"
                type: wireguard
                ip: 172.16.0.2
                private-key: "OUTER_PRIV"
                udp: true
                mtu: 1280
                peers:
                  - server: 162.159.192.10
                    port: 2408
                    public-key: "OUTER_PUB"
              - name: "WARP-AWG31-inner"
                type: wireguard
                ip: 172.16.0.3
                private-key: "INNER_PRIV"
                udp: true
                mtu: 1280
                dialer-proxy: "WARP-AWG31-outer"
                peers:
                  - server: 162.159.195.20
                    port: 500
                    public-key: "INNER_PUB"
        """.trimIndent()
        val c1 = ProbeCandidate(
            presetName = "wwarp",
            endpoint = WarpscoutEndpoint("162.159.195.20:500", "162.159.195.20", 500, "AMS", "NL", tunPingMs = 60.0, lossPct = 0.0),
            mihomoTemplate = wiwTemplate
        )
        val c2 = ProbeCandidate(
            presetName = "wwarp",
            endpoint = WarpscoutEndpoint("162.159.195.21:4500", "162.159.195.21", 4500, "FRA", "DE", tunPingMs = 70.0, lossPct = 0.0),
            mihomoTemplate = wiwTemplate
        )
        val yaml = YamlBuilder.buildYaml(picked = listOf(c1, c2), mtu = 1280)
        // Outer proxy emitted only once and linked by dialer-proxy from both inner nodes
        assertEquals(1, Regex("outer_wwarp_162\\.159\\.192\\.10_2408").findAll(yaml.substringBefore("proxy-groups:")).count() - 2)
        assertTrue(yaml.contains("dialer-proxy: \"outer_wwarp_162.159.192.10_2408\""))
        assertTrue(yaml.contains("  - name: \"outer_wwarp_162.159.192.10_2408\"\n    type: wireguard"))
        assertTrue(yaml.contains("  - name: \"01_AMS_NL_wwarp_162.159.195.20_500\"\n    type: wireguard"))
        assertTrue(yaml.contains("  - name: \"02_FRA_DE_wwarp_162.159.195.21_4500\"\n    type: wireguard"))
        assertTrue(yaml.contains("01_AMS_NL_wwarp_162.159.195.20_500"))
        assertTrue(yaml.contains("02_FRA_DE_wwarp_162.159.195.21_4500"))
        val groups = yaml.substringAfter("proxy-groups:")
        assertFalse(groups.contains("outer_wwarp_"))
    }
}
