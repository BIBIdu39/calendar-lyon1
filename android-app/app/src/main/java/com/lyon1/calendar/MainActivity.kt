package com.lyon1.calendar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebMessageCompat
import androidx.lifecycle.lifecycleScope
import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.sync.LaDouappSyncWorker
import com.lyon1.calendar.sync.NotificationHelper
import com.lyon1.calendar.sync.SyncEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayInputStream

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingCasCallback: ((String) -> Unit)? = null

    private val casLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val rawJson = result.data?.getStringExtra(CasSetupActivity.EXTRA_RESULT_JSON)
            ?: JSONObject().put("ok", false).put("error", "Configuration interrompue.").toString()

        val cb = pendingCasCallback
        pendingCasCallback = null
        if (cb != null) {
            val parsed = try {
                JSONObject(rawJson)
            } catch (_: Exception) {
                JSONObject().put("ok", false)
            }
            if (result.resultCode == Activity.RESULT_OK && parsed.optBoolean("ok", false)) {
                LaDouappSyncWorker.schedule(this)
                requestPostNotificationsIfNeeded()
            }
            parsed.put("bootstrap", JSONObject(bridge.getBootstrapState()))
            cb(parsed.toString())
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) deliverPendingNotifications()
        refreshNativeState()
    }

    private lateinit var bridge: LaDouappBridge
    private var skipNextResumeRefresh = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isNightMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !isNightMode

        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            setContentView(TextView(this).apply {
                text = "Mets à jour Android System WebView pour ouvrir Douapp."
                gravity = android.view.Gravity.CENTER
                setPadding(32, 32, 32, 32)
            })
            return
        }

        webView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
        }
        setContentView(webView)

        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            loadWithOverviewMode = true
        }

        val assetPathHandler = WebViewAssetLoader.PathHandler { rawPath ->
            val trimmed = rawPath.trimStart('/')
            if (trimmed.contains("..")) return@PathHandler null
            val candidates = when {
                trimmed.isEmpty() || trimmed == "/" -> listOf("index.html")
                else -> listOf(trimmed)
            }
            for (candidate in candidates) {
                try {
                    val stream = assets.open(candidate)
                    val mime = guessMimeType(candidate)
                    val encoding = if (isTextMime(mime)) "UTF-8" else null
                    val headers = mutableMapOf(
                        "Access-Control-Allow-Origin" to DomainPolicy.LOCAL_ASSET_ORIGIN,
                        "X-Content-Type-Options" to "nosniff",
                        "Referrer-Policy" to "no-referrer"
                    )
                    if (mime == "text/html") {
                        headers["Content-Security-Policy"] = "frame-ancestors 'none'"
                    }
                    return@PathHandler WebResourceResponse(mime, encoding, 200, "OK", headers, stream)
                } catch (_: Exception) {
                    // Try next candidate
                }
            }
            null
        }

        val assetLoader = WebViewAssetLoader.Builder()
            .addPathHandler("/", assetPathHandler)
            .build()

        bridge = LaDouappBridge(this, webView)
        WebViewCompat.addWebMessageListener(
            webView, "LaDouappMessages", setOf(DomainPolicy.LOCAL_ASSET_ORIGIN)
        ) { _, message, origin, isMainFrame, _ ->
            if (isMainFrame && origin.toString() == DomainPolicy.LOCAL_ASSET_ORIGIN &&
                message.type == WebMessageCompat.TYPE_STRING
            ) {
                message.data?.let(bridge::onWebMessage)
            }
        }
        webView.webChromeClient = WebChromeClient()

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val url = request?.url
                if (url != null && DomainPolicy.isAllowedAssetUrl(url.toString())) {
                    assetLoader.shouldInterceptRequest(url)?.let { return it }
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(),
                    ByteArrayInputStream(byteArrayOf()))
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                if (!request.isForMainFrame) return true
                if (DomainPolicy.isAllowedAssetUrl(url)) {
                    return false
                }
                if (DomainPolicy.isAllowedGithubReleaseDownloadUrl(url)) {
                    openSafeExternalBrowser(url)
                    return true
                }
                if (request.hasGesture() && DomainPolicy.isSafeExternalBrowserUrl(url)) {
                    openSafeExternalBrowser(url)
                    return true
                }
                SafeLog.w("Blocked external navigation inside main WebView")
                return true
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ return Boolean(window.__douappHandleBack && window.__douappHandleBack()); })()"
                ) { result ->
                    if (result?.trim() == "true") return@evaluateJavascript
                    if (webView.canGoBack()) {
                        webView.goBack()
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
        } else {
            skipNextResumeRefresh = true
            webView.loadUrl("${DomainPolicy.LOCAL_ASSET_ORIGIN}/")
            bridge.prewarmStartupBootstrap()
        }

        // Run Keystore, WorkManager and notification channel setup off the main thread
        // so the WebView begins loading immediately on cold start.
        lifecycleScope.launch(Dispatchers.IO) {
            NotificationHelper.ensureChannels(applicationContext)
            LaDouappSyncWorker.schedule(applicationContext)
            val setupComplete = runCatching { SecureVault(applicationContext).isSetupComplete() }.getOrDefault(false)
            if (setupComplete) {
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        requestPostNotificationsIfNeeded()
                    }
                }
            }
        }
    }

    private fun openSafeExternalBrowser(validatedHttpsUrl: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(validatedHttpsUrl.trim())).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    private fun guessMimeType(path: String): String {
        val lower = path.lowercase()
        return when {
            lower.endsWith(".html") -> "text/html"
            lower.endsWith(".js") || lower.endsWith(".mjs") -> "application/javascript"
            lower.endsWith(".css") -> "text/css"
            lower.endsWith(".json") || lower.endsWith(".webmanifest") -> "application/json"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".woff2") -> "font/woff2"
            lower.endsWith(".woff") -> "font/woff"
            lower.endsWith(".ics") -> "text/calendar"
            else -> "application/octet-stream"
        }
    }

    private fun isTextMime(mime: String): Boolean {
        return mime.startsWith("text/") ||
            mime == "application/javascript" ||
            mime == "application/json" ||
            mime == "image/svg+xml"
    }

    fun launchCasSetup(enableMail: Boolean, onComplete: (String) -> Unit) {
        pendingCasCallback = onComplete
        val intent = Intent(this, CasSetupActivity::class.java).apply {
            putExtra(CasSetupActivity.EXTRA_ENABLE_MAIL, enableMail)
        }
        casLauncher.launch(intent)
    }

    fun requestPostNotificationsIfNeeded(userInitiated: Boolean = false) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED) return
        val preferences = getPreferences(MODE_PRIVATE)
        if (!userInitiated && preferences.getBoolean("notifications_prompted", false)) return
        preferences.edit().putBoolean("notifications_prompted", true).apply()
        notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onResume() {
        super.onResume()
        if (skipNextResumeRefresh) {
            skipNextResumeRefresh = false
        } else {
            refreshNativeState()
        }
        if (NotificationHelper.hasNotificationPermission(this)) deliverPendingNotifications()
    }

    private fun deliverPendingNotifications() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                SyncEngine.deliverPending(applicationContext)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                SafeLog.w("Notifications différées temporairement indisponibles")
            }
        }
    }

    private fun refreshNativeState() {
        if (this::webView.isInitialized && DomainPolicy.isAllowedAssetUrl(webView.url)) {
            webView.evaluateJavascript("window.dispatchEvent(new Event('douapp-native-resume'))", null)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (this::webView.isInitialized) webView.saveState(outState)
    }
}
