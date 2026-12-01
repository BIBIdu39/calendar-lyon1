package com.lyon1.calendar

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebMessageCompat
import com.lyon1.calendar.mail.ImapMailClient
import com.lyon1.calendar.net.AdeCandidateInfo
import com.lyon1.calendar.net.AdeDiscoveryResult
import com.lyon1.calendar.net.AdeGwtExtractor
import com.lyon1.calendar.net.FetchResult
import com.lyon1.calendar.net.Lyon1HttpClient
import com.lyon1.calendar.net.TomussStudentProfile
import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.sync.SyncEngine
import com.lyon1.calendar.sync.NotificationJournal
import com.lyon1.calendar.widget.NextCourseWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Disposable hardened WebView for 1-click setup via official cas.univ-lyon1.fr.
 * - Extracts Tomuss HTML snapshot + RSS feed URL + student profile (class/formation/group)
 * - Automatically discovers the student's ADE timetable (GWT-RPC linked resource, group search,
 *   and silent background WebView CAS fallback) with ZERO manual ADE interaction
 * - Optionally connects Lyon 1 IMAP mail (if EXTRA_ENABLE_MAIL == true, keeps credentials in RAM
 *   just long enough to validate IMAP/TLS and store them inside Android Keystore)
 * - Immediately purges all CAS cookies, cache, history, form data, and WebStorage.
 */
class CasSetupActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private lateinit var statusLabel: TextView
    private lateinit var loadingOverlay: LinearLayout
    private lateinit var loadingHeadline: TextView
    private lateinit var loadingDetail: TextView
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    private enum class Stage {
        TOMUSS,
        ADE_DISCOVERY,
        ADE_SILENT_WEBVIEW,
        FINALIZING
    }

    private var stage = Stage.TOMUSS
    private var enableMailSetup = true
    private var casBridgeAttached = false
    private class SubmittedMailCredentials(val username: String, val password: String)

    private var pendingMailCredentials: SubmittedMailCredentials? = null

    private var capturedTomussRss: String? = null
    private var capturedTomussHtml: Boolean = false
    private var detectedProfile: TomussStudentProfile = TomussStudentProfile()
    private var capturedAdeUrl: String? = null
    private var capturedAdeIcs: String? = null
    private var discoveredGroupName: String? = null
    private var discoveredCandidatesJson: String = "[]"
    private var discoveredResourceId: String = ""
    private var webViewUserAgent: String? = null
    private var lastAdeDiag: String? = null
    private val adeDiagSteps = mutableListOf<String>()
    private var silentFallbackStarted = false
    private var triedMyPlanningFallback = false
    private var ticketIntercepted = false
    private var directCasFallbackStarted = false
    private var isFinishingSetup = false
    private var silentTimeoutRunnable: Runnable? = null

    private val consentNonce = java.util.UUID.randomUUID().toString()

    private inner class CasMailConsentBridge {
        @JavascriptInterface
        fun submit(nonce: String, raw: String) {
            if (nonce != consentNonce) return
            runOnUiThread {
                if (isCasLogin(webView?.url)) acceptCasMessage(raw)
            }
        }
    }

    private fun isCasLogin(url: String?): Boolean {
        if (!DomainPolicy.isAllowedLyon1Url(url)) return false
        val parsed = android.net.Uri.parse(url)
        return parsed.host == "cas.univ-lyon1.fr" && parsed.path == "/cas/login"
    }

    private fun acceptCasMessage(raw: String) {
        if (!casBridgeAttached || isFinishingSetup || stage != Stage.TOMUSS || raw.length > 2048) return
        val message = runCatching { JSONObject(raw) }.getOrNull() ?: return
        when (message.optString("action")) {
            "credentials" -> {
                if (!enableMailSetup) return
                val user = message.optString("username").trim()
                val pass = message.optString("password")
                if (user.length in 1..128 && pass.length in 1..256) {
                    pendingMailCredentials = SubmittedMailCredentials(user, pass)
                }
            }
            "submitted" -> showLoadingOverlay(
                headline = "Connexion à Lyon 1…",
                detail = "Récupération de tes notes, de ton emploi du temps et de tes mails…"
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        enableMailSetup = intent.getBooleanExtra(EXTRA_ENABLE_MAIL, true)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#F6F7F9"))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(36, 48, 36, 24)
            setBackgroundColor(Color.WHITE)
        }

        statusLabel = TextView(this).apply {
            text = "Connexion sécurisée cas.univ-lyon1.fr…"
            textSize = 13.5f
            setTextColor(Color.parseColor("#09090B"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val cancelBtn = Button(this).apply {
            text = "Annuler"
            textSize = 12.5f
            setOnClickListener {
                abortSetup("Configuration annulée.")
            }
        }

        topBar.addView(statusLabel)
        topBar.addView(cancelBtn)

        val contentFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val wv = WebView(this).apply {
            visibility = View.INVISIBLE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        webView = wv

        loadingHeadline = TextView(this).apply {
            text = "Connexion à Lyon 1…"
            textSize = 17f
            setTextColor(Color.parseColor("#09090B"))
            gravity = Gravity.CENTER
            setPadding(0, 32, 0, 12)
        }

        loadingDetail = TextView(this).apply {
            text = "Chargement du portail sécurisé CAS Lyon 1…"
            textSize = 13f
            setTextColor(Color.parseColor("#52525B"))
            gravity = Gravity.CENTER
            setPadding(48, 0, 48, 0)
        }

        loadingOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#F6F7F9"))
            visibility = View.VISIBLE
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            addView(ProgressBar(this@CasSetupActivity))
            addView(loadingHeadline)
            addView(loadingDetail)
        }

        contentFrame.addView(wv)
        contentFrame.addView(loadingOverlay)

        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_NO_CACHE
            saveFormData = false
            @Suppress("DEPRECATION")
            savePassword = false
        }
        webViewUserAgent = wv.settings.userAgentString

        attachCasBridge(wv)

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false)

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (isFinishingSetup || url.isNullOrBlank()) return
                if (!DomainPolicy.isAllowedLyon1Url(url)) {
                    abortSetup("Page de connexion Lyon 1 non autorisée.")
                    return
                }
                val host = android.net.Uri.parse(url).host?.lowercase() ?: ""
                if (!(host == "cas.univ-lyon1.fr")) {
                    showLoadingOverlay(
                        headline = "Récupération de tes données…",
                        detail = "Synchronisation de tes notes et de ton emploi du temps…"
                    )
                }
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                if (!DomainPolicy.isAllowedLyon1Url(url)) {
                    SafeLog.w("Blocked non-Lyon1 URL inside CAS setup WebView")
                    return true
                }
                if (request?.isForMainFrame != true) return false
                val host = request.url.host?.lowercase() ?: ""
                if (!(host == "cas.univ-lyon1.fr")) {
                    showLoadingOverlay(
                        headline = "Récupération de tes données…",
                        detail = "Synchronisation de tes notes et de ton emploi du temps…"
                    )
                }
                if (stage == Stage.ADE_SILENT_WEBVIEW &&
                    !ticketIntercepted &&
                    (host == "edt.univ-lyon1.fr" || host == "adelb.univ-lyon1.fr") &&
                    !request.url?.getQueryParameter("ticket").isNullOrBlank()
                ) {
                    ticketIntercepted = true
                    silentFallbackStarted = true
                    cancelSilentTimeout()
                    val wv = view ?: webView
                    if (wv != null) {
                        extractFromInterceptedTicket(wv, url)
                    }
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (isFinishingSetup || url != view?.url || !DomainPolicy.isAllowedLyon1Url(url)) return
                handlePageFinished(view ?: return, url ?: return)
            }
        }

        root.addView(topBar)
        root.addView(contentFrame)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                abortSetup("Configuration annulée.")
            }
        })

        SecureVault.purgeWebViewSessionData {
            if (!isFinishingSetup && !isDestroyed) wv.loadUrl(TOMUSS_LOGIN_URL)
        }
    }

    private fun attachCasBridge(wv: WebView) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(
                wv, "LaDouappCasMessages", setOf("https://cas.univ-lyon1.fr")
            ) { view, message, origin, isMainFrame, _ ->
                if (isMainFrame && origin.toString() == "https://cas.univ-lyon1.fr" &&
                    message.type == WebMessageCompat.TYPE_STRING && isCasLogin(view.url)
                ) {
                    message.data?.let(::acceptCasMessage)
                }
            }
        } else {
            wv.addJavascriptInterface(CasMailConsentBridge(), "LaDouappCasMail")
        }
        casBridgeAttached = true
    }

    private fun detachCasBridge(wv: WebView) {
        if (!casBridgeAttached) return
        casBridgeAttached = false
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                WebViewCompat.removeWebMessageListener(wv, "LaDouappCasMessages")
            } else {
                wv.removeJavascriptInterface("LaDouappCasMail")
            }
        } catch (_: RuntimeException) {
            SafeLog.w("Unable to detach CAS WebView bridge")
        }
    }

    private fun showLoadingOverlay(headline: String, detail: String) {
        statusLabel.text = headline
        loadingHeadline.text = headline
        loadingDetail.text = detail
        loadingOverlay.visibility = View.VISIBLE
        webView?.visibility = View.INVISIBLE
    }

    private fun hideLoadingOverlayForCas() {
        loadingOverlay.visibility = View.GONE
        webView?.visibility = View.VISIBLE
    }

    private fun handlePageFinished(wv: WebView, url: String) {
        val host = android.net.Uri.parse(url).host?.lowercase() ?: return
        if ((host == "cas.univ-lyon1.fr")) {
            when (stage) {
                Stage.TOMUSS -> {
                    statusLabel.text = "Connecte-toi sur le portail CAS Lyon 1…"
                    hideLoadingOverlayForCas()
                    if (isCasLogin(url)) attachMailConsentSubmitHook(wv)
                }
                Stage.ADE_SILENT_WEBVIEW -> {
                    if (!silentFallbackStarted) {
                        silentFallbackStarted = true
                        recordAdeDiag("B", "wv_cas")
                        tryDirectCasFallbackAndFinish()
                    }
                }
                else -> Unit
            }
            return
        }

        when (stage) {
            Stage.TOMUSS -> {
                if (host == "tomuss.univ-lyon1.fr") {
                    showLoadingOverlay(
                        headline = "Récupération de tes notes…",
                        detail = "Analyse de ta classe, de ton groupe et de tes matières…"
                    )
                    extractTomussAndProceed(wv)
                }
            }
            Stage.ADE_DISCOVERY -> Unit
            Stage.ADE_SILENT_WEBVIEW -> {
                if ((host == "edt.univ-lyon1.fr" || host == "adelb.univ-lyon1.fr") && !silentFallbackStarted) {
                    silentFallbackStarted = true
                    mainHandler.postDelayed({
                        if (!isFinishingSetup && stage == Stage.ADE_SILENT_WEBVIEW) {
                            extractFromSilentAdeWebView(wv, url)
                        }
                    }, 1200L)
                }
            }
            Stage.FINALIZING -> Unit
        }
    }

    private fun attachMailConsentSubmitHook(wv: WebView) {
        val js = """
            (function() {
              if (location.origin !== 'https://cas.univ-lyon1.fr' || location.pathname !== '/cas/login') return;
              if (window.__ladouappMailHooked) return;
              window.__ladouappMailHooked = true;
              function post(message) {
                var json = JSON.stringify(message);
                if (window.LaDouappCasMessages) {
                  window.LaDouappCasMessages.postMessage(json);
                } else if (window.LaDouappCasMail) {
                  window.LaDouappCasMail.submit(${JSONObject.quote(consentNonce)}, json);
                }
              }
              document.addEventListener('submit', function(event) {
                if (!event.isTrusted || !event.target.matches('form#fm1')) return;
                if ($enableMailSetup) {
                  try {
                    var username = event.target.elements.namedItem('username');
                    var password = event.target.elements.namedItem('password');
                    if (username && password && username.value && password.value) {
                      post({ action: 'credentials', username: username.value, password: password.value });
                    }
                  } catch(e) {}
                }
                try {
                  post({ action: 'submitted' });
                } catch(e) {}
              }, true);
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun collectMergedCasCookies(): String {
        val cm = CookieManager.getInstance()
        cm.flush()
        val urls = listOf(
            "https://cas.univ-lyon1.fr/cas/login",
            "https://cas.univ-lyon1.fr/cas/",
            "https://cas.univ-lyon1.fr/cas",
            "https://cas.univ-lyon1.fr/"
        )
        val merged = LinkedHashMap<String, String>()
        for (u in urls) {
            val raw = cm.getCookie(u) ?: continue
            for (part in raw.split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                val name = part.substring(0, eq).trim()
                val value = part.substring(eq + 1).trim()
                if (name.isNotEmpty() && value.isNotEmpty()) {
                    merged[name] = value
                }
            }
        }
        return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun extractTomussAndProceed(wv: WebView) {
        val js = """
            (function() {
              try {
                if (location.origin !== 'https://tomuss.univ-lyon1.fr') {
                  return JSON.stringify({ ready: false });
                }
                var html = document.documentElement ? document.documentElement.outerHTML : '';
                if (!html || html.indexOf('display_update') === -1) {
                  return JSON.stringify({ ready: false });
                }
                var rss = '';
                var linkEl = document.querySelector('link[type*="rss"], link[href*="rss"], a[href*="/rss"], a[href*="RSS"]');
                if (linkEl && linkEl.href) {
                  rss = linkEl.href;
                }
                if (!rss) {
                  var m = html.match(/https:\/\/tomuss\.univ-lyon1\.fr\/[^\s"'<>]*rss[^\s"'<>]*/i);
                  if (m) rss = m[0].replace(/&amp;/g, '&');
                }
                if (!rss) {
                  var relM = html.match(/["'](\/[^"'\s<>]*rss[^"'\s<>]*)["']/i);
                  if (relM) rss = 'https://tomuss.univ-lyon1.fr' + relM[1].replace(/&amp;/g, '&');
                }
                if (!rss) {
                  var keyM = html.match(/rss_key["'\s:=]+["']?([a-zA-Z0-9_-]{8,})["']?/i);
                  if (keyM) rss = 'https://tomuss.univ-lyon1.fr/rss/' + keyM[1];
                }
                return JSON.stringify({ ready: true, rss: rss, html: html });
              } catch (e) {
                return JSON.stringify({ ready: false });
              }
            })();
        """.trimIndent()

        wv.evaluateJavascript(js) { rawResult ->
            if (isFinishingSetup || stage != Stage.TOMUSS) return@evaluateJavascript
            val parsed = parseJsJson(rawResult) ?: return@evaluateJavascript
            if (!parsed.optBoolean("ready", false)) return@evaluateJavascript

            val html = parsed.optString("html", "")
            val rss = parsed.optString("rss", "").trim()
            if (html.isNotBlank()) {
                LocalCacheStore(this).writeTomussHtml(html)
                capturedTomussHtml = true
                detectedProfile = AdeGwtExtractor.extractStudentProfileFromTomussHtml(html)
                val vault = SecureVault(this)
                detectedProfile.groups.firstOrNull()?.let { vault.studentGroup = it }
                detectedProfile.formation?.let { vault.studentFormation = it }
            }
            if (rss.isNotBlank() && DomainPolicy.isAllowedLyon1Url(rss)) {
                capturedTomussRss = rss
            }

            stage = Stage.ADE_DISCOVERY
            detachCasBridge(wv)
            val summaryTag = listOfNotNull(
                detectedProfile.formation,
                detectedProfile.groups.firstOrNull()
            ).joinToString(" · ")
            showLoadingOverlay(
                headline = "Synchronisation de ton agenda ADE…",
                detail = if (summaryTag.isNotBlank()) {
                    "Profil détecté : $summaryTag\nAttribution automatique de ton emploi du temps…"
                } else {
                    "Détection automatique de ta classe, de ton groupe et de ton emploi du temps…"
                }
            )
            runNativeAdeDiscovery(wv)
        }
    }

    private fun recordAdeDiag(step: String, code: String) {
        val entry = "$step:$code"
        if (adeDiagSteps.lastOrNull() != entry) {
            adeDiagSteps.add(entry)
        }
        lastAdeDiag = adeDiagSteps.joinToString("|")
    }

    private fun serializeAdeCandidates(candidates: List<AdeCandidateInfo>): String {
        val arr = JSONArray()
        for (c in candidates) {
            arr.put(JSONObject().apply {
                put("resourceId", c.resourceId)
                put("projectId", c.projectId)
                put("name", c.name)
                put("eventsCount", c.eventsCount)
                put("activeWeeks", c.activeWeeks)
                put("isAlternance", c.isAlternance)
            })
        }
        return arr.toString()
    }

    private fun applyAdeDiscoveryResult(adeResult: AdeDiscoveryResult, diag: String) {
        capturedAdeUrl = adeResult.icsUrl
        capturedAdeIcs = adeResult.icsContent
        discoveredResourceId = adeResult.resourceId
        if (!adeResult.detectedGroup.isNullOrBlank()) discoveredGroupName = adeResult.detectedGroup
        if (adeResult.candidates.isNotEmpty()) {
            discoveredCandidatesJson = serializeAdeCandidates(adeResult.candidates)
        }
        lastAdeDiag = diag
    }

    private fun runNativeAdeDiscovery(wv: WebView) {
        val cm = CookieManager.getInstance()
        cm.flush()
        val casCookies = collectMergedCasCookies()
        val edtDirectCookies = cm.getCookie("https://edt.univ-lyon1.fr/direct/index.jsp")
        val edtRootCookies = cm.getCookie("https://edt.univ-lyon1.fr/")

        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                AdeGwtExtractor.discoverStudentCalendarWithDiag(
                    edtDirectCookieHeader = edtDirectCookies,
                    edtRootCookieHeader = edtRootCookies,
                    casCookieHeader = casCookies,
                    currentPageUrl = null,
                    currentPageHtml = null,
                    hintGroups = detectedProfile.groups,
                    studentProfile = detectedProfile,
                    userAgent = webViewUserAgent
                )
            }

            if (isFinishingSetup) return@launch

            val adeResult = outcome.result
            if (adeResult != null) {
                applyAdeDiscoveryResult(adeResult, outcome.diagnostic)
                finalizeAndPurge()
            } else {
                recordAdeDiag("A", outcome.diagnostic)
                // Silent automatic fallback via hidden WebView CAS -> ADE session (intercepts fresh ST ticket)
                stage = Stage.ADE_SILENT_WEBVIEW
                silentFallbackStarted = false
                triedMyPlanningFallback = false
                ticketIntercepted = false
                loadingDetail.text = "Authentification silencieuse auprès d’ADE pour finaliser ton emploi du temps…"

                val timeoutTask = Runnable {
                    if (!isFinishingSetup && stage == Stage.ADE_SILENT_WEBVIEW) {
                        recordAdeDiag("B", "timeout")
                        tryDirectCasFallbackAndFinish()
                    }
                }
                silentTimeoutRunnable = timeoutTask
                mainHandler.postDelayed(timeoutTask, 12_000L)

                wv.loadUrl(AdeGwtExtractor.buildCasServiceUrl(ADE_DIRECT_URL))
            }
        }
    }

    private fun extractFromInterceptedTicket(wv: WebView, interceptedUrl: String) {
        val cm = CookieManager.getInstance()
        cm.flush()
        val edtDirectCookies = cm.getCookie("https://edt.univ-lyon1.fr/direct/index.jsp")
        val edtRootCookies = cm.getCookie("https://edt.univ-lyon1.fr/")
        val casCookies = collectMergedCasCookies()

        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                AdeGwtExtractor.discoverStudentCalendarWithDiag(
                    edtDirectCookieHeader = edtDirectCookies,
                    edtRootCookieHeader = edtRootCookies,
                    casCookieHeader = casCookies,
                    currentPageUrl = interceptedUrl,
                    currentPageHtml = null,
                    hintGroups = detectedProfile.groups,
                    studentProfile = detectedProfile,
                    directTicketUrl = interceptedUrl,
                    userAgent = webViewUserAgent
                )
            }

            if (isFinishingSetup) return@launch
            val adeResult = outcome.result
            if (adeResult != null) {
                applyAdeDiscoveryResult(adeResult, outcome.diagnostic)
                finalizeAndPurge()
            } else {
                recordAdeDiag("Bt", outcome.diagnostic)
                handleSilentAttemptFailure(wv)
            }
        }
    }

    private fun extractFromSilentAdeWebView(wv: WebView, currentUrl: String) {
        wv.evaluateJavascript("(function(){ return document.documentElement ? document.documentElement.outerHTML : ''; })();") { rawHtml ->
            if (isFinishingSetup || stage != Stage.ADE_SILENT_WEBVIEW) return@evaluateJavascript
            cancelSilentTimeout()

            val html = parseJsString(rawHtml)
            val cm = CookieManager.getInstance()
            cm.flush()
            val edtDirectCookies = cm.getCookie("https://edt.univ-lyon1.fr/direct/index.jsp")
            val edtRootCookies = cm.getCookie("https://edt.univ-lyon1.fr/")
            val casCookies = collectMergedCasCookies()

            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    AdeGwtExtractor.discoverStudentCalendarWithDiag(
                        edtDirectCookieHeader = edtDirectCookies,
                        edtRootCookieHeader = edtRootCookies,
                        casCookieHeader = casCookies,
                        currentPageUrl = currentUrl,
                        currentPageHtml = html,
                        hintGroups = detectedProfile.groups,
                        studentProfile = detectedProfile,
                        userAgent = webViewUserAgent
                    )
                }

                if (!isFinishingSetup) {
                    val adeResult = outcome.result
                    if (adeResult != null) {
                        applyAdeDiscoveryResult(adeResult, outcome.diagnostic)
                        finalizeAndPurge()
                    } else {
                        recordAdeDiag("Bw", outcome.diagnostic)
                        handleSilentAttemptFailure(wv)
                    }
                }
            }
        }
    }

    private fun handleSilentAttemptFailure(wv: WebView) {
        if (isFinishingSetup) return
        if (!triedMyPlanningFallback) {
            triedMyPlanningFallback = true
            silentFallbackStarted = false
            ticketIntercepted = false
            loadingDetail.text = "Recherche de ton planning sur l’espace étudiant ADE…"
            val timeoutTask = Runnable {
                if (!isFinishingSetup && stage == Stage.ADE_SILENT_WEBVIEW) {
                    recordAdeDiag("C", "timeout")
                    tryDirectCasFallbackAndFinish()
                }
            }
            silentTimeoutRunnable = timeoutTask
            mainHandler.postDelayed(timeoutTask, 8_000L)
            wv.loadUrl(AdeGwtExtractor.buildCasServiceUrl(ADE_MYPLANNING_URL))
        } else {
            tryDirectCasFallbackAndFinish()
        }
    }

    private fun tryDirectCasFallbackAndFinish() {
        if (isFinishingSetup || directCasFallbackStarted) return
        directCasFallbackStarted = true
        cancelSilentTimeout()
        val credentials = pendingMailCredentials
        if (credentials == null) {
            recordAdeDiag("D", "no_creds")
            finalizeAndPurge()
            return
        }

        loadingDetail.text = "Connexion directe sécurisée à l’espace ADE Lyon 1…"
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                AdeGwtExtractor.discoverWithDirectCasLogin(
                    username = credentials.username,
                    password = credentials.password,
                    studentProfile = detectedProfile,
                    userAgent = webViewUserAgent
                )
            }
            if (!isFinishingSetup) {
                if (outcome.result != null) {
                    applyAdeDiscoveryResult(outcome.result, outcome.diagnostic)
                } else {
                    recordAdeDiag("D", outcome.diagnostic)
                }
                finalizeAndPurge()
            }
        }
    }

    private fun cancelSilentTimeout() {
        silentTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        silentTimeoutRunnable = null
    }

    private fun finalizeAndPurge() {
        if (isFinishingSetup) return
        isFinishingSetup = true
        stage = Stage.FINALIZING
        cancelSilentTimeout()

        val vault = SecureVault(this)
        // Purge CAS cookies, cache, history & WebStorage immediately
        purgeWebViewCompletely()

        val mailCredentials = pendingMailCredentials
        pendingMailCredentials = null

        scope.launch {
            var adeEventsCount = 0
            var mailConnected = false
            var mailError: String? = null

            withContext(Dispatchers.IO) {
                SyncEngine.exclusive {
                    val cache = LocalCacheStore(this@CasSetupActivity)
                    val journal = NotificationJournal(cache)
                    vault.authMode = "cas_disposable"
                    val setupGroup = discoveredGroupName?.takeIf { it.isNotBlank() } ?: detectedProfile.groups.firstOrNull()
                    setupGroup?.let { vault.studentGroup = it }
                    detectedProfile.formation?.let { vault.studentFormation = it }
                    vault.lastAdeDiagnostic = if (!capturedAdeUrl.isNullOrBlank()) "" else (lastAdeDiag ?: "")

                    capturedAdeUrl?.takeIf(String::isNotBlank)?.let { url ->
                        if (vault.adeIcalUrl != url) journal.clear(this@CasSetupActivity, "ade")
                        vault.adeIcalUrl = url
                        vault.adeExpiredError = false
                        vault.adeEtag = null
                        vault.adeLastModified = null
                        vault.adeBackoffUntil = 0L
                        vault.adeSelectedResourceId = discoveredResourceId
                        vault.adeCandidatesJson = discoveredCandidatesJson
                    }
                    capturedTomussRss?.takeIf(String::isNotBlank)?.let { url ->
                        if (vault.tomussRssUrl != url) journal.clear(this@CasSetupActivity, "tomuss")
                        vault.tomussRssUrl = url
                        vault.tomussExpiredError = false
                        vault.tomussEtag = null
                        vault.tomussLastModified = null
                        vault.tomussBackoffUntil = 0L
                    }

                    var ics = capturedAdeIcs
                    val adeUrl = capturedAdeUrl
                    if (ics.isNullOrBlank() && !adeUrl.isNullOrBlank()) {
                        when (val res = Lyon1HttpClient.fetchLyon1Feed(adeUrl)) {
                            is FetchResult.Success -> {
                                if (res.body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
                                    ics = res.body
                                }
                            }
                            else -> Unit
                        }
                    }
                    if (!ics.isNullOrBlank() && SyncEngine.isCalendar(ics) && cache.writeAdeIcs(ics)) {
                        vault.lastSyncAdeMs = System.currentTimeMillis()
                        val parsedEvents = SyncEngine.parseIcsEvents(ics)
                        adeEventsCount = parsedEvents.size
                        NextCourseWidgetProvider.publish(this@CasSetupActivity, parsedEvents)
                    }

                    if (!capturedTomussRss.isNullOrBlank()) {
                        when (val res = Lyon1HttpClient.fetchLyon1Feed(capturedTomussRss!!)) {
                            is FetchResult.Success -> {
                                if (SyncEngine.isRss(res.body) && cache.writeTomussRss(res.body)) {
                                    val ids = SyncEngine.extractRssItemsSafely(res.body).map { it.key }.toSet()
                                    cache.writeTomussRssKnownIds(ids)
                                    vault.tomussEtag = res.etag
                                    vault.tomussLastModified = res.lastModified
                                    vault.lastSyncTomussMs = System.currentTimeMillis()
                                }
                            }
                            else -> Unit
                        }
                    }

                    if (enableMailSetup && mailCredentials != null) {
                        ensureActive()
                        loadingDetail.post {
                            loadingDetail.text = "Connexion automatique à la messagerie Lyon 1…"
                        }
                        val mailOutcome = ImapMailClient.testAndSaveCredentials(
                            context = this@CasSetupActivity,
                            rawHost = SecureVault.DEFAULT_MAIL_HOST,
                            port = SecureVault.DEFAULT_MAIL_PORT,
                            username = mailCredentials.username,
                            password = mailCredentials.password,
                            beforeSave = { ensureActive() }
                        )
                        mailConnected = mailOutcome.ok
                        if (!mailOutcome.ok) {
                            mailError = mailOutcome.error
                        }
                    }
                }
            }

            val payload = JSONObject().apply {
                put("ok", capturedAdeUrl != null || capturedTomussRss != null || capturedTomussHtml)
                put("hasAde", !capturedAdeUrl.isNullOrBlank())
                put("adeEventsCount", adeEventsCount)
                if (capturedAdeUrl.isNullOrBlank() && !lastAdeDiag.isNullOrBlank()) {
                    put("adeDiagnostic", lastAdeDiag)
                }
                val bestGroup = discoveredGroupName?.takeIf { it.isNotBlank() } ?: detectedProfile.groups.firstOrNull()
                bestGroup?.let { put("detectedGroup", it) }
                detectedProfile.formation?.let { put("detectedFormation", it) }
                put("hasTomussRss", !capturedTomussRss.isNullOrBlank())
                put("hasTomussSnapshot", capturedTomussHtml)
                put("mailConnected", mailConnected)
                if (mailError != null) put("mailError", mailError)
            }
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_RESULT_JSON, payload.toString()))
            finish()
        }
    }

    private fun abortSetup(message: String) {
        if (isFinishingSetup) return
        isFinishingSetup = true
        cancelSilentTimeout()
        pendingMailCredentials = null
        scope.cancel()
        purgeWebViewCompletely()
        val payload = JSONObject().apply {
            put("ok", false)
            put("cancelled", true)
            put("error", message)
        }
        setResult(Activity.RESULT_CANCELED, Intent().putExtra(EXTRA_RESULT_JSON, payload.toString()))
        finish()
    }

    private fun purgeWebViewCompletely() {
        try {
            webView?.apply {
                stopLoading()
                detachCasBridge(this)
                clearCache(true)
                clearHistory()
                clearFormData()
            }
        } catch (_: Exception) {
        }
        try {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
        }
        try {
            WebStorage.getInstance().deleteAllData()
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        cancelSilentTimeout()
        pendingMailCredentials = null
        scope.cancel()
        purgeWebViewCompletely()
        try {
            webView?.destroy()
        } catch (_: Exception) {
        }
        webView = null
        super.onDestroy()
    }

    private fun parseJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try {
            if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else {
                raw
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun parseJsJson(raw: String?): JSONObject? {
        val unescaped = parseJsString(raw)
        if (unescaped.isBlank()) return null
        return try {
            JSONObject(unescaped)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val EXTRA_RESULT_JSON = "cas_setup_result"
        const val EXTRA_ENABLE_MAIL = "enable_mail_setup"
        private const val TOMUSS_LOGIN_URL =
            "https://cas.univ-lyon1.fr/cas/login?service=https%3A%2F%2Ftomuss.univ-lyon1.fr%2F%3Funsafe%3D1"
        private const val ADE_DIRECT_URL = "https://edt.univ-lyon1.fr/direct/index.jsp"
        private const val ADE_MYPLANNING_URL = "https://edt.univ-lyon1.fr/direct/myplanning.jsp"
    }
}
