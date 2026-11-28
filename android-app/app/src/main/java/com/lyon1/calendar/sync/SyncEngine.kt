package com.lyon1.calendar.sync

import android.content.Context
import android.util.Xml
import com.lyon1.calendar.mail.ImapMailClient
import com.lyon1.calendar.net.FetchResult
import com.lyon1.calendar.net.Lyon1HttpClient
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.widget.NextCourseWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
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
    val error: String? = null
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
        if (cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) return true
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        return hour >= 21 || hour < 7
    }

    fun syncAll(context: Context, isManual: Boolean, targetService: String? = null): SyncSummary {
        if (!isManual && isInQuietHours()) {
            SafeLog.d("Background sync skipped during quiet hours / Sunday")
            return SyncSummary(skippedQuietHours = true)
        }

        val vault = SecureVault(context)
        val cache = LocalCacheStore(context)
        var adeUpdated = false
        var tomussUpdated = false
        var mailUpdated = false
        var firstError: String? = null

        if (targetService == null) {
            runBlocking(Dispatchers.IO) {
                val adeDef = async { syncAde(context, vault, cache, isManual) }
                val tomussDef = async { syncTomussRss(context, vault, cache, isManual) }
                val mailDef = async { syncMail(context, vault, isManual) }

                val adeRes = adeDef.await()
                val tomussRes = tomussDef.await()
                val mailRes = mailDef.await()

                adeUpdated = adeRes.first
                tomussUpdated = tomussRes.first
                mailUpdated = mailRes.first
                firstError = adeRes.second ?: tomussRes.second ?: mailRes.second
            }
        } else {
            when (targetService) {
                "ade" -> {
                    val adeRes = syncAde(context, vault, cache, isManual)
                    adeUpdated = adeRes.first
                    firstError = adeRes.second
                }
                "tomuss" -> {
                    val tomussRes = syncTomussRss(context, vault, cache, isManual)
                    tomussUpdated = tomussRes.first
                    firstError = tomussRes.second
                }
                "mail" -> {
                    val mailRes = syncMail(context, vault, isManual)
                    mailUpdated = mailRes.first
                    firstError = mailRes.second
                }
            }
        }

        return SyncSummary(
            adeUpdated = adeUpdated,
            tomussUpdated = tomussUpdated,
            mailUpdated = mailUpdated,
            adeExpired = vault.adeExpiredError,
            tomussExpired = vault.tomussExpiredError,
            error = firstError
        )
    }

    private fun syncAde(
        context: Context,
        vault: SecureVault,
        cache: LocalCacheStore,
        isManual: Boolean
    ): Pair<Boolean, String?> {
        var url = vault.adeIcalUrl
        if (!url.isNullOrBlank() &&
            vault.authMode != "manual" &&
            Regex("""[?&]resources=33528(?:&|$)""").containsMatchIn(url)
        ) {
            val healedUrl = com.lyon1.calendar.net.AdeGwtExtractor.buildAdeIcsUrl(
                com.lyon1.calendar.net.AdeGwtExtractor.DEFAULT_WORKING_RESOURCES,
                "1"
            )
            vault.adeIcalUrl = healedUrl
            vault.adeSelectedResourceId = com.lyon1.calendar.net.AdeGwtExtractor.DEFAULT_WORKING_RESOURCES
            vault.studentGroup = "G1S1B"
            vault.adeEtag = null
            vault.adeLastModified = null
            url = healedUrl
        }
        if (url.isNullOrBlank()) {
            val msg = if (isManual) {
                "Aucun flux ADE configuré. Appuie sur Reconfigurer (CAS ou lien iCal)."
            } else {
                null
            }
            return Pair(false, msg)
        }
        val now = System.currentTimeMillis()
        if (!isManual && now < vault.adeBackoffUntil) {
            return Pair(false, null)
        }

        val hasCachedIcs = cache.hasAdeIcs()
        val etag = if (hasCachedIcs) vault.adeEtag else null
        val lastMod = if (hasCachedIcs) vault.adeLastModified else null

        return when (val res = Lyon1HttpClient.fetchLyon1Feed(url, etag, lastMod)) {
            is FetchResult.Success -> {
                if (!res.body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
                    Pair(false, "Le flux ADE n'a pas renvoyé un fichier iCal valide.")
                } else {
                    val oldRawIcs = if (hasCachedIcs) cache.readAdeIcs() else ""
                    vault.adeEtag = res.etag
                    vault.adeLastModified = res.lastModified
                    vault.adeBackoffStep = 0
                    vault.adeBackoffUntil = 0L
                    vault.adeExpiredError = false
                    vault.lastSyncAdeMs = now

                    if (res.body == oldRawIcs && oldRawIcs.isNotEmpty()) {
                        return Pair(false, null)
                    }

                    cache.writeAdeIcs(res.body)
                    val newEvents = parseIcsEvents(res.body)
                    refreshWidgetFromParsedEvents(context, newEvents)
                    if (oldRawIcs.isNotEmpty()) {
                        val oldEvents = parseIcsEvents(oldRawIcs)
                        notifyAdeChanges(context, oldEvents, newEvents)
                    }
                    Pair(true, null)
                }
            }
            is FetchResult.NotModified -> {
                vault.adeBackoffStep = 0
                vault.adeBackoffUntil = 0L
                vault.adeExpiredError = false
                vault.lastSyncAdeMs = now
                if (!isManual) {
                    refreshWidgetFromIcs(context, cache.readAdeIcs())
                }
                Pair(false, null)
            }
            is FetchResult.AuthOrFeedExpired -> {
                vault.adeExpiredError = true
                Pair(false, "Lien ADE expiré (${res.statusCode}). Rafraîchis ta configuration en 1 clic.")
            }
            is FetchResult.RateLimitedOrServerError -> {
                val nextStep = (vault.adeBackoffStep + 1).coerceAtMost(4)
                val waitHours = 1L shl (nextStep - 1) // 1h, 2h, 4h, 8h
                vault.adeBackoffStep = nextStep
                vault.adeBackoffUntil = now + waitHours * ONE_HOUR_MS
                Pair(false, "Serveur ADE indisponible (${res.statusCode}). Nouvel essai automatique différé.")
            }
            is FetchResult.NetworkError -> Pair(false, res.message)
        }
    }

    private fun syncTomussRss(
        context: Context,
        vault: SecureVault,
        cache: LocalCacheStore,
        isManual: Boolean
    ): Pair<Boolean, String?> {
        val url = vault.tomussRssUrl ?: return Pair(false, null)
        val now = System.currentTimeMillis()
        if (!isManual && now < vault.tomussBackoffUntil) {
            return Pair(false, null)
        }

        val oldRss = cache.readTomussRss()
        val hasCachedRss = oldRss.isNotBlank()
        val etag = if (hasCachedRss) vault.tomussEtag else null
        val lastMod = if (hasCachedRss) vault.tomussLastModified else null

        return when (val res = Lyon1HttpClient.fetchLyon1Feed(url, etag, lastMod)) {
            is FetchResult.Success -> {
                vault.tomussEtag = res.etag
                vault.tomussLastModified = res.lastModified
                vault.tomussBackoffStep = 0
                vault.tomussBackoffUntil = 0L
                vault.tomussExpiredError = false
                vault.lastSyncTomussMs = now

                if (hasCachedRss && res.body == oldRss) {
                    return Pair(false, null)
                }

                val oldIds = cache.readTomussRssKnownIds()
                val items = extractRssItemsSafely(res.body)
                val newIds = items.map { it.key }.toSet()

                cache.writeTomussRss(res.body)
                if (newIds.isNotEmpty()) {
                    cache.writeTomussRssKnownIds(newIds)
                }

                if (oldIds.isNotEmpty()) {
                    val added = items.filter { !oldIds.contains(it.key) }
                    if (added.isNotEmpty()) {
                        val (alertMode, detailMode) = readNotesNotifPreferences(cache)
                        val channel = when (alertMode) {
                            "silent" -> NotificationHelper.CHANNEL_NOTES_SILENT
                            "normal" -> NotificationHelper.CHANNEL_NOTES_NORMAL
                            else -> NotificationHelper.CHANNEL_NOTES_HIGH
                        }
                        val preview = if (detailMode == "discrete") {
                            if (added.size == 1) {
                                "Nouvelle note disponible sur Tomuss"
                            } else {
                                "${added.size} nouvelles notes disponibles sur Tomuss"
                            }
                        } else {
                            if (added.size == 1) {
                                added.first().title
                            } else {
                                "${added.size} nouvelles notes publiées sur Tomuss"
                            }
                        }
                        NotificationHelper.notify(
                            context,
                            channel,
                            2001,
                            "Nouvelle note Tomuss",
                            preview
                        )
                    }
                }
                Pair(true, null)
            }
            is FetchResult.NotModified -> {
                vault.tomussBackoffStep = 0
                vault.tomussBackoffUntil = 0L
                vault.tomussExpiredError = false
                vault.lastSyncTomussMs = now
                Pair(false, null)
            }
            is FetchResult.AuthOrFeedExpired -> {
                vault.tomussExpiredError = true
                Pair(false, "Lien RSS Tomuss expiré (${res.statusCode}). Rafraîchis ta configuration en 1 clic.")
            }
            is FetchResult.RateLimitedOrServerError -> {
                val nextStep = (vault.tomussBackoffStep + 1).coerceAtMost(4)
                val waitHours = 1L shl (nextStep - 1)
                vault.tomussBackoffStep = nextStep
                vault.tomussBackoffUntil = now + waitHours * ONE_HOUR_MS
                Pair(false, "Serveur Tomuss indisponible (${res.statusCode}).")
            }
            is FetchResult.NetworkError -> Pair(false, res.message)
        }
    }

    private fun syncMail(
        context: Context,
        vault: SecureVault,
        isManual: Boolean
    ): Pair<Boolean, String?> {
        if (!vault.mailEnabled) return Pair(false, null)
        val now = System.currentTimeMillis()
        if (!isManual && now < vault.mailBackoffUntil) {
            return Pair(false, null)
        }

        val outcome = ImapMailClient.fetchInboxAndDiff(context)
        if (outcome.ok) {
            if (outcome.newMessages.isNotEmpty()) {
                val latest = outcome.newMessages.first()
                val title = if (outcome.newMessages.size == 1) {
                    "Nouveau mail · ${latest.from}"
                } else {
                    "${outcome.newMessages.size} nouveaux mails Lyon 1"
                }
                NotificationHelper.notify(
                    context,
                    NotificationHelper.CHANNEL_MAIL,
                    3001,
                    title,
                    latest.subject
                )
            }
            return Pair(true, null)
        }

        if (outcome.isServerOrRateError) {
            val nextStep = (vault.mailBackoffStep + 1).coerceAtMost(4)
            val waitHours = 1L shl (nextStep - 1)
            vault.mailBackoffStep = nextStep
            vault.mailBackoffUntil = now + waitHours * ONE_HOUR_MS
        }
        return Pair(false, outcome.error)
    }

    private fun notifyAdeChanges(
        context: Context,
        oldEvents: List<SimpleIcsEvent>,
        newEvents: List<SimpleIcsEvent>
    ) {
        if (oldEvents.isEmpty() || newEvents.isEmpty()) return
        val now = System.currentTimeMillis()
        val horizon = now + 7L * 24L * ONE_HOUR_MS

        val oldFuture = oldEvents.filter { it.endMs >= now && it.startMs <= horizon }.associateBy { it.uid }
        val newFuture = newEvents.filter { it.endMs >= now && it.startMs <= horizon }.associateBy { it.uid }

        val changes = mutableListOf<String>()
        for ((uid, newEv) in newFuture) {
            val oldEv = oldFuture[uid] ?: continue
            if (oldEv.location != newEv.location && newEv.location.isNotBlank()) {
                changes.add("${newEv.summary} : salle ${newEv.location}")
            } else if (oldEv.startMs != newEv.startMs) {
                val tf = SimpleDateFormat("dd/MM HH:mm", Locale.FRANCE)
                changes.add("${newEv.summary} déplacé à ${tf.format(Date(newEv.startMs))}")
            }
        }
        for ((uid, oldEv) in oldFuture) {
            if (!newFuture.containsKey(uid)) {
                changes.add("Cours annulé/retiré : ${oldEv.summary}")
            }
        }

        if (changes.isNotEmpty()) {
            val body = if (changes.size == 1) {
                changes.first()
            } else {
                "${changes.size} changements détectés : ${changes.first()}"
            }
            NotificationHelper.notify(
                context,
                NotificationHelper.CHANNEL_AGENDA,
                1001,
                "Modification d'emploi du temps",
                body
            )
        }
    }

    fun refreshWidgetFromIcs(context: Context, rawIcs: String) {
        if (rawIcs.isBlank()) return
        refreshWidgetFromParsedEvents(context, parseIcsEvents(rawIcs))
    }

    private fun refreshWidgetFromParsedEvents(context: Context, events: List<SimpleIcsEvent>) {
        if (events.isEmpty()) return
        val now = System.currentTimeMillis()
        val live = events.firstOrNull { it.startMs <= now && it.endMs >= now }
        val next = live ?: events.firstOrNull { it.startMs > now }

        if (next == null) {
            NextCourseWidgetProvider.updateWidget(
                context,
                "EMPLOI DU TEMPS",
                "Aucun cours à venir",
                "Profite de ton temps libre"
            )
            return
        }

        val timeFmt = SimpleDateFormat("HH:mm", Locale.FRANCE)
        val dayFmt = SimpleDateFormat("EEE d MMM", Locale.FRANCE)
        val status = if (live != null) {
            "EN COURS · ${timeFmt.format(Date(next.startMs))}–${timeFmt.format(Date(next.endMs))}"
        } else {
            "PROCHAIN COURS · ${dayFmt.format(Date(next.startMs)).uppercase(Locale.FRANCE)}"
        }
        val room = next.location.ifBlank { "Salle non définie" }
        val teacherPart = if (next.teacher.isNotBlank()) " · ${next.teacher}" else ""
        val meta = "${timeFmt.format(Date(next.startMs))}–${timeFmt.format(Date(next.endMs))} · $room$teacherPart"
        NextCourseWidgetProvider.updateWidget(context, status, next.summary, meta)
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

    fun extractRssItemsSafely(xml: String): List<RssItemBrief> {
        if (xml.isBlank()) return emptyList()
        return try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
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
            list
        } catch (_: Exception) {
            emptyList()
        }
    }
}
