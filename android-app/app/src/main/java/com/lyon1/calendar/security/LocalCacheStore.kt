package com.lyon1.calendar.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Offline-first local file cache stored strictly inside app-private filesDir (allowBackup="false").
 */
class LocalCacheStore(private val context: Context) {

    private fun file(name: String): File = File(context.filesDir, name)

    fun readAdeIcs(): String = readText(FILE_ADE_ICS)
    fun writeAdeIcs(ics: String) = writeText(FILE_ADE_ICS, ics)
    fun hasAdeIcs(): Boolean = readAdeIcs().isNotBlank()

    fun readTomussHtml(): String = readText(FILE_TOMUSS_HTML)
    fun writeTomussHtml(html: String) = writeText(FILE_TOMUSS_HTML, html)
    fun hasTomussSnapshot(): Boolean = readTomussHtml().isNotBlank()

    fun readTomussRss(): String = readText(FILE_TOMUSS_RSS)
    fun writeTomussRss(xml: String) = writeText(FILE_TOMUSS_RSS, xml)

    fun readTomussRssKnownIds(): Set<String> {
        val raw = readText(FILE_TOMUSS_RSS_IDS)
        if (raw.isBlank()) return emptySet()
        return raw.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    }

    fun writeTomussRssKnownIds(ids: Set<String>) {
        writeText(FILE_TOMUSS_RSS_IDS, ids.joinToString("\n"))
    }

    fun readSyncState(): String = readText(FILE_SYNC_STATE).ifBlank { "{}" }
    fun writeSyncState(json: String) = writeText(FILE_SYNC_STATE, json)

    fun readMailsJson(): String = readText(FILE_MAIL_JSON).ifBlank { "[]" }
    fun writeMailsJson(json: String) = writeText(FILE_MAIL_JSON, json)
    fun readSentMailsJson(): String = readText(FILE_SENT_MAIL_JSON).ifBlank { "[]" }
    fun writeSentMailsJson(json: String) = writeText(FILE_SENT_MAIL_JSON, json)
    fun clearMails() = synchronized(storageLock) {
        listOf(FILE_MAIL_JSON, FILE_SENT_MAIL_JSON).forEach { name ->
            AtomicFile(file(name)).delete()
            File(context.filesDir, "$name.tmp").delete()
        }
    }

    fun readUiPrefsJson(): String = readText(FILE_UI_PREFS).ifBlank { "{}" }
    fun writeUiPrefsJson(json: String) = writeText(FILE_UI_PREFS, json)

    fun readNotesStateJson(): String = readText(FILE_NOTES_STATE).ifBlank { "{}" }
    fun writeNotesStateJson(json: String) = writeText(FILE_NOTES_STATE, json)

    fun clearAll() = synchronized(storageLock) {
        listOf(
            FILE_ADE_ICS,
            FILE_TOMUSS_HTML,
            FILE_TOMUSS_RSS,
            FILE_TOMUSS_RSS_IDS,
            FILE_MAIL_JSON,
            FILE_SENT_MAIL_JSON,
            FILE_UI_PREFS,
            FILE_NOTES_STATE,
            FILE_SYNC_STATE
        ).forEach { name ->
            AtomicFile(file(name)).delete()
            File(context.filesDir, "$name.tmp").delete()
        }
    }

    private fun readText(name: String): String = synchronized(storageLock) {
        val target = AtomicFile(file(name))
        try {
            val stored = target.readFully()
            if (stored.size >= FORMAT.size &&
                stored.copyOfRange(0, FORMAT.size).contentEquals(FORMAT)
            ) {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                val nonceEnd = FORMAT.size + NONCE_BYTES
                cipher.init(Cipher.DECRYPT_MODE, cacheKey(), GCMParameterSpec(128, stored.copyOfRange(FORMAT.size, nonceEnd)))
                cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
                val content = cipher.doFinal(stored, nonceEnd, stored.size - nonceEnd).toString(Charsets.UTF_8)
                File(context.filesDir, "$name.tmp").delete()
                content
            } else {
                val previous = stored.toString(Charsets.UTF_8)
                writeText(name, previous)
                previous
            }
        } catch (_: Exception) {
            cachedSecretKey = null
            ""
        }
    }

    private fun writeText(name: String, content: String): Boolean = synchronized(storageLock) {
        val target = AtomicFile(file(name))
        val encrypted = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, cacheKey())
            cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
            FORMAT + cipher.iv + cipher.doFinal(content.toByteArray(Charsets.UTF_8))
        } catch (_: Exception) {
            cachedSecretKey = null
            return@synchronized false
        }
        val stream = try {
            target.startWrite()
        } catch (_: Exception) {
            cachedSecretKey = null
            return@synchronized false
        }
        try {
            stream.write(encrypted)
            stream.fd.sync()
            target.finishWrite(stream)
            val committed = target.readFully().contentEquals(encrypted)
            if (committed) File(context.filesDir, "$name.tmp").delete()
            committed
        } catch (_: Exception) {
            target.failWrite(stream)
            false
        }
    }

    private fun cacheKey(): SecretKey {
        cachedSecretKey?.let { return it }
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val resolved = (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build()
                )
                generateKey()
            }
        cachedSecretKey = resolved
        return resolved
    }

    companion object {
        private val storageLock = Any()
        @Volatile
        private var cachedSecretKey: SecretKey? = null
        private val FORMAT = byteArrayOf(68, 79, 85, 65, 80, 80, 1)
        private const val NONCE_BYTES = 12
        private const val KEY_ALIAS = "douapp_cache_v1"
        private const val FILE_SYNC_STATE = "sync_state.json"
        private const val FILE_ADE_ICS = "cache_ade.ics"
        private const val FILE_TOMUSS_HTML = "cache_tomuss_html.txt"
        private const val FILE_TOMUSS_RSS = "cache_tomuss_rss.xml"
        private const val FILE_TOMUSS_RSS_IDS = "cache_tomuss_rss_ids.txt"
        private const val FILE_MAIL_JSON = "cache_mail.json"
        private const val FILE_SENT_MAIL_JSON = "cache_mail_sent.json"
        private const val FILE_UI_PREFS = "ui_prefs.json"
        private const val FILE_NOTES_STATE = "notes_state.json"
    }
}
