package com.example.image_back.domain

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

sealed interface AddressResult {
    data class Valid(val baseUrl: String) : AddressResult
    data class Invalid(val message: String) : AddressResult
}

/**
 * Normalises the user's host/port into http://host:port. No path, query,
 * fragment, credentials or non-HTTP scheme is accepted for the LAN-only v1.
 */
object ServerAddress {
    private val hostLabel = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
    private val ipv4 = Regex("^\\d{1,3}(?:\\.\\d{1,3}){3}$")

    fun normalize(rawHost: String, rawPort: String): AddressResult {
        var host = rawHost.trim()
        var portText = rawPort.trim()
        if (host.contains("://")) {
            val scheme = host.substringBefore("://").lowercase()
            if (scheme != "http") return AddressResult.Invalid("当前版本仅支持局域网 HTTP，请输入 IP 或域名和端口")
            host = host.substringAfter("://")
        }
        if (host.endsWith("/")) host = host.dropLast(1)
        if (host.isBlank()) return AddressResult.Invalid("请填写服务器 IP 或域名")
        if (host.contains("/") || host.contains("?") || host.contains("#") || host.contains("@")) {
            return AddressResult.Invalid("只需填写服务器地址和端口，不要包含路径、查询或账户信息")
        }
        if (host.contains(':')) {
            // Accept "host:port" pasted into the address field, but not raw IPv6 (not part of the v1 form).
            if (portText.isNotBlank()) return AddressResult.Invalid("地址和端口只需填写一处")
            val parts = host.split(':')
            if (parts.size != 2) return AddressResult.Invalid("请使用 IPv4、域名和端口；当前表单暂不支持 IPv6")
            host = parts[0]
            portText = parts[1]
        }
        if (host.any { it.isWhitespace() }) return AddressResult.Invalid("服务器地址不能包含空白字符")
        val hostValid = when {
            host.equals("localhost", ignoreCase = true) -> false
            ipv4.matches(host) -> host.split('.').all { it.toIntOrNull() in 0..255 } &&
                host != "0.0.0.0" && !host.startsWith("127.")
            host.length in 1..253 -> host.split('.').all { hostLabel.matches(it) } && !host.all { it.isDigit() || it == '.' }
            else -> false
        }
        if (!hostValid) return AddressResult.Invalid("请输入局域网中的服务器 IPv4 地址或域名")
        val port = portText.toIntOrNull()
        if (port == null || port !in 1..65535) return AddressResult.Invalid("端口应为 1～65535 的数字")
        val normalized = "http://${host.lowercase()}:$port"
        return try {
            val uri = URI(normalized)
            if (uri.host.isNullOrBlank() || uri.port != port) {
                AddressResult.Invalid("服务器地址格式不正确")
            } else {
                AddressResult.Valid(normalized)
            }
        } catch (_: Exception) {
            AddressResult.Invalid("服务器地址格式不正确")
        }
    }

    fun parseStored(baseUrl: String?): Pair<String, String>? {
        if (baseUrl.isNullOrBlank()) return null
        return try {
            val uri = URI(baseUrl)
            if (uri.scheme != "http" || uri.host.isNullOrBlank() || uri.port !in 1..65535) return null
            uri.host to uri.port.toString()
        } catch (_: Exception) {
            null
        }
    }

    fun encodeAlbum(name: String): String = URLEncoder.encode(name, "UTF-8")

    fun decodeAlbum(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
    }
}
