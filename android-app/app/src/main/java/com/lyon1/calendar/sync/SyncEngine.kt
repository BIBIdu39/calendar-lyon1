package com.lyon1.calendar.sync

import android.content.Context
import android.util.Xml
import com.lyon1.calendar.mail.ImapMailClient
import com.lyon1.calendar.net.FetchResult
import com.lyon1.calendar.net.Lyon1HttpClient
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.widget.NextCourseWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class SyncSummary(
    val adeUpdated: Boolean = false,
    val tomussUpdated: Boolean = false,
    val mailUpdated: Boolean = false,
    val adeExpired: Boolean = false,
    val tomussExpired: Boolean = false,
    val skippedQuietHours: Boolean = false,
    val error: String? = null,
    val retryable: Boolean = false
) {
    fun toJson(): String = JSONObject().apply {
        put("adeUpdated", adeUpdated)
        put("tomussUpdated", tomussUpdated)
        put("mailUpdated", mailUpdated)
        put("adeExpired", adeExpired)
        put("tomussExpired", tomussExpired)
        put("skippedQuietHours", skippedQuietHours)
        if (error != null) put("error", error)
    }.toString()
}

data class SimpleIcsEvent(
    val uid: String,
    val summary: String,
    val location: String,
    val teacher: String,
    val startMs: Long,
    val endMs: Long
)

data class RssItemBrief(
    val key: String,
    val title: String
)

object SyncEngine {

    private const val ONE_HOUR_MS = 3_600_000L

    fun isInQuietHours(cal: Calendar = Calendar.getInstance()): Boolean {
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return hour >= 22 || hour < 7
    }

    private val cycleMutex = Mutex()

    suspend fun <T> exclusive(block: suspend () -> T): T = cycleMutex.withLock { block() }

    private data class ServiceResult(
        val updated: Boolean = false,
        val error: String? = null,
        val retry: Boolean = false
    )

    suspend fun syncAll(context: Context, isManual: Boolean, targetService: String? = null): SyncSummary =
        exclusive {
            runInterruptible(Dispatchers.IO) {
                val vault = SecureVault(context)
                if (!isManual && vault.quietHoursEnabled && isInQuietHours()) {
                    return@runInterruptible SyncSummary(skippedQuietHours = true)
                }
                val cache = LocalCacheStore(context)
                val journal = NotificationJournal(cache)
                val ade = when (targetService) {
                    null, "ade" -> tryService { syncAde(context, vault, cache, journal, isManual) }
                    else -> ServiceResult()
                }
                val tomuss = when (targetService) {
                    null, "tomuss" -> tryService { syncTomuss(vault, cache, journal, isManual) }
                    else -> ServiceResult()
                }
                val mail = when (targetService) {
                    null, "mail" -> tryService { syncMail(context, vault, cache, journal, isManual) }
                    else -> ServiceResult()
                }
                checkActive()
                deliver(context, vault, journal)
                SyncSummary(
                    adeUpdated = ade.updated,
                    tomussUpdated = tomuss.updated,
                    mailUpdated = mail.updated,
                    adeExpired = vault.adeExpiredError,
                    tomussExpired = vault.tomussExpiredError,
                    error = ade.error ?: tomuss.error ?: mail.error,
                    retryable = ade.retry || tomuss.retry || mail.retry
                )
            }
        }

    suspend fun deliverPending(context: Context) = exclusive {
        runInterruptible(Dispatchers.IO) {
            val vault = SecureVault(context)
            if (!vault.quietHoursEnabled || !isInQuietHours()) {
                deliver(context, vault, NotificationJournal(LocalCacheStore(context)))
            }
        }
    }

    private fun deliver(context: Context, vault: SecureVault, journal: NotificationJournal) {
        vault.adeIcalUrl?.let { journal.deliver(context, "ade", it) }
        vault.tomussRssUrl?.let { journal.deliver(context, "tomuss", it) }
        if (vault.mailEnabled) journal.deliver(context, "mail", mailSource(vault))
    }

    private fun checkActive() {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
    }

    private inline fun tryService(block: () -> ServiceResult): ServiceResult = try {
        checkActive()
        block()
    } catch (interrupted: InterruptedException) {
        throw interrupted
    } catch (_: Exception) {
        ServiceResult(error = "Synchronisation temporairement indisponible.", retry = true)
    }

    private fun storageFailure() = ServiceResult(error = "Impossible d’enregistrer la synchronisation.", retry = true)

    private fun delayUntil(now: Long, step: Int, earliest: Long = 0L): Long =
        maxOf(earliest, now + (1L shl (step - 1)) * ONE_HOUR_MS)

    fun isCalendar(text: String): Boolean {
        val content = text.trim().trimStart('\uFEFF')
        return content.lineSequence().firstOrNull().equals("BEGIN:VCALENDAR", ignoreCase = true) &&
            content.lineSequence().lastOrNull().equals("END:VCALENDAR", ignoreCase = true)
    }

    private fun syncAde(
        context: Context, vault: SecureVault, cache: LocalCacheStore, journal: NotificationJournal, manual: Boolean
    ): ServiceResult {
        var url = vault.adeIcalUrl
        if (!url.isNullOrBlank() && vault.authMode != "manual" &&
            Regex("""[?&]resources=33528(?:&|$)""").containsMatchIn(url)
        ) {
            val resources = com.lyon1.calendar.net.AdeGwtExtractor.DEFAULT_WORKING_RESOURCES
            url = com.lyon1.calendar.net.AdeGwtExtractor.buildAdeIcsUrl(resources, "1")
            vault.adeIcalUrl = url
            vault.adeSelectedResourceId = resources
            vault.studentGroup = "G1S1B"
            vault.adeEtag = null
            vault.adeLastModified = null
        }
        if (url.isNullOrBlank()) {
            return ServiceResult(error = if (manual) "Aucun flux ADE configuré. Appuie sur Reconfigurer (CAS ou lien iCal)." else null)
        }
        val now = System.currentTimeMillis()
        if (!manual && (now < vault.adeBackoffUntil || vault.adeExpiredError)) return ServiceResult()
        val previous = cache.readAdeIcs()
        val hasBaseline = isCalendar(previous)
        val result = Lyon1HttpClient.fetchLyon1Feed(
            url, vault.adeEtag.takeIf { hasBaseline }, vault.adeLastModified.takeIf { hasBaseline }
        )
        checkActive()
        val updated = when (result) {
            is FetchResult.Success -> {
                if (!isCalendar(result.body)) return ServiceResult(error = "Le flux ADE n’a pas renvoyé un fichier iCal valide.", retry = true)
                val changed = result.body != previous
                val events = parseIcsEvents(result.body)
                if (changed) {
                    val rebasing = journal.cursor("ade", url)?.optBoolean("rebase") == true
                    val alert = if (hasBaseline && !rebasing) {
                        adeAlert(parseIcsEvents(previous), events, previous, result.body)
                    } else null
                    if (!journal.record("ade", url, JSONObject(), alert) || !cache.writeAdeIcs(result.body)) return storageFailure()
                } else if (journal.cursor("ade", url)?.optBoolean("rebase") == true) {
                    if (!journal.record("ade", url, JSONObject())) return storageFailure()
                }
                NextCourseWidgetProvider.publish(context, events)
                vault.adeEtag = result.etag
                vault.adeLastModified = result.lastModified
                changed
            }
            FetchResult.NotModified -> {
                NextCourseWidgetProvider.publish(context, parseIcsEvents(previous))
                false
            }
            is FetchResult.AuthOrFeedExpired -> {
                vault.adeExpiredError = true
                return ServiceResult(error = "Lien ADE expiré. Rafraîchis ta configuration en 1 clic.")
            }
            is FetchResult.RateLimitedOrServerError -> {
                val step = (vault.adeBackoffStep + 1).coerceIn(1, 4)
                vault.adeBackoffStep = step
                vault.adeBackoffUntil = delayUntil(now, step, result.retryAtMs)
                return ServiceResult(error = "Serveur ADE indisponible. Nouvel essai automatique différé.")
            }
            is FetchResult.NetworkError -> return ServiceResult(error = result.message, retry = true)
        }
        vault.adeExpiredError = false
        vault.adeBackoffStep = 0
        vault.adeBackoffUntil = 0L
        vault.lastSyncAdeMs = now
        return ServiceResult(updated = updated)
    }

    private fun syncTomuss(
        vault: SecureVault, cache: LocalCacheStore, journal: NotificationJournal, manual: Boolean
    ): ServiceResult {
        val url = vault.tomussRssUrl
        val now = System.currentTimeMillis()
        if (!manual && (now < vault.tomussBackoffUntil || vault.tomussExpiredError)) return ServiceResult()

        var rssUpdated = false
        var hasNewRssItems = false
        var rssFailure: ServiceResult? = null

        if (!url.isNullOrBlank()) {
            val previous = cache.readTomussRss()
            val baseline = parseRss(previous)
            val result = Lyon1HttpClient.fetchLyon1Feed(
                url, vault.tomussEtag.takeIf { baseline != null }, vault.tomussLastModified.takeIf { baseline != null }
            )
            checkActive()
            when (result) {
                is FetchResult.Success -> {
                    val items = parseRss(result.body)
                    if (items == null) {
                        rssFailure = ServiceResult(error = "Tomuss n’a pas renvoyé un flux RSS valide.", retry = true)
                    } else {
                        val cursor = journal.cursor("tomuss", url)
                        val rebasing = cursor?.optBoolean("rebase") == true
                        val known = if (rebasing) emptySet() else cursor?.optJSONArray("known")?.let { ids ->
                            (0 until ids.length()).map(ids::getString).toSet()
                        } ?: (cache.readTomussRssKnownIds() + baseline.orEmpty().map { it.key })
                        val additions = if (!rebasing && (cursor != null || baseline != null)) {
                            items.filter { it.key !in known }
                        } else emptyList()
                        hasNewRssItems = additions.isNotEmpty()
                        val observed = (known + items.map { it.key }).toList().takeLast(2000)
                        val alert = if (additions.isNotEmpty()) tomussAlert(cache, additions) else null
                        if (!journal.record("tomuss", url, JSONObject().put("known", JSONArray(observed)), alert) ||
                            (result.body != previous && !cache.writeTomussRss(result.body))
                        ) return storageFailure()
                        vault.tomussEtag = result.etag
                        vault.tomussLastModified = result.lastModified
                        rssUpdated = result.body != previous
                    }
                }
                FetchResult.NotModified -> {
                    rssUpdated = false
                }
                is FetchResult.AuthOrFeedExpired -> {
                    vault.tomussExpiredError = true
                    rssFailure = ServiceResult(error = "Lien RSS Tomuss expiré. Rafraîchis ta configuration en 1 clic.")
                }
                is FetchResult.RateLimitedOrServerError -> {
                    val step = (vault.tomussBackoffStep + 1).coerceIn(1, 4)
                    vault.tomussBackoffStep = step
                    vault.tomussBackoffUntil = delayUntil(now, step, result.retryAtMs)
                    rssFailure = ServiceResult(error = "Serveur Tomuss indisponible.")
                }
                is FetchResult.NetworkError -> {
                    rssFailure = ServiceResult(error = result.message, retry = true)
                }
            }
        } else if (!manual && !cache.hasTomussSnapshot()) {
            return ServiceResult()
        }

        // Refresh compact Tomuss HTML snapshot (which carries full rank, totalStudents & promo average stats)
        // on manual refresh, when new RSS items arrived, or when no snapshot is cached yet.
        var htmlUpdated = false
        val shouldRefreshHtml = manual || hasNewRssItems || !cache.hasTomussSnapshot()
        if (shouldRefreshHtml && vault.mailEnabled) {
            val previousHtml = cache.readTomussHtml()
            val freshHtml = com.lyon1.calendar.net.AdeGwtExtractor.fetchTomussHtmlSnapshot(
                readCredentials = vault::readMailCredentials
            )
            checkActive()
            if (!freshHtml.isNullOrBlank()) {
                if (freshHtml != previousHtml) {
                    if (cache.writeTomussHtml(freshHtml)) {
                        htmlUpdated = true
                    }
                }
            }
        }

        if (rssFailure != null && !htmlUpdated) {
            return rssFailure
        }

        if (!url.isNullOrBlank() || htmlUpdated) {
            vault.tomussExpiredError = false
            vault.tomussBackoffStep = 0
            vault.tomussBackoffUntil = 0L
            vault.lastSyncTomussMs = now
        }
        return ServiceResult(updated = rssUpdated || htmlUpdated)
    }

    private fun tomussAlert(cache: LocalCacheStore, additions: List<RssItemBrief>): NotificationJournal.Alert {
        val (mode, detail) = readNotesNotifPreferences(cache)
        val channel = when (mode) {
            "silent" -> NotificationHelper.CHANNEL_NOTES_SILENT
            "normal" -> NotificationHelper.CHANNEL_NOTES_NORMAL
            else -> NotificationHelper.CHANNEL_NOTES_HIGH
        }
        val text = when {
            additions.size == 1 && detail == "discrete" -> "Nouvelle note disponible sur Tomuss"
            additions.size == 1 -> additions.first().title
            detail == "discrete" -> "${additions.size} nouvelles notes disponibles sur Tomuss"
            else -> "${additions.size} nouvelles notes publiées sur Tomuss"
        }
        return NotificationJournal.Alert(
            "tomuss:" + additions.map { it.key }.sorted().joinToString("\n"), channel, "Nouvelle note Tomuss", text
        )
    }

    private fun mailSource(vault: SecureVault): String = "${vault.mailHost}:${vault.mailPort}:${vault.mailUsername}"

    private fun syncMail(
        context: Context, vault: SecureVault, cache: LocalCacheStore, journal: NotificationJournal, manual: Boolean
    ): ServiceResult {
        if (!vault.mailEnabled) return ServiceResult()
        val now = System.currentTimeMillis()
        if (!manual && now < vault.mailBackoffUntil) return ServiceResult()
        val source = mailSource(vault)
        val cursor = journal.cursor("mail", source)
        val validity = cursor?.optLong("validity") ?: 0L
        val outcome = ImapMailClient.fetchInboxAndDiff(context, validity)
        checkActive()
        if (!outcome.ok) {
            if (outcome.isAuthError || outcome.isServerOrRateError) {
                val step = (vault.mailBackoffStep + 1).coerceIn(1, 4)
                vault.mailBackoffStep = step
                vault.mailBackoffUntil = delayUntil(now, step)
            }
            return ServiceResult(error = outcome.error)
        }

        val sameMailbox = validity > 0L && validity == outcome.uidValidity
        val migrating = cursor == null && vault.lastSyncMailMs > 0L
        val lastUid = when {
            sameMailbox -> cursor?.optLong("uid") ?: 0L
            migrating -> outcome.cachedHighestUid
            else -> 0L
        }
        val unread = if (outcome.uidValidity > 0L && (sameMailbox || migrating)) {
            outcome.newMessages.filter { it.uid > lastUid }
        } else emptyList()
        val alert = unread.firstOrNull()?.let { latest ->
            val title = if (unread.size == 1) "Nouveau mail · ${latest.from}" else "${unread.size} nouveaux mails Lyon 1"
            NotificationJournal.Alert(
                "mail:$source:${outcome.uidValidity}:${unread.map { it.uid }.sorted().joinToString(",")}",
                NotificationHelper.CHANNEL_MAIL, title, latest.subject
            )
        }
        val next = JSONObject().put("validity", outcome.uidValidity).put("uid", maxOf(lastUid, outcome.highestUid))
        if (!journal.record("mail", source, next, alert) || !cache.writeMailsJson(outcome.messagesJson)) return storageFailure()
        if (vault.mailFromAddress.isNullOrBlank() && !outcome.detectedFromAddress.isNullOrBlank()) {
            vault.mailFromAddress = outcome.detectedFromAddress
        }
        vault.lastSyncMailMs = now
        vault.mailBackoffStep = 0
        vault.mailBackoffUntil = 0L
        return ServiceResult(updated = true)
    }

    private fun adeAlert(
        oldEvents: List<SimpleIcsEvent>, newEvents: List<SimpleIcsEvent>, oldIcs: String, newIcs: String
    ): NotificationJournal.Alert? {
        val now = System.currentTimeMillis()
        val horizon = now + 7L * 24L * ONE_HOUR_MS
        val oldFuture = oldEvents.filter { it.endMs >= now && it.startMs <= horizon }.associateBy { it.uid }
        val newFuture = newEvents.filter { it.endMs >= now && it.startMs <= horizon }.associateBy { it.uid }
        val changes = mutableListOf<String>()
        for ((uid, new) in newFuture) {
            val old = oldFuture[uid] ?: continue
            if (old.location != new.location && new.location.isNotBlank()) {
                changes.add("${new.summary} : salle ${new.location}")
            } else if (old.startMs != new.startMs) {
                val formatter = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)
                changes.add("${new.summary} déplacé à ${formatter.format(Date(new.startMs))}")
            }
        }
        for ((uid, old) in oldFuture) {
            if (!newFuture.containsKey(uid)) changes.add("Cours annulé/retiré : ${old.summary}")
        }
        if (changes.isEmpty()) return null
        val body = if (changes.size == 1) changes.first() else "${changes.size} changements détectés : ${changes.first()}"
        return NotificationJournal.Alert(
            "ade:" + NotificationJournal.fingerprint(oldIcs) + ":" + NotificationJournal.fingerprint(newIcs),
            NotificationHelper.CHANNEL_AGENDA, "Modification d'emploi du temps", body
        )
    }

    fun parseIcsEvents(rawIcs: String): List<SimpleIcsEvent> {
        if (rawIcs.isBlank()) return emptyList()
        return try {
            val unfolded = rawIcs
                .replace("\r\n ", "")
                .replace("\r\n\t", "")
                .replace("\n ", "")
                .replace("\n\t", "")

            val events = mutableListOf<SimpleIcsEvent>()
            var inEvent = false
            var uid = ""
            var summary = ""
            var location = ""
            var description = ""
            var startMs = -1L
            var endMs = -1L

            val utcFmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val parisDateTimeFmt = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Europe/Paris")
            }
            val parisDateFmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("Europe/Paris")
            }

            for (rawLine in unfolded.lineSequence()) {
                val line = rawLine.trim()
                if (line.equals("BEGIN:VEVENT", ignoreCase = true)) {
                    inEvent = true
                    uid = ""
                    summary = ""
                    location = ""
                    description = ""
                    startMs = -1L
                    endMs = -1L
                } else if (line.equals("END:VEVENT", ignoreCase = true)) {
                    if (inEvent && startMs > 0L) {
                        val safeEnd = if (endMs > startMs) endMs else startMs + 2 * ONE_HOUR_MS
                        val cleanTitle = cleanIcsSummary(summary.ifBlank { "Cours" })
                        val safeUid = uid.ifBlank { "$cleanTitle-$startMs" }
                        events.add(
                            SimpleIcsEvent(
                                uid = safeUid,
                                summary = cleanTitle,
                                location = unescapeIcs(location),
                                teacher = extractTeacherFromDescription(unescapeIcs(description)),
                                startMs = startMs,
                                endMs = safeEnd
                            )
                        )
                    }
                    inEvent = false
                } else if (inEvent) {
                    val colon = line.indexOf(':')
                    if (colon <= 0) continue
                    val key = line.substring(0, colon).substringBefore(';').uppercase(Locale.US)
                    val value = line.substring(colon + 1)
                    when (key) {
                        "UID" -> uid = value.trim()
                        "SUMMARY" -> summary = unescapeIcs(value)
                        "LOCATION" -> location = value
                        "DESCRIPTION" -> description = value
                        "DTSTART" -> startMs = parseIcsDate(value, utcFmt, parisDateTimeFmt, parisDateFmt)
                        "DTEND" -> endMs = parseIcsDate(value, utcFmt, parisDateTimeFmt, parisDateFmt)
                    }
                }
            }
            events.sortedBy { it.startMs }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseIcsDate(
        raw: String,
        utcFmt: SimpleDateFormat,
        parisDateTimeFmt: SimpleDateFormat,
        parisDateFmt: SimpleDateFormat
    ): Long {
        val clean = raw.trim()
        return try {
            when {
                clean.endsWith("Z") && clean.length >= 16 -> utcFmt.parse(clean)?.time ?: -1L
                clean.contains("T") && clean.length >= 15 -> parisDateTimeFmt.parse(clean.take(15))?.time ?: -1L
                clean.length == 8 -> parisDateFmt.parse(clean)?.time ?: -1L
                else -> -1L
            }
        } catch (_: Exception) {
            -1L
        }
    }

    private fun unescapeIcs(text: String): String {
        return text
            .replace("\\n", "\n")
            .replace("\\N", "\n")
            .replace("\\,", ",")
            .replace("\\;", ";")
            .replace("\\\\", "\\")
            .trim()
    }

    private fun cleanIcsSummary(raw: String): String {
        return raw
            .replace(Regex("^([A-Z]?\\d+[\\s_-]+)+", RegexOption.IGNORE_CASE), "")
            .replace(Regex("[-_\\s]+(CM|TD|TP[A-Z0-9]*|EXAM|DS|SAE)(\\s*(G\\d+|P\\d+|[A-Z0-9]+))?$", RegexOption.IGNORE_CASE), "")
            .trim('-', '_', ':', ';', ' ')
            .ifBlank { raw }
    }

    private fun extractTeacherFromDescription(desc: String): String {
        if (desc.isBlank()) return ""
        for (line in desc.lineSequence()) {
            val m = Regex("(?:Enseignant|Professeur|Intervenant)s?\\s*:\\s*(.+)", RegexOption.IGNORE_CASE)
                .find(line)
            if (m != null) return m.groupValues[1].trim()
        }
        return ""
    }

    private fun readNotesNotifPreferences(cache: LocalCacheStore): Pair<String, String> {
        return try {
            val raw = cache.readNotesStateJson()
            if (raw.isBlank()) return Pair("high", "detailed")
            val obj = JSONObject(raw)
            val alert = obj.optString("notifAlertMode", "high")
            val detail = obj.optString("notifDetailMode", "detailed")
            Pair(alert, detail)
        } catch (_: Exception) {
            Pair("high", "detailed")
        }
    }

    fun extractRssItemsSafely(xml: String): List<RssItemBrief> = parseRss(xml).orEmpty()

    fun isRss(xml: String): Boolean = parseRss(xml) != null

    private fun parseRss(xml: String): List<RssItemBrief>? {
        if (xml.isBlank() || xml.contains("<!DOCTYPE", ignoreCase = true)) return null
        return try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            parser.setInput(StringReader(xml))

            val list = mutableListOf<RssItemBrief>()
            var insideItem = false
            var currentTag = ""
            var title = ""
            var guid = ""
            var pubDate = ""

            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name?.lowercase(Locale.US) ?: ""
                        if (parser.depth == 1 && name !in setOf("rss", "feed", "rdf:rdf")) return null
                        if (name == "item" || name == "entry") {
                            insideItem = true
                            title = ""
                            guid = ""
                            pubDate = ""
                        } else if (insideItem) {
                            currentTag = name
                        }
                    }
                    XmlPullParser.TEXT -> {
                        if (insideItem) {
                            val text = parser.text ?: ""
                            when (currentTag) {
                                "title" -> title += text
                                "guid", "id" -> guid += text
                                "pubdate", "updated", "published" -> pubDate += text
                            }
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name?.lowercase(Locale.US) ?: ""
                        if (name == "item" || name == "entry") {
                            val cleanTitle = title.trim()
                            val key = guid.trim().ifBlank { "$cleanTitle|${pubDate.trim()}" }
                            if (cleanTitle.isNotBlank() && key.isNotBlank()) {
                                list.add(RssItemBrief(key = key, title = cleanTitle))
                            }
                            insideItem = false
                        }
                        currentTag = ""
                    }
                }
                eventType = parser.next()
            }
            list.distinctBy { it.key }
        } catch (_: Exception) {
            null
        }
    }
}
