import { lookup } from 'node:dns/promises';
import { request } from 'node:https';
import { BlockList, isIP } from 'node:net';
import { createBrotliDecompress, createGunzip, createInflate } from 'node:zlib';

const lyon1Hosts = new Set([
  'cas.univ-lyon1.fr', 'edt.univ-lyon1.fr', 'adelb.univ-lyon1.fr', 'tomuss.univ-lyon1.fr'
]);
const nonPublic = new BlockList();
for (const [address, bits] of [
  ['0.0.0.0', 8], ['10.0.0.0', 8], ['100.64.0.0', 10], ['127.0.0.0', 8],
  ['169.254.0.0', 16], ['172.16.0.0', 12], ['192.0.0.0', 24], ['192.0.2.0', 24],
  ['192.88.99.0', 24], ['192.168.0.0', 16], ['198.18.0.0', 15], ['198.51.100.0', 24],
  ['203.0.113.0', 24], ['224.0.0.0', 3]
]) nonPublic.addSubnet(address, bits, 'ipv4');
for (const [address, bits] of [
  ['2001::', 23], ['2001:db8::', 32], ['2002::', 16], ['3fff::', 20]
]) nonPublic.addSubnet(address, bits, 'ipv6');
const globalV6 = new BlockList();
globalV6.addSubnet('2000::', 3, 'ipv6');

export function isPublicAddress(address) {
  const family = isIP(address);
  if (family === 4) return !nonPublic.check(address, 'ipv4');
  return family === 6 && globalV6.check(address, 'ipv6') && !nonPublic.check(address, 'ipv6');
}

export function isLyon1WebHost(hostname) {
  return lyon1Hosts.has(hostname);
}

export function calendarUrl(raw, policy = 'public') {
  if (typeof raw !== 'string' || raw.length > 4096) throw new Error('URL de calendrier invalide.');
  const value = raw.trim().replace(/^webcals?:\/\//i, 'https://');
  if (/[\u0000-\u0020\u007f\\]/.test(value)) throw new Error('URL de calendrier invalide.');
  const url = new URL(value);
  const host = url.hostname;
  if (url.protocol !== 'https:' || url.username || url.password || url.hash || url.port ||
      !host.includes('.') || isIP(host) || host.endsWith('.') ||
      /(?:^|\.)(?:localhost|local|internal|test|invalid)$/.test(host)) {
    throw new Error('Destination HTTPS non autorisée.');
  }
  if (policy === 'lyon1' && (!isLyon1WebHost(host) ||
      (host === 'cas.univ-lyon1.fr' && !/^\/cas(?:\/|$)/.test(url.pathname)))) {
    throw new Error('Destination Lyon 1 non autorisée.');
  }
  if (policy === 'public-calendar' && [...url.searchParams.keys()].some(
    (key) => /(?:token|secret|password|signature|api.?key|ticket|auth)/i.test(key)
  )) throw new Error('Un lien privé doit être configuré dans Douapp.');
  return url;
}

export async function resolvePublic(host) {
  const addresses = await lookup(host, { all: true });
  if (!addresses.length || addresses.some(({ address }) => !isPublicAddress(address))) {
    throw new Error('Destination réseau non autorisée.');
  }
  return addresses;
}

export function isCalendar(text) {
  return /^BEGIN:VCALENDAR\r?\n/i.test(text.trim()) && /\nEND:VCALENDAR$/i.test(text.trim());
}

export function isRss(text) {
  return /^\s*(?:<\?xml[^?]*\?>\s*)?<(?:rss|feed|rdf:RDF)(?=[\s>])/i.test(text) &&
    /<\/(?:rss|feed|rdf:RDF)>\s*$/i.test(text) && !/<!DOCTYPE/i.test(text);
}

function openResponse(url, { method, headers, body, signal }) {
  return new Promise((resolve, reject) => {
    const req = request(url, {
      method,
      headers: body == null ? headers : { ...headers, 'Content-Length': Buffer.byteLength(body) },
      signal,
      agent: false,
      rejectUnauthorized: true,
      lookup(host, options, callback) {
        resolvePublic(host).then((addresses) => {
          const usable = options.family
            ? addresses.filter(({ family }) => family === options.family)
            : addresses;
          if (!usable.length) return callback(new Error('Destination réseau indisponible.'));
          if (options.all) return callback(null, usable);
          callback(null, usable[0].address, usable[0].family);
        }, callback);
      }
    }, resolve);
    req.once('error', reject);
    req.end(body);
  });
}

// Each call validates a single destination. Only the caller decides how redirects are handled.
export async function requestHttps(raw, { policy = 'lyon1', method = 'GET', headers = {}, body,
  timeoutMs = 9000, signal, maxBytes = 12 * 1024 * 1024 } = {}) {
  const url = calendarUrl(raw, policy);
  const deadline = AbortSignal.timeout(timeoutMs);
  const res = await openResponse(url, {
    method, headers, body, signal: signal ? AbortSignal.any([signal, deadline]) : deadline
  });
  const responseHeaders = new Headers();
  for (let i = 0; i < res.rawHeaders.length; i += 2) {
    responseHeaders.append(res.rawHeaders[i], res.rawHeaders[i + 1]);
  }
  const status = res.statusCode;
  if (status >= 300 && status < 400) {
    res.destroy();
    return { status, ok: false, headers: responseHeaders, text: async () => '' };
  }

  const encoding = responseHeaders.get('content-encoding');
  const encodings = new Map([
    ['gzip', createGunzip], ['br', createBrotliDecompress], ['deflate', createInflate]
  ]);
  const decompress = encodings.get(encoding);
  if (encoding && encoding !== 'identity' && !decompress) {
    res.destroy();
    throw new Error('Encodage de réponse non pris en charge.');
  }
  const stream = decompress ? decompress() : res;
  if (decompress) {
    res.once('error', (err) => stream.destroy(err));
    res.pipe(stream);
  }
  const chunks = [];
  let length = 0;
  try {
    for await (const chunk of stream) {
      length += chunk.length;
      if (length > maxBytes) throw new Error('Réponse distante trop volumineuse.');
      chunks.push(chunk);
    }
    if (!res.complete) throw new Error('Réponse distante incomplète.');
  } finally {
    if (!res.complete) res.destroy();
  }
  const value = Buffer.concat(chunks, length).toString('utf8');
  return { status, ok: status >= 200 && status < 300, headers: responseHeaders, text: async () => value };
}
