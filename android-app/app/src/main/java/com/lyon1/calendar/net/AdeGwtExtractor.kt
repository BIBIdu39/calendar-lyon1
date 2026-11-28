package com.lyon1.calendar.net

import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.SafeLog
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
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
        val score: Int,
        val fullPath: String = name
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

                                val ignoredStatus = setOf(
                                    "ABJ", "ABI", "ABS", "NE", "NA", "NC", "OK",
                                    "NON", "OUI", "PRESENT", "ABSENT", "DISP",
                                    "VAL", "DEF", "ADM", "AJ", "TRUE", "FALSE"
                                )
                                val strictGroupRe = Regex(
                                    "^(?:G\\d+S\\d+[A-Z]?|S[1-6][- _]?G\\d+[A-Z]?|(?:RA|AGED|DACS)[1-4][A-Z]?)$",
                                    RegexOption.IGNORE_CASE
                                )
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
                // Fallback to regex extraction below
            }
            for (g in extractTomussGroupsFromHtml(rawJson)) {
                val bonus = groupSpecificityRank(g) * 3
                regexGroupCounts[g] = (regexGroupCounts[g] ?: 0) + bonus
            }
        } else {
            for (g in extractTomussGroupsFromHtml(html)) {
                val bonus = groupSpecificityRank(g) * 2
                regexGroupCounts[g] = (regexGroupCounts[g] ?: 0) + bonus
            }
        }
        if (displayMatch != null) {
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

        val cfg = fetchGwtConfig(client, jar)
        val diagnostics = LinkedHashSet<String>()
        var projectsSeenCount = 0
        var foldersSeenCount = 0
        var lastTriedIds = ""
        var lastTreeDiag = "none"
        var lastSearchDiag = "none"
        var lastEvalDiag = "0/0"

        val candidatePages = listOf(EDT_DIRECT_INDEX_URL, EDT_MYPLANNING_URL)
        for ((idx, targetPage) in candidatePages.withIndex()) {
            try {
                val overrideUrl = if (idx == 0) directTicketUrl else null
                val prefetched = if (idx == 0) initialDirectPageRes else null
                val pageOut = tryDiscoverOnPage(
                    client = client,
                    jar = jar,
                    cfg = cfg,
                    targetPageUrl = targetPage,
                    overrideEntryUrl = overrideUrl,
                    prefetchedPageRes = prefetched,
                    currentWebViewUrl = currentPageUrl,
                    hasEdtSession = hasEdtSession,
                    profile = profile,
                    diagnostics = diagnostics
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
                    "https?://(?:edt|adelb)\\.univ-lyon1\\.fr/jsp/custom/modules/plannings/(?:anonymous_cal|direct_cal)\\.jsp[^\\s\"'<>]+",
                    RegexOption.IGNORE_CASE
                ).find(html)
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

    private data class PageDiscoveryOutcome(
        val result: AdeDiscoveryResult?,
        val projectsCount: Int,
        val foldersCount: Int,
        val triedIds: String = "",
        val treeDiag: String = "none",
        val searchDiag: String = "none",
        val evalDiag: String = "0/0"
    )

    private fun tryDiscoverOnPage(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        targetPageUrl: String,
        overrideEntryUrl: String?,
        prefetchedPageRes: RedirectPageResult?,
        currentWebViewUrl: String?,
        hasEdtSession: Boolean,
        profile: TomussStudentProfile,
        diagnostics: MutableSet<String>
    ): PageDiscoveryOutcome {
        var pageRes = prefetchedPageRes ?: run {
            val initialEntryUrl = when {
                !overrideEntryUrl.isNullOrBlank() && DomainPolicy.isAllowedLyon1Url(overrideEntryUrl) -> overrideEntryUrl
                !hasEdtSession && jar.hasCasSessionCookie() -> buildCasServiceUrl(targetPageUrl)
                else -> targetPageUrl
            }
            fetchWithRedirects(client, jar, initialEntryUrl) ?: return PageDiscoveryOutcome(null, 0, 0)
        }

        if (pageRes.finalUrl.contains("cas.univ-lyon1.fr/cas/login")) {
            diagnostics.add("cas_redirect")
            return PageDiscoveryOutcome(null, 0, 0)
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
            return PageDiscoveryOutcome(null, 0, 0)
        }
        diagnostics.add("gwt_login_ok")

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
        val yearTagFull = "$acadStart-${acadStart + 1}"
        val yearTagShort = "$acadStart-${(acadStart + 1) % 100}"

        val orderedProjectIds = mutableListOf<String>()
        if (lastProjectId != null && !orderedProjectIds.contains(lastProjectId)) {
            orderedProjectIds.add(lastProjectId)
        }
        for ((id, name) in discoveredProjects) {
            if ((name.contains(yearTagFull) || name.contains(yearTagShort)) && !orderedProjectIds.contains(id)) {
                orderedProjectIds.add(id)
            }
        }
        for (id in listOf("1", "0", "2", "3")) {
            if (discoveredProjects.any { it.first == id } && !orderedProjectIds.contains(id)) {
                orderedProjectIds.add(id)
            }
        }
        for ((id, _) in discoveredProjects) {
            if (!orderedProjectIds.contains(id)) orderedProjectIds.add(id)
        }
        // Always include default Lyon 1 active projectId "1" even when discoveredProjects had another single id
        if (!orderedProjectIds.contains("1")) orderedProjectIds.add("1")
        if (orderedProjectIds.isEmpty()) orderedProjectIds.addAll(listOf("1", "0", "2", "3"))

        var totalFoldersSeen = 0
        var lastTreeDiag = "none"
        var lastSearchDiag = "none"
        var lastEvalDiag = "0/0"
        val triedIdList = mutableListOf<String>()
        val triedProjects = orderedProjectIds.take(8)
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
                    val eval = evaluateIcsCandidate(ics, cand, profile, profile.groups.firstOrNull() ?: "")
                    if (!eval.isRelevant) {
                        nonRelevantCount++
                        continue
                    }
                    evaluatedMap[cand.id] = EvaluatedCandidate(cand, icsUrl, ics, eval)
                    validAdds++
                }
            }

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
                    probedIds.add(resSpec)
                    val icsUrl = buildAdeIcsUrl(resSpec, projectId)
                    val icsContent = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
                    if (icsContent != null) {
                        val groupLabel = profile.structuredGroups.firstOrNull() ?: profile.groups.firstOrNull()
                        val cand = ResourceCandidate(resSpec, groupLabel ?: "", 120, groupLabel ?: "")
                        val eval = evaluateIcsCandidate(icsContent, cand, profile, groupLabel ?: "")
                        if (!eval.isRelevant) {
                            nonRelevantCount++
                            continue
                        }
                        if (eval.eventsCount >= 25 && eval.overlapRatio <= 0.15) {
                            val resolvedName = groupLabel ?: eval.inferredGroup ?: "Planning ADE"
                            val info = AdeCandidateInfo(
                                resourceId = resSpec,
                                projectId = projectId,
                                name = resolvedName,
                                eventsCount = eval.eventsCount,
                                activeWeeks = eval.activeWeeks,
                                isAlternance = eval.isAlternance,
                                score = eval.score
                            )
                            return PageDiscoveryOutcome(
                                AdeDiscoveryResult(
                                    icsUrl = icsUrl,
                                    icsContent = icsContent,
                                    projectId = projectId,
                                    resourceId = resSpec,
                                    source = "linked",
                                    detectedGroup = resolvedName,
                                    detectedFormation = profile.formation,
                                    candidates = listOf(info)
                                ),
                                discoveredProjects.size,
                                totalFoldersSeen
                            )
                        } else {
                            evaluatedMap[resSpec] = EvaluatedCandidate(cand, icsUrl, icsContent, eval)
                        }
                    } else {
                        diagnostics.add("no_events")
                    }
                }
            }

            // Strategy B: Saved / favorite resources from WebClientServiceProxy.method26getSavedProperties
            val savedOut = trySavedPropertiesStrategy(
                client = client,
                jar = jar,
                cfg = cfg,
                clientIdToken = clientIdToken,
                projectId = projectId,
                referer = finalUrl,
                profile = profile,
                diagnostics = diagnostics
            )
            if (savedOut.immediate != null) {
                return PageDiscoveryOutcome(savedOut.immediate, discoveredProjects.size, totalFoldersSeen)
            }
            for (item in savedOut.evaluated) {
                probedIds.add(item.cand.id)
                evaluatedMap[item.cand.id] = item
            }

            // Strategy C1: Search student's explicit Tomuss groups (Phase 1)
            val primaryQueries = buildPrimaryGroupQueries(profile)
            val primaryPool = collectSearchCandidatesInProject(
                client = client,
                jar = jar,
                cfg = cfg,
                clientIdToken = clientIdToken,
                referer = finalUrl,
                profile = profile,
                queries = primaryQueries
            )
            lastSearchDiag = primaryPool.diag
            totalFoldersSeen += primaryPool.seedFolders.size
            probeCandidates(primaryPool.candidates, maxProbes = 20, maxValidAdds = 6, budgetMs = 6_000L)

            val allSeedFolders = LinkedHashMap<Int, AdeTreeNode>()
            for (f in primaryPool.seedFolders) {
                f.id?.let { allSeedFolders[it] = f }
            }

            fun hasEnoughFullMatches(): Boolean = evaluatedMap.values.count {
                it.eval.isRelevant &&
                    it.eval.eventsCount >= 40 &&
                    it.eval.activeWeeks >= 8 &&
                    it.eval.isAlternance == profile.isAlternance &&
                    it.eval.overlapRatio <= 0.12 &&
                    it.eval.maxConcurrent <= 2
            } >= 2

            // Strategy C2: Search all sibling groups & parcours for student's class/semester (Phase 2)
            if (!hasEnoughFullMatches()) {
                val fallbackQueries = buildClassFallbackQueries(profile, primaryQueries.toSet())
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
                    lastSearchDiag = "${primaryPool.diag}+${classPool.diag}"
                    totalFoldersSeen += classPool.seedFolders.size
                    for (f in classPool.seedFolders) {
                        f.id?.let { if (!allSeedFolders.containsKey(it)) allSeedFolders[it] = f }
                    }
                    probeCandidates(classPool.candidates, maxProbes = 28, maxValidAdds = 6, budgetMs = 7_000L)
                }
            }

            // Strategy D: Walk ADE tree seeded by search folders whenever relevant full matches are still missing
            if (!hasEnoughFullMatches()) {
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
                    projectsCount = discoveredProjects.size,
                    foldersCount = totalFoldersSeen,
                    treeDiag = lastTreeDiag,
                    searchDiag = lastSearchDiag,
                    evalDiag = lastEvalDiag
                )
            }
        }

        return PageDiscoveryOutcome(
            result = null,
            projectsCount = discoveredProjects.size,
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

    private fun extractResourceIdsFromGwtResponse(parsed: GwtParsed): List<String> {
        val candidates = LinkedHashSet<String>()

        for (raw in parsed.stringTable) {
            val s = raw.trim()
            if (s.isEmpty() || s.startsWith("com.") || s.startsWith("java.") || s.startsWith("Msg")) continue

            if (Regex("""^\d{4,7}(?:\s*,\s*\d{4,7})*$""").matches(s)) {
                val compact = s.replace(Regex("\\s+"), "")
                val nums = compact.split(',').mapNotNull { it.toIntOrNull() }.filter { it > 1000 }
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
                        if (id > 1000) candidates.add(id.toString())
                    }
                }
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

    private data class SavedPropertiesOutcome(
        val immediate: AdeDiscoveryResult? = null,
        val evaluated: List<EvaluatedCandidate> = emptyList()
    )

    private fun trySavedPropertiesStrategy(
        client: OkHttpClient,
        jar: EphemeralCookieJar,
        cfg: GwtConfig,
        clientIdToken: String,
        projectId: String,
        referer: String,
        profile: TomussStudentProfile,
        diagnostics: MutableSet<String>
    ): SavedPropertiesOutcome {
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
        val raw = callGwtRpc(client, jar, cfg, "WebClientServiceProxy", payload, referer) ?: return SavedPropertiesOutcome()
        val parsed = parseGwtResponse(raw) ?: return SavedPropertiesOutcome()

        val stringSpecs = LinkedHashSet<String>()
        stringSpecs.addAll(extractResourceIdsFromGwtResponse(parsed))

        for (entry in parsed.stringTable) {
            val s = entry.trim()
            if (s.isEmpty() || s.startsWith("com.") || s.startsWith("java.")) continue

            for (m in Regex("""\b(\d{4,7}(?:,\d{4,7})+)\b""").findAll(s)) {
                stringSpecs.add(m.groupValues[1])
            }
            for (m in Regex("""(?:resources|resourceIds?)\s*[=:]\s*["']?([0-9,]+)""", RegexOption.IGNORE_CASE).findAll(s)) {
                val clean = m.groupValues[1].trim(',')
                if (clean.isNotEmpty()) stringSpecs.add(clean)
            }
        }

        val specs = LinkedHashSet<String>()
        specs.addAll(stringSpecs)
        if (specs.isEmpty()) return SavedPropertiesOutcome()

        val evaluatedSaved = ArrayList<EvaluatedCandidate>()
        for (resSpec in specs.take(8)) {
            val icsUrl = buildAdeIcsUrl(resSpec, projectId)
            val ics = fetchIcsWithFallback(client, jar, icsUrl, requireEvents = true)
            if (ics == null) {
                diagnostics.add("no_events")
                continue
            }
            val groupLabel = profile.structuredGroups.firstOrNull() ?: profile.groups.firstOrNull() ?: ""
            val cand = ResourceCandidate(resSpec, groupLabel, 80, groupLabel)
            val eval = evaluateIcsCandidate(ics, cand, profile, groupLabel)
            if (eval.isRelevant) {
                evaluatedSaved.add(EvaluatedCandidate(cand, icsUrl, ics, eval))
            }
        }
        if (evaluatedSaved.isEmpty()) return SavedPropertiesOutcome()

        val ranked = evaluatedSaved.sortedWith(
            compareByDescending<EvaluatedCandidate> { it.eval.score }
                .thenByDescending { it.eval.activeWeeks }
                .thenByDescending { it.eval.eventsCount }
        )
        val best = ranked.first()
        val isCompleteMatch = best.eval.isRelevant &&
            best.eval.eventsCount >= 40 &&
            best.eval.activeWeeks >= 8 &&
            best.eval.isAlternance == profile.isAlternance &&
            best.eval.overlapRatio <= 0.12 &&
            best.eval.maxConcurrent <= 2
        if (!isCompleteMatch) {
            return SavedPropertiesOutcome(immediate = null, evaluated = ranked)
        }
        val candidateInfos = ranked.take(8).map { item ->
            val resolvedName = item.cand.name.ifBlank {
                item.eval.inferredGroup ?: "Favori ADE (${item.cand.id})"
            }
            AdeCandidateInfo(
                resourceId = item.cand.id,
                projectId = projectId,
                name = resolvedName,
                eventsCount = item.eval.eventsCount,
                activeWeeks = item.eval.activeWeeks,
                isAlternance = item.eval.isAlternance,
                score = item.eval.score
            )
        }
        val bestName = profile.structuredGroups.firstOrNull()
            ?: best.eval.inferredGroup
            ?: profile.groups.firstOrNull()
        return SavedPropertiesOutcome(
            immediate = AdeDiscoveryResult(
                icsUrl = best.icsUrl,
                icsContent = best.icsContent,
                projectId = projectId,
                resourceId = best.cand.id,
                source = "saved",
                detectedGroup = bestName,
                detectedFormation = profile.formation,
                candidates = candidateInfos
            ),
            evaluated = ranked
        )
    }

    private fun buildPrimaryGroupQueries(profile: TomussStudentProfile): List<String> {
        val queries = LinkedHashSet<String>()
        val sem = profile.semesterHint?.uppercase(Locale.US)
        val orderedGroups = (profile.structuredGroups + profile.groups)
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
        val isInfoProfile = profile.departmentKeywords.any {
            it.equals("INFO", ignoreCase = true) || it.equals("INFORMATIQUE", ignoreCase = true)
        }
        if (!isInfoProfile) return false
        val norm = normalizeAsciiUpper(text)
        if (norm.contains("INFO")) return false
        return Regex("""\b(BIO|BIOLOG|BMB|AGRO|CHIMIE|GEII|GMP|GEA|GCCD|GIM|MT2E|TC|STAPS|PHARMA|MEDECINE|ODONTO|KINE)\b""")
            .containsMatchIn(norm)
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

    private fun inferGroupNameFromIcs(icsContent: String): String? {
        val counts = LinkedHashMap<String, Int>()
        val groupRe = Regex("""\b(G\d+S\d+[A-Z]?|S[1-6][- _]?G\d+[A-Z]?|RA[1-4][A-Z]?|AGED[1-4]?[A-Z]?|DACS[1-4]?[A-Z]?|G\d+[A-Z])\b""")
        val descRe = Regex("""DESCRIPTION:([\s\S]*?)(?:\r?\n[A-Z-]+:|\r?\nEND:VEVENT)""")
        for (dm in descRe.findAll(icsContent)) {
            val cleanDesc = dm.groupValues[1]
                .replace(Regex("""\r?\n[ \t]"""), "")
                .replace("\\n", "\n")
                .uppercase(Locale.US)
            for (gm in groupRe.findAll(cleanDesc)) {
                val tok = gm.groupValues[1].trim()
                counts[tok] = (counts[tok] ?: 0) + 1
            }
        }
        return counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenByDescending { groupSpecificityRank(it.key) }
                    .thenByDescending { it.key.length }
            )
            .firstOrNull()?.key
    }

    private fun evaluateIcsCandidate(
        icsContent: String,
        cand: ResourceCandidate,
        profile: TomussStudentProfile,
        groupQuery: String
    ): IcsEval {
        val metrics = analyzeIcsMetrics(icsContent)
        val inferredGroup = inferGroupNameFromIcs(icsContent)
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

        val normCandName = normalizeAsciiUpper(cand.name.ifBlank { inferredGroup ?: "" })
        val specificGroups = (profile.structuredGroups + profile.groups)
            .distinct()
            .filter { g -> !Regex("^BUT\\s*[1-3](?:\\s|$|-)", RegexOption.IGNORE_CASE).containsMatchIn(g.trim()) }
            .ifEmpty { if (groupQuery.isNotBlank()) listOf(groupQuery) else emptyList() }

        var exactGroupMatch = false
        var groupBonus = 0
        for ((idx, gRaw) in specificGroups.withIndex()) {
            val gNorm = normalizeAsciiUpper(gRaw)
            if (gNorm.length < 2) continue
            val wordRe = Regex("\\b${Regex.escape(gNorm)}\\b")
            when {
                normCandName == gNorm -> {
                    groupBonus = if (idx == 0) 120 else 90
                    exactGroupMatch = true
                    break
                }
                wordRe.containsMatchIn(normCandName) -> {
                    groupBonus = if (idx == 0) 85 else 65
                    exactGroupMatch = true
                    break
                }
                wordRe.containsMatchIn(normIcs) -> {
                    groupBonus = if (idx == 0) 65 else 45
                    exactGroupMatch = true
                    break
                }
            }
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

    private fun readTreeNode(cur: AdeCursor): AdeTreeNode {
        val base = readResourceBaseFull(cur)
        val extraA = cur.readString()
        val extraB = cur.readInt() ?: 0
        val extraD = cur.readInt() ?: 0
        val cCount = cur.readCount()
        for (k in 0 until cCount) {
            if (!cur.readHeader()) {
                cur.readInt(); cur.readString(); cur.readBool(); cur.readString()
                cur.readInt(); cur.readDouble(); cur.readDouble(); cur.readBool()
                if (!cur.readHeader()) {
                    cur.readString(); cur.readString()
                    cur.readInt(); cur.readString(); cur.readString(); cur.readString()
                }
            }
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
                out[key] = ResourceCandidate(key, name, score, fullPath)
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
                    else if (leafName.isEmpty()) score += 40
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

        for (hop in 0 until maxHops) {
            if (!DomainPolicy.isAllowedLyon1Url(currentUrl)) return null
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
                        val respBody = resp.body?.string() ?: ""
                        terminalResult = RedirectPageResult(currentUrl, respBody, hops)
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
