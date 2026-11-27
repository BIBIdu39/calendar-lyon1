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
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.TimeUnit

data class TomussStudentProfile(
    val groups: List<String> = emptyList(),
    val formation: String? = null,
    val departmentKeywords: List<String> = emptyList(),
    val semesterHint: String? = null,
    val ueCodes: List<String> = emptyList(),
    val teacherSurnames: List<String> = emptyList()
)

data class AdeDiscoveryResult(
    val icsUrl: String,
    val icsContent: String,
    val projectId: String,
    val resourceId: String,
    val source: String = "linked",
    val detectedGroup: String? = null,
    val detectedFormation: String? = null
)

data class AdeDiscoveryOutcome(
    val result: AdeDiscoveryResult?,
    val diagnostic: String
)

/**
 * Native Kotlin port of the Lyon 1 ADE Direct Planning GWT-RPC discovery protocol
 * with structured Tomuss profile extraction (group, class/department, UE codes, teachers)
 * to match and verify the student's timetable automatically without manual ADE UI interaction.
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

        fun hasCasSessionCookie(): Boolean = store.any {
            it.domain.equals("cas.univ-lyon1.fr", ignoreCase = true) && it.value.isNotBlank()
        }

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

    private fun normalizeAsciiUpper(text: String): String {
        val decomposed = Normalizer.normalize(text, Normalizer.Form.NFD)
        return decomposed
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
            .uppercase(Locale.US)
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
     * Parses Tomuss display_update JSON to accurately extract student group(s),
     * department/class formation, semester, UE codes, and teacher surnames.
     */
    fun extractStudentProfileFromTomussHtml(html: String?): TomussStudentProfile {
        if (html.isNullOrBlank()) return TomussStudentProfile()

        val groupCounts = LinkedHashMap<String, Int>()
        val ueCodes = LinkedHashSet<String>()
        val teacherSurnames = LinkedHashSet<String>()
        val tableTitles = ArrayList<String>()
        val semesterNames = ArrayList<String>()

        val displayMatch = Regex(
            """display_update\(([\s\S]*?),\s*["']Top["']""",
            RegexOption.IGNORE_CASE
        ).find(html)

        if (displayMatch != null) {
            var rawJson = displayMatch.groupValues[1]
            rawJson = Regex("""(?:\\x[0-9A-Fa-f]{2})+""").replace(rawJson) { m ->
                try {
                    val hexSeq = m.value
                    val bytes = ByteArray(hexSeq.length / 4)
                    for (k in bytes.indices) {
                        val h = hexSeq.substring(k * 4 + 2, k * 4 + 4)
                        bytes[k] = h.toInt(16).toByte()
                    }
                    String(bytes, Charsets.UTF_8)
                } catch (_: Exception) {
                    m.value
                }
            }
            rawJson = rawJson
                .replace(Regex("\\bNaN\\b"), "null")
                .replace(Regex("\\bundefined\\b"), "null")

            try {
                val root = JSONArray(rawJson)
                for (i in 0 until root.length()) {
                    val item = root.optJSONArray(i) ?: continue
                    val section = item.optString(0, "")
                    if (section == "Semesters") {
                        val semObj = item.optJSONObject(1) ?: continue
                        val keys = semObj.keys()
                        while (keys.hasNext()) {
                            val semName = keys.next()
                            val path = semObj.optString(semName, "")
                            if (path == "/" || path.isEmpty() || path == "/current") {
                                semesterNames.add(0, semName)
                            } else {
                                semesterNames.add(semName)
                            }
                        }
                    } else if (section == "Grades") {
                        val outer = item.optJSONArray(1) ?: continue
                        val rawUes = outer.optJSONArray(0) ?: continue
                        for (uIdx in 0 until rawUes.length()) {
                            val rawUe = rawUes.optJSONObject(uIdx) ?: continue
                            val ueCode = rawUe.optString("ue", "").trim().uppercase(Locale.US)
                            val title = rawUe.optString("table_title", "").trim()
                            if (ueCode.isNotEmpty() && ueCode != "TOMUSS") ueCodes.add(ueCode)
                            if (title.isNotEmpty() && !title.equals("Tomuss", ignoreCase = true)) {
                                tableTitles.add(title)
                            }

                            val masters = rawUe.optJSONArray("masters")
                            if (masters != null) {
                                for (mIdx in 0 until masters.length()) {
                                    val entry = masters.opt(mIdx)
                                    val full = when (entry) {
                                        is JSONArray -> {
                                            val first = entry.optString(0, "")
                                            val last = entry.optString(1, "")
                                            "$first $last".trim()
                                        }
                                        else -> entry?.toString()?.trim() ?: ""
                                    }
                                    val tokens = full.split(Regex("\\s+")).filter { it.length >= 3 }
                                    tokens.lastOrNull()?.let { surname ->
                                        teacherSurnames.add(normalizeAsciiUpper(surname))
                                    }
                                    tokens.firstOrNull()?.let { first ->
                                        if (first == first.uppercase(Locale.US) && first.length >= 3) {
                                            teacherSurnames.add(normalizeAsciiUpper(first))
                                        }
                                    }
                                }
                            }

                            val columns = rawUe.optJSONArray("columns") ?: continue
                            val line = rawUe.optJSONArray("line") ?: continue
                            for (cIdx in 0 until columns.length()) {
                                val col = columns.optJSONObject(cIdx) ?: continue
                                val colType = col.optString("type", "").trim().lowercase(Locale.US)
                                val colTitle = col.optString("title", "").trim()
                                val colId = col.optString("the_id", "").trim()

                                val isGradeType = colType in setOf(
                                    "note", "moy", "cow", "max", "min", "ue_grade",
                                    "normalize", "somme", "sum", "bonus", "malus",
                                    "score", "pts", "points", "grade", "eval", "ratt"
                                )
                                val isGroupCol = !isGradeType && (
                                    colType == "group" || colType == "groupe" ||
                                        Regex(
                                            """^(groupe|group|groupe\s*td|groupe\s*tp|sous[-_\s]?groupe|demi[-_\s]?groupe|td|tp|classe|parcours|section)$""",
                                            RegexOption.IGNORE_CASE
                                        ).matches(colTitle) ||
                                        Regex("""group|groupe""", RegexOption.IGNORE_CASE).containsMatchIn(colId)
                                    )
                                if (!isGroupCol || cIdx >= line.length()) continue

                                val cell = line.opt(cIdx)
                                val rawVal = if (cell is JSONArray) {
                                    if (cell.length() > 0) cell.opt(0)?.toString() ?: "" else ""
                                } else {
                                    cell?.toString() ?: ""
                                }
                                val cleanVal = rawVal.trim()
                                if (cleanVal.isEmpty() ||
                                    cleanVal.equals("null", ignoreCase = true) ||
                                    cleanVal in setOf("-", "?", "aucun", "oui", "non", "true", "false")
                                ) {
                                    continue
                                }
                                if (Regex("^\\d{6,}$").matches(cleanVal)) continue

                                for (part in cleanVal.split(Regex("[,;/]"))) {
                                    val token = part.trim()
                                    if (token.length in 2..20 && !Regex("^\\d+$").matches(token)) {
                                        groupCounts[token] = (groupCounts[token] ?: 0) + 1
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // Fallback to regex extraction below
            }
        }

        val sortedGroups = groupCounts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { it.key.matches(Regex("^G\\d+S\\d+[A-Z]$", RegexOption.IGNORE_CASE)) }
                    .thenByDescending { it.key.matches(Regex("^G\\d+S\\d+$", RegexOption.IGNORE_CASE)) }
                    .thenByDescending { it.key.length }
            )
            .map { it.key }
            .toMutableList()

        if (sortedGroups.isEmpty()) {
            sortedGroups.addAll(extractTomussGroupsFromHtml(html))
        }

        val ueList = ueCodes.toList()
        val combinedText = normalizeAsciiUpper((ueList + tableTitles + semesterNames).joinToString(" "))

        val semMatch = Regex("""\b[RS]([1-6])\.\d{2}""").find(combinedText)
            ?: Regex("""SEMESTRE\s*([1-6])\b""").find(combinedText)
            ?: Regex("""\bS([1-6])\b""").find(combinedText)
            ?: Regex("""G\d+S([1-6])""").find(sortedGroups.joinToString(" ").uppercase(Locale.US))
        val semesterHint = semMatch?.groupValues?.getOrNull(1)?.let { "S$it" }
        val butYear = when (semesterHint) {
            "S1", "S2" -> "BUT1"
            "S3", "S4" -> "BUT2"
            "S5", "S6" -> "BUT3"
            else -> null
        }

        val deptPair: Pair<String?, List<String>> = when {
            ueList.any { it.startsWith("LIF") } ->
                Pair("Licence Informatique — Lyon 1", listOf("LICENCE", "INFO", "LIF"))
            Regex("""ALGO|INIT.*DEV|INTERFACES?\s+WEB|BASES?\s+DE\s+DONN|ARCHITECTURES?\s+SYSTEME|QUALITE.*DEV|AUTOMATES|GRAPHES""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT Informatique", listOfNotNull("INFO", "INFORMATIQUE", butYear, semesterHint, "IUT"))
            Regex("""GEII|ELECTROTECH|ELECTRONIQUE|AUTOMATIQUE|ENERGIE\s+ELECTR""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT GEII", listOfNotNull("GEII", butYear, semesterHint, "IUT"))
            Regex("""GMP|GENIE\s+MECA|PRODUCTIQUE|CONSTRUCTION\s+MECA""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT GMP", listOfNotNull("GMP", butYear, semesterHint, "IUT"))
            Regex("""GEA|COMPTABILITE|CONTROLE\s+DE\s+GESTION|FISCALITE""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT GEA", listOfNotNull("GEA", butYear, semesterHint, "IUT"))
            Regex("""TECHNIQUES\s+DE\s+COMMER|MARKETING|NEGOCIATION|\bTC\b""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT TC", listOfNotNull("TC", butYear, semesterHint, "IUT"))
            Regex("""CHIMIE\s+(?:GEN|ORG|ANAL|MIN)""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT Chimie", listOfNotNull("CHIMIE", butYear, semesterHint, "IUT"))
            Regex("""GENIE\s+BIOLOG|BIOCHIMIE|BIOLOGIE""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT Génie Biologique", listOfNotNull("GB", "BIO", butYear, semesterHint, "IUT"))
            Regex("""GENIE\s+CIVIL|GCCD|BATIMENT""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT GCCD", listOfNotNull("GCCD", "GC", butYear, semesterHint, "IUT"))
            Regex("""\bGIM\b|MAINTENANCE\s+INDUSTR""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT GIM", listOfNotNull("GIM", butYear, semesterHint, "IUT"))
            Regex("""MT2E|THERMIQUE|ENERGETIQUE""")
                .containsMatchIn(combinedText) ->
                Pair("IUT Lyon 1 · BUT MT2E", listOfNotNull("MT2E", "GTE", butYear, semesterHint, "IUT"))
            else -> Pair(
                semesterHint?.let { "IUT Lyon 1 ($it)" },
                listOfNotNull(butYear, semesterHint, "IUT")
            )
        }

        val finalFormation = if (deptPair.first != null && semesterHint != null && !deptPair.first!!.contains(semesterHint)) {
            "${deptPair.first} ($semesterHint)"
        } else {
            deptPair.first
        }

        return TomussStudentProfile(
            groups = sortedGroups.take(8),
            formation = finalFormation,
            departmentKeywords = deptPair.second,
            semesterHint = semesterHint,
            ueCodes = ueList.take(20),
            teacherSurnames = teacherSurnames.take(15)
        )
    }

    /**
     * Regex fallback to extract group tokens from HTML if display_update had no group columns.
     */
    fun extractTomussGroupsFromHtml(html: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        return Regex("""\b(G\d+S\d+[A-Z]?|G\d+[A-Z]|TP[A-Z0-9]{1,3}|TD\s*\d+)\b""")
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
    }

    fun discoverStudentCalendar(
        edtDirectCookieHeader: String?,
        edtRootCookieHeader: String?,
        casCookieHeader: String?,
        currentPageUrl: String?,
        currentPageHtml: String?,
        hintGroups: List<String> = emptyList(),
        studentProfile: TomussStudentProfile? = null
    ): AdeDiscoveryResult? {
        return discoverStudentCalendarWithDiag(
            edtDirectCookieHeader = edtDirectCookieHeader,
            edtRootCookieHeader = edtRootCookieHeader,
            casCookieHeader = casCookieHeader,
            currentPageUrl = currentPageUrl,
            currentPageHtml = currentPageHtml,
            hintGroups = hintGroups,
            studentProfile = studentProfile
        ).result
    }

    fun discoverStudentCalendarWithDiag(
        edtDirectCookieHeader: String?,
        edtRootCookieHeader: String?,
        casCookieHeader: String?,
        currentPageUrl: String?,
        currentPageHtml: String?,
        hintGroups: List<String> = emptyList(),
        studentProfile: TomussStudentProfile? = null
    ): AdeDiscoveryOutcome {
        val profile = studentProfile ?: TomussStudentProfile(groups = hintGroups)
        val jar = EphemeralCookieJar().apply {
            seedHeader("edt.univ-lyon1.fr", "/", edtRootCookieHeader)
            seedHeader("edt.univ-lyon1.fr", "/direct", edtDirectCookieHeader)
            // Seed all CAS cookies under "/" so /cas, /cas/, and /cas/login match cleanly once
            seedHeader("cas.univ-lyon1.fr", "/", casCookieHeader)
        }

        val hasAnySessionCookie = jar.hasCasSessionCookie() ||
            !edtDirectCookieHeader.isNullOrBlank() ||
            !edtRootCookieHeader.isNullOrBlank()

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
                    return AdeDiscoveryOutcome(
                        AdeDiscoveryResult(
                            icsUrl = url,
                            icsContent = ics,
                            projectId = proj,
                            resourceId = res,
                            source = "html_hint",
                            detectedGroup = profile.groups.firstOrNull(),
                            detectedFormation = profile.formation
                        ),
                        "ok:html_hint"
                    )
                }
            }
        }

        val cfg = fetchGwtConfig(client, jar)
        val diagnostics = LinkedHashSet<String>()

        val candidatePages = listOf(EDT_DIRECT_INDEX_URL, EDT_MYPLANNING_URL)
        for (targetPage in candidatePages) {
            try {
                val discovery = tryDiscoverOnPage(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    targetPageUrl = targetPage,
                    currentWebViewUrl = currentPageUrl,
                    hasEdtSession = !edtDirectCookieHeader.isNullOrBlank(),
                    profile = profile,
                    diagnostics = diagnostics
                )
                if (discovery != null) {
                    return AdeDiscoveryOutcome(discovery, "ok:${discovery.source}")
                }
            } catch (e: Exception) {
                SafeLog.w("ADE GWT discovery attempt failed: ${e.javaClass.simpleName}")
            }
        }

        // Fallback: check /portal/index.html via CAS-authenticated redirects
        try {
            val portalEntry = if (jar.hasCasSessionCookie()) buildCasServiceUrl(EDT_PORTAL_URL) else EDT_PORTAL_URL
            val portalRes = fetchWithRedirects(client, jar, portalEntry)
            if (portalRes != null && portalRes.finalUrl.contains("cas.univ-lyon1.fr")) {
                diagnostics.add("cas_redirect")
            } else if (portalRes != null) {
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
                        return AdeDiscoveryOutcome(
                            AdeDiscoveryResult(
                                icsUrl = url,
                                icsContent = ics,
                                projectId = proj,
                                resourceId = res,
                                source = "portal",
                                detectedGroup = profile.groups.firstOrNull(),
                                detectedFormation = profile.formation
                            ),
                            "ok:portal"
                        )
                    }
                }
                val resMatch = Regex("resources=([0-9,]+)").find(html)?.groupValues?.get(1)
                if (!resMatch.isNullOrBlank()) {
                    val proj = Regex("projectId=(\\d+)").find(html)?.groupValues?.get(1) ?: "1"
                    val url = buildAdeIcsUrl(resMatch, proj)
                    val ics = fetchIcsWithFallback(client, jar, url, requireEvents = true)
                    if (ics != null) {
                        return AdeDiscoveryOutcome(
                            AdeDiscoveryResult(
                                icsUrl = url,
                                icsContent = ics,
                                projectId = proj,
                                resourceId = resMatch,
                                source = "portal",
                                detectedGroup = profile.groups.firstOrNull(),
                                detectedFormation = profile.formation
                            ),
                            "ok:portal"
                        )
                    } else {
                        diagnostics.add("no_events")
                    }
                }
            }
        } catch (_: Exception) {
        }

        val diag = when {
            !hasAnySessionCookie -> "no_cas_cookie"
            "no_events" in diagnostics -> "no_events"
            "gwt_login_fail" in diagnostics && "cas_redirect" !in diagnostics -> "gwt_login_fail"
            "cas_redirect" in diagnostics -> "cas_redirect"
            "gwt_login_fail" in diagnostics -> "gwt_login_fail"
            else -> "no_match"
        }
        return AdeDiscoveryOutcome(null, diag)
    }

    private fun tryDiscoverOnPage(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        targetPageUrl: String,
        currentWebViewUrl: String?,
        hasEdtSession: Boolean,
        profile: TomussStudentProfile,
        diagnostics: MutableSet<String>
    ): AdeDiscoveryResult? {
        val initialEntryUrl = if (!hasEdtSession && jar.hasCasSessionCookie()) {
            buildCasServiceUrl(targetPageUrl)
        } else {
            targetPageUrl
        }
        var pageRes = fetchWithRedirects(client, jar, initialEntryUrl) ?: return null
        if (pageRes.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) {
            diagnostics.add("cas_redirect")
            return null
        }

        var ticket = extractTicket(pageRes)
        var clientIdToken = encodeGwtLong(System.currentTimeMillis())
        var isSso = checkIsSsoConnected(client, jar, cfg, clientIdToken, pageRes.finalUrl)

        if (!isSso && ticket == null && jar.hasCasSessionCookie()) {
            jar.clearPath("edt.univ-lyon1.fr", "/direct")
            val refreshed = fetchWithRedirects(client, jar, buildCasServiceUrl(targetPageUrl))
            if (refreshed != null && !refreshed.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) {
                pageRes = refreshed
                ticket = extractTicket(pageRes)
                clientIdToken = encodeGwtLong(System.currentTimeMillis() + 1)
                isSso = checkIsSsoConnected(client, jar, cfg, clientIdToken, pageRes.finalUrl)
            }
        }
        if (ticket == null) {
            ticket = extractTicketFromUrl(currentWebViewUrl)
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

        if (loginParsed == null) {
            diagnostics.add("gwt_login_fail")
            return null
        }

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

        val lastProjectId = getLastProjectId(client, jar, cfg, clientIdToken, finalUrl)

        val cal = Calendar.getInstance()
        val acadStart = if (cal.get(Calendar.MONTH) >= Calendar.AUGUST) cal.get(Calendar.YEAR) else cal.get(Calendar.YEAR) - 1
        val yearTag = "$acadStart-${acadStart + 1}"

        val orderedProjectIds = mutableListOf<String>()
        if (lastProjectId != null && !orderedProjectIds.contains(lastProjectId)) {
            orderedProjectIds.add(lastProjectId)
        }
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

            // Strategy A: Student's own linked resource ID (GWT String in stringTable e.g. "47168,12102", or token)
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
            if (linkedParsed != null) {
                for (resSpec in extractResourceIdsFromGwtResponse(linkedParsed)) {
                    val icsUrl = buildAdeIcsUrl(resSpec, projectId)
                    val icsContent = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
                    if (icsContent != null) {
                        return AdeDiscoveryResult(
                            icsUrl = icsUrl,
                            icsContent = icsContent,
                            projectId = projectId,
                            resourceId = resSpec,
                            source = "linked",
                            detectedGroup = profile.groups.firstOrNull(),
                            detectedFormation = profile.formation
                        )
                    } else {
                        diagnostics.add("no_events")
                    }
                }
            }

            // Strategy B: Saved / favorite resources from WebClientServiceProxy.method26getSavedProperties
            val savedResult = trySavedPropertiesStrategy(
                client = client,
                jar = jar,
                cfg = cfg,
                clientIdToken = clientIdToken,
                projectId = projectId,
                referer = finalUrl,
                profile = profile,
                diagnostics = diagnostics
            )
            if (savedResult != null) return savedResult

            // Strategy C: Search student's Tomuss groups & verify ICS content against student's UEs & teachers
            if (profile.groups.isNotEmpty()) {
                val groupResult = searchGroupScheduleInProject(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    clientIdToken = clientIdToken,
                    projectId = projectId,
                    referer = finalUrl,
                    profile = profile
                )
                if (groupResult != null) return groupResult
            }
        }

        return null
    }

    private fun getLastProjectId(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        referer: String
    ): String? {
        val payload = listOf(
            "7", "0", "5",
            EDT_GWT_BASE,
            cfg.webClientStrong,
            "com.adesoft.gwt.core.client.rpc.WebClientServiceProxy",
            "method5getLastProjectId",
            "J",
            "1", "2", "3", "4", "1", "5",
            clientIdToken, ""
        ).joinToString("|")
        val raw = callGwtRpc(client, jar, cfg, "WebClientServiceProxy", payload, referer) ?: return null
        val parsed = parseGwtResponse(raw) ?: return null
        return parsed.tokens.firstOrNull()?.takeIf { Regex("^\\d{1,6}$").matches(it) }
    }

    private fun extractResourceIdsFromGwtResponse(parsed: GwtParsed): List<String> {
        val candidates = LinkedHashSet<String>()

        for (raw in parsed.stringTable) {
            val s = raw.trim()
            if (s.isEmpty() || s.startsWith("com.") || s.startsWith("java.") || s.startsWith("Msg")) continue

            if (Regex("""^\d{3,7}(?:\s*,\s*\d{3,7})*$""").matches(s)) {
                val compact = s.replace(Regex("\\s+"), "")
                val nums = compact.split(',').mapNotNull { it.toIntOrNull() }.filter { it > 100 }
                if (nums.isNotEmpty()) {
                    candidates.add(nums.joinToString(","))
                    if (nums.size > 1) {
                        for (n in nums) candidates.add(n.toString())
                    }
                }
                continue
            }

            val resParam = Regex("""resources=([0-9,]+)""").find(s)?.groupValues?.get(1)
            if (!resParam.isNullOrBlank()) {
                candidates.add(resParam)
            }

            if (s.startsWith("{")) {
                val folder = parseAdeSearchResultFolder(s)
                if (folder != null) {
                    val found = collectLeafIdsFromFolder(folder)
                    if (found.isNotEmpty()) {
                        if (found.size > 1) candidates.add(found.joinToString(","))
                        candidates.addAll(found)
                    }
                } else {
                    for (m in Regex("\\{\\s*\"(\\d{4,7})\"\\s*\"false\"").findAll(s)) {
                        val id = m.groupValues[1].toIntOrNull() ?: continue
                        if (id > 100) candidates.add(id.toString())
                    }
                }
            }
        }

        for (tok in parsed.tokens) {
            val num = tok.toIntOrNull() ?: continue
            if (Regex("^\\d{3,7}$").matches(tok) && num > 100) {
                candidates.add(tok)
            }
        }

        return candidates.take(10).toList()
    }

    private fun collectLeafIdsFromFolder(folder: AdeFolder): List<String> {
        val ids = LinkedHashSet<String>()
        for (leaf in folder.leaves) {
            val id = leaf.id ?: continue
            if (id > 100) ids.add(id.toString())
        }
        for (sub in folder.subfolders) {
            ids.addAll(collectLeafIdsFromFolder(sub))
        }
        return ids.toList()
    }

    private fun trySavedPropertiesStrategy(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        projectId: String,
        referer: String,
        profile: TomussStudentProfile,
        diagnostics: MutableSet<String>
    ): AdeDiscoveryResult? {
        val payload = listOf(
            "7", "0", "6",
            EDT_GWT_BASE,
            cfg.webClientStrong,
            "com.adesoft.gwt.core.client.rpc.WebClientServiceProxy",
            "method26getSavedProperties",
            "J", "I",
            "1", "2", "3", "4", "2", "5", "6",
            clientIdToken, "0", ""
        ).joinToString("|")
        val raw = callGwtRpc(client, jar, cfg, "WebClientServiceProxy", payload, referer) ?: return null
        val parsed = parseGwtResponse(raw) ?: return null

        val specs = LinkedHashSet<String>()
        specs.addAll(extractResourceIdsFromGwtResponse(parsed))

        for (entry in parsed.stringTable) {
            val s = entry.trim()
            if (s.isEmpty() || s.startsWith("com.") || s.startsWith("java.")) continue

            for (m in Regex("""\b(\d{4,7}(?:,\d{4,7})+)\b""").findAll(s)) {
                specs.add(m.groupValues[1])
            }
            for (m in Regex("""(?:resources|resourceIds?)\s*[=:]\s*["']?([0-9,]+)""", RegexOption.IGNORE_CASE).findAll(s)) {
                val clean = m.groupValues[1].trim(',')
                if (clean.isNotEmpty()) specs.add(clean)
            }
            // Strip dates/years before extracting standalone 4-7 digit IDs
            val cleaned = s
                .replace(Regex("""\b\d{4}-\d{2}-\d{2}\b"""), " ")
                .replace(Regex("""\b\d{8,}\b"""), " ")
            for (m in Regex("""\b(\d{4,7})\b""").findAll(cleaned)) {
                val n = m.groupValues[1].toIntOrNull() ?: continue
                if (n in 101..9_999_999 && n !in 1990..2100) {
                    specs.add(n.toString())
                }
            }
        }

        var bestResult: AdeDiscoveryResult? = null
        var bestScore = Int.MIN_VALUE
        for (resSpec in specs.take(10)) {
            val icsUrl = buildAdeIcsUrl(resSpec, projectId)
            val ics = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
            if (ics == null) {
                diagnostics.add("no_events")
                continue
            }
            val score = scoreIcsMatch(ics, ResourceCandidate(resSpec, "", 50), profile, profile.groups.firstOrNull() ?: "")
            if (score > bestScore) {
                bestScore = score
                bestResult = AdeDiscoveryResult(
                    icsUrl = icsUrl,
                    icsContent = ics,
                    projectId = projectId,
                    resourceId = resSpec,
                    source = "saved",
                    detectedGroup = profile.groups.firstOrNull(),
                    detectedFormation = profile.formation
                )
            }
            if (score >= 40) return bestResult
        }
        return bestResult
    }

    private fun buildExpandedGroupQueries(groups: List<String>): List<String> {
        val queries = LinkedHashSet<String>()
        for (raw in groups.take(5)) {
            val g = raw.trim()
            if (g.isEmpty()) continue
            queries.add(g)
            // e.g. G1S1B -> also try parent G1S1 and spaced G1 S1 B
            val m = Regex("^(G\\d+S\\d+)([A-Z])$", RegexOption.IGNORE_CASE).find(g)
            if (m != null) {
                queries.add(m.groupValues[1])
                queries.add("${m.groupValues[1].replace("S", " S")} ${m.groupValues[2]}")
            }
        }
        return queries.take(8)
    }

    private fun searchGroupScheduleInProject(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        projectId: String,
        referer: String,
        profile: TomussStudentProfile
    ): AdeDiscoveryResult? {
        val searchQueries = buildExpandedGroupQueries(profile.groups)
        var bestResult: AdeDiscoveryResult? = null
        var bestMatchScore = Int.MIN_VALUE

        for (groupQuery in searchQueries) {
            val searchStr = buildAdeSearchString(groupQuery)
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
            val candidates = extractTraineeCandidatesFromSearch(parsed, groupQuery, profile)

            for (cand in candidates.take(8)) {
                val icsUrl = buildAdeIcsUrl(cand.id, projectId)
                val ics = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true) ?: continue
                val matchScore = scoreIcsMatch(ics, cand, profile, groupQuery)
                if (matchScore > bestMatchScore) {
                    bestMatchScore = matchScore
                    bestResult = AdeDiscoveryResult(
                        icsUrl = icsUrl,
                        icsContent = ics,
                        projectId = projectId,
                        resourceId = cand.id,
                        source = "group_search",
                        detectedGroup = profile.groups.firstOrNull() ?: groupQuery,
                        detectedFormation = profile.formation
                    )
                }
                // Strong match (UE codes / teachers / group confirmed in ICS)
                if (matchScore >= 70) return bestResult
            }
        }
        return bestResult
    }

    private fun scoreIcsMatch(
        icsContent: String,
        cand: ResourceCandidate,
        profile: TomussStudentProfile,
        groupQuery: String
    ): Int {
        var score = 5 + (cand.score / 20)
        val normIcs = normalizeAsciiUpper(icsContent)

        var ueMatches = 0
        for (code in profile.ueCodes) {
            if (code.length >= 4 && normIcs.contains(normalizeAsciiUpper(code))) {
                ueMatches++
                if (ueMatches >= 4) break
            }
        }
        score += ueMatches * 35

        var teacherMatches = 0
        for (surname in profile.teacherSurnames) {
            if (surname.length >= 3 && normIcs.contains(surname)) {
                teacherMatches++
                if (teacherMatches >= 4) break
            }
        }
        score += teacherMatches * 15

        val primaryGroup = profile.groups.firstOrNull() ?: groupQuery
        if (primaryGroup.isNotBlank() && normIcs.contains(normalizeAsciiUpper(primaryGroup))) {
            score += 30
        }
        return score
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

    private fun extractTraineeCandidatesFromSearch(
        parsed: GwtParsed,
        queryGroup: String,
        profile: TomussStudentProfile
    ): List<ResourceCandidate> {
        val out = LinkedHashMap<String, ResourceCandidate>()
        val targetNorm = normalizeAsciiUpper(queryGroup.trim())

        fun upsert(id: Int, name: String, score: Int) {
            if (id <= 100) return
            val key = id.toString()
            val prev = out[key]
            if (prev == null || score > prev.score) {
                out[key] = ResourceCandidate(key, name, score)
            }
        }

        fun walk(node: AdeFolder, rootBucket: Int, ancestors: List<String>) {
            val bucket = when (node.id) {
                -1, -2, -3 -> node.id
                else -> rootBucket
            }
            // Exclude Instructors (-2) and Classrooms (-3)
            if (bucket == -2 || bucket == -3) return

            val nextAncestors = if (node.name.isNotBlank()) ancestors + node.name else ancestors
            val ancestorNorm = normalizeAsciiUpper(nextAncestors.joinToString(" "))
            var pathBonus = 0
            for (kw in profile.departmentKeywords) {
                if (kw.isNotBlank() && ancestorNorm.contains(normalizeAsciiUpper(kw))) {
                    pathBonus += 40
                }
            }
            if (!profile.semesterHint.isNullOrBlank() &&
                ancestorNorm.contains(normalizeAsciiUpper(profile.semesterHint))
            ) {
                pathBonus += 25
            }

            for (leaf in node.leaves) {
                val lid = leaf.id ?: continue
                if (lid <= 100) continue
                val leafName = normalizeAsciiUpper(leaf.name)
                var score = (if (bucket == -1) 160 else 50) + pathBonus
                if (leafName == targetNorm) score += 140
                else if (Regex("\\b${Regex.escape(targetNorm)}\\b").containsMatchIn(leafName)) score += 100
                else if (leafName.contains(targetNorm)) score += 70
                else if (leafName.isEmpty()) score += 40
                upsert(lid, leaf.name, score)
            }
            for (sub in node.subfolders) {
                walk(sub, bucket, nextAncestors)
            }
        }

        for (raw in parsed.stringTable) {
            if (!raw.startsWith("{")) continue
            val folder = parseAdeSearchResultFolder(raw)
            if (folder != null) {
                walk(folder, 0, emptyList())
            }
        }

        // Fallback if GWT serialization format shifts slightly: extract {"<id>""false"... leaves directly
        if (out.isEmpty()) {
            val leafRegex = Regex("""\{\s*"(\d{3,7})"\s*"false"([^\{]{0,500})""")
            for (raw in parsed.stringTable) {
                if (!raw.startsWith("{")) continue
                for (m in leafRegex.findAll(raw)) {
                    val id = m.groupValues[1].toIntOrNull() ?: continue
                    val snippet = m.groupValues[2]
                    if (Regex("INSTRUCTOR|CLASSROOM", RegexOption.IGNORE_CASE).containsMatchIn(snippet)) continue
                    val nameMatch = Regex("\"NAME\"\"[^\"]*\"\"([^\"]{1,80})\"").find(snippet)
                        ?: Regex("\"([A-Z0-9][^\"]{1,60})\"").find(snippet)
                    val leafName = nameMatch?.groupValues?.get(1)?.trim() ?: queryGroup
                    val leafNorm = normalizeAsciiUpper(leafName)
                    var score = 40
                    if (leafNorm == targetNorm) score += 120
                    else if (leafNorm.contains(targetNorm)) score += 70
                    upsert(id, leafName, score)
                }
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
                            nextUrl = resp.request.url.resolve(loc)?.toString()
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
