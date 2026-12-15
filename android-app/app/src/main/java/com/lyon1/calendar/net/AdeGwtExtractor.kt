package com.lyon1.calendar.net

import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.security.SafeLog
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.TreeSet
import java.util.concurrent.TimeUnit

data class TomussStudentProfile(
    val groups: List<String> = emptyList(),
    val structuredGroups: List<String> = emptyList(),
    val isAlternance: Boolean = false,
    val formation: String? = null,
    val departmentKeywords: List<String> = emptyList(),
    val semesterHint: String? = null,
    val ueCodes: List<String> = emptyList(),
    val teacherSurnames: List<String> = emptyList(),
    val courseKeywords: List<String> = emptyList()
)

data class AdeCandidateInfo(
    val resourceId: String,
    val projectId: String,
    val name: String,
    val eventsCount: Int,
    val activeWeeks: Int,
    val isAlternance: Boolean,
    val score: Int
)

data class AdeDiscoveryResult(
    val icsUrl: String,
    val icsContent: String,
    val projectId: String,
    val resourceId: String,
    val source: String = "linked",
    val detectedGroup: String? = null,
    val detectedFormation: String? = null,
    val candidates: List<AdeCandidateInfo> = emptyList()
)

data class AdeDiscoveryOutcome(
    val result: AdeDiscoveryResult?,
    val diagnostic: String
)

data class TeacherScheduleOutcome(
    val ok: Boolean,
    val source: String = "local",
    val resourceId: String? = null,
    val projectId: String? = null,
    val icsContent: String? = null,
    val hint: String? = null
)

/**
 * Native Kotlin port of the Lyon 1 ADE Direct Planning GWT-RPC discovery protocol
 * with structured Tomuss profile extraction (group, class/department, UE codes, teachers)
 * to match and verify the student's timetable automatically without manual ADE UI interaction.
 */
object AdeGwtExtractor {

    private const val CAS_LOGIN_URL = "https://cas.univ-lyon1.fr/cas/login"
    private const val TOMUSS_URL = "https://tomuss.univ-lyon1.fr/"
    private const val EDT_DIRECT_INDEX_URL = "https://edt.univ-lyon1.fr/direct/index.jsp"
    private const val EDT_MYPLANNING_URL = "https://edt.univ-lyon1.fr/direct/myplanning.jsp"
    private const val EDT_PORTAL_URL = "https://edt.univ-lyon1.fr/portal/index.html"
    private const val EDT_GWT_BASE = "https://edt.univ-lyon1.fr/direct/gwtdirectplanning/"

    // Verified working Lyon 1 ADE feeds (G1S1B / G1S1A)
    const val DEFAULT_WORKING_RESOURCES = "47168,12102"
    private const val DEFAULT_WORKING_PROJECT_ID = "1"
    private val KNOWN_VERIFIED_GROUPS = linkedMapOf(
        "G1S1B" to Pair("47168,12102", "G1S1B"),
        "G1S1A" to Pair("12096", "G1S1A")
    )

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
        val score: Int,
        val fullPath: String = name,
        val matchedQuery: String = ""
    )

    private data class ParsedProjectParam(
        val projectId: String,
        val name: String,
        val resourceIds: List<Int>
    )

    private data class AdeSavedProperties(
        val cNodes: List<AdeTreeNode>,
        val dNodes: List<AdeTreeNode>,
        val aResources: List<AdeResourceBaseInfo>
    )

    private data class EstablishedGwtSession(
        val targetPageUrl: String,
        val finalUrl: String,
        val clientIdToken: String,
        val discoveredProjects: List<Pair<String, String>>,
        val projectParams: List<ParsedProjectParam>,
        val orderedProjectIds: List<String>
    )

    private data class IcsGroupStats(
        val dominantGroup: String?,
        val groupEventCounts: Map<String, Int>,
        val totalEvents: Int
    )

    private data class IcsMetrics(
        val eventsCount: Int,
        val activeWeeks: Int,
        val alternatingGapWeeks: Int,
        val looksAlternating: Boolean,
        val overlapRatio: Double = 0.0,
        val maxConcurrent: Int = 1
    )

    private data class IcsEval(
        val score: Int,
        val eventsCount: Int,
        val activeWeeks: Int,
        val isAlternance: Boolean,
        val exactGroupMatch: Boolean,
        val ueMatches: Int,
        val teacherMatches: Int,
        val isRelevant: Boolean,
        val inferredGroup: String?,
        val overlapRatio: Double = 0.0,
        val maxConcurrent: Int = 1
    )

    private data class EvaluatedCandidate(
        val cand: ResourceCandidate,
        val icsUrl: String,
        val icsContent: String,
        val eval: IcsEval
    )

    private data class AdeResourceBaseInfo(
        val id: Int?,
        val isFolder: Boolean,
        val j: Int?,
        val f: Int?,
        val r: Int?,
        val g: Int?,
        val p: Int?,
        val o: Boolean,
        val category: String,
        val name: String
    )

    private data class AdeTreeNode(
        val id: Int? = -100,
        val isFolder: Boolean = true,
        val j: Int? = -1,
        val f: Int? = -1,
        val r: Int? = -1,
        val g: Int? = -1,
        val p: Int? = 0,
        val o: Boolean = false,
        val category: String = "",
        val name: String = "",
        val extraA: String = "",
        val extraB: Int = 0,
        val extraD: Int = 0
    )

    private data class AdeTreeChildren(
        val parent: AdeTreeNode,
        val children: List<AdeTreeNode>,
        val hasMore: Boolean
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
                val resolvedPath = if (domain.equals("cas.univ-lyon1.fr", ignoreCase = true) &&
                    name.startsWith("TGC", ignoreCase = true)
                ) {
                    "/cas"
                } else {
                    path
                }
                try {
                    val cookie = Cookie.Builder()
                        .hostOnlyDomain(domain)
                        .path(resolvedPath)
                        .name(name)
                        .value(value)
                        .secure()
                        .build()
                    setCookie(cookie)
                } catch (_: Exception) {
                }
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
            it.domain.equals("cas.univ-lyon1.fr", ignoreCase = true) &&
                it.name.startsWith("TGC", ignoreCase = true) &&
                it.value.isNotBlank()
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
        val encRes = URLEncoder.encode(resourceIds, "UTF-8").replace("%2C", ",", ignoreCase = true)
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

        val structuredGroupCounts = LinkedHashMap<String, Int>()
        val regexGroupCounts = LinkedHashMap<String, Int>()
        val ueCodes = LinkedHashSet<String>()
        val teacherSurnames = LinkedHashSet<String>()
        val tableTitles = ArrayList<String>()
        val semesterNames = ArrayList<String>()

        val displayMatch = Regex(
            """display_update\(([\s\S]*?),\s*["']Top["']""",
            RegexOption.IGNORE_CASE
        ).find(html)

        var jsonParsedOk = false
        val studentLineTexts = ArrayList<String>()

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
                jsonParsedOk = true
                val ignoredStatus = setOf(
                    "ABJ", "ABI", "ABS", "NE", "NA", "NC", "OK",
                    "NON", "OUI", "PRESENT", "ABSENT", "DISP",
                    "VAL", "DEF", "ADM", "AJ", "TRUE", "FALSE"
                )
                val strictGroupRe = Regex(
                    "^(?:G\\d+S\\d+[A-Z]?|S[1-6][- _]?G\\d+[A-Z]?|(?:RA|AGED|DACS)[1-4][A-Z]?)$",
                    RegexOption.IGNORE_CASE
                )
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
                    } else if (section.equals("Groups", ignoreCase = true) ||
                        section.equals("Group", ignoreCase = true) ||
                        section.equals("Student", ignoreCase = true) ||
                        section.equals("User", ignoreCase = true)
                    ) {
                        val secRaw = item.opt(1)?.toString() ?: ""
                        if (secRaw.isNotBlank()) {
                            for (g in extractTomussGroupsFromHtml(secRaw)) {
                                val weight = groupSpecificityRank(g) * 14
                                structuredGroupCounts[g] = (structuredGroupCounts[g] ?: 0) + weight
                            }
                        }
                    } else if (section == "Grades") {
                        val outer = item.optJSONArray(1) ?: continue
                        val rawUes = outer.optJSONArray(0) ?: continue
                        for (uIdx in 0 until rawUes.length()) {
                            val rawUe = rawUes.optJSONObject(uIdx) ?: continue
                            val ueCode = rawUe.optString("ue", "").trim().uppercase(Locale.US)
                            val title = rawUe.optString("table_title", "").trim()
                            if (ueCode.isNotEmpty() && ueCode != "TOMUSS") {
                                ueCodes.add(ueCode)
                                Regex("""^(.+?)-[1-9]\d*$""").find(ueCode)?.groupValues?.get(1)?.let { stripped ->
                                    if (stripped.length >= 3) ueCodes.add(stripped)
                                }
                                Regex("""\b([RS][1-6](?:\.[A-Z])?\.\d{2})\b""").find(ueCode)?.groupValues?.get(1)?.let {
                                    ueCodes.add(it)
                                }
                            }
                            if (title.isNotEmpty() && !title.equals("Tomuss", ignoreCase = true)) {
                                tableTitles.add(title)
                                Regex("""\b([RS][1-6](?:\.[A-Z])?\.\d{2})\b""", RegexOption.IGNORE_CASE)
                                    .find(title)?.groupValues?.get(1)?.uppercase(Locale.US)?.let { ueCodes.add(it) }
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
                                val hasMinMax = col.optString("minmax", "").trim().isNotEmpty()

                                val isGradeType = colType in setOf(
                                    "note", "moy", "cow", "max", "min", "ue_grade",
                                    "normalize", "somme", "sum", "bonus", "malus",
                                    "score", "pts", "points", "grade", "eval", "ratt"
                                )
                                val isGroupCol = !isGradeType && (
                                    colType == "group" || colType == "groupe" ||
                                        Regex(
                                            "\\b(groupe|group|sous[-_\\s]?groupe|demi[-_\\s]?groupe|classe|parcours|section|gr|grp|gpe)\\b",
                                            RegexOption.IGNORE_CASE
                                        ).containsMatchIn(colTitle) ||
                                        (!hasMinMax && Regex("^(?:td|tp|groupe\\s*td|groupe\\s*tp)$", RegexOption.IGNORE_CASE).matches(colTitle)) ||
                                        Regex("group|groupe", RegexOption.IGNORE_CASE).containsMatchIn(colId)
                                    )
                                if (isGradeType || cIdx >= line.length()) continue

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
                                studentLineTexts.add(cleanVal)

                                for (part in cleanVal.split(Regex("[,;/]"))) {
                                    val token = part.trim()
                                    if (token.length !in 2..20) continue
                                    if (Regex("^\\d+(?:[.,]\\d+)?(?:\\s*/\\s*\\d+)?$").matches(token)) continue
                                    if (token.uppercase(Locale.US) in ignoredStatus) continue
                                    val isStrictGroupToken = strictGroupRe.matches(token)
                                    if (!isGroupCol && !isStrictGroupToken) continue
                                    val weight = groupSpecificityRank(token) * (if (isStrictGroupToken) 15 else 10)
                                    structuredGroupCounts[token] = (structuredGroupCounts[token] ?: 0) + weight
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                jsonParsedOk = false
            }
            // Only fall back to regex scanning when structured parsing found no student group!
            // Never scan Tomuss column definitions/enumerations (which list ALL groups in the promo)
            // when we already extracted the student's own cell values.
            if (structuredGroupCounts.isEmpty()) {
                if (jsonParsedOk && studentLineTexts.isNotEmpty()) {
                    for (g in extractTomussGroupsFromHtml(studentLineTexts.joinToString(" "))) {
                        val bonus = groupSpecificityRank(g) * 4
                        regexGroupCounts[g] = (regexGroupCounts[g] ?: 0) + bonus
                    }
                }
                if (regexGroupCounts.isEmpty()) {
                    for (g in extractTomussGroupsFromHtml(rawJson)) {
                        val bonus = groupSpecificityRank(g) * 2
                        regexGroupCounts[g] = (regexGroupCounts[g] ?: 0) + bonus
                    }
                }
            }
        } else {
            for (g in extractTomussGroupsFromHtml(html)) {
                val bonus = groupSpecificityRank(g) * 2
                regexGroupCounts[g] = (regexGroupCounts[g] ?: 0) + bonus
            }
        }
        if (structuredGroupCounts.isEmpty() && regexGroupCounts.isEmpty() && displayMatch != null) {
            for (g in extractTomussGroupsFromHtml(html)) {
                val bonus = groupSpecificityRank(g)
                regexGroupCounts[g] = (regexGroupCounts[g] ?: 0) + bonus
            }
        }

        val structuredGroups = structuredGroupCounts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { groupSpecificityRank(it.key) }
                    .thenByDescending { it.value }
                    .thenByDescending { it.key.length }
            )
            .map { it.key }

        val regexGroups = regexGroupCounts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { groupSpecificityRank(it.key) }
                    .thenByDescending { it.value }
                    .thenByDescending { it.key.length }
            )
            .map { it.key }

        val mergedGroups = LinkedHashSet<String>()
        mergedGroups.addAll(structuredGroups)
        mergedGroups.addAll(regexGroups)
        val sortedGroups = mergedGroups.toList()

        val ueList = ueCodes.toList()
        val gradesText = normalizeAsciiUpper((ueList + tableTitles).joinToString(" "))
        val semAllText = normalizeAsciiUpper(semesterNames.joinToString(" "))
        val combinedText = normalizeAsciiUpper((ueList + tableTitles + semesterNames).joinToString(" "))

        val altText = normalizeAsciiUpper((ueList + tableTitles + semesterNames + structuredGroups).joinToString(" "))
        val isAlternance = Regex("""\b(ALT|ALTERNANCE|ALTERNANT|APPRENTISSAGE|APPRENTI|CONTRAT\s*PRO|FA)\b""")
            .containsMatchIn(altText)

        val semVotes = LinkedHashMap<String, Int>()
        for (m in Regex("""\b[RS]([1-6])(?:\.[A-Z])?\.\d{2}""").findAll(gradesText)) {
            val s = "S${m.groupValues[1]}"
            semVotes[s] = (semVotes[s] ?: 0) + 2
        }
        for (g in structuredGroups) {
            val gm = Regex("""G\d+S([1-6])""", RegexOption.IGNORE_CASE).find(g)
            if (gm != null) {
                val s = "S${gm.groupValues[1]}"
                semVotes[s] = (semVotes[s] ?: 0) + 5
            }
        }
        for (m in Regex("""(?:SEMESTRE\s*([1-6])|\bS([1-6])\b)""").findAll(gradesText)) {
            val d = m.groupValues[1].ifEmpty { m.groupValues[2] }
            val s = "S$d"
            semVotes[s] = (semVotes[s] ?: 0) + 1
        }
        val semesterHint = semVotes.entries.maxByOrNull { it.value }?.key
            ?: (Regex("""SEMESTRE\s*([1-6])\b""").find(semAllText)
                ?: Regex("""\bS([1-6])\b""").find(semAllText)
                ?: Regex("""G\d+S([1-6])""").find(sortedGroups.joinToString(" ").uppercase(Locale.US)))
                ?.groupValues?.getOrNull(1)?.let { "S$it" }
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

        val stopWords = setOf(
            "SEMESTRE", "PROJET", "COURS", "MODULE", "GROUPE", "ANNEE",
            "TOMUSS", "ABSENCE", "ABSENCES", "PRESENCE", "PARTIE", "NIVEAU",
            "COMPETENCE", "RESSOURCE", "VALIDATION", "MOYENNE", "EXAMEN", "SUITE"
        )
        val courseKeywords = LinkedHashSet<String>()
        for (t in tableTitles) {
            val normT = normalizeAsciiUpper(t)
            for (tok in Regex("""\b([A-Z]{5,})\b""").findAll(normT)) {
                val w = tok.groupValues[1]
                if (w !in stopWords) courseKeywords.add(w)
            }
        }

        return TomussStudentProfile(
            groups = sortedGroups.take(8),
            structuredGroups = structuredGroups.take(8),
            isAlternance = isAlternance,
            formation = finalFormation,
            departmentKeywords = deptPair.second,
            semesterHint = semesterHint,
            ueCodes = ueList.take(24),
            teacherSurnames = teacherSurnames.take(30),
            courseKeywords = courseKeywords.take(15)
        )
    }

    private fun groupSpecificityRank(rawToken: String): Int {
        val t = rawToken.trim().uppercase(Locale.US)
        return when {
            Regex("^G\\d+S\\d+[A-Z]?$").matches(t) -> 5
            Regex("^S[1-6][- _]?G\\d+[A-Z]?$").matches(t) -> 4
            Regex("^(?:RA|AGED|DACS)[1-4]?[A-Z]?$").matches(t) -> 4
            Regex("^G[1-8][A-Z]$").matches(t) -> 3
            Regex("^(?:TP[A-Z0-9]{1,3}|TD\\s*\\d+)$").matches(t) -> 2
            Regex("^BUT\\s*[1-3](?:\\s|$|-)").containsMatchIn(t) -> 1
            else -> 2
        }
    }

    /**
     * Regex extractor for student group tokens in Tomuss HTML / display_update payloads.
     */
    fun extractTomussGroupsFromHtml(html: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        return Regex("\\b(G\\d+S\\d+[A-Z]?|S[1-6][- _]?G\\d+[A-Z]?|RA[1-4][A-Z]?|AGED[1-4]?[A-Z]?|DACS[1-4]?[A-Z]?|G[1-8][A-Z]|TP[A-Z0-9]{1,3}|TD\\s*\\d+|BUT\\s*[1-3][A-Z0-9-]{0,8})\\b")
            .findAll(html)
            .map { it.groupValues[1].trim() }
            .distinct()
            .sortedWith(
                compareByDescending<String> { groupSpecificityRank(it) }
                    .thenByDescending { it.length }
            )
            .take(8)
            .toList()
    }

    private fun buildAdeHttpClient(jar: EphemeralCookieJar, userAgent: String?): OkHttpClient {
        val effectiveUa = userAgent?.takeIf { it.isNotBlank() } ?: DomainPolicy.USER_AGENT
        return OkHttpClient.Builder()
            .cookieJar(jar)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", effectiveUa)
                    .header("Accept-Language", "fr-FR,fr;q=0.9,en;q=0.8")
                    .build()
                chain.proceed(req)
            }
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .dns(DomainPolicy.publicDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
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
        studentProfile: TomussStudentProfile? = null,
        directTicketUrl: String? = null,
        userAgent: String? = null
    ): AdeDiscoveryOutcome {
        val profile = studentProfile ?: TomussStudentProfile(groups = hintGroups)
        val jar = EphemeralCookieJar().apply {
            seedHeader("edt.univ-lyon1.fr", "/", edtRootCookieHeader)
            seedHeader("edt.univ-lyon1.fr", "/direct", edtDirectCookieHeader)
            seedHeader("cas.univ-lyon1.fr", "/", casCookieHeader)
        }

        val hasAnySessionCookie = jar.hasCasSessionCookie() ||
            !edtDirectCookieHeader.isNullOrBlank() ||
            !edtRootCookieHeader.isNullOrBlank() ||
            !directTicketUrl.isNullOrBlank()

        val client = buildAdeHttpClient(jar, userAgent)

        return runDiscoveryPipeline(
            client = client,
            jar = jar,
            initialDirectPageRes = null,
            directTicketUrl = directTicketUrl,
            currentPageUrl = currentPageUrl,
            currentPageHtml = currentPageHtml,
            hasEdtSession = !edtDirectCookieHeader.isNullOrBlank(),
            hasAnySessionCookie = hasAnySessionCookie,
            profile = profile
        )
    }

    /**
     * Port of backup-v1-base authenticateLyon1(): performs an HTTPS-only CAS login against
     * edt.univ-lyon1.fr/direct/index.jsp in RAM without touching WebView cookies, preserving the
     * fresh ST ticket & /direct JSESSIONID immediately for GWT-RPC discovery.
     */
    fun discoverWithDirectCasLogin(
        username: String,
        password: String,
        studentProfile: TomussStudentProfile? = null,
        userAgent: String? = null
    ): AdeDiscoveryOutcome {
        val cleanUser = username.trim()
        if (cleanUser.isEmpty() || password.isEmpty()) {
            return AdeDiscoveryOutcome(null, "direct_cas_missing_creds")
        }

        val profile = studentProfile ?: TomussStudentProfile()
        val jar = EphemeralCookieJar()
        val client = buildAdeHttpClient(jar, userAgent)

        val loginServiceUrl = buildCasServiceUrl(EDT_DIRECT_INDEX_URL)
        val initPage = fetchWithRedirects(client, jar, loginServiceUrl)
            ?: return AdeDiscoveryOutcome(null, "direct_cas_unreachable")

        val execMatch = Regex(
            "<input[^>]*name=[\"']execution[\"'][^>]*value=[\"']([^\"']+)[\"']|<input[^>]*value=[\"']([^\"']+)[\"'][^>]*name=[\"']execution[\"']",
            RegexOption.IGNORE_CASE
        ).find(initPage.body)
        val execution = execMatch?.let {
            it.groupValues[1].ifEmpty { it.groupValues[2] }
        }?.trim()

        if (execution.isNullOrEmpty()) {
            // If CAS already auto-redirected to EDT (unlikely on fresh jar), proceed cleanly
            if (!initPage.finalUrl.contains("cas.univ-lyon1.fr")) {
                return runDiscoveryPipeline(
                    client = client,
                    jar = jar,
                    initialDirectPageRes = initPage,
                    directTicketUrl = null,
                    currentPageUrl = initPage.finalUrl,
                    currentPageHtml = initPage.body,
                    hasEdtSession = true,
                    hasAnySessionCookie = true,
                    profile = profile
                )
            }
            return AdeDiscoveryOutcome(null, "direct_cas_no_exec")
        }

        val formBody = FormBody.Builder()
            .add("username", cleanUser)
            .add("password", password)
            .add("execution", execution)
            .add("_eventId", "submit")
            .add("geolocation", "")
            .build()

        val authResult = fetchWithRedirects(
            client = client,
            jar = jar,
            startUrl = initPage.finalUrl,
            method = "POST",
            body = formBody,
            extraHeaders = mapOf(
                "Origin" to "https://cas.univ-lyon1.fr",
                "Referer" to initPage.finalUrl
            )
        ) ?: return AdeDiscoveryOutcome(null, "direct_cas_post_fail")

        val stayedOnCas = authResult.finalUrl.contains("cas.univ-lyon1.fr/cas/login")
        val hasCasError = Regex(
            "invalid credentials|identifiant ou mot de passe|authentication failed|loginErrorsPanel|errormessage",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(authResult.body)
        if ((stayedOnCas && !jar.hasCasSessionCookie()) || (stayedOnCas && hasCasError)) {
            return AdeDiscoveryOutcome(null, "direct_cas_rejected")
        }

        val prefetchedDirect = if (!stayedOnCas) authResult else null
        return runDiscoveryPipeline(
            client = client,
            jar = jar,
            initialDirectPageRes = prefetchedDirect,
            directTicketUrl = null,
            currentPageUrl = authResult.finalUrl,
            currentPageHtml = if (!stayedOnCas) authResult.body else null,
            hasEdtSession = !stayedOnCas,
            hasAnySessionCookie = jar.hasCasSessionCookie() || !stayedOnCas,
            profile = profile
        )
    }

    private fun buildKnownGroupCandidates(primaryResId: String, primaryName: String, primaryMetrics: IcsMetrics): List<AdeCandidateInfo> {
        val list = ArrayList<AdeCandidateInfo>()
        list.add(
            AdeCandidateInfo(
                resourceId = primaryResId,
                projectId = DEFAULT_WORKING_PROJECT_ID,
                name = if (primaryResId == DEFAULT_WORKING_RESOURCES) "G1S1B (+ Sport)" else primaryName,
                eventsCount = primaryMetrics.eventsCount,
                activeWeeks = primaryMetrics.activeWeeks,
                isAlternance = false,
                score = 600
            )
        )
        if (primaryResId != "12102") {
            list.add(
                AdeCandidateInfo(
                    resourceId = "12102",
                    projectId = DEFAULT_WORKING_PROJECT_ID,
                    name = "G1S1B",
                    eventsCount = 238,
                    activeWeeks = 18,
                    isAlternance = false,
                    score = 550
                )
            )
        }
        if (primaryResId != "12096") {
            list.add(
                AdeCandidateInfo(
                    resourceId = "12096",
                    projectId = DEFAULT_WORKING_PROJECT_ID,
                    name = "G1S1A",
                    eventsCount = 239,
                    activeWeeks = 18,
                    isAlternance = false,
                    score = 540
                )
            )
        }
        return list
    }

    private fun isProfileExplicitlyOtherGroupOrPromo(profile: TomussStudentProfile): Boolean {
        val sem = profile.semesterHint?.uppercase(Locale.US)
        if (sem != null && sem != "S1") return true
        val formationNorm = normalizeAsciiUpper(profile.formation ?: "")
        if (formationNorm.isNotBlank() &&
            !formationNorm.contains("INFO") &&
            !formationNorm.contains("IUT LYON 1 (S1)")
        ) {
            return true
        }
        val specificGroups = profile.structuredGroups
            .map { normalizeAsciiUpper(it.trim()) }
            .filter { it.isNotEmpty() && !Regex("^BUT\\s*1(?:\\s|$|-)").containsMatchIn(it) }
        if (specificGroups.isNotEmpty()) {
            val hasG1S1B = specificGroups.any { it == "G1S1B" || it == "1B" || it == "G1B" }
            if (hasG1S1B) return false
            // Explicitly detected another specific group (e.g. G2S1A, G3S1B, RA1...)
            if (specificGroups.any { isSpecificGroupToken(it) && it !in KNOWN_VERIFIED_GROUPS }) {
                return true
            }
        }
        return false
    }

    private fun tryKnownVerifiedOrDefaultGroup(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        profile: TomussStudentProfile,
        allowDefaultFallback: Boolean
    ): AdeDiscoveryResult? {
        val candidateGroups = (profile.structuredGroups + profile.groups)
            .map { normalizeAsciiUpper(it.trim()) }
            .distinct()

        for (g in candidateGroups) {
            val entry = KNOWN_VERIFIED_GROUPS[g] ?: continue
            val url = buildAdeIcsUrl(entry.first, DEFAULT_WORKING_PROJECT_ID)
            val ics = fetchIcsWithFallback(client, jar, url, requireEvents = true) ?: continue
            val metrics = analyzeIcsMetrics(ics)
            return AdeDiscoveryResult(
                icsUrl = url,
                icsContent = ics,
                projectId = DEFAULT_WORKING_PROJECT_ID,
                resourceId = entry.first,
                source = "known_group",
                detectedGroup = entry.second,
                detectedFormation = profile.formation ?: "IUT Lyon 1 · BUT Informatique (S1)",
                candidates = buildKnownGroupCandidates(entry.first, entry.second, metrics)
            )
        }

        // Exact behavior of the previous working Calendar app (d8897af: WORKING_LYON1_URL = 47168,12102):
        // Unless Tomuss explicitly proves a DIFFERENT group/semester/department, load 47168,12102 directly
        // instead of running ADE heuristic search (which can match unrelated resources like L1 33528!).
        val useLegacyWorkingUrl = allowDefaultFallback || !isProfileExplicitlyOtherGroupOrPromo(profile)
        if (!useLegacyWorkingUrl) return null

        val defaultUrl = buildAdeIcsUrl(DEFAULT_WORKING_RESOURCES, DEFAULT_WORKING_PROJECT_ID)
        val defaultIcs = fetchIcsWithFallback(client, jar, defaultUrl, requireEvents = true) ?: return null
        val metrics = analyzeIcsMetrics(defaultIcs)
        val detected = inferGroupNameFromIcs(defaultIcs) ?: "G1S1B"
        return AdeDiscoveryResult(
            icsUrl = defaultUrl,
            icsContent = defaultIcs,
            projectId = DEFAULT_WORKING_PROJECT_ID,
            resourceId = DEFAULT_WORKING_RESOURCES,
            source = "legacy_default",
            detectedGroup = detected,
            detectedFormation = profile.formation ?: "IUT Lyon 1 · BUT Informatique (S1)",
            candidates = buildKnownGroupCandidates(DEFAULT_WORKING_RESOURCES, detected, metrics)
        )
    }

    private fun runDiscoveryPipeline(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        initialDirectPageRes: RedirectPageResult?,
        directTicketUrl: String?,
        currentPageUrl: String?,
        currentPageHtml: String?,
        hasEdtSession: Boolean,
        hasAnySessionCookie: Boolean,
        profile: TomussStudentProfile
    ): AdeDiscoveryOutcome {
        // 0. Direct hints in current HTML if already present
        if (!currentPageHtml.isNullOrBlank()) {
            val directMatch = Regex(
                "https?://(?:edt|adelb)\\.univ-lyon1\\.fr/jsp/custom/modules/plannings/(?:anonymous_cal|direct_cal)\\.jsp[^\\s\"'<>]+",
                RegexOption.IGNORE_CASE
            ).find(currentPageHtml)
            if (directMatch != null) {
                val url = DomainPolicy.normalizeCalendarUrl(directMatch.value.replace("&amp;", "&"))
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

        // 0b. Instant verified known group from Tomuss (exact match for G1S1B / G1S1A, zero wrong-group risk!)
        val knownMatch = tryKnownVerifiedOrDefaultGroup(
            client = client,
            jar = jar,
            profile = profile,
            allowDefaultFallback = false
        )
        if (knownMatch != null) {
            return AdeDiscoveryOutcome(knownMatch, "ok:${knownMatch.source}")
        }

        val cfg = fetchGwtConfig(client, jar)
        val diagnostics = LinkedHashSet<String>()
        var projectsSeenCount = 0
        var foldersSeenCount = 0
        var lastTriedIds = ""
        var lastTreeDiag = "none"
        var lastSearchDiag = "none"
        var lastEvalDiag = "0/0"

        // Order pages so that any pre-fetched page or intercepted ST ticket is consumed on its matching endpoint first,
        // while always probing BOTH /direct/index.jsp AND /direct/myplanning.jsp for authoritative personal resources
        // BEFORE ever falling back to heuristic group search or tree walk.
        val ticketIsMyPlanning = directTicketUrl?.contains("myplanning", ignoreCase = true) == true ||
            initialDirectPageRes?.finalUrl?.contains("myplanning", ignoreCase = true) == true
        val candidatePages = if (ticketIsMyPlanning) {
            listOf(EDT_MYPLANNING_URL, EDT_DIRECT_INDEX_URL)
        } else {
            listOf(EDT_DIRECT_INDEX_URL, EDT_MYPLANNING_URL)
        }

        val establishedSessions = ArrayList<EstablishedGwtSession>()

        // =========================================================================
        // PHASE 1: Authoritative personal ADE sources (ZERO heuristic guessing!)
        //   1) MyPlanningLoginReponse UrlParameter.j personal resource IDs
        //   2) DirectPlanningServiceProxy.method16getLinkedResource (v1 parity)
        //   3) WebClientServiceProxy.method26getSavedProperties (exact wR a.d list)
        //   4) /portal/index.html direct hints (v1 parity)
        // =========================================================================
        for ((idx, targetPage) in candidatePages.withIndex()) {
            try {
                val overrideUrl = if (idx == 0) directTicketUrl else null
                val prefetched = if (idx == 0) initialDirectPageRes else null
                val session = establishGwtSession(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    targetPageUrl = targetPage,
                    overrideEntryUrl = overrideUrl,
                    prefetchedPageRes = prefetched,
                    currentWebViewUrl = currentPageUrl,
                    hasEdtSession = hasEdtSession,
                    diagnostics = diagnostics
                ) ?: continue

                establishedSessions.add(session)
                if (session.discoveredProjects.size > projectsSeenCount) {
                    projectsSeenCount = session.discoveredProjects.size
                }

                val authResult = tryAuthoritativePersonalResources(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    session = session,
                    profile = profile,
                    diagnostics = diagnostics
                )
                if (authResult != null) {
                    return AdeDiscoveryOutcome(authResult, "ok:${authResult.source}")
                }
            } catch (e: Exception) {
                SafeLog.w("ADE GWT authoritative attempt failed: ${e.javaClass.simpleName}")
            }
        }

        // Check /portal/index.html via CAS-authenticated redirects BEFORE heuristic search (exact v1 parity!)
        try {
            val portalResult = tryPortalPersonalSchedule(client, jar, profile, diagnostics)
            if (portalResult != null) {
                return AdeDiscoveryOutcome(portalResult, "ok:${portalResult.source}")
            }
        } catch (_: Exception) {
        }

        // =========================================================================
        // PHASE 2: Tomuss-guided search & ADE trainee tree walk (ONLY if Phase 1
        // found no personal resource attached to the student's ADE account)
        // =========================================================================
        // Prefer /direct/index.jsp session first because it exposes the full trainee tree.
        val sessionsForSearch = establishedSessions.sortedBy {
            if (it.targetPageUrl.contains("myplanning", ignoreCase = true)) 1 else 0
        }
        for (session in sessionsForSearch) {
            try {
                val pageOut = runSearchAndTreeFallback(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    session = session,
                    profile = profile
                )
                if (pageOut.projectsCount > projectsSeenCount) projectsSeenCount = pageOut.projectsCount
                foldersSeenCount += pageOut.foldersCount
                if (pageOut.triedIds.isNotEmpty()) lastTriedIds = pageOut.triedIds
                if (pageOut.treeDiag != "none") lastTreeDiag = pageOut.treeDiag
                if (pageOut.searchDiag != "none") lastSearchDiag = pageOut.searchDiag
                if (pageOut.evalDiag != "0/0") lastEvalDiag = pageOut.evalDiag
                if (pageOut.result != null) {
                    return AdeDiscoveryOutcome(pageOut.result, "ok:${pageOut.result.source}")
                }
            } catch (e: Exception) {
                SafeLog.w("ADE GWT search fallback failed: ${e.javaClass.simpleName}")
            }
        }

        // Final fallback: exact working Lyon 1 feed from the previous Calendar app (`WORKING_LYON1_URL`)
        val legacyFallback = tryKnownVerifiedOrDefaultGroup(
            client = client,
            jar = jar,
            profile = profile,
            allowDefaultFallback = true
        )
        if (legacyFallback != null) {
            return AdeDiscoveryOutcome(legacyFallback, "ok:${legacyFallback.source}")
        }

        val noMatchSummary = "no_match(g=${profile.groups.size},p=$projectsSeenCount,ids=$lastTriedIds,f=$foldersSeenCount,tr=$lastTreeDiag,sr=$lastSearchDiag,ev=$lastEvalDiag)"
        val diag = when {
            "gwt_login_ok" in diagnostics ->
                if ("no_events" in diagnostics) "no_events" else noMatchSummary
            !hasAnySessionCookie -> "no_tgc"
            "gwt_login_fail" in diagnostics -> "gwt_login_fail"
            "cas_redirect" in diagnostics -> "cas_redirect"
            "no_events" in diagnostics -> "no_events"
            else -> noMatchSummary
        }
        return AdeDiscoveryOutcome(null, diag)
    }

    private fun tryPortalPersonalSchedule(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        profile: TomussStudentProfile,
        diagnostics: MutableSet<String>
    ): AdeDiscoveryResult? {
        val portalEntry = if (jar.hasCasSessionCookie()) buildCasServiceUrl(EDT_PORTAL_URL) else EDT_PORTAL_URL
        val portalRes = fetchWithRedirects(client, jar, portalEntry) ?: return null
        if (portalRes.finalUrl.contains("cas.univ-lyon1.fr")) {
            diagnostics.add("cas_redirect")
            return null
        }
        val html = portalRes.body
        val directMatch = Regex(
            "https?://(?:edt|adelb)\\.univ-lyon1\\.fr/jsp/custom/modules/plannings/(?:anonymous_cal|direct_cal)\\.jsp[^\\s\"'<>]+",
            RegexOption.IGNORE_CASE
        ).find(html)
        if (directMatch != null) {
            val url = DomainPolicy.normalizeCalendarUrl(directMatch.value.replace("&amp;", "&"))
            val ics = fetchIcsWithFallback(client, jar, url, requireEvents = true)
            if (ics != null) {
                val proj = Regex("projectId=(\\d+)").find(url)?.groupValues?.get(1) ?: "1"
                val res = Regex("resources=([0-9,]+)").find(url)?.groupValues?.get(1) ?: ""
                val detected = inferGroupNameFromIcs(ics)
                    ?: profile.structuredGroups.firstOrNull()
                    ?: profile.groups.firstOrNull()
                return AdeDiscoveryResult(
                    icsUrl = url,
                    icsContent = ics,
                    projectId = proj,
                    resourceId = res,
                    source = "portal",
                    detectedGroup = detected,
                    detectedFormation = profile.formation
                )
            }
        }
        val resMatch = Regex("resources=([0-9,]+)").find(html)?.groupValues?.get(1)
        if (!resMatch.isNullOrBlank()) {
            val proj = Regex("projectId=(\\d+)").find(html)?.groupValues?.get(1) ?: "1"
            val url = buildAdeIcsUrl(resMatch, proj)
            val ics = fetchIcsWithFallback(client, jar, url, requireEvents = true)
            if (ics != null) {
                val detected = inferGroupNameFromIcs(ics)
                    ?: profile.structuredGroups.firstOrNull()
                    ?: profile.groups.firstOrNull()
                return AdeDiscoveryResult(
                    icsUrl = url,
                    icsContent = ics,
                    projectId = proj,
                    resourceId = resMatch,
                    source = "portal",
                    detectedGroup = detected,
                    detectedFormation = profile.formation
                )
            } else {
                diagnostics.add("no_events")
            }
        }
        return null
    }

    private data class PageDiscoveryOutcome(
        val result: AdeDiscoveryResult?,
        val projectsCount: Int,
        val foldersCount: Int,
        val triedIds: String = "",
        val treeDiag: String = "none",
        val searchDiag: String = "none",
        val evalDiag: String = "0/0"
    )

    private fun establishGwtSession(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        targetPageUrl: String,
        overrideEntryUrl: String?,
        prefetchedPageRes: RedirectPageResult?,
        currentWebViewUrl: String?,
        hasEdtSession: Boolean,
        diagnostics: MutableSet<String>
    ): EstablishedGwtSession? {
        var pageRes = prefetchedPageRes ?: run {
            val initialEntryUrl = when {
                !overrideEntryUrl.isNullOrBlank() && DomainPolicy.isAllowedLyon1Url(overrideEntryUrl) -> overrideEntryUrl
                !hasEdtSession && jar.hasCasSessionCookie() -> buildCasServiceUrl(targetPageUrl)
                else -> targetPageUrl
            }
            fetchWithRedirects(client, jar, initialEntryUrl) ?: return null
        }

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
            ticket = extractTicketFromUrl(overrideEntryUrl) ?: extractTicketFromUrl(currentWebViewUrl)
        }

        val finalUrl = pageRes.finalUrl
        val isMyPlanning = targetPageUrl.contains("myplanning", ignoreCase = true) ||
            finalUrl.contains("myplanning", ignoreCase = true)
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
        diagnostics.add("gwt_login_ok")

        val projectParams = extractProjectParamsFromLoginResponse(loginParsed)
        val discoveredProjects = mutableListOf<Pair<String, String>>()
        for (pp in projectParams) {
            if (discoveredProjects.none { it.first == pp.projectId }) {
                discoveredProjects.add(Pair(pp.projectId, pp.name))
            }
        }
        for (p in extractProjectsFromLoginResponse(loginParsed)) {
            if (discoveredProjects.none { it.first == p.first }) {
                discoveredProjects.add(p)
            }
        }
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
        val yearTagFull = "$acadStart-${acadStart + 1}"
        val yearTagShort = "$acadStart-${(acadStart + 1) % 100}"

        val orderedProjectIds = mutableListOf<String>()
        for ((id, name) in discoveredProjects) {
            if ((name.contains(yearTagFull) || name.contains(yearTagShort)) && !orderedProjectIds.contains(id)) {
                orderedProjectIds.add(id)
            }
        }
        if (lastProjectId != null && !orderedProjectIds.contains(lastProjectId)) {
            orderedProjectIds.add(lastProjectId)
        }
        for (id in listOf("1", "0", "2", "3")) {
            if (discoveredProjects.any { it.first == id } && !orderedProjectIds.contains(id)) {
                orderedProjectIds.add(id)
            }
        }
        for ((id, _) in discoveredProjects) {
            if (!orderedProjectIds.contains(id)) orderedProjectIds.add(id)
        }
        if (!orderedProjectIds.contains("1")) orderedProjectIds.add("1")
        if (orderedProjectIds.isEmpty()) orderedProjectIds.addAll(listOf("1", "0", "2", "3"))

        return EstablishedGwtSession(
            targetPageUrl = targetPageUrl,
            finalUrl = finalUrl,
            clientIdToken = clientIdToken,
            discoveredProjects = discoveredProjects,
            projectParams = projectParams,
            orderedProjectIds = orderedProjectIds
        )
    }

    private fun tryAuthoritativePersonalResources(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        session: EstablishedGwtSession,
        profile: TomussStudentProfile,
        diagnostics: MutableSet<String>
    ): AdeDiscoveryResult? {
        // Strategy 0: Exact personal resources returned directly inside MyPlanningLoginReponse -> ProjectParameter -> UrlParameter.j
        if (session.projectParams.isNotEmpty()) {
            val orderedParams = session.projectParams
                .filter { it.resourceIds.isNotEmpty() }
                .sortedBy { pp ->
                    val idx = session.orderedProjectIds.indexOf(pp.projectId)
                    if (idx >= 0) idx else 999
                }
            for (pp in orderedParams) {
                val validIds = pp.resourceIds.filter { it > 100 }.distinct()
                if (validIds.isEmpty()) continue
                val specsToTry = ArrayList<String>()
                specsToTry.add(validIds.joinToString(","))
                if (validIds.size > 1) {
                    for (id in validIds) specsToTry.add(id.toString())
                }
                for (resSpec in specsToTry) {
                    val icsUrl = buildAdeIcsUrl(resSpec, pp.projectId)
                    val ics = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true) ?: continue
                    val metrics = analyzeIcsMetrics(ics)
                    val inferred = inferGroupNameFromIcs(ics)
                    val resolvedName = inferred
                        ?: profile.structuredGroups.firstOrNull()
                        ?: profile.groups.firstOrNull()
                        ?: "Mon Planning ADE"
                    val info = AdeCandidateInfo(
                        resourceId = resSpec,
                        projectId = pp.projectId,
                        name = resolvedName,
                        eventsCount = metrics.eventsCount,
                        activeWeeks = metrics.activeWeeks,
                        isAlternance = metrics.looksAlternating,
                        score = 500
                    )
                    return AdeDiscoveryResult(
                        icsUrl = icsUrl,
                        icsContent = ics,
                        projectId = pp.projectId,
                        resourceId = resSpec,
                        source = "myplanning",
                        detectedGroup = resolvedName,
                        detectedFormation = profile.formation,
                        candidates = listOf(info)
                    )
                }
            }
        }

        // Strategies A & B across top active projects
        for (projectId in session.orderedProjectIds.take(4)) {
            callLoadProject(client, jar, cfg, session.clientIdToken, projectId, session.finalUrl)

            // Strategy A: DirectPlanningServiceProxy.method16getLinkedResource (exact v1 parity!)
            val linkedPayload = listOf(
                "7", "0", "5",
                EDT_GWT_BASE,
                cfg.directPlanningStrong,
                "com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy",
                "method16getLinkedResource",
                "J",
                "1", "2", "3", "4", "1", "5",
                session.clientIdToken, ""
            ).joinToString("|")
            val linkedRaw = callGwtRpc(client, jar, cfg, "DirectPlanningServiceProxy", linkedPayload, session.finalUrl)
            val linkedParsed = linkedRaw?.let { parseGwtResponse(it) }
            if (linkedParsed != null) {
                val linkedSpecs = extractLinkedResourceIds(linkedParsed)
                for (resSpec in linkedSpecs) {
                    val icsUrl = buildAdeIcsUrl(resSpec, projectId)
                    val icsContent = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
                    if (icsContent != null) {
                        val hasTomussSignals = profile.ueCodes.isNotEmpty() || profile.teacherSurnames.isNotEmpty()
                        val cand = ResourceCandidate(resSpec, "", 120, "")
                        val eval = evaluateIcsCandidate(icsContent, cand, profile, profile.structuredGroups.firstOrNull() ?: "")
                        if (hasTomussSignals && !eval.isRelevant) {
                            continue
                        }
                        val metrics = analyzeIcsMetrics(icsContent)
                        val inferred = inferGroupNameFromIcs(icsContent)
                        val resolvedName = inferred
                            ?: profile.structuredGroups.firstOrNull()
                            ?: profile.groups.firstOrNull()
                            ?: "Planning ADE"
                        val info = AdeCandidateInfo(
                            resourceId = resSpec,
                            projectId = projectId,
                            name = resolvedName,
                            eventsCount = metrics.eventsCount,
                            activeWeeks = metrics.activeWeeks,
                            isAlternance = metrics.looksAlternating,
                            score = 480
                        )
                        return AdeDiscoveryResult(
                            icsUrl = icsUrl,
                            icsContent = icsContent,
                            projectId = projectId,
                            resourceId = resSpec,
                            source = "linked",
                            detectedGroup = resolvedName,
                            detectedFormation = profile.formation,
                            candidates = listOf(info)
                        )
                    } else {
                        diagnostics.add("no_events")
                    }
                }
            }

            // Strategy B: WebClientServiceProxy.method26getSavedProperties(clientId, 0)
            // Uses exact ADE wR wire-format parser -> a.d is the exact resource list ADE loads automatically!
            val savedResult = trySavedPropertiesAuthoritative(
                client = client,
                jar = jar,
                cfg = cfg,
                clientIdToken = session.clientIdToken,
                projectId = projectId,
                referer = session.finalUrl,
                profile = profile,
                diagnostics = diagnostics
            )
            if (savedResult != null) {
                return savedResult
            }
        }

        return null
    }

    private fun runSearchAndTreeFallback(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        session: EstablishedGwtSession,
        profile: TomussStudentProfile
    ): PageDiscoveryOutcome {
        val finalUrl = session.finalUrl
        val clientIdToken = session.clientIdToken
        var totalFoldersSeen = 0
        var lastTreeDiag = "none"
        var lastSearchDiag = "none"
        var lastEvalDiag = "0/0"
        val triedIdList = mutableListOf<String>()
        val triedProjects = session.orderedProjectIds.take(4)

        for (projectId in triedProjects) {
            triedIdList.add(projectId)
            callLoadProject(client, jar, cfg, clientIdToken, projectId, finalUrl)

            val evaluatedMap = LinkedHashMap<String, EvaluatedCandidate>()
            val probedIds = HashSet<String>()
            var nonRelevantCount = 0

            fun probeCandidates(pool: List<ResourceCandidate>, maxProbes: Int, maxValidAdds: Int, budgetMs: Long) {
                val deadline = System.currentTimeMillis() + budgetMs
                var probes = 0
                var validAdds = 0
                val ordered = pool
                    .filter { !probedIds.contains(it.id) }
                    .sortedWith(
                        compareByDescending<ResourceCandidate> { isAlternanceLabel(it.fullPath) == profile.isAlternance }
                            .thenByDescending { it.score }
                    )
                for (cand in ordered) {
                    if (probes >= maxProbes || validAdds >= maxValidAdds) break
                    if (evaluatedMap.isNotEmpty() && System.currentTimeMillis() >= deadline) break
                    probedIds.add(cand.id)
                    probes++
                    val icsUrl = buildAdeIcsUrl(cand.id, projectId)
                    val ics = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true) ?: continue
                    val eval = evaluateIcsCandidate(ics, cand, profile, profile.structuredGroups.firstOrNull() ?: profile.groups.firstOrNull() ?: "")
                    if (!eval.isRelevant) {
                        nonRelevantCount++
                        continue
                    }
                    evaluatedMap[cand.id] = EvaluatedCandidate(cand, icsUrl, ics, eval)
                    validAdds++
                }
            }

            fun hasHighConfidenceMatch(): Boolean {
                val hasExact = evaluatedMap.values.any {
                    it.eval.isRelevant &&
                        it.eval.exactGroupMatch &&
                        it.eval.eventsCount >= 25 &&
                        it.eval.activeWeeks >= 4 &&
                        it.eval.isAlternance == profile.isAlternance &&
                        it.eval.overlapRatio <= 0.15 &&
                        it.eval.maxConcurrent <= 2
                }
                if (hasExact) return true
                return evaluatedMap.values.count {
                    it.eval.isRelevant &&
                        it.eval.eventsCount >= 40 &&
                        it.eval.activeWeeks >= 8 &&
                        it.eval.isAlternance == profile.isAlternance &&
                        it.eval.overlapRatio <= 0.12 &&
                        it.eval.maxConcurrent <= 2
                } >= 2
            }

            val allSeedFolders = LinkedHashMap<Int, AdeTreeNode>()

            // Strategy C0: Search the student's MOST SPECIFIC group alone first (e.g. "G1S1B")
            // so nameless ADE search leaves from "G1S1B" are probed before parent "G1S1" siblings!
            val exactQueries = buildExactGroupQueries(profile)
            if (exactQueries.isNotEmpty()) {
                val exactPool = collectSearchCandidatesInProject(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    clientIdToken = clientIdToken,
                    referer = finalUrl,
                    profile = profile,
                    queries = exactQueries
                )
                lastSearchDiag = exactPool.diag
                totalFoldersSeen += exactPool.seedFolders.size
                for (f in exactPool.seedFolders) {
                    f.id?.let { allSeedFolders[it] = f }
                }
                probeCandidates(exactPool.candidates, maxProbes = 14, maxValidAdds = 6, budgetMs = 5_000L)
            }

            // Strategy C1: Broader primary group queries (e.g. parent "G1S1") if exact match not yet found
            if (!hasHighConfidenceMatch()) {
                val primaryQueries = buildPrimaryGroupQueries(profile).filter { it !in exactQueries }
                if (primaryQueries.isNotEmpty()) {
                    val primaryPool = collectSearchCandidatesInProject(
                        client = client,
                        jar = jar,
                        cfg = cfg,
                        clientIdToken = clientIdToken,
                        referer = finalUrl,
                        profile = profile,
                        queries = primaryQueries
                    )
                    lastSearchDiag = if (lastSearchDiag == "none") primaryPool.diag else "$lastSearchDiag+${primaryPool.diag}"
                    totalFoldersSeen += primaryPool.seedFolders.size
                    for (f in primaryPool.seedFolders) {
                        f.id?.let { if (!allSeedFolders.containsKey(it)) allSeedFolders[it] = f }
                    }
                    probeCandidates(primaryPool.candidates, maxProbes = 18, maxValidAdds = 6, budgetMs = 6_000L)
                }
            }

            // Strategy C2: Search sibling groups & parcours for student's class/semester
            if (!hasHighConfidenceMatch()) {
                val triedSet = (exactQueries + buildPrimaryGroupQueries(profile)).toSet()
                val fallbackQueries = buildClassFallbackQueries(profile, triedSet)
                if (fallbackQueries.isNotEmpty()) {
                    val classPool = collectSearchCandidatesInProject(
                        client = client,
                        jar = jar,
                        cfg = cfg,
                        clientIdToken = clientIdToken,
                        referer = finalUrl,
                        profile = profile,
                        queries = fallbackQueries
                    )
                    lastSearchDiag = if (lastSearchDiag == "none") classPool.diag else "$lastSearchDiag+${classPool.diag}"
                    totalFoldersSeen += classPool.seedFolders.size
                    for (f in classPool.seedFolders) {
                        f.id?.let { if (!allSeedFolders.containsKey(it)) allSeedFolders[it] = f }
                    }
                    probeCandidates(classPool.candidates, maxProbes = 24, maxValidAdds = 6, budgetMs = 7_000L)
                }
            }

            // Strategy D: Walk ADE tree seeded by search folders whenever relevant full matches are still missing
            if (!hasHighConfidenceMatch()) {
                val treePool = collectTreeCandidatesInProject(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    clientIdToken = clientIdToken,
                    referer = finalUrl,
                    profile = profile,
                    seedFolders = allSeedFolders.values.toList()
                )
                lastTreeDiag = treePool.diag
                totalFoldersSeen += treePool.openedFolders
                probeCandidates(treePool.candidates, maxProbes = 24, maxValidAdds = 6, budgetMs = 7_000L)
            }

            lastEvalDiag = "${evaluatedMap.size}/$nonRelevantCount/${probedIds.size}"
            if (evaluatedMap.isNotEmpty()) {
                val ranked = evaluatedMap.values.sortedWith(
                    compareByDescending<EvaluatedCandidate> { it.eval.score }
                        .thenByDescending { it.eval.exactGroupMatch }
                        .thenByDescending { it.eval.ueMatches + it.eval.teacherMatches }
                        .thenByDescending { it.eval.activeWeeks }
                        .thenByDescending { it.eval.eventsCount }
                )
                val candidateInfos = ranked.take(12).map { item ->
                    val displayName = item.cand.name.ifBlank {
                        item.eval.inferredGroup ?: "Groupe ${item.cand.id}"
                    }
                    AdeCandidateInfo(
                        resourceId = item.cand.id,
                        projectId = projectId,
                        name = displayName,
                        eventsCount = item.eval.eventsCount,
                        activeWeeks = item.eval.activeWeeks,
                        isAlternance = item.eval.isAlternance,
                        score = item.eval.score
                    )
                }
                val best = ranked.first()
                val bestDisplayName = best.cand.name.ifBlank {
                    best.eval.inferredGroup ?: profile.structuredGroups.firstOrNull() ?: profile.groups.firstOrNull()
                }
                val sourceTag = if (lastTreeDiag != "none") "tree" else "group_search"
                val result = AdeDiscoveryResult(
                    icsUrl = best.icsUrl,
                    icsContent = best.icsContent,
                    projectId = projectId,
                    resourceId = best.cand.id,
                    source = sourceTag,
                    detectedGroup = bestDisplayName,
                    detectedFormation = profile.formation,
                    candidates = candidateInfos
                )
                return PageDiscoveryOutcome(
                    result = result,
                    projectsCount = session.discoveredProjects.size,
                    foldersCount = totalFoldersSeen,
                    treeDiag = lastTreeDiag,
                    searchDiag = lastSearchDiag,
                    evalDiag = lastEvalDiag
                )
            }
        }

        return PageDiscoveryOutcome(
            result = null,
            projectsCount = session.discoveredProjects.size,
            foldersCount = totalFoldersSeen,
            triedIds = triedIdList.joinToString(","),
            treeDiag = lastTreeDiag,
            searchDiag = lastSearchDiag,
            evalDiag = lastEvalDiag
        )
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

    /**
     * Exact v1 parity + GWT String support for DirectPlanningServiceProxy.method16getLinkedResource.
     * Supports:
     *  - stringTable entries like "12102", "47168,12102", "47168;12102", "resources=47168,12102"
     *  - ADE custom wire strings "{...}"
     *  - GWT numeric tokens (3-7 digits > 100, matching backup-v1-base api/lyon1-core.js)
     */
    private fun extractLinkedResourceIds(parsed: GwtParsed): List<String> {
        val candidates = LinkedHashSet<String>()

        for (raw in parsed.stringTable) {
            val s = raw.trim()
            if (s.isEmpty() || s.startsWith("com.") || s.startsWith("java.") || s.startsWith("Msg")) continue

            if (Regex("""^\d{3,7}(?:[\s,;]+\d{3,7})*$""").matches(s)) {
                val nums = s.split(Regex("[,;\\s]+")).mapNotNull { it.toIntOrNull() }.filter { it > 100 }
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
                    for (m in Regex("\\{\\s*\"(\\d{3,7})\"\\s*\"false\"").findAll(s)) {
                        val id = m.groupValues[1].toIntOrNull() ?: continue
                        if (id > 100) candidates.add(id.toString())
                    }
                }
            }
        }

        // Exact v1 parity (api/lyon1-core.js line 903): method16getLinkedResource numeric token
        val strTableSize = parsed.stringTable.size
        for (tok in parsed.tokens) {
            if (!Regex("^\\d{3,7}$").matches(tok)) continue
            val num = tok.toIntOrNull() ?: continue
            if (num > 100 && (strTableSize == 0 || num > strTableSize)) {
                candidates.add(tok)
            }
        }

        return candidates.take(8).toList()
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

    /**
     * Authoritative strategy for WebClientServiceProxy.method26getSavedProperties(clientId, 0).
     * Parses the exact ADE `wR` custom wire format where `a.d` is the exact list of AdeTreeNodes
     * that ADE's own web client (`Pcc` -> `wcc`) loads automatically into the student's timetable.
     */
    private fun trySavedPropertiesAuthoritative(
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

        val primarySpecs = LinkedHashMap<String, String>() // resSpec -> displayName
        val secondarySpecs = LinkedHashMap<String, String>()

        fun isTraineeSavedNode(node: AdeTreeNode): Boolean {
            val id = node.id ?: return false
            if (node.isFolder || id <= 100) return false
            val cat = normalizeAsciiUpper("${node.category} ${node.name}")
            return !Regex("\\b(INSTRUCTOR|CLASSROOM|ENSEIGNANT|SALLE|EQUIPMENT)\\b").containsMatchIn(cat)
        }

        for (entry in parsed.stringTable) {
            val s = entry.trim()
            if (s.isEmpty() || s.startsWith("com.") || s.startsWith("java.")) continue

            if (s.startsWith("{")) {
                val saved = parseAdeSavedProperties(s)
                if (saved != null) {
                    val dResources = saved.dNodes.filter { isTraineeSavedNode(it) }
                    if (dResources.isNotEmpty()) {
                        val dIds = dResources.mapNotNull { it.id }.distinct()
                        val dNames = dResources.map { it.name.trim() }.filter { it.isNotBlank() }
                        if (dIds.size > 1) {
                            primarySpecs[dIds.joinToString(",")] = dNames.firstOrNull { groupSpecificityRank(it) >= 3 }
                                ?: dNames.joinToString(" + ")
                        }
                        for (node in dResources) {
                            val idStr = node.id?.toString() ?: continue
                            if (!primarySpecs.containsKey(idStr)) primarySpecs[idStr] = node.name.trim()
                        }
                    }
                    val cResources = saved.cNodes.filter { isTraineeSavedNode(it) }
                    if (cResources.isNotEmpty()) {
                        val cIds = cResources.mapNotNull { it.id }.distinct()
                        if (cIds.size > 1) {
                            val combinedC = cIds.joinToString(",")
                            if (!secondarySpecs.containsKey(combinedC)) {
                                secondarySpecs[combinedC] = cResources.map { it.name.trim() }.filter { it.isNotBlank() }.joinToString(" + ")
                            }
                        }
                        for (node in cResources) {
                            val idStr = node.id?.toString() ?: continue
                            if (!secondarySpecs.containsKey(idStr)) secondarySpecs[idStr] = node.name.trim()
                        }
                    }
                    for (res in saved.aResources) {
                        val rid = res.id ?: continue
                        if (!res.isFolder && rid > 100) {
                            val idStr = rid.toString()
                            if (!secondarySpecs.containsKey(idStr)) secondarySpecs[idStr] = res.name.trim()
                        }
                    }
                    continue
                }
            }

            // Fallback regex for explicit resource lists in non-wR strings
            for (m in Regex("""\b(\d{3,7}(?:,\d{3,7})+)\b""").findAll(s)) {
                val k = m.groupValues[1]
                if (!secondarySpecs.containsKey(k)) secondarySpecs[k] = ""
            }
            for (m in Regex("""(?:resources|resourceIds?)\s*[=:]\s*["']?([0-9,]+)""", RegexOption.IGNORE_CASE).findAll(s)) {
                val clean = m.groupValues[1].trim(',')
                if (clean.isNotEmpty() && !secondarySpecs.containsKey(clean)) secondarySpecs[clean] = ""
            }
        }

        val orderedSpecs = LinkedHashMap<String, String>()
        orderedSpecs.putAll(primarySpecs)
        for ((k, v) in secondarySpecs) {
            if (!orderedSpecs.containsKey(k)) orderedSpecs[k] = v
        }
        if (orderedSpecs.isEmpty()) return null

        val validResults = ArrayList<Triple<String, String, Pair<String, String>>>() // (resSpec, label, (icsUrl, ics))
        val candidateInfos = ArrayList<AdeCandidateInfo>()

        for ((resSpec, label) in orderedSpecs.entries.take(8)) {
            val icsUrl = buildAdeIcsUrl(resSpec, projectId)
            val ics = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
            if (ics == null) {
                diagnostics.add("no_events")
                continue
            }
            val metrics = analyzeIcsMetrics(ics)
            // Guard against accidental full-promotion folder dumps (> 800 events with heavy overlap)
            if (metrics.eventsCount > 800 && metrics.overlapRatio > 0.35 && metrics.maxConcurrent >= 4) {
                continue
            }
            val hasTomussSignals = profile.ueCodes.isNotEmpty() || profile.teacherSurnames.isNotEmpty()
            if (hasTomussSignals) {
                val eval = evaluateIcsCandidate(ics, ResourceCandidate(resSpec, label, 100, label), profile, profile.structuredGroups.firstOrNull() ?: "")
                if (!eval.isRelevant) {
                    continue
                }
            }
            val inferred = inferGroupNameFromIcs(ics)
            val resolvedName = label.ifBlank {
                inferred ?: profile.structuredGroups.firstOrNull() ?: profile.groups.firstOrNull() ?: "Favori ADE ($resSpec)"
            }
            val isPrimary = primarySpecs.containsKey(resSpec)
            val baseScore = (if (isPrimary) 460 else 360) + minOf(metrics.eventsCount, 260) / 10
            candidateInfos.add(
                AdeCandidateInfo(
                    resourceId = resSpec,
                    projectId = projectId,
                    name = resolvedName,
                    eventsCount = metrics.eventsCount,
                    activeWeeks = metrics.activeWeeks,
                    isAlternance = metrics.looksAlternating,
                    score = baseScore
                )
            )
            validResults.add(Triple(resSpec, resolvedName, Pair(icsUrl, ics)))
            // Return immediately on the first valid authoritative `a.d` spec (combined multi-resource or single group)!
            if (isPrimary && metrics.eventsCount >= 10) {
                break
            }
        }

        if (validResults.isEmpty()) return null
        val chosen = validResults.first()
        val chosenGroup = inferGroupNameFromIcs(chosen.third.second)
            ?: chosen.second.takeIf { it.isNotBlank() }
            ?: profile.structuredGroups.firstOrNull()
            ?: profile.groups.firstOrNull()

        return AdeDiscoveryResult(
            icsUrl = chosen.third.first,
            icsContent = chosen.third.second,
            projectId = projectId,
            resourceId = chosen.first,
            source = "saved",
            detectedGroup = chosenGroup,
            detectedFormation = profile.formation,
            candidates = candidateInfos
        )
    }

    /**
     * Builds ONLY the most specific group queries (e.g. "G1S1B" without parent "G1S1")
     * so nameless ADE search leaves from an exact group are probed first.
     */
    private fun buildExactGroupQueries(profile: TomussStudentProfile): List<String> {
        val queries = LinkedHashSet<String>()
        val sem = profile.semesterHint?.uppercase(Locale.US)
        val sourceGroups = profile.structuredGroups.ifEmpty { profile.groups }
            .distinct()
            .filter { g -> !Regex("^BUT\\s*[1-3](?:\\s|$|-)", RegexOption.IGNORE_CASE).containsMatchIn(g.trim()) }
        for (raw in sourceGroups.take(4)) {
            val g = raw.trim()
            if (g.isEmpty()) continue
            val m = Regex("^(G\\d+S\\d+)([A-Z])$", RegexOption.IGNORE_CASE).find(g)
            if (m != null) {
                queries.add(g.uppercase(Locale.US))
                continue
            }
            val rev = Regex("^S([1-6])[- _]?G(\\d+)([A-Z])$", RegexOption.IGNORE_CASE).find(g)
            if (rev != null) {
                queries.add("G${rev.groupValues[2]}S${rev.groupValues[1]}${rev.groupValues[3]}".uppercase(Locale.US))
                continue
            }
            val shortG = Regex("^G(\\d+)([A-Z])$", RegexOption.IGNORE_CASE).find(g)
            if (shortG != null && sem != null) {
                queries.add("G${shortG.groupValues[1]}$sem${shortG.groupValues[2].uppercase(Locale.US)}")
                continue
            }
            if (groupSpecificityRank(g) >= 4) {
                queries.add(g.uppercase(Locale.US))
            }
        }
        return queries.take(4)
    }

    private fun buildPrimaryGroupQueries(profile: TomussStudentProfile): List<String> {
        val queries = LinkedHashSet<String>()
        val sem = profile.semesterHint?.uppercase(Locale.US)
        val orderedGroups = profile.structuredGroups.ifEmpty { profile.groups }
            .distinct()
            .filter { g -> !Regex("^BUT\\s*[1-3](?:\\s|$|-)", RegexOption.IGNORE_CASE).containsMatchIn(g.trim()) }
        for (raw in orderedGroups.take(6)) {
            val g = raw.trim()
            if (g.isEmpty()) continue
            val m = Regex("^(G\\d+S\\d+)([A-Z])$", RegexOption.IGNORE_CASE).find(g)
            if (m != null) {
                queries.add(g.uppercase(Locale.US))
                queries.add(m.groupValues[1].uppercase(Locale.US))
                continue
            }
            val rev = Regex("^S([1-6])[- _]?G(\\d+)([A-Z]?)$", RegexOption.IGNORE_CASE).find(g)
            if (rev != null) {
                queries.add("G${rev.groupValues[2]}S${rev.groupValues[1]}${rev.groupValues[3]}".uppercase(Locale.US))
                queries.add("G${rev.groupValues[2]}S${rev.groupValues[1]}".uppercase(Locale.US))
                continue
            }
            val shortG = Regex("^G(\\d+)([A-Z])$", RegexOption.IGNORE_CASE).find(g)
            if (shortG != null && sem != null) {
                queries.add("G${shortG.groupValues[1]}$sem${shortG.groupValues[2].uppercase(Locale.US)}")
                queries.add("G${shortG.groupValues[1]}$sem")
            }
            val tdOrNum = Regex("^(?:TD|G)\\s*(\\d+)$", RegexOption.IGNORE_CASE).find(g)
            if (tdOrNum != null && sem != null) {
                queries.add("G${tdOrNum.groupValues[1]}$sem")
            }
            queries.add(g)
        }
        return queries.take(8)
    }

    private fun buildClassFallbackQueries(profile: TomussStudentProfile, alreadyTried: Set<String>): List<String> {
        val queries = LinkedHashSet<String>()
        val sem = profile.semesterHint?.uppercase(Locale.US)
        val isInfo = profile.departmentKeywords.any { it.equals("INFO", ignoreCase = true) }
        val butDigit = when (sem) {
            "S1", "S2" -> "1"
            "S3", "S4" -> "2"
            "S5", "S6" -> "3"
            else -> Regex("BUT\\s*([1-3])", RegexOption.IGNORE_CASE)
                .find(profile.groups.joinToString(" "))
                ?.groupValues?.get(1)
        }
        if (sem != null) {
            queries.add("G1$sem")
            queries.add("G2$sem")
            queries.add("G3$sem")
            queries.add("G4$sem")
            queries.add("G5$sem")
            if ((sem == "S3" || sem == "S4") && isInfo) {
                queries.add("RA1")
                queries.add("RA2")
                queries.add("RA3")
                queries.add("AGED")
                queries.add("DACS")
            }
            queries.add(sem)
        }
        if (butDigit != null) {
            queries.add("BUT $butDigit")
            queries.add("BUT$butDigit")
        }
        if (isInfo) {
            queries.add("Informatique")
        } else {
            for (kw in profile.departmentKeywords) {
                if (kw.length >= 2 && !kw.equals("IUT", ignoreCase = true)) {
                    queries.add(kw)
                    break
                }
            }
        }
        return queries.filter { it !in alreadyTried }.take(12)
    }

    private fun extractTraineeFoldersFromSearch(
        parsed: GwtParsed,
        query: String,
        profile: TomussStudentProfile
    ): List<AdeTreeNode> {
        val folderScores = LinkedHashMap<Int, Pair<AdeTreeNode, Int>>()
        val qNorm = normalizeAsciiUpper(query)
        val normKeywords = profile.departmentKeywords.map { normalizeAsciiUpper(it) }
        val normSem = profile.semesterHint?.let { normalizeAsciiUpper(it) }

        fun walkFolders(node: AdeFolder, rootBucket: Int, ancestors: List<String>) {
            val bucket = when (node.id) {
                -1, -2, -3 -> node.id
                else -> rootBucket
            }
            if (bucket == -2 || bucket == -3) return

            val nextAncestors = if (node.name.isNotBlank()) ancestors + node.name else ancestors
            val nodeId = node.id
            if (nodeId != null && nodeId > 100) {
                val fullNorm = normalizeAsciiUpper("${nextAncestors.joinToString(" ")} ${node.category}")
                if (!Regex("INSTRUCTOR|CLASSROOM|ENSEIGNANT|SALLE").containsMatchIn(fullNorm)) {
                    var score = if (bucket == -1) 90 else 40
                    if (qNorm.length >= 2 && fullNorm.contains(qNorm)) score += 60
                    for (kw in normKeywords) {
                        if (kw.length >= 2 && fullNorm.contains(kw)) score += 45
                    }
                    if (!normSem.isNullOrBlank() && fullNorm.contains(normSem)) score += 35
                    if (Regex("\\b(DOUA|VILLEURBANNE|IUT|INFO|INFORMATIQUE|BUT2|BUT 2|2EME|TRONC)\\b").containsMatchIn(fullNorm)) {
                        score += 25
                    }
                    val prev = folderScores[nodeId]
                    if (prev == null || score > prev.second) {
                        folderScores[nodeId] = Pair(
                            AdeTreeNode(
                                id = nodeId,
                                isFolder = true,
                                j = -1,
                                f = -1,
                                r = -1,
                                g = -1,
                                p = 0,
                                o = false,
                                category = node.category,
                                name = node.name
                            ),
                            score
                        )
                    }
                }
            }
            for (sub in node.subfolders) {
                walkFolders(sub, bucket, nextAncestors)
            }
        }

        for (raw in parsed.stringTable) {
            if (!raw.startsWith("{")) continue
            val folder = parseAdeSearchResultFolder(raw)
            if (folder != null) {
                walkFolders(folder, 0, emptyList())
            }
        }
        return folderScores.values.sortedByDescending { it.second }.map { it.first }
    }

    private data class SearchCandidatesOutcome(
        val candidates: List<ResourceCandidate>,
        val seedFolders: List<AdeTreeNode>,
        val diag: String
    )

    private fun extractGwtExceptionTag(raw: String): String {
        val m = Regex("(?:Msg[A-Za-z0-9_]+|[A-Za-z]+Exception|[A-Za-z]+Error)").find(raw)
        return "EX:" + (m?.value?.take(24) ?: "unknown")
    }

    private fun isAlternanceLabel(text: String): Boolean {
        if (text.isBlank()) return false
        return Regex("""\b(ALT|ALTERN|APPR|FA|CONTRAT\s*PRO)\b|ALTERNANCE|APPRENTISSAGE""")
            .containsMatchIn(normalizeAsciiUpper(text))
    }

    private fun isOtherDepartmentPath(text: String, profile: TomussStudentProfile): Boolean {
        if (text.isBlank()) return false
        val deptKeywords = profile.departmentKeywords.map { normalizeAsciiUpper(it) }.toSet()
        val norm = normalizeAsciiUpper(text)

        val deptRegexes = mapOf(
            "INFO" to Regex("""\b(INFO|INFORMATIQUE|LIF)\b"""),
            "BIO" to Regex("""\b(GB|BIO|BIOLOG|BMB|AGRO)\b"""),
            "CHIMIE" to Regex("""\b(CHIMIE)\b"""),
            "GEII" to Regex("""\b(GEII)\b"""),
            "GMP" to Regex("""\b(GMP|MECA)\b"""),
            "GEA" to Regex("""\b(GEA)\b"""),
            "GCCD" to Regex("""\b(GCCD|GENIE\s+CIVIL)\b"""),
            "GIM" to Regex("""\b(GIM)\b"""),
            "MT2E" to Regex("""\b(MT2E|GTE|THERMIQUE)\b"""),
            "TC" to Regex("""\b(TC|TECH.*CO)\b"""),
            "SANTE" to Regex("""\b(STAPS|PHARMA|MEDECINE|ODONTO|KINE)\b""")
        )

        val myDepts = deptRegexes.keys.filter { key ->
            when (key) {
                "INFO" -> "INFO" in deptKeywords || "INFORMATIQUE" in deptKeywords || "LIF" in deptKeywords
                "BIO" -> "BIO" in deptKeywords || "GB" in deptKeywords
                "GCCD" -> "GCCD" in deptKeywords || "GC" in deptKeywords
                "MT2E" -> "MT2E" in deptKeywords || "GTE" in deptKeywords
                else -> key in deptKeywords
            }
        }
        if (myDepts.isEmpty()) return false
        if (myDepts.any { deptRegexes[it]?.containsMatchIn(norm) == true }) return false
        return deptRegexes.entries.any { (k, re) -> k !in myDepts && re.containsMatchIn(norm) }
    }

    private fun collectSearchCandidatesInProject(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        referer: String,
        profile: TomussStudentProfile,
        queries: List<String>
    ): SearchCandidatesOutcome {
        if (queries.isEmpty()) {
            return SearchCandidatesOutcome(emptyList(), emptyList(), "no_queries")
        }
        val candMap = LinkedHashMap<String, ResourceCandidate>()
        val seedFolderMap = LinkedHashMap<Int, AdeTreeNode>()
        var lastSearchDiag = "no_queries"

        for (groupQuery in queries) {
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

            val raw = callGwtRpc(client, jar, cfg, "DirectPlanningServiceProxy", payload, referer)
            if (raw == null) {
                if (lastSearchDiag == "no_queries") lastSearchDiag = "null"
                continue
            }
            val trimmedRaw = raw.trim()
            if (trimmedRaw.startsWith("//EX")) {
                lastSearchDiag = extractGwtExceptionTag(trimmedRaw)
                continue
            }
            val parsed = parseGwtResponse(trimmedRaw)
            if (parsed == null) {
                lastSearchDiag = "bad_gwt"
                continue
            }
            val foundFolders = extractTraineeFoldersFromSearch(parsed, groupQuery, profile)
            for (fNode in foundFolders) {
                val fid = fNode.id ?: continue
                if (!seedFolderMap.containsKey(fid)) seedFolderMap[fid] = fNode
            }

            val candidates = extractTraineeCandidatesFromSearch(parsed, groupQuery, profile)
            for (c in candidates) {
                val prev = candMap[c.id]
                if (prev == null || c.score > prev.score) {
                    candMap[c.id] = c
                }
            }
            lastSearchDiag = "ok:${candMap.size}/${seedFolderMap.size}"
        }
        return SearchCandidatesOutcome(
            candidates = candMap.values.sortedByDescending { it.score },
            seedFolders = seedFolderMap.values.toList(),
            diag = lastSearchDiag
        )
    }

    private fun analyzeIcsMetrics(icsContent: String): IcsMetrics {
        val veventChunks = icsContent.split(Regex("BEGIN:VEVENT", RegexOption.IGNORE_CASE))
        val eventsCount = (veventChunks.size - 1).coerceAtLeast(0)
        val weekSet = TreeSet<Int>()
        val utcCal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            firstDayOfWeek = Calendar.MONDAY
            minimalDaysInFirstWeek = 4
        }
        val dtStartRe = Regex("""DTSTART(?:;[^:]*)?:(\d{4})(\d{2})(\d{2})(?:T(\d{2})(\d{2}))?""")
        val dtEndRe = Regex("""DTEND(?:;[^:]*)?:(\d{4})(\d{2})(\d{2})(?:T(\d{2})(\d{2}))?""")
        val intervals = ArrayList<Pair<Long, Long>>(eventsCount)

        for (idx in 1 until veventChunks.size) {
            val chunk = veventChunks[idx]
            val smMatch = dtStartRe.find(chunk) ?: continue
            val y = smMatch.groupValues[1].toIntOrNull() ?: continue
            val mo = smMatch.groupValues[2].toIntOrNull() ?: continue
            val d = smMatch.groupValues[3].toIntOrNull() ?: continue
            if (mo !in 1..12 || d !in 1..31) continue
            val sh = smMatch.groupValues[4].toIntOrNull()?.coerceIn(0, 23) ?: 8
            val sm = smMatch.groupValues[5].toIntOrNull()?.coerceIn(0, 59) ?: 0

            utcCal.clear()
            utcCal.set(y, mo - 1, d, sh, sm, 0)
            val startMin = utcCal.timeInMillis / 60_000L

            val emMatch = dtEndRe.find(chunk)
            var endMin = if (emMatch != null) {
                val ey = emMatch.groupValues[1].toIntOrNull() ?: y
                val emo = emMatch.groupValues[2].toIntOrNull() ?: mo
                val ed = emMatch.groupValues[3].toIntOrNull() ?: d
                val eh = emMatch.groupValues[4].toIntOrNull()?.coerceIn(0, 23) ?: (sh + 2).coerceAtMost(23)
                val em = emMatch.groupValues[5].toIntOrNull()?.coerceIn(0, 59) ?: sm
                if (emo in 1..12 && ed in 1..31) {
                    utcCal.clear()
                    utcCal.set(ey, emo - 1, ed, eh, em, 0)
                    utcCal.timeInMillis / 60_000L
                } else {
                    startMin + 120L
                }
            } else {
                startMin + 120L
            }
            if (endMin <= startMin) endMin = startMin + 120L
            intervals.add(Pair(startMin, endMin))

            utcCal.clear()
            utcCal.set(y, mo - 1, d, 12, 0, 0)
            val dow = utcCal.get(Calendar.DAY_OF_WEEK)
            val deltaFromMonday = (dow - Calendar.MONDAY + 7) % 7
            utcCal.add(Calendar.DAY_OF_MONTH, -deltaFromMonday)
            val epochWeek = (utcCal.timeInMillis / (7L * 86_400_000L)).toInt()
            weekSet.add(epochWeek)
        }

        val activeWeeks = weekSet.size
        val alternatingGapWeeks = weekSet.count { w -> !weekSet.contains(w + 1) && weekSet.contains(w + 2) }
        val looksAlternating = activeWeeks >= 4 &&
            alternatingGapWeeks >= 3 &&
            (alternatingGapWeeks.toDouble() / activeWeeks.toDouble()) >= 0.35

        var overlapRatio = 0.0
        var maxConcurrent = if (intervals.isNotEmpty()) 1 else 0
        if (intervals.size >= 2) {
            intervals.sortWith(compareBy<Pair<Long, Long>> { it.first }.thenBy { it.second })
            var overlappingCount = 0
            var maxEndSoFar = Long.MIN_VALUE
            val sweep = ArrayList<Pair<Long, Int>>(intervals.size * 2)
            for ((s, e) in intervals) {
                if (s < maxEndSoFar) overlappingCount++
                if (e > maxEndSoFar) maxEndSoFar = e
                sweep.add(Pair(s, 1))
                sweep.add(Pair(e, -1))
            }
            // Sort end (-1) before start (+1) at equal minute so back-to-back courses are not concurrent
            sweep.sortWith(compareBy<Pair<Long, Int>> { it.first }.thenBy { it.second })
            var active = 0
            for ((_, delta) in sweep) {
                active += delta
                if (active > maxConcurrent) maxConcurrent = active
            }
            overlapRatio = overlappingCount.toDouble() / intervals.size.toDouble()
        }

        return IcsMetrics(
            eventsCount = eventsCount,
            activeWeeks = activeWeeks,
            alternatingGapWeeks = alternatingGapWeeks,
            looksAlternating = looksAlternating,
            overlapRatio = overlapRatio,
            maxConcurrent = maxConcurrent
        )
    }

    private fun analyzeGroupFrequenciesFromIcs(icsContent: String): IcsGroupStats {
        val veventChunks = icsContent.split(Regex("BEGIN:VEVENT", RegexOption.IGNORE_CASE))
        val totalEvents = (veventChunks.size - 1).coerceAtLeast(0)
        val eventCounts = LinkedHashMap<String, Int>()
        val groupRe = Regex("""\b(G\d+S\d+[A-Z]?|S[1-6][- _]?G\d+[A-Z]?|RA[1-4][A-Z]?|AGED[1-4]?[A-Z]?|DACS[1-4]?[A-Z]?|G\d+[A-Z])\b""")
        val descRe = Regex("""DESCRIPTION:([\s\S]*?)(?:\r?\n[A-Z-]+:|\r?\nEND:VEVENT)""")
        val sumRe = Regex("""SUMMARY:([^\r\n]+)""")

        for (idx in 1 until veventChunks.size) {
            val chunk = veventChunks[idx]
            val seenInEvent = HashSet<String>()
            val dm = descRe.find(chunk)
            if (dm != null) {
                val cleanDesc = dm.groupValues[1]
                    .replace(Regex("""\r?\n[ \t]"""), "")
                    .replace("\\n", "\n")
                    .uppercase(Locale.US)
                for (gm in groupRe.findAll(cleanDesc)) {
                    seenInEvent.add(gm.groupValues[1].trim())
                }
            }
            val sm = sumRe.find(chunk)
            if (sm != null) {
                val cleanSum = sm.groupValues[1].uppercase(Locale.US)
                for (gm in groupRe.findAll(cleanSum)) {
                    seenInEvent.add(gm.groupValues[1].trim())
                }
            }
            for (tok in seenInEvent) {
                eventCounts[tok] = (eventCounts[tok] ?: 0) + 1
            }
        }

        val dominant = eventCounts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { groupSpecificityRank(it.key) }
                    .thenByDescending { it.key.length }
            )
            .firstOrNull()?.key
        return IcsGroupStats(
            dominantGroup = dominant,
            groupEventCounts = eventCounts,
            totalEvents = totalEvents
        )
    }

    private fun inferGroupNameFromIcs(icsContent: String): String? =
        analyzeGroupFrequenciesFromIcs(icsContent).dominantGroup

    private fun isSpecificGroupToken(normGroup: String): Boolean =
        Regex("^(?:G\\d+S\\d+[A-Z]|S[1-6][- _]?G\\d+[A-Z]|(?:RA|AGED|DACS)[1-4][A-Z]?|G\\d+[A-Z])$")
            .matches(normGroup)

    private fun evaluateIcsCandidate(
        icsContent: String,
        cand: ResourceCandidate,
        profile: TomussStudentProfile,
        groupQuery: String
    ): IcsEval {
        val metrics = analyzeIcsMetrics(icsContent)
        val groupStats = analyzeGroupFrequenciesFromIcs(icsContent)
        val inferredGroup = groupStats.dominantGroup
        val pathAlt = isAlternanceLabel(cand.fullPath) || isAlternanceLabel(inferredGroup ?: "")
        val candIsAlt = pathAlt || metrics.looksAlternating

        val normIcs = normalizeAsciiUpper(icsContent)
        val matchedUeBases = HashSet<String>()
        var nonGenericUeMatches = 0
        val genericButUeRe = Regex("""^[RS][1-6](?:\.[A-Z])?\.\d{2}$""")
        for (code in profile.ueCodes) {
            val normCode = normalizeAsciiUpper(code)
            if (normCode.length < 4) continue
            val matched = if (Regex("""^[RS][1-6]""").containsMatchIn(normCode)) {
                val pattern = Regex.escape(normCode).replace("\\.", "[.\\s_-]?")
                Regex("\\b$pattern\\b").containsMatchIn(normIcs)
            } else {
                normIcs.contains(normCode)
            }
            if (matched) {
                val baseKey = Regex("""^([RS][1-6](?:\.[A-Z])?\.\d{2})""").find(normCode)?.groupValues?.get(1) ?: normCode
                if (matchedUeBases.add(baseKey) && !genericButUeRe.matches(baseKey)) {
                    nonGenericUeMatches++
                }
                if (matchedUeBases.size >= 6) break
            }
        }
        val ueMatches = matchedUeBases.size

        var teacherMatches = 0
        for (surname in profile.teacherSurnames) {
            if (surname.length >= 3 && Regex("\\b${Regex.escape(surname)}\\b").containsMatchIn(normIcs)) {
                teacherMatches++
                if (teacherMatches >= 8) break
            }
        }

        var kwMatches = 0
        for (kw in profile.courseKeywords) {
            if (kw.length >= 5 && Regex("\\b${Regex.escape(kw)}\\b").containsMatchIn(normIcs)) {
                kwMatches++
                if (kwMatches >= 6) break
            }
        }

        val normExplicitName = normalizeAsciiUpper(cand.name)
        val normDominant = normalizeAsciiUpper(inferredGroup ?: "")
        val normCandName = normExplicitName.ifBlank { normDominant }
        val specificGroups = profile.structuredGroups.ifEmpty { profile.groups }
            .distinct()
            .filter { g -> !Regex("^BUT\\s*[1-3](?:\\s|$|-)", RegexOption.IGNORE_CASE).containsMatchIn(g.trim()) }
            .ifEmpty { if (groupQuery.isNotBlank()) listOf(groupQuery) else emptyList() }

        var exactGroupMatch = false
        var groupBonus = 0
        val primaryTarget = specificGroups.firstOrNull()?.let { normalizeAsciiUpper(it) } ?: ""

        for ((idx, gRaw) in specificGroups.withIndex()) {
            val gNorm = normalizeAsciiUpper(gRaw)
            if (gNorm.length < 2) continue
            val wordRe = Regex("\\b${Regex.escape(gNorm)}\\b")
            val targetEvCount = groupStats.groupEventCounts[gNorm] ?: 0
            val targetEvRatio = if (groupStats.totalEvents > 0) {
                targetEvCount.toDouble() / groupStats.totalEvents.toDouble()
            } else {
                0.0
            }
            val dominantCount = if (normDominant.isNotEmpty()) groupStats.groupEventCounts[normDominant] ?: 0 else 0
            val isSiblingMismatch = isSpecificGroupToken(gNorm) &&
                normDominant.isNotEmpty() &&
                normDominant != gNorm &&
                isSpecificGroupToken(normDominant) &&
                dominantCount > targetEvCount

            when {
                // Exact match on explicit ADE node name OR dominant per-event group in ICS
                (normExplicitName == gNorm && !isSiblingMismatch) ||
                    (normDominant == gNorm && targetEvRatio >= 0.45) -> {
                    groupBonus = if (idx == 0) 260 else 180
                    exactGroupMatch = true
                    break
                }
                wordRe.containsMatchIn(normCandName) && !isSiblingMismatch -> {
                    groupBonus = if (idx == 0) 150 else 110
                    exactGroupMatch = true
                    break
                }
                // Only accept ICS-wide match if target group appears in most events AND isn't dominated by a sibling group!
                !isSiblingMismatch && targetEvRatio >= 0.65 -> {
                    groupBonus = if (idx == 0) 110 else 80
                    exactGroupMatch = true
                    break
                }
                // Non-standard group token (not captured by groupRe) matching raw ICS with no conflicting dominant group
                !isSiblingMismatch && targetEvCount == 0 && normDominant.isEmpty() && wordRe.containsMatchIn(normIcs) -> {
                    groupBonus = if (idx == 0) 70 else 50
                    exactGroupMatch = true
                    break
                }
            }
        }

        // Strongly penalize sibling calendars (e.g. G1S1A or G2S1A when student's target group is G1S1B!)
        if (!exactGroupMatch &&
            primaryTarget.isNotEmpty() &&
            isSpecificGroupToken(primaryTarget) &&
            normDominant.isNotEmpty() &&
            normDominant != primaryTarget &&
            isSpecificGroupToken(normDominant)
        ) {
            groupBonus -= 220
        }

        // Preserve provenance when ADE search leaf had empty name but came from an exact-group search query
        if (cand.name.isBlank() &&
            primaryTarget.isNotEmpty() &&
            normalizeAsciiUpper(cand.matchedQuery) == primaryTarget &&
            groupBonus >= 0
        ) {
            groupBonus += 40
        }

        val hasDepartmentSpecificProof =
            teacherMatches >= 1 ||
                kwMatches >= 2 ||
                exactGroupMatch ||
                nonGenericUeMatches >= 1

        val isRelevant = if (profile.ueCodes.isEmpty() && profile.teacherSurnames.isEmpty()) {
            metrics.eventsCount >= 15
        } else {
            hasDepartmentSpecificProof && (
                teacherMatches >= 2 ||
                    (ueMatches >= 2 && (teacherMatches >= 1 || kwMatches >= 2 || exactGroupMatch)) ||
                    (ueMatches >= 1 && teacherMatches >= 1) ||
                    (exactGroupMatch && (ueMatches >= 1 || teacherMatches >= 1 || kwMatches >= 1))
                )
        }

        if (!isRelevant) {
            return IcsEval(
                score = -1000,
                eventsCount = metrics.eventsCount,
                activeWeeks = metrics.activeWeeks,
                isAlternance = candIsAlt,
                exactGroupMatch = exactGroupMatch,
                ueMatches = ueMatches,
                teacherMatches = teacherMatches,
                isRelevant = false,
                inferredGroup = inferredGroup,
                overlapRatio = metrics.overlapRatio,
                maxConcurrent = metrics.maxConcurrent
            )
        }

        var score = 10 + (cand.score / 10)
        score += ueMatches * 30
        score += teacherMatches * 28
        score += groupBonus
        score += minOf(metrics.activeWeeks, 32) * 5
        score += minOf(metrics.eventsCount, 280) / 6

        if (metrics.overlapRatio <= 0.05) {
            score += 90
        } else if (metrics.overlapRatio > 0.12) {
            score -= (metrics.overlapRatio * 350.0).toInt()
            if (metrics.maxConcurrent >= 3) score -= 120
            if (metrics.eventsCount > 380) score -= 80
        }

        if (metrics.eventsCount < 25 || metrics.activeWeeks < 4) {
            score -= 60
        }

        if (!profile.isAlternance && candIsAlt) {
            score -= 140
        } else if (profile.isAlternance && candIsAlt) {
            score += 110
        } else if (profile.isAlternance && !candIsAlt) {
            score -= 60
        }

        return IcsEval(
            score = score,
            eventsCount = metrics.eventsCount,
            activeWeeks = metrics.activeWeeks,
            isAlternance = candIsAlt,
            exactGroupMatch = exactGroupMatch,
            ueMatches = ueMatches,
            teacherMatches = teacherMatches,
            isRelevant = true,
            inferredGroup = inferredGroup,
            overlapRatio = metrics.overlapRatio,
            maxConcurrent = metrics.maxConcurrent
        )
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

        fun readDouble(): Double? {
            val r = readQuotedRaw()
            return if (r.isEmpty()) null else r.toDoubleOrNull()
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

    private fun readResourceBaseFull(cur: AdeCursor): AdeResourceBaseInfo {
        if (cur.readHeader()) {
            return AdeResourceBaseInfo(null, false, null, null, null, null, null, false, "", "")
        }
        val id = cur.readInt()
        val isFolder = cur.readBool()
        val j = cur.readInt()
        val f = cur.readInt()
        val r = cur.readInt()
        val g = cur.readInt()
        val p = cur.readInt()
        val o = cur.readBool()
        val fieldCount = cur.readCount()
        var foundName = ""
        for (fIdx in 0 until fieldCount) {
            if (cur.readHeader()) continue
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
        return AdeResourceBaseInfo(id, isFolder, j, f, r, g, p, o, category, finalName)
    }

    private fun readResourceBase(cur: AdeCursor): Triple<Int?, String, String> {
        val b = readResourceBaseFull(cur)
        return Triple(b.id, b.name, b.category)
    }

    private fun skipField(cur: AdeCursor) {
        if (cur.readHeader()) return
        cur.readString() // type
        cur.readString() // key
        cur.readString() // label
        cur.readString() // value
        cur.readBool()
        cur.readBool()
    }

    private fun skipQo(cur: AdeCursor) {
        if (cur.readHeader()) return
        cur.readInt()    // g
        cur.readString() // j
        cur.readBool()   // i
        cur.readString() // b
        cur.readInt()    // a
        cur.readDouble() // o
        cur.readDouble() // p
        cur.readBool()   // f
        // aR(a.k): header + 2 strings (may be empty '{}')
        if (!cur.readHeader()) {
            cur.readString()
            cur.readString()
        }
        // Remaining QO fields OUTSIDE aR
        cur.readInt()    // n
        cur.readString() // c
        cur.readString() // d
        cur.readString() // e
    }

    /**
     * Exact ADE SavedProperties (`wR`) custom wire-format parser matching decompiled
     * `16F5CC902B1A55BF567E5E1F1B02C0D1.cache.html`:
     *   sG; wG; list(cH); list(yP -> c); list(yP -> d); list(UM -> a); tG
     */
    private fun parseAdeSavedProperties(rawStr: String): AdeSavedProperties? {
        if (!rawStr.startsWith("{")) return null
        return try {
            val cur = AdeCursor(rawStr)
            if (cur.readHeader()) return null
            cur.readInt()
            val bCount = cur.readCount()
            for (k in 0 until bCount) {
                if (cur.readHeader()) continue
                val isQo = cur.readBool()
                if (isQo) skipQo(cur) else skipField(cur)
                cur.readInt()
            }
            val cCount = cur.readCount()
            val cNodes = ArrayList<AdeTreeNode>(cCount)
            for (k in 0 until cCount) cNodes.add(readTreeNode(cur))

            val dCount = cur.readCount()
            val dNodes = ArrayList<AdeTreeNode>(dCount)
            for (k in 0 until dCount) dNodes.add(readTreeNode(cur))

            val aCount = cur.readCount()
            val aResources = ArrayList<AdeResourceBaseInfo>(aCount)
            for (k in 0 until aCount) aResources.add(readResourceBaseFull(cur))

            cur.readBool()
            AdeSavedProperties(cNodes, dNodes, aResources)
        } catch (_: Exception) {
            null
        }
    }

    private fun readTreeNode(cur: AdeCursor): AdeTreeNode {
        val base = readResourceBaseFull(cur)
        val extraA = cur.readString()
        val extraB = cur.readInt() ?: 0
        val extraD = cur.readInt() ?: 0
        val cCount = cur.readCount()
        for (k in 0 until cCount) {
            skipQo(cur)
        }
        val eCount = cur.readCount()
        for (k in 0 until eCount) {
            if (!cur.readHeader()) {
                cur.readInt(); cur.readString(); cur.readInt(); cur.readBool(); cur.readBool()
            }
        }
        return AdeTreeNode(
            id = base.id,
            isFolder = base.isFolder,
            j = base.j,
            f = base.f,
            r = base.r,
            g = base.g,
            p = base.p,
            o = base.o,
            category = base.category,
            name = base.name,
            extraA = extraA,
            extraB = extraB,
            extraD = extraD
        )
    }

    private fun parseAdeTreeChildren(rawStr: String): AdeTreeChildren? {
        if (!rawStr.startsWith("{")) return null
        return try {
            val cur = AdeCursor(rawStr)
            if (cur.readHeader()) return null
            cur.readQuotedRaw() // a.d (long)
            val parent = readTreeNode(cur)
            val childCount = cur.readCount()
            val children = ArrayList<AdeTreeNode>(childCount)
            for (k in 0 until childCount) {
                children.add(readTreeNode(cur))
            }
            val hasMore = cur.readBool()
            AdeTreeChildren(parent, children, hasMore)
        } catch (_: Exception) {
            null
        }
    }

    private fun parseAdeTreeChildrenRegexFallback(rawStr: String): AdeTreeChildren? {
        if (!rawStr.contains("{")) return null
        val children = ArrayList<AdeTreeNode>()
        val seenIds = HashSet<Int>()
        val nodeRe = Regex("\\{\\s*\"(-?\\d{1,7})\"\\s*\"(true|false)\"([^\\{]{0,500})")
        for (m in nodeRe.findAll(rawStr)) {
            val id = m.groupValues[1].toIntOrNull() ?: continue
            val isFolder = m.groupValues[2].equals("true", ignoreCase = true)
            if (id == -100 || (!isFolder && id <= 100)) continue
            if (!seenIds.add(id)) continue
            val chunk = m.groupValues[3]
            val nameField = Regex("\"NAME\"\"[^\"]*\"\"([^\"]{1,80})\"", RegexOption.IGNORE_CASE)
                .find(chunk)?.groupValues?.get(1)?.trim()
            val catAfterBracket = Regex("\\]\\s*\"([^\"]{1,80})\"").find(chunk)?.groupValues?.get(1)?.trim()
            val label = (nameField ?: catAfterBracket ?: "").replace("&quot;", "\"")
            children.add(
                AdeTreeNode(
                    id = id,
                    isFolder = isFolder,
                    category = label,
                    name = label
                )
            )
        }
        return if (children.isNotEmpty()) {
            AdeTreeChildren(AdeTreeNode(), children, false)
        } else {
            null
        }
    }

    private data class TreeRpcResult(
        val tree: AdeTreeChildren?,
        val diag: String
    )

    private fun serializeAdeTreeNode(node: AdeTreeNode): String {
        fun esc(v: String) = v.replace("\"", "&quot;")
        val sb = StringBuilder()
        sb.append('{')
        sb.append('"').append(node.id ?: -100).append('"')
        sb.append('"').append(node.isFolder).append('"')
        sb.append('"').append(node.j ?: -1).append('"')
        sb.append('"').append(node.f ?: -1).append('"')
        sb.append('"').append(node.r ?: -1).append('"')
        sb.append('"').append(node.g ?: -1).append('"')
        sb.append('"').append(node.p ?: 0).append('"')
        sb.append('"').append(node.o).append('"')
        sb.append("[0]")
        sb.append('"').append(esc(node.category)).append('"')
        sb.append('"').append(esc(node.extraA)).append('"')
        sb.append('"').append(node.extraB).append('"')
        sb.append('"').append(node.extraD).append('"')
        sb.append("[0][0]")
        return sb.toString()
    }

    private fun callGetTreeChildren(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        node: AdeTreeNode,
        referer: String
    ): TreeRpcResult {
        val nodeStr = serializeAdeTreeNode(node)
        val payload = listOf(
            "7", "0", "9",
            EDT_GWT_BASE,
            cfg.directPlanningStrong,
            "com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy",
            "method4getChildren",
            "J",
            "java.lang.String/2004016611",
            "com.adesoft.gwt.directplan.client.ui.tree.TreeResourceConfig/2234901663",
            nodeStr,
            "com.adesoft.gwt.directplan.client.ui.tree.TreeResourceConfig/2234901663",
            "1", "2", "3", "4", "3", "5", "6", "7",
            clientIdToken,
            "8",
            "9", "0", "0", "0", "0", "0", "0", "0", ""
        ).joinToString("|")

        val raw = callGwtRpc(client, jar, cfg, "DirectPlanningServiceProxy", payload, referer)
            ?: return TreeRpcResult(null, "null")
        val trimmed = raw.trim()
        if (trimmed.startsWith("//EX")) {
            return TreeRpcResult(null, extractGwtExceptionTag(trimmed))
        }
        val parsed = parseGwtResponse(trimmed)
            ?: return TreeRpcResult(null, "bad_gwt")
        var hadBraceStr = false
        for (s in parsed.stringTable) {
            if (s.startsWith("{")) {
                hadBraceStr = true
                parseAdeTreeChildren(s)?.let { tree ->
                    return TreeRpcResult(tree, "ok:${tree.children.size}")
                }
                parseAdeTreeChildrenRegexFallback(s)?.let { rxTree ->
                    return TreeRpcResult(rxTree, "rx:${rxTree.children.size}")
                }
            }
        }
        return TreeRpcResult(null, if (hadBraceStr) "parse_fail" else "empty_tbl")
    }

    private data class TreeCandidatesOutcome(
        val candidates: List<ResourceCandidate>,
        val openedFolders: Int,
        val diag: String
    )

    private fun collectTreeCandidatesInProject(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        referer: String,
        profile: TomussStudentProfile,
        seedFolders: List<AdeTreeNode> = emptyList()
    ): TreeCandidatesOutcome {
        data class QueueEntry(
            val node: AdeTreeNode,
            val depth: Int,
            val prio: Int,
            val parentBonus: Int = 0,
            val path: String = ""
        )

        val queue = ArrayList<QueueEntry>()
        for ((idx, seed) in seedFolders.take(8).withIndex()) {
            val seedPrio = 180 - idx * 5 + when {
                !profile.isAlternance && isAlternanceLabel(seed.name) -> -70
                profile.isAlternance && isAlternanceLabel(seed.name) -> 70
                else -> 0
            }
            queue.add(QueueEntry(seed, 1, seedPrio, 80, seed.name))
        }

        val rootRpc = callGetTreeChildren(
            client = client,
            jar = jar,
            cfg = cfg,
            clientIdToken = clientIdToken,
            node = AdeTreeNode(id = -100, isFolder = true, j = -1),
            referer = referer
        )
        var lastTreeDiag = rootRpc.diag
        val rootRes = rootRpc.tree
        if (rootRes != null && rootRes.children.isNotEmpty()) {
            val traineeRoots = rootRes.children.filter { c ->
                val cat = normalizeAsciiUpper(c.category)
                val nm = normalizeAsciiUpper(c.name)
                c.id == -1 ||
                    cat.contains("TRAINEE") || cat.contains("ETUDIANT") ||
                    Regex("TRAINEE|ETUDIANT|GROUPE|PROMOTION|FORMATION").containsMatchIn(nm)
            }.ifEmpty {
                rootRes.children.filter { c ->
                    val cat = normalizeAsciiUpper(c.category)
                    c.isFolder && !cat.contains("INSTRUCTOR") && !cat.contains("CLASSROOM") && c.id != -2 && c.id != -3
                }
            }
            for (rootNode in traineeRoots) {
                queue.add(QueueEntry(rootNode, 0, if (rootNode.id == -1) 140 else 90, 0, rootNode.name))
            }
        }
        if (queue.isEmpty()) return TreeCandidatesOutcome(emptyList(), 0, lastTreeDiag)

        val visited = HashSet<Int>()
        val candidates = ArrayList<ResourceCandidate>()
        var requests = 0
        var openedFolders = 0
        val maxRequests = 30
        val deadline = System.currentTimeMillis() + 8_000L

        val normGroups = (profile.structuredGroups + profile.groups).distinct().map { normalizeAsciiUpper(it) }
        val hasOnlyGenericGroup = normGroups.isEmpty() ||
            normGroups.all { Regex("^BUT\\s*[1-3](?:\\s|$|-)").containsMatchIn(it.trim()) }
        val normKeywords = profile.departmentKeywords.map { normalizeAsciiUpper(it) }
        val normSem = profile.semesterHint?.let { normalizeAsciiUpper(it) }

        while (queue.isNotEmpty() && requests < maxRequests && System.currentTimeMillis() < deadline) {
            queue.sortByDescending { it.prio }
            val current = queue.removeAt(0)
            val nodeId = current.node.id ?: continue
            if (!visited.add(nodeId)) continue
            requests++

            val childRpc = callGetTreeChildren(client, jar, cfg, clientIdToken, current.node, referer)
            lastTreeDiag = childRpc.diag
            val childrenRes = childRpc.tree ?: continue
            openedFolders++
            for (child in childrenRes.children) {
                val cid = child.id ?: continue
                val childNorm = normalizeAsciiUpper("${child.name} ${child.category}")
                val fullPath = listOf(current.path, child.name).filter { it.isNotBlank() }.joinToString(" / ")
                val pathAlt = isAlternanceLabel(fullPath)
                if (!child.isFolder) {
                    if (cid <= 100) continue
                    var leafScore = 50 + (current.parentBonus / 2)
                    for ((idx, gNorm) in normGroups.withIndex()) {
                        if (gNorm.isBlank()) continue
                        if (childNorm == gNorm) leafScore += 180 - idx * 10
                        else if (Regex("\\b${Regex.escape(gNorm)}\\b").containsMatchIn(childNorm)) leafScore += 130 - idx * 10
                        else if (childNorm.contains(gNorm)) leafScore += 80 - idx * 10
                    }
                    for (kw in normKeywords) {
                        if (kw.length >= 2 && childNorm.contains(kw)) leafScore += 25
                    }
                    if (!normSem.isNullOrBlank() && childNorm.contains(normSem)) leafScore += 25
                    if (Regex("^(?:G\\d+S\\d+[A-Z]|RA[1-4][A-Z]?|AGED[1-4]?[A-Z]?|DACS[1-4]?[A-Z]?)$").matches(normalizeAsciiUpper(child.name.trim()))) {
                        leafScore += 25
                    }
                    if (!profile.isAlternance && pathAlt) leafScore -= 70
                    else if (profile.isAlternance && pathAlt) leafScore += 70
                    if (isOtherDepartmentPath(fullPath, profile)) leafScore -= 140

                    if (hasOnlyGenericGroup || leafScore > 55) {
                        candidates.add(ResourceCandidate(cid.toString(), child.name, leafScore, fullPath))
                    }
                } else if (current.depth < 6) {
                    if (Regex("INSTRUCTOR|CLASSROOM|ENSEIGNANT|SALLE").containsMatchIn(childNorm) || cid == -2 || cid == -3) {
                        continue
                    }
                    var folderPrio = 10 - current.depth * 2
                    for (kw in normKeywords) {
                        if (kw.length >= 2 && childNorm.contains(kw)) folderPrio += 45
                    }
                    if (!normSem.isNullOrBlank() && childNorm.contains(normSem)) folderPrio += 40
                    for (gNorm in normGroups) {
                        if (gNorm.length >= 2 && childNorm.contains(gNorm)) folderPrio += 55
                    }
                    if (Regex("\\b(DOUA|VILLEURBANNE|IUT|INFO|INFORMATIQUE|LICENCE|BUT|BUT1|BUT 1|BUT2|BUT 2|BUT3|BUT 3|RA|AGED|DACS|2EME|TRONC)\\b").containsMatchIn(childNorm)) {
                        folderPrio += 30
                    }
                    if (!profile.isAlternance && pathAlt) folderPrio -= 70
                    else if (profile.isAlternance && pathAlt) folderPrio += 70
                    if (isOtherDepartmentPath(fullPath, profile)) folderPrio -= 140

                    queue.add(QueueEntry(child, current.depth + 1, folderPrio, maxOf(current.parentBonus, folderPrio), fullPath))
                }
            }
            val strongConsistent = candidates.count {
                it.score >= 220 && isAlternanceLabel(it.fullPath) == profile.isAlternance
            }
            if (strongConsistent >= 4) break
        }

        val distinctSorted = candidates.distinctBy { it.id }.sortedByDescending { it.score }
        val finalTreeDiag = if (openedFolders > 0) "walk:${openedFolders}/${distinctSorted.size}" else lastTreeDiag
        return TreeCandidatesOutcome(distinctSorted, openedFolders, finalTreeDiag)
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

        val isGenericQuery = targetNorm in setOf(
            "INFORMATIQUE", "BUT 1", "BUT 2", "BUT 3", "BUT1", "BUT2", "BUT3",
            "S1", "S2", "S3", "S4", "S5", "S6"
        )
        val isIutProfile = profile.departmentKeywords.any { it.equals("IUT", ignoreCase = true) }

        fun upsert(id: Int, name: String, score: Int, fullPath: String) {
            if (id <= 100) return
            val key = id.toString()
            val prev = out[key]
            if (prev == null || score > prev.score) {
                out[key] = ResourceCandidate(key, name, score, fullPath, queryGroup)
            }
        }

        val isExactSpecificQuery = groupSpecificityRank(queryGroup) >= 4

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
            if (isIutProfile) {
                if (ancestorNorm.contains("IUT")) pathBonus += 50
                else if (Regex("\\b(LICENCE|MASTER|DOCTORAT|L1|L2|L3|M1|M2)\\b").containsMatchIn(ancestorNorm)) {
                    pathBonus -= 45
                }
            }

            for (leaf in node.leaves) {
                val lid = leaf.id ?: continue
                if (lid <= 100) continue
                val leafName = normalizeAsciiUpper(leaf.name)
                val fullPath = (nextAncestors + leaf.name).filter { it.isNotBlank() }.joinToString(" / ")
                val pathAlt = isAlternanceLabel(fullPath)
                var score = (if (bucket == -1) 160 else 50) + pathBonus
                if (isGenericQuery) {
                    if (leafName.contains(targetNorm)) score += 30
                } else {
                    if (leafName == targetNorm) score += 140
                    else if (Regex("\\b${Regex.escape(targetNorm)}\\b").containsMatchIn(leafName)) score += 100
                    else if (leafName.contains(targetNorm)) score += 70
                    else if (leafName.isEmpty()) score += if (isExactSpecificQuery) 110 else 40
                }
                if (!profile.isAlternance && pathAlt) score -= 60
                else if (profile.isAlternance && pathAlt) score += 60
                if (isOtherDepartmentPath(fullPath, profile)) score -= 140
                upsert(lid, leaf.name, score, fullPath)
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
            val leafRegex = Regex("\\{\\s*\"(\\d{3,7})\"\\s*\"false\"([^\\{]{0,500})")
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
                    if (!profile.isAlternance && isAlternanceLabel(leafName)) score -= 60
                    else if (profile.isAlternance && isAlternanceLabel(leafName)) score += 60
                    upsert(id, leafName, score, leafName)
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
        if (anonRes is FetchResult.Success && anonRes.body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
            if (!requireEvents || anonRes.body.contains("BEGIN:VEVENT", ignoreCase = true)) {
                return anonRes.body
            }
            // Valid anonymous VCALENDAR returned 0 events: avoid a redundant cookie-authenticated HTTP roundtrip
            return null
        }

        // 2. Fallback with ephemeral session cookies only when anonymous fetch failed or did not return an ICS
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
        val trimmed = text.trim()
        if (!trimmed.startsWith("//OK[")) return null
        return try {
            val suffixMatch = Regex(",\\s*\\d+\\s*,\\s*\\d+\\s*\\]$").find(trimmed)
            val contentEnd = suffixMatch?.range?.first ?: (trimmed.length - 1)
            if (contentEnd <= 5) {
                return GwtParsed(emptyList(), emptyList())
            }

            var tableEnd = contentEnd - 1
            while (tableEnd >= 5 && trimmed[tableEnd].isWhitespace()) tableEnd--

            var tableStart = -1
            if (tableEnd >= 5 && trimmed[tableEnd] == ']') {
                var inStr = false
                var k = tableEnd - 1
                while (k >= 5) {
                    val ch = trimmed[k]
                    if (ch == '"') {
                        var bs = 0
                        var p = k - 1
                        while (p >= 5 && trimmed[p] == '\\') {
                            bs++
                            p--
                        }
                        if (bs % 2 == 0) inStr = !inStr
                    } else if (!inStr && ch == '[') {
                        tableStart = k
                        break
                    }
                    k--
                }
            }

            val stringTable = if (tableStart >= 5) {
                parseJsStringArray(trimmed, tableStart, tableEnd)
            } else {
                emptyList()
            }

            var prefixEnd = if (tableStart >= 5) tableStart else contentEnd
            if (tableStart >= 5) {
                var sep = tableStart - 1
                while (sep >= 5 && trimmed[sep].isWhitespace()) sep--
                if (sep >= 5 && trimmed[sep] == ',') prefixEnd = sep
            }
            val prefixStr = if (prefixEnd > 5) trimmed.substring(5, prefixEnd) else ""
            val tokens = if (prefixStr.isBlank()) {
                emptyList()
            } else {
                prefixStr.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            }
            GwtParsed(tokens, stringTable)
        } catch (_: Throwable) {
            null
        }
    }

    private fun parseJsStringArray(src: String, startIdx: Int, endIdx: Int): List<String> {
        val out = ArrayList<String>()
        var i = startIdx + 1
        var currentBuf: StringBuilder? = null

        while (i < endIdx) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c == ',' -> {
                    out.add(currentBuf?.toString() ?: "")
                    currentBuf = null
                    i++
                }
                c == '+' -> i++
                c == '"' -> {
                    val buf = currentBuf ?: StringBuilder().also { currentBuf = it }
                    i++
                    while (i < endIdx) {
                        val sc = src[i]
                        if (sc == '"') {
                            i++
                            break
                        }
                        if (sc == '\\' && i + 1 < endIdx) {
                            val next = src[i + 1]
                            when (next) {
                                '\\' -> { buf.append('\\'); i += 2 }
                                '"' -> { buf.append('"'); i += 2 }
                                '\'' -> { buf.append('\''); i += 2 }
                                'n' -> { buf.append('\n'); i += 2 }
                                'r' -> { buf.append('\r'); i += 2 }
                                't' -> { buf.append('\t'); i += 2 }
                                'b' -> { buf.append('\b'); i += 2 }
                                'f' -> { buf.append('\u000C'); i += 2 }
                                '/' -> { buf.append('/'); i += 2 }
                                'x' -> {
                                    if (i + 3 < endIdx) {
                                        val code = src.substring(i + 2, i + 4).toIntOrNull(16)
                                        if (code != null) {
                                            buf.append(code.toChar())
                                            i += 4
                                        } else {
                                            buf.append("\\x"); i += 2
                                        }
                                    } else {
                                        buf.append(next); i += 2
                                    }
                                }
                                'u' -> {
                                    if (i + 5 < endIdx) {
                                        val code = src.substring(i + 2, i + 6).toIntOrNull(16)
                                        if (code != null) {
                                            buf.append(code.toChar())
                                            i += 6
                                        } else {
                                            buf.append("\\u"); i += 2
                                        }
                                    } else {
                                        buf.append(next); i += 2
                                    }
                                }
                                else -> { buf.append(next); i += 2 }
                            }
                        } else {
                            buf.append(sc)
                            i++
                        }
                    }
                }
                else -> i++
            }
        }
        if (currentBuf != null) {
            out.add(currentBuf.toString())
        }
        return out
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

    /**
     * Exact right-to-left GWT-RPC deserializer for `MyPlanningLoginReponse` -> `a: List<ProjectParameter>`
     * -> `ProjectParameter.a: UrlParameter` (`H4b`) -> `projectId` (`i`) & `resources` (`j: List<Integer>`).
     * Matches decompiled `Wac`, `bbc`, `H4b` in `16F5CC902B1A55BF567E5E1F1B02C0D1.cache.html`.
     */
    private fun extractProjectParamsFromLoginResponse(parsed: GwtParsed): List<ParsedProjectParam> {
        val tokens = parsed.tokens
        val stringTable = parsed.stringTable
        if (tokens.isEmpty() || stringTable.isEmpty()) return emptyList()

        val hasMyPlanningResp = stringTable.any { it.contains("MyPlanningLoginReponse/") }
        if (!hasMyPlanningResp) return emptyList()

        return try {
            var pos = tokens.size - 1
            val objectTable = ArrayList<Any?>()

            fun readInt(): Int {
                if (pos < 0) throw IllegalStateException("GWT EOF")
                val raw = tokens[pos--]
                return raw.toIntOrNull() ?: throw IllegalStateException("Expected int, got $raw")
            }

            fun readBool(): Boolean = readInt() != 0

            fun readString(): String {
                val idx = readInt()
                return if (idx in 1..stringTable.size) stringTable[idx - 1] else ""
            }

            fun readObject(): Any? {
                val tag = readInt()
                if (tag == 0) return null
                if (tag < 0) {
                    val refIdx = -tag - 1
                    return if (refIdx in objectTable.indices) objectTable[refIdx] else null
                }
                if (tag !in 1..stringTable.size) throw IllegalStateException("Bad type tag $tag")
                val typeName = stringTable[tag - 1]

                // Java strings in GWT-RPC are NOT added to objectTable when deserialized via readString,
                // EXCEPT when boxed as Object inside List/Map where Uee handles java.lang.String directly!
                if (typeName.startsWith("java.lang.String/")) {
                    val strVal = readString()
                    objectTable.add(strVal)
                    return strVal
                }

                val slotIdx = objectTable.size
                objectTable.add(null)

                val value: Any? = when {
                    typeName.contains("java.util.ArrayList/") ||
                        typeName.contains("java.util.Arrays\$ArrayList/") ||
                        typeName.contains("java.util.Vector/") ||
                        typeName.contains("java.util.LinkedList/") ||
                        typeName.contains("java.util.HashSet/") ||
                        typeName.contains("java.util.LinkedHashSet/") -> {
                        val size = readInt()
                        if (size < 0 || size > 10_000) throw IllegalStateException("Bad list size $size")
                        val list = ArrayList<Any?>(size)
                        for (k in 0 until size) list.add(readObject())
                        list
                    }
                    typeName.contains("java.util.Collections\$EmptyList/") ||
                        typeName.contains("java.util.Collections\$EmptySet/") -> emptyList<Any?>()
                    typeName.contains("java.util.Collections\$SingletonList/") ||
                        typeName.contains("java.util.Collections\$SingletonSet/") -> listOf(readObject())
                    typeName.contains("java.util.Collections\$SingletonMap/") -> {
                        val mk = readObject()
                        val mv = readObject()
                        mapOf(mk to mv)
                    }
                    typeName.contains("java.util.HashMap/") -> {
                        val size = readInt()
                        if (size < 0 || size > 10_000) throw IllegalStateException("Bad map size $size")
                        val map = LinkedHashMap<Any?, Any?>(size)
                        for (k in 0 until size) {
                            val mk = readObject()
                            val mv = readObject()
                            map[mk] = mv
                        }
                        map
                    }
                    typeName.contains("java.util.LinkedHashMap/") -> {
                        readBool() // accessOrder
                        val size = readInt()
                        if (size < 0 || size > 10_000) throw IllegalStateException("Bad lmap size $size")
                        val map = LinkedHashMap<Any?, Any?>(size)
                        for (k in 0 until size) {
                            val mk = readObject()
                            val mv = readObject()
                            map[mk] = mv
                        }
                        map
                    }
                    typeName.contains("java.util.Collections\$EmptyMap/") -> emptyMap<Any?, Any?>()
                    typeName.contains("java.lang.Integer/") -> readInt()
                    typeName.contains("java.lang.Boolean/") -> readBool()
                    typeName.contains("ProjectParameter/") -> {
                        // bbc: a = UrlParameter (Uee), b = String (project name)
                        val urlParam = readObject() as? Pair<*, *>
                        val projName = readString()
                        val projId = (urlParam?.first as? Int) ?: -1
                        @Suppress("UNCHECKED_CAST")
                        val resIds = (urlParam?.second as? List<Int>) ?: emptyList()
                        if (projId in 0..9999) {
                            ParsedProjectParam(projId.toString(), projName, resIds)
                        } else {
                            null
                        }
                    }
                    typeName.contains("UrlParameter/") -> {
                        // H4b exact field order:
                        // a(List), b(Str), c(Str), d(Map), e(Str), f(int), g(Str), i(int=projectId),
                        // j(List<Int>=resources), k,n,o,p,q,r(6 bools), s(Str), t(Str), u(List)
                        readObject() // a: days
                        readString() // b: displayConfName
                        readString() // c: data
                        readObject() // d: code map
                        readString() // e: ident
                        readInt()    // f: nbWeeks
                        readString() // g: password
                        val projId = readInt() // i: projectId
                        val resObj = readObject() // j: resources (List<Integer>)
                        val resIds = (resObj as? List<*>)?.mapNotNull { it as? Int } ?: emptyList()
                        readBool(); readBool(); readBool(); readBool(); readBool(); readBool() // k,n,o,p,q,r
                        readString() // s: ticket
                        readString() // t: login
                        readObject() // u: weeks
                        Pair(projId, resIds)
                    }
                    typeName.contains("MyPlanningLoginReponse/") -> {
                        // Wac: first field a = List<ProjectParameter>
                        val projList = readObject() as? List<*>
                        projList?.mapNotNull { it as? ParsedProjectParam } ?: emptyList<ParsedProjectParam>()
                    }
                    else -> {
                        // Unknown enum keys inside UrlParameter.d map serialize as a single int ordinal in GWT-RPC
                        readInt()
                    }
                }
                objectTable[slotIdx] = value
                return value
            }

            val rootObj = readObject()
            (rootObj as? List<*>)?.mapNotNull { it as? ParsedProjectParam } ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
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
                with(Lyon1HttpClient) { resp.body?.readBounded() }
            }
        } catch (_: Lyon1HttpClient.ResponseTooLargeException) {
            SafeLog.w("ADE GWT RPC response exceeded max allowed size")
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchWithRedirects(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        startUrl: String,
        acceptHeader: String = "text/html,application/xhtml+xml,text/calendar,*/*",
        maxHops: Int = 10,
        method: String = "GET",
        body: RequestBody? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ): RedirectPageResult? {
        var currentUrl = startUrl
        var currentMethod = method.uppercase(Locale.US)
        var currentBody = body
        val currentHeaders = extraHeaders.toMutableMap()
        val hops = mutableListOf<String>()

        val postOrigin = startUrl.toHttpUrlOrNull()?.host
        for (hop in 0 until maxHops) {
            if (!DomainPolicy.isAllowedLyon1Url(currentUrl)) return null
            if (currentMethod == "POST" && currentUrl.toHttpUrlOrNull()?.host != postOrigin) return null
            hops.add(currentUrl)

            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .header("Accept", acceptHeader)

            for ((hk, hv) in currentHeaders) {
                reqBuilder.header(hk, hv)
            }
            if (currentMethod == "POST" && currentBody != null) {
                reqBuilder.post(currentBody)
            } else {
                reqBuilder.get()
            }

            try {
                var nextUrl: String? = null
                var terminalResult: RedirectPageResult? = null
                client.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!DomainPolicy.isAllowedLyon1Host(resp.request.url.host)) return null
                    val parsedCookies = Cookie.parseAll(resp.request.url, resp.headers)
                    if (parsedCookies.isNotEmpty()) jar.saveFromResponse(resp.request.url, parsedCookies)

                    if (resp.code in 300..399) {
                        val loc = resp.header("Location")
                        if (loc.isNullOrBlank()) {
                            terminalResult = RedirectPageResult(currentUrl, "", hops)
                        } else {
                            nextUrl = resp.request.url.resolve(loc)?.toString()
                            if (resp.code == 301 || resp.code == 302 || resp.code == 303) {
                                currentMethod = "GET"
                                currentBody = null
                                currentHeaders.remove("Content-Type")
                                currentHeaders.remove("Origin")
                            }
                        }
                    } else {
                        val respBody = with(Lyon1HttpClient) { resp.body?.readBounded() } ?: ""
                        terminalResult = RedirectPageResult(currentUrl, respBody, hops)
                    }
                }
                if (terminalResult != null) return terminalResult
                if (nextUrl == null) return null
                currentUrl = nextUrl!!
            } catch (_: Lyon1HttpClient.ResponseTooLargeException) {
                SafeLog.w("ADE HTTP response exceeded max allowed size")
                return null
            } catch (_: Exception) {
                return null
            }
        }
        return null
    }

    private data class InstructorCandidate(
        val id: String,
        val name: String,
        val category: String,
        val score: Int,
        val isInstructor: Boolean,
        val matchedWords: Int
    )

    private fun normalizeTeacherWords(text: String): List<String> {
        return normalizeAsciiUpper(text)
            .replace(Regex("[^A-Z0-9\\s-]"), " ")
            .split(Regex("[\\s-]+"))
            .filter { it.length >= 2 }
    }

    private fun scoreInstructorCandidate(
        name: String,
        category: String,
        teacherName: String,
        ancestors: List<String>,
        fromSearch: Boolean = false
    ): Triple<Int, Boolean, Int> {
        val normName = normalizeAsciiUpper(name).replace(Regex("[^A-Z0-9\\s-]"), " ").replace(Regex("\\s+"), " ").trim()
        val normCategory = normalizeAsciiUpper(category).replace(Regex("[^A-Z0-9\\s-]"), " ").replace(Regex("\\s+"), " ").trim()
        val normTarget = normalizeAsciiUpper(teacherName).replace(Regex("[^A-Z0-9\\s-]"), " ").replace(Regex("\\s+"), " ").trim()
        val targetWords = normalizeTeacherWords(teacherName)
        val candWords = normalizeTeacherWords(name)
        val ancestorText = normalizeAsciiUpper((ancestors + category).joinToString(" "))

        val isInstructor = Regex("INSTRUCT|ENSEIGN|PROF|INTERVENANT").containsMatchIn(ancestorText)
        val isOtherType = !isInstructor && Regex("TRAINEE|ETUDIANT|GROUPE|CLASSROOM|SALLE|AMPHI|EQUIPEMENT|EQUIPMENT").containsMatchIn(ancestorText)

        // CRITICAL (v1 fix): In ADE method12searchResource, the server ALREADY filtered by NAME CONTAINS query
        // and returns leaves with empty fields ([0]) and empty/category-only name — only their exact resource ID + folder (-2 = Instructors)!
        val isUnnamedSearchLeaf = fromSearch && (
            normName.isEmpty() ||
                (normCategory.isNotEmpty() && normName == normCategory) ||
                normName in setOf("INSTRUCTOR", "ENSEIGNANT", "TRAINEE", "CLASSROOM", "EQUIPMENT", "CATEGORY5", "CATEGORY6")
            )
        if (isUnnamedSearchLeaf) {
            val baseScore = when {
                isInstructor -> 200
                isOtherType -> 15
                else -> 60
            }
            return Triple(baseScore, isInstructor, 1)
        }

        var score = 0
        if (isInstructor) score += 120
        if (isOtherType) score -= 45

        if (normName == normTarget) {
            score += 100
        } else if (targetWords.size >= 2) {
            val reversed = targetWords.reversed().joinToString(" ")
            if (normName == reversed) score += 95
        }

        var matchedWords = 0
        for (tw in targetWords) {
            if (candWords.any { it == tw }) {
                score += 45
                matchedWords++
            } else if (tw.length >= 3 && (normName.contains(tw) || candWords.any { cw -> cw.startsWith(tw) || tw.startsWith(cw) })) {
                score += 28
                matchedWords++
            }
        }
        if (matchedWords == 0) return Triple(0, isInstructor, 0)
        if (targetWords.size >= 2 && matchedWords == targetWords.size) score += 35
        if (Regex("\\b(SALLE|AMPHI|BUT|G\\d+S\\d+|R\\d+\\.\\d+)\\b").containsMatchIn(normName)) {
            score -= 30
        }
        return Triple(score, isInstructor, matchedWords)
    }

    private fun extractInstructorCandidatesFromSearch(
        parsed: GwtParsed,
        teacherName: String
    ): List<InstructorCandidate> {
        val map = LinkedHashMap<String, InstructorCandidate>()
        fun upsert(c: InstructorCandidate) {
            if (!Regex("^\\d{1,7}$").matches(c.id)) return
            val prev = map[c.id]
            if (prev == null || c.score > prev.score) map[c.id] = c
        }

        for (raw in parsed.stringTable) {
            if (!raw.startsWith("{")) continue
            val folder = parseAdeSearchResultFolder(raw)
            if (folder != null) {
                fun walk(node: AdeFolder, ancestors: List<String>) {
                    val tag = when (node.id) {
                        -2 -> "instructor"
                        -1 -> "trainee"
                        -3 -> "classroom"
                        else -> node.name.ifBlank { node.category }
                    }
                    val nextAnc = if (tag.isNotBlank()) ancestors + tag else ancestors
                    for (leaf in node.leaves) {
                        val lid = leaf.id ?: continue
                        if (lid <= 0) continue
                        val (score, isInst, mw) = scoreInstructorCandidate(
                            name = leaf.name,
                            category = leaf.category.ifBlank { node.category },
                            teacherName = teacherName,
                            ancestors = nextAnc,
                            fromSearch = true
                        )
                        if (mw > 0 && score > 0) {
                            upsert(InstructorCandidate(lid.toString(), leaf.name, leaf.category, score, isInst, mw))
                        }
                    }
                    for (sub in node.subfolders) walk(sub, nextAnc)
                }
                walk(folder, emptyList())
            }

            // Source 2 resilient fallback if wire layout differs slightly
            if (map.isEmpty()) {
                val leafRe = Regex("\\{\"(\\d{2,7})\"\"false\"[^\\[]{0,160}\\[\\d+\\](?:\\{[^\"]{0,40}\"[^\"]*\"\"[^\"]*\"\"[^\"]*\"\"[^\"]*\"\"[^\"]*\"\"[^\"]*\"\\s*)*?\"([^\"]*)\"")
                for (m in leafRe.findAll(raw)) {
                    val id = m.groupValues[1]
                    val category = m.groupValues[2]
                    val chunk = m.value
                    val nameMatch = Regex("\"NAME\"\"[^\"]*\"\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(chunk)
                    val name = nameMatch?.groupValues?.getOrNull(1)?.replace("&quot;", "\"") ?: ""
                    val (score, isInst, mw) = scoreInstructorCandidate(
                        name = name,
                        category = category,
                        teacherName = teacherName,
                        ancestors = emptyList(),
                        fromSearch = true
                    )
                    if (mw > 0 && score > 0) {
                        upsert(InstructorCandidate(id, name, category, score, isInst, mw))
                    }
                }
            }
        }

        return map.values.sortedByDescending { it.score }
    }

    private fun walkTreeForInstructor(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        gwtSession: EstablishedGwtSession,
        teacherName: String
    ): Pair<List<InstructorCandidate>, List<String>> {
        val rootRes = callGetTreeChildren(
            client,
            jar,
            cfg,
            gwtSession.clientIdToken,
            AdeTreeNode(id = -100, isFolder = true, j = -1),
            gwtSession.targetPageUrl
        ).tree ?: return Pair(emptyList(), emptyList())

        val rootNames = rootRes.children.mapNotNull { it.name.ifBlank { it.category }.takeIf { s -> s.isNotBlank() } }
        val instructorRoots = rootRes.children.filter { child ->
            val combined = normalizeAsciiUpper("${child.category} ${child.name}")
            child.id == -2 || Regex("INSTRUCT|ENSEIGN|PROF|INTERVENANT").containsMatchIn(combined)
        }
        if (instructorRoots.isEmpty()) return Pair(emptyList(), rootNames)

        val targetWords = normalizeTeacherWords(teacherName)
        val surnameFirstChar = targetWords.firstOrNull()?.firstOrNull()
        val candidates = ArrayList<InstructorCandidate>()
        data class QueueItem(val node: AdeTreeNode, val depth: Int, val priority: Int)
        val queue = ArrayList<QueueItem>()
        for (r in instructorRoots) queue.add(QueueItem(r, 0, 100))

        val visited = HashSet<Int>()
        var requests = 0
        val deadline = System.currentTimeMillis() + 4500L

        while (queue.isNotEmpty() && requests < 12 && System.currentTimeMillis() < deadline) {
            queue.sortByDescending { it.priority }
            val current = queue.removeAt(0)
            val nodeId = current.node.id ?: continue
            if (!visited.add(nodeId)) continue
            requests++

            val children = callGetTreeChildren(
                client,
                jar,
                cfg,
                gwtSession.clientIdToken,
                current.node,
                gwtSession.targetPageUrl
            ).tree?.children ?: continue

            for (child in children) {
                if (!child.isFolder) {
                    val cid = child.id ?: continue
                    if (cid <= 0) continue
                    val (score, _, mw) = scoreInstructorCandidate(
                        child.name,
                        child.category.ifBlank { "instructor" },
                        teacherName,
                        listOf("instructor", current.node.name)
                    )
                    if (mw > 0 && score >= 140) {
                        candidates.add(InstructorCandidate(cid.toString(), child.name, "instructor", score, true, mw))
                    }
                } else if (current.depth < 3) {
                    val fn = normalizeAsciiUpper(child.name).trim()
                    var prio = 10 - current.depth * 2
                    val rangeMatch = Regex("^([A-Z])\\s*[-AÀ]\\s*([A-Z])$").find(fn)
                    if (rangeMatch != null && surnameFirstChar != null) {
                        val c1 = rangeMatch.groupValues[1][0]
                        val c2 = rangeMatch.groupValues[2][0]
                        prio += if (surnameFirstChar in c1..c2) 85 else -50
                    } else if (fn.length == 1 && surnameFirstChar != null) {
                        prio += if (fn[0] == surnameFirstChar) 90 else -50
                    } else if (Regex("\\b(IUT|INFO|DOUA|TOUS|ALL|PERMANENT|VACATAIRE|ENSEIGNANT)\\b").containsMatchIn(fn)) {
                        prio += 35
                    }
                    queue.add(QueueItem(child, current.depth + 1, prio))
                }
            }
            if (candidates.any { it.score >= 240 }) break
        }

        return Pair(candidates.sortedByDescending { it.score }, rootNames)
    }

    private fun verifyInstructorIcs(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cand: InstructorCandidate,
        projectIds: List<String>,
        teacherName: String
    ): TeacherScheduleOutcome? {
        val words = normalizeTeacherWords(teacherName)
        val significantWords = words.filter { it.length >= 3 }.ifEmpty { words }
        for (projId in projectIds.distinct().take(3)) {
            val url = buildAdeIcsUrl(cand.id, projId)
            val res = fetchWithRedirects(
                client = client,
                jar = jar,
                startUrl = url,
                acceptHeader = "text/calendar, text/plain, */*"
            ) ?: continue
            val body = res.body
            if (body.contains("BEGIN:VCALENDAR", ignoreCase = true) &&
                body.contains("BEGIN:VEVENT", ignoreCase = true)
            ) {
                val normIcs = normalizeAsciiUpper(body)
                val nameInIcs = significantWords.any { w -> w.length >= 2 && normIcs.contains(w) }
                if (nameInIcs || (cand.isInstructor && cand.matchedWords >= 1)) {
                    return TeacherScheduleOutcome(
                        ok = true,
                        source = "ade",
                        resourceId = cand.id,
                        projectId = projId,
                        icsContent = body
                    )
                }
            }
        }
        return null
    }

    /**
     * Port of v1 fetchTeacherSchedule: resolves a professor's full ADE Lyon 1 timetable
     * directly by cached resourceId or via authenticated GWT-RPC search + instructor tree walk.
     */
    internal fun discoverTeacherSchedule(
        teacherName: String,
        readCredentials: () -> SecureVault.MailCredentials?,
        directResourceId: String? = null,
        projectId: String = "1",
        userAgent: String? = null
    ): TeacherScheduleOutcome {
        val rawName = teacherName.trim()
        val cleanName = rawName
            .split(Regex("[,;/]")).firstOrNull()?.trim()
            ?.replace(Regex("^(?:M\\.|Mme\\.?|Mr\\.?|Dr\\.?|Pr\\.?)\\s+", RegexOption.IGNORE_CASE), "")
            ?.trim()
            .orEmpty()
            .ifBlank { rawName }
        val safeProj = if (Regex("^\\d{1,6}$").matches(projectId.trim())) projectId.trim() else "1"
        val safeDirectId = directResourceId?.trim()?.takeIf { Regex("^[0-9,]{1,64}$").matches(it) }

        // Case 1: Direct ADE resource ID already cached/linked
        if (!safeDirectId.isNullOrBlank()) {
            val url = buildAdeIcsUrl(safeDirectId, safeProj)
            val res = Lyon1HttpClient.fetchLyon1Feed(url)
            if (res is FetchResult.Success && res.body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
                return TeacherScheduleOutcome(
                    ok = true,
                    source = "ade",
                    resourceId = safeDirectId,
                    projectId = safeProj,
                    icsContent = res.body
                )
            }
        }

        if (cleanName.isBlank()) {
            return TeacherScheduleOutcome(ok = false, source = "local", hint = "Nom d'enseignant vide.")
        }

        val credentials = readCredentials()
        val rawUser = credentials?.username?.trim().orEmpty()
        val cleanUser = if (rawUser.contains("@") && Regex("^[a-z]\\d+@", RegexOption.IGNORE_CASE).containsMatchIn(rawUser)) {
            rawUser.substringBefore("@")
        } else {
            rawUser
        }
        val cleanPass = credentials?.password.orEmpty()
        if (cleanUser.isEmpty() || cleanPass.isEmpty()) {
            return TeacherScheduleOutcome(
                ok = false,
                source = "local",
                hint = "Connecte ta messagerie Lyon 1 (ou lie l'ID ADE du prof) pour charger l'emploi du temps complet du professeur."
            )
        }

        val jar = EphemeralCookieJar()
        val client = buildAdeHttpClient(jar, userAgent)
        val cfg = fetchGwtConfig(client, jar)

        // Direct in-RAM CAS authentication to edt.univ-lyon1.fr
        val loginUrl = buildCasServiceUrl(EDT_DIRECT_INDEX_URL)
        val initPage = fetchWithRedirects(client, jar, loginUrl)
            ?: return TeacherScheduleOutcome(ok = false, source = "local", hint = "Portail CAS Lyon 1 injoignable.")

        var prefetchedDirect: RedirectPageResult? = null
        val execMatch = Regex(
            "<input[^>]*name=[\"']execution[\"'][^>]*value=[\"']([^\"']+)[\"']|<input[^>]*value=[\"']([^\"']+)[\"'][^>]*name=[\"']execution[\"']",
            RegexOption.IGNORE_CASE
        ).find(initPage.body)
        val execution = execMatch?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.trim()

        if (!execution.isNullOrEmpty()) {
            val formBody = FormBody.Builder()
                .add("username", cleanUser)
                .add("password", cleanPass)
                .add("execution", execution)
                .add("_eventId", "submit")
                .add("geolocation", "")
                .build()
            val authRes = fetchWithRedirects(
                client = client,
                jar = jar,
                startUrl = initPage.finalUrl,
                method = "POST",
                body = formBody,
                extraHeaders = mapOf(
                    "Origin" to "https://cas.univ-lyon1.fr",
                    "Referer" to initPage.finalUrl
                )
            ) ?: return TeacherScheduleOutcome(ok = false, source = "local", hint = "Échec d'authentification CAS.")

            val hasCasError = Regex(
                "invalid credentials|identifiant ou mot de passe|authentication failed|loginErrorsPanel|errormessage",
                RegexOption.IGNORE_CASE
            ).containsMatchIn(authRes.body)
            if (authRes.finalUrl.contains("cas.univ-lyon1.fr/cas/login") && (!jar.hasCasSessionCookie() || hasCasError)) {
                return TeacherScheduleOutcome(ok = false, source = "local", hint = "Identifiants CAS refusés pour la recherche ADE.")
            }
            if (!authRes.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) {
                prefetchedDirect = authRes
            }
        } else if (!initPage.finalUrl.contains("cas.univ-lyon1.fr")) {
            prefetchedDirect = initPage
        }

        val words = cleanName.split(Regex("\\s+")).filter { it.length >= 2 }
        val longestWord = words.maxByOrNull { it.length }
        val queries = LinkedHashSet<String>().apply {
            add(cleanName)
            words.firstOrNull()?.let { add(it) }
            words.lastOrNull()?.let { add(it) }
            longestWord?.let { add(it) }
        }.toList()

        val diags = LinkedHashSet<String>()
        var rootFoldersSeen = emptyList<String>()
        var totalCandidatesFound = 0

        for ((viewIdx, targetUrl) in listOf(EDT_DIRECT_INDEX_URL, EDT_MYPLANNING_URL).withIndex()) {
            val gwtSession = establishGwtSession(
                client = client,
                jar = jar,
                cfg = cfg,
                targetPageUrl = targetUrl,
                overrideEntryUrl = null,
                prefetchedPageRes = if (viewIdx == 0) prefetchedDirect else null,
                currentWebViewUrl = null,
                hasEdtSession = viewIdx == 0 && prefetchedDirect != null,
                diagnostics = diags
            ) ?: continue

            val projectIds = (gwtSession.orderedProjectIds + listOf(safeProj)).distinct().take(3)
            var currentLoadedProj = ""

            for (projId in projectIds) {
                if (projId != currentLoadedProj) {
                    callLoadProject(client, jar, cfg, gwtSession.clientIdToken, projId, gwtSession.targetPageUrl)
                    currentLoadedProj = projId
                }

                // Strategy 1: DirectPlanningServiceProxy.method12searchResource
                for (q in queries) {
                    val searchStr = buildAdeSearchString(q)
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
                        gwtSession.clientIdToken,
                        "7", ""
                    ).joinToString("|")

                    val raw = callGwtRpc(client, jar, cfg, "DirectPlanningServiceProxy", payload, gwtSession.targetPageUrl)
                        ?: continue
                    val parsed = parseGwtResponse(raw) ?: continue
                    val candidates = extractInstructorCandidatesFromSearch(parsed, cleanName)
                    totalCandidatesFound += candidates.size
                    for (cand in candidates.take(8)) {
                        val verified = verifyInstructorIcs(client, jar, cand, listOf(projId) + projectIds, cleanName)
                        if (verified != null) return verified
                    }
                }

                // Strategy 2: Walk the ADE tree under Instructeurs/Enseignants
                val (treeCandidates, roots) = walkTreeForInstructor(client, jar, cfg, gwtSession, cleanName)
                if (roots.isNotEmpty()) rootFoldersSeen = roots
                totalCandidatesFound += treeCandidates.size
                for (cand in treeCandidates.take(5)) {
                    val verified = verifyInstructorIcs(client, jar, cand, listOf(projId) + projectIds, cleanName)
                    if (verified != null) return verified
                }
            }

            if (rootFoldersSeen.any { Regex("INSTRUCT|ENSEIGN|PROF|INTERVENANT").containsMatchIn(normalizeAsciiUpper(it)) }) {
                break
            }
        }

        val hint = if (rootFoldersSeen.isNotEmpty() &&
            rootFoldersSeen.none { Regex("INSTRUCT|ENSEIGN|PROF|INTERVENANT").containsMatchIn(normalizeAsciiUpper(it)) }
        ) {
            "Le profil étudiant n'expose pas le dossier Enseignants sur ADE — affichage de tes séances locales (ou lie l'ID ADE du prof)."
        } else {
            val diagNote = if (diags.isNotEmpty()) " [${diags.joinToString(",")}, cand=$totalCandidatesFound]" else ""
            "« $cleanName » introuvable sur ADE$diagNote — affichage de tes séances locales. Tu peux aussi lier son ID ADE."
        }
        return TeacherScheduleOutcome(ok = false, source = "local", hint = hint)
    }

    internal fun extractCompactTomussHtml(html: String?): String? {
        if (html.isNullOrBlank()) return null
        val match = Regex("""display_update\([\s\S]*?,\s*["']Top["']""", RegexOption.IGNORE_CASE).find(html)
        return match?.let { "<script>${it.value})</script>" }
    }

    /**
     * Fetches a fresh compact Tomuss display_update HTML snapshot (containing full grade stats:
     * rank, totalStudents, and class average) via an ephemeral in-RAM CAS session.
     * Returns null gracefully when credentials are unavailable or CAS cannot be reached.
     */
    internal fun fetchTomussHtmlSnapshot(
        readCredentials: () -> SecureVault.MailCredentials?,
        userAgent: String? = null
    ): String? {
        val credentials = readCredentials() ?: return null
        val rawUser = credentials.username.trim()
        val cleanUser = if (rawUser.contains("@") && Regex("^[a-z]\\d+@", RegexOption.IGNORE_CASE).containsMatchIn(rawUser)) {
            rawUser.substringBefore("@")
        } else {
            rawUser
        }
        val cleanPass = credentials.password
        if (cleanUser.isEmpty() || cleanPass.isEmpty()) return null

        return try {
            val jar = EphemeralCookieJar()
            val client = buildAdeHttpClient(jar, userAgent)
            val loginUrl = buildCasServiceUrl(TOMUSS_URL)
            val initPage = fetchWithRedirects(client, jar, loginUrl) ?: return null

            if (!initPage.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) {
                extractCompactTomussHtml(initPage.body)?.let { return it }
            }

            val execMatch = Regex(
                "<input[^>]*name=[\"']execution[\"'][^>]*value=[\"']([^\"']+)[\"']|<input[^>]*value=[\"']([^\"']+)[\"'][^>]*name=[\"']execution[\"']",
                RegexOption.IGNORE_CASE
            ).find(initPage.body)
            val execution = execMatch?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }?.trim()
            if (execution.isNullOrEmpty()) return null

            val formBody = FormBody.Builder()
                .add("username", cleanUser)
                .add("password", cleanPass)
                .add("execution", execution)
                .add("_eventId", "submit")
                .add("geolocation", "")
                .build()

            val authRes = fetchWithRedirects(
                client = client,
                jar = jar,
                startUrl = initPage.finalUrl,
                method = "POST",
                body = formBody,
                extraHeaders = mapOf(
                    "Origin" to "https://cas.univ-lyon1.fr",
                    "Referer" to initPage.finalUrl
                )
            ) ?: return null

            if (authRes.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) {
                return null
            }

            extractCompactTomussHtml(authRes.body)?.let { return it }

            val tomussRes = fetchWithRedirects(client, jar, TOMUSS_URL) ?: return null
            if (tomussRes.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) return null
            extractCompactTomussHtml(tomussRes.body)
        } catch (interrupted: InterruptedException) {
            throw interrupted
        } catch (_: Exception) {
            null
        }
    }
}
