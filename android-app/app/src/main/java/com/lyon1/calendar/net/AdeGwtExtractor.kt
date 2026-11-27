package com.lyon1.calendar.net

import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.SafeLog
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import java.net.URLEncoder
import java.util.Calendar
import java.util.concurrent.TimeUnit

data class AdeDiscoveryResult(
    val icsUrl: String,
    val icsContent: String,
    val projectId: String,
    val resourceId: String
)

/**
 * Native Kotlin port of the Lyon 1 ADE Direct Planning GWT-RPC discovery protocol
 * (from api/lyon1-core.js) so the student's anonymous_cal.jsp URL is extracted
 * purely on-device during the disposable CAS session without any external backend.
 */
object AdeGwtExtractor {

    private const val EDT_DIRECT_INDEX_URL = "https://edt.univ-lyon1.fr/direct/index.jsp"
    private const val EDT_MYPLANNING_URL = "https://edt.univ-lyon1.fr/direct/myplanning.jsp"
    private const val EDT_PORTAL_URL = "https://edt.univ-lyon1.fr/portal/index.html"
    private const val EDT_GWT_BASE = "https://edt.univ-lyon1.fr/direct/gwtdirectplanning/"

    private data class GwtConfig(
        val permutation: String = "16F5CC902B1A55BF567E5E1F1B02C0D1",
        val myPlanningStrong: String = "E3E2173A11FF04C6E8A538A7E7A002AF",
        val directPlanningStrong: String = "AF8E80FD952FAE1F1E1D64FCA0763541",
        val webClientStrong: String = "5EB99F51B592E97DD3B5315B286394D6"
    )

    private data class GwtParsed(
        val tokens: List<String>,
        val stringTable: List<String>
    )

    private class EphemeralCookieJar : CookieJar {
        private val store = mutableListOf<Cookie>()

        fun seedHeader(domain: String, path: String, cookieHeader: String?) {
            if (cookieHeader.isNullOrBlank()) return
            for (part in cookieHeader.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (name.isEmpty()) continue
                val cookie = Cookie.Builder()
                    .domain(domain)
                    .path(path)
                    .name(name)
                    .value(value)
                    .secure()
                    .build()
                setCookie(cookie)
            }
        }

        private fun setCookie(cookie: Cookie) {
            store.removeAll { it.domain == cookie.domain && it.path == cookie.path && it.name == cookie.name }
            if (cookie.value.isNotBlank() && cookie.value != "\"\"") {
                store.add(cookie)
            }
        }

        fun clearPath(domain: String, pathPrefix: String) {
            store.removeAll {
                it.domain.equals(domain, ignoreCase = true) &&
                    (it.path == pathPrefix || it.path.startsWith("$pathPrefix/"))
            }
        }

        fun hasCookie(name: String): Boolean = store.any { it.name == name }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (!DomainPolicy.isAllowedLyon1Host(url.host)) return
            for (c in cookies) {
                setCookie(c)
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            if (!DomainPolicy.isAllowedLyon1Host(url.host)) return emptyList()
            return store.filter { it.matches(url) }.sortedByDescending { it.path.length }
        }
    }

    private val GWT_B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_$"

    private fun encodeGwtLong(num: Long): String {
        if (num == 0L) return "A"
        var n = num
        val out = StringBuilder()
        while (n > 0L) {
            out.insert(0, GWT_B64[(n and 63L).toInt()])
            n = n ushr 6
        }
        return out.toString()
    }

    private fun getAcademicDateBounds(): Pair<String, String> {
        val cal = Calendar.getInstance()
        val year = if (cal.get(Calendar.MONTH) >= Calendar.AUGUST) {
            cal.get(Calendar.YEAR)
        } else {
            cal.get(Calendar.YEAR) - 1
        }
        return Pair("$year-08-18", "${year + 1}-08-01")
    }

    fun buildAdeIcsUrl(resourceIds: String, projectId: String = "1"): String {
        val (firstDate, lastDate) = getAcademicDateBounds()
        val encRes = URLEncoder.encode(resourceIds, "UTF-8")
        val encProj = URLEncoder.encode(projectId, "UTF-8")
        return "https://edt.univ-lyon1.fr/jsp/custom/modules/plannings/anonymous_cal.jsp" +
            "?resources=$encRes&projectId=$encProj&calType=ical&firstDate=$firstDate&lastDate=$lastDate"
    }

    fun discoverStudentCalendar(
        edtDirectCookieHeader: String?,
        edtRootCookieHeader: String?,
        casCookieHeader: String?,
        currentPageUrl: String?,
        currentPageHtml: String?
    ): AdeDiscoveryResult? {
        val jar = EphemeralCookieJar().apply {
            seedHeader("edt.univ-lyon1.fr", "/", edtRootCookieHeader)
            seedHeader("edt.univ-lyon1.fr", "/direct", edtDirectCookieHeader)
            seedHeader("cas.univ-lyon1.fr", "/cas", casCookieHeader)
            seedHeader("cas.univ-lyon1.fr", "/", casCookieHeader)
        }

        val client = OkHttpClient.Builder()
            .cookieJar(jar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()

        // 0. Direct hints in current HTML if already present
        if (!currentPageHtml.isNullOrBlank()) {
            val directMatch = Regex(
                """https?://(?:edt|adelb)\.univ-lyon1\.fr/jsp/custom/modules/plannings/(?:anonymous_cal|direct_cal)\.jsp[^\s"'<>]+""",
                RegexOption.IGNORE_CASE
            ).find(currentPageHtml)
            if (directMatch != null) {
                val url = directMatch.value.replace("&amp;", "&")
                val ics = fetchIcsWithFallback(client, url)
                if (ics != null) {
                    val proj = Regex("projectId=(\\d+)").find(url)?.groupValues?.get(1) ?: "1"
                    val res = Regex("resources=([0-9,]+)").find(url)?.groupValues?.get(1) ?: ""
                    return AdeDiscoveryResult(url, ics, proj, res)
                }
            }
        }

        val cfg = fetchGwtConfig(client)

        val candidatePages = listOf(EDT_DIRECT_INDEX_URL, EDT_MYPLANNING_URL)
        for (targetPage in candidatePages) {
            try {
                val discovery = tryDiscoverOnPage(client, jar, cfg, targetPage, currentPageUrl)
                if (discovery != null) return discovery
            } catch (e: Exception) {
                SafeLog.w("ADE GWT discovery attempt failed: ${e.javaClass.simpleName}")
            }
        }

        // Fallback: check /portal/index.html for embedded resources or anonymous_cal.jsp
        try {
            val portalRes = httpGet(client, EDT_PORTAL_URL)
            if (portalRes != null && !portalRes.first.contains("cas.univ-lyon1.fr")) {
                val html = portalRes.second
                val directMatch = Regex(
                    """https?://(?:edt|adelb)\.univ-lyon1\.fr/jsp/custom/modules/plannings/(?:anonymous_cal|direct_cal)\.jsp[^\s"'<>]+""",
                    RegexOption.IGNORE_CASE
                ).find(html)
                if (directMatch != null) {
                    val url = directMatch.value.replace("&amp;", "&")
                    val ics = fetchIcsWithFallback(client, url)
                    if (ics != null) {
                        val proj = Regex("projectId=(\\d+)").find(url)?.groupValues?.get(1) ?: "1"
                        val res = Regex("resources=([0-9,]+)").find(url)?.groupValues?.get(1) ?: ""
                        return AdeDiscoveryResult(url, ics, proj, res)
                    }
                }
                val resMatch = Regex("resources=([0-9,]+)").find(html)?.groupValues?.get(1)
                if (!resMatch.isNullOrBlank()) {
                    val proj = Regex("projectId=(\\d+)").find(html)?.groupValues?.get(1) ?: "1"
                    val url = buildAdeIcsUrl(resMatch, proj)
                    val ics = fetchIcsWithFallback(client, url)
                    if (ics != null) {
                        return AdeDiscoveryResult(url, ics, proj, resMatch)
                    }
                }
            }
        } catch (_: Exception) {
        }

        return null
    }

    private fun tryDiscoverOnPage(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        targetPageUrl: String,
        currentWebViewUrl: String?
    ): AdeDiscoveryResult? {
        val pagePair = httpGet(client, targetPageUrl) ?: return null
        var finalUrl = pagePair.first
        if (finalUrl.contains("cas.univ-lyon1.fr/cas/login")) return null

        var ticket = extractTicket(finalUrl) ?: extractTicket(currentWebViewUrl)
        var clientIdToken = encodeGwtLong(System.currentTimeMillis())
        var isSso = checkIsSsoConnected(client, cfg, clientIdToken, finalUrl)

        if (!isSso && ticket == null && jar.hasCookie("TGC")) {
            jar.clearPath("edt.univ-lyon1.fr", "/direct")
            val refreshed = httpGet(client, targetPageUrl)
            if (refreshed != null && !refreshed.first.contains("cas.univ-lyon1.fr/cas/login")) {
                finalUrl = refreshed.first
                ticket = extractTicket(finalUrl)
                clientIdToken = encodeGwtLong(System.currentTimeMillis() + 1)
                isSso = checkIsSsoConnected(client, cfg, clientIdToken, finalUrl)
            }
        }

        val isMyPlanning = targetPageUrl.contains("myplanning", ignoreCase = true)
        val primaryProxy = if (isMyPlanning) "MyPlanningClientServiceProxy" else "WebClientServiceProxy"
        val secondaryProxy = if (isMyPlanning) "WebClientServiceProxy" else "MyPlanningClientServiceProxy"

        data class LoginVariant(val proxy: String, val eFlag: String, val t: Pair<String, String>?)

        val variants = mutableListOf<LoginVariant>()
        if (isSso) {
            variants.add(LoginVariant(primaryProxy, "1", null))
            variants.add(LoginVariant(secondaryProxy, "1", null))
        }
        if (ticket != null) {
            variants.add(LoginVariant(primaryProxy, "0", ticket))
            variants.add(LoginVariant(secondaryProxy, "0", ticket))
        }
        if (!isSso) {
            variants.add(LoginVariant(primaryProxy, "1", null))
            variants.add(LoginVariant(secondaryProxy, "1", null))
        }

        var loginParsed: GwtParsed? = null
        for (v in variants) {
            val payload = buildDirectLoginPayload(cfg, clientIdToken, v.proxy, v.eFlag, v.t)
            val resp = callGwtRpc(client, cfg, v.proxy, payload, finalUrl) ?: continue
            val parsed = parseGwtResponse(resp) ?: continue
            val hasErr = parsed.stringTable.any {
                !it.startsWith("com.adesoft.") &&
                    Regex("^Msg(InvalidLogin|LoginError|NoProject|SessionExpired)", RegexOption.IGNORE_CASE).containsMatchIn(it)
            }
            if (!hasErr) {
                loginParsed = parsed
                break
            }
        }

        if (loginParsed == null) return null

        val discoveredProjects = extractProjectsFromLoginResponse(loginParsed).toMutableList()
        val projListPayload = listOf(
            "7", "0", "5",
            EDT_GWT_BASE,
            cfg.webClientStrong,
            "com.adesoft.gwt.core.client.rpc.WebClientServiceProxy",
            "method4getProjectList",
            "J",
            "1", "2", "3", "4", "1", "5",
            clientIdToken, ""
        ).joinToString("|")
        callGwtRpc(client, cfg, "WebClientServiceProxy", projListPayload, finalUrl)
            ?.let { parseGwtResponse(it) }
            ?.let { parsedProj ->
                for (p in extractProjectsFromProjectList(parsedProj)) {
                    if (discoveredProjects.none { it.first == p.first }) {
                        discoveredProjects.add(p)
                    }
                }
            }

        val cal = Calendar.getInstance()
        val acadStart = if (cal.get(Calendar.MONTH) >= Calendar.AUGUST) cal.get(Calendar.YEAR) else cal.get(Calendar.YEAR) - 1
        val yearTag = "$acadStart-${acadStart + 1}"

        val orderedProjectIds = mutableListOf<String>()
        for ((id, name) in discoveredProjects) {
            if (name.contains(yearTag) && !orderedProjectIds.contains(id)) orderedProjectIds.add(id)
        }
        if (!orderedProjectIds.contains("1")) orderedProjectIds.add("1")
        for ((id, _) in discoveredProjects) {
            if (!orderedProjectIds.contains(id)) orderedProjectIds.add(id)
        }

        for (projectId in orderedProjectIds.take(4)) {
            callLoadProject(client, cfg, clientIdToken, projectId, finalUrl)

            val linkedPayload = listOf(
                "7", "0", "5",
                EDT_GWT_BASE,
                cfg.directPlanningStrong,
                "com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy",
                "method16getLinkedResource",
                "J",
                "1", "2", "3", "4", "1", "5",
                clientIdToken, ""
            ).joinToString("|")
            val linkedRaw = callGwtRpc(client, cfg, "DirectPlanningServiceProxy", linkedPayload, finalUrl)
            val linkedParsed = linkedRaw?.let { parseGwtResponse(it) } ?: continue
            val resourceId = linkedParsed.tokens.firstOrNull {
                Regex("^\\d{3,7}$").matches(it) && (it.toIntOrNull() ?: 0) > 100
            } ?: continue

            val icsUrl = buildAdeIcsUrl(resourceId, projectId)
            val icsContent = fetchIcsWithFallback(client, icsUrl)
            if (icsContent != null) {
                return AdeDiscoveryResult(
                    icsUrl = icsUrl,
                    icsContent = icsContent,
                    projectId = projectId,
                    resourceId = resourceId
                )
            }
        }

        return null
    }

    private fun fetchIcsWithFallback(authedClient: OkHttpClient, url: String): String? {
        if (!DomainPolicy.isAllowedLyon1Url(url)) return null
        // 1. Prefer anonymous fetch without cookies so WorkManager can refresh cleanly offline of CAS
        val anonRes = Lyon1HttpClient.fetchLyon1Feed(url)
        if (anonRes is FetchResult.Success &&
            anonRes.body.contains("BEGIN:VCALENDAR", ignoreCase = true) &&
            anonRes.body.contains("BEGIN:VEVENT", ignoreCase = true)
        ) {
            return anonRes.body
        }
        // 2. Fallback with ephemeral session cookies if anonymous_cal lacked VEVENT
        val pair = httpGet(authedClient, url)
        if (pair != null && pair.second.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
            if (pair.second.contains("BEGIN:VEVENT", ignoreCase = true) ||
                anonRes !is FetchResult.Success
            ) {
                return pair.second
            }
        }
        return if (anonRes is FetchResult.Success &&
            anonRes.body.contains("BEGIN:VCALENDAR", ignoreCase = true)
        ) {
            anonRes.body
        } else {
            null
        }
    }

    private fun fetchGwtConfig(client: OkHttpClient): GwtConfig {
        val fallback = GwtConfig()
        return try {
            val nocache = httpGet(client, EDT_GWT_BASE + "gwtdirectplanning.nocache.js")?.second ?: return fallback
            val perm = Regex("""['"]([A-F0-9]{32})['"]""").find(nocache)?.groupValues?.get(1) ?: return fallback
            val cacheHtml = httpGet(client, "$EDT_GWT_BASE$perm.cache.html")?.second ?: return fallback
            val mp = Regex("""'MyPlanningClientServiceProxy','([A-F0-9]{32})'""").find(cacheHtml)?.groupValues?.get(1)
            val dp = Regex("""'DirectPlanningServiceProxy','([A-F0-9]{32})'""").find(cacheHtml)?.groupValues?.get(1)
            val wc = Regex("""'WebClientServiceProxy','([A-F0-9]{32})'""").find(cacheHtml)?.groupValues?.get(1)
            GwtConfig(
                permutation = perm,
                myPlanningStrong = mp ?: fallback.myPlanningStrong,
                directPlanningStrong = dp ?: fallback.directPlanningStrong,
                webClientStrong = wc ?: fallback.webClientStrong
            )
        } catch (_: Exception) {
            fallback
        }
    }

    private fun extractTicket(urlStr: String?): Pair<String, String>? {
        if (urlStr.isNullOrBlank()) return null
        return try {
            val httpUrl = urlStr.toHttpUrlOrNull() ?: return null
            val ticket = httpUrl.queryParameter("ticket") ?: return null
            val query = httpUrl.encodedQuery?.let { "?$it" } ?: "?ticket=$ticket"
            Pair(ticket, query)
        } catch (_: Exception) {
            null
        }
    }

    private fun buildDirectLoginPayload(
        cfg: GwtConfig,
        clientIdToken: String,
        proxy: String,
        eFlag: String,
        ticketPair: Pair<String, String>?
    ): String {
        val isWebClient = proxy == "WebClientServiceProxy"
        val strongName = if (isWebClient) cfg.webClientStrong else cfg.myPlanningStrong
        val serviceIface = if (isWebClient) {
            "com.adesoft.gwt.core.client.rpc.WebClientServiceProxy"
        } else {
            "com.adesoft.gwt.directplan.client.rpc.MyPlanningClientServiceProxy"
        }

        val strings = mutableListOf(
            EDT_GWT_BASE,
            strongName,
            serviceIface,
            "method1login",
            "J",
            "com.adesoft.gwt.core.client.rpc.data.LoginRequest/3705388826",
            "java.lang.String/2004016611",
            "com.adesoft.gwt.directplan.client.rpc.data.DirectLoginRequest/635437471",
            "",
            "en"
        )

        var jIdx = "0"
        var kIdx = "0"
        if (ticketPair != null) {
            strings.add(ticketPair.second)
            jIdx = strings.size.toString()
            strings.add(ticketPair.first)
            kIdx = strings.size.toString()
        }

        val parts = mutableListOf("7", "0", strings.size.toString())
        parts.addAll(strings)
        parts.addAll(
            listOf(
                "1", "2", "3", "4", "3", "5", "6", "7",
                clientIdToken,
                "8", "0", "0", "0", "1", eFlag, "9", "9", "-1", jIdx, kIdx,
                "10", ""
            )
        )
        return parts.joinToString("|")
    }

    private fun checkIsSsoConnected(
        client: OkHttpClient,
        cfg: GwtConfig,
        clientIdToken: String,
        referer: String
    ): Boolean {
        val payload = listOf(
            "7", "0", "5",
            EDT_GWT_BASE,
            cfg.webClientStrong,
            "com.adesoft.gwt.core.client.rpc.WebClientServiceProxy",
            "method39isSsoConnected",
            "J",
            "1", "2", "3", "4", "1", "5",
            clientIdToken, ""
        ).joinToString("|")
        val resp = callGwtRpc(client, cfg, "WebClientServiceProxy", payload, referer) ?: return false
        val parsed = parseGwtResponse(resp) ?: return false
        return parsed.tokens.firstOrNull() == "1"
    }

    private fun callLoadProject(
        client: OkHttpClient,
        cfg: GwtConfig,
        clientIdToken: String,
        projectId: String,
        referer: String
    ) {
        val safeId = if (Regex("^\\d{1,6}$").matches(projectId)) projectId else "1"
        val wcPayload = listOf(
            "7", "0", "7",
            EDT_GWT_BASE,
            cfg.webClientStrong,
            "com.adesoft.gwt.core.client.rpc.WebClientServiceProxy",
            "method6loadProject",
            "J", "I", "Z",
            "1", "2", "3", "4", "3", "5", "6", "7",
            clientIdToken, safeId, "0", ""
        ).joinToString("|")
        callGwtRpc(client, cfg, "WebClientServiceProxy", wcPayload, referer)

        val dpPayload = listOf(
            "7", "0", "7",
            EDT_GWT_BASE,
            cfg.directPlanningStrong,
            "com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy",
            "method13loadProject",
            "J", "I", "Z",
            "1", "2", "3", "4", "3", "5", "6", "7",
            clientIdToken, safeId, "1", ""
        ).joinToString("|")
        callGwtRpc(client, cfg, "DirectPlanningServiceProxy", dpPayload, referer)
    }

    private fun parseGwtResponse(text: String): GwtParsed? {
        if (!text.startsWith("//OK[")) return null
        return try {
            val inner = text.substring(4)
            val tableRegex = Regex(""",(\[(?:"(?:\\.|[^"\\])*"(?:,"(?:\\.|[^"\\])*")*)?\]),\d+,\d+\]$""")
            val tableMatch = tableRegex.find(inner)
            val rawTable = tableMatch?.groupValues?.get(1)
            val stringTable = if (rawTable != null) {
                val safeJson = rawTable.replace(Regex("""\\(\\|x([0-9a-fA-F]{2})|')""")) { mr ->
                    val esc = mr.groupValues[1]
                    val hex = mr.groupValues[2]
                    when {
                        esc == "\\" -> "\\\\"
                        hex.isNotEmpty() -> "\\u00$hex"
                        esc == "'" -> "'"
                        else -> mr.value
                    }
                }
                val arr = JSONArray(safeJson)
                List(arr.length()) { idx -> arr.optString(idx, "") }
            } else {
                emptyList()
            }

            val prefixStr = if (tableMatch != null) {
                inner.substring(1, inner.length - tableMatch.value.length)
            } else {
                inner.substring(1, inner.length - 1)
            }
            val tokens = if (prefixStr.isBlank()) emptyList() else prefixStr.split(',').map { it.trim() }
            GwtParsed(tokens, stringTable)
        } catch (_: Exception) {
            null
        }
    }

    private fun extractProjectsFromProjectList(parsed: GwtParsed): List<Pair<String, String>> {
        val projects = mutableListOf<Pair<String, String>>()
        val projTypeIdx = parsed.stringTable.indexOfFirst { it.contains("rpc.data.Project/") } + 1
        if (projTypeIdx <= 0) return projects
        for (i in 2 until parsed.tokens.size) {
            if (parsed.tokens[i].toIntOrNull() == projTypeIdx) {
                val idNum = parsed.tokens[i - 1].toIntOrNull() ?: continue
                val nameIdx = parsed.tokens[i - 2].toIntOrNull() ?: 0
                val name = if (nameIdx in 1..parsed.stringTable.size) parsed.stringTable[nameIdx - 1] else ""
                if (idNum in 0..9999) {
                    projects.add(Pair(idNum.toString(), name))
                }
            }
        }
        return projects
    }

    private fun extractProjectsFromLoginResponse(parsed: GwtParsed): List<Pair<String, String>> {
        val projects = mutableListOf<Pair<String, String>>()
        val ppIdx = parsed.stringTable.indexOfFirst { it.contains("ProjectParameter/") } + 1
        if (ppIdx <= 0) return projects
        for (i in parsed.tokens.indices) {
            if (parsed.tokens[i].toIntOrNull() == ppIdx) {
                var name = ""
                for (j in maxOf(0, i - 14) until i) {
                    val idx = parsed.tokens[j].toIntOrNull()
                    if (idx != null && idx in 1..parsed.stringTable.size) {
                        val s = parsed.stringTable[idx - 1]
                        if (!s.startsWith("com.") && !s.startsWith("java.") && s.length >= 2) {
                            name = s
                        }
                    }
                }
                for (j in maxOf(0, i - 14) until i) {
                    val valStr = parsed.tokens[j]
                    if (Regex("^\\d{1,3}$").matches(valStr)) {
                        val num = valStr.toIntOrNull() ?: continue
                        if (num in 0..200 && num != ppIdx && projects.none { it.first == num.toString() }) {
                            projects.add(Pair(num.toString(), name))
                            break
                        }
                    }
                }
            }
        }
        return projects
    }

    private fun callGwtRpc(
        client: OkHttpClient,
        cfg: GwtConfig,
        proxyName: String,
        payload: String,
        referer: String
    ): String? {
        return try {
            val req = Request.Builder()
                .url(EDT_GWT_BASE + proxyName)
                .header("User-Agent", DomainPolicy.USER_AGENT)
                .header("Content-Type", "text/x-gwt-rpc; charset=UTF-8")
                .header("X-GWT-Permutation", cfg.permutation)
                .header("X-GWT-Module-Base", EDT_GWT_BASE)
                .header("Origin", "https://edt.univ-lyon1.fr")
                .header("Referer", referer)
                .post(payload.toRequestBody("text/x-gwt-rpc; charset=UTF-8".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (!DomainPolicy.isAllowedLyon1Host(resp.request.url.host)) return null
                resp.body?.string()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(client: OkHttpClient, url: String): Pair<String, String>? {
        if (!DomainPolicy.isAllowedLyon1Url(url)) return null
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", DomainPolicy.USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,text/calendar,*/*")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!DomainPolicy.isAllowedLyon1Host(resp.request.url.host)) return null
                Pair(resp.request.url.toString(), resp.body?.string() ?: "")
            }
        } catch (_: Exception) {
            null
        }
    }
}
