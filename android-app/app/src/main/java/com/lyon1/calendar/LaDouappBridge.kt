package com.lyon1.calendar

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.webkit.JavascriptInterface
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

    private fun isTrustedCall(): Boolean {
        if (!activity.isBridgeOriginTrusted()) {
            SafeLog.w("Blocked bridge call from untrusted WebView origin")
            return false
        }
        return true
    }

    @JavascriptInterface
    fun getBootstrapState(): String {
        if (!isTrustedCall()) return "{}"
        return buildBootstrapJson(targetService = null).toString()
    }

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
        if (!isTrustedCall()) return
        activity.runOnUiThread {
            activity.launchCasSetup(enableMail) { resultJson ->
                resolveCallback(reqId, resultJson)
            }
        }
    }

    @JavascriptInterface
    fun saveManualConfig(reqId: String, rawAdeUrl: String, rawTomussRssUrl: String) {
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
    fun fetchOlderMails(reqId: String, oldestUid: Long) {
        if (!isTrustedCall()) return
        scope.launch {
            val outcome = ImapMailClient.fetchOlderInboxMessages(activity, oldestUid)
            val payload = JSONObject().apply {
                put("ok", outcome.ok)
                put("mailsJson", outcome.messagesJson)
                put("hasMore", outcome.hasMore)
                if (outcome.error != null) put("error", outcome.error)
            }
            resolveCallback(reqId, payload.toString())
        }
    }

    @JavascriptInterface
    fun markMailsAsRead(uidsJson: String) {
        if (!isTrustedCall()) return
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
                ImapMailClient.markMessagesAsRead(activity, uids)
            }
        }
    }

    @JavascriptInterface
    fun fetchTeacherSchedule(reqId: String, teacherName: String, explicitResourceId: String) {
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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

    @JavascriptInterface
    fun updateSyncSettings(intervalMinutes: Int, quietHoursEnabled: Boolean) {
        if (!isTrustedCall()) return
        vault.syncIntervalMinutes = intervalMinutes.coerceIn(15, 120)
        vault.quietHoursEnabled = quietHoursEnabled
        LaDouappSyncWorker.schedule(activity, forceUpdate = true)
    }

    @JavascriptInterface
    fun sendTestNotification(reqId: String) {
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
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
        if (!isTrustedCall()) return
        if (json.length > MAX_UI_PREFS_CHARS) return
        try {
            JSONObject(json)
            cache.writeUiPrefsJson(json)
        } catch (_: Exception) {
        }
    }

    @JavascriptInterface
    fun saveNotesState(json: String) {
        if (!isTrustedCall()) return
        if (json.length > MAX_NOTES_STATE_CHARS) return
        try {
            JSONObject(json)
            cache.writeNotesStateJson(json)
        } catch (_: Exception) {
        }
    }

    @JavascriptInterface
    fun saveLocalAdeIcs(rawIcs: String) {
        if (!isTrustedCall()) return
        if (rawIcs.length > MAX_ICS_CHARS) return
        if (rawIcs.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
            cache.writeAdeIcs(rawIcs)
        }
    }

    @JavascriptInterface
    fun requestNotificationPermission() {
        if (!isTrustedCall()) return
        activity.runOnUiThread {
            activity.requestPostNotificationsIfNeeded()
        }
    }

    @JavascriptInterface
    fun checkGithubUpdate(reqId: String, force: Boolean) {
        if (!isTrustedCall()) return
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

    @JavascriptInterface
    fun openExternalReleaseUrl(url: String) {
        if (!isTrustedCall()) return
        if (!DomainPolicy.isAllowedGithubReleaseDownloadUrl(url)) {
            SafeLog.w("Blocked external URL outside GitHub releases")
            return
        }
        activity.runOnUiThread {
            activity.openInSystemBrowser(url)
        }
    }

    @JavascriptInterface
    fun openExternalBrowserUrl(url: String) {
        if (!isTrustedCall()) return
        if (!DomainPolicy.isSafeExternalBrowserUrl(url)) {
            SafeLog.w("Blocked unsafe external browser URL from bridge")
            return
        }
        activity.runOnUiThread {
            activity.openInSystemBrowser(url)
        }
    }

    @Volatile
    private var lastDownloadedApkUrl: String? = null

    @JavascriptInterface
    fun downloadAndInstallApk(reqId: String, apkUrl: String) {
        if (!isTrustedCall()) return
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
                                val tmpFile = File(updatesDir, "LaDouapp-update.apk.part")
                                try {
                                    body.byteStream().use { input ->
                                        FileOutputStream(tmpFile).use { out ->
                                            val buf = ByteArray(16384)
                                            var written = 0L
                                            var lastPct = 2
                                            while (true) {
                                                val n = input.read(buf)
                                                if (n <= 0) break
                                                written += n
                                                if (written > MAX_APK_BYTES) {
                                                    throw IllegalStateException("Fichier APK trop volumineux.")
                                                }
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
                                } catch (e: Exception) {
                                    tmpFile.delete()
                                    throw e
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
                                // Verify APK packageName matches this application
                                val archiveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    activity.packageManager.getPackageArchiveInfo(
                                        tmpFile.absolutePath,
                                        PackageManager.PackageInfoFlags.of(0L)
                                    )
                                } else {
                                    @Suppress("DEPRECATION")
                                    activity.packageManager.getPackageArchiveInfo(tmpFile.absolutePath, 0)
                                }
                                if (archiveInfo == null || archiveInfo.packageName != activity.packageName) {
                                    tmpFile.delete()
                                    throw IllegalStateException("L'APK téléchargé ne correspond pas à Douapp.")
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
                        .put("error", "Téléchargement direct impossible — ouverture dans le navigateur.")
                        .toString()
                )
            }
        }
    }

    private fun emitUpdateProgress(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        activity.runOnUiThread {
            if (!activity.isBridgeOriginTrusted()) return@runOnUiThread
            webView.evaluateJavascript(
                "window.__ladouappUpdateProgress && window.__ladouappUpdateProgress($clamped);",
                null
            )
        }
    }

    private fun resolveCallback(reqId: String, jsonPayload: String) {
        if (!REQ_ID_REGEX.matches(reqId)) return
        val safeReqId = JSONObject.quote(reqId)
        val safePayload = JSONObject.quote(jsonPayload)
        activity.runOnUiThread {
            if (!activity.isBridgeOriginTrusted()) return@runOnUiThread
            webView.evaluateJavascript(
                "window.__ladouappResolve && window.__ladouappResolve($safeReqId, $safePayload);",
                null
            )
        }
    }

    private fun errorJson(msg: String): String =
        JSONObject().put("ok", false).put("error", msg).toString()

    companion object {
        private val REQ_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
        private const val MAX_UI_PREFS_CHARS = 512 * 1024
        private const val MAX_NOTES_STATE_CHARS = 2 * 1024 * 1024
        private const val MAX_ICS_CHARS = 5 * 1024 * 1024
        private const val MAX_APK_BYTES = 100L * 1024L * 1024L
    }
}
