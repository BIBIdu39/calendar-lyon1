package com.lyon1.calendar.security

import android.content.Context
import java.io.File

/**
 * Offline-first local file cache stored strictly inside app-private filesDir (allowBackup="false").
 */
class LocalCacheStore(private val context: Context) {

    private fun file(name: String): File = File(context.filesDir, name)

    fun readAdeIcs(): String = readText(FILE_ADE_ICS)
    fun writeAdeIcs(ics: String) = writeText(FILE_ADE_ICS, ics)
    fun hasAdeIcs(): Boolean = file(FILE_ADE_ICS).let { it.exists() && it.length() > 0 }

    fun readTomussHtml(): String = readText(FILE_TOMUSS_HTML)
    fun writeTomussHtml(html: String) = writeText(FILE_TOMUSS_HTML, html)
    fun hasTomussSnapshot(): Boolean = file(FILE_TOMUSS_HTML).let { it.exists() && it.length() > 0 }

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

    fun readMailsJson(): String = readText(FILE_MAIL_JSON).ifBlank { "[]" }
    fun writeMailsJson(json: String) = writeText(FILE_MAIL_JSON, json)
    fun readSentMailsJson(): String = readText(FILE_SENT_MAIL_JSON).ifBlank { "[]" }
    fun writeSentMailsJson(json: String) = writeText(FILE_SENT_MAIL_JSON, json)
    fun clearMails() {
        file(FILE_MAIL_JSON).delete()
        file(FILE_SENT_MAIL_JSON).delete()
    }

    fun readUiPrefsJson(): String = readText(FILE_UI_PREFS).ifBlank { "{}" }
    fun writeUiPrefsJson(json: String) = writeText(FILE_UI_PREFS, json)

    fun readNotesStateJson(): String = readText(FILE_NOTES_STATE).ifBlank { "{}" }
    fun writeNotesStateJson(json: String) = writeText(FILE_NOTES_STATE, json)

    fun clearAll() {
        listOf(
            FILE_ADE_ICS,
            FILE_TOMUSS_HTML,
            FILE_TOMUSS_RSS,
            FILE_TOMUSS_RSS_IDS,
            FILE_MAIL_JSON,
            FILE_SENT_MAIL_JSON,
            FILE_UI_PREFS,
            FILE_NOTES_STATE
        ).forEach { file(it).delete() }
    }

    private fun readText(name: String): String {
        return try {
            val f = file(name)
            if (f.exists()) f.readText(Charsets.UTF_8) else ""
        } catch (_: Exception) {
            ""
        }
    }

    private fun writeText(name: String, content: String) {
        try {
            val tmp = File(context.filesDir, "$name.tmp")
            tmp.writeText(content, Charsets.UTF_8)
            tmp.renameTo(file(name))
        } catch (_: Exception) {
        }
    }

    companion object {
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
