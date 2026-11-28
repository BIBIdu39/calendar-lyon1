package com.lyon1.calendar

import android.content.Intent
import android.net.Uri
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
    fun getBootstrapState(): String {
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
                put("studentGroup", vault.studentGroup)
                put("studentFormation", vault.studentFormation)
                put("lastAdeDiagnostic", vault.lastAdeDiagnostic)
                put("adeCandidatesJson", vault.adeCandidatesJson)
                put("adeSelectedResourceId", vault.adeSelectedResourceId)
                put("adeIcs", cache.readAdeIcs())
                put("tomussHtml", cache.readTomussHtml())
                put("tomussRss", cache.readTomussRss())
                put("mailsJson", cache.readMailsJson())
                put("uiPrefsJson", cache.readUiPrefsJson())
                put("notesStateJson", cache.readNotesStateJson())
            }.toString()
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
            }.toString()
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
    fun loginDirectCas(reqId: String, username: String, password: String, enableMail: Boolean) {
        scope.launch {
            val cleanUser = username.trim()
            if (cleanUser.isEmpty() || password.isEmpty()) {
                resolveCallback(reqId, errorJson("Identifiant SESAME et mot de passe requis."))
                return@launch
            }

            val setupOutcome = AdeGwtExtractor.performDirectCasFullSetup(
                username = cleanUser,
                password = password
            )
            if (!setupOutcome.ok) {
                resolveCallback(reqId, errorJson(setupOutcome.error ?: "Échec de connexion au portail CAS Lyon 1."))
                return@launch
            }

            val now = System.currentTimeMillis()
            vault.authMode = "cas_direct"

            val tomussHtml = setupOutcome.tomussHtml
            if (!tomussHtml.isNullOrBlank()) {
                cache.writeTomussHtml(tomussHtml)
            }

            val tomussRssUrl = setupOutcome.tomussRssUrl
            if (!tomussRssUrl.isNullOrBlank() && DomainPolicy.isAllowedLyon1Url(tomussRssUrl)) {
                vault.tomussRssUrl = tomussRssUrl
                vault.tomussExpiredError = false
                vault.tomussEtag = null
                vault.tomussLastModified = null
                when (val rssRes = Lyon1HttpClient.fetchLyon1Feed(tomussRssUrl)) {
                    is FetchResult.Success -> {
                        cache.writeTomussRss(rssRes.body)
                        val ids = SyncEngine.extractRssItemsSafely(rssRes.body).map { it.key }.toSet()
                        if (ids.isNotEmpty()) cache.writeTomussRssKnownIds(ids)
                        vault.tomussEtag = rssRes.etag
                        vault.tomussLastModified = rssRes.lastModified
                        vault.lastSyncTomussMs = now
                    }
                    else -> Unit
                }
            }

            var adeEventsCount = 0
            val adeRes = setupOutcome.adeResult
            if (adeRes != null) {
                vault.adeIcalUrl = adeRes.icsUrl
                vault.adeSelectedResourceId = adeRes.resourceId
                vault.adeExpiredError = false
                vault.adeEtag = null
                vault.adeLastModified = null
                vault.lastAdeDiagnostic = ""
                if (adeRes.candidates.isNotEmpty()) {
                    val arr = JSONArray()
                    for (c in adeRes.candidates) {
                        arr.put(JSONObject().apply {
                            put("resourceId", c.resourceId)
                            put("projectId", c.projectId)
                            put("name", c.name)
                            put("eventsCount", c.eventsCount)
                            put("activeWeeks", c.activeWeeks)
                            put("isAlternance", c.isAlternance)
                        })
                    }
                    vault.adeCandidatesJson = arr.toString()
                }
                cache.writeAdeIcs(adeRes.icsContent)
                vault.lastSyncAdeMs = now
                adeEventsCount = SyncEngine.parseIcsEvents(adeRes.icsContent).size
                SyncEngine.refreshWidgetFromIcs(activity, adeRes.icsContent)
            } else {
                vault.lastAdeDiagnostic = setupOutcome.adeDiagnostic
            }

            val bestGroup = adeRes?.detectedGroup?.takeIf { it.isNotBlank() }
                ?: setupOutcome.profile.structuredGroups.firstOrNull()
                ?: setupOutcome.profile.groups.firstOrNull()
            if (!bestGroup.isNullOrBlank()) {
                vault.studentGroup = bestGroup
            }
            val bestFormation = adeRes?.detectedFormation?.takeIf { it.isNotBlank() }
                ?: setupOutcome.profile.formation
            if (!bestFormation.isNullOrBlank()) {
                vault.studentFormation = bestFormation
            }

            var mailConnected = false
            var mailError: String? = null
            if (enableMail) {
                val mailOutcome = ImapMailClient.testAndSaveCredentials(
                    context = activity,
                    rawHost = SecureVault.DEFAULT_MAIL_HOST,
                    port = SecureVault.DEFAULT_MAIL_PORT,
                    username = cleanUser,
                    password = password
                )
                mailConnected = mailOutcome.ok
                if (!mailOutcome.ok) {
                    mailError = mailOutcome.error
                }
            }

            val payload = JSONObject().apply {
                put("ok", true)
                put("hasAde", adeRes != null)
                put("adeEventsCount", adeEventsCount)
                if (adeRes == null && setupOutcome.adeDiagnostic.isNotBlank()) {
                    put("adeDiagnostic", setupOutcome.adeDiagnostic)
                }
                if (!bestGroup.isNullOrBlank()) put("detectedGroup", bestGroup)
                if (!bestFormation.isNullOrBlank()) put("detectedFormation", bestFormation)
                put("hasTomussRss", !tomussRssUrl.isNullOrBlank())
                put("hasTomussSnapshot", !tomussHtml.isNullOrBlank())
                put("mailConnected", mailConnected)
                if (mailError != null) put("mailError", mailError)
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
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
                put("bootstrap", JSONObject(getBootstrapState()))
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
                        put("bootstrap", JSONObject(getBootstrapState()))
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
                    put("bootstrap", JSONObject(getBootstrapState()))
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
                put("bootstrap", JSONObject(getBootstrapState()))
            }
            resolveCallback(reqId, payload.toString())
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
