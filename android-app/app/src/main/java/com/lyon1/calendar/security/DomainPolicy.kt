package com.lyon1.calendar.security

import android.net.Uri
import java.net.InetAddress
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Strict network and WebView domain whitelist policy.
 */
object DomainPolicy {
    const val USER_AGENT = "LaDouapp/2.0 (Etudiant Lyon 1; github.com/BIBIdu39/calendar-lyon1)"
    const val GITHUB_RELEASES_API =
        "https://api.github.com/repos/BIBIdu39/calendar-lyon1/releases/latest"
    const val GITHUB_RELEASES_LIST_API =
        "https://api.github.com/repos/BIBIdu39/calendar-lyon1/releases?per_page=1"
    const val GITHUB_RELEASES_PREFIX =
        "https://github.com/BIBIdu39/calendar-lyon1/releases/"
    const val GITHUB_RELEASES_PAGE =
        "https://github.com/BIBIdu39/calendar-lyon1/releases"
    const val LOCAL_ASSET_ORIGIN = "https://appassets.androidplatform.net"

    private val PRIVATE_HOST_REGEX = Regex(
        "^(localhost|127\\.|10\\.|192\\.168\\.|169\\.254\\.|0\\.0\\.0\\.0|172\\.(1[6-9]|2\\d|3[0-1])\\.|::1|fe80:|fc00:|fd).*",
        RegexOption.IGNORE_CASE
    )

    fun isAllowedLyon1Host(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (h.isEmpty() || PRIVATE_HOST_REGEX.matches(h) || h.endsWith(".local") || h.endsWith(".internal")) {
            return false
        }
        return h == "univ-lyon1.fr" || h.endsWith(".univ-lyon1.fr")
    }

    private val lyon1WebHosts = setOf(
        "cas.univ-lyon1.fr", "edt.univ-lyon1.fr", "adelb.univ-lyon1.fr", "tomuss.univ-lyon1.fr"
    )

    val publicDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            Dns.SYSTEM.lookup(hostname).also { results ->
                if (results.any { !isSafeResolvedAddress(it) }) {
                    throw java.net.UnknownHostException("Adresse non publique")
                }
            }
    }

    fun isAllowedLyon1Url(url: String?): Boolean {
        val raw = url?.trim() ?: return false
        if (raw.length > 4096 || raw.any { it <= ' ' || it == '\\' }) return false
        val uri = raw.toHttpUrlOrNull() ?: return false
        if (uri.scheme != "https" || uri.username.isNotEmpty() || uri.password.isNotEmpty() ||
            uri.port != 443 || uri.fragment != null
        ) return false
        return uri.host in lyon1WebHosts &&
            (uri.host != "cas.univ-lyon1.fr" || uri.encodedPath == "/cas" || uri.encodedPath.startsWith("/cas/"))
    }

    fun isAllowedGithubApiUrl(url: String?): Boolean {
        val raw = url?.trim()
        return raw == GITHUB_RELEASES_API || raw == GITHUB_RELEASES_LIST_API
    }

    fun isAllowedGithubReleaseDownloadUrl(url: String?): Boolean {
        val parsed = url?.trim()?.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https" || parsed.host != "github.com" || parsed.port != 443 ||
            parsed.username.isNotEmpty() || parsed.password.isNotEmpty()
        ) return false
        val prefix = "/BIBIdu39/calendar-lyon1/releases"
        return parsed.encodedPath == prefix || parsed.encodedPath.startsWith("$prefix/")
    }

    fun isAllowedGithubAssetRedirectHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (h.isEmpty() || PRIVATE_HOST_REGEX.matches(h)) return false
        return h in setOf("github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com", "github-releases.githubusercontent.com")
    }

    fun isAllowedAssetUrl(url: String?): Boolean {
        val raw = url?.trim() ?: return false
        return raw.startsWith("$LOCAL_ASSET_ORIGIN/")
    }

    private val IPV4_LITERAL_REGEX = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * Validates an untrusted URL clicked inside an email before handing it to an external browser:
     * - HTTPS only on standard port 443
     * - No embedded credentials (blocks https://cas.univ-lyon1.fr@evil.example phishing)
     * - No control characters, backslashes, or oversized payloads
     * - Public domain name only (rejects localhost, private ranges, .local/.internal, and raw IP literals)
     */
    fun isSafeExternalBrowserUrl(url: String?): Boolean {
        val raw = url?.trim() ?: return false
        if (raw.isEmpty() || raw.length > 2048 || raw.any { it <= ' ' || it == '\\' }) return false
        val parsed = raw.toHttpUrlOrNull() ?: return false
        if (parsed.scheme != "https" || parsed.port != 443 ||
            parsed.username.isNotEmpty() || parsed.password.isNotEmpty()
        ) return false
        val host = parsed.host.trim().lowercase().trimEnd('.')
        if (host.isEmpty() || !host.contains('.') ||
            PRIVATE_HOST_REGEX.matches(host) ||
            IPV4_LITERAL_REGEX.matches(host) ||
            host.contains(':') ||
            host.endsWith(".local") ||
            host.endsWith(".internal")
        ) return false
        return true
    }

    fun normalizeCalendarUrl(rawInput: String?): String {
        var url = (rawInput ?: "").trim().trim('"', '\'').replace("&amp;", "&", ignoreCase = true)
        if (url.startsWith("webcal://", ignoreCase = true)) {
            url = "https://" + url.substring(9)
        } else if (url.startsWith("webcals://", ignoreCase = true)) {
            url = "https://" + url.substring(10)
        } else if (url.startsWith("http://", ignoreCase = true)) {
            val host = try {
                Uri.parse(url).host
            } catch (_: Exception) {
                null
            }
            if (isAllowedLyon1Host(host)) {
                url = "https://" + url.substring(7)
            }
        }
        return url
    }

    fun isSafeResolvedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isSiteLocalAddress ||
            address.isLinkLocalAddress || address.isMulticastAddress
        ) return false
        val bytes = address.address.map { it.toInt() and 0xff }
        val a = bytes[0]
        val b = bytes[1]
        val c = bytes[2]
        if (bytes.size == 16) {
            return a in 0x20..0x3f &&
                !(a == 0x20 && b == 0x01 && (c < 2 || (c == 0x0d && bytes[3] == 0xb8))) &&
                !(a == 0x20 && b == 0x02) && !(a == 0x3f && b == 0xff)
        }
        return a in 1..223 &&
            !(a == 100 && b in 64..127) &&
            !(a == 192 && ((b == 0 && c in setOf(0, 2)) || (b == 88 && c == 99))) &&
            !(a == 198 && (b in 18..19 || (b == 51 && c == 100))) &&
            !(a == 203 && b == 0 && c == 113)
    }
}
