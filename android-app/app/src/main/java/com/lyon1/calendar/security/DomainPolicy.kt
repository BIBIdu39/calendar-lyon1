package com.lyon1.calendar.security

import android.net.Uri
import java.net.InetAddress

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

    fun isExactCasHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.trimEnd('.') ?: return false
        return h == "cas.univ-lyon1.fr"
    }

    fun isAllowedLyon1Host(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (h.isEmpty() || PRIVATE_HOST_REGEX.matches(h) || h.endsWith(".local") || h.endsWith(".internal")) {
            return false
        }
        return h == "univ-lyon1.fr" || h.endsWith(".univ-lyon1.fr")
    }

    fun isAllowedLyon1Url(url: String?): Boolean {
        val raw = url?.trim() ?: return false
        val uri = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return false
        }
        if (uri.scheme?.lowercase() != "https") return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        return isAllowedLyon1Host(uri.host)
    }

    fun isAllowedGithubApiUrl(url: String?): Boolean {
        val raw = url?.trim()
        return raw == GITHUB_RELEASES_API || raw == GITHUB_RELEASES_LIST_API
    }

    fun isAllowedGithubReleaseDownloadUrl(url: String?): Boolean {
        val raw = url?.trim() ?: return false
        val uri = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return false
        }
        if (uri.scheme?.lowercase() != "https") return false
        if (!uri.host.equals("github.com", ignoreCase = true)) return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val path = uri.path ?: return false
        if (path.contains("..") || path.contains("\\")) return false
        return path == "/BIBIdu39/calendar-lyon1/releases" ||
            path.startsWith("/BIBIdu39/calendar-lyon1/releases/")
    }

    fun isAllowedGithubAssetRedirectHost(host: String?): Boolean {
        val h = host?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (h.isEmpty() || PRIVATE_HOST_REGEX.matches(h)) return false
        return h == "github.com" || h.endsWith(".githubusercontent.com")
    }

    fun isAllowedAssetUrl(url: String?): Boolean {
        val raw = url?.trim() ?: return false
        val uri = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return false
        }
        if (uri.scheme?.lowercase() != "https") return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        return uri.host.equals("appassets.androidplatform.net", ignoreCase = true)
    }

    fun isSafeExternalBrowserUrl(url: String?): Boolean {
        val raw = url?.trim() ?: return false
        if (raw.isEmpty() || raw.length > 2048) return false
        val uri = try {
            Uri.parse(raw)
        } catch (_: Exception) {
            return false
        }
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme == "mailto") {
            val ssp = uri.schemeSpecificPart?.trim() ?: return false
            return ssp.contains("@") && !ssp.contains("\r") && !ssp.contains("\n")
        }
        if (scheme != "https" && scheme != "http") return false
        if (!uri.userInfo.isNullOrEmpty()) return false
        val host = uri.host?.trim()?.lowercase()?.trimEnd('.') ?: return false
        if (host.isEmpty() || PRIVATE_HOST_REGEX.matches(host) || host.endsWith(".local") || host.endsWith(".internal")) {
            return false
        }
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
        return !address.isAnyLocalAddress &&
            !address.isLoopbackAddress &&
            !address.isSiteLocalAddress &&
            !address.isLinkLocalAddress
    }
}
