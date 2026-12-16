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

    private val sampleTemplate = """
        proxies:
          - name: "warpscout"
            type: wireguard
            server: 162.159.192.1
            port: 2408
            ip: 172.16.0.2
            private-key: "TEST_PRIVATE_KEY"
            public-key: "TEST_PUBLIC_KEY"
            udp: true
            persistent-keepalive: 25
            amnezia-wg-option:
              version: 3
              jc: 4
              jmin: 40
              jmax: 70
    """.trimIndent()

    @Test
    fun parseStreamLine_updatesProgressAndResult() {
        val init = ScanProgressState(presetLabel = "AWG 3.1 (quic)")
        val (p1, r1) = YamlBuilder.parseStreamLine(
            """{"event":"progress","phase":"probe","done":3,"total":12}""",
            init
        )
        assertEquals(3, p1.done)
        assertEquals(12, p1.total)
        assertEquals(null, r1)

        val (p2, _) = YamlBuilder.parseStreamLine(
            """{"event":"endpoint","endpoint":{"endpoint":"162.159.192.1:2408","node":"FRA","seen_as":"DE","torn":false}}""",
            p1
        )
        assertEquals(1, p2.okCount)

        val (_, r3) = YamlBuilder.parseStreamLine(
            """{"event":"done","result":{"working":[{"endpoint":"162.159.192.1:2408","ip":"162.159.192.1","port":2408,"node":"FRA","seen_as":"DE","tun_ping_ms":42,"loss_pct":0.0}]}}""",
            p2
        )
        assertNotNull(r3)
        assertEquals(1, r3!!.working.size)
    }

    @Test
    fun pickDiverse_balancesNodesAndDeduplicates() {
        val res = WarpscoutResult(
            working = listOf(
                WarpscoutEndpoint("1.1.1.1:2408", "1.1.1.1", 2408, "FRA", "DE", tunPingMs = 30, lossPct = 0.0),
                WarpscoutEndpoint("1.1.1.2:2408", "1.1.1.2", 2408, "FRA", "DE", tunPingMs = 35, lossPct = 0.0),
                WarpscoutEndpoint("1.1.1.1:2408", "1.1.1.1", 2408, "FRA", "DE", tunPingMs = 30, lossPct = 0.0),
                WarpscoutEndpoint("2.2.2.2:500", "2.2.2.2", 500, "AMS", "NL", tunPingMs = 50, lossPct = 0.0)
            )
        )
        val picked = YamlBuilder.pickDiverse(listOf("quic" to (res to sampleTemplate)), count = 3)
        assertEquals(3, picked.size)
        assertEquals("FRA", picked[0].endpoint.node)
        assertEquals("AMS", picked[1].endpoint.node)
        assertEquals("FRA", picked[2].endpoint.node)
    }

    @Test
    fun buildYaml_includesPersonalProxyAndAiRulesWhenProvided() {
        val candidate = ProbeCandidate(
            presetName = "quic",
            endpoint = WarpscoutEndpoint("162.159.195.10:2408", "162.159.195.10", 2408, "AMS", "NL", tunPingMs = 40, lossPct = 0.0),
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
            routeAiViaPersonal = true
        )
        assertTrue(yaml.contains("name: \"My-VLESS\""))
        assertTrue(yaml.contains("mtu: 1280"))
        assertTrue(yaml.contains("type: url-test"))
        assertTrue(yaml.contains("DOMAIN-SUFFIX,openai.com,My-VLESS"))
        assertTrue(yaml.contains("MATCH,WARP-Select"))
        assertFalse(yaml.contains("GEOSITE,"))
    }

    @Test
    fun buildYaml_proxiesOnlyOmitsGroupsAndRules() {
        val candidate = ProbeCandidate(
            presetName = "stun",
            endpoint = WarpscoutEndpoint("162.159.195.11:500", "162.159.195.11", 500, "HEL", "FI", tunPingMs = 25, lossPct = 0.0),
            mihomoTemplate = sampleTemplate
        )
        val yaml = YamlBuilder.buildYaml(picked = listOf(candidate), proxiesOnly = true)
        assertTrue(yaml.startsWith("proxies:\n"))
        assertFalse(yaml.contains("proxy-groups:"))
        assertFalse(yaml.contains("rules:"))
    }
}
