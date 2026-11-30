package com.lyon1.calendar.sync

import android.content.Context
import com.lyon1.calendar.security.LocalCacheStore
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

internal class NotificationJournal(private val cache: LocalCacheStore) {
    private val state = JSONObject(cache.readSyncState())

    fun cursor(service: String, source: String): JSONObject? =
        state.optJSONObject(service)?.takeIf { it.optString("source") == fingerprint(source) }
            ?.optJSONObject("cursor")

    fun record(
        service: String,
        source: String,
        cursor: JSONObject,
        alert: Alert? = null
    ): Boolean {
        val sourceId = fingerprint(source)
        val previous = state.optJSONObject(service)?.takeIf { it.optString("source") == sourceId }
        val queue = previous?.optJSONArray("pending") ?: JSONArray()
        val now = System.currentTimeMillis()
        val active = pending(queue, now).toMutableList()
        val key = alert?.let { fingerprint(it.key) }
        if (alert != null && previous?.optString("latest") != key && active.none { it.optString("key") == key }) {
            active.add(JSONObject().apply {
                put("key", key)
                put("channel", alert.channel)
                put("title", alert.title)
                put("body", alert.body)
                put("time", now)
            })
        }
        val next = JSONObject().apply {
            put("source", sourceId)
            put("cursor", cursor)
            put("latest", key ?: previous?.optString("latest"))
            put("posted", previous?.optInt("posted") ?: 0)
            put("pending", JSONArray(active.takeLast(8)))
        }
        val oldEntry = state.optJSONObject(service)
        if (next.toString() == oldEntry?.toString()) return true
        state.put(service, next)
        if (cache.writeSyncState(state.toString())) return true
        if (oldEntry == null) state.remove(service) else state.put(service, oldEntry)
        return false
    }

    fun deliver(context: Context, service: String, source: String) {
        val entry = state.optJSONObject(service) ?: return
        if (entry.optString("source") != fingerprint(source)) return

        val original = entry.optJSONArray("pending") ?: return
        if (original.length() == 0) return
        val queued = pending(original, System.currentTimeMillis())
        val stillPending = JSONArray()
        var posted = entry.optInt("posted")
        for (alert in queued) {
            val id = alert.getString("key").take(7).toInt(16) + 10_000
            if (NotificationHelper.notify(
                    context, alert.getString("channel"), id, alert.getString("title"),
                    alert.getString("body"), onlyAlertOnce = true
                )
            ) {
                if (posted != 0 && posted != id) NotificationHelper.cancel(context, posted)
                posted = id
            } else {
                stillPending.put(alert)
            }
        }
        if (stillPending.length() == original.length()) return
        entry.put("posted", posted)
        entry.put("pending", stillPending)
        cache.writeSyncState(state.toString())
    }

    fun clear(context: Context, service: String) {
        val entry = state.remove(service) as? JSONObject ?: return
        val posted = entry.optInt("posted")
        if (posted != 0) NotificationHelper.cancel(context, posted)
        cache.writeSyncState(state.toString())
    }

    fun rebase(context: Context, service: String, source: String) {
        clear(context, service)
        record(service, source, JSONObject().put("rebase", true))
    }

    private fun pending(array: JSONArray, now: Long): List<JSONObject> =
        (0 until array.length()).mapNotNull(array::optJSONObject)
            .filter { now - it.optLong("time") < 24 * 60 * 60 * 1000L }

    data class Alert(val key: String, val channel: String, val title: String, val body: String)

    companion object {
        fun fingerprint(value: String): String = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }
}
