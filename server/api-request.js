import { timingSafeEqual } from 'node:crypto';

export class RequestError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

export function cookies(req) {
  const entries = (req.headers?.cookie || '').split(';').map((part) => {
    const split = part.indexOf('=');
    return split > 0 ? [part.slice(0, split).trim(), part.slice(split + 1).trim()] : [];
  }).filter((entry) => entry.length === 2);
  return new Map(entries);
}

export function publicError(res, error) {
  if (error instanceof RequestError && error.status === 429) res.setHeader('Retry-After', '60');
  if (error instanceof RequestError) return res.status(error.status).json({ ok: false, error: error.message });
  return res.status(502).json({ ok: false, error: 'Le service est temporairement indisponible.' });
}

export function prepareRequest(req, res, allowedMethod = 'POST') {
  res.setHeader('Cache-Control', 'no-store, private');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('Referrer-Policy', 'no-referrer');
  res.setHeader('Allow', `${allowedMethod}, OPTIONS`);
  const { host, origin, 'sec-fetch-site': fetchSite } = req.headers || {};
  const allowedOrigins = (process.env.DOUAPP_WEB_ORIGINS || '').split(',').map((item) => item.trim());
  if (host) allowedOrigins.push(`https://${host}`);
  if (process.env.NODE_ENV !== 'production' && /^(localhost|127\.0\.0\.1)(:\d+)?$/.test(host || '')) {
    allowedOrigins.push(`http://${host}`);
  }
  if ((origin && !allowedOrigins.includes(origin)) ||
      (fetchSite && fetchSite !== 'same-origin' && fetchSite !== 'none')) {
    throw new RequestError(403, 'Origine non autorisée.');
  }
  if (req.method === 'OPTIONS') {
    res.status(204).end();
    return false;
  }
  if (req.method !== allowedMethod) throw new RequestError(405, 'Méthode non autorisée.');
  if (allowedMethod === 'POST') {
    if (req.headers['x-douapp-request'] !== '1' || !origin) {
      throw new RequestError(403, 'Requête non autorisée.');
    }
    if (!/^application\/json(?:\s*;|$)/i.test(req.headers['content-type'] || '')) {
      throw new RequestError(415, 'Contenu JSON requis.');
    }
    const jar = cookies(req);
    const csrf = jar.get('__Host-douapp-csrf');
    const supplied = req.headers['x-douapp-csrf'];
    if (jar.has('__Host-douapp') && (!/^[\w-]{43}$/.test(csrf || '') ||
        typeof supplied !== 'string' || !/^[\w-]{43}$/.test(supplied) ||
        !timingSafeEqual(Buffer.from(csrf), Buffer.from(supplied)))) {
      throw new RequestError(403, 'Requête non autorisée.');
    }
  }
  return true;
}

export function readJson(req) {
  let body = req.body;
  try {
    if (typeof body !== 'string') body = JSON.stringify(body ?? {});
    if (Buffer.byteLength(body) > 160 * 1024) throw new RequestError(413, 'Requête trop volumineuse.');
    body = JSON.parse(body);
    if (!body || typeof body !== 'object' || Array.isArray(body)) throw new Error();
  } catch (error) {
    if (error instanceof RequestError) throw error;
    throw new RequestError(400, 'Requête JSON invalide.');
  }
  return body;
}

export function boundedText(value, maxLength, fallback = '') {
  if (value === undefined || value === null) return fallback;
  if (typeof value !== 'string' || value.length > maxLength) {
    throw new RequestError(400, 'Paramètre invalide.');
  }
  return value;
}
