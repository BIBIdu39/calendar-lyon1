package com.lyon1.calendar.mail

import android.content.Context
import com.lyon1.calendar.security.DomainPolicy
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import jakarta.mail.FetchProfile
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.UIDFolder
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeUtility
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.TimeZone

data class MailSyncOutcome(
    val ok: Boolean,
    val messagesJson: String = "[]",
    val newMessages: List<MailSummary> = emptyList(),
    val error: String? = null,
    val isServerOrRateError: Boolean = false
)

data class MailSummary(
    val uid: Long,
    val subject: String,
    val from: String
)

/**
 * Direct IMAP over strict TLS client (no TrustManager bypass) for Lyon 1 Zimbra.
 * Credentials are read exclusively from Android Keystore / EncryptedSharedPreferences.
 */
object ImapMailClient {

    private const val MAX_MESSAGES = 30
    private const val MAX_BODY_CHARS = 12000

    fun testAndSaveCredentials(
        context: Context,
        rawHost: String,
        port: Int,
        username: String,
        password: String
    ): MailSyncOutcome {
        val host = rawHost.trim().ifBlank { SecureVault.DEFAULT_MAIL_HOST }
        if (!DomainPolicy.isAllowedLyon1Host(host)) {
            return MailSyncOutcome(
                ok = false,
                error = "Seuls les serveurs officiels *.univ-lyon1.fr sont autorisés."
            )
        }
        val cleanUser = username.trim()
        if (cleanUser.isBlank() || password.isEmpty()) {
            return MailSyncOutcome(ok = false, error = "Identifiant et mot de passe requis.")
        }
        val safePort = if (port in 1..65535) port else SecureVault.DEFAULT_MAIL_PORT

        val result = fetchInboxInternal(host, safePort, cleanUser, password, cachedByUid = emptyMap())
        if (!result.ok) {
            return result
        }

        val vault = SecureVault(context)
        vault.mailHost = host
        vault.mailPort = safePort
        vault.mailUsername = cleanUser
        vault.mailPassword = password
        vault.mailEnabled = true
        vault.mailBackoffStep = 0
        vault.mailBackoffUntil = 0L
        vault.lastSyncMailMs = System.currentTimeMillis()

        LocalCacheStore(context).writeMailsJson(result.messagesJson)
        return result
    }

    fun fetchInboxAndDiff(context: Context): MailSyncOutcome {
        val vault = SecureVault(context)
        if (!vault.mailEnabled) {
            return MailSyncOutcome(ok = false, error = "Messagerie non configurée.")
        }
        val host = vault.mailHost
        val port = vault.mailPort
        val user = vault.mailUsername
        val pass = vault.mailPassword
        if (user.isNullOrBlank() || pass.isNullOrBlank() || !DomainPolicy.isAllowedLyon1Host(host)) {
            return MailSyncOutcome(ok = false, error = "Identifiants mail manquants ou hôte invalide.")
        }

        val cache = LocalCacheStore(context)
        val cachedByUid = parseCachedMessagesByUid(cache.readMailsJson())
        val outcome = fetchInboxInternal(host, port, user, pass, cachedByUid)
        if (outcome.ok) {
            cache.writeMailsJson(outcome.messagesJson)
            vault.lastSyncMailMs = System.currentTimeMillis()
            vault.mailBackoffStep = 0
            vault.mailBackoffUntil = 0L
        }
        return outcome
    }

    private fun fetchInboxInternal(
        host: String,
        port: Int,
        username: String,
        password: String,
        cachedByUid: Map<Long, JSONObject>
    ): MailSyncOutcome {
        val props = Properties().apply {
            put("mail.store.protocol", "imaps")
            put("mail.imaps.host", host)
            put("mail.imaps.port", port.toString())
            put("mail.imaps.ssl.enable", "true")
            put("mail.imaps.ssl.checkserveridentity", "true")
            put("mail.imaps.connectiontimeout", "10000")
            put("mail.imaps.timeout", "12000")
            put("mail.imaps.writetimeout", "10000")
            put("mail.imaps.partialfetch", "true")
            put("mail.imaps.fetchsize", "131072")
            put("mail.imaps.peek", "true")
        }

        var store: jakarta.mail.Store? = null
        var inbox: Folder? = null
        return try {
            val session = Session.getInstance(props)
            store = session.getStore("imaps")
            store.connect(host, port, username, password)

            inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_ONLY)

            val total = inbox.messageCount
            if (total <= 0) {
                return MailSyncOutcome(ok = true, messagesJson = "[]")
            }

            val start = maxOf(1, total - MAX_MESSAGES + 1)
            val messages = inbox.getMessages(start, total)
            val uidFolder = inbox as? UIDFolder

            // Batch-fetch UID, ENVELOPE and FLAGS for all messages in ONE IMAP round-trip
            val headerProfile = FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(FetchProfile.Item.FLAGS)
                if (uidFolder != null) {
                    add(UIDFolder.FetchProfileItem.UID)
                }
            }
            try {
                inbox.fetch(messages, headerProfile)
            } catch (_: Exception) {
                // Continue gracefully if server doesn't support full batch profile
            }

            // Identify only uncached messages so we NEVER re-download already-cached bodies
            val uidByMsgNum = HashMap<Int, Long>(messages.size)
            val uncachedMessages = ArrayList<Message>()
            for (msg in messages) {
                val uid = try {
                    uidFolder?.getUID(msg) ?: msg.messageNumber.toLong()
                } catch (_: Exception) {
                    msg.messageNumber.toLong()
                }
                uidByMsgNum[msg.messageNumber] = uid
                val cached = cachedByUid[uid]
                val hasCachedBody = cached != null && (
                    cached.optString("body", "").isNotEmpty() ||
                        cached.optString("snippet", "").isNotEmpty()
                    )
                if (!hasCachedBody) {
                    uncachedMessages.add(msg)
                }
            }

            if (uncachedMessages.isNotEmpty()) {
                val contentProfile = FetchProfile().apply {
                    add(FetchProfile.Item.CONTENT_INFO)
                }
                try {
                    inbox.fetch(uncachedMessages.toTypedArray(), contentProfile)
                } catch (_: Exception) {
                    // Continue gracefully
                }
            }

            val jsonArray = JSONArray()
            val newMails = mutableListOf<MailSummary>()
            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }

            for (msg in messages.reversed()) {
                try {
                    val uid = uidByMsgNum[msg.messageNumber] ?: msg.messageNumber.toLong()
                    val cached = cachedByUid[uid]
                    val subject = safeDecodeText(msg.subject)
                        ?: cached?.optString("subject", "(Sans objet)")
                        ?: "(Sans objet)"
                    val from = formatSender(msg)
                    val date = msg.receivedDate ?: msg.sentDate ?: Date(0)
                    val seen = try {
                        msg.isSet(Flags.Flag.SEEN)
                    } catch (_: Exception) {
                        cached?.optBoolean("seen", false) ?: false
                    }

                    val bodyText: String
                    val snippet: String
                    if (cached != null && (cached.optString("body", "").isNotEmpty() || cached.optString("snippet", "").isNotEmpty())) {
                        bodyText = cached.optString("body", "")
                        snippet = cached.optString("snippet", "")
                    } else {
                        bodyText = extractPlainTextSafely(msg)
                        snippet = bodyText
                            .replace(Regex("\\s+"), " ")
                            .trim()
                            .take(160)
                    }

                    val obj = JSONObject().apply {
                        put("uid", uid)
                        put("subject", subject)
                        put("from", from)
                        put("dateIso", isoFormat.format(date))
                        put("seen", seen)
                        put("snippet", snippet)
                        put("body", bodyText)
                    }
                    jsonArray.put(obj)

                    if (cachedByUid.isNotEmpty() && !cachedByUid.containsKey(uid) && !seen) {
                        newMails.add(MailSummary(uid = uid, subject = subject, from = from))
                    }
                } catch (_: Exception) {
                    // Defensive parsing: skip malformed message without crashing
                }
            }

            MailSyncOutcome(
                ok = true,
                messagesJson = jsonArray.toString(),
                newMessages = newMails
            )
        } catch (e: jakarta.mail.AuthenticationFailedException) {
            SafeLog.w("IMAP authentication failed")
            MailSyncOutcome(
                ok = false,
                error = "Identifiant ou mot de passe messagerie refusé par le serveur Lyon 1.",
                isServerOrRateError = false
            )
        } catch (e: Exception) {
            SafeLog.w("IMAP connection error: ${e.javaClass.simpleName}")
            MailSyncOutcome(
                ok = false,
                error = "Impossible de joindre le serveur mail ($host).",
                isServerOrRateError = true
            )
        } finally {
            try {
                if (inbox?.isOpen == true) inbox.close(false)
            } catch (_: Exception) {
            }
            try {
                store?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun parseCachedMessagesByUid(json: String): Map<Long, JSONObject> {
        return try {
            val arr = JSONArray(json)
            val map = HashMap<Long, JSONObject>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val uid = obj.optLong("uid", -1L)
                if (uid >= 0L) map[uid] = obj
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun formatSender(msg: Message): String {
        return try {
            val first = msg.from?.firstOrNull()
            if (first is InternetAddress) {
                val personal = safeDecodeText(first.personal)
                if (!personal.isNullOrBlank()) personal else (first.address ?: "Expéditeur inconnu")
            } else {
                safeDecodeText(first?.toString()) ?: "Expéditeur inconnu"
            }
        } catch (_: Exception) {
            "Expéditeur inconnu"
        }
    }

    private fun safeDecodeText(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return try {
            MimeUtility.decodeText(raw).trim()
        } catch (_: Exception) {
            raw.trim()
        }
    }

    private fun extractPlainTextSafely(part: Part): String {
        return try {
            when {
                part.isMimeType("text/plain") -> {
                    (part.content as? String)?.trim()?.take(MAX_BODY_CHARS) ?: ""
                }
                part.isMimeType("text/html") -> {
                    val html = (part.content as? String) ?: ""
                    stripHtml(html).take(MAX_BODY_CHARS)
                }
                part.isMimeType("multipart/*") -> {
                    val mp = part.content as? Multipart ?: return ""
                    var htmlFallback = ""
                    for (i in 0 until mp.count) {
                        val bp = mp.getBodyPart(i)
                        if (bp.isMimeType("text/plain")) {
                            val txt = extractPlainTextSafely(bp)
                            if (txt.isNotBlank()) return txt
                        } else if (bp.isMimeType("text/html") && htmlFallback.isEmpty()) {
                            htmlFallback = extractPlainTextSafely(bp)
                        } else if (bp.isMimeType("multipart/*")) {
                            val nested = extractPlainTextSafely(bp)
                            if (nested.isNotBlank()) return nested
                        }
                    }
                    htmlFallback
                }
                else -> ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun stripHtml(html: String): String {
        return html
            .replace(Regex("(?is)<style.*?>.*?</style>"), " ")
            .replace(Regex("(?is)<script.*?>.*?</script>"), " ")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(p|div|li|tr|h[1-6])>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace(Regex("[ \\t\\x0B\\f\\r]+"), " ")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }
}
