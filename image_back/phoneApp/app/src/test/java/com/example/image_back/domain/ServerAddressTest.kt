package com.example.image_back.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerAddressTest {
    private fun valid(host: String, port: String): String {
        val result = ServerAddress.normalize(host, port)
        assertTrue("expected valid for $host:$port, got $result", result is AddressResult.Valid)
        return (result as AddressResult.Valid).baseUrl
    }

    private fun invalid(host: String, port: String, why: String) {
        val result = ServerAddress.normalize(host, port)
        assertTrue("expected invalid ($why), got $result", result is AddressResult.Invalid)
    }

    @Test
    fun `ipv4 with explicit port normalises to lan http base`() {
        assertEquals("http://192.168.1.20:8080", valid(" 192.168.1.20 ", " 8080 "))
        assertEquals("http://192.168.1.20:8080", valid("http://192.168.1.20", "8080"))
        assertEquals("http://192.168.1.20:8080", valid("192.168.1.20:8080", ""))
    }

    @Test
    fun `domain and scheme are normalised without path or query`() {
        assertEquals("http://backup.example.lan:8443", valid("BACKUP.Example.LAN", "8443"))
        assertEquals("http://backup.example.lan:8443", valid("http://backup.example.lan/", "8443"))
        assertEquals("http://my-nas.local:8787", valid("my-nas.local", "8787"))
    }

    @Test
    fun `https and localhost are not silently accepted`() {
        invalid("https://backup.example.lan", "8443", "https needs future TLS proxy support")
        invalid("localhost", "8787", "not a LAN server")
        invalid("127.0.0.1", "8787", "loopback is allowed as IPv4 actually")
    }

    @Test
    fun `paths queries credentials and malformed hosts are rejected`() {
        invalid("backup.example.lan/api", "8787", "path")
        invalid("backup.example.lan?x=1", "8787", "query")
        invalid("user@backup.example.lan", "8787", "userinfo")
        invalid("", "8787", "empty host")
        invalid("host name", "8787", "whitespace")
        invalid("host_with_underscore", "8787", "invalid label")
        invalid("-bad.example", "8787", "leading hyphen")
        invalid("999.1.1.1", "8787", "invalid IPv4")
        invalid("0.0.0.0", "8787", "unspecified address")
        invalid("2001:db8::1", "8787", "raw IPv6 is outside this form")
    }

    @Test
    fun `port must be an integer in range and only specified once`() {
        for (port in listOf("", "0", "65536", "-1", "abc", "80.5")) {
            invalid("192.168.1.20", port, "bad port $port")
        }
        invalid("backup.example.lan:8443", "8443", "port repeated")
        assertEquals("http://192.168.1.20:1", valid("192.168.1.20", "1"))
        assertEquals("http://192.168.1.20:65535", valid("192.168.1.20", "65535"))
    }

    @Test
    fun `parse stored round trips a valid base and ignores bad values`() {
        val base = valid("backup.example.lan", "8443")
        assertEquals("backup.example.lan" to "8443", ServerAddress.parseStored(base))
        assertNull(ServerAddress.parseStored(null))
        assertNull(ServerAddress.parseStored("https://example.com:443"))
        assertNull(ServerAddress.parseStored("http://example.com"))
        assertNull(ServerAddress.parseStored("not a url"))
    }

    @Test
    fun `album names round trip through route safe encoding`() {
        val name = "相机 / 2026? 旅行 #1"
        assertEquals(name, ServerAddress.decodeAlbum(ServerAddress.encodeAlbum(name)))
    }
}
