package com.lyon1.calendar

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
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
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import com.lyon1.calendar.mail.ImapMailClient
import com.lyon1.calendar.net.AdeGwtExtractor
import com.lyon1.calendar.net.FetchResult
import com.lyon1.calendar.net.Lyon1HttpClient
import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.sync.SyncEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Disposable hardened WebView for 1-click setup via official cas.univ-lyon1.fr.
 * - Extracts Tomuss HTML snapshot + RSS feed URL
 * - Discovers ADE iCal URL cleanly via native GWT-RPC + CAS ticket BEFORE touching ADE in WebView
 * - Falls back to authenticated ADE interactive selection + URL export capture if auto-discovery returns empty
 * - Optionally connects Lyon 1 IMAP mail (if EXTRA_ENABLE_MAIL == true, keeps credentials in RAM
 *   just long enough to validate IMAP/TLS and store them inside Android Keystore)
 * - Immediately purges all CAS cookies, cache, history, form data, and WebStorage.
 */
class CasSetupActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private lateinit var statusLabel: TextView
    private lateinit var skipAdeBtn: Button
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    private enum class Stage {
        TOMUSS,
        ADE_DISCOVERY,
        ADE_INTERACTIVE,
        FINALIZING
    }

    private var stage = Stage.TOMUSS
    private var enableMailSetup = true
    @Volatile
    private var pendingMailUser: String? = null
    @Volatile
    private var pendingMailPass: String? = null

    private var capturedTomussRss: String? = null
    private var capturedTomussHtml: Boolean = false
    private var capturedTomussRawHtml: String? = null
    private var capturedAdeUrl: String? = null
    private var capturedAdeIcs: String? = null
    private var isFinishingSetup = false
    private val probedAdeCandidates = HashSet<String>()

    private inner class CasMailConsentBridge {
        @JavascriptInterface
        fun onMailConsentCredentials(username: String?, password: String?) {
            if (!enableMailSetup) return
            val u = username?.trim() ?: ""
            val p = password ?: ""
            if (u.isNotEmpty() && p.isNotEmpty()) {
                pendingMailUser = u
                pendingMailPass = p
            }
        }
    }

    private inner class AdeUrlCaptureBridge {
        @JavascriptInterface
        fun onAdeUrlCandidate(rawUrl: String?) {
            if (stage != Stage.ADE_INTERACTIVE || isFinishingSetup) return
            val normalized = DomainPolicy.normalizeCalendarUrl(rawUrl)
            if (normalized.isBlank() || !DomainPolicy.isAllowedLyon1Url(normalized)) return
            if (!probedAdeCandidates.add(normalized)) return

            scope.launch {
                val ics = withContext(Dispatchers.IO) {
                    when (val res = Lyon1HttpClient.fetchLyon1Feed(normalized)) {
                        is FetchResult.Success -> {
                            if (res.body.contains("BEGIN:VCALENDAR", ignoreCase = true)) res.body else null
                        }
                        else -> null
                    }
                }
                if (!ics.isNullOrBlank() && !isFinishingSetup) {
                    capturedAdeUrl = normalized
                    capturedAdeIcs = ics
                    finalizeAndPurge()
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true
        enableMailSetup = intent.getBooleanExtra(EXTRA_ENABLE_MAIL, true)

        SecureVault.purgeWebViewSessionData()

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

        skipAdeBtn = Button(this).apply {
            text = "Passer"
            textSize = 12.5f
            visibility = View.GONE
            setOnClickListener {
                if (!isFinishingSetup) {
                    finalizeAndPurge()
                }
            }
        }

        val cancelBtn = Button(this).apply {
            text = "Annuler"
            textSize = 12.5f
            setOnClickListener {
                abortSetup("Configuration annulée.")
            }
        }

        topBar.addView(statusLabel)
        topBar.addView(skipAdeBtn)
        topBar.addView(cancelBtn)

        val wv = WebView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        webView = wv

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

        if (enableMailSetup) {
            wv.addJavascriptInterface(CasMailConsentBridge(), "LaDouappCasMail")
        }
        wv.addJavascriptInterface(AdeUrlCaptureBridge(), "LaDouappAdeCapture")

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, false)

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                if (!DomainPolicy.isAllowedLyon1Url(url)) {
                    SafeLog.w("Blocked non-Lyon1 URL inside CAS setup WebView")
                    return true
                }
                return false
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                if (isFinishingSetup || url.isNullOrBlank()) return
                handlePageFinished(view ?: return, url)
            }
        }

        root.addView(topBar)
        root.addView(wv)
        setContentView(root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                abortSetup("Configuration annulée.")
            }
        })

        wv.loadUrl(TOMUSS_LOGIN_URL)
    }

    private fun handlePageFinished(wv: WebView, url: String) {
        val host = android.net.Uri.parse(url).host?.lowercase() ?: return
        if (host.contains("cas.univ-lyon1.fr")) {
            statusLabel.text = "Connecte-toi sur le portail CAS Lyon 1…"
            if (enableMailSetup) {
                attachMailConsentSubmitHook(wv)
            }
            return
        }

        when (stage) {
            Stage.TOMUSS -> {
                if (host == "tomuss.univ-lyon1.fr") {
                    statusLabel.text = "Récupération Tomuss (notes & flux RSS)…"
                    extractTomussAndProceed(wv)
                }
            }
            Stage.ADE_DISCOVERY -> Unit
            Stage.ADE_INTERACTIVE -> {
                if (host == "edt.univ-lyon1.fr" || host == "adelb.univ-lyon1.fr") {
                    statusLabel.text = "Sélectionne ton groupe dans ADE puis touche Exporter URL (en bas à gauche)"
                    attachAdeExportObserver(wv)
                }
            }
            Stage.FINALIZING -> Unit
        }
    }

    private fun attachMailConsentSubmitHook(wv: WebView) {
        val js = """
            (function() {
              if (window.__ladouappMailHooked) return;
              window.__ladouappMailHooked = true;
              function sendCreds() {
                try {
                  var u = document.querySelector('input[name="username"], #username');
                  var p = document.querySelector('input[name="password"], #password');
                  if (u && p && u.value && p.value && window.LaDouappCasMail) {
                    window.LaDouappCasMail.onMailConsentCredentials(u.value, p.value);
                  }
                } catch(e) {}
              }
              document.addEventListener('submit', sendCreds, true);
              document.addEventListener('click', function(ev) {
                var t = ev && ev.target;
                if (t && (t.type === 'submit' || t.name === 'submit' || (t.closest && t.closest('[type="submit"]')))) {
                  sendCreds();
                }
              }, true);
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun attachAdeExportObserver(wv: WebView) {
        val js = """
            (function() {
              if (window.__ladouappAdeObserver) return;
              window.__ladouappAdeObserver = true;
              var re = /https?:\/\/(?:edt|adelb)\.univ-lyon1\.fr\/jsp\/custom\/modules\/plannings\/(?:anonymous_cal|direct_cal)\.jsp[^\s"'<>]+/i;
              function emitIfMatch(val) {
                if (!val || typeof val !== 'string') return;
                var m = val.replace(/&amp;/g, '&').match(re);
                if (m && window.LaDouappAdeCapture) {
                  window.LaDouappAdeCapture.onAdeUrlCandidate(m[0]);
                }
              }
              try {
                var origOpen = XMLHttpRequest.prototype.open;
                XMLHttpRequest.prototype.open = function(m, u) {
                  emitIfMatch(String(u || ''));
                  return origOpen.apply(this, arguments);
                };
              } catch(e) {}
              try {
                if (window.fetch) {
                  var origFetch = window.fetch;
                  window.fetch = function(input) {
                    var u = typeof input === 'string' ? input : (input && input.url) || '';
                    emitIfMatch(String(u));
                    return origFetch.apply(this, arguments);
                  };
                }
              } catch(e) {}
              setInterval(function() {
                try {
                  var els = document.querySelectorAll('input, textarea, a');
                  for (var i = 0; i < els.length; i++) {
                    var v = els[i].value || els[i].href || els[i].textContent || '';
                    emitIfMatch(v);
                  }
                  if (document.body) emitIfMatch(document.body.innerText || '');
                } catch(e) {}
              }, 700);
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    private fun extractTomussAndProceed(wv: WebView) {
        val js = """
            (function() {
              try {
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
                capturedTomussRawHtml = html
            }
            if (rss.isNotBlank() && DomainPolicy.isAllowedLyon1Url(rss)) {
                capturedTomussRss = rss
            }

            // Transition immediately to ADE_DISCOVERY WITHOUT loading ADE in the WebView yet,
            // so the CAS service ticket stays unconsumed for AdeGwtExtractor!
            stage = Stage.ADE_DISCOVERY
            statusLabel.text = "Récupération automatique de ton emploi du temps ADE…"
            runNativeAdeDiscovery(wv)
        }
    }

    private fun runNativeAdeDiscovery(wv: WebView) {
        val cm = CookieManager.getInstance()
        cm.flush()
        val casCookies = cm.getCookie("https://cas.univ-lyon1.fr/cas/login")
            ?: cm.getCookie("https://cas.univ-lyon1.fr/cas/")
            ?: cm.getCookie("https://cas.univ-lyon1.fr/")
        val edtDirectCookies = cm.getCookie("https://edt.univ-lyon1.fr/direct/index.jsp")
        val edtRootCookies = cm.getCookie("https://edt.univ-lyon1.fr/")
        val hintGroups = AdeGwtExtractor.extractTomussGroupsFromHtml(capturedTomussRawHtml)

        scope.launch {
            val adeResult = withContext(Dispatchers.IO) {
                AdeGwtExtractor.discoverStudentCalendar(
                    edtDirectCookieHeader = edtDirectCookies,
                    edtRootCookieHeader = edtRootCookies,
                    casCookieHeader = casCookies,
                    currentPageUrl = null,
                    currentPageHtml = null,
                    hintGroups = hintGroups
                )
            }

            if (isFinishingSetup) return@launch

            if (adeResult != null) {
                capturedAdeUrl = adeResult.icsUrl
                capturedAdeIcs = adeResult.icsContent
                finalizeAndPurge()
            } else {
                // Fallback: open CAS-authenticated ADE Direct inside the disposable WebView
                // so the student can pick their group & click Exporter URL once (then purged!)
                stage = Stage.ADE_INTERACTIVE
                skipAdeBtn.visibility = View.VISIBLE
                statusLabel.text = "Connexion à ADE… (touche Exporter URL sur ton groupe)"
                wv.loadUrl(AdeGwtExtractor.buildCasServiceUrl(ADE_DIRECT_URL))
            }
        }
    }

    private fun finalizeAndPurge() {
        if (isFinishingSetup) return
        isFinishingSetup = true
        stage = Stage.FINALIZING
        skipAdeBtn.visibility = View.GONE

        val vault = SecureVault(this)
        vault.authMode = "cas_disposable"
        if (!capturedAdeUrl.isNullOrBlank()) {
            vault.adeIcalUrl = capturedAdeUrl
            vault.adeExpiredError = false
            vault.adeEtag = null
            vault.adeLastModified = null
        }
        if (!capturedTomussRss.isNullOrBlank()) {
            vault.tomussRssUrl = capturedTomussRss
            vault.tomussExpiredError = false
            vault.tomussEtag = null
            vault.tomussLastModified = null
        }

        // Purge CAS cookies, cache, history & WebStorage immediately
        purgeWebViewCompletely()

        val mailUser = pendingMailUser
        val mailPass = pendingMailPass
        pendingMailUser = null
        pendingMailPass = null
        capturedTomussRawHtml = null

        scope.launch {
            var adeEventsCount = 0
            var mailConnected = false
            var mailError: String? = null

            withContext(Dispatchers.IO) {
                val cache = LocalCacheStore(this@CasSetupActivity)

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
                if (!ics.isNullOrBlank() && ics.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
                    cache.writeAdeIcs(ics)
                    vault.lastSyncAdeMs = System.currentTimeMillis()
                    val parsedEvents = SyncEngine.parseIcsEvents(ics)
                    adeEventsCount = parsedEvents.size
                    SyncEngine.refreshWidgetFromIcs(this@CasSetupActivity, ics)
                }

                if (!capturedTomussRss.isNullOrBlank()) {
                    when (val res = Lyon1HttpClient.fetchLyon1Feed(capturedTomussRss!!)) {
                        is FetchResult.Success -> {
                            cache.writeTomussRss(res.body)
                            val ids = SyncEngine.extractRssItemsSafely(res.body).map { it.key }.toSet()
                            if (ids.isNotEmpty()) cache.writeTomussRssKnownIds(ids)
                            vault.tomussEtag = res.etag
                            vault.tomussLastModified = res.lastModified
                            vault.lastSyncTomussMs = System.currentTimeMillis()
                        }
                        else -> Unit
                    }
                }

                if (enableMailSetup && !mailUser.isNullOrBlank() && !mailPass.isNullOrBlank()) {
                    statusLabel.post {
                        statusLabel.text = "Connexion automatique à la messagerie Lyon 1…"
                    }
                    val mailOutcome = ImapMailClient.testAndSaveCredentials(
                        context = this@CasSetupActivity,
                        rawHost = SecureVault.DEFAULT_MAIL_HOST,
                        port = SecureVault.DEFAULT_MAIL_PORT,
                        username = mailUser,
                        password = mailPass
                    )
                    mailConnected = mailOutcome.ok
                    if (!mailOutcome.ok) {
                        mailError = mailOutcome.error
                    }
                }
            }

            val payload = JSONObject().apply {
                put("ok", capturedAdeUrl != null || capturedTomussRss != null || capturedTomussHtml)
                put("hasAde", !capturedAdeUrl.isNullOrBlank())
                put("adeEventsCount", adeEventsCount)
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
        pendingMailUser = null
        pendingMailPass = null
        capturedTomussRawHtml = null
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
                removeJavascriptInterface("LaDouappCasMail")
                removeJavascriptInterface("LaDouappAdeCapture")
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
        pendingMailUser = null
        pendingMailPass = null
        capturedTomussRawHtml = null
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
    }
}
