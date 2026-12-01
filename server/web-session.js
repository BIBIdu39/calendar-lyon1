import { createCipheriv, createDecipheriv, createHash, createHmac, randomBytes } from 'node:crypto';
import { isIP } from 'node:net';
import { cookies, RequestError } from './api-request.js';

const sessionName = '__Host-douapp';
const csrfName = '__Host-douapp-csrf';
const lifetime = 14 * 24 * 60 * 60;
const attributes = 'Path=/; Secure; SameSite=Strict';

function configuration() {
  const { DOUAPP_SESSION_REDIS_URL: endpoint, DOUAPP_SESSION_REDIS_TOKEN: token,
    DOUAPP_SESSION_KEY: secret } = process.env;
  const key = Buffer.from(secret || '', 'base64');
  if (!endpoint || !token || key.length !== 32) {
    throw new RequestError(503, 'La session web est temporairement indisponible.');
  }
  const url = new URL(endpoint);
  if (url.protocol !== 'https:' || url.username || url.password) throw new Error('Invalid session store');
  return { url, token, key };
}

async function redis({ url, token }, command) {
  const response = await fetch(url, {
    method: 'POST',
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: JSON.stringify(command),
    redirect: 'error',
    signal: AbortSignal.timeout(4000)
  });
  if (!response.ok) throw new Error('Session store unavailable');
  const data = await response.json();
  if (data.error) throw new Error('Session store unavailable');
  return data.result;
}

function protect(key, storageKey, value) {
  const iv = randomBytes(12);
  const cipher = createCipheriv('aes-256-gcm', key, iv);
  cipher.setAAD(Buffer.from(storageKey));
  const ciphertext = Buffer.concat([cipher.update(JSON.stringify(value)), cipher.final()]);
  return Buffer.concat([iv, cipher.getAuthTag(), ciphertext]).toString('base64url');
}

function unprotect(key, storageKey, value) {
  const data = Buffer.from(value, 'base64url');
  const decipher = createDecipheriv('aes-256-gcm', key, data.subarray(0, 12));
  decipher.setAuthTag(data.subarray(12, 28));
  decipher.setAAD(Buffer.from(storageKey));
  return JSON.parse(Buffer.concat([decipher.update(data.subarray(28)), decipher.final()]).toString());
}

function keyFor(id, name) {
  return `douapp:session:{${createHash('sha256').update(id).digest('hex')}}:${name}`;
}

export function clientIp(req) {
  const onVercel = Boolean(process.env.VERCEL || process.env.VERCEL_ENV || req.headers?.['x-vercel-id']);
  const forwarded = onVercel ? String(req.headers?.['x-vercel-forwarded-for'] || '') : '';
  const candidate = forwarded.split(',')[0].trim().replace(/^::ffff:/i, '');
  if (candidate && isIP(candidate)) return candidate;
  const socketIp = String(req.socket?.remoteAddress || '').trim().replace(/^::ffff:/i, '');
  return socketIp && isIP(socketIp) ? socketIp : 'unknown';
}

export async function chargeRate(req, action, account, limit) {
  const config = configuration();
  const ip = clientIp(req);
  const key = (identity) => 'douapp:rate:{rate}:' + createHmac('sha256', config.key)
    .update(`${action}:${identity}`).digest('hex');
  const script = [
    'local total = 0',
    'for i, k in ipairs(KEYS) do',
    '  local current = redis.call("INCR", k)',
    '  if current == 1 then redis.call("EXPIRE", k, 60) end',
    '  if current > total then total = current end',
    'end',
    'return total'
  ].join('\n');
  const keys = [key(`ip:${ip}`)];
  if (account) keys.push(key(`account:${account.toLowerCase()}`));
  const count = await redis(config, ['EVAL', script, keys.length, ...keys]);
  if (count > limit) throw new RequestError(429, 'Trop de requêtes. Réessaie dans une minute.');
}

export function webSession(req, res) {
  const jar = cookies(req);
  const cookie = jar.get(sessionName);
  let id = /^[\w-]{43}$/.test(cookie || '') ? cookie : null;

  function setCookies(key) {
    const csrf = createHmac('sha256', key).update(`csrf:${id}`).digest('base64url');
    res.setHeader('Set-Cookie', [
      `${sessionName}=${id}; ${attributes}; HttpOnly; Max-Age=${lifetime}`,
      `${csrfName}=${csrf}; ${attributes}; Max-Age=${lifetime}`
    ]);
  }

  return {
    async read(part) {
      if (!id) return null;
      const config = configuration();
      const storageKey = keyFor(id, part);
      const value = await redis(config, ['GETEX', storageKey, 'EX', lifetime]);
      if (!value) return null;
      const record = unprotect(config.key, storageKey, value);
      setCookies(config.key);
      return record;
    },
    async write(part, value) {
      const config = configuration();
      const nextId = id || randomBytes(32).toString('base64url');
      const storageKey = keyFor(nextId, part);
      await redis(config, ['SET', storageKey, protect(config.key, storageKey, value), 'EX', lifetime]);
      id = nextId;
      setCookies(config.key);
    },
    async update(part, value) {
      if (!id) return;
      const config = configuration();
      const storageKey = keyFor(id, part);
      await redis(config, ['SET', storageKey, protect(config.key, storageKey, value), 'XX', 'KEEPTTL']);
    },
    async clear(part) {
      if (id) await redis(configuration(), ['DEL', keyFor(id, part)]);
    },
    async logout() {
      if (id) await redis(configuration(), ['DEL', keyFor(id, 'lyon1'), keyFor(id, 'mail')]);
      res.setHeader('Set-Cookie', [
        `${sessionName}=; ${attributes}; HttpOnly; Max-Age=0`,
        `${csrfName}=; ${attributes}; Max-Age=0`
      ]);
      id = null;
    }
  };
}
