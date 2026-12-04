// @ts-nocheck
// IMAP/SMTP connector for the same-origin web client.
import { ImapFlow } from 'imapflow';
import nodemailer from 'nodemailer';
import { resolvePublic } from '../server/outbound.js';
import { boundedText, prepareRequest, publicError, readJson, RequestError } from '../server/api-request.js';
import { chargeRate, webSession } from '../server/web-session.js';

const DEFAULT_IMAP_HOST = 'accesbv.univ-lyon1.fr';
const DEFAULT_IMAP_PORT = 993;
const DEFAULT_SMTP_HOST = 'smtpbv.univ-lyon1.fr';
const MAX_INITIAL_FETCH = 25;
const OLDER_BATCH_SIZE = 35;
const MAX_BODY_CHARS = 8000;

const HTML_NAMED_ENTITIES = {
  nbsp: ' ', amp: '&', lt: '<', gt: '>', quot: '"', apos: "'",
  rsquo: '’', lsquo: '‘', rdquo: '”', ldquo: '“', laquo: '«', raquo: '»',
  ndash: '–', mdash: '—', hellip: '…', euro: '€',
  eacute: 'é', egrave: 'è', ecirc: 'ê', euml: 'ë',
  agrave: 'à', acirc: 'â', auml: 'ä', ccedil: 'ç',
  icirc: 'î', iuml: 'ï', ocirc: 'ô', ouml: 'ö',
  ugrave: 'ù', ucirc: 'û', uuml: 'ü', oelig: 'œ',
  Eacute: 'É', Egrave: 'È', Ecirc: 'Ê', Agrave: 'À',
  Ccedil: 'Ç', Ocirc: 'Ô', Ugrave: 'Ù', OElig: 'Œ'
};

function decodeHtmlEntities(input) {
  return String(input || '').replace(/&(#x[0-9a-f]+|#[0-9]+|[a-z]+);/gi, (full, token) => {
    if (token.startsWith('#x') || token.startsWith('#X')) {
      const cp = parseInt(token.slice(2), 16);
      return Number.isFinite(cp) && cp >= 32 && cp <= 0x10ffff ? String.fromCodePoint(cp) : ' ';
    }
    if (token.startsWith('#')) {
      const cp = parseInt(token.slice(1), 10);
      return Number.isFinite(cp) && cp >= 32 && cp <= 0x10ffff ? String.fromCodePoint(cp) : ' ';
    }
    return HTML_NAMED_ENTITIES[token] ?? full;
  });
}

export function normalizePlainText(raw) {
  return String(raw || '')
    .replace(/\r\n/g, '\n')
    .replace(/\r/g, '\n')
    .replace(/\[cid:[^\]]+\]/gi, '')
    .replace(/<mailto:([^>\s]+)>/gi, '$1')
    .replace(/[\u200B-\u200D\uFEFF\u00AD]/g, '')
    .replace(/[ \t\f\u00A0]+/g, ' ')
    .replace(/ *\n */g, '\n')
    .replace(/(?:\s*·\s*){2,}/g, ' · ')
    .replace(/^(?:·\s*)+|(?:\s*·)+$/gm, '')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

export function stripHtml(html) {
  const withoutBlocks = String(html || '')
    .replace(/<!--\[if\b[\s\S]*?<!\[endif\]-->/gi, ' ')
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/<head\b[^>]*>[\s\S]*?<\/head>/gi, ' ')
    .replace(/<xml\b[^>]*>[\s\S]*?<\/xml>/gi, ' ')
    .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, ' ')
    .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, ' ')
    .replace(/<title\b[^>]*>[\s\S]*?<\/title>/gi, ' ')
    .replace(/<noscript\b[^>]*>[\s\S]*?<\/noscript>/gi, ' ')
    // In HTML, raw source newlines are whitespace, NOT visual line breaks
    .replace(/[\r\n]+/g, ' ')
    .replace(/<img\b[^>]*>/gi, '')
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/(?:td|th)>\s*<(?:td|th)\b[^>]*>/gi, ' · ')
    .replace(/(?:<\/(?:p|div|li|tr|h[1-6]|blockquote|section|article|table)>)+/gi, '\n')
    .replace(/<li\b[^>]*>/gi, '\n• ')
    .replace(/<[^>]+>/g, '');

  return normalizePlainText(decodeHtmlEntities(withoutBlocks));
}

export function decodeQuotedPrintable(input) {
  const unfolded = String(input || '').replace(/=\r?\n/g, '');
  const bytes = [];
  for (let i = 0; i < unfolded.length; i++) {
    if (unfolded[i] === '=' && i + 2 < unfolded.length && /^[0-9A-F]{2}$/i.test(unfolded.slice(i + 1, i + 3))) {
      bytes.push(parseInt(unfolded.slice(i + 1, i + 3), 16));
      i += 2;
    } else {
      const encoded = Buffer.from(unfolded[i], 'utf8');
      for (const b of encoded) bytes.push(b);
    }
  }
  return Buffer.from(bytes).toString('utf8');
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
        return normalizePlainText(pBody).slice(0, MAX_BODY_CHARS);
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
  return normalizePlainText(decoded).slice(0, MAX_BODY_CHARS);
}

function formatAddressList(list) {
  if (!Array.isArray(list) || list.length === 0) return '';
  return list
    .map((a) => (a?.name && a.name.trim() ? a.name.trim() : a?.address || ''))
    .filter(Boolean)
    .join(', ');
}

async function createImapClient({ host, port, username, password }) {
  const [destination] = await resolvePublic(host);
  return new ImapFlow({
    host: destination.address,
    servername: host,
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

async function fetchRangeMessages(client, startSeq, endSeq, includeTo = false, maxSource = 24576) {
  const out = [];
  if (endSeq < startSeq || startSeq < 1) return out;
  for await (const msg of client.fetch(`${startSeq}:${endSeq}`, {
    uid: true,
    envelope: true,
    flags: true,
    source: { start: 0, maxLength: maxSource }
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

function credentials(body) {
  const host = boundedText(body.host, 128, DEFAULT_IMAP_HOST).trim().toLowerCase() || DEFAULT_IMAP_HOST;
  const port = body.port ?? DEFAULT_IMAP_PORT;
  const username = boundedText(body.username, 128).trim();
  const password = boundedText(body.password, 256);
  if (host !== DEFAULT_IMAP_HOST || port !== DEFAULT_IMAP_PORT || !username || !password) {
    throw new RequestError(400, 'Identifiants ou serveur de messagerie invalides.');
  }
  return { host, port, username, password };
}

async function sendMail(config, body) {
  const to = boundedText(body.to, 2048).trim();
  const subject = boundedText(body.subject, 998, '(Sans objet)').trim() || '(Sans objet)';
  const text = boundedText(body.body, 100000);
  const from = boundedText(body.fromAddress, 254).trim() ||
    (config.username.includes('@') ? config.username : `${config.username}@etu.univ-lyon1.fr`);
  if (!to || /[\r\n]/.test(to + subject) ||
      !/^[^\s<>@,;]+@(?:[a-z0-9-]+\.)*univ-lyon1\.fr$/i.test(from)) {
    throw new RequestError(400, 'Adresse ou objet invalide.');
  }
  const [destination] = await resolvePublic(DEFAULT_SMTP_HOST);
  for (const [port, secure] of [[587, false], [465, true]]) {
    const transporter = nodemailer.createTransport({
      host: destination.address,
      port,
      secure,
      requireTLS: !secure,
      tls: { servername: DEFAULT_SMTP_HOST, rejectUnauthorized: true },
      auth: { user: config.username, pass: config.password },
      connectionTimeout: 8000,
      greetingTimeout: 8000,
      socketTimeout: 12000
    });
    try {
      await transporter.sendMail({ from, to, subject, text });
      return from;
    } catch (error) {
      // Retrying is safe only when no message data could have been sent.
      if (port === 465 || !['CONN', 'EHLO', 'HELO', 'STARTTLS'].includes(error?.command)) throw error;
    } finally {
      transporter.close();
    }
  }
}

async function olderBoundary(client, oldestUid, total) {
  if (!total || oldestUid <= 1) return 0;
  const anchor = await client.fetchOne(String(oldestUid), { uid: true }, { uid: true });
  if (anchor) return anchor.seq - 1;
  let lower = 1;
  let upper = total;
  while (lower <= upper) {
    const middle = Math.floor((lower + upper) / 2);
    const message = await client.fetchOne(String(middle), { uid: true });
    if (!message) return 0;
    if (message.uid < oldestUid) lower = middle + 1;
    else upper = middle - 1;
  }
  return upper;
}

export default async function handler(req, res) {
  let client;
  let deadline;
  try {
    if (!prepareRequest(req, res)) return;
    const body = readJson(req);
    const action = body.action || 'sync';
    const session = webSession(req, res);
    if (action === 'disconnect') {
      await session.clear('mail');
      return res.status(200).json({ ok: true });
    }
    if (!['connect', 'import', 'sync', 'sent', 'older', 'mark_read', 'send'].includes(action)) {
      throw new RequestError(400, 'Action inconnue.');
    }
    const stored = await session.read('mail');
    if (action === 'import' && stored) return res.status(200).json({ ok: true });
    const initializing = action === 'connect' || action === 'import';
    const config = initializing ? credentials(body) : stored;
    if (!config) throw new RequestError(401, 'Reconnecte ta messagerie Lyon 1.');
    if (initializing || action === 'send') await chargeRate(req, 'mail-' + action, config.username, 12);
    else await chargeRate(req, 'mail-read', config.username, 120);
    if (action === 'send') {
      const fromAddress = await sendMail(config, body);
      return res.status(200).json({ ok: true, fromAddress });
    }
    const oldestUid = body.oldestUid;
    if (action === 'older' && (!Number.isSafeInteger(oldestUid) || oldestUid < 1 || oldestUid > 0xffffffff)) {
      throw new RequestError(400, 'Identifiant de message invalide.');
    }
    const uids = body.uids;
    if (action === 'mark_read' && (!Array.isArray(uids) || uids.length > 200 ||
        uids.some((uid) => !Number.isSafeInteger(uid) || uid < 1 || uid > 0xffffffff))) {
      throw new RequestError(400, 'Identifiants de messages invalides.');
    }

    client = await createImapClient(config);
    client.on('error', () => { /* The active command reports the error. */ });
    deadline = setTimeout(() => client.close(), 24_000);
    await client.connect();
    if (action === 'import') {
      await session.write('mail', config);
      return res.status(200).json({ ok: true });
    }
    if (action === 'sent') {
      const path = await findSentMailboxPath(client);
      if (!path) return res.status(200).json({ ok: true, messages: [] });
      const lock = await client.getMailboxLock(path, { readOnly: true });
      try {
        const total = client.mailbox?.exists || 0;
        const messages = await fetchRangeMessages(client, Math.max(1, total - 24), total, true);
        return res.status(200).json({ ok: true, messages });
      } finally {
        lock.release();
      }
    }

    const lock = await client.getMailboxLock('INBOX', { readOnly: action !== 'mark_read' });
    try {
      if (action === 'mark_read') {
        if (uids.length) await client.messageFlagsAdd(uids, ['\\Seen'], { uid: true });
        return res.status(200).json({ ok: true });
      }
      const total = client.mailbox?.exists || 0;
      const end = action === 'older' ? await olderBoundary(client, oldestUid, total) : total;
      const limit = action === 'older' ? OLDER_BATCH_SIZE : MAX_INITIAL_FETCH;
      const start = Math.max(1, end - limit + 1);
      const messages = await fetchRangeMessages(client, start, end, false, action === 'older' ? 65536 : 24576);
      if (action === 'connect') await session.write('mail', config);
      return res.status(200).json({
        ok: true, messages, hasMore: start > 1, uidValidity: String(client.mailbox?.uidValidity || '')
      });
    } finally {
      lock.release();
    }
  } catch (error) {
    if (error?.authenticationFailed || error?.responseCode === 535 || error?.code === 'EAUTH') {
      return publicError(res, new RequestError(401, 'Identifiant ou mot de passe messagerie refusé.'));
    }
    return publicError(res, error);
  } finally {
    clearTimeout(deadline);
    client?.close();
  }
}
