package com.lyon1.calendar

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
import android.webkit.WebView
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
import com.lyon1.calendar.widget.NextCourseWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Typed bridge exposed as window.LaDouappNative to the local embedded SvelteKit UI.
 * All secrets (ADE URL token, Tomuss RSS token, Mail password) stay inside native SecureVault.
 */
class LaDouappBridge(
    private val activity: MainActivity,
    private val webView: WebView
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val vault = SecureVault(activity)
    private val cache = LocalCacheStore(activity)

    @JavascriptInterface
    fun getBootstrapState(): String = buildBootstrapJson(targetService = null).toString()

    private fun buildBootstrapJson(targetService: String?): JSONObject {
        val includeAde = targetService == null || targetService == "ade"
        val includeTomuss = targetService == null || targetService == "tomuss"
        val includeMail = targetService == null || targetService == "mail"
        val includeUiPrefs = targetService == null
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

    @JavascriptInterface
    fun startCasSetup(reqId: String, enableMail: Boolean) {
        activity.runOnUiThread {
            activity.launchCasSetup(enableMail) { resultJson ->
                resolveCallback(reqId, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun saveManualConfig(reqId: String, rawAdeUrl: String, rawTomussRssUrl: String) {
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

            vault.authMode = "manual"
            if (adeUrl.isNotBlank()) {
                vault.adeIcalUrl = adeUrl
                vault.adeExpiredError = false
                vault.adeEtag = null
                vault.adeLastModified = null
                vault.lastAdeDiagnostic = ""
            }
            if (tomussUrl.isNotBlank()) {
                vault.tomussRssUrl = tomussUrl
                vault.tomussExpiredError = false
                vault.tomussEtag = null
                vault.tomussLastModified = null
            }

            val summary = SyncEngine.syncAll(activity, isManual = true)
            val payload = JSONObject(summary.toJson()).apply {
                put("ok", true)
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    @JavascriptInterface
    fun syncAll(reqId: String, force: Boolean) {
        scope.launch {
            val summary = SyncEngine.syncAll(activity, isManual = force)
            val payload = JSONObject(summary.toJson()).apply {
                put("ok", true)
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    @JavascriptInterface
    fun syncService(reqId: String, service: String) {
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

    @JavascriptInterface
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
            when (val res = Lyon1HttpClient.fetchLyon1Feed(url)) {
                is FetchResult.Success -> {
                    if (!res.body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
                        resolveCallback(reqId, errorJson("Ce groupe ADE n'a pas renvoyé un calendrier valide."))
                        return@launch
                    }
                    cache.writeAdeIcs(res.body)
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
                    SyncEngine.refreshWidgetFromIcs(activity, res.body)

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

    @JavascriptInterface
    fun configureMail(reqId: String, host: String, port: Int, username: String, password: String) {
        scope.launch {
            val outcome = ImapMailClient.testAndSaveCredentials(
                context = activity,
                rawHost = host,
                port = port,
                username = username,
                password = password
            )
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

    @JavascriptInterface
    fun disconnectMail(reqId: String) {
        scope.launch {
            vault.clearMailOnly()
            val payload = JSONObject().apply {
                put("ok", true)
                put("bootstrap", buildBootstrapJson("mail"))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    @JavascriptInterface
    fun sendMail(reqId: String, to: String, subject: String, body: String, fromAddress: String) {
        scope.launch {
            val outcome = ImapMailClient.sendMail(
                context = activity,
                toRaw = to,
                subject = subject,
                body = body,
                customFrom = fromAddress.takeIf { it.isNotBlank() }
            )
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                if (outcome.error != null) put("error", outcome.error)
                if (outcome.fromAddress != null) put("fromAddress", outcome.fromAddress)
                if (outcome.ok) put("sentMailsJson", cache.readSentMailsJson())
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    @JavascriptInterface
    fun fetchSentMails(reqId: String) {
        scope.launch {
            val outcome = ImapMailClient.fetchSentFolder(activity)
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                put("sentMailsJson", outcome.messagesJson)
                if (outcome.error != null) put("error", outcome.error)
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    @JavascriptInterface
    fun fetchTeacherSchedule(reqId: String, teacherName: String, explicitResourceId: String) {
        scope.launch {
            val outcome = AdeGwtExtractor.discoverTeacherSchedule(
                teacherName = teacherName,
                username = vault.mailUsername,
                password = vault.mailPassword,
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

    @JavascriptInterface
    fun triggerHaptic(kind: String) {
        activity.runOnUiThread {
            try {
                val constant = when (kind) {
                    "medium" -> HapticFeedbackConstants.CONTEXT_CLICK
                    "selection" -> HapticFeedbackConstants.CLOCK_TICK
                    else -> HapticFeedbackConstants.KEYBOARD_TAP
                }
                @Suppress("DEPRECATION")
                val performed = webView.performHapticFeedback(
                    constant,
                    HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING
                )
                if (!performed || kind == "medium") {
                    val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val vm = activity.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                        vm?.defaultVibrator
                    } else {
                        @Suppress("DEPRECATION")
                        activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                    }
                    if (vibrator?.hasVibrator() == true) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            val effectId = when (kind) {
                                "medium" -> VibrationEffect.EFFECT_CLICK
                                else -> VibrationEffect.EFFECT_TICK
                            }
                            vibrator.vibrate(VibrationEffect.createPredefined(effectId))
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            val ms = if (kind == "medium") 18L else 10L
                            vibrator.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                        } else {
                            @Suppress("DEPRECATION")
                            vibrator.vibrate(if (kind == "medium") 18L else 10L)
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    @JavascriptInterface
    fun updateSyncSettings(intervalMinutes: Int, quietHoursEnabled: Boolean) {
        vault.syncIntervalMinutes = intervalMinutes.coerceIn(15, 120)
        vault.quietHoursEnabled = quietHoursEnabled
        LaDouappSyncWorker.schedule(activity, forceUpdate = true)
    }

    @JavascriptInterface
    fun sendTestNotification(reqId: String) {
        scope.launch {
            if (!NotificationHelper.hasNotificationPermission(activity)) {
                activity.runOnUiThread {
                    activity.requestPostNotificationsIfNeeded()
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

    @JavascriptInterface
    fun logoutAll(reqId: String) {
        scope.launch {
            vault.clearAll()
            val payload = JSONObject().apply {
                put("ok", true)
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    @JavascriptInterface
    fun saveUiPrefs(json: String) {
        cache.writeUiPrefsJson(json)
    }

    @JavascriptInterface
    fun saveNotesState(json: String) {
        cache.writeNotesStateJson(json)
    }

    @JavascriptInterface
    fun saveLocalAdeIcs(rawIcs: String) {
        if (rawIcs.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
            cache.writeAdeIcs(rawIcs)
            SyncEngine.refreshWidgetFromIcs(activity, rawIcs)
        }
    }

    @JavascriptInterface
    fun updateWidgetFromWeb(status: String, title: String, meta: String) {
        NextCourseWidgetProvider.updateWidget(activity, status, title, meta)
    }

    @JavascriptInterface
    fun requestNotificationPermission() {
        activity.runOnUiThread {
            activity.requestPostNotificationsIfNeeded()
        }
    }

    @JavascriptInterface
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
                                    put("message", "LaDouapp v${BuildConfig.VERSION_NAME} est à jour (aucune release publiée).")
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
                                put("message", "LaDouapp v${BuildConfig.VERSION_NAME} est à jour (aucune release publiée).")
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

    @JavascriptInterface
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

    private fun resolveCallback(reqId: String, jsonPayload: String) {
        val safeReqId = JSONObject.quote(reqId)
        val safePayload = JSONObject.quote(jsonPayload)
        activity.runOnUiThread {
            webView.evaluateJavascript(
                "window.__ladouappResolve && window.__ladouappResolve($safeReqId, $safePayload);",
                null
            )
        }
    }

    private fun errorJson(msg: String): String =
        JSONObject().put("ok", false).put("error", msg).toString()
}
