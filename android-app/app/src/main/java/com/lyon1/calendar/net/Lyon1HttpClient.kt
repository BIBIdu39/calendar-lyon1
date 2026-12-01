package com.lyon1.calendar.net

import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.SafeLog
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.util.concurrent.TimeUnit

sealed class FetchResult {
    data class Success(
        val body: String,
        val etag: String?,
        val lastModified: String?
    ) : FetchResult()

    object NotModified : FetchResult()
    data class AuthOrFeedExpired(val statusCode: Int) : FetchResult()
    data class RateLimitedOrServerError(val statusCode: Int, val retryAtMs: Long = 0L) : FetchResult()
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
            .callTimeout(30, TimeUnit.SECONDS)
            .dns(DomainPolicy.publicDns)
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
        return executeConditionalGet(url, etag, lastModified) { next ->
            DomainPolicy.isAllowedLyon1Url(next.toString())
        }
    }

    fun fetchGithubReleaseJson(): FetchResult {
        val latestRes = executeGithubGet(DomainPolicy.GITHUB_RELEASES_API)
        if (latestRes is FetchResult.AuthOrFeedExpired && latestRes.statusCode == 404) {
            return executeGithubGet(DomainPolicy.GITHUB_RELEASES_LIST_API)
        }
        return latestRes
    }

    private fun retryAt(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val now = System.currentTimeMillis()
        return value.toLongOrNull()?.let { now + it.coerceIn(0L, 86_400L) * 1000L }
            ?: runCatching {
                val formatter = java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
                formatter.parse(value)?.time ?: 0L
            }.getOrDefault(0L).coerceAtMost(now + 86_400_000L)
    }

    internal const val MAX_RESPONSE_BYTES = 12L * 1024L * 1024L

    internal class ResponseTooLargeException : java.io.IOException("Réponse trop volumineuse")

    internal fun ResponseBody.readBounded(limitBytes: Long = MAX_RESPONSE_BYTES): String {
        val declared = contentLength()
        if (declared > limitBytes) throw ResponseTooLargeException()
        val source = source()
        if (source.request(limitBytes + 1)) throw ResponseTooLargeException()
        return source.readString(contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8)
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
        ) { next ->
            next.host == "api.github.com"
        }
    }

    private fun executeConditionalGet(
        url: String,
        etag: String?,
        lastModified: String?,
        extraAccept: String = "*/*",
        isAllowedRedirect: (HttpUrl) -> Boolean
    ): FetchResult {
        return try {
            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", DomainPolicy.USER_AGENT)
                .header("Accept", extraAccept)

            if (!etag.isNullOrBlank()) {
                reqBuilder.header("If-None-Match", etag)
            }
            if (!lastModified.isNullOrBlank()) {
                reqBuilder.header("If-Modified-Since", lastModified)
            }

            var request = reqBuilder.build()
            repeat(6) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                val response = client.newCall(request).execute()
                response.use { resp ->
                    if (resp.code in listOf(301, 302, 303, 307, 308)) {
                        val next = resp.header("Location")?.let(request.url::resolve)
                        if (next == null || next.scheme != "https" || next.port != 443 ||
                            next.username.isNotEmpty() || next.password.isNotEmpty() || next.fragment != null ||
                            !isAllowedRedirect(next)
                        ) return FetchResult.NetworkError("Redirection vers un domaine non autorisé.")
                        if (next.host == "cas.univ-lyon1.fr") {
                            return FetchResult.AuthOrFeedExpired(resp.code)
                        }
                        val followUp = request.newBuilder().url(next)
                        if (next.host != request.url.host) {
                            followUp.removeHeader("If-None-Match")
                            followUp.removeHeader("If-Modified-Since")
                        }
                        request = followUp.build()
                    } else {
                        return when (resp.code) {
                            304 -> FetchResult.NotModified
                            401, 403, 404, 410 -> FetchResult.AuthOrFeedExpired(resp.code)
                            429, 500, 502, 503, 504 -> FetchResult.RateLimitedOrServerError(
                                resp.code, retryAt(resp.header("Retry-After"))
                            )
                            in 200..299 -> {
                                val body = resp.body?.readBounded() ?: ""
                                if (resp.request.url.host == "cas.univ-lyon1.fr") {
                                    FetchResult.AuthOrFeedExpired(resp.code)
                                } else {
                                    FetchResult.Success(body, resp.header("ETag"), resp.header("Last-Modified"))
                                }
                            }
                            else -> FetchResult.NetworkError("Erreur HTTP ${resp.code}")
                        }
                    }
                }
            }
            FetchResult.NetworkError("Trop de redirections.")
        } catch (_: ResponseTooLargeException) {
            SafeLog.w("HTTP response exceeded max allowed size")
            FetchResult.NetworkError("La réponse du serveur est anormalement volumineuse.")
        } catch (e: Exception) {
            SafeLog.w("HTTP request failed: ${e.javaClass.simpleName}")
            FetchResult.NetworkError("Impossible de joindre le serveur.")
        }
    }
}
