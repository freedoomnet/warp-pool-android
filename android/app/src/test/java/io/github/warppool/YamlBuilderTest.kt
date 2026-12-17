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
    """.trimIndent()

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
            """{"event":"endpoint","endpoint":{"endpoint":"162.159.192.1:2408","node":null,"seen_as":null,"ping_ms":4.667,"tun_ping_ms":null,"loss_pct":null,"speed_mbps":null,"measured":false,"torn":false}}""",
            p1
        )
        assertEquals(1, p2.okCount)

        val (pErr, _) = YamlBuilder.parseStreamLine(
            """{"event":"error","error":"network unreachable"}""",
            p2
        )
        assertEquals("network unreachable", pErr.lastError)

        val (_, r3) = YamlBuilder.parseStreamLine(
            """{"event":"done","result":{"working":[{"endpoint":"162.159.192.1:2408","ip":"162.159.192.1","port":2408,"node":null,"seen_as":null,"ping_ms":20.824,"tun_ping_ms":42,"loss_pct":0.0}]}}""",
            pErr
        )
        assertNotNull(r3)
        assertEquals(1, r3!!.working.size)
        assertEquals(20.824, r3!!.working[0].pingMs)
    }

    @Test
    fun pickDiverse_balancesNodesAndDeduplicates() {
        val res = WarpscoutResult(
            working = listOf(
                WarpscoutEndpoint("1.1.1.1:2408", "1.1.1.1", 2408, "FRA", "DE", tunPingMs = 30.0, lossPct = 0.0),
                WarpscoutEndpoint("1.1.1.2:2408", "1.1.1.2", 2408, "FRA", "DE", tunPingMs = 35.5, lossPct = 0.0),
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
            routeAiViaPersonal = true
        )
        assertTrue(yaml.contains("name: \"My-VLESS\""))
        assertTrue(yaml.contains("- server: 162.159.195.10"))
        assertTrue(yaml.contains("port: 500"))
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
            endpoint = WarpscoutEndpoint("162.159.195.11:500", "162.159.195.11", 500, null, null, tunPingMs = 25.0, lossPct = 0.0),
            mihomoTemplate = sampleTemplate
        )
        val yaml = YamlBuilder.buildYaml(picked = listOf(candidate), proxiesOnly = true)
        assertTrue(yaml.startsWith("proxies:\n"))
        assertTrue(yaml.contains("01_UNK_XX_stun_162.159.195.11_500"))
        assertFalse(yaml.contains("proxy-groups:"))
        assertFalse(yaml.contains("rules:"))
    }
}
