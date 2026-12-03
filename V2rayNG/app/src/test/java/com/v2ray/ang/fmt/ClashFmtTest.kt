package com.v2ray.ang.fmt

import com.v2ray.ang.dto.entities.ProfileItem
import com.v2ray.ang.enums.EConfigType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * SaeidNG: Clash YAML configuration parsing and serialization, see [ClashFmt].
 */
class ClashFmtTest {

    private val sampleYaml = """
        mixed-port: 7890
        proxies:
          - name: "my-ss"
            type: ss
            server: ss.example.com
            port: 8388
            cipher: aes-128-gcm
            password: "secret"
        proxy-groups:
          - name: PROXY
            type: select
            proxies:
              - my-ss
        rules:
          - MATCH,PROXY
    """.trimIndent()

    @Test
    fun aClashYamlIsDetected() {
        assertTrue(ClashFmt.isClashYaml(sampleYaml))
        assertTrue(ClashFmt.isClashYaml("proxies:\n  - name: x\nmode: rule\n"))
        assertTrue(ClashFmt.isClashYaml("---\nproxies:\n  - name: x\nrules:\n  - MATCH,PROXY\n"))
    }

    @Test
    fun otherTextIsNotAClashYaml() {
        assertFalse(ClashFmt.isClashYaml(null))
        assertFalse(ClashFmt.isClashYaml(""))
        assertFalse(ClashFmt.isClashYaml("vmess://eyJ2IjoiMiJ9"))
        assertFalse(ClashFmt.isClashYaml("{\"inbounds\": [], \"outbounds\": []}"))
        assertFalse(ClashFmt.isClashYaml("just some text"))
        // A proxies: section alone, with no other Clash section, is not enough.
        assertFalse(ClashFmt.isClashYaml("proxies:\n  - name: x\n"))
        // An indented proxies: key is nested, not a Clash configuration.
        assertFalse(ClashFmt.isClashYaml("outer:\n  proxies:\n    - name: x\n  rules:\n    - MATCH,PROXY\n"))
    }

    @Test
    fun parseStoresTheRawYamlOnAClashProfile() {
        val parsed = ClashFmt.parse(sampleYaml)

        assertEquals(EConfigType.CLASH, parsed?.configType)
        assertEquals("Clash", parsed?.remarks)
        assertEquals(sampleYaml, parsed?.clashYaml)
    }

    @Test
    fun parseReturnsNullForOtherText() {
        assertNull(ClashFmt.parse("vmess://eyJ2IjoiMiJ9"))
        assertNull(ClashFmt.parse("{\"inbounds\": [], \"outbounds\": []}"))
        assertNull(ClashFmt.parse("proxies:\n  - name: x\n"))
    }

    @Test
    fun toUriRoundTripsTheRawYaml() {
        val parsed = ClashFmt.parse(sampleYaml)!!
        assertEquals(sampleYaml, ClashFmt.toUri(parsed))
        assertEquals("", ClashFmt.toUri(ProfileItem.create(EConfigType.CLASH)))
    }

    @Test
    fun topLevelKeysIgnoreNestedKeys() {
        val keys = ClashFmt.topLevelKeys(sampleYaml)
        assertTrue(keys.contains("proxies"))
        assertTrue(keys.contains("proxy-groups"))
        assertTrue(keys.contains("rules"))
        assertTrue(keys.contains("mixed-port"))
        assertFalse(keys.contains("name"))
        assertFalse(keys.contains("server"))
        assertFalse(keys.contains("type"))
    }
}
