package com.lyon1.calendar.mail

import android.content.Context
import com.lyon1.calendar.security.LocalCacheStore
import com.lyon1.calendar.security.SafeLog
import com.lyon1.calendar.security.SecureVault
import com.lyon1.calendar.sync.NotificationJournal
import jakarta.mail.FetchProfile
import jakarta.mail.Flags
import jakarta.mail.Folder
import jakarta.mail.Message
import jakarta.mail.Multipart
import jakarta.mail.Part
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.UIDFolder
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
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
    val uidValidity: Long = 0L,
    val highestUid: Long = 0L,
    val cachedHighestUid: Long = 0L,
    val isAuthError: Boolean = false,
    val detectedFromAddress: String? = null,
    val hasMore: Boolean = false,
    val error: String? = null,
    val isServerOrRateError: Boolean = false
)

data class MailSendOutcome(
    val ok: Boolean,
    val fromAddress: String? = null,
    val error: String? = null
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

    private const val MAIL_FORMAT_VERSION = 2

    private fun isImapEndpoint(host: String, port: Int): Boolean =
        host.equals(SecureVault.DEFAULT_MAIL_HOST, ignoreCase = true) && port == SecureVault.DEFAULT_MAIL_PORT

    private fun imapProperties(host: String, port: Int) = Properties().apply {
        put("mail.store.protocol", "imaps")
        put("mail.imaps.host", host)
        put("mail.imaps.port", port.toString())
        put("mail.imaps.ssl.enable", "true")
        put("mail.imaps.ssl.checkserveridentity", "true")
        put("mail.imaps.auth.mechanisms", "PLAIN LOGIN")
    }

    private const val MAX_MESSAGES = 100
    private const val OLDER_BATCH_SIZE = 100
    private const val MAX_BODY_CHARS = 12000

    fun testAndSaveCredentials(
        context: Context,
        rawHost: String,
        port: Int,
        username: String,
        password: String,
        beforeSave: () -> Unit = {}
    ): MailSyncOutcome {
        val host = rawHost.trim().lowercase(Locale.ROOT).ifBlank { SecureVault.DEFAULT_MAIL_HOST }
        if (!isImapEndpoint(host, port)) {
            return MailSyncOutcome(
                ok = false,
                error = "Serveur IMAP Lyon 1 non autorisé."
            )
        }
        val cleanUser = username.trim()
        if (cleanUser.isBlank() || password.isEmpty()) {
            return MailSyncOutcome(ok = false, error = "Identifiant et mot de passe requis.")
        }
        val safePort = SecureVault.DEFAULT_MAIL_PORT

        val result = fetchInboxInternal(host, safePort, cleanUser, password, previousCache = emptyMap())
        if (!result.ok) {
            return result
        }

        beforeSave()
        val vault = SecureVault(context)
        val cache = LocalCacheStore(context)
        val accountChanged = vault.mailUsername != cleanUser || vault.mailHost != host || vault.mailPort != safePort
        if (accountChanged) {
            NotificationJournal(cache).clear(context, "mail")
            cache.clearMails()
        }
        if (!cache.writeMailsJson(result.messagesJson)) {
            return MailSyncOutcome(ok = false, error = "Impossible d’enregistrer la messagerie.")
        }
        val fromAddress = result.detectedFromAddress?.takeIf { it.isNotBlank() }
            ?: cleanUser.takeIf { it.contains("@") }
            ?: vault.mailFromAddress.takeUnless { accountChanged }
        vault.saveMailConfiguration(host, safePort, cleanUser, password, fromAddress)

        return result
    }

    fun fetchInboxAndDiff(context: Context, knownValidity: Long): MailSyncOutcome {
        val vault = SecureVault(context)
        if (!vault.mailEnabled) {
            return MailSyncOutcome(ok = false, error = "Messagerie non configurée.")
        }
        val host = vault.mailHost
        val port = vault.mailPort
        val credentials = vault.readMailCredentials()
        if (credentials == null || !isImapEndpoint(host, port)) {
            return MailSyncOutcome(ok = false, error = "Identifiants mail manquants ou hôte invalide.")
        }

        val cache = LocalCacheStore(context)
        val cachedByUid = parseCachedMessagesByUid(cache.readMailsJson())
        return fetchInboxInternal(host, port, credentials.username, credentials.password, cachedByUid, knownValidity)
            .copy(cachedHighestUid = cachedByUid.keys.maxOrNull() ?: 0L)
    }

    fun sendMail(
        context: Context,
        toRaw: String,
        subject: String,
        body: String,
        customFrom: String? = null
    ): MailSendOutcome {
        val vault = SecureVault(context)
        if (!vault.mailEnabled) {
            return MailSendOutcome(ok = false, error = "Messagerie non configurée.")
        }
        val credentials = vault.readMailCredentials()
            ?: return MailSendOutcome(ok = false, error = "Identifiants mail manquants.")
        val user = credentials.username.trim()

        if (toRaw.length > 2048 || subject.length > 998 || body.length > 100_000 ||
            (toRaw + subject).any { it == '\r' || it == '\n' }
        ) return MailSendOutcome(ok = false, error = "Le message ou le destinataire est invalide.")
        val cleanTo = toRaw.trim().replace(';', ',')
        if (cleanTo.isBlank()) {
            return MailSendOutcome(ok = false, error = "Indique au moins un destinataire.")
        }
        val recipients = try {
            val parsed = InternetAddress.parse(cleanTo, false)
            if (parsed.isEmpty()) throw IllegalArgumentException("Empty recipients")
            for (addr in parsed) addr.validate()
            parsed
        } catch (_: Exception) {
            return MailSendOutcome(ok = false, error = "Adresse e-mail du destinataire invalide.")
        }

        val cleanFrom = customFrom?.trim()?.takeIf { it.contains("@") }
            ?: vault.mailFromAddress?.trim()?.takeIf { it.contains("@") }
            ?: if (user.contains("@")) user else "$user@etu.univ-lyon1.fr"

        val fromAddress = try {
            InternetAddress(cleanFrom).also { it.validate() }
        } catch (_: Exception) {
            return MailSendOutcome(
                ok = false,
                error = "Adresse d'expéditeur invalide ($cleanFrom). Renseigne ton adresse @etu.univ-lyon1.fr."
            )
        }

        val smtpHost = vault.smtpHost.trim().ifBlank { SecureVault.DEFAULT_SMTP_HOST }
        if (!smtpHost.equals(SecureVault.DEFAULT_SMTP_HOST, ignoreCase = true)) {
            return MailSendOutcome(ok = false, error = "Serveur SMTP Lyon 1 non autorisé.")
        }

        // Try STARTTLS on port 587 first (official Lyon 1 smtpbv.univ-lyon1.fr), then SMTPS 465 fallback
        val attempts = listOf(
            Triple(smtpHost, SecureVault.DEFAULT_SMTP_PORT, false),
            Triple(smtpHost, 465, true)
        ).distinct()

        for ((host, port, useSsl) in attempts) {
            var transport: Transport? = null
            var sendStarted = false
            try {
                val protocol = if (useSsl) "smtps" else "smtp"
                val props = Properties().apply {
                    put("mail.transport.protocol", protocol)
                    put("mail.$protocol.host", host)
                    put("mail.$protocol.port", port.toString())
                    put("mail.$protocol.auth", "true")
                    put("mail.$protocol.auth.mechanisms", "LOGIN PLAIN")
                    put("mail.$protocol.ssl.checkserveridentity", "true")
                    put("mail.$protocol.connectiontimeout", "12000")
                    put("mail.$protocol.timeout", "15000")
                    put("mail.$protocol.writetimeout", "15000")
                    if (useSsl) {
                        put("mail.$protocol.ssl.enable", "true")
                    } else {
                        put("mail.$protocol.starttls.enable", "true")
                        put("mail.$protocol.starttls.required", "true")
                    }
                }
                val session = Session.getInstance(props)
                val message = MimeMessage(session).apply {
                    setFrom(fromAddress)
                    setRecipients(Message.RecipientType.TO, recipients)
                    setSubject(subject.trim().ifBlank { "(Sans objet)" }, "UTF-8")
                    setText(body, "UTF-8")
                    sentDate = Date()
                }

                transport = session.getTransport(protocol)
                transport.connect(host, port, user, credentials.password)
                sendStarted = true
                transport.sendMessage(message, message.allRecipients)

                if (customFrom != null && customFrom.trim().contains("@")) {
                    vault.mailFromAddress = customFrom.trim()
                }
                appendSentToLocalCacheAndImap(
                    context = context,
                    vault = vault,
                    fromAddr = cleanFrom,
                    toAddr = cleanTo,
                    subject = subject.trim().ifBlank { "(Sans objet)" },
                    body = body,
                    mimeMessage = message
                )
                return MailSendOutcome(ok = true, fromAddress = cleanFrom)
            } catch (_: jakarta.mail.AuthenticationFailedException) {
                return MailSendOutcome(
                    ok = false,
                    error = "Authentification SMTP refusée par Lyon 1. Vérifie tes identifiants mail."
                )
            } catch (e: Exception) {
                SafeLog.w("SMTP send attempt failed on port $port: ${e.javaClass.simpleName}")
                if (sendStarted) {
                    return MailSendOutcome(ok = false, error = "Le serveur n’a pas confirmé l’envoi. Vérifie les messages envoyés.")
                }
            } finally {
                try {
                    transport?.close()
                } catch (_: Exception) {
                }
            }
        }
        return MailSendOutcome(ok = false, error = "Impossible d’envoyer le message via Lyon 1.")
    }

    private fun fetchInboxInternal(
        host: String,
        port: Int,
        username: String,
        password: String,
        previousCache: Map<Long, JSONObject>,
        knownValidity: Long = 0L
    ): MailSyncOutcome {
        val props = imapProperties(host, port).apply {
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

            val uidFolder = inbox as? UIDFolder
            val uidValidity = uidFolder?.uidValidity ?: 0L
            val cachedByUid = if (knownValidity > 0L && knownValidity != uidValidity) emptyMap() else previousCache
            val total = inbox.messageCount
            if (total <= 0) {
                return MailSyncOutcome(ok = true, messagesJson = "[]", uidValidity = uidValidity)
            }

            val start = maxOf(1, total - MAX_MESSAGES + 1)
            val messages = inbox.getMessages(start, total)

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
            val stableUids = HashSet<Long>()
            val uncachedMessages = ArrayList<Message>()
            for (msg in messages) {
                val uid = try {
                    val stableUid = uidFolder?.getUID(msg)?.takeIf { it > 0 }
                    if (stableUid != null) stableUids.add(stableUid)
                    stableUid ?: msg.messageNumber.toLong()
                } catch (_: Exception) {
                    msg.messageNumber.toLong()
                }
                uidByMsgNum[msg.messageNumber] = uid
                val cached = cachedByUid[uid]
                val hasCachedBody = cached != null &&
                    cached.optInt("fmt", 0) >= MAIL_FORMAT_VERSION &&
                    (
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
            var detectedOwnAddress: String? = null
            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }

            for (msg in messages.reversed()) {
                if (Thread.currentThread().isInterrupted) throw InterruptedException()
                try {
                    val uid = uidByMsgNum[msg.messageNumber] ?: msg.messageNumber.toLong()
                    val cached = cachedByUid[uid]
                    val subject = safeDecodeText(msg.subject)
                        ?: cached?.optString("subject", "(Sans objet)")
                        ?: "(Sans objet)"
                    val from = formatSender(msg)
                    val fromEmail = extractSenderEmail(msg) ?: cached?.optString("fromEmail", "") ?: ""
                    if (detectedOwnAddress == null) {
                        detectedOwnAddress = extractOwnLyon1Recipient(msg)
                    }
                    val date = msg.receivedDate ?: msg.sentDate ?: Date(0)
                    val seen = try {
                        msg.isSet(Flags.Flag.SEEN) || (cached?.optBoolean("seen", false) == true)
                    } catch (_: Exception) {
                        cached?.optBoolean("seen", false) ?: false
                    }

                    val bodyText: String
                    val snippet: String
                    if (cached != null &&
                        cached.optInt("fmt", 0) >= MAIL_FORMAT_VERSION &&
                        (cached.optString("body", "").isNotEmpty() || cached.optString("snippet", "").isNotEmpty())
                    ) {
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
                        put("fmt", MAIL_FORMAT_VERSION)
                        put("subject", subject)
                        put("from", from)
                        if (fromEmail.isNotBlank()) put("fromEmail", fromEmail)
                        put("dateIso", isoFormat.format(date))
                        put("seen", seen)
                        put("snippet", snippet)
                        put("body", bodyText)
                    }
                    jsonArray.put(obj)

                    if (uid in stableUids && !seen) {
                        newMails.add(MailSummary(uid = uid, subject = subject, from = from))
                    }
                } catch (_: Exception) {
                    // Defensive parsing: skip malformed message without crashing
                }
            }

            // Preserve any older cached messages that were previously loaded beyond the latest MAX_MESSAGES window
            if (cachedByUid.isNotEmpty()) {
                val fetchedUids = uidByMsgNum.values.toHashSet()
                val olderCached = cachedByUid.entries
                    .filter { !fetchedUids.contains(it.key) }
                    .sortedByDescending { it.key }
                for ((_, oldObj) in olderCached) {
                    jsonArray.put(oldObj)
                }
            }

            MailSyncOutcome(
                ok = true,
                messagesJson = jsonArray.toString(),
                newMessages = newMails,
                uidValidity = uidValidity,
                highestUid = stableUids.maxOrNull() ?: 0L,
                detectedFromAddress = detectedOwnAddress,
                hasMore = start > 1
            )
        } catch (e: jakarta.mail.AuthenticationFailedException) {
            SafeLog.w("IMAP authentication failed")
            MailSyncOutcome(
                ok = false,
                error = "Identifiant ou mot de passe messagerie refusé par le serveur Lyon 1.",
                isServerOrRateError = false,
                isAuthError = true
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

    /**
     * Loads the next batch of older emails strictly before oldestUid and merges them into LocalCacheStore.
     */
    fun fetchOlderInboxMessages(context: Context, oldestUid: Long): MailSyncOutcome {
        val vault = SecureVault(context)
        if (!vault.mailEnabled) {
            return MailSyncOutcome(ok = false, error = "Messagerie non configurée.")
        }
        val host = vault.mailHost
        val port = vault.mailPort
        val credentials = vault.readMailCredentials()
        if (credentials == null || !isImapEndpoint(host, port)) {
            return MailSyncOutcome(ok = false, error = "Identifiants mail manquants ou hôte invalide.")
        }

        val cache = LocalCacheStore(context)
        val cachedByUid = parseCachedMessagesByUid(cache.readMailsJson())

        val props = imapProperties(host, port).apply {
            put("mail.imaps.connectiontimeout", "10000")
            put("mail.imaps.timeout", "15000")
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
            store.connect(host, port, credentials.username, credentials.password)

            inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_ONLY)
            val total = inbox.messageCount
            if (total <= 0) {
                return MailSyncOutcome(ok = true, messagesJson = cache.readMailsJson(), hasMore = false)
            }

            val uidFolder = inbox as? UIDFolder
            val endIndex: Int = if (uidFolder != null && oldestUid > 1L) {
                val pivot = try {
                    uidFolder.getMessageByUID(oldestUid)
                } catch (_: Exception) {
                    null
                }
                if (pivot != null) {
                    pivot.messageNumber - 1
                } else {
                    maxOf(0, total - cachedByUid.size)
                }
            } else {
                maxOf(0, total - cachedByUid.size)
            }

            if (endIndex < 1) {
                return MailSyncOutcome(ok = true, messagesJson = cache.readMailsJson(), hasMore = false)
            }

            val startIndex = maxOf(1, endIndex - OLDER_BATCH_SIZE + 1)
            val messages = inbox.getMessages(startIndex, endIndex)
            val headerProfile = FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(FetchProfile.Item.FLAGS)
                if (uidFolder != null) add(UIDFolder.FetchProfileItem.UID)
            }
            try {
                inbox.fetch(messages, headerProfile)
            } catch (_: Exception) {
            }

            val uidByMsgNum = HashMap<Int, Long>(messages.size)
            val uncached = ArrayList<Message>()
            for (msg in messages) {
                val uid = try {
                    uidFolder?.getUID(msg) ?: msg.messageNumber.toLong()
                } catch (_: Exception) {
                    msg.messageNumber.toLong()
                }
                uidByMsgNum[msg.messageNumber] = uid
                if (!cachedByUid.containsKey(uid)) uncached.add(msg)
            }
            if (uncached.isNotEmpty()) {
                try {
                    val cp = FetchProfile().apply { add(FetchProfile.Item.CONTENT_INFO) }
                    inbox.fetch(uncached.toTypedArray(), cp)
                } catch (_: Exception) {
                }
            }

            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val mergedMap = HashMap<Long, JSONObject>(cachedByUid)
            for (msg in messages) {
                try {
                    val uid = uidByMsgNum[msg.messageNumber] ?: msg.messageNumber.toLong()
                    val existing = mergedMap[uid]
                    if (existing != null &&
                        existing.optInt("fmt", 0) >= MAIL_FORMAT_VERSION &&
                        (existing.optString("body", "").isNotEmpty() || existing.optString("snippet", "").isNotEmpty())
                    ) {
                        continue
                    }
                    val subject = safeDecodeText(msg.subject) ?: "(Sans objet)"
                    val from = formatSender(msg)
                    val fromEmail = extractSenderEmail(msg) ?: ""
                    val date = msg.receivedDate ?: msg.sentDate ?: Date(0)
                    val seen = try {
                        msg.isSet(Flags.Flag.SEEN) || (existing?.optBoolean("seen", false) == true)
                    } catch (_: Exception) {
                        true
                    }
                    val bodyText = extractPlainTextSafely(msg)
                    val snippet = bodyText.replace(Regex("\\s+"), " ").trim().take(160)
                    mergedMap[uid] = JSONObject().apply {
                        put("uid", uid)
                        put("fmt", MAIL_FORMAT_VERSION)
                        put("subject", subject)
                        put("from", from)
                        if (fromEmail.isNotBlank()) put("fromEmail", fromEmail)
                        put("dateIso", isoFormat.format(date))
                        put("seen", seen)
                        put("snippet", snippet)
                        put("body", bodyText)
                    }
                } catch (_: Exception) {
                }
            }

            val mergedArr = JSONArray()
            for ((_, obj) in mergedMap.entries.sortedByDescending { it.key }) {
                mergedArr.put(obj)
            }
            val mergedJson = mergedArr.toString()
            cache.writeMailsJson(mergedJson)
            MailSyncOutcome(
                ok = true,
                messagesJson = mergedJson,
                hasMore = startIndex > 1
            )
        } catch (e: Exception) {
            SafeLog.w("IMAP older fetch error: ${e.javaClass.simpleName}")
            MailSyncOutcome(
                ok = false,
                messagesJson = cache.readMailsJson(),
                hasMore = true,
                error = "Impossible de charger les anciens mails."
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

    /**
     * Marks messages as \Seen both in LocalCacheStore (immediately) and on the IMAP server (READ_WRITE)
     * so read emails never revert to unread on refresh or restart.
     */
    fun markMessagesAsRead(context: Context, uids: List<Long>) {
        if (uids.isEmpty()) return
        val uidSet = uids.toHashSet()

        // 1. Update local cache immediately
        try {
            val cache = LocalCacheStore(context)
            val arr = JSONArray(cache.readMailsJson())
            var changed = false
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (uidSet.contains(obj.optLong("uid", -1L)) && !obj.optBoolean("seen", false)) {
                    obj.put("seen", true)
                    changed = true
                }
            }
            if (changed) {
                cache.writeMailsJson(arr.toString())
            }
        } catch (_: Exception) {
        }

        // 2. Sync \Seen flag back to IMAP server
        val vault = SecureVault(context)
        if (!vault.mailEnabled) return
        val host = vault.mailHost
        val port = vault.mailPort
        val credentials = vault.readMailCredentials() ?: return
        if (!isImapEndpoint(host, port)) return

        var store: jakarta.mail.Store? = null
        var inbox: Folder? = null
        try {
            val props = imapProperties(host, port).apply {
                put("mail.imaps.connectiontimeout", "8000")
                put("mail.imaps.timeout", "10000")
            }
            val session = Session.getInstance(props)
            store = session.getStore("imaps")
            store.connect(host, port, credentials.username, credentials.password)
            inbox = store.getFolder("INBOX")
            inbox.open(Folder.READ_WRITE)
            val uidFolder = inbox as? UIDFolder
            if (uidFolder != null) {
                val msgs = uidFolder.getMessagesByUID(uids.toLongArray()).filterNotNull().toTypedArray()
                if (msgs.isNotEmpty()) {
                    inbox.setFlags(msgs, Flags(Flags.Flag.SEEN), true)
                }
            }
        } catch (e: Exception) {
            SafeLog.w("IMAP markSeen failed: ${e.javaClass.simpleName}")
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

    fun fetchSentFolder(context: Context): MailSyncOutcome {
        val vault = SecureVault(context)
        if (!vault.mailEnabled) {
            return MailSyncOutcome(ok = false, error = "Messagerie non configurée.")
        }
        val host = vault.mailHost
        val port = vault.mailPort
        val credentials = vault.readMailCredentials()
        if (credentials == null || !isImapEndpoint(host, port)) {
            return MailSyncOutcome(ok = false, error = "Identifiants mail manquants ou hôte invalide.")
        }

        val cache = LocalCacheStore(context)
        val cachedByUid = parseCachedMessagesByUid(cache.readSentMailsJson())

        val props = imapProperties(host, port).apply {
            put("mail.imaps.connectiontimeout", "10000")
            put("mail.imaps.timeout", "12000")
            put("mail.imaps.writetimeout", "10000")
            put("mail.imaps.partialfetch", "true")
            put("mail.imaps.fetchsize", "131072")
            put("mail.imaps.peek", "true")
        }

        var store: jakarta.mail.Store? = null
        var sentFolder: Folder? = null
        return try {
            val session = Session.getInstance(props)
            store = session.getStore("imaps")
            store.connect(host, port, credentials.username, credentials.password)

            sentFolder = findSentImapFolder(store)
            if (sentFolder == null) {
                return MailSyncOutcome(ok = true, messagesJson = cache.readSentMailsJson())
            }
            sentFolder.open(Folder.READ_ONLY)
            val total = sentFolder.messageCount
            if (total <= 0) {
                return MailSyncOutcome(ok = true, messagesJson = cache.readSentMailsJson())
            }

            val start = maxOf(1, total - MAX_MESSAGES + 1)
            val messages = sentFolder.getMessages(start, total)
            val uidFolder = sentFolder as? UIDFolder

            val headerProfile = FetchProfile().apply {
                add(FetchProfile.Item.ENVELOPE)
                add(FetchProfile.Item.FLAGS)
                if (uidFolder != null) add(UIDFolder.FetchProfileItem.UID)
            }
            try {
                sentFolder.fetch(messages, headerProfile)
            } catch (_: Exception) {
            }

            val uidByMsgNum = HashMap<Int, Long>(messages.size)
            val uncached = ArrayList<Message>()
            for (msg in messages) {
                val uid = try {
                    uidFolder?.getUID(msg) ?: msg.messageNumber.toLong()
                } catch (_: Exception) {
                    msg.messageNumber.toLong()
                }
                uidByMsgNum[msg.messageNumber] = uid
                val cached = cachedByUid[uid]
                val hasCached = cached != null && (
                    cached.optString("body", "").isNotEmpty() ||
                        cached.optString("snippet", "").isNotEmpty()
                    )
                if (!hasCached) uncached.add(msg)
            }

            if (uncached.isNotEmpty()) {
                try {
                    val cp = FetchProfile().apply { add(FetchProfile.Item.CONTENT_INFO) }
                    sentFolder.fetch(uncached.toTypedArray(), cp)
                } catch (_: Exception) {
                }
            }

            val jsonArray = JSONArray()
            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }

            for (msg in messages.reversed()) {
                try {
                    val uid = uidByMsgNum[msg.messageNumber] ?: msg.messageNumber.toLong()
                    val cached = cachedByUid[uid]
                    val subject = safeDecodeText(msg.subject) ?: "(Sans objet)"
                    val toDisplay = formatRecipients(msg)
                    val fromDisplay = formatSender(msg)
                    val date = msg.sentDate ?: msg.receivedDate ?: Date(0)
                    val bodyText: String
                    val snippet: String
                    if (cached != null && (cached.optString("body", "").isNotEmpty() || cached.optString("snippet", "").isNotEmpty())) {
                        bodyText = cached.optString("body", "")
                        snippet = cached.optString("snippet", "")
                    } else {
                        bodyText = extractPlainTextSafely(msg)
                        snippet = bodyText.replace(Regex("\\s+"), " ").trim().take(160)
                    }
                    jsonArray.put(JSONObject().apply {
                        put("uid", uid)
                        put("subject", subject)
                        put("from", fromDisplay)
                        put("to", toDisplay)
                        put("dateIso", isoFormat.format(date))
                        put("seen", true)
                        put("snippet", snippet)
                        put("body", bodyText)
                    })
                } catch (_: Exception) {
                }
            }

            val jsonStr = jsonArray.toString()
            cache.writeSentMailsJson(jsonStr)
            MailSyncOutcome(ok = true, messagesJson = jsonStr)
        } catch (e: Exception) {
            SafeLog.w("IMAP Sent fetch error: ${e.javaClass.simpleName}")
            MailSyncOutcome(
                ok = false,
                messagesJson = cache.readSentMailsJson(),
                error = "Impossible de charger les messages envoyés."
            )
        } finally {
            try {
                if (sentFolder?.isOpen == true) sentFolder.close(false)
            } catch (_: Exception) {
            }
            try {
                store?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun findSentImapFolder(store: jakarta.mail.Store): Folder? {
        val preferred = listOf("Sent", "Sent Items", "Sent Messages", "Envoyés", "Éléments envoyés", "INBOX.Sent")
        for (name in preferred) {
            try {
                val f = store.getFolder(name)
                if (f != null && f.exists()) return f
            } catch (_: Exception) {
            }
        }
        return try {
            val all = store.defaultFolder.list("*")
            all.firstOrNull { f ->
                val n = f.name.lowercase(Locale.US)
                n == "sent" || n.contains("sent") || n.contains("envoy")
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun appendSentToLocalCacheAndImap(
        context: Context,
        vault: SecureVault,
        fromAddr: String,
        toAddr: String,
        subject: String,
        body: String,
        mimeMessage: MimeMessage
    ) {
        // 1. Immediately prepend to local sent cache so user sees it right away
        try {
            val cache = LocalCacheStore(context)
            val existing = try {
                JSONArray(cache.readSentMailsJson())
            } catch (_: Exception) {
                JSONArray()
            }
            val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val newObj = JSONObject().apply {
                put("uid", System.currentTimeMillis())
                put("subject", subject)
                put("from", fromAddr)
                put("to", toAddr)
                put("dateIso", isoFormat.format(Date()))
                put("seen", true)
                put("snippet", body.replace(Regex("\\s+"), " ").trim().take(160))
                put("body", body.take(MAX_BODY_CHARS))
            }
            val merged = JSONArray().apply {
                put(newObj)
                for (i in 0 until minOf(existing.length(), MAX_MESSAGES - 1)) {
                    put(existing.get(i))
                }
            }
            cache.writeSentMailsJson(merged.toString())
        } catch (_: Exception) {
        }

        // 2. Best-effort append to IMAP Sent folder so it appears in Zimbra too
        val host = vault.mailHost
        val port = vault.mailPort
        val credentials = vault.readMailCredentials() ?: return
        if (!isImapEndpoint(host, port)) return

        var store: jakarta.mail.Store? = null
        var sentFolder: Folder? = null
        try {
            val props = imapProperties(host, port).apply {
                put("mail.imaps.connectiontimeout", "8000")
                put("mail.imaps.timeout", "8000")
            }
            val session = Session.getInstance(props)
            store = session.getStore("imaps")
            store.connect(host, port, credentials.username, credentials.password)
            sentFolder = findSentImapFolder(store)
            if (sentFolder != null && sentFolder.exists()) {
                sentFolder.open(Folder.READ_WRITE)
                mimeMessage.setFlag(Flags.Flag.SEEN, true)
                sentFolder.appendMessages(arrayOf(mimeMessage))
            }
        } catch (_: Exception) {
            // Non-blocking: email was already sent over SMTP
        } finally {
            try {
                if (sentFolder?.isOpen == true) sentFolder.close(false)
            } catch (_: Exception) {
            }
            try {
                store?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun formatRecipients(msg: Message): String {
        return try {
            val recs = msg.getRecipients(Message.RecipientType.TO) ?: return "Destinataire inconnu"
            recs.joinToString(", ") { addr ->
                if (addr is InternetAddress) {
                    val personal = safeDecodeText(addr.personal)
                    if (!personal.isNullOrBlank()) personal else (addr.address ?: "")
                } else {
                    safeDecodeText(addr.toString()) ?: ""
                }
            }.ifBlank { "Destinataire inconnu" }
        } catch (_: Exception) {
            "Destinataire inconnu"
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

    private fun extractSenderEmail(msg: Message): String? {
        return try {
            val reply = msg.replyTo?.firstOrNull() as? InternetAddress
            val from = msg.from?.firstOrNull() as? InternetAddress
            (reply?.address ?: from?.address)?.trim()?.takeIf { it.contains("@") }
        } catch (_: Exception) {
            null
        }
    }

    private fun extractOwnLyon1Recipient(msg: Message): String? {
        return try {
            val recipients = msg.getRecipients(Message.RecipientType.TO) ?: return null
            if (recipients.size != 1) return null
            val addr = (recipients[0] as? InternetAddress)?.address?.trim()?.lowercase(Locale.US) ?: return null
            if (addr.endsWith("@etu.univ-lyon1.fr") || addr.endsWith("@univ-lyon1.fr")) addr else null
        } catch (_: Exception) {
            null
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
                    normalizePlainText((part.content as? String) ?: "").take(MAX_BODY_CHARS)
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

    internal fun stripHtml(html: String): String {
        val withoutBlocks = html
            .replace(Regex("(?is)<!--\\[if\\b.*?<!\\[endif\\]-->"), " ")
            .replace(Regex("(?is)<!--.*?-->"), " ")
            .replace(Regex("(?is)<head\\b[^>]*>.*?</head>"), " ")
            .replace(Regex("(?is)<xml\\b[^>]*>.*?</xml>"), " ")
            .replace(Regex("(?is)<style\\b[^>]*>.*?</style>"), " ")
            .replace(Regex("(?is)<script\\b[^>]*>.*?</script>"), " ")
            .replace(Regex("(?is)<title\\b[^>]*>.*?</title>"), " ")
            .replace(Regex("(?is)<noscript\\b[^>]*>.*?</noscript>"), " ")
            // In HTML, raw source newlines are whitespace, NOT visual line breaks
            .replace(Regex("[\\r\\n]+"), " ")
            .replace(Regex("(?i)<img\\b[^>]*>"), "")
            .replace(Regex("(?i)<br\\s*/?>"), "\n")
            .replace(Regex("(?i)</(?:td|th)>\\s*<(?:td|th)\\b[^>]*>"), " · ")
            .replace(Regex("(?i)(?:</(?:p|div|li|tr|h[1-6]|blockquote|section|article|table)>)+"), "\n")
            .replace(Regex("(?i)<li\\b[^>]*>"), "\n• ")
            .replace(Regex("<[^>]+>"), "")

        return normalizePlainText(decodeHtmlEntities(withoutBlocks))
    }

    internal fun normalizePlainText(raw: String): String {
        return raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .replace(Regex("(?i)\\[cid:[^\\]]+\\]"), "")
            .replace(Regex("(?i)<mailto:([^>\\s]+)>"), "$1")
            .replace(Regex("[\\u200B-\\u200D\\uFEFF\\u00AD]"), "")
            .replace(Regex("[ \\t\\x0B\\f\\u00A0]+"), " ")
            .replace(Regex(" *\\n *"), "\n")
            .replace(Regex("(?:\\s*·\\s*){2,}"), " · ")
            .replace(Regex("(?m)^(?:·\\s*)+|(?:\\s*·)+$"), "")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    private fun decodeHtmlEntities(input: String): String {
        val named = mapOf(
            "nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">",
            "quot" to "\"", "apos" to "'", "rsquo" to "’", "lsquo" to "‘",
            "rdquo" to "”", "ldquo" to "“", "laquo" to "«", "raquo" to "»",
            "ndash" to "–", "mdash" to "—", "hellip" to "…", "euro" to "€",
            "eacute" to "é", "egrave" to "è", "ecirc" to "ê", "euml" to "ë",
            "agrave" to "à", "acirc" to "â", "auml" to "ä", "ccedil" to "ç",
            "icirc" to "î", "iuml" to "ï", "ocirc" to "ô", "ouml" to "ö",
            "ugrave" to "ù", "ucirc" to "û", "uuml" to "ü", "oelig" to "œ",
            "Eacute" to "É", "Egrave" to "È", "Ecirc" to "Ê", "Agrave" to "À",
            "Ccedil" to "Ç", "Ocirc" to "Ô", "Ugrave" to "Ù", "OElig" to "Œ"
        )
        return Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);").replace(input) { m ->
            val token = m.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) -> {
                    val cp = token.substring(2).toIntOrNull(16)
                    if (cp != null && cp in 32..0x10FFFF) String(Character.toChars(cp)) else " "
                }
                token.startsWith("#") -> {
                    val cp = token.substring(1).toIntOrNull(10)
                    if (cp != null && cp in 32..0x10FFFF) String(Character.toChars(cp)) else " "
                }
                else -> named[token] ?: m.value
            }
        }
    }
}
