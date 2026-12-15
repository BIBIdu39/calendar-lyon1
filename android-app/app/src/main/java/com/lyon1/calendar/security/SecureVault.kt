package com.lyon1.calendar.security

import android.content.Context
import android.content.SharedPreferences
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Hardware-backed encrypted storage (Android Keystore + EncryptedSharedPreferences AES256-GCM)
 * for private feed URLs, ETag/Last-Modified metadata, and optional IMAP mail credentials.
 */
class SecureVault(private val context: Context) {

    private val prefs: SharedPreferences
        get() = getSharedPrefs(context)

    var adeIcalUrl: String?
        get() = prefs.getString(KEY_ADE_ICAL_URL, null)
        set(value) = edit { putStringOrRemove(KEY_ADE_ICAL_URL, value) }

    var tomussRssUrl: String?
        get() = prefs.getString(KEY_TOMUSS_RSS_URL, null)
        set(value) = edit { putStringOrRemove(KEY_TOMUSS_RSS_URL, value) }

    var authMode: String
        get() = prefs.getString(KEY_AUTH_MODE, "") ?: ""
        set(value) = edit { putString(KEY_AUTH_MODE, value) }

    var studentDisplayName: String
        get() = prefs.getString(KEY_STUDENT_NAME, "") ?: ""
        set(value) = edit { putString(KEY_STUDENT_NAME, value) }

    var studentGroup: String
        get() = prefs.getString(KEY_STUDENT_GROUP, "") ?: ""
        set(value) = edit { putString(KEY_STUDENT_GROUP, value) }

    var studentFormation: String
        get() = prefs.getString(KEY_STUDENT_FORMATION, "") ?: ""
        set(value) = edit { putString(KEY_STUDENT_FORMATION, value) }

    var lastAdeDiagnostic: String
        get() = prefs.getString(KEY_LAST_ADE_DIAG, "") ?: ""
        set(value) = edit { putStringOrRemove(KEY_LAST_ADE_DIAG, value) }

    var adeCandidatesJson: String
        get() = prefs.getString(KEY_ADE_CANDIDATES, "[]") ?: "[]"
        set(value) = edit { putString(KEY_ADE_CANDIDATES, value.ifBlank { "[]" }) }

    var adeSelectedResourceId: String
        get() = prefs.getString(KEY_ADE_SELECTED_RES, "") ?: ""
        set(value) = edit { putStringOrRemove(KEY_ADE_SELECTED_RES, value) }

    var adeEtag: String?
        get() = prefs.getString(KEY_ADE_ETAG, null)
        set(value) = edit { putStringOrRemove(KEY_ADE_ETAG, value) }

    var adeLastModified: String?
        get() = prefs.getString(KEY_ADE_LAST_MODIFIED, null)
        set(value) = edit { putStringOrRemove(KEY_ADE_LAST_MODIFIED, value) }

    var tomussEtag: String?
        get() = prefs.getString(KEY_TOMUSS_ETAG, null)
        set(value) = edit { putStringOrRemove(KEY_TOMUSS_ETAG, value) }

    var tomussLastModified: String?
        get() = prefs.getString(KEY_TOMUSS_LAST_MODIFIED, null)
        set(value) = edit { putStringOrRemove(KEY_TOMUSS_LAST_MODIFIED, value) }

    var adeBackoffUntil: Long
        get() = prefs.getLong(KEY_ADE_BACKOFF_UNTIL, 0L)
        set(value) = edit { putLong(KEY_ADE_BACKOFF_UNTIL, value) }

    var adeBackoffStep: Int
        get() = prefs.getInt(KEY_ADE_BACKOFF_STEP, 0)
        set(value) = edit { putInt(KEY_ADE_BACKOFF_STEP, value) }

    var tomussBackoffUntil: Long
        get() = prefs.getLong(KEY_TOMUSS_BACKOFF_UNTIL, 0L)
        set(value) = edit { putLong(KEY_TOMUSS_BACKOFF_UNTIL, value) }

    var tomussBackoffStep: Int
        get() = prefs.getInt(KEY_TOMUSS_BACKOFF_STEP, 0)
        set(value) = edit { putInt(KEY_TOMUSS_BACKOFF_STEP, value) }

    var mailBackoffUntil: Long
        get() = prefs.getLong(KEY_MAIL_BACKOFF_UNTIL, 0L)
        set(value) = edit { putLong(KEY_MAIL_BACKOFF_UNTIL, value) }

    var mailBackoffStep: Int
        get() = prefs.getInt(KEY_MAIL_BACKOFF_STEP, 0)
        set(value) = edit { putInt(KEY_MAIL_BACKOFF_STEP, value) }

    var adeExpiredError: Boolean
        get() = prefs.getBoolean(KEY_ADE_EXPIRED, false)
        set(value) = edit { putBoolean(KEY_ADE_EXPIRED, value) }

    var tomussExpiredError: Boolean
        get() = prefs.getBoolean(KEY_TOMUSS_EXPIRED, false)
        set(value) = edit { putBoolean(KEY_TOMUSS_EXPIRED, value) }

    val mailEnabled: Boolean
        get() = prefs.getBoolean(KEY_MAIL_ENABLED, false)

    val mailHost: String
        get() = prefs.getString(KEY_MAIL_HOST, DEFAULT_MAIL_HOST) ?: DEFAULT_MAIL_HOST

    val mailPort: Int
        get() = prefs.getInt(KEY_MAIL_PORT, DEFAULT_MAIL_PORT)

    val mailUsername: String?
        get() = prefs.getString(KEY_MAIL_USERNAME, null)

    internal class MailCredentials(val username: String, val password: String)

    internal fun readMailCredentials(): MailCredentials? {
        if (!mailEnabled) return null
        val username = mailUsername?.takeUnless { it.isBlank() } ?: return null
        val password = prefs.getString(KEY_MAIL_PASSWORD, null)?.takeUnless { it.isBlank() } ?: return null
        return MailCredentials(username, password)
    }

    var mailFromAddress: String?
        get() = prefs.getString(KEY_MAIL_FROM_ADDRESS, null)
        set(value) = edit { putStringOrRemove(KEY_MAIL_FROM_ADDRESS, value) }

    var smtpHost: String
        get() = prefs.getString(KEY_SMTP_HOST, DEFAULT_SMTP_HOST) ?: DEFAULT_SMTP_HOST
        set(value) = edit { putString(KEY_SMTP_HOST, value) }

    var smtpPort: Int
        get() = prefs.getInt(KEY_SMTP_PORT, DEFAULT_SMTP_PORT)
        set(value) = edit { putInt(KEY_SMTP_PORT, value) }

    var lastSyncAdeMs: Long
        get() = prefs.getLong(KEY_LAST_SYNC_ADE, 0L)
        set(value) = edit { putLong(KEY_LAST_SYNC_ADE, value) }

    var lastSyncTomussMs: Long
        get() = prefs.getLong(KEY_LAST_SYNC_TOMUSS, 0L)
        set(value) = edit { putLong(KEY_LAST_SYNC_TOMUSS, value) }

    var lastSyncMailMs: Long
        get() = prefs.getLong(KEY_LAST_SYNC_MAIL, 0L)
        set(value) = edit { putLong(KEY_LAST_SYNC_MAIL, value) }

    var lastUpdateCheckMs: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK, 0L)
        set(value) = edit { putLong(KEY_LAST_UPDATE_CHECK, value) }

    var syncIntervalMinutes: Int
        get() = prefs.getInt(KEY_SYNC_INTERVAL_MIN, DEFAULT_SYNC_INTERVAL_MIN).coerceIn(15, 120)
        set(value) = edit { putInt(KEY_SYNC_INTERVAL_MIN, value.coerceIn(15, 120)) }

    var quietHoursEnabled: Boolean
        get() = prefs.getBoolean(KEY_QUIET_HOURS_ENABLED, false)
        set(value) = edit { putBoolean(KEY_QUIET_HOURS_ENABLED, value) }

    fun isSetupComplete(): Boolean {
        return !adeIcalUrl.isNullOrBlank() ||
            !tomussRssUrl.isNullOrBlank() ||
            LocalCacheStore(context).hasTomussSnapshot() ||
            LocalCacheStore(context).hasAdeIcs()
    }

    fun saveMailConfiguration(host: String, port: Int, username: String, password: String, fromAddress: String?) {
        edit {
            putString(KEY_MAIL_HOST, host)
            putInt(KEY_MAIL_PORT, port)
            putString(KEY_MAIL_USERNAME, username)
            putString(KEY_MAIL_PASSWORD, password)
            putStringOrRemove(KEY_MAIL_FROM_ADDRESS, fromAddress)
            putBoolean(KEY_MAIL_ENABLED, true)
            putInt(KEY_MAIL_BACKOFF_STEP, 0)
            putLong(KEY_MAIL_BACKOFF_UNTIL, 0L)
            putLong(KEY_LAST_SYNC_MAIL, System.currentTimeMillis())
        }
    }

    fun clearMailOnly(): Boolean {
        val removed = runCatching {
            prefs.edit()
                .remove(KEY_MAIL_ENABLED)
                .remove(KEY_MAIL_HOST)
                .remove(KEY_MAIL_PORT)
                .remove(KEY_MAIL_USERNAME)
                .remove(KEY_MAIL_PASSWORD)
                .remove(KEY_MAIL_FROM_ADDRESS)
                .remove(KEY_SMTP_HOST)
                .remove(KEY_SMTP_PORT)
                .remove(KEY_MAIL_BACKOFF_UNTIL)
                .remove(KEY_MAIL_BACKOFF_STEP)
                .remove(KEY_LAST_SYNC_MAIL)
                .commit()
        }.getOrDefault(false)
        LocalCacheStore(context).clearMails()
        return removed
    }

    fun clearAll(): Boolean {
        val removed = synchronized(vaultLock) {
            val cleared = runCatching { prefs.edit().clear().commit() }.getOrDefault(false)
            if (cleared) {
                true
            } else {
                cachedPrefs = null
                runCatching { context.applicationContext.deleteSharedPreferences(VAULT_FILE_NAME) }.getOrDefault(false)
            }
        }
        LocalCacheStore(context).clearAll()
        context.getSharedPreferences("calendar_widget", Context.MODE_PRIVATE).edit().clear().apply()
        purgeWebViewSessionData()
        return removed
    }

    private fun edit(block: SharedPreferences.Editor.() -> Unit) {
        prefs.edit().apply(block).apply()
    }

    private fun SharedPreferences.Editor.putStringOrRemove(key: String, value: String?) {
        if (value.isNullOrBlank()) {
            remove(key)
        } else {
            putString(key, value.trim())
        }
    }

    companion object {
        private val vaultLock = Any()
        @Volatile
        private var cachedPrefs: SharedPreferences? = null

        private fun getSharedPrefs(context: Context): SharedPreferences {
            cachedPrefs?.let { return it }
            return synchronized(vaultLock) {
                cachedPrefs?.let { return it }
                val appCtx = context.applicationContext
                val masterKey = MasterKey.Builder(appCtx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                val created = EncryptedSharedPreferences.create(
                    appCtx,
                    VAULT_FILE_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
                cachedPrefs = created
                created
            }
        }

        private const val VAULT_FILE_NAME = "ladouapp_secure_vault"
        const val DEFAULT_MAIL_HOST = "accesbv.univ-lyon1.fr"
        const val DEFAULT_MAIL_PORT = 993
        const val DEFAULT_SMTP_HOST = "smtpbv.univ-lyon1.fr"
        const val DEFAULT_SMTP_PORT = 587
        const val DEFAULT_SYNC_INTERVAL_MIN = 15

        private const val KEY_ADE_ICAL_URL = "ade_ical_url"
        private const val KEY_TOMUSS_RSS_URL = "tomuss_rss_url"
        private const val KEY_AUTH_MODE = "auth_mode"
        private const val KEY_STUDENT_NAME = "student_display_name"
        private const val KEY_STUDENT_GROUP = "student_group"
        private const val KEY_STUDENT_FORMATION = "student_formation"
        private const val KEY_LAST_ADE_DIAG = "last_ade_diagnostic"
        private const val KEY_ADE_CANDIDATES = "ade_candidates_json"
        private const val KEY_ADE_SELECTED_RES = "ade_selected_resource_id"
        private const val KEY_ADE_ETAG = "ade_etag"
        private const val KEY_ADE_LAST_MODIFIED = "ade_last_modified"
        private const val KEY_TOMUSS_ETAG = "tomuss_etag"
        private const val KEY_TOMUSS_LAST_MODIFIED = "tomuss_last_modified"
        private const val KEY_ADE_BACKOFF_UNTIL = "ade_backoff_until"
        private const val KEY_ADE_BACKOFF_STEP = "ade_backoff_step"
        private const val KEY_TOMUSS_BACKOFF_UNTIL = "tomuss_backoff_until"
        private const val KEY_TOMUSS_BACKOFF_STEP = "tomuss_backoff_step"
        private const val KEY_MAIL_BACKOFF_UNTIL = "mail_backoff_until"
        private const val KEY_MAIL_BACKOFF_STEP = "mail_backoff_step"
        private const val KEY_ADE_EXPIRED = "ade_expired_error"
        private const val KEY_TOMUSS_EXPIRED = "tomuss_expired_error"
        private const val KEY_MAIL_ENABLED = "mail_enabled"
        private const val KEY_MAIL_HOST = "mail_host"
        private const val KEY_MAIL_PORT = "mail_port"
        private const val KEY_MAIL_USERNAME = "mail_username"
        private const val KEY_MAIL_PASSWORD = "mail_password"
        private const val KEY_MAIL_FROM_ADDRESS = "mail_from_address"
        private const val KEY_SMTP_HOST = "smtp_host"
        private const val KEY_SMTP_PORT = "smtp_port"
        private const val KEY_LAST_SYNC_ADE = "last_sync_ade"
        private const val KEY_LAST_SYNC_TOMUSS = "last_sync_tomuss"
        private const val KEY_LAST_SYNC_MAIL = "last_sync_mail"
        private const val KEY_LAST_UPDATE_CHECK = "last_update_check_ms"
        private const val KEY_SYNC_INTERVAL_MIN = "sync_interval_minutes"
        private const val KEY_QUIET_HOURS_ENABLED = "quiet_hours_enabled"

        fun purgeWebViewSessionData(afterCookieRemoval: (() -> Unit)? = null) {
            runCatching { WebStorage.getInstance().deleteAllData() }
            val removalStarted = runCatching {
                val cookies = CookieManager.getInstance()
                if (afterCookieRemoval == null) {
                    cookies.removeAllCookies(null)
                    cookies.flush()
                } else {
                    cookies.removeAllCookies {
                        runCatching { cookies.flush() }
                        afterCookieRemoval()
                    }
                }
            }.isSuccess
            if (!removalStarted) afterCookieRemoval?.invoke()
        }
    }
}
