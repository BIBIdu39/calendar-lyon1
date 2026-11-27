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
import java.util.Locale
import java.util.concurrent.TimeUnit

data class AdeDiscoveryResult(
    val icsUrl: String,
    val icsContent: String,
    val projectId: String,
    val resourceId: String,
    val source: String = "linked"
)

/**
 * Native Kotlin port of the Lyon 1 ADE Direct Planning GWT-RPC discovery protocol
 * (mirroring api/lyon1-core.js) so the student's anonymous_cal.jsp URL is extracted
 * purely on-device during the disposable CAS session without any external backend.
 */
object AdeGwtExtractor {

    private const val CAS_LOGIN_URL = "https://cas.univ-lyon1.fr/cas/login"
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

    private data class RedirectPageResult(
        val finalUrl: String,
        val body: String,
        val hops: List<String>
    )

    private data class AdeFolder(
        val id: Int?,
        val name: String,
        val category: String,
        val leaves: List<AdeLeaf>,
        val subfolders: List<AdeFolder>
    )

    private data class AdeLeaf(
        val id: Int?,
        val name: String,
        val category: String
    )

    private data class ResourceCandidate(
        val id: String,
        val name: String,
        val score: Int
    )

    /**
     * Path-aware, deduplicating CookieJar matching api/lyon1-core.js RFC 6265 headerFor behavior
     * so TGC/JSESSIONID cookies on different paths never send duplicates.
     */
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
            val sorted = store.filter { it.matches(url) }.sortedByDescending { it.path.length }
            val seen = HashSet<String>()
            val deduped = ArrayList<Cookie>(sorted.size)
            for (c in sorted) {
                if (seen.add(c.name)) {
                    deduped.add(c)
                }
            }
            return deduped
        }
    }

    private const val GWT_B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_$"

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

    fun buildCasServiceUrl(targetPageUrl: String): String {
        val encoded = URLEncoder.encode(targetPageUrl, "UTF-8")
        return "$CAS_LOGIN_URL?service=$encoded"
    }

    /**
     * Extract candidate student group tokens from Tomuss HTML so ADE search can locate
     * group timetables when individual student accounts have no direct linked resource ID.
     */
    fun extractTomussGroupsFromHtml(html: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        val matches = Regex("""\b(G\d+S\d+[A-Z]?|G\d+[A-Z]|TP[A-Z0-9]{1,3}|TD\s*\d+)\b""")
            .findAll(html)
            .map { it.groupValues[1].trim() }
            .distinct()
            .sortedWith(
                compareByDescending<String> { it.matches(Regex("^G\\d+S\\d+[A-Z]$")) }
                    .thenByDescending { it.matches(Regex("^G\\d+S\\d+$")) }
                    .thenByDescending { it.length }
            )
            .take(8)
            .toList()
        return matches
    }

    fun discoverStudentCalendar(
        edtDirectCookieHeader: String?,
        edtRootCookieHeader: String?,
        casCookieHeader: String?,
        currentPageUrl: String?,
        currentPageHtml: String?,
        hintGroups: List<String> = emptyList()
    ): AdeDiscoveryResult? {
        val jar = EphemeralCookieJar().apply {
            seedHeader("edt.univ-lyon1.fr", "/", edtRootCookieHeader)
            seedHeader("edt.univ-lyon1.fr", "/direct", edtDirectCookieHeader)
            // Seed CAS TGC once under /cas so CookieJar never emits duplicate Cookie names
            seedHeader("cas.univ-lyon1.fr", "/cas", casCookieHeader)
        }

        val client = OkHttpClient.Builder()
            .cookieJar(jar)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        // 0. Direct hints in current HTML if already present
        if (!currentPageHtml.isNullOrBlank()) {
            val directMatch = Regex(
                """https?://(?:edt|adelb)\.univ-lyon1\.fr/jsp/custom/modules/plannings/(?:anonymous_cal|direct_cal)\.jsp[^\s"'<>]+""",
                RegexOption.IGNORE_CASE
            ).find(currentPageHtml)
            if (directMatch != null) {
                val url = DomainPolicy.normalizeCalendarUrl(directMatch.value)
                val ics = fetchIcsWithFallback(client, jar, url, requireEvents = true)
                if (ics != null) {
                    val proj = Regex("projectId=(\\d+)").find(url)?.groupValues?.get(1) ?: "1"
                    val res = Regex("resources=([0-9,]+)").find(url)?.groupValues?.get(1) ?: ""
                    return AdeDiscoveryResult(url, ics, proj, res, source = "html_hint")
                }
            }
        }

        val cfg = fetchGwtConfig(client, jar)

        val candidatePages = listOf(EDT_DIRECT_INDEX_URL, EDT_MYPLANNING_URL)
        for (targetPage in candidatePages) {
            try {
                val discovery = tryDiscoverOnPage(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    targetPageUrl = targetPage,
                    currentWebViewUrl = currentPageUrl,
                    hintGroups = hintGroups
                )
                if (discovery != null) return discovery
            } catch (e: Exception) {
                SafeLog.w("ADE GWT discovery attempt failed: ${e.javaClass.simpleName}")
            }
        }

        // Fallback: check /portal/index.html via CAS-authenticated redirects
        try {
            val portalEntry = if (jar.hasCookie("TGC")) buildCasServiceUrl(EDT_PORTAL_URL) else EDT_PORTAL_URL
            val portalRes = fetchWithRedirects(client, jar, portalEntry)
            if (portalRes != null && !portalRes.finalUrl.contains("cas.univ-lyon1.fr")) {
                val html = portalRes.body
                val directMatch = Regex(
                    """https?://(?:edt|adelb)\.univ-lyon1\.fr/jsp/custom/modules/plannings/(?:anonymous_cal|direct_cal)\.jsp[^\s"'<>]+""",
                    RegexOption.IGNORE_CASE
                ).find(html)
                if (directMatch != null) {
                    val url = DomainPolicy.normalizeCalendarUrl(directMatch.value)
                    val ics = fetchIcsWithFallback(client, jar, url, requireEvents = true)
                    if (ics != null) {
                        val proj = Regex("projectId=(\\d+)").find(url)?.groupValues?.get(1) ?: "1"
                        val res = Regex("resources=([0-9,]+)").find(url)?.groupValues?.get(1) ?: ""
                        return AdeDiscoveryResult(url, ics, proj, res, source = "portal")
                    }
                }
                val resMatch = Regex("resources=([0-9,]+)").find(html)?.groupValues?.get(1)
                if (!resMatch.isNullOrBlank()) {
                    val proj = Regex("projectId=(\\d+)").find(html)?.groupValues?.get(1) ?: "1"
                    val url = buildAdeIcsUrl(resMatch, proj)
                    val ics = fetchIcsWithFallback(client, jar, url, requireEvents = true)
                    if (ics != null) {
                        return AdeDiscoveryResult(url, ics, proj, resMatch, source = "portal")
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
        currentWebViewUrl: String?,
        hintGroups: List<String>
    ): AdeDiscoveryResult? {
        // Always mint a fresh CAS service ticket when TGC is present so we preserve ?ticket=ST-... in hops
        val initialEntryUrl = if (jar.hasCookie("TGC")) {
            buildCasServiceUrl(targetPageUrl)
        } else {
            targetPageUrl
        }
        var pageRes = fetchWithRedirects(client, jar, initialEntryUrl) ?: return null
        if (pageRes.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) return null

        var ticket = extractTicket(pageRes) ?: extractTicketFromUrl(currentWebViewUrl)
        var clientIdToken = encodeGwtLong(System.currentTimeMillis())
        var isSso = checkIsSsoConnected(client, jar, cfg, clientIdToken, pageRes.finalUrl)

        if (!isSso && ticket == null && jar.hasCookie("TGC")) {
            jar.clearPath("edt.univ-lyon1.fr", "/direct")
            val refreshed = fetchWithRedirects(client, jar, buildCasServiceUrl(targetPageUrl))
            if (refreshed != null && !refreshed.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) {
                pageRes = refreshed
                ticket = extractTicket(pageRes)
                clientIdToken = encodeGwtLong(System.currentTimeMillis() + 1)
                isSso = checkIsSsoConnected(client, jar, cfg, clientIdToken, pageRes.finalUrl)
            }
        }

        val finalUrl = pageRes.finalUrl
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
            val resp = callGwtRpc(client, jar, cfg, v.proxy, payload, finalUrl) ?: continue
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
        callGwtRpc(client, jar, cfg, "WebClientServiceProxy", projListPayload, finalUrl)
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
        for (id in listOf("1", "0", "2", "3")) {
            if (discoveredProjects.any { it.first == id } && !orderedProjectIds.contains(id)) {
                orderedProjectIds.add(id)
            }
        }
        for ((id, _) in discoveredProjects) {
            if (!orderedProjectIds.contains(id)) orderedProjectIds.add(id)
        }
        if (orderedProjectIds.isEmpty()) orderedProjectIds.addAll(listOf("1", "0", "2", "3"))

        val triedProjects = orderedProjectIds.take(8)
        for (projectId in triedProjects) {
            callLoadProject(client, jar, cfg, clientIdToken, projectId, finalUrl)

            // Strategy A: Student's own linked resource ID (requires real VEVENTs!)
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
            val linkedRaw = callGwtRpc(client, jar, cfg, "DirectPlanningServiceProxy", linkedPayload, finalUrl)
            val linkedParsed = linkedRaw?.let { parseGwtResponse(it) }
            val resourceId = linkedParsed?.tokens?.firstOrNull {
                Regex("^\\d{3,7}$").matches(it) && (it.toIntOrNull() ?: 0) > 100
            }
            if (resourceId != null) {
                val icsUrl = buildAdeIcsUrl(resourceId, projectId)
                val icsContent = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
                if (icsContent != null) {
                    return AdeDiscoveryResult(
                        icsUrl = icsUrl,
                        icsContent = icsContent,
                        projectId = projectId,
                        resourceId = resourceId,
                        source = "linked"
                    )
                }
            }

            // Strategy B: Search student's Tomuss groups (e.g., G1S1B, G1S2B) in Trainees folder (-1)
            if (hintGroups.isNotEmpty()) {
                val groupResult = searchGroupScheduleInProject(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    clientIdToken = clientIdToken,
                    projectId = projectId,
                    referer = finalUrl,
                    hintGroups = hintGroups
                )
                if (groupResult != null) return groupResult
            }
        }

        return null
    }

    private fun searchGroupScheduleInProject(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        projectId: String,
        referer: String,
        hintGroups: List<String>
    ): AdeDiscoveryResult? {
        for (groupName in hintGroups.take(4)) {
            val searchStr = buildAdeSearchString(groupName)
            val payload = listOf(
                "7", "0", "7",
                EDT_GWT_BASE,
                cfg.directPlanningStrong,
                "com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy",
                "method12searchResource",
                "J",
                "java.lang.String/2004016611",
                searchStr,
                "1", "2", "3", "4", "2", "5", "6",
                clientIdToken,
                "7", ""
            ).joinToString("|")

            val raw = callGwtRpc(client, jar, cfg, "DirectPlanningServiceProxy", payload, referer) ?: continue
            val parsed = parseGwtResponse(raw) ?: continue
            val candidates = extractTraineeCandidatesFromSearch(parsed, groupName)
            for (cand in candidates.take(4)) {
                val icsUrl = buildAdeIcsUrl(cand.id, projectId)
                val ics = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
                if (ics != null) {
                    return AdeDiscoveryResult(
                        icsUrl = icsUrl,
                        icsContent = ics,
                        projectId = projectId,
                        resourceId = cand.id,
                        source = "group_search"
                    )
                }
            }
        }
        return null
    }

    private fun buildAdeSearchString(query: String): String {
        val escaped = query.trim().replace("\"", "&quot;")
        return "[1]{\"StringField\"\"NAME\"\"\"\"$escaped\"\"false\"\"true\"\"true\"\"true\"\"2147483647\"\"false\"[0]\"CONTAINS\"\"false\"\"false\"\"0\""
    }

    private class AdeCursor(val str: String, var i: Int = 0) {
        fun readHeader(): Boolean {
            if (i >= str.length || str[i] != '{') throw IllegalArgumentException("Expected { at $i")
            i++
            if (i < str.length && str[i] == '}') {
                i++
                return true
            }
            return false
        }

        fun readQuotedRaw(): String {
            if (i >= str.length || str[i] != '"') throw IllegalArgumentException("Expected \" at $i")
            val start = i + 1
            val end = str.indexOf('"', start)
            if (end == -1) throw IllegalArgumentException("Unterminated \" at $i")
            i = end + 1
            return str.substring(start, end)
        }

        fun readString(): String = readQuotedRaw().replace("&quot;", "\"")

        fun readInt(): Int? {
            val r = readQuotedRaw()
            return if (r.isEmpty()) null else r.toIntOrNull()
        }

        fun readBool(): Boolean = readQuotedRaw().equals("true", ignoreCase = true)

        fun readCount(): Int {
            if (i >= str.length || str[i] != '[') throw IllegalArgumentException("Expected [ at $i")
            val close = str.indexOf(']', i + 1)
            if (close == -1) throw IllegalArgumentException("Unterminated [ at $i")
            val n = str.substring(i + 1, close).toIntOrNull() ?: 0
            i = close + 1
            return n
        }
    }

    private fun parseAdeSearchResultFolder(rawStr: String): AdeFolder? {
        if (!rawStr.startsWith("{")) return null
        return try {
            readSearchFolder(AdeCursor(rawStr))
        } catch (_: Exception) {
            null
        }
    }

    private fun readResourceBase(cur: AdeCursor): Triple<Int?, String, String> {
        cur.readHeader()
        val id = cur.readInt()
        cur.readBool() // isFolder
        cur.readInt(); cur.readInt(); cur.readInt(); cur.readInt(); cur.readInt()
        cur.readBool()
        val fieldCount = cur.readCount()
        var foundName = ""
        for (fIdx in 0 until fieldCount) {
            cur.readHeader()
            cur.readString() // type
            val key = cur.readString()
            cur.readString() // label
            val value = cur.readString()
            cur.readBool(); cur.readBool()
            if (key.equals("NAME", ignoreCase = true) && value.isNotBlank()) {
                foundName = value.trim()
            } else if (foundName.isEmpty() && value.isNotBlank()) {
                foundName = value.trim()
            }
        }
        val category = cur.readString().trim()
        val finalName = foundName.ifBlank { category }
        return Triple(id, finalName, category)
    }

    private fun readSearchLeaf(cur: AdeCursor): AdeLeaf {
        val (id, name, cat) = readResourceBase(cur)
        val extraCount = cur.readCount()
        for (k in 0 until extraCount) cur.readInt()
        return AdeLeaf(id, name, cat)
    }

    private fun readSearchFolder(cur: AdeCursor): AdeFolder {
        val (id, name, cat) = readResourceBase(cur)
        val leafCount = cur.readCount()
        val leaves = ArrayList<AdeLeaf>(leafCount)
        for (k in 0 until leafCount) leaves.add(readSearchLeaf(cur))
        val subCount = cur.readCount()
        val subfolders = ArrayList<AdeFolder>(subCount)
        for (k in 0 until subCount) subfolders.add(readSearchFolder(cur))
        return AdeFolder(id, name, cat, leaves, subfolders)
    }

    private fun extractTraineeCandidatesFromSearch(parsed: GwtParsed, queryGroup: String): List<ResourceCandidate> {
        val out = LinkedHashMap<String, ResourceCandidate>()
        val targetNorm = queryGroup.trim().uppercase(Locale.US)

        fun upsert(id: Int, name: String, score: Int) {
            if (id <= 100) return
            val key = id.toString()
            val prev = out[key]
            if (prev == null || score > prev.score) {
                out[key] = ResourceCandidate(key, name, score)
            }
        }

        fun walk(node: AdeFolder, rootBucket: Int) {
            val bucket = when (node.id) {
                -1, -2, -3 -> node.id
                else -> rootBucket
            }
            // Exclude Instructors (-2) and Classrooms (-3)
            if (bucket == -2 || bucket == -3) return

            for (leaf in node.leaves) {
                val lid = leaf.id ?: continue
                if (lid <= 100) continue
                val leafName = leaf.name.uppercase(Locale.US)
                var score = if (bucket == -1) 150 else 50
                if (leafName == targetNorm) score += 120
                else if (leafName.contains(targetNorm)) score += 70
                else if (leafName.isEmpty()) score += 40
                upsert(lid, leaf.name, score)
            }
            for (sub in node.subfolders) {
                walk(sub, bucket)
            }
        }

        for (raw in parsed.stringTable) {
            if (!raw.startsWith("{")) continue
            val folder = parseAdeSearchResultFolder(raw)
            if (folder != null) {
                walk(folder, 0)
            }
        }

        return out.values.sortedByDescending { it.score }
    }

    private fun fetchIcsWithFallback(
        authedClient: OkHttpClient,
        jar: EphemeralCookieJar,
        url: String,
        requireEvents: Boolean = true
    ): String? {
        if (!DomainPolicy.isAllowedLyon1Url(url)) return null
        fun matchesCriteria(body: String): Boolean {
            val hasCal = body.contains("BEGIN:VCALENDAR", ignoreCase = true)
            if (!hasCal) return false
            return !requireEvents || body.contains("BEGIN:VEVENT", ignoreCase = true)
        }

        // 1. Prefer anonymous fetch without cookies so WorkManager can refresh cleanly offline of CAS
        val anonRes = Lyon1HttpClient.fetchLyon1Feed(url)
        if (anonRes is FetchResult.Success && matchesCriteria(anonRes.body)) {
            return anonRes.body
        }

        // 2. Fallback with ephemeral session cookies if anonymous fetch failed or returned empty
        val res = fetchWithRedirects(
            client = authedClient,
            jar = jar,
            startUrl = url,
            acceptHeader = "text/calendar, text/plain, */*"
        )
        if (res != null && matchesCriteria(res.body)) {
            return res.body
        }
        return null
    }

    private fun fetchGwtConfig(client: OkHttpClient, jar: EphemeralCookieJar): GwtConfig {
        val fallback = GwtConfig()
        return try {
            val nocache = fetchWithRedirects(client, jar, EDT_GWT_BASE + "gwtdirectplanning.nocache.js")?.body ?: return fallback
            val perm = Regex("""['"]([A-F0-9]{32})['"]""").find(nocache)?.groupValues?.get(1) ?: return fallback
            val cacheHtml = fetchWithRedirects(client, jar, "$EDT_GWT_BASE$perm.cache.html")?.body ?: return fallback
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

    private fun extractTicket(pageRes: RedirectPageResult): Pair<String, String>? {
        extractTicketFromUrl(pageRes.finalUrl)?.let { return it }
        for (hopUrl in pageRes.hops) {
            extractTicketFromUrl(hopUrl)?.let { return it }
        }
        return null
    }

    private fun extractTicketFromUrl(urlStr: String?): Pair<String, String>? {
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
        jar: EphemeralCookieJar,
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
        val resp = callGwtRpc(client, jar, cfg, "WebClientServiceProxy", payload, referer) ?: return false
        val parsed = parseGwtResponse(resp) ?: return false
        return parsed.tokens.firstOrNull() == "1"
    }

    private fun callLoadProject(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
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
        callGwtRpc(client, jar, cfg, "WebClientServiceProxy", wcPayload, referer)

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
        callGwtRpc(client, jar, cfg, "DirectPlanningServiceProxy", dpPayload, referer)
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
        jar: EphemeralCookieJar,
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
                val parsedCookies = Cookie.parseAll(resp.request.url, resp.headers)
                if (parsedCookies.isNotEmpty()) jar.saveFromResponse(resp.request.url, parsedCookies)
                resp.body?.string()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchWithRedirects(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        startUrl: String,
        acceptHeader: String = "text/html,application/xhtml+xml,text/calendar,*/*",
        maxHops: Int = 10
    ): RedirectPageResult? {
        var currentUrl = startUrl
        val hops = mutableListOf<String>()

        for (hop in 0 until maxHops) {
            if (!DomainPolicy.isAllowedLyon1Url(currentUrl)) return null
            hops.add(currentUrl)

            val req = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", DomainPolicy.USER_AGENT)
                .header("Accept", acceptHeader)
                .build()

            try {
                var nextUrl: String? = null
                var terminalResult: RedirectPageResult? = null
                client.newCall(req).execute().use { resp ->
                    if (!DomainPolicy.isAllowedLyon1Host(resp.request.url.host)) return null
                    val parsedCookies = Cookie.parseAll(resp.request.url, resp.headers)
                    if (parsedCookies.isNotEmpty()) jar.saveFromResponse(resp.request.url, parsedCookies)

                    if (resp.code in 300..399) {
                        val loc = resp.header("Location")
                        if (loc.isNullOrBlank()) {
                            terminalResult = RedirectPageResult(currentUrl, "", hops)
                        } else {
                            val resolved = resp.request.url.resolve(loc)?.toString()
                            nextUrl = resolved
                        }
                    } else {
                        val body = resp.body?.string() ?: ""
                        terminalResult = RedirectPageResult(currentUrl, body, hops)
                    }
                }
                if (terminalResult != null) return terminalResult
                if (nextUrl == null) return null
                currentUrl = nextUrl!!
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }
}
