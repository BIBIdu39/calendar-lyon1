package com.lyon1.calendar

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.webkit.CookieManager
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
 * Never reads or stores CAS passwords; extracts only the private ADE iCal & Tomuss RSS
 * links (plus initial Tomuss HTML snapshot), saves them in EncryptedSharedPreferences,
 * then immediately purges all cookies, cache, history, and WebStorage.
 */
class CasSetupActivity : AppCompatActivity() {

    private var webView: WebView? = null
    private lateinit var statusLabel: TextView
    private val scope = CoroutineScope(Dispatchers.Main + Job())

    private enum class Stage {
        TOMUSS,
        ADE_DIRECT,
        ADE_PORTAL,
        FINALIZING
    }

    private var stage = Stage.TOMUSS
    private var capturedTomussRss: String? = null
    private var capturedTomussHtml: Boolean = false
    private var capturedAdeUrl: String? = null
    private var isFinishingSetup = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true

        // Start from a completely clean WebView cookie/storage slate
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
            textSize = 14f
            setTextColor(Color.parseColor("#09090B"))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }

        val cancelBtn = Button(this).apply {
            text = "Annuler"
            textSize = 13f
            setOnClickListener {
                abortSetup("Configuration annulée.")
            }
        }

        topBar.addView(statusLabel)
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
            return
        }

        when (stage) {
            Stage.TOMUSS -> {
                if (host == "tomuss.univ-lyon1.fr") {
                    statusLabel.text = "Récupération Tomuss (RSS & notes)…"
                    extractTomussAndProceed(wv)
                }
            }
            Stage.ADE_DIRECT -> {
                if (host == "edt.univ-lyon1.fr" || host == "adelb.univ-lyon1.fr") {
                    statusLabel.text = "Récupération du lien iCal ADE…"
                    extractAdeFromPage(wv, fallbackToPortal = true)
                }
            }
            Stage.ADE_PORTAL -> {
                if (host == "edt.univ-lyon1.fr" || host == "adelb.univ-lyon1.fr") {
                    statusLabel.text = "Analyse du portail ADE…"
                    extractAdeFromPage(wv, fallbackToPortal = false)
                }
            }
            Stage.FINALIZING -> Unit
        }
    }

    private fun extractTomussAndProceed(wv: WebView) {
        // Read-only DOM extraction on tomuss.univ-lyon1.fr (never touches CAS credentials)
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
                return JSON.stringify({ ready: true, rss: rss, html: html });
              } catch (e) {
                return JSON.stringify({ ready: false });
              }
            })();
        """.trimIndent()

        wv.evaluateJavascript(js) { rawResult ->
            if (isFinishingSetup) return@evaluateJavascript
            val parsed = parseJsJson(rawResult) ?: return@evaluateJavascript
            if (!parsed.optBoolean("ready", false)) return@evaluateJavascript

            val html = parsed.optString("html", "")
            val rss = parsed.optString("rss", "").trim()
            if (html.isNotBlank()) {
                LocalCacheStore(this).writeTomussHtml(html)
                capturedTomussHtml = true
            }
            if (rss.isNotBlank() && DomainPolicy.isAllowedLyon1Url(rss)) {
                capturedTomussRss = rss
            }

            stage = Stage.ADE_DIRECT
            statusLabel.text = "Accès à ADE pour récupérer ton agenda…"
            wv.loadUrl(ADE_DIRECT_URL)
        }
    }

    private fun extractAdeFromPage(wv: WebView, fallbackToPortal: Boolean) {
        val js = """
            (function() {
              try {
                var html = document.documentElement ? document.documentElement.outerHTML : '';
                var ics = '';
                var m = html.match(/https?:\/\/(?:edt|adelb)\.univ-lyon1\.fr\/jsp\/custom\/modules\/plannings\/(?:anonymous_cal|direct_cal)\.jsp[^\s"'<>]+/i);
                if (m) ics = m[0].replace(/&amp;/g, '&');
                var resMatch = html.match(/resources=([0-9,]+)/i);
                var projMatch = html.match(/projectId=(\d+)/i);
                return JSON.stringify({
                  ics: ics,
                  resources: resMatch ? resMatch[1] : '',
                  projectId: projMatch ? projMatch[1] : '1'
                });
              } catch (e) {
                return JSON.stringify({ ics: '', resources: '', projectId: '1' });
              }
            })();
        """.trimIndent()

        wv.evaluateJavascript(js) { rawResult ->
            if (isFinishingSetup) return@evaluateJavascript
            val parsed = parseJsJson(rawResult)
            val directIcs = DomainPolicy.normalizeCalendarUrl(parsed?.optString("ics", ""))
            val resources = parsed?.optString("resources", "")?.trim() ?: ""
            val projectId = parsed?.optString("projectId", "1")?.trim()?.ifBlank { "1" } ?: "1"

            val candidate = when {
                DomainPolicy.isAllowedLyon1Url(directIcs) -> directIcs
                resources.isNotBlank() ->
                    "https://edt.univ-lyon1.fr/jsp/custom/modules/plannings/anonymous_cal.jsp?resources=$resources&projectId=$projectId&calType=ical&nbWeeks=16"
                else -> ""
            }

            if (candidate.isNotBlank() && DomainPolicy.isAllowedLyon1Url(candidate)) {
                capturedAdeUrl = candidate
                finalizeAndPurge()
            } else if (fallbackToPortal) {
                stage = Stage.ADE_PORTAL
                wv.loadUrl(ADE_PORTAL_URL)
            } else {
                // Even if ADE link wasn't auto-detected, preserve Tomuss snapshot/RSS and let user complete ADE manually if needed
                finalizeAndPurge()
            }
        }
    }

    private fun finalizeAndPurge() {
        if (isFinishingSetup) return
        isFinishingSetup = true
        stage = Stage.FINALIZING
        statusLabel.text = "Enregistrement chiffré et purge des cookies CAS…"

        val vault = SecureVault(this)
        vault.authMode = "cas_disposable"
        if (!capturedAdeUrl.isNullOrBlank()) {
            vault.adeIcalUrl = capturedAdeUrl
            vault.adeExpiredError = false
        }
        if (!capturedTomussRss.isNullOrBlank()) {
            vault.tomussRssUrl = capturedTomussRss
            vault.tomussExpiredError = false
        }

        // Immediately purge CAS cookies, cache, history & WebStorage
        purgeWebViewCompletely()

        scope.launch {
            withContext(Dispatchers.IO) {
                // Perform immediate initial fetch for extracted public-token feeds while offline cache is fresh
                if (!capturedAdeUrl.isNullOrBlank()) {
                    when (val res = Lyon1HttpClient.fetchLyon1Feed(capturedAdeUrl!!)) {
                        is FetchResult.Success -> {
                            if (res.body.contains("BEGIN:VCALENDAR", ignoreCase = true)) {
                                LocalCacheStore(this@CasSetupActivity).writeAdeIcs(res.body)
                                vault.adeEtag = res.etag
                                vault.adeLastModified = res.lastModified
                                vault.lastSyncAdeMs = System.currentTimeMillis()
                                SyncEngine.refreshWidgetFromIcs(this@CasSetupActivity, res.body)
                            }
                        }
                        else -> Unit
                    }
                }
                if (!capturedTomussRss.isNullOrBlank()) {
                    when (val res = Lyon1HttpClient.fetchLyon1Feed(capturedTomussRss!!)) {
                        is FetchResult.Success -> {
                            LocalCacheStore(this@CasSetupActivity).writeTomussRss(res.body)
                            vault.tomussEtag = res.etag
                            vault.tomussLastModified = res.lastModified
                            vault.lastSyncTomussMs = System.currentTimeMillis()
                        }
                        else -> Unit
                    }
                }
            }

            val payload = JSONObject().apply {
                put("ok", capturedAdeUrl != null || capturedTomussRss != null || capturedTomussHtml)
                put("hasAde", !capturedAdeUrl.isNullOrBlank())
                put("hasTomussRss", !capturedTomussRss.isNullOrBlank())
                put("hasTomussSnapshot", capturedTomussHtml)
            }
            val resultIntent = Intent().putExtra(EXTRA_RESULT_JSON, payload.toString())
            setResult(Activity.RESULT_OK, resultIntent)
            finish()
        }
    }

    private fun abortSetup(message: String) {
        if (isFinishingSetup) return
        isFinishingSetup = true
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
        purgeWebViewCompletely()
        try {
            webView?.destroy()
        } catch (_: Exception) {
        }
        webView = null
        super.onDestroy()
    }

    private fun parseJsJson(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return try {
            // evaluateJavascript double-encodes returned string literals
            val unescaped = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                JSONObject("{\"v\":$raw}").getString("v")
            } else {
                raw
            }
            JSONObject(unescaped)
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        const val EXTRA_RESULT_JSON = "cas_setup_result"
        private const val TOMUSS_LOGIN_URL =
            "https://cas.univ-lyon1.fr/cas/login?service=https%3A%2F%2Ftomuss.univ-lyon1.fr%2F%3Funsafe%3D1"
        private const val ADE_DIRECT_URL = "https://edt.univ-lyon1.fr/direct/index.jsp"
        private const val ADE_PORTAL_URL = "https://edt.univ-lyon1.fr/portal/index.html"
    }
}
