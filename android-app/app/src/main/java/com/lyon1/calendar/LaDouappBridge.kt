package com.lyon1.calendar

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.webkit.WebView
import androidx.core.content.FileProvider
import com.lyon1.calendar.mail.ImapMailClient
import com.lyon1.calendar.net.AdeGwtExtractor
import com.lyon1.calendar.net.FetchResult
import com.lyon1.calendar.net.Lyon1HttpClient
import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.sync.LaDouappSyncWorker
import com.lyon1.calendar.sync.NotificationHelper
import com.lyon1.calendar.sync.SyncEngine
import com.lyon1.calendar.sync.NotificationJournal
import com.lyon1.calendar.widget.NextCourseWidgetProvider
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Dispatches Android messages from the local embedded SvelteKit UI.
 * All secrets (ADE URL token, Tomuss RSS token, Mail password) stay inside native SecureVault.
 */
class LaDouappBridge(
    private val activity: MainActivity,
    private val webView: WebView
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val vault = SecureVault(activity)
    private val cache = LocalCacheStore(activity)
    private val mailDisconnectGeneration = AtomicLong()
    private val prewarmedStartup = AtomicReference<CompletableDeferred<String>?>(null)
    private val prewarmedSecondary = AtomicReference<CompletableDeferred<String>?>(null)

    fun prewarmStartupBootstrap() {
        val startupDeferred = CompletableDeferred<String>()
        val secondaryDeferred = CompletableDeferred<String>()
        prewarmedStartup.set(startupDeferred)
        prewarmedSecondary.set(secondaryDeferred)
        scope.launch {
            val startupJson = runCatching { buildBootstrapJson("startup").toString() }
                .getOrElse { buildBootstrapJson(null).toString() }
            startupDeferred.complete(startupJson)
            if (prewarmedSecondary.get() === secondaryDeferred) {
                val secondaryJson = runCatching { buildBootstrapJson("secondary").toString() }
                    .getOrElse { buildBootstrapJson(null).toString() }
                secondaryDeferred.complete(secondaryJson)
            } else {
                secondaryDeferred.cancel()
            }
        }
    }

    private fun invalidatePrewarm() {
        prewarmedStartup.getAndSet(null)?.cancel()
        prewarmedSecondary.getAndSet(null)?.cancel()
    }

    fun getBootstrapState(): String = buildBootstrapJson(targetService = null).toString()

    fun onWebMessage(raw: String) {
        if (raw.length > 12 * 1024 * 1024) return
        val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val args = message.optJSONArray("args") ?: return
        val reqId = args.optString(0)
        fun text(i: Int, max: Int): String =
            (args.opt(i) as? String)?.takeIf { it.length <= max } ?: throw IllegalArgumentException()
        try {
            when (message.optString("method")) {
                "requestBootstrapState" -> {
                    val id = text(0, 100)
                    val scopeName = (args.opt(1) as? String)?.takeIf { it.length <= 20 }.orEmpty()
                    scope.launch {
                        val payload = when (scopeName) {
                            "startup" -> {
                                val cached = prewarmedStartup.getAndSet(null)
                                runCatching { cached?.await() }.getOrNull()
                                    ?: buildBootstrapJson("startup").toString()
                            }
                            "secondary" -> {
                                val cached = prewarmedSecondary.getAndSet(null)
                                runCatching { cached?.await() }.getOrNull()
                                    ?: buildBootstrapJson("secondary").toString()
                            }
                            else -> {
                                invalidatePrewarm()
                                getBootstrapState()
                            }
                        }
                        resolveCallback(id, payload)
                    }
                }
                "startCasSetup" -> startCasSetup(text(0, 100), args.getBoolean(1))
                "saveManualConfig" -> saveManualConfig(text(0, 100), text(1, 4096), text(2, 4096))
                "syncAll" -> syncAll(text(0, 100), args.getBoolean(1))
                "syncService" -> syncService(text(0, 100), text(1, 10))
                "selectAdeCandidate" -> selectAdeCandidate(text(0, 100), text(1, 120), text(2, 6), text(3, 200))
                "configureMail" -> configureMail(text(0, 100), text(1, 253), args.getInt(2), text(3, 128), text(4, 256))
                "disconnectMail" -> disconnectMail(text(0, 100))
                "sendMail" -> sendMail(text(0, 100), text(1, 2048), text(2, 998), text(3, 100_000), text(4, 254))
                "fetchSentMails" -> fetchSentMails(text(0, 100))
                "fetchOlderMails" -> fetchOlderMails(text(0, 100), args.getLong(1))
                "markMailsAsRead" -> markMailsAsRead(text(0, 8192))
                "fetchTeacherSchedule" -> fetchTeacherSchedule(text(0, 100), text(1, 200), text(2, 120))
                "triggerHaptic" -> triggerHaptic(text(0, 40))
                "updateSyncSettings" -> updateSyncSettings(args.getInt(0), args.getBoolean(1))
                "sendTestNotification" -> sendTestNotification(text(0, 100))
                "logoutAll" -> logoutAll(text(0, 100))
                "saveUiPrefs" -> saveUiPrefs(text(0, 512 * 1024))
                "saveNotesState" -> saveNotesState(text(0, 4 * 1024 * 1024))
                "saveLocalAdeIcs" -> saveLocalAdeIcs(text(0, 10 * 1024 * 1024))
                "requestNotificationPermission" -> requestNotificationPermission()
                "checkGithubUpdate" -> checkGithubUpdate(text(0, 100), args.getBoolean(1))
                "openExternalReleaseUrl" -> openExternalReleaseUrl(text(0, 2048))
                "downloadAndInstallApk" -> downloadAndInstallApk(text(0, 100), text(1, 2048))
            }
        } catch (_: Exception) {
            if (reqId.matches(Regex("req_[A-Za-z0-9_]{1,90}"))) {
                resolveCallback(reqId, errorJson("Requête Android invalide."))
            }
        }
    }

    private fun buildBootstrapJson(targetService: String?): JSONObject {
        val includeAde = targetService == null || targetService == "ade" || targetService == "startup"
        val includeTomuss = targetService == null || targetService == "tomuss" || targetService == "secondary"
        val includeMail = targetService == null || targetService == "mail" || targetService == "secondary"
        val includeUiPrefs = targetService == null || targetService == "startup"
        return try {
            JSONObject().apply {
                put("isAndroidNative", true)
                put("appVersion", BuildConfig.VERSION_NAME)
                put("setupComplete", vault.isSetupComplete())
                put("authMode", vault.authMode)
                put("hasAdeUrl", !vault.adeIcalUrl.isNullOrBlank())
                put("hasTomussRssUrl", !vault.tomussRssUrl.isNullOrBlank())
                put("adeExpired", vault.adeExpiredError)
                put("tomussExpired", vault.tomussExpiredError)
                put("lastSyncAdeMs", vault.lastSyncAdeMs)
                put("lastSyncTomussMs", vault.lastSyncTomussMs)
                put("lastSyncMailMs", vault.lastSyncMailMs)
                put("mailEnabled", vault.mailEnabled)
                put("mailHost", vault.mailHost)
                put("mailPort", vault.mailPort)
                put("mailUsername", vault.mailUsername ?: "")
                put("mailFromAddress", vault.mailFromAddress ?: "")
                put("notificationsGranted", NotificationHelper.hasNotificationPermission(activity))
                put("syncIntervalMinutes", vault.syncIntervalMinutes)
                put("quietHoursEnabled", vault.quietHoursEnabled)
                put("studentGroup", vault.studentGroup)
                put("studentFormation", vault.studentFormation)
                put("lastAdeDiagnostic", vault.lastAdeDiagnostic)
                put("adeCandidatesJson", vault.adeCandidatesJson)
                put("adeSelectedResourceId", vault.adeSelectedResourceId)
                put("adeIcs", if (includeAde) cache.readAdeIcs() else "")
                put("tomussHtml", if (includeTomuss) cache.readTomussHtml() else "")
                put("tomussRss", if (includeTomuss) cache.readTomussRss() else "")
                put("mailsJson", if (includeMail) cache.readMailsJson() else "[]")
                put("sentMailsJson", if (includeMail) cache.readSentMailsJson() else "[]")
                put("uiPrefsJson", if (includeUiPrefs) cache.readUiPrefsJson() else "{}")
                put("notesStateJson", if (includeTomuss) cache.readNotesStateJson() else "{}")
            }
        } catch (_: Exception) {
            JSONObject().apply {
                put("isAndroidNative", true)
                put("appVersion", BuildConfig.VERSION_NAME)
                put("setupComplete", false)
                put("authMode", "")
                put("hasAdeUrl", false)
                put("hasTomussRssUrl", false)
                put("adeExpired", false)
                put("tomussExpired", false)
                put("lastSyncAdeMs", 0L)
                put("lastSyncTomussMs", 0L)
                put("lastSyncMailMs", 0L)
                put("mailEnabled", false)
                put("mailHost", SecureVault.DEFAULT_MAIL_HOST)
                put("mailPort", SecureVault.DEFAULT_MAIL_PORT)
                put("mailUsername", "")
                put("studentGroup", "")
                put("studentFormation", "")
                put("lastAdeDiagnostic", "")
                put("adeCandidatesJson", "[]")
                put("adeSelectedResourceId", "")
                put("adeIcs", "")
                put("tomussHtml", "")
                put("tomussRss", "")
                put("mailsJson", "[]")
                put("uiPrefsJson", "{}")
                put("notesStateJson", "{}")
            }
        }
    }

    fun startCasSetup(reqId: String, enableMail: Boolean) {
        invalidatePrewarm()
        activity.runOnUiThread {
            activity.launchCasSetup(enableMail) { resultJson ->
                resolveCallback(reqId, resultJson)
            }
        }
    }

    fun saveManualConfig(reqId: String, rawAdeUrl: String, rawTomussRssUrl: String) {
        invalidatePrewarm()
        scope.launch {
            val adeUrl = DomainPolicy.normalizeCalendarUrl(rawAdeUrl)
            val tomussUrl = rawTomussRssUrl.trim()

            if (adeUrl.isBlank() && tomussUrl.isBlank()) {
                resolveCallback(reqId, errorJson("Renseigne au moins un lien ADE ou Tomuss."))
                return@launch
            }
            if (adeUrl.isNotBlank() && !DomainPolicy.isAllowedLyon1Url(adeUrl)) {
                resolveCallback(
                    reqId,
                    errorJson("Le lien ADE doit être en HTTPS sur un domaine *.univ-lyon1.fr.")
                )
                return@launch
            }
            if (tomussUrl.isNotBlank() && !DomainPolicy.isAllowedLyon1Url(tomussUrl)) {
                resolveCallback(
                    reqId,
                    errorJson("Le lien RSS Tomuss doit être en HTTPS sur *.univ-lyon1.fr.")
                )
                return@launch
            }

            SyncEngine.exclusive {
                vault.authMode = "manual"
                val journal = NotificationJournal(cache)
                if (adeUrl.isNotBlank()) {
                    if (vault.adeIcalUrl != adeUrl) journal.rebase(activity, "ade", adeUrl)
                    vault.adeIcalUrl = adeUrl
                    vault.adeExpiredError = false
                    vault.adeEtag = null
                    vault.adeLastModified = null
                    vault.adeBackoffUntil = 0L
                    vault.lastAdeDiagnostic = ""
                }
                if (tomussUrl.isNotBlank()) {
                    if (vault.tomussRssUrl != tomussUrl) journal.rebase(activity, "tomuss", tomussUrl)
                    vault.tomussRssUrl = tomussUrl
                    vault.tomussExpiredError = false
                    vault.tomussEtag = null
                    vault.tomussLastModified = null
                    vault.tomussBackoffUntil = 0L
                }
            }
            LaDouappSyncWorker.schedule(activity)

            val summary = SyncEngine.syncAll(activity, isManual = true)
            val payload = JSONObject(summary.toJson()).apply {
                put("ok", true)
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun syncAll(reqId: String, force: Boolean) {
        invalidatePrewarm()
        scope.launch {
            val summary = SyncEngine.syncAll(activity, isManual = force)
            val payload = JSONObject(summary.toJson()).apply {
                put("ok", true)
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun syncService(reqId: String, service: String) {
        invalidatePrewarm()
        scope.launch {
            val safeService = when (service) {
                "ade", "tomuss", "mail" -> service
                else -> null
            }
            val summary = SyncEngine.syncAll(activity, isManual = true, targetService = safeService)
            val payload = JSONObject(summary.toJson()).apply {
                put("ok", true)
                put("bootstrap", buildBootstrapJson(safeService))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun selectAdeCandidate(reqId: String, resourceId: String, projectId: String, groupName: String) {
        scope.launch {
            val cleanRes = resourceId.trim()
            val cleanProj = projectId.trim().ifEmpty { "1" }
            val cleanName = groupName.trim()
            if (!Regex("^\\d{2,7}(?:,\\d{2,7})*$").matches(cleanRes) ||
                !Regex("^\\d{1,6}$").matches(cleanProj)
            ) {
                resolveCallback(reqId, errorJson("Identifiant de groupe ADE invalide."))
                return@launch
            }

            val url = AdeGwtExtractor.buildAdeIcsUrl(cleanRes, cleanProj)
            SyncEngine.exclusive {
                when (val res = Lyon1HttpClient.fetchLyon1Feed(url)) {
                    is FetchResult.Success -> {
                        if (!SyncEngine.isCalendar(res.body)) {
                            resolveCallback(reqId, errorJson("Ce groupe ADE n'a pas renvoyé un calendrier valide."))
                            return@exclusive
                        }
                        if (!cache.writeAdeIcs(res.body)) {
                            resolveCallback(reqId, errorJson("Impossible d’enregistrer le calendrier ADE."))
                            return@exclusive
                        }
                        if (vault.adeIcalUrl != url) NotificationJournal(cache).clear(activity, "ade")
                        NextCourseWidgetProvider.publish(activity, SyncEngine.parseIcsEvents(res.body))
                        vault.adeBackoffUntil = 0L
                        vault.adeIcalUrl = url
                        vault.adeSelectedResourceId = cleanRes
                        if (cleanName.isNotEmpty()) {
                            vault.studentGroup = cleanName
                        }
                        vault.adeEtag = res.etag
                        vault.adeLastModified = res.lastModified
                        vault.adeExpiredError = false
                        vault.lastSyncAdeMs = System.currentTimeMillis()
                        vault.lastAdeDiagnostic = ""

                        val payload = JSONObject().apply {
                            put("ok", true)
                            put("bootstrap", buildBootstrapJson("ade"))
                        }
                        resolveCallback(reqId, payload.toString())
                    }
                    is FetchResult.NetworkError -> resolveCallback(reqId, errorJson(res.message))
                    else -> resolveCallback(reqId, errorJson("Impossible de charger l'emploi du temps de ce groupe."))
                }
            }
        }
    }

    fun configureMail(reqId: String, host: String, port: Int, username: String, password: String) {
        val generation = mailDisconnectGeneration.get()
        scope.launch {
            val outcome = SyncEngine.exclusive {
                if (generation != mailDisconnectGeneration.get()) return@exclusive null
                ImapMailClient.testAndSaveCredentials(activity, host, port, username, password)
            }
            if (outcome == null) {
                resolveCallback(reqId, errorJson("Configuration de la messagerie annulée."))
                return@launch
            }
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                if (outcome.error != null) put("error", outcome.error)
                if (outcome.ok) {
                    put("bootstrap", buildBootstrapJson("mail"))
                }
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun disconnectMail(reqId: String) {
        mailDisconnectGeneration.incrementAndGet()
        scope.launch {
            val removed = SyncEngine.exclusive {
                NotificationJournal(cache).clear(activity, "mail")
                vault.clearMailOnly()
            }
            if (!removed) {
                resolveCallback(reqId, errorJson("Impossible de confirmer la suppression des identifiants mail. Réessaie."))
                return@launch
            }
            val payload = JSONObject().apply {
                put("ok", true)
                put("bootstrap", buildBootstrapJson("mail"))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun sendMail(reqId: String, to: String, subject: String, body: String, fromAddress: String) {
        scope.launch {
            val outcome = SyncEngine.exclusive {
                ImapMailClient.sendMail(
                    context = activity,
                    toRaw = to,
                    subject = subject,
                    body = body,
                    customFrom = fromAddress.takeIf { it.isNotBlank() }
                )
            }
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                if (outcome.error != null) put("error", outcome.error)
                if (outcome.fromAddress != null) put("fromAddress", outcome.fromAddress)
                if (outcome.ok) put("sentMailsJson", cache.readSentMailsJson())
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun fetchSentMails(reqId: String) {
        scope.launch {
            val outcome = SyncEngine.exclusive { ImapMailClient.fetchSentFolder(activity) }
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                put("sentMailsJson", outcome.messagesJson)
                if (outcome.error != null) put("error", outcome.error)
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun fetchOlderMails(reqId: String, oldestUid: Long) {
        scope.launch {
            val outcome = SyncEngine.exclusive { ImapMailClient.fetchOlderInboxMessages(activity, oldestUid) }
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                put("mailsJson", outcome.messagesJson)
                put("hasMore", outcome.hasMore)
                if (outcome.error != null) put("error", outcome.error)
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun markMailsAsRead(uidsJson: String) {
        scope.launch {
            val uids = mutableListOf<Long>()
            try {
                val arr = JSONArray(uidsJson)
                for (i in 0 until arr.length()) {
                    val v = arr.optLong(i, -1L)
                    if (v > 0L) uids.add(v)
                }
            } catch (_: Exception) {
            }
            if (uids.isNotEmpty()) {
                SyncEngine.exclusive { ImapMailClient.markMessagesAsRead(activity, uids.take(200)) }
            }
        }
    }

    fun fetchTeacherSchedule(reqId: String, teacherName: String, explicitResourceId: String) {
        scope.launch {
            val outcome = AdeGwtExtractor.discoverTeacherSchedule(
                teacherName = teacherName,
                readCredentials = vault::readMailCredentials,
                directResourceId = explicitResourceId.takeIf { it.isNotBlank() },
                projectId = "1"
            )
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                put("source", outcome.source)
                if (outcome.resourceId != null) put("resourceId", outcome.resourceId)
                if (outcome.projectId != null) put("projectId", outcome.projectId)
                if (outcome.icsContent != null) put("icsContent", outcome.icsContent)
                if (outcome.hint != null) put("hint", outcome.hint)
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun triggerHaptic(kind: String) {
        activity.runOnUiThread {
            try {
                val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val vm = activity.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                    vm?.defaultVibrator
                } else {
                    @Suppress("DEPRECATION")
                    activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                }
                if (vibrator?.hasVibrator() == true) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        val effect = when (kind) {
                            "medium" -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                            "selection" -> VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                            else -> VibrationEffect.createOneShot(11L, 95)
                        }
                        vibrator.vibrate(effect)
                        return@runOnUiThread
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val ms = when (kind) {
                            "medium" -> 18L
                            "selection" -> 8L
                            else -> 11L
                        }
                        val amp = when (kind) {
                            "medium" -> 165
                            "selection" -> 75
                            else -> 105
                        }
                        vibrator.vibrate(VibrationEffect.createOneShot(ms, amp))
                        return@runOnUiThread
                    } else {
                        @Suppress("DEPRECATION")
                        vibrator.vibrate(if (kind == "medium") 18L else 10L)
                        return@runOnUiThread
                    }
                }
                val constant = when (kind) {
                    "medium" -> HapticFeedbackConstants.CONTEXT_CLICK
                    "selection" -> HapticFeedbackConstants.CLOCK_TICK
                    else -> HapticFeedbackConstants.KEYBOARD_TAP
                }
                @Suppress("DEPRECATION")
                webView.performHapticFeedback(
                    constant,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                )
            } catch (_: Exception) {
            }
        }
    }

    fun updateSyncSettings(intervalMinutes: Int, quietHoursEnabled: Boolean) {
        vault.syncIntervalMinutes = intervalMinutes.coerceIn(15, 120)
        vault.quietHoursEnabled = quietHoursEnabled
        LaDouappSyncWorker.schedule(activity, forceUpdate = true)
    }

    fun sendTestNotification(reqId: String) {
        scope.launch {
            if (!NotificationHelper.hasNotificationPermission(activity)) {
                activity.runOnUiThread {
                    activity.requestPostNotificationsIfNeeded(userInitiated = true)
                }
                resolveCallback(
                    reqId,
                    JSONObject()
                        .put("ok", false)
                        .put("error", "Autorise d'abord les notifications dans la fenêtre Android puis réessaie.")
                        .toString()
                )
                return@launch
            }
            val sent = NotificationHelper.sendTestNotification(activity)
            resolveCallback(
                reqId,
                JSONObject()
                    .put("ok", sent)
                    .put("notificationsGranted", true)
                    .toString()
            )
        }
    }

    fun logoutAll(reqId: String) {
        invalidatePrewarm()
        mailDisconnectGeneration.incrementAndGet()
        scope.launch {
            val removed = SyncEngine.exclusive {
                val journal = NotificationJournal(cache)
                listOf("ade", "tomuss", "mail").forEach { journal.clear(activity, it) }
                val cleared = vault.clearAll()
                NextCourseWidgetProvider.publish(activity, emptyList())
                cleared
            }
            if (!removed) {
                resolveCallback(reqId, errorJson("Impossible de confirmer la suppression des données locales. Réessaie."))
                return@launch
            }
            val payload = JSONObject().apply {
                put("ok", true)
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    fun saveUiPrefs(json: String) {
        prewarmedStartup.getAndSet(null)?.cancel()
        scope.launch { cache.writeUiPrefsJson(json) }
    }

    fun saveNotesState(json: String) {
        prewarmedSecondary.getAndSet(null)?.cancel()
        scope.launch { cache.writeNotesStateJson(json) }
    }

    fun saveLocalAdeIcs(rawIcs: String) {
        prewarmedStartup.getAndSet(null)?.cancel()
        if (!SyncEngine.isCalendar(rawIcs)) return
        scope.launch {
            SyncEngine.exclusive {
                if (cache.writeAdeIcs(rawIcs)) {
                    vault.adeEtag = null
                    vault.adeLastModified = null
                    NextCourseWidgetProvider.publish(activity, SyncEngine.parseIcsEvents(rawIcs))
                }
            }
        }
    }

    fun requestNotificationPermission() {
        activity.runOnUiThread {
            activity.requestPostNotificationsIfNeeded(userInitiated = true)
        }
    }

    fun checkGithubUpdate(reqId: String, force: Boolean) {
        scope.launch {
            val now = System.currentTimeMillis()
            val dayMs = 24L * 3_600_000L
            if (!force && vault.lastUpdateCheckMs > 0L && (now - vault.lastUpdateCheckMs) < dayMs) {
                resolveCallback(
                    reqId,
                    JSONObject().apply {
                        put("status", "throttled")
                        put("message", "Vérification déjà effectuée dans les dernières 24h.")
                    }.toString()
                )
                return@launch
            }

            when (val res = Lyon1HttpClient.fetchGithubReleaseJson()) {
                is FetchResult.Success -> {
                    vault.lastUpdateCheckMs = now
                    try {
                        val trimmed = res.body.trim()
                        val rel: JSONObject? = if (trimmed.startsWith("[")) {
                            val arr = JSONArray(trimmed)
                            if (arr.length() > 0) arr.optJSONObject(0) else null
                        } else {
                            JSONObject(trimmed)
                        }
                        if (rel == null) {
                            resolveCallback(
                                reqId,
                                JSONObject().apply {
                                    put("status", "up-to-date")
                                    put("message", "Douapp v${BuildConfig.VERSION_NAME} est à jour (aucune release publiée).")
                                    put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                                }.toString()
                            )
                            return@launch
                        }
                        val tag = rel.optString("tag_name", "").removePrefix("v").removePrefix("V")
                        val htmlUrl = rel.optString("html_url", "${DomainPolicy.GITHUB_RELEASES_PREFIX}latest")
                        val releaseNotes = rel.optString("body", "").take(240)
                        var apkUrl = ""
                        val assets = rel.optJSONArray("assets")
                        if (assets != null) {
                            for (i in 0 until assets.length()) {
                                val a = assets.optJSONObject(i) ?: continue
                                val name = a.optString("name", "")
                                if (name.endsWith(".apk", ignoreCase = true)) {
                                    apkUrl = a.optString("browser_download_url", "")
                                    break
                                }
                            }
                        }
                        if (apkUrl.isBlank()) {
                            apkUrl = htmlUrl.ifBlank { "${DomainPolicy.GITHUB_RELEASES_PREFIX}latest" }
                        }
                        resolveCallback(
                            reqId,
                            JSONObject().apply {
                                put("status", "ok")
                                put("latestTag", tag)
                                put("downloadUrl", apkUrl)
                                put("htmlUrl", htmlUrl)
                                if (releaseNotes.isNotBlank()) put("releaseNotes", releaseNotes)
                                put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                            }.toString()
                        )
                    } catch (_: Exception) {
                        resolveCallback(
                            reqId,
                            JSONObject().apply {
                                put("status", "error")
                                put("message", "Réponse GitHub illisible lors de la vérification.")
                                put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                            }.toString()
                        )
                    }
                }
                is FetchResult.AuthOrFeedExpired -> {
                    vault.lastUpdateCheckMs = now
                    if (res.statusCode == 404) {
                        resolveCallback(
                            reqId,
                            JSONObject().apply {
                                put("status", "up-to-date")
                                put("message", "Douapp v${BuildConfig.VERSION_NAME} est à jour (aucune release publiée).")
                                put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                            }.toString()
                        )
                    } else {
                        resolveCallback(
                            reqId,
                            JSONObject().apply {
                                put("status", "error")
                                put("message", "API GitHub temporairement limitée (HTTP ${res.statusCode}). Réessaie plus tard.")
                                put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                            }.toString()
                        )
                    }
                }
                is FetchResult.RateLimitedOrServerError -> {
                    resolveCallback(
                        reqId,
                        JSONObject().apply {
                            put("status", "error")
                            put("message", "API GitHub temporairement indisponible (HTTP ${res.statusCode}).")
                            put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                        }.toString()
                    )
                }
                is FetchResult.NetworkError -> {
                    resolveCallback(
                        reqId,
                        JSONObject().apply {
                            put("status", "error")
                            put("message", res.message)
                            put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                        }.toString()
                    )
                }
                else -> {
                    resolveCallback(
                        reqId,
                        JSONObject().apply {
                            put("status", "error")
                            put("message", "Impossible de vérifier les mises à jour pour le moment.")
                            put("releasesUrl", DomainPolicy.GITHUB_RELEASES_PAGE)
                        }.toString()
                    )
                }
            }
        }
    }

    fun openExternalReleaseUrl(url: String) {
        if (!DomainPolicy.isAllowedGithubReleaseDownloadUrl(url)) {
            SafeLog.w("Blocked external URL outside GitHub releases")
            return
        }
        activity.runOnUiThread {
            try {
                activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
            }
        }
    }

    @Volatile
    private var lastDownloadedApkUrl: String? = null

    fun downloadAndInstallApk(reqId: String, apkUrl: String) {
        scope.launch {
            if (!DomainPolicy.isAllowedGithubReleaseDownloadUrl(apkUrl)) {
                resolveCallback(reqId, errorJson("URL de mise à jour refusée."))
                return@launch
            }
            if (!apkUrl.endsWith(".apk", ignoreCase = true)) {
                openExternalReleaseUrl(apkUrl)
                resolveCallback(
                    reqId,
                    JSONObject().put("ok", true).put("status", "opened_browser").toString()
                )
                return@launch
            }

            try {
                val updatesDir = File(activity.cacheDir, "updates").apply { mkdirs() }
                val apkFile = File(updatesDir, "LaDouapp-update.apk")

                // Reuse already downloaded APK if user just came back from enabling install permission
                val alreadyReady = lastDownloadedApkUrl == apkUrl &&
                    apkFile.exists() &&
                    apkFile.length() > 500_000L

                if (!alreadyReady) {
                    emitUpdateProgress(2)
                    val dlClient = OkHttpClient.Builder()
                        .dns(DomainPolicy.publicDns)
                        .callTimeout(90, TimeUnit.SECONDS)
                        .connectTimeout(15, TimeUnit.SECONDS)
                        .readTimeout(60, TimeUnit.SECONDS)
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .build()

                    var currentUrl = apkUrl
                    var downloaded = false
                    for (hop in 0..5) {
                        val req = Request.Builder()
                            .url(currentUrl)
                            .header("User-Agent", DomainPolicy.USER_AGENT)
                            .header("Accept", "application/octet-stream, */*")
                            .get()
                            .build()
                        var nextRedirect: String? = null
                        dlClient.newCall(req).execute().use { resp ->
                            if (resp.code in 300..399) {
                                val loc = resp.header("Location")
                                val resolved = if (!loc.isNullOrBlank()) resp.request.url.resolve(loc) else null
                                if (resolved == null ||
                                    resolved.scheme != "https" ||
                                    !DomainPolicy.isAllowedGithubAssetRedirectHost(resolved.host)
                                ) {
                                    throw IllegalStateException("Redirection GitHub invalide.")
                                }
                                nextRedirect = resolved.toString()
                            } else if (resp.isSuccessful) {
                                val body = resp.body ?: throw IllegalStateException("Fichier APK vide.")
                                val totalBytes = body.contentLength()
                                if (totalBytes > MAX_UPDATE_BYTES) throw IllegalStateException("APK trop volumineux.")
                                val tmpFile = File(updatesDir, "LaDouapp-update.apk.part")
                                body.byteStream().use { input ->
                                    FileOutputStream(tmpFile).use { out ->
                                        val buf = ByteArray(16384)
                                        var written = 0L
                                        var lastPct = 2
                                        while (true) {
                                            val n = input.read(buf)
                                            if (n <= 0) break
                                            written += n
                                            if (written > MAX_UPDATE_BYTES) throw IllegalStateException("APK trop volumineux.")
                                            out.write(buf, 0, n)
                                            if (totalBytes > 0L) {
                                                val pct = ((written * 96L) / totalBytes).toInt().coerceIn(3, 98)
                                                if (pct >= lastPct + 2) {
                                                    lastPct = pct
                                                    emitUpdateProgress(pct)
                                                }
                                            }
                                        }
                                        out.flush()
                                    }
                                }
                                if (tmpFile.length() < 300_000L) {
                                    tmpFile.delete()
                                    throw IllegalStateException("Téléchargement APK incomplet.")
                                }
                                // Verify ZIP/APK signature PK\x03\x04
                                val magic = ByteArray(4)
                                tmpFile.inputStream().use { it.read(magic) }
                                if (magic[0] != 0x50.toByte() || magic[1] != 0x4B.toByte()) {
                                    tmpFile.delete()
                                    throw IllegalStateException("Le fichier téléchargé n'est pas un APK valide.")
                                }
                                if (apkFile.exists()) apkFile.delete()
                                if (!tmpFile.renameTo(apkFile)) {
                                    tmpFile.copyTo(apkFile, overwrite = true)
                                    tmpFile.delete()
                                }
                                lastDownloadedApkUrl = apkUrl
                                downloaded = true
                                emitUpdateProgress(100)
                            } else {
                                throw IllegalStateException("Erreur serveur GitHub (HTTP ${resp.code}).")
                            }
                        }
                        if (downloaded) break
                        if (nextRedirect != null) {
                            currentUrl = nextRedirect!!
                        } else {
                            break
                        }
                    }
                    if (!downloaded) {
                        throw IllegalStateException("Impossible de récupérer l'APK.")
                    }
                } else {
                    emitUpdateProgress(100)
                }

                if (!isTrustedUpdate(apkFile)) {
                    apkFile.delete()
                    lastDownloadedApkUrl = null
                    resolveCallback(reqId, errorJson("La signature ou la version de cet APK ne correspond pas à Douapp."))
                    return@launch
                }

                // On Android 8+, check "Install unknown apps" permission for LaDouapp
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                    !activity.packageManager.canRequestPackageInstalls()
                ) {
                    activity.runOnUiThread {
                        try {
                            val permIntent = Intent(
                                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:${activity.packageName}")
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            activity.startActivity(permIntent)
                        } catch (_: Exception) {
                        }
                    }
                    resolveCallback(
                        reqId,
                        JSONObject()
                            .put("ok", true)
                            .put("status", "needs_permission")
                            .put("message", "Active « Autoriser depuis cette source » puis appuie de nouveau sur Installer.")
                            .toString()
                    )
                    return@launch
                }

                val contentUri = FileProvider.getUriForFile(
                    activity,
                    "${activity.packageName}.fileprovider",
                    apkFile
                )
                val installIntent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(contentUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                activity.runOnUiThread {
                    activity.startActivity(installIntent)
                }
                resolveCallback(
                    reqId,
                    JSONObject().put("ok", true).put("status", "installing").toString()
                )
            } catch (e: Exception) {
                SafeLog.w("Direct APK install error: ${e.javaClass.simpleName}")
                // Clean fallback: trigger direct download via system browser
                openExternalReleaseUrl(apkUrl)
                resolveCallback(
                    reqId,
                    JSONObject()
                        .put("ok", false)
                        .put("error", e.message ?: "Téléchargement direct impossible — ouverture dans le navigateur.")
                        .toString()
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun isTrustedUpdate(file: File): Boolean {
        val pm = activity.packageManager
        val modern = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
        val flags = if (modern) android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
            else android.content.pm.PackageManager.GET_SIGNATURES
        val candidate = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: return false
        if (candidate.packageName != activity.packageName) return false
        val current = pm.getPackageInfo(activity.packageName, flags)
        if (!modern) {
            val currentSigners = current.signatures?.toSet().orEmpty()
            return candidate.versionCode > current.versionCode && currentSigners.isNotEmpty() &&
                candidate.signatures?.toSet() == currentSigners
        }
        if (candidate.longVersionCode <= current.longVersionCode) return false
        val existing = current.signingInfo ?: return false
        val incoming = candidate.signingInfo ?: return false
        val currentSigners = existing.apkContentsSigners.toSet()
        if (currentSigners.isEmpty()) return false
        if (currentSigners == incoming.apkContentsSigners.toSet()) return true
        return !existing.hasMultipleSigners() && !incoming.hasMultipleSigners() &&
            currentSigners.all { it in incoming.signingCertificateHistory.orEmpty() }
    }

    private companion object {
        const val MAX_UPDATE_BYTES = 64L * 1024L * 1024L
    }

    private fun emitUpdateProgress(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        activity.runOnUiThread {
            if (!DomainPolicy.isAllowedAssetUrl(webView.url)) return@runOnUiThread
            webView.evaluateJavascript(
                "window.__ladouappUpdateProgress && window.__ladouappUpdateProgress($clamped);",
                null
            )
        }
    }

    private fun resolveCallback(reqId: String, jsonPayload: String) {
        val safeReqId = JSONObject.quote(reqId)
        val safePayload = JSONObject.quote(jsonPayload)
        activity.runOnUiThread {
            if (!DomainPolicy.isAllowedAssetUrl(webView.url)) return@runOnUiThread
            webView.evaluateJavascript(
                "window.__ladouappResolve && window.__ladouappResolve($safeReqId, $safePayload);",
                null
            )
        }
    }

    private fun errorJson(msg: String): String =
        JSONObject().put("ok", false).put("error", msg).toString()
}
