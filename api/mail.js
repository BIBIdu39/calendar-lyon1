// @ts-nocheck
// Stateless IMAP/SMTP bridge for Vercel (iPhone / Web users) strictly restricted to *.univ-lyon1.fr
import { ImapFlow } from 'imapflow';
import nodemailer from 'nodemailer';
import { isLyon1Host } from './lyon1-core.js';

const DEFAULT_IMAP_HOST = 'accesbv.univ-lyon1.fr';
const DEFAULT_IMAP_PORT = 993;
const DEFAULT_SMTP_HOST = 'smtpbv.univ-lyon1.fr';
const MAX_INITIAL_FETCH = 25;
const OLDER_BATCH_SIZE = 35;
const MAX_BODY_CHARS = 8000;

function stripHtml(html) {
  return String(html || '')
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/<(style|script|iframe|object|embed|applet|svg|math|noscript|head)\b[^>]*>[\s\S]*?<\/\1>/gi, ' ')
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/(?:p|div|li|tr|h[1-6])>/gi, '\n')
    .replace(/<[^>]+>/g, ' ')
    .replace(/&nbsp;/gi, ' ')
    .replace(/&amp;/gi, '&')
    .replace(/&lt;/gi, '<')
    .replace(/&gt;/gi, '>')
    .replace(/&quot;/gi, '"')
    .replace(/&#39;/gi, "'")
    .replace(/[ \t\f\r]+/g, ' ')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

function decodeQuotedPrintable(input) {
  return String(input || '')
    .replace(/=\r?\n/g, '')
    .replace(/=([0-9A-F]{2})/gi, (_, hex) => String.fromCharCode(parseInt(hex, 16)));
}

function extractReadableTextFromSource(rawBuffer) {
  if (!rawBuffer) return '';
  const raw = Buffer.isBuffer(rawBuffer) ? rawBuffer.toString('utf8') : String(rawBuffer);
  const splitIdx = raw.search(/\r?\n\r?\n/);
  if (splitIdx === -1) return raw.trim().slice(0, MAX_BODY_CHARS);

  const headers = raw.slice(0, splitIdx);
  const body = raw.slice(splitIdx).trim();

  const boundaryMatch = headers.match(/boundary=["']?([^"';\r\n]+)["']?/i);
  if (boundaryMatch) {
    const boundary = boundaryMatch[1];
    const parts = body.split(`--${boundary}`);
    let htmlFallback = '';
    for (const part of parts) {
      if (!part || part.trim() === '--') continue;
      const pSplit = part.search(/\r?\n\r?\n/);
      if (pSplit === -1) continue;
      const pHdr = part.slice(0, pSplit);
      let pBody = part.slice(pSplit).trim();
      const ct = pHdr.match(/content-type:\s*([^;\r\n]+)/i)?.[1]?.toLowerCase() || '';
      const cte = pHdr.match(/content-transfer-encoding:\s*([^\r\n]+)/i)?.[1]?.toLowerCase() || '';
      if (cte.includes('base64')) {
        try {
          pBody = Buffer.from(pBody.replace(/\s+/g, ''), 'base64').toString('utf8');
        } catch {
          // keep raw
        }
      } else if (cte.includes('quoted-printable')) {
        pBody = decodeQuotedPrintable(pBody);
      }
      if (ct.includes('text/plain') && pBody.trim()) {
        return pBody.trim().slice(0, MAX_BODY_CHARS);
      }
      if (ct.includes('text/html') && !htmlFallback && pBody.trim()) {
        htmlFallback = stripHtml(pBody).slice(0, MAX_BODY_CHARS);
      }
    }
    if (htmlFallback) return htmlFallback;
  }

  const ct = headers.match(/content-type:\s*([^;\r\n]+)/i)?.[1]?.toLowerCase() || '';
  const cte = headers.match(/content-transfer-encoding:\s*([^\r\n]+)/i)?.[1]?.toLowerCase() || '';
  let decoded = body;
  if (cte.includes('base64')) {
    try {
      decoded = Buffer.from(body.replace(/\s+/g, ''), 'base64').toString('utf8');
    } catch {
      // keep raw
    }
  } else if (cte.includes('quoted-printable')) {
    decoded = decodeQuotedPrintable(body);
  }
  if (ct.includes('text/html')) {
    return stripHtml(decoded).slice(0, MAX_BODY_CHARS);
  }
  return decoded.trim().slice(0, MAX_BODY_CHARS);
}

function formatAddressList(list) {
  if (!Array.isArray(list) || list.length === 0) return '';
  return list
    .map((a) => (a?.name && a.name.trim() ? a.name.trim() : a?.address || ''))
    .filter(Boolean)
    .join(', ');
}

function createImapClient(host, port, username, password) {
  return new ImapFlow({
    host,
    port,
    secure: true,
    auth: { user: username, pass: password },
    logger: false,
    connectionTimeout: 10000,
    greetingTimeout: 10000,
    socketTimeout: 15000
  });
}

async function findSentMailboxPath(client) {
  const list = await client.list();
  const special = list.find((m) => m.specialUse === '\\Sent');
  if (special) return special.path;
  const preferred = ['Sent', 'Sent Items', 'Sent Messages', 'Envoyés', 'Éléments envoyés', 'INBOX.Sent'];
  for (const name of preferred) {
    const found = list.find((m) => m.path.toLowerCase() === name.toLowerCase());
    if (found) return found.path;
  }
  const fuzzy = list.find((m) => /sent|envoy/i.test(m.name || m.path));
  return fuzzy ? fuzzy.path : null;
}

async function fetchRangeMessages(client, startSeq, endSeq, includeTo = false) {
  const out = [];
  if (endSeq < startSeq || startSeq < 1) return out;
  for await (const msg of client.fetch(`${startSeq}:${endSeq}`, {
    uid: true,
    envelope: true,
    flags: true,
    source: { start: 0, maxLength: 24576 }
  })) {
    const env = msg.envelope || {};
    const fromFirst = Array.isArray(env.from) ? env.from[0] : null;
    const fromDisplay =
      (fromFirst?.name && fromFirst.name.trim()) || fromFirst?.address || 'Expéditeur inconnu';
    const fromEmail = fromFirst?.address || '';
    const toDisplay = includeTo ? formatAddressList(env.to) || 'Destinataire inconnu' : '';
    const seen = msg.flags ? msg.flags.has('\\Seen') : false;
    const dateIso = env.date ? new Date(env.date).toISOString() : new Date().toISOString();
    const bodyText = extractReadableTextFromSource(msg.source);
    const snippet = bodyText.replace(/\s+/g, ' ').trim().slice(0, 160);
    const item = {
      uid: Number(msg.uid),
      subject: env.subject || '(Sans objet)',
      from: fromDisplay,
      dateIso,
      seen,
      snippet,
      body: bodyText
    };
    if (fromEmail) item.fromEmail = fromEmail;
    if (includeTo) item.to = toDisplay;
    out.push(item);
  }
  out.sort((a, b) => b.uid - a.uid);
  return out;
}

export default async function handler(req, res) {
  res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate, private');
  res.setHeader('Pragma', 'no-cache');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type');

  const origin = req.headers?.origin;
  if (origin) {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Vary', 'Origin');
  }

  if (req.method === 'OPTIONS') return res.status(200).end();
  if (req.method !== 'POST') return res.status(405).json({ ok: false, error: 'Méthode non autorisée' });

  let client = null;
  try {
    const body = typeof req.body === 'string' ? JSON.parse(req.body) : req.body || {};
    const action = String(body.action || 'sync');
    const host = String(body.host || DEFAULT_IMAP_HOST).trim();
    const port = Number(body.port) > 0 && Number(body.port) <= 65535 ? Number(body.port) : DEFAULT_IMAP_PORT;
    const username = String(body.username || '').trim();
    const password = String(body.password || '');

    if (!isLyon1Host(host)) {
      return res.status(400).json({ ok: false, error: 'Seuls les serveurs *.univ-lyon1.fr sont autorisés.' });
    }
    if (!username || !password) {
      return res.status(400).json({ ok: false, error: 'Identifiant et mot de passe requis.' });
    }

    if (action === 'send') {
      const to = String(body.to || '').trim();
      const subject = String(body.subject || '(Sans objet)').trim() || '(Sans objet)';
      const text = String(body.body || '');
      const fromAddr =
        String(body.fromAddress || '').trim() ||
        (username.includes('@') ? username : `${username}@etu.univ-lyon1.fr`);
      if (!to) {
        return res.status(400).json({ ok: false, error: 'Destinataire requis.' });
      }
      const smtpHost = String(body.smtpHost || DEFAULT_SMTP_HOST).trim();
      if (!isLyon1Host(smtpHost)) {
        return res.status(400).json({ ok: false, error: 'Serveur SMTP non autorisé.' });
      }

      const attempts = [
        { port: 587, secure: false },
        { port: 465, secure: true }
      ];
      let sent = false;
      let lastErr = "Impossible d'envoyer le message.";
      for (const cfg of attempts) {
        try {
          const transporter = nodemailer.createTransport({
            host: smtpHost,
            port: cfg.port,
            secure: cfg.secure,
            requireTLS: !cfg.secure,
            auth: { user: username, pass: password },
            connectionTimeout: 12000,
            socketTimeout: 15000
          });
          await transporter.sendMail({ from: fromAddr, to, subject, text });
          sent = true;
          break;
        } catch (err) {
          lastErr = err?.message || lastErr;
        }
      }
      if (!sent) {
        return res.status(502).json({ ok: false, error: lastErr });
      }
      return res.status(200).json({ ok: true, fromAddress: fromAddr });
    }

    client = createImapClient(host, port, username, password);
    await client.connect();

    if (action === 'mark_read') {
      const uids = Array.isArray(body.uids)
        ? body.uids.map((n) => Number(n)).filter((n) => Number.isFinite(n) && n > 0)
        : [];
      if (uids.length > 0) {
        const lock = await client.getMailboxLock('INBOX');
        try {
          await client.messageFlagsAdd(uids, ['\\Seen'], { uid: true });
        } finally {
          lock.release();
        }
      }
      return res.status(200).json({ ok: true });
    }

    if (action === 'sent') {
      const sentPath = await findSentMailboxPath(client);
      if (!sentPath) {
        return res.status(200).json({ ok: true, messages: [] });
      }
      const lock = await client.getMailboxLock(sentPath);
      try {
        const total = client.mailbox?.exists || 0;
        const start = Math.max(1, total - 25 + 1);
        const messages = await fetchRangeMessages(client, start, total, true);
        return res.status(200).json({ ok: true, messages });
      } finally {
        lock.release();
      }
    }

    if (action === 'older') {
      const oldestUid = Number(body.oldestUid || 0);
      const lock = await client.getMailboxLock('INBOX');
      try {
        const total = client.mailbox?.exists || 0;
        if (total <= 0 || oldestUid <= 1) {
          return res.status(200).json({ ok: true, messages: [], hasMore: false });
        }
        const uidRange = `1:${oldestUid - 1}`;
        const uidList = [];
        for await (const m of client.fetch(uidRange, { uid: true }, { uid: true })) {
          uidList.push(Number(m.uid));
        }
        if (uidList.length === 0) {
          return res.status(200).json({ ok: true, messages: [], hasMore: false });
        }
        uidList.sort((a, b) => a - b);
        const batchUids = uidList.slice(-OLDER_BATCH_SIZE);
        const out = [];
        for await (const msg of client.fetch(
          batchUids,
          { uid: true, envelope: true, flags: true, source: { start: 0, maxLength: 65536 } },
          { uid: true }
        )) {
          const env = msg.envelope || {};
          const fromFirst = Array.isArray(env.from) ? env.from[0] : null;
          const bodyText = extractReadableTextFromSource(msg.source);
          out.push({
            uid: Number(msg.uid),
            subject: env.subject || '(Sans objet)',
            from: (fromFirst?.name && fromFirst.name.trim()) || fromFirst?.address || 'Expéditeur inconnu',
            fromEmail: fromFirst?.address || undefined,
            dateIso: env.date ? new Date(env.date).toISOString() : new Date().toISOString(),
            seen: msg.flags ? msg.flags.has('\\Seen') : true,
            snippet: bodyText.replace(/\s+/g, ' ').trim().slice(0, 160),
            body: bodyText
          });
        }
        out.sort((a, b) => b.uid - a.uid);
        return res.status(200).json({
          ok: true,
          messages: out,
          hasMore: uidList.length > OLDER_BATCH_SIZE
        });
      } finally {
        lock.release();
      }
    }

    // Default: sync INBOX
    const lock = await client.getMailboxLock('INBOX');
    try {
      const total = client.mailbox?.exists || 0;
      if (total <= 0) {
        return res.status(200).json({ ok: true, messages: [], hasMore: false });
      }
      const start = Math.max(1, total - MAX_INITIAL_FETCH + 1);
      const messages = await fetchRangeMessages(client, start, total, false);
      return res.status(200).json({
        ok: true,
        messages,
        hasMore: start > 1
      });
    } finally {
      lock.release();
    }
  } catch (err) {
    const authFail = /auth|login|credentials|invalid/i.test(String(err?.message || ''));
    return res.status(authFail ? 401 : 502).json({
      ok: false,
      error: authFail
        ? 'Identifiant ou mot de passe messagerie refusé par Lyon 1.'
        : err?.message || 'Impossible de joindre le serveur mail Lyon 1.'
    });
  } finally {
    if (client) {
      try {
        await client.logout();
      } catch {
        // ignore
      }
    }
  }
}
