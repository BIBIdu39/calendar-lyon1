package com.lyon1.calendar.net

import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.SafeLog
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

sealed class FetchResult {
    data class Success(
        val body: String,
        val etag: String?,
        val lastModified: String?
    ) : FetchResult()

    object NotModified : FetchResult()
    data class AuthOrFeedExpired(val statusCode: Int) : FetchResult()
    data class RateLimitedOrServerError(val statusCode: Int) : FetchResult()
    data class NetworkError(val message: String) : FetchResult()
}

/**
 * Direct HTTPS client using system TLS verification (never disables certificate checks)
 * with transparent User-Agent, strict Lyon 1 / GitHub domain whitelist, and HTTP ETag / If-Modified-Since.
 */
object Lyon1HttpClient {

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    fun fetchLyon1Feed(
        url: String,
        etag: String? = null,
        lastModified: String? = null
    ): FetchResult {
        if (!DomainPolicy.isAllowedLyon1Url(url)) {
            return FetchResult.NetworkError("Domaine non autorisé par la politique de sécurité.")
        }
        return executeConditionalGet(url, etag, lastModified) { redirectedHost ->
            DomainPolicy.isAllowedLyon1Host(redirectedHost)
        }
    }

    fun fetchGithubReleaseJson(): FetchResult {
        val latestRes = executeGithubGet(DomainPolicy.GITHUB_RELEASES_API)
        if (latestRes is FetchResult.AuthOrFeedExpired && latestRes.statusCode == 404) {
            return executeGithubGet(DomainPolicy.GITHUB_RELEASES_LIST_API)
        }
        return latestRes
    }

    private fun executeGithubGet(url: String): FetchResult {
        if (!DomainPolicy.isAllowedGithubApiUrl(url)) {
            return FetchResult.NetworkError("URL GitHub non autorisée.")
        }
        return executeConditionalGet(
            url = url,
            etag = null,
            lastModified = null,
            extraAccept = "application/vnd.github+json"
        ) { host ->
            host.equals("api.github.com", ignoreCase = true)
        }
    }

    private fun executeConditionalGet(
        url: String,
        etag: String?,
        lastModified: String?,
        extraAccept: String = "*/*",
        allowedHostPredicate: (String) -> Boolean
    ): FetchResult {
        return try {
            var currentUrl = url
            for (hop in 0..5) {
                val reqBuilder = Request.Builder()
                    .url(currentUrl)
                    .header("User-Agent", DomainPolicy.USER_AGENT)
                    .header("Accept", extraAccept)

                if (hop == 0 && !etag.isNullOrBlank()) {
                    reqBuilder.header("If-None-Match", etag)
                }
                if (hop == 0 && !lastModified.isNullOrBlank()) {
                    reqBuilder.header("If-Modified-Since", lastModified)
                }

                var nextRedirectUrl: String? = null
                var terminal: FetchResult? = null

                client.newCall(reqBuilder.build()).execute().use { resp ->
                    val finalHost = resp.request.url.host
                    if (resp.request.url.scheme != "https" || !allowedHostPredicate(finalHost)) {
                        terminal = FetchResult.NetworkError("Redirection vers un domaine non autorisé.")
                        return@use
                    }

                    if (resp.code in 300..399 && resp.code != 304) {
                        val loc = resp.header("Location")
                        val resolved = if (!loc.isNullOrBlank()) resp.request.url.resolve(loc) else null
                        if (resolved == null ||
                            resolved.scheme != "https" ||
                            !allowedHostPredicate(resolved.host)
                        ) {
                            terminal = FetchResult.NetworkError("Redirection vers un domaine non autorisé.")
                        } else {
                            nextRedirectUrl = resolved.toString()
                        }
                        return@use
                    }

                    terminal = when (resp.code) {
                        304 -> FetchResult.NotModified
                        401, 403, 404, 410 -> FetchResult.AuthOrFeedExpired(resp.code)
                        429, 500, 502, 503, 504 -> FetchResult.RateLimitedOrServerError(resp.code)
                        in 200..299 -> {
                            val body = resp.body?.string() ?: ""
                            FetchResult.Success(
                                body = body,
                                etag = resp.header("ETag"),
                                lastModified = resp.header("Last-Modified")
                            )
                        }
                        else -> FetchResult.NetworkError("Erreur HTTP ${resp.code}")
                    }
                }

                if (terminal != null) return terminal!!
                if (nextRedirectUrl != null) {
                    currentUrl = nextRedirectUrl!!
                } else {
                    break
                }
            }
            FetchResult.NetworkError("Trop de redirections HTTP.")
        } catch (e: Exception) {
            SafeLog.w("HTTP request failed: ${e.javaClass.simpleName}")
            FetchResult.NetworkError("Impossible de joindre le serveur.")
        }
    }
}
