package com.lyon1.calendar

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.webkit.WebViewAssetLoader
import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.sync.LaDouappSyncWorker
import com.lyon1.calendar.sync.NotificationHelper
import org.json.JSONObject

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingCasCallback: ((String) -> Unit)? = null
    @Volatile
    private var bridgeOriginTrusted: Boolean = true

    fun isBridgeOriginTrusted(): Boolean = bridgeOriginTrusted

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
                requestPostNotificationsIfNeeded()
            }
            parsed.put("bootstrap", JSONObject(bridge.getBootstrapState()))
            cb(parsed.toString())
        }
    }

    private val notifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private lateinit var bridge: LaDouappBridge

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = true

        NotificationHelper.ensureChannels(this)
        LaDouappSyncWorker.schedule(this, forceUpdate = true)
        if (SecureVault(this).isSetupComplete()) {
            requestPostNotificationsIfNeeded()
        }

        webView = WebView(this)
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
            @Suppress("DEPRECATION")
            setGeolocationEnabled(false)
            @Suppress("DEPRECATION")
            saveFormData = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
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
                    val headers = mapOf(
                        "Access-Control-Allow-Origin" to DomainPolicy.LOCAL_ASSET_ORIGIN,
                        "X-Content-Type-Options" to "nosniff",
                        "Referrer-Policy" to "no-referrer",
                        "X-Frame-Options" to "DENY"
                    )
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
        webView.addJavascriptInterface(bridge, "LaDouappNative")
        webView.webChromeClient = WebChromeClient()

        webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                val trusted = DomainPolicy.isAllowedAssetUrl(url)
                bridgeOriginTrusted = trusted
                if (!trusted && !url.isNullOrBlank()) {
                    SafeLog.w("Stopped untrusted navigation inside main WebView")
                    view?.stopLoading()
                    view?.loadUrl("${DomainPolicy.LOCAL_ASSET_ORIGIN}/")
                }
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                val uri = request?.url ?: return null
                val urlStr = uri.toString()
                if (DomainPolicy.isAllowedAssetUrl(urlStr)) {
                    return assetLoader.shouldInterceptRequest(uri)
                }
                val scheme = uri.scheme?.lowercase()
                if (scheme == "http" || scheme == "https" || scheme == "file" || scheme == "content") {
                    SafeLog.w("Blocked external subresource request inside main WebView")
                    return WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        403,
                        "Forbidden",
                        mapOf("X-Content-Type-Options" to "nosniff"),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
                return null
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return true
                if (DomainPolicy.isAllowedAssetUrl(url)) {
                    return false
                }
                if (DomainPolicy.isSafeExternalBrowserUrl(url)) {
                    openInSystemBrowser(url)
                    return true
                }
                SafeLog.w("Blocked unsafe navigation inside main WebView")
                return true
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                webView.evaluateJavascript(
                    "(function(){ return Boolean(window.__douappHandleBack && window.__douappHandleBack()); })()"
                ) { result ->
                    if (result == "true") return@evaluateJavascript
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
            webView.loadUrl("${DomainPolicy.LOCAL_ASSET_ORIGIN}/")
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

    fun requestPostNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    fun openInSystemBrowser(url: String) {
        if (!DomainPolicy.isSafeExternalBrowserUrl(url)) {
            SafeLog.w("Blocked unsafe external browser URL")
            return
        }
        try {
            val parsedUri = Uri.parse(url)
            val intent = Intent(Intent.ACTION_VIEW, parsedUri).apply {
                if (parsedUri.scheme.equals("http", ignoreCase = true) ||
                    parsedUri.scheme.equals("https", ignoreCase = true)
                ) {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    override fun onDestroy() {
        bridgeOriginTrusted = false
        try {
            webView.removeJavascriptInterface("LaDouappNative")
            webView.stopLoading()
            webView.destroy()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
