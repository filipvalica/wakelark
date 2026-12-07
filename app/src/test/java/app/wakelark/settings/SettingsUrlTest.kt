package app.wakelark.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * The gap this closes.
 *
 * During the 2026-08-21 harness bake-off, two builds implemented the endpoint
 * repoint two different ways and BOTH passed the full suite, because nothing in
 * the suite ever asserted on the resolved URL. One of them was one Settings edit
 * away from being unable to connect. A gate covers only what it asserts.
 */
class SettingsUrlTest {

    @Test
    fun `bare LAN ip resolves to http, not https`() {
        // The failure mode: an https request to a plain-http home server.
        assertEquals(
            "http://192.168.1.50:8090",
            SettingsManager.resolveBaseUrl("192.168.1.50", "8090")
        )
    }

    @Test
    fun `user retyping the ip without a scheme still works`() {
        // The user edits the IP in the Settings tab. No prefix typed. Must not
        // silently fall back to https.
        for (ip in listOf("192.168.1.50", " 192.168.1.50 ", "10.0.0.5", "172.20.1.9")) {
            assertTrue(
                "expected http for $ip",
                SettingsManager.resolveBaseUrl(ip, "8090").startsWith("http://")
            )
        }
    }

    @Test
    fun `explicit scheme always wins over the private-address rule`() {
        assertEquals(
            "https://192.168.1.50:8443",
            SettingsManager.resolveBaseUrl("https://192.168.1.50", "8443")
        )
        assertEquals(
            "http://example.com:8090",
            SettingsManager.resolveBaseUrl("http://example.com", "8090")
        )
    }

    @Test
    fun `public hosts stay on https`() {
        assertEquals(
            "https://example.com",
            SettingsManager.resolveBaseUrl("example.com", "")
        )
    }

    @Test
    fun `blank host yields empty string, never a bare scheme`() {
        assertEquals("", SettingsManager.resolveBaseUrl("", "8090"))
        assertEquals("", SettingsManager.resolveBaseUrl("   ", "8090"))
        assertEquals("", SettingsManager.resolveBaseUrl("http://", "8090"))
    }

    @Test
    fun `trailing slash is stripped so path joins do not double up`() {
        assertEquals(
            "http://192.168.1.50:8090",
            SettingsManager.resolveBaseUrl("http://192.168.1.50/", "8090")
        )
    }

    @Test
    fun `private host classifier does not over-claim`() {
        assertTrue(SettingsManager.isPrivateHost("localhost"))
        assertTrue(SettingsManager.isPrivateHost("127.0.0.1"))
        assertTrue(SettingsManager.isPrivateHost("172.31.255.254"))
        // 172.15 and 172.32 are OUTSIDE the RFC1918 block. Off-by-one here would
        // downgrade a public host to cleartext.
        assertFalse(SettingsManager.isPrivateHost("172.15.0.1"))
        assertFalse(SettingsManager.isPrivateHost("172.32.0.1"))
        assertFalse(SettingsManager.isPrivateHost("8.8.8.8"))
        // Tailscale CGNAT is 100.64.0.0/10: 100.63 and 100.128 are public.
        assertFalse(SettingsManager.isPrivateHost("100.63.255.255"))
        assertFalse(SettingsManager.isPrivateHost("100.128.0.1"))
    }

    @Test
    fun `tailnet hosts resolve to http`() {
        // A home server is usually plain HTTP over the tailnet; https here
        // was the defect that killed the app off the LAN.
        assertTrue(SettingsManager.isPrivateHost("100.101.102.103"))
        assertTrue(SettingsManager.isPrivateHost("100.64.0.1"))
        assertTrue(SettingsManager.isPrivateHost("server.example-tailnet.ts.net"))
        assertEquals("http://100.101.102.103:8091", SettingsManager.resolveBaseUrl("100.101.102.103", "8091"))
        assertEquals("http://server.example-tailnet.ts.net:8090", SettingsManager.resolveBaseUrl("server.example-tailnet.ts.net", "8090"))
        // An explicit scheme still wins (Tailscale Serve terminates TLS).
        assertEquals("https://assistant.example-tailnet.ts.net:443", SettingsManager.resolveBaseUrl("https://assistant.example-tailnet.ts.net", "443"))
    }

    @Test
    fun `a capitalised scheme is stripped, not doubled`() {
        // Phone keyboards capitalise the first letter; this gave "http://HTTP://10.0.0.5:8091".
        assertEquals("http://10.0.0.5:8091", SettingsManager.resolveBaseUrl("HTTP://10.0.0.5:8091", ""))
        assertEquals("https://example.com", SettingsManager.resolveBaseUrl("Https://example.com", ""))
        assertEquals("http://192.168.1.20:8091", SettingsManager.resolveBaseUrl("Http://192.168.1.20/", "8091"))
    }
}
