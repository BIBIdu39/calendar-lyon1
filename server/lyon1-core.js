// @ts-nocheck
// Core server-side connector for Université Claude Bernard Lyon 1 (CAS + ADE Direct Planning + Tomuss)
// Stateless: credentials are forwarded directly over HTTPS to cas.univ-lyon1.fr and never stored server-side.

import { calendarUrl, isCalendar, isLyon1WebHost, isRss, requestHttps } from './outbound.js';

const USER_AGENT =
  'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36';

const CAS_LOGIN_URL = 'https://cas.univ-lyon1.fr/cas/login';
const EDT_DIRECT_INDEX_URL = 'https://edt.univ-lyon1.fr/direct/index.jsp';
const EDT_MYPLANNING_URL = 'https://edt.univ-lyon1.fr/direct/myplanning.jsp';
const EDT_PORTAL_URL = 'https://edt.univ-lyon1.fr/portal/index.html';
const EDT_GWT_BASE = 'https://edt.univ-lyon1.fr/direct/gwtdirectplanning/';
const TOMUSS_URL = 'https://tomuss.univ-lyon1.fr/';

export function validateExternalCalendarUrl(rawUrl, requireLyon1 = false) {
  return calendarUrl(rawUrl, requireLyon1 ? 'lyon1' : 'public').toString();
}

function normalizeCookiePath(path) {
  if (!path || path === '/') return '/';
  const trimmed = String(path).trim();
  if (!trimmed || trimmed === '/') return '/';
  return trimmed.replace(/\/+$/, '') || '/';
}

// Path-aware CookieJar so edt.univ-lyon1.fr JSESSIONID cookies for /direct, /portal, and /jsp never clobber each other!
class CookieJar {
  constructor(initial = []) {
    // Array of { domain, path, name, value }
    this.entries = [];
    if (Array.isArray(initial)) {
      initial.slice(0, 100)
        .filter((c) => typeof c?.domain === 'string' && typeof c.name === 'string')
        .forEach((c) => this.setCookie(c.domain, c.path, c.name, c.value, {
          hostOnly: c.hostOnly ?? c.domain !== 'univ-lyon1.fr',
          expiresAt: c.expiresAt
        }));
    } else if (initial && typeof initial === 'object') {
      // Backwards-compatible with old { domain: { name: value } } format
      for (const [domain, cookies] of Object.entries(initial)) {
        if (cookies && typeof cookies === 'object') {
          for (const [name, value] of Object.entries(cookies)) {
            if (typeof value === 'string') {
              this.setCookie(domain, '/', name, value);
            }
          }
        }
      }
    }
  }

  setCookie(domain, path, name, value, { hostOnly = true, expiresAt } = {}) {
    const d = String(domain).toLowerCase().replace(/^\./, '');
    const p = normalizeCookiePath(typeof path === 'string' && path.startsWith('/') && path.length <= 512 ? path : '/');
    if ((!isLyon1WebHost(d) && d !== 'univ-lyon1.fr') ||
        !/^[!#$%&'*+.^_`|~0-9A-Za-z-]{1,128}$/.test(name) ||
        typeof value !== 'string' || value.length > 4096 || /[\x00-\x20\x7f;,]/.test(value)) return;
    const idx = this.entries.findIndex((c) => c.domain === d && c.path === p && c.name === name);
    if (!value || value === '""' || (Number.isFinite(expiresAt) && expiresAt <= Date.now())) {
      if (idx >= 0) this.entries.splice(idx, 1);
      return;
    }
    const entry = { domain: d, path: p, name, value, hostOnly: hostOnly !== false, expiresAt };
    if (idx >= 0) this.entries[idx] = entry;
    else if (this.entries.length < 100) this.entries.push(entry);
  }

  clearCookiesFor(domain, pathPrefix = null) {
    const d = String(domain).toLowerCase().replace(/^\./, '');
    const normPrefix = pathPrefix ? normalizeCookiePath(pathPrefix) : null;
    this.entries = this.entries.filter((c) => {
      if (c.domain !== d) return true;
      if (!normPrefix) return false;
      return !(c.path === normPrefix || c.path.startsWith(normPrefix + '/'));
    });
  }

  capture(urlStr, headers) {
    let parsed;
    try {
      parsed = new URL(urlStr);
    } catch {
      return;
    }
    const setCookies =
      typeof headers.getSetCookie === 'function'
        ? headers.getSetCookie()
        : headers.get('set-cookie')
          ? [headers.get('set-cookie')]
          : [];

    for (const raw of setCookies) {
      if (!raw) continue;
      const parts = raw.split(';').map((p) => p.trim());
      const [nameVal, ...attrs] = parts;
      const eqIdx = nameVal.indexOf('=');
      if (eqIdx <= 0) continue;
      const name = nameVal.slice(0, eqIdx).trim();
      const value = nameVal.slice(eqIdx + 1).trim();

      let domain = parsed.hostname;
      let path = parsed.pathname.slice(0, parsed.pathname.lastIndexOf('/')) || '/';
      let hostOnly = true;
      let expiresAt;
      let maxAge;
      for (const attr of attrs) {
        const lower = attr.toLowerCase();
        if (lower.startsWith('domain=')) {
          domain = attr.slice(7).trim().replace(/^\./, '');
          hostOnly = false;
        } else if (lower.startsWith('path=')) {
          path = attr.slice(5).trim() || '/';
        } else if (lower.startsWith('max-age=')) {
          maxAge = Number(attr.slice(8));
        } else if (lower.startsWith('expires=')) {
          expiresAt = Date.parse(attr.slice(8));
        }
      }

      domain = domain.toLowerCase();
      if (parsed.hostname === domain || parsed.hostname.endsWith('.' + domain)) {
        if (Number.isFinite(maxAge)) expiresAt = Date.now() + maxAge * 1000;
        this.setCookie(domain, path, name, value, { hostOnly, expiresAt });
      }
    }
  }

  headerFor(urlStr) {
    let parsed;
    try {
      parsed = new URL(urlStr);
    } catch {
      return '';
    }
    const host = parsed.hostname.toLowerCase();
    const pathname = parsed.pathname || '/';

    // Prefer more specific paths first (RFC 6265)
    const matching = this.entries
      .filter((c) => {
        const hostOk = host === c.domain || (!c.hostOnly && host.endsWith('.' + c.domain));
        const pathOk =
          c.path === '/' || pathname === c.path || pathname.startsWith(c.path + '/');
        return hostOk && pathOk && (!Number.isFinite(c.expiresAt) || c.expiresAt > Date.now());
      })
      .sort((a, b) => b.path.length - a.path.length);

    // Deduplicate by cookie name keeping the most specific path match
    const seen = new Set();
    const pairs = [];
    for (const c of matching) {
      if (!seen.has(c.name)) {
        seen.add(c.name);
        pairs.push(`${c.name}=${c.value}`);
      }
    }
    return pairs.join('; ');
  }

  hasCookie(name) {
    return this.entries.some((c) => c.name === name);
  }

  toJSON() {
    return this.entries;
  }
}

export function sanitizeLyon1Cookies(entries) {
  return new CookieJar(Array.isArray(entries) ? entries : []).toJSON();
}

export async function fetchWithRedirects(jar, url, options = {}, maxHops = 10) {
  let currentUrl = url;
  let currentMethod = options.method || 'GET';
  let currentBody = options.body;
  let currentHeaders = { ...(options.headers || {}) };
  const hops = [];
  const deadline = AbortSignal.timeout(options.timeoutMs || 9000);
  const policy = options.policy || 'lyon1';

  for (let hop = 0; hop < maxHops; hop++) {
    const destination = calendarUrl(currentUrl, policy);
    currentUrl = destination.toString();
    hops.push(currentUrl);
    const cookieHeader = policy === 'lyon1' ? jar?.headerFor(currentUrl) : '';
    const headers = {
      'User-Agent': USER_AGENT,
      Accept: 'text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8',
      'Accept-Language': 'fr-FR,fr;q=0.9,en;q=0.8',
      ...currentHeaders
    };
    if (cookieHeader) headers.Cookie = cookieHeader;

    if (currentMethod === 'POST' && destination.origin !== options.postOrigin) {
      throw new Error('Destination de connexion non autorisée.');
    }
    const res = await requestHttps(currentUrl, {
      policy,
      method: currentMethod,
      headers,
      body: currentMethod === 'GET' || currentMethod === 'HEAD' ? undefined : currentBody,
      timeoutMs: options.timeoutMs || 9000,
      signal: deadline
    });
    if (policy === 'lyon1') jar?.capture(currentUrl, res.headers);

    if (res.status >= 300 && res.status < 400) {
      const loc = res.headers.get('location');
      if (!loc) return { res, url: currentUrl, text: '', hops };
      const next = calendarUrl(new URL(loc, currentUrl).toString(), policy);
      if (next.origin !== destination.origin) {
        for (const header of ['Authorization', 'Cookie', 'Referer', 'Origin']) delete currentHeaders[header];
      }
      currentUrl = next.toString();
      if (res.status === 301 || res.status === 302 || res.status === 303) {
        currentMethod = 'GET';
        currentBody = undefined;
        delete currentHeaders['Content-Type'];
        delete currentHeaders['Origin'];
      }
      continue;
    }

    const text = await res.text();
    return { res, url: currentUrl, text, hops };
  }

  throw new Error('Trop de redirections lors de la connexion au portail Lyon 1.');
}

// Cached GWT Direct Planning configuration (auto-refreshed every 30 min from live Lyon 1 ADE)
let gwtConfigCache = {
  fetchedAt: 0,
  permutation: '16F5CC902B1A55BF567E5E1F1B02C0D1',
  myPlanningStrong: 'E3E2173A11FF04C6E8A538A7E7A002AF',
  directPlanningStrong: 'AF8E80FD952FAE1F1E1D64FCA0763541',
  webClientStrong: '5EB99F51B592E97DD3B5315B286394D6'
};

async function getGwtConfig(forceRefresh = false) {
  // Use verified Lyon 1 ADE GWT constants instantly (0ms) to avoid downloading multi-MB .cache.html on Vercel cold starts
  if (!forceRefresh) {
    return gwtConfigCache;
  }
  if (Date.now() - gwtConfigCache.fetchedAt < 30 * 60 * 1000) {
    return gwtConfigCache;
  }
  try {
    const ctrl = new AbortController();
    const t = setTimeout(() => ctrl.abort(), 2500);
    const r = await requestHttps(EDT_GWT_BASE + 'gwtdirectplanning.nocache.js', {
      headers: { 'User-Agent': USER_AGENT },
      signal: ctrl.signal
    }).finally(() => clearTimeout(t));
    if (r.ok) {
      const txt = await r.text();
      const perm = txt.match(/['"]([A-F0-9]{32})['"]/)?.[1];
      if (perm && perm !== gwtConfigCache.permutation) {
        const ctrl2 = new AbortController();
        const t2 = setTimeout(() => ctrl2.abort(), 3000);
        const r2 = await requestHttps(EDT_GWT_BASE + perm + '.cache.html', {
          headers: { 'User-Agent': USER_AGENT },
          signal: ctrl2.signal
        }).finally(() => clearTimeout(t2));
        if (r2.ok) {
          const js = await r2.text();
          const mp = js.match(/'MyPlanningClientServiceProxy','([A-F0-9]{32})'/)?.[1];
          const dp = js.match(/'DirectPlanningServiceProxy','([A-F0-9]{32})'/)?.[1];
          const wc = js.match(/'WebClientServiceProxy','([A-F0-9]{32})'/)?.[1];
          gwtConfigCache = {
            fetchedAt: Date.now(),
            permutation: perm,
            myPlanningStrong: mp || gwtConfigCache.myPlanningStrong,
            directPlanningStrong: dp || gwtConfigCache.directPlanningStrong,
            webClientStrong: wc || gwtConfigCache.webClientStrong
          };
        }
      } else {
        gwtConfigCache.fetchedAt = Date.now();
      }
    }
  } catch {
    // Keep verified fallbacks
  }
  return gwtConfigCache;
}

const GWT_B64 = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_$';
function encodeGwtLong(num) {
  let n = BigInt(num || 0);
  if (n === 0n) return 'A';
  let out = '';
  while (n > 0n) {
    out = GWT_B64[Number(n & 63n)] + out;
    n >>= 6n;
  }
  return out;
}

export function parseGwtResponse(text) {
  if (!text || !text.startsWith('//OK[')) return null;
  try {
    const inner = text.slice(4);
    const tableMatch = inner.match(/,(\[(?:"(?:\\.|[^"\\])*"(?:,"(?:\\.|[^"\\])*")*)?\]),\d+,\d+\]$/);
    // GWT RPC encodes JS escapes like \x3D (=), \x27 ('), \x26 (&), \' which are valid JS but invalid JSON
    const rawTable = tableMatch ? tableMatch[1] : null;
    const jsonSafeTable = rawTable
      ? rawTable.replace(/\\(\\|x([0-9a-fA-F]{2})|')/g, (m, esc, hex) => {
          if (esc === '\\') return '\\\\';
          if (hex) return `\\u00${hex}`;
          if (esc === "'") return "'";
          return m;
        })
      : null;
    const stringTable = jsonSafeTable ? JSON.parse(jsonSafeTable) : [];
    const prefixNumsStr = tableMatch ? inner.slice(1, inner.length - tableMatch[0].length) : inner.slice(1, -1);
    const tokens = prefixNumsStr ? prefixNumsStr.split(',').map((t) => t.trim()) : [];
    return { raw: text, tokens, stringTable };
  } catch {
    return null;
  }
}

async function callGwtRpc(jar, proxyName, payload, referer = EDT_DIRECT_INDEX_URL) {
  const cfg = await getGwtConfig();
  const url = EDT_GWT_BASE + proxyName;
  const cookieHeader = jar.headerFor(url);
  const headers = {
    'User-Agent': USER_AGENT,
    'Content-Type': 'text/x-gwt-rpc; charset=UTF-8',
    'X-GWT-Permutation': cfg.permutation,
    'X-GWT-Module-Base': EDT_GWT_BASE,
    Origin: 'https://edt.univ-lyon1.fr',
    Referer: referer
  };
  if (cookieHeader) headers.Cookie = cookieHeader;

  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 12000);
  try {
    const res = await requestHttps(url, {
      method: 'POST',
      headers,
      body: payload,
      signal: controller.signal
    });
    jar.capture(url, res.headers);
    const text = await res.text();
    return { status: res.status, text, parsed: parseGwtResponse(text) };
  } finally {
    clearTimeout(timer);
  }
}

// ============================================================================
// Exact ADE Direct Planning custom wire-format parser (sG/wG/tG/yG/uG/UM/ZM/dN/yP/rP)
// Matches decompiled 16F5CC902B1A55BF567E5E1F1B02C0D1.cache.html
// ============================================================================

function adeReadHeader(str, cur) {
  if (str[cur.i] !== '{') {
    throw new Error(`Expected '{' at ${cur.i}`);
  }
  cur.i += 1;
  let db = false;
  if (str[cur.i] === '}') {
    db = true;
    cur.i += 1;
  }
  return db;
}

function adeReadQuotedRaw(str, cur) {
  if (str[cur.i] !== '"') {
    throw new Error(`Expected '"' at ${cur.i}`);
  }
  const start = cur.i + 1;
  const end = str.indexOf('"', start);
  if (end === -1) {
    throw new Error(`Unterminated '"' at ${cur.i}`);
  }
  cur.i = end + 1;
  return str.slice(start, end);
}

function adeReadInt(str, cur) {
  const raw = adeReadQuotedRaw(str, cur);
  if (raw === '') return null;
  const n = parseInt(raw, 10);
  return Number.isNaN(n) ? null : n;
}

function adeReadBool(str, cur) {
  const raw = adeReadQuotedRaw(str, cur);
  if (raw === '') return null;
  return raw.toLowerCase() === 'true';
}

function adeReadDouble(str, cur) {
  const raw = adeReadQuotedRaw(str, cur);
  if (raw === '') return null;
  const n = parseFloat(raw);
  return Number.isNaN(n) ? null : n;
}

function adeReadString(str, cur) {
  const raw = adeReadQuotedRaw(str, cur);
  return raw.replace(/&quot;/g, '"');
}

function adeReadCount(str, cur) {
  if (str[cur.i] !== '[') {
    throw new Error(`Expected '[' at ${cur.i}`);
  }
  const close = str.indexOf(']', cur.i + 1);
  if (close === -1) {
    throw new Error(`Unterminated '[' at ${cur.i}`);
  }
  const n = parseInt(str.slice(cur.i + 1, close), 10);
  cur.i = close + 1;
  return Number.isNaN(n) ? 0 : n;
}

// LJ: PJ/QJ field {type, key, label, value, p, u}
function adeReadField(str, cur) {
  adeReadHeader(str, cur);
  const type = adeReadString(str, cur);
  const key = adeReadString(str, cur);
  const label = adeReadString(str, cur);
  const value = adeReadString(str, cur);
  const p = adeReadBool(str, cur);
  const u = adeReadBool(str, cur);
  return { type, key, label, value, p, u };
}

// UM: WM resource/folder base
function adeReadResourceBase(str, cur) {
  adeReadHeader(str, cur);
  const id = adeReadInt(str, cur); // a.k
  const isFolder = Boolean(adeReadBool(str, cur)); // a.n
  const j = adeReadInt(str, cur);
  const f = adeReadInt(str, cur);
  const r = adeReadInt(str, cur);
  const g = adeReadInt(str, cur);
  const p = adeReadInt(str, cur);
  const o = Boolean(adeReadBool(str, cur));
  const fieldCount = adeReadCount(str, cur);
  const fields = [];
  for (let i = 0; i < fieldCount; i++) {
    fields.push(adeReadField(str, cur));
  }
  const category = adeReadString(str, cur); // a.q (in ADE search results, this holds the resource/folder display name!)
  const nameField =
    fields.find((fld) => /^name$/i.test(fld.key)) ||
    fields.find((fld) => fld.value && fld.value.trim().length > 0);
  const name = (nameField?.value || category || '').trim();
  return { id, isFolder, j, f, r, g, p, o, fields, category, name };
}

// ZM: $M search result leaf
function adeReadSearchLeaf(str, cur) {
  const base = adeReadResourceBase(str, cur);
  const extraCount = adeReadCount(str, cur);
  const extraIds = [];
  for (let i = 0; i < extraCount; i++) {
    extraIds.push(adeReadInt(str, cur));
  }
  return { ...base, extraIds };
}

// dN: gN SearchResultFolder (recursive!)
function adeReadSearchFolder(str, cur) {
  const base = adeReadResourceBase(str, cur);
  const leafCount = adeReadCount(str, cur);
  const leaves = [];
  for (let i = 0; i < leafCount; i++) {
    leaves.push(adeReadSearchLeaf(str, cur));
  }
  const subCount = adeReadCount(str, cur);
  const subfolders = [];
  for (let i = 0; i < subCount; i++) {
    subfolders.push(adeReadSearchFolder(str, cur));
  }
  return { ...base, leaves, subfolders };
}

export function parseAdeSearchResultFolder(rawStr) {
  if (!rawStr || typeof rawStr !== 'string' || !rawStr.startsWith('{')) {
    return null;
  }
  try {
    const cur = { i: 0 };
    return adeReadSearchFolder(rawStr, cur);
  } catch {
    return null;
  }
}

// yP: AP tree resource node (method4getChildren item)
function adeReadTreeNode(str, cur) {
  const base = adeReadResourceBase(str, cur);
  const a = adeReadString(str, cur);
  const b = adeReadInt(str, cur);
  const d = adeReadInt(str, cur);
  const cCount = adeReadCount(str, cur);
  for (let i = 0; i < cCount; i++) {
    // QO
    adeReadHeader(str, cur);
    adeReadInt(str, cur); // g
    adeReadString(str, cur); // j
    adeReadBool(str, cur); // i
    adeReadString(str, cur); // b
    adeReadInt(str, cur); // a
    adeReadDouble(str, cur); // o
    adeReadDouble(str, cur); // p
    adeReadBool(str, cur); // f
    // aR
    adeReadHeader(str, cur);
    adeReadString(str, cur);
    adeReadString(str, cur);
    adeReadInt(str, cur); // n
    adeReadString(str, cur); // c
    adeReadString(str, cur); // d
    adeReadString(str, cur); // e
  }
  const eCount = adeReadCount(str, cur);
  for (let i = 0; i < eCount; i++) {
    // IR
    adeReadHeader(str, cur);
    adeReadInt(str, cur); // d
    adeReadString(str, cur); // e
    adeReadInt(str, cur); // a
    adeReadBool(str, cur); // b
    adeReadBool(str, cur); // c
  }
  return { ...base, extraA: a, extraB: b, extraD: d };
}

// rP: bQ tree children response (method4getChildren return value!)
export function parseAdeTreeChildren(rawStr) {
  if (!rawStr || typeof rawStr !== 'string' || !rawStr.startsWith('{')) {
    return null;
  }
  try {
    const cur = { i: 0 };
    adeReadHeader(rawStr, cur);
    adeReadQuotedRaw(rawStr, cur); // a.d (long)
    const parent = adeReadTreeNode(rawStr, cur);
    const childCount = adeReadCount(rawStr, cur);
    const children = [];
    for (let i = 0; i < childCount; i++) {
      children.push(adeReadTreeNode(rawStr, cur));
    }
    const hasMore = Boolean(adeReadBool(rawStr, cur));
    return { parent, children, hasMore };
  } catch {
    return null;
  }
}

function escapeAdeString(val) {
  return String(val ?? '').replace(/"/g, '&quot;');
}

// zP: serialize an AP tree node to pass into method4getChildren
function serializeAdeTreeNode(node) {
  const k = node?.id ?? -100;
  const n = node?.isFolder ?? true;
  const j = node?.j ?? -1;
  const f = node?.f ?? -1;
  const r = node?.r ?? -1;
  const g = node?.g ?? -1;
  const p = node?.p ?? 0;
  const o = node?.o ?? false;
  const q = escapeAdeString(node?.category ?? '');
  const a = escapeAdeString(node?.extraA ?? '');
  const b = node?.extraB ?? 0;
  const d = node?.extraD ?? 0;
  return `{"${k}""${n}""${j}""${f}""${r}""${g}""${p}""${o}"[0]"${q}""${a}""${b}""${d}"[0][0]`;
}

// ============================================================================
// ADE GWT Session Establishment (Q3b -> method39isSsoConnected -> R3b -> P3b)
// ============================================================================

function extractTicketFromPageResult(pageRes) {
  const urlsToInspect = [pageRes?.url, ...(pageRes?.hops || [])].filter(Boolean);
  for (const u of urlsToInspect) {
    try {
      const parsed = new URL(u);
      const ticket = parsed.searchParams.get('ticket');
      if (ticket) {
        return { ticket, search: parsed.search || `?ticket=${ticket}` };
      }
    } catch {
      // Ignore malformed URL
    }
  }
  return { ticket: null, search: null };
}

function extractProjectsFromGwtProjectList(parsed) {
  if (!parsed) return [];
  const { tokens, stringTable } = parsed;
  const projects = [];
  const projTypeIdx = stringTable.findIndex((s) => s.includes('rpc.data.Project/')) + 1;

  if (projTypeIdx > 0) {
    for (let i = 0; i < tokens.length; i++) {
      if (Number(tokens[i]) === projTypeIdx) {
        // GWT reads right-to-left: oR reads b.a (int id), b.b (String name), bool
        const idNum = Number(tokens[i - 1]);
        const nameIdx = Number(tokens[i - 2]);
        const name =
          Number.isInteger(nameIdx) && nameIdx >= 1 && nameIdx <= stringTable.length
            ? stringTable[nameIdx - 1]
            : '';
        if (Number.isInteger(idNum) && idNum >= 0 && idNum < 10000) {
          projects.push({ id: String(idNum), name });
        }
      }
    }
  }

  return projects;
}

function extractProjectsFromLoginResponse(parsed) {
  if (!parsed) return [];
  const { tokens, stringTable } = parsed;
  const projects = [];
  const ppIdx = stringTable.findIndex((s) => s.includes('ProjectParameter/')) + 1;
  if (ppIdx > 0) {
    for (let i = 0; i < tokens.length; i++) {
      if (Number(tokens[i]) === ppIdx) {
        // Scan nearby tokens for small integer projectId and year-like string name
        let name = '';
        for (let j = Math.max(0, i - 14); j < i; j++) {
          const idx = Number(tokens[j]);
          if (Number.isInteger(idx) && idx >= 1 && idx <= stringTable.length) {
            const s = stringTable[idx - 1];
            if (s && !s.startsWith('com.') && !s.startsWith('java.') && s.length >= 2) {
              name = s;
            }
          }
        }
        for (let j = Math.max(0, i - 14); j < i; j++) {
          const val = tokens[j];
          if (/^\d{1,3}$/.test(val)) {
            const num = Number(val);
            if (num >= 0 && num <= 200 && num !== ppIdx) {
              if (!projects.some((p) => p.id === String(num))) {
                projects.push({ id: String(num), name });
                break;
              }
            }
          }
        }
      }
    }
  }
  return projects;
}

function buildDirectLoginPayload(cfg, clientIdToken, opts) {
  const {
    a = '0',
    d = '1',
    e = '1',
    loc = 'en',
    search = null,
    ticket = null,
    proxy = 'WebClientServiceProxy'
  } = opts;
  const isWebClient = proxy === 'WebClientServiceProxy';
  const strongName = isWebClient ? cfg.webClientStrong : cfg.myPlanningStrong;
  const serviceIface = isWebClient
    ? 'com.adesoft.gwt.core.client.rpc.WebClientServiceProxy'
    : 'com.adesoft.gwt.directplan.client.rpc.MyPlanningClientServiceProxy';

  const strings = [
    EDT_GWT_BASE, // 1
    strongName, // 2
    serviceIface, // 3
    'method1login', // 4
    'J', // 5
    'com.adesoft.gwt.core.client.rpc.data.LoginRequest/3705388826', // 6
    'java.lang.String/2004016611', // 7
    'com.adesoft.gwt.directplan.client.rpc.data.DirectLoginRequest/635437471', // 8
    '', // 9
    loc // 10
  ];

  let jIdx = '0';
  let kIdx = '0';
  if (search) {
    strings.push(search);
    jIdx = String(strings.length);
  }
  if (ticket) {
    strings.push(ticket);
    kIdx = String(strings.length);
  }

  return [
    '7', '0', String(strings.length),
    ...strings,
    '1', '2', '3', '4', '3', '5', '6', '7',
    clientIdToken,
    '8', a, '0', '0', d, e, '9', '9', '-1', jIdx, kIdx,
    '10', ''
  ].join('|');
}

async function callLoadProject(jar, cfg, clientIdToken, projectId, referer) {
  const safeId = /^\d{1,6}$/.test(String(projectId)) ? String(projectId) : '1';
  // Exact P3b call: WebClientServiceProxy.method6loadProject(clientId, projectId, false)
  const wcPayload = [
    '7', '0', '7',
    EDT_GWT_BASE,
    cfg.webClientStrong,
    'com.adesoft.gwt.core.client.rpc.WebClientServiceProxy',
    'method6loadProject',
    'J', 'I', 'Z',
    '1', '2', '3', '4', '3', '5', '6', '7',
    clientIdToken, safeId, '0', ''
  ].join('|');
  await callGwtRpc(jar, 'WebClientServiceProxy', wcPayload, referer);

  // Also DirectPlanningServiceProxy.method13loadProject(clientId, projectId, true)
  const dpPayload = [
    '7', '0', '7',
    EDT_GWT_BASE,
    cfg.directPlanningStrong,
    'com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy',
    'method13loadProject',
    'J', 'I', 'Z',
    '1', '2', '3', '4', '3', '5', '6', '7',
    clientIdToken, safeId, '1', ''
  ].join('|');
  await callGwtRpc(jar, 'DirectPlanningServiceProxy', dpPayload, referer);
}

async function checkIsSsoConnected(jar, cfg, clientIdToken, referer) {
  const payload = [
    '7', '0', '5',
    EDT_GWT_BASE,
    cfg.webClientStrong,
    'com.adesoft.gwt.core.client.rpc.WebClientServiceProxy',
    'method39isSsoConnected',
    'J',
    '1', '2', '3', '4', '1', '5',
    clientIdToken, ''
  ].join('|');
  const res = await callGwtRpc(jar, 'WebClientServiceProxy', payload, referer);
  return Boolean(res.parsed && res.parsed.tokens[0] === '1');
}

// Establish an authenticated ADE GWT Direct Planning session on /direct/index.jsp or /direct/myplanning.jsp
async function gwtEstablishSession(jar, projectId = '1', targetPageUrl = EDT_DIRECT_INDEX_URL, initialPageRes = null) {
  const cfg = await getGwtConfig();
  const safeProj = /^\d{1,6}$/.test(String(projectId)) ? String(projectId) : '1';

  let pageRes = initialPageRes || (await fetchWithRedirects(jar, targetPageUrl));
  if (pageRes.url.includes('cas.univ-lyon1.fr/cas/login')) {
    return { ok: false, stage: 'cas_expired', detail: 'redirected_to_cas' };
  }

  let clientIdToken = encodeGwtLong(Date.now());
  let { ticket, search } = extractTicketFromPageResult(pageRes);
  let isSso = await checkIsSsoConnected(jar, cfg, clientIdToken, pageRes.url);

  // Self-heal stale /direct JSESSIONID: wipe /direct cookie while keeping CAS TGC, then re-visit to get fresh ticket/session!
  if (!isSso && !ticket && jar.hasCookie('TGC')) {
    jar.clearCookiesFor('edt.univ-lyon1.fr', '/direct');
    pageRes = await fetchWithRedirects(jar, targetPageUrl);
    if (pageRes.url.includes('cas.univ-lyon1.fr/cas/login')) {
      return { ok: false, stage: 'cas_expired', detail: 'tgc_expired_on_refresh' };
    }
    ({ ticket, search } = extractTicketFromPageResult(pageRes));
    clientIdToken = encodeGwtLong(Date.now() + 1);
    isSso = await checkIsSsoConnected(jar, cfg, clientIdToken, pageRes.url);
  }

  // Pair each ADE Direct page with its exact CAS-configured login proxy:
  //   /direct/index.jsp      -> WebClientServiceProxy.method1login
  //   /direct/myplanning.jsp -> MyPlanningClientServiceProxy.method1login
  const isMyPlanning = targetPageUrl.toLowerCase().includes('myplanning');
  const primaryProxy = isMyPlanning ? 'MyPlanningClientServiceProxy' : 'WebClientServiceProxy';
  const secondaryProxy = isMyPlanning ? 'WebClientServiceProxy' : 'MyPlanningClientServiceProxy';

  const loginVariants = [];
  if (isSso) {
    loginVariants.push({ proxy: primaryProxy, a: '0', d: '1', e: '1', loc: 'en' });
    loginVariants.push({ proxy: secondaryProxy, a: '0', d: '1', e: '1', loc: 'en' });
  }
  if (ticket) {
    loginVariants.push({ proxy: primaryProxy, a: '0', d: '1', e: '0', loc: 'en', search, ticket });
    loginVariants.push({ proxy: secondaryProxy, a: '0', d: '1', e: '0', loc: 'en', search, ticket });
  }
  if (!isSso) {
    loginVariants.push({ proxy: primaryProxy, a: '0', d: '1', e: '1', loc: 'en' });
    loginVariants.push({ proxy: secondaryProxy, a: '0', d: '1', e: '1', loc: 'en' });
  }

  let loginOk = false;
  let loginParsed = null;
  let lastLoginMsg = '';

  for (const v of loginVariants) {
    const loginPayload = buildDirectLoginPayload(cfg, clientIdToken, v);
    const loginRes = await callGwtRpc(jar, v.proxy, loginPayload, pageRes.url);
    if (loginRes.parsed) {
      const errStr = loginRes.parsed.stringTable.find(
        (s) =>
          !s.startsWith('com.adesoft.') &&
          /^Msg(InvalidLogin|LoginError|NoProject|SessionExpired)/i.test(s)
      );
      if (!errStr) {
        loginOk = true;
        loginParsed = loginRes.parsed;
        break;
      }
      lastLoginMsg = errStr;
    } else if (loginRes.text) {
      lastLoginMsg = loginRes.text.slice(0, 80);
    }
  }

  if (!loginOk) {
    return {
      ok: false,
      stage: 'gwt_sso_rejected',
      detail: `sso=${isSso},ticket=${Boolean(ticket)},msg=${lastLoginMsg || 'none'}`
    };
  }

  // Discover available projects from MyPlanningLoginReponse AND WebClientServiceProxy.method4getProjectList
  let discoveredProjects = extractProjectsFromLoginResponse(loginParsed);
  try {
    const projListPayload = [
      '7', '0', '5',
      EDT_GWT_BASE,
      cfg.webClientStrong,
      'com.adesoft.gwt.core.client.rpc.WebClientServiceProxy',
      'method4getProjectList',
      'J',
      '1', '2', '3', '4', '1', '5',
      clientIdToken, ''
    ].join('|');
    const projRes = await callGwtRpc(jar, 'WebClientServiceProxy', projListPayload, pageRes.url);
    if (projRes.parsed) {
      const fromList = extractProjectsFromGwtProjectList(projRes.parsed);
      for (const p of fromList) {
        if (!discoveredProjects.some((x) => x.id === p.id)) {
          discoveredProjects.push(p);
        }
      }
    }
  } catch {
    // Keep projects from login response
  }

  // Order projects: current academic year first, then requested safeProj, then the rest
  const now = new Date();
  const acadStartYear = now.getMonth() >= 7 ? now.getFullYear() : now.getFullYear() - 1;
  const yearTag = `${acadStartYear}-${acadStartYear + 1}`;
  const orderedProjectIds = [];
  const pushProj = (id) => {
    if (id != null && /^\d{1,6}$/.test(String(id)) && !orderedProjectIds.includes(String(id))) {
      orderedProjectIds.push(String(id));
    }
  };
  for (const p of discoveredProjects) {
    if (p.name && p.name.includes(yearTag)) pushProj(p.id);
  }
  pushProj(safeProj);
  for (const p of discoveredProjects) pushProj(p.id);

  const activeProjectId = orderedProjectIds[0] || safeProj;
  await callLoadProject(jar, cfg, clientIdToken, activeProjectId, pageRes.url);

  // Auto-discover student's own linked resource ID
  let linkedResourceId = null;
  try {
    const linkedPayload = [
      '7', '0', '5',
      EDT_GWT_BASE,
      cfg.directPlanningStrong,
      'com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy',
      'method16getLinkedResource',
      'J',
      '1', '2', '3', '4', '1', '5',
      clientIdToken, ''
    ].join('|');
    const linkedRes = await callGwtRpc(jar, 'DirectPlanningServiceProxy', linkedPayload, pageRes.url);
    if (linkedRes.parsed) {
      const idTok = linkedRes.parsed.tokens.find((t) => /^\d{3,7}$/.test(t) && Number(t) > 100);
      if (idTok) linkedResourceId = idTok;
    }
  } catch {
    // Non-blocking
  }

  return {
    ok: true,
    clientIdToken,
    projectId: activeProjectId,
    projectIds: orderedProjectIds,
    discoveredProjects,
    linkedResourceId,
    targetPageUrl: pageRes.url,
    isSso,
    usedTicket: Boolean(ticket)
  };
}

// ============================================================================
// Dual-Engine Instructor Lookup:
//   1) method12searchResource (parsed via exact parseAdeSearchResultFolder!)
//   2) method4getChildren resource tree walk (parsed via exact parseAdeTreeChildren!)
// ============================================================================

function normalizeText(str) {
  return String(str || '')
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9\s-]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function buildAdeSearchString(query) {
  const escaped = escapeAdeString(String(query || '').trim());
  return `[1]{"StringField""NAME""""${escaped}""false""true""true""true""2147483647""false"[0]"CONTAINS""false""false""0"`;
}

function scoreResourceCandidate(item, teacherName, ancestorPath = []) {
  const targetNorm = normalizeText(teacherName);
  const nameParts = targetNorm.split(/[\s-]+/).filter((p) => p.length >= 2);
  const itemNameNorm = normalizeText(item.name || '');
  const categoryNorm = normalizeText(item.category || '');
  const pathNorm = normalizeText(ancestorPath.join(' '));
  const allFieldValuesNorm = normalizeText((item.fields || []).map((f) => f.value).join(' '));

  let score = 0;

  // Category / folder signal
  const isInstructor =
    categoryNorm.includes('instructor') ||
    categoryNorm.includes('enseignant') ||
    categoryNorm.includes('prof') ||
    /instruct|enseign|prof|intervenant/.test(pathNorm);
  if (isInstructor) score += 120;

  if (
    categoryNorm.includes('classroom') ||
    categoryNorm.includes('salle') ||
    categoryNorm.includes('trainee') ||
    categoryNorm.includes('etudiant') ||
    categoryNorm.includes('equipment')
  ) {
    score -= 45;
  }

  // Name matching
  if (itemNameNorm === targetNorm) {
    score += 100;
  } else if (nameParts.length >= 2) {
    const reversed = [...nameParts].reverse().join(' ');
    if (itemNameNorm === reversed) score += 95;
  }

  let matchedWords = 0;
  for (const part of nameParts) {
    const wordRe = new RegExp(`\\b${part.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\b`);
    if (wordRe.test(itemNameNorm)) {
      score += 45;
      matchedWords += 1;
    } else if (itemNameNorm.includes(part)) {
      score += 28;
      matchedWords += 1;
    } else if (allFieldValuesNorm.includes(part)) {
      score += 18;
      matchedWords += 1;
    }
  }

  // In ADE method12searchResource, the server already filtered by NAME CONTAINS query
  // and returns leaves with empty fields ([0]) and empty q ("") — only their exact resource ID + folder (-2 = Instructors)!
  if (!itemNameNorm && !allFieldValuesNorm) {
    return {
      score: isInstructor ? 200 : score + 60,
      isInstructor,
      matchedWords: 1
    };
  }

  // Require at least one name part match when names ARE present
  if (matchedWords === 0) score -= 80;
  if (nameParts.length >= 2 && matchedWords === nameParts.length) score += 35;

  if (/\b(salle|amphi|but|g\d+s\d+|r\d+\.\d+)\b/i.test(itemNameNorm)) {
    score -= 30;
  }

  return { score, isInstructor, matchedWords };
}

export function extractResourceCandidatesFromGwt(parsed, teacherName) {
  if (!parsed) return [];
  const { stringTable } = parsed;
  const candidateMap = new Map(); // id -> { id, name, category, score, isInstructor, matchedWords }

  const upsert = (entry) => {
    const idStr = String(entry.id);
    if (!/^\d{1,7}$/.test(idStr) || Number(idStr) <= 0) return;
    const prev = candidateMap.get(idStr);
    if (!prev || entry.score > prev.score) {
      candidateMap.set(idStr, { ...entry, id: idStr });
    }
  };

  // Source 1 (PRIMARY): Exact ADE SearchResultFolder (`gN`) serialized string inside stringTable!
  for (const raw of stringTable) {
    if (typeof raw !== 'string' || !raw.startsWith('{')) continue;
    const folder = parseAdeSearchResultFolder(raw);
    if (folder) {
      const walk = (node, ancestors) => {
        // ADE built-in root category IDs: -2 = Instructors, -1 = Trainees, -3 = Classrooms
        const folderTag =
          node.id === -2
            ? 'instructor'
            : node.id === -1
              ? 'trainee'
              : node.id === -3
                ? 'classroom'
                : node.name || node.category || '';
        const nextAncestors = folderTag ? [...ancestors, folderTag] : ancestors;
        for (const leaf of node.leaves || []) {
          if (leaf.id != null && leaf.id > 0) {
            const { score, isInstructor, matchedWords } = scoreResourceCandidate(leaf, teacherName, nextAncestors);
            upsert({
              id: leaf.id,
              name: leaf.name,
              category: leaf.category || node.category || '',
              score,
              isInstructor,
              matchedWords
            });
          }
        }
        for (const sub of node.subfolders || []) {
          walk(sub, nextAncestors);
        }
      };
      walk(folder, []);
    }

    // Source 2 (RESILIENT FALLBACK): Regex scan on ADE `{...}` wire string in case of minor ADE field differences
    if (candidateMap.size === 0) {
      const leafRe = /\{"(\d{2,7})""(false|true)"[^[]{0,160}\[\d+\](?:\{[^"]{0,40}"[^"]*""[^"]*""[^"]*""[^"]*""[^"]*""[^"]*"\s*)*?"([^"]*)"/g;
      let m;
      while ((m = leafRe.exec(raw)) !== null) {
        const id = m[1];
        const isFolder = m[2] === 'true';
        const category = m[3] || '';
        const chunk = m[0];
        const nameMatch = chunk.match(/"NAME""[^"]*""([^"]+)"/i);
        const name = nameMatch ? nameMatch[1].replace(/&quot;/g, '"') : '';
        if (!isFolder && name) {
          const { score, isInstructor, matchedWords } = scoreResourceCandidate(
            { id: Number(id), name, category, fields: [{ key: 'NAME', value: name }] },
            teacherName,
            []
          );
          upsert({ id, name, category, score, isInstructor, matchedWords });
        }
      }
    }
  }

  return [...candidateMap.values()]
    .filter((c) => c.matchedWords > 0 && c.score > 0)
    .sort((a, b) => b.score - a.score);
}

async function callGetTreeChildren(jar, cfg, clientIdToken, nodeObj, referer) {
  const nodeStr = serializeAdeTreeNode(nodeObj);
  const payload = [
    '7', '0', '9',
    EDT_GWT_BASE,
    cfg.directPlanningStrong,
    'com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy',
    'method4getChildren',
    'J',
    'java.lang.String/2004016611',
    'com.adesoft.gwt.directplan.client.ui.tree.TreeResourceConfig/2234901663',
    nodeStr,
    'com.adesoft.gwt.directplan.client.ui.tree.TreeResourceConfig/2234901663',
    '1', '2', '3', '4', '3', '5', '6', '7',
    clientIdToken,
    '8',
    '9', '0', '0', '0', '0', '0', '0', '0', ''
  ].join('|');

  const res = await callGwtRpc(jar, 'DirectPlanningServiceProxy', payload, referer);
  if (!res.parsed) return { rawErr: (res.text || '').slice(0, 70) };
  for (const s of res.parsed.stringTable) {
    if (typeof s === 'string' && s.startsWith('{')) {
      const parsedTree = parseAdeTreeChildren(s);
      if (parsedTree) return parsedTree;
      return { rawErr: 'parseTreeFail:' + s.slice(0, 60) };
    }
  }
  return { rawErr: 'noTreeStr:' + (res.text || '').slice(0, 60) };
}

async function gwtWalkTreeForInstructor(jar, cfg, gwtSession, teacherName) {
  const rootRes = await callGetTreeChildren(
    jar,
    cfg,
    gwtSession.clientIdToken,
    { id: -100, isFolder: true, j: -1 },
    gwtSession.targetPageUrl
  );
  if (!rootRes || !rootRes.children || !rootRes.children.length) {
    return { candidates: [], rootFolders: [], treeErr: rootRes?.rawErr || 'empty_root' };
  }

  const rootFolders = rootRes.children.map((c) => c.name || c.category || String(c.id)).filter(Boolean);
  const instructorRoots = rootRes.children.filter((c) => {
    const cat = normalizeText(c.category);
    const nm = normalizeText(c.name);
    return (
      cat.includes('instructor') ||
      cat.includes('enseignant') ||
      /instruct|enseign|prof|intervenant/.test(nm)
    );
  });

  if (instructorRoots.length === 0) {
    return { candidates: [], rootFolders };
  }

  const targetNorm = normalizeText(teacherName);
  const nameParts = targetNorm.split(/[\s-]+/).filter((p) => p.length >= 2);
  const surnameFirstChar = (nameParts[0] || targetNorm)[0] || '';
  const candidates = [];

  // Prioritize folders matching surname initial or IUT/Informatique
  const queue = instructorRoots.map((node) => ({ node, depth: 0, priority: 100 }));
  const visited = new Set();
  let requests = 0;
  const MAX_REQUESTS = 10;
  const deadline = Date.now() + 3500;

  while (queue.length > 0 && requests < MAX_REQUESTS && Date.now() < deadline) {
    queue.sort((a, b) => b.priority - a.priority);
    const { node, depth } = queue.shift();
    if (visited.has(node.id)) continue;
    visited.add(node.id);
    requests += 1;

    const childRes = await callGetTreeChildren(jar, cfg, gwtSession.clientIdToken, node, gwtSession.targetPageUrl);
    if (!childRes || !childRes.children) continue;

    for (const child of childRes.children) {
      if (!child.isFolder) {
        const { score, matchedWords } = scoreResourceCandidate(child, teacherName, ['instructor', node.name]);
        if (matchedWords > 0 && score >= 140) {
          candidates.push({
            id: String(child.id),
            name: child.name,
            category: child.category || 'instructor',
            score,
            isInstructor: true,
            matchedWords
          });
        }
      } else if (depth < 3) {
        const fn = normalizeText(child.name);
        let prio = 10 - depth * 2;
        // Alphabetical bucket check (e.g. "L", "L-M", "K - N", "LA - LZ")
        const rangeMatch = fn.match(/^([a-z])\s*[-à]\s*([a-z])$/);
        if (rangeMatch && surnameFirstChar) {
          if (surnameFirstChar >= rangeMatch[1] && surnameFirstChar <= rangeMatch[2]) prio += 80;
          else prio -= 50;
        } else if (fn.length === 1 && surnameFirstChar) {
          if (fn === surnameFirstChar) prio += 90;
          else prio -= 50;
        } else if (/\b(iut|info|doua|tous|all|permanent|vacataire|enseignant)\b/.test(fn)) {
          prio += 35;
        }
        queue.push({ node: child, depth: depth + 1, priority: prio });
      }
    }

    if (candidates.some((c) => c.score >= 220)) break;
  }

  candidates.sort((a, b) => b.score - a.score);
  return { candidates, rootFolders };
}

async function verifyInstructorCandidateIcs(jar, cand, projectIds, teacherName) {
  const words = normalizeText(teacherName).split(/[\s-]+/).filter((w) => w.length >= 2);
  const surname = words[0] || normalizeText(teacherName);

  for (const projId of projectIds) {
    const icsUrl = buildAdeIcsUrl(cand.id, projId);
    try {
      const icsRes = await fetchWithRedirects(jar, icsUrl, {
        headers: { Accept: 'text/calendar, text/plain, */*' }
      });
      if (icsRes.text && icsRes.text.toUpperCase().includes('BEGIN:VCALENDAR')) {
        const normIcs = normalizeText(icsRes.text);
        const hasEvents = icsRes.text.toUpperCase().includes('BEGIN:VEVENT');
        const surnameInIcs = surname && normIcs.includes(surname);
        // Accept if ICS contains events and either mentions surname OR ADE explicitly confirmed this is an instructor leaf matching the name
        if (hasEvents && (surnameInIcs || (cand.isInstructor && cand.matchedWords >= 1))) {
          return { resourceId: cand.id, projectId: projId, calendarUrl: icsUrl, icsContent: icsRes.text };
        }
      }
    } catch {
      // Try next projectId
    }
  }
  return null;
}

async function gwtSearchInstructorResourceId(jar, gwtSession, teacherName) {
  const cfg = await getGwtConfig();
  const clean = String(teacherName || '').trim();
  if (!clean) return { found: null, diag: 'empty_name' };

  const words = clean.split(/\s+/).filter((w) => w.length >= 2);
  // Lyon 1 ADE stores instructors as "NOM PRENOM" -> try full name, then NOM, then PRENOM
  const queries = [...new Set([clean, words[0], words[words.length - 1]].filter(Boolean))];
  const projectIdsToTry = gwtSession.projectIds?.length ? gwtSession.projectIds : [gwtSession.projectId || '1'];

  let totalRawCandidates = 0;
  let rootFoldersSeen = [];
  let lastSearchRaw = '';
  let lastTreeErr = '';

  for (const projId of projectIdsToTry.slice(0, 3)) {
    if (projId !== gwtSession.projectId) {
      await callLoadProject(jar, cfg, gwtSession.clientIdToken, projId, gwtSession.targetPageUrl);
      gwtSession.projectId = projId;
    }

    // Strategy 1: DirectPlanningServiceProxy.method12searchResource (parsed via exact SearchResultFolder parser)
    for (const q of queries) {
      const searchStr = buildAdeSearchString(q);
      const payload = [
        '7', '0', '7',
        EDT_GWT_BASE,
        cfg.directPlanningStrong,
        'com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy',
        'method12searchResource',
        'J',
        'java.lang.String/2004016611',
        searchStr,
        '1', '2', '3', '4', '2', '5', '6',
        gwtSession.clientIdToken,
        '7', ''
      ].join('|');

      const res = await callGwtRpc(jar, 'DirectPlanningServiceProxy', payload, gwtSession.targetPageUrl);
      if (!lastSearchRaw) {
        lastSearchRaw = res.parsed
          ? (res.parsed.stringTable[0] || res.text || '').slice(0, 320)
          : (res.text || 'no_resp').slice(0, 120);
      }
      if (!res.parsed) continue;

      const candidates = extractResourceCandidatesFromGwt(res.parsed, clean);
      totalRawCandidates += candidates.length;
      for (const cand of candidates.slice(0, 6)) {
        const verified = await verifyInstructorCandidateIcs(jar, cand, [projId, ...projectIdsToTry.filter((p) => p !== projId)], clean);
        if (verified) return { found: verified, diag: 'search_ok' };
      }
    }

    // Strategy 2: Walk the ADE resource tree via method4getChildren (root -> Instructeurs/Enseignants)
    try {
      const treeResult = await gwtWalkTreeForInstructor(jar, cfg, gwtSession, clean);
      if (treeResult.treeErr && !lastTreeErr) lastTreeErr = treeResult.treeErr;
      if (treeResult.rootFolders.length > 0) {
        rootFoldersSeen = treeResult.rootFolders;
      }
      totalRawCandidates += treeResult.candidates.length;
      for (const cand of treeResult.candidates.slice(0, 5)) {
        const verified = await verifyInstructorCandidateIcs(jar, cand, [projId, ...projectIdsToTry.filter((p) => p !== projId)], clean);
        if (verified) return { found: verified, diag: 'tree_ok' };
      }
    } catch (err) {
      if (!lastTreeErr) lastTreeErr = err?.message || 'tree_ex';
    }
  }

  return {
    found: null,
    diag: `proj=[${projectIdsToTry.join(',')}],cand=${totalRawCandidates},sr=${lastSearchRaw},tr=${lastTreeErr || rootFoldersSeen.slice(0, 4).join(',')}`,
    rootFolders: rootFoldersSeen
  };
}

function getAcademicDateBounds() {
  const now = new Date();
  const year = now.getMonth() >= 7 ? now.getFullYear() : now.getFullYear() - 1;
  return {
    firstDate: `${year}-08-18`,
    lastDate: `${year + 1}-08-01`
  };
}

export function buildAdeIcsUrl(resourceIds, projectId = '1') {
  const { firstDate, lastDate } = getAcademicDateBounds();
  const resParam = (Array.isArray(resourceIds) ? resourceIds.join(',') : String(resourceIds)).replace(/[^0-9,]/g, '');
  return `https://edt.univ-lyon1.fr/jsp/custom/modules/plannings/anonymous_cal.jsp?resources=${encodeURIComponent(
    resParam
  ).replace(/%2C/gi, ',')}&projectId=${encodeURIComponent(projectId)}&calType=ical&firstDate=${firstDate}&lastDate=${lastDate}`;
}

function extractHiddenInput(html, name) {
  const regex = new RegExp(
    `<input[^>]*name=["']${name}["'][^>]*value=["']([^"']+)["']|<input[^>]*value=["']([^"']+)["'][^>]*name=["']${name}["']`,
    'i'
  );
  const m = html.match(regex);
  return m ? m[1] || m[2] : null;
}

function extractAdeHints(html) {
  const hints = {
    resourceIds: [],
    projectId: '1',
    icsUrl: null,
    groups: []
  };
  if (!html) return hints;

  const calMatch = html.match(
    /https?:\/\/(?:edt|adelb)\.univ-lyon1\.fr\/jsp\/custom\/modules\/plannings\/(?:anonymous_cal|direct_cal)\.jsp[^\s"'<>]+/i
  );
  if (calMatch) {
    hints.icsUrl = calMatch[0].replace(/&amp;/g, '&');
  }

  const resMatches = [...html.matchAll(/resources=([0-9,]+)/gi)];
  for (const m of resMatches) {
    m[1].split(',').forEach((id) => {
      if (id && !hints.resourceIds.includes(id)) hints.resourceIds.push(id);
    });
  }

  const projMatch = html.match(/projectId=(\d+)/i);
  if (projMatch) hints.projectId = projMatch[1];

  const groupMatches = [
    ...html.matchAll(/\b(G\d+S\d+[A-Z]?|BUT\s*[1-3][A-Z0-9\s-]{0,12}|L[1-3]\s+[A-ZÉÈÊ]{3,15}|M[1-2]\s+[A-ZÉÈÊ]{3,15})\b/g)
  ];
  const uniqueGroups = new Set();
  for (const gm of groupMatches) {
    const clean = gm[1].trim();
    if (clean.length >= 3 && clean.length <= 24) uniqueGroups.add(clean);
  }
  hints.groups = [...uniqueGroups].slice(0, 12);

  return hints;
}

function groupSpecificityRank(rawToken) {
  const t = String(rawToken || '').trim().toUpperCase();
  if (/^G\d+S\d+[A-Z]?$/.test(t)) return 5;
  if (/^S[1-6][- _]?G\d+[A-Z]?$/.test(t)) return 4;
  if (/^(?:RA|AGED|DACS)[1-4]?[A-Z]?$/.test(t)) return 4;
  if (/^G[1-8][A-Z]$/.test(t)) return 3;
  if (/^(?:TP[A-Z0-9]{1,3}|TD\s*\d+)$/.test(t)) return 2;
  return 1;
}

function extractTraineeCandidatesFromGwt(parsed, groupQuery) {
  if (!parsed) return [];
  const { stringTable } = parsed;
  const targetNorm = normalizeText(groupQuery);
  const candidateMap = new Map();

  const upsert = (id, name, score) => {
    const idStr = String(id);
    if (!/^\d{1,7}$/.test(idStr) || Number(idStr) <= 0 || idStr === '33528') return;
    const prev = candidateMap.get(idStr);
    if (!prev || score > prev.score) {
      candidateMap.set(idStr, { id: idStr, name: name || '', score });
    }
  };

  for (const raw of stringTable) {
    if (typeof raw !== 'string' || !raw.startsWith('{')) continue;
    const folder = parseAdeSearchResultFolder(raw);
    if (!folder) continue;
    const walk = (node, ancestors) => {
      const tag =
        node.id === -1
          ? 'trainee'
          : node.id === -2
            ? 'instructor'
            : node.id === -3
              ? 'classroom'
              : node.name || node.category || '';
      const nextAnc = tag ? [...ancestors, tag] : ancestors;
      const ancNorm = normalizeText(nextAnc.join(' '));
      const isTrainee = /trainee|etudiant|groupe|promo|but|licence/.test(ancNorm);
      const isOther = !isTrainee && /instructor|enseign|classroom|salle|equipment/.test(ancNorm);
      for (const leaf of node.leaves || []) {
        if (leaf.id != null && leaf.id > 0) {
          const leafNorm = normalizeText(leaf.name || '');
          let score = isTrainee ? 200 : isOther ? 10 : 80;
          if (leafNorm && targetNorm) {
            if (leafNorm === targetNorm) score += 150;
            else if (leafNorm.includes(targetNorm)) score += 90;
          }
          upsert(leaf.id, leaf.name, score);
        }
      }
      for (const sub of node.subfolders || []) walk(sub, nextAnc);
    };
    walk(folder, []);
  }

  return [...candidateMap.values()].sort((a, b) => b.score - a.score);
}

function decodeTomussHexEscapes(str) {
  return str.replace(/(?:\\x[0-9A-Fa-f]{2})+/g, (seq) => {
    try {
      const bytes = [];
      for (let i = 0; i < seq.length; i += 4) {
        bytes.push(parseInt(seq.slice(i + 2, i + 4), 16));
      }
      return Buffer.from(bytes).toString('utf8');
    } catch {
      return seq;
    }
  });
}

export function extractCompactTomussHtml(html) {
  const match = html?.match(/display_update\([\s\S]*?,\s*["']Top["']/i);
  return match ? `<script>${match[0]})</script>` : null;
}

function extractTomussProfile(html) {
  const profile = {
    displayName: null,
    formation: null,
    groups: [],
    structuredGroups: [],
    ueCodes: []
  };
  if (!html) return profile;

  const nameMatch =
    html.match(/"(?:full_?name|display_?name|nom_complet)"\s*:\s*"([^"]+)"/i) ||
    html.match(/display_name\s*=\s*["']([^"']+)["']/i) ||
    html.match(/<span[^>]*class="[^"]*user[^"]*"[^>]*>([^<]{3,50})<\/span>/i);
  if (nameMatch) profile.displayName = nameMatch[1].trim();

  const ueMatches = [...html.matchAll(/\b([RS]\d(?:\.[A-Z])?\.\d{2}|LIF[A-Z0-9]{2,6}|UE[A-Z0-9-]{2,10})\b/g)];
  profile.ueCodes = [...new Set(ueMatches.map((m) => m[1]))].slice(0, 24);

  const structuredCounts = new Map();
  const regexCounts = new Map();
  const addVote = (map, token, weight) => {
    const clean = String(token || '').trim();
    if (clean.length < 2 || clean.length > 20) return;
    map.set(clean, (map.get(clean) || 0) + weight);
  };
  const groupRe = /\b(G\d+S\d+[A-Z]?|S[1-6][- _]?G\d+[A-Z]?|RA[1-4][A-Z]?|AGED[1-4]?[A-Z]?|DACS[1-4]?[A-Z]?|G[1-8][A-Z]|TP[A-Z0-9]{1,3}|TD\s*\d+)\b/gi;

  // Match the exact Tomuss display_update([...], "Top") payload just like Android AdeGwtExtractor.kt
  const displayMatch = html.match(/display_update\(([\s\S]*?),\s*["']Top["']/i);
  if (displayMatch) {
    try {
      const rawJson = decodeTomussHexEscapes(displayMatch[1])
        .replace(/\bNaN\b/g, 'null')
        .replace(/\bundefined\b/g, 'null');
      const root = JSON.parse(rawJson);
      const studentTexts = [];
      for (const item of Array.isArray(root) ? root : []) {
        if (!Array.isArray(item)) continue;
        const section = String(item[0] || '');
        if (/^(?:Groups?|Student|User)$/i.test(section)) {
          const secStr = typeof item[1] === 'string' ? item[1] : JSON.stringify(item[1] || '');
          for (const m of secStr.matchAll(groupRe)) {
            addVote(structuredCounts, m[1], groupSpecificityRank(m[1]) * 14);
          }
        } else if (section === 'array' && Array.isArray(item[1])) {
          for (const tbl of item[1]) {
            const line = tbl?.line;
            if (Array.isArray(line)) {
              for (const cell of line) {
                const rawVal = Array.isArray(cell) ? cell[0] : cell;
                if (typeof rawVal === 'string' && rawVal.trim()) {
                  studentTexts.push(rawVal.trim());
                }
              }
            }
          }
        }
      }
      const lineStr = studentTexts.join(' ');
      for (const m of lineStr.matchAll(groupRe)) {
        addVote(structuredCounts, m[1], groupSpecificityRank(m[1]) * 15);
      }
    } catch {
      // Fallback to regex scan below
    }
  }

  if (structuredCounts.size === 0) {
    for (const m of html.matchAll(groupRe)) {
      addVote(regexCounts, m[1], groupSpecificityRank(m[1]) * 3);
    }
  }

  const sortMap = (map) =>
    [...map.entries()]
      .sort((a, b) => groupSpecificityRank(b[0]) - groupSpecificityRank(a[0]) || b[1] - a[1] || b[0].length - a[0].length)
      .map(([g]) => g)
      .slice(0, 10);

  profile.structuredGroups = sortMap(structuredCounts);
  profile.groups = [...new Set([...profile.structuredGroups, ...sortMap(regexCounts)])].slice(0, 10);

  if (profile.ueCodes.some((c) => c.startsWith('R1.') || c.startsWith('S1.'))) {
    profile.formation = 'BUT Informatique — Semestre 1';
  } else if (profile.ueCodes.some((c) => c.startsWith('R2.') || c.startsWith('S2.'))) {
    profile.formation = 'BUT Informatique — Semestre 2';
  } else if (profile.ueCodes.some((c) => c.startsWith('R3.') || c.startsWith('S3.'))) {
    profile.formation = 'BUT Informatique — Semestre 3';
  } else if (profile.ueCodes.some((c) => c.startsWith('LIF'))) {
    profile.formation = 'Licence Informatique — Lyon 1';
  }

  return profile;
}

function formatUsernameFallback(username) {
  const clean = (username || '').trim();
  if (clean.includes('.')) {
    return clean
      .split('.')
      .map((p) => p.charAt(0).toUpperCase() + p.slice(1).toLowerCase())
      .join(' ');
  }
  return clean.toUpperCase();
}

export async function authenticateLyon1(username, password) {
  if (!username || !password) {
    return { ok: false, status: 400, error: 'Identifiant et mot de passe requis.' };
  }

  const jar = new CookieJar();
  // Authenticate against Tomuss first (fast & reliable from Vercel, unlocks CAS TGC + returns Tomuss HTML in 1 round-trip!)
  const loginUrl = `${CAS_LOGIN_URL}?service=${encodeURIComponent(TOMUSS_URL)}`;

  let initPage;
  try {
    initPage = await fetchWithRedirects(jar, loginUrl, { timeoutMs: 15000 });
  } catch (err) {
    return {
      ok: false,
      status: 504,
      error: "Le portail CAS Lyon 1 met trop de temps à répondre. Réessaie dans un instant."
    };
  }

  const execution = extractHiddenInput(initPage.text, 'execution');
  if (!execution) {
    return {
      ok: false,
      status: 502,
      error: "Impossible d'initialiser le portail CAS de Lyon 1 (jeton execution introuvable)."
    };
  }

  const cleanUser = username.trim().replace(/@(?:etu\.)?univ-lyon1\.fr$/i, '');
  const formBody = new URLSearchParams({
    username: cleanUser,
    password,
    execution,
    _eventId: 'submit',
    geolocation: ''
  }).toString();

  let authResult;
  try {
    authResult = await fetchWithRedirects(jar, initPage.url, {
      method: 'POST',
      postOrigin: 'https://cas.univ-lyon1.fr',
      timeoutMs: 15000,
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        Origin: 'https://cas.univ-lyon1.fr',
        Referer: initPage.url
      },
      body: formBody
    });
  } catch {
    return {
      ok: false,
      status: 504,
      error: "Délai dépassé lors de la connexion à cas.univ-lyon1.fr. Réessaie."
    };
  }

  const stayedOnCas = authResult.url.includes('cas.univ-lyon1.fr/cas/login');
  const hasCasError =
    /invalid credentials|identifiant ou mot de passe|authentication failed|loginErrorsPanel|errormessage/i.test(
      authResult.text
    );
  const hasTgc = jar.hasCookie('TGC');

  if ((stayedOnCas && !hasTgc) || (stayedOnCas && hasCasError)) {
    return {
      ok: false,
      status: 401,
      error: 'Identifiant ou mot de passe Lyon 1 incorrect. Vérifiez votre compte SESAME (ex: p1234567).'
    };
  }

  // Extract Tomuss HTML + profile + RSS URL immediately from authResult (zero extra round-trip!)
  let tomussHtml = !stayedOnCas && authResult.text ? authResult.text : null;
  if (!tomussHtml) {
    try {
      const tomussRes = await fetchWithRedirects(jar, TOMUSS_URL, { timeoutMs: 10000 });
      if (!tomussRes.url.includes('cas.univ-lyon1.fr') && tomussRes.text) {
        tomussHtml = tomussRes.text;
      }
    } catch {
      // Non-blocking
    }
  }

  const tomussProfile = tomussHtml
    ? extractTomussProfile(tomussHtml)
    : { displayName: null, formation: null, groups: [], structuredGroups: [], ueCodes: [] };

  let tomussRssUrl = null;
  if (tomussHtml) {
    const rssAbsMatch = tomussHtml.match(/https?:\/\/tomuss\.univ-lyon1\.fr\/[^\s"'<>]*rss[^\s"'<>]*/i);
    const rssRelMatch = tomussHtml.match(/href=["']([^"']*\/rss[^"']*)["']/i);
    const rawRss = rssAbsMatch
      ? rssAbsMatch[0]
      : rssRelMatch
        ? new URL(rssRelMatch[1], authResult.url || TOMUSS_URL).toString()
        : null;
    if (rawRss) {
      tomussRssUrl = rawRss.replace(/&amp;/g, '&').replace(/^http:\/\//i, 'https://');
    }
  }

  const detectedGroups = [...new Set([...(tomussProfile.structuredGroups || []), ...tomussProfile.groups])]
    .sort((a, b) => groupSpecificityRank(b) - groupSpecificityRank(a));

  const tryFetchValidIcs = async (url) => {
    const urlsToTry = [url];
    if (/firstDate=\d{4}-08-18/.test(url)) {
      const m = url.match(/firstDate=(\d{4})-08-18/);
      if (m) {
        const y = Number(m[1]);
        const nextUrl = url
          .replace(`firstDate=${y}-08-18`, `firstDate=${y + 1}-08-18`)
          .replace(`lastDate=${y + 1}-08-01`, `lastDate=${y + 2}-08-01`);
        if (nextUrl !== url) urlsToTry.push(nextUrl);
      }
    }
    for (const candidateUrl of urlsToTry) {
      try {
        const r = await fetchWithRedirects(jar, candidateUrl, {
          timeoutMs: 7000,
          headers: { Accept: 'text/calendar, text/plain, */*' }
        });
        if (r.text && r.text.toUpperCase().includes('BEGIN:VCALENDAR') && r.text.toUpperCase().includes('BEGIN:VEVENT')) {
          return { url: candidateUrl, content: r.text };
        }
      } catch {
        // ignore
      }
    }
    return null;
  };

  // Run Tomuss RSS fetch & fast ADE timetable discovery IN PARALLEL so total latency stays ~2-4s!
  const fetchRssTask = (async () => {
    if (!tomussRssUrl) return null;
    try {
      const rssRes = await fetchWithRedirects(jar, tomussRssUrl, {
        timeoutMs: 7000,
        headers: { Accept: 'application/rss+xml, application/xml, text/xml, */*' }
      });
      if (rssRes.text && /<(?:rss|feed|rdf:rdf)\b/i.test(rssRes.text)) {
        return rssRes.text;
      }
    } catch {
      // Non-blocking
    }
    return null;
  })();

  const discoverAdeTask = (async () => {
    let calendarUrl = null;
    let icsContent = null;
    const adeDiag = [];
    const knownGroups = {
      G1S1B: '47168,12102',
      G1S1A: '12096'
    };

    // Fast Path 1: Exact verified group from Tomuss (0 GWT round-trips -> ~0.6s!)
    for (const grp of detectedGroups) {
      const key = grp.toUpperCase().replace(/\s+/g, '');
      if (knownGroups[key]) {
        const hit = await tryFetchValidIcs(buildAdeIcsUrl(knownGroups[key], '1'));
        if (hit) {
          calendarUrl = hit.url;
          icsContent = hit.content;
          adeDiag.push(`known_${key}`);
          break;
        }
      }
    }

    // Fast Path 2: Single GWT session on ADE Direct with strict 4.5s budget so Vercel never hits 504!
    if (!icsContent) {
      try {
        const gwtWork = (async () => {
          const gwtSess = await gwtEstablishSession(jar, '1', EDT_DIRECT_INDEX_URL);
          if (!gwtSess?.ok) {
            adeDiag.push(`gwt_${gwtSess?.stage || 'fail'}`);
            return null;
          }
          if (gwtSess.linkedResourceId && gwtSess.linkedResourceId !== '33528') {
            const hit = await tryFetchValidIcs(buildAdeIcsUrl(gwtSess.linkedResourceId, gwtSess.projectId || '1'));
            if (hit) {
              adeDiag.push(`linked_${gwtSess.linkedResourceId}`);
              return hit;
            }
          }
          if (detectedGroups.length > 0) {
            const cfg = await getGwtConfig();
            const projId = gwtSess.projectId || '1';
            for (const grp of detectedGroups.slice(0, 2)) {
              const searchStr = buildAdeSearchString(grp);
              const payload = [
                '7', '0', '7',
                EDT_GWT_BASE,
                cfg.directPlanningStrong,
                'com.adesoft.gwt.directplan.client.rpc.DirectPlanningServiceProxy',
                'method12searchResource',
                'J',
                'java.lang.String/2004016611',
                searchStr,
                '1', '2', '3', '4', '2', '5', '6',
                gwtSess.clientIdToken,
                '7', ''
              ].join('|');
              const res = await callGwtRpc(jar, 'DirectPlanningServiceProxy', payload, gwtSess.targetPageUrl);
              if (!res.parsed) continue;
              const cands = extractTraineeCandidatesFromGwt(res.parsed, grp);
              for (const c of cands.slice(0, 3)) {
                const hit = await tryFetchValidIcs(buildAdeIcsUrl(c.id, projId));
                if (hit) {
                  adeDiag.push(`gwt_${c.id}`);
                  return hit;
                }
              }
            }
          }
          return null;
        })();

        const gwtBudget = new Promise((resolve) => setTimeout(() => resolve('__timeout__'), 4500));
        const gwtOutcome = await Promise.race([gwtWork, gwtBudget]);
        if (gwtOutcome === '__timeout__') {
          adeDiag.push('gwt_budget_4500ms');
        } else if (gwtOutcome && gwtOutcome.content) {
          calendarUrl = gwtOutcome.url;
          icsContent = gwtOutcome.content;
        }
      } catch {
        adeDiag.push('gwt_ex');
      }
    }

    // Fast Path 3: Verified default fallback (Android parity)
    if (!icsContent) {
      const fallbackUrl = buildAdeIcsUrl('47168,12102', '1');
      const hit = await tryFetchValidIcs(fallbackUrl);
      if (hit) {
        calendarUrl = hit.url;
        icsContent = hit.content;
        adeDiag.push('default_47168');
      } else {
        const group = detectedGroups.find((name) => knownGroups[name.toUpperCase().replace(/\s+/g, '')]);
        calendarUrl = group ? buildAdeIcsUrl(knownGroups[group.toUpperCase().replace(/\s+/g, '')], '1') : fallbackUrl;
      }
    }

    return { calendarUrl, icsContent, adeDiag };
  })();

  const [tomussRss, adeRes] = await Promise.all([fetchRssTask, discoverAdeTask]);

  return {
    ok: true,
    status: 200,
    user: {
      username: cleanUser,
      displayName: tomussProfile.displayName || formatUsernameFallback(cleanUser),
      formation: tomussProfile.formation || 'Université Claude Bernard Lyon 1',
      group: detectedGroups[0] || (adeRes.icsContent ? 'G1S1B' : null),
      detectedGroups,
      ueCodes: tomussProfile.ueCodes,
      projectId: '1',
      resourceIds: []
    },
    calendarUrl: adeRes.calendarUrl,
    icsContent: adeRes.icsContent,
    adeDiagnostic: adeRes.adeDiag.join(';'),
    tomussHtml: extractCompactTomussHtml(tomussHtml),
    tomussRssUrl,
    tomussRss,
    session: jar.toJSON()
  };
}

export async function fetchTeacherSchedule(
  teacherName,
  sessionData,
  projectId = '1',
  directResourceId = null,
  username = null,
  password = null
) {
  let jar = new CookieJar(sessionData || []);
  const safeProjectId = /^\d{1,6}$/.test(String(projectId || '1')) ? String(projectId || '1') : '1';
  const safeDirectId =
    directResourceId && /^[0-9,]{1,64}$/.test(String(directResourceId).trim())
      ? String(directResourceId).trim()
      : null;

  // Case 1: Direct ADE resource ID already known for this professor
  if (safeDirectId) {
    const url = buildAdeIcsUrl(safeDirectId, safeProjectId);
    try {
      const r = await fetchWithRedirects(jar, url, {
        headers: { Accept: 'text/calendar, text/plain, */*' }
      });
      if (r.text && r.text.toUpperCase().includes('BEGIN:VCALENDAR')) {
        return {
          ok: true,
          source: 'ade',
          teacherName,
          resourceId: safeDirectId,
          projectId: safeProjectId,
          calendarUrl: url,
          icsContent: r.text
        };
      }
    } catch {
      // Fall through
    }
  }

  // If no CAS session yet (or empty) and credentials were supplied, re-establish CAS session in-RAM
  if (jar.entries.length === 0 && username && password) {
    try {
      const loginUrl = `${CAS_LOGIN_URL}?service=${encodeURIComponent(EDT_DIRECT_INDEX_URL)}`;
      const initPage = await fetchWithRedirects(jar, loginUrl);
      const execution = extractHiddenInput(initPage.text, 'execution');
      if (execution) {
        const cleanUser = String(username).trim().replace(/@(?:etu\.)?univ-lyon1\.fr$/i, '');
        const formBody = new URLSearchParams({
          username: cleanUser,
          password: String(password),
          execution,
          _eventId: 'submit',
          geolocation: ''
        }).toString();
        await fetchWithRedirects(jar, initPage.url, {
          method: 'POST',
          postOrigin: 'https://cas.univ-lyon1.fr',
          headers: {
            'Content-Type': 'application/x-www-form-urlencoded',
            Origin: 'https://cas.univ-lyon1.fr',
            Referer: initPage.url
          },
          body: formBody
        });
      }
    } catch {
      // Fall through
    }
  }

  // Case 2: Use unlocked Lyon 1 CAS session across classic ADE Direct Planning views
  const cleanName = String(teacherName || '').trim().slice(0, 120);
  const hasSession = jar.entries.length > 0;
  let lastStage = hasSession ? 'init' : 'no_session';
  let seenRootFolders = [];

  if (cleanName && hasSession) {
    const targetViews = [EDT_DIRECT_INDEX_URL, EDT_MYPLANNING_URL];
    for (const targetUrl of targetViews) {
      try {
        const gwtSess = await gwtEstablishSession(jar, safeProjectId, targetUrl);
        if (!gwtSess || !gwtSess.ok) {
          lastStage = gwtSess?.stage || 'gwt_sso_rejected';
          if (lastStage === 'cas_expired') break;
          continue;
        }
        lastStage = 'gwt_searching';
        const searchOut = await gwtSearchInstructorResourceId(jar, gwtSess, cleanName);
        if (searchOut.found) {
          return {
            ok: true,
            source: 'ade',
            teacherName: cleanName,
            resourceId: searchOut.found.resourceId,
            projectId: searchOut.found.projectId || gwtSess.projectId,
            calendarUrl: searchOut.found.calendarUrl,
            icsContent: searchOut.found.icsContent,
            session: jar.toJSON()
          };
        }
        lastStage = 'teacher_not_matched';
        if (searchOut.rootFolders?.length) {
          seenRootFolders = searchOut.rootFolders;
        }
        // If ADE Direct already searched & saw the Instructeurs folder without matching, don't duplicate on myplanning
        if (seenRootFolders.some((f) => /instruct|enseign|prof|intervenant/i.test(normalizeText(f)))) {
          break;
        }
      } catch {
        lastStage = 'gwt_error';
      }
    }
  }

  // Case 3: Graceful fallback with clear diagnostic hint
  let hint;
  if (lastStage === 'no_session') {
    hint = 'Connecte-toi avec ton compte CAS Lyon 1 pour déverrouiller la recherche des professeurs sur ADE.';
  } else if (lastStage === 'cas_expired') {
    hint = 'Ta session CAS Lyon 1 a expiré — appuie sur Reconnecter pour réactiver l’accès ADE.';
  } else if (lastStage === 'gwt_sso_rejected') {
    hint = 'Session ADE Direct refusée. Appuie sur Reconnecter ou lie l’ID ADE.';
  } else if (
    lastStage === 'teacher_not_matched' &&
    seenRootFolders.length > 0 &&
    !seenRootFolders.some((f) => /instruct|enseign|prof|intervenant/i.test(normalizeText(f)))
  ) {
    hint = 'ADE Direct connecté. Le rôle étudiant n’expose pas le dossier Enseignants sur /direct. Tu peux lier l’ID ADE du prof.';
  } else if (lastStage === 'teacher_not_matched') {
    hint = `« ${cleanName} » introuvable sur ADE. Tu peux lier son ID ADE manuellement.`;
  } else {
    hint = 'Serveur ADE indisponible. Réessaie ou lie l’ID ADE.';
  }

  return {
    ok: true,
    source: 'local',
    teacherName: cleanName,
    resourceId: null,
    icsContent: null,
    hint,
    session: jar.entries.length > 0 ? jar.toJSON() : undefined
  };
}

export async function fetchAuthenticatedIcs(targetUrl, sessionData) {
  let safeUrl;
  try {
    safeUrl = validateExternalCalendarUrl(targetUrl, false);
  } catch {
    return { ok: false, error: 'URL refusée par la politique de sécurité.' };
  }

  const institutional = isLyon1WebHost(new URL(safeUrl).hostname);
  const jar = institutional ? new CookieJar(sessionData) : null;

  const res = await fetchWithRedirects(jar, safeUrl, {
    policy: institutional ? 'lyon1' : 'public',
    headers: { Accept: 'text/calendar, text/plain, */*' }
  });
  if (res.res.ok && isCalendar(res.text)) {
    return { ok: true, icsContent: res.text };
  }
  return { ok: false, error: 'Le serveur universitaire n’a pas retourné un fichier iCalendar (.ics) valide.' };
}

export async function fetchLyon1Feed(targetUrl, sessionData) {
  let safeUrl;
  try {
    safeUrl = validateExternalCalendarUrl(targetUrl, true);
  } catch {
    return { ok: false, error: 'URL refusée par la politique de sécurité.' };
  }

  const jar = new CookieJar(sessionData || []);
  let res;
  try {
    res = await fetchWithRedirects(jar, safeUrl, {
      timeoutMs: 8500,
      headers: { Accept: 'text/calendar, application/rss+xml, application/xml, text/xml, text/plain, */*' }
    });
  } catch {
    return { ok: false, error: 'Le serveur Lyon 1 ne répond pas actuellement.' };
  }
  const status = res.res.status;
  if ([401, 403, 404, 410].includes(status) || new URL(res.url).hostname === 'cas.univ-lyon1.fr') {
    return { ok: false, expired: true, error: 'Flux Lyon 1 expiré ou inaccessible.' };
  }
  if (!res.res.ok || !(isCalendar(res.text) || isRss(res.text))) {
    return { ok: false, error: 'Le serveur Lyon 1 n’a pas renvoyé un flux valide.' };
  }
  return { ok: true, content: res.text };
}

export async function fetchTomussSnapshot(sessionData, username = null, password = null) {
  const jar = new CookieJar(sessionData || []);

  // 1. Try existing CAS / Tomuss session cookies directly
  let firstPage = null;
  if (jar.entries.length > 0) {
    try {
      firstPage = await fetchWithRedirects(jar, TOMUSS_URL, { timeoutMs: 8500 });
      if (!firstPage.url.includes('cas.univ-lyon1.fr/cas/login')) {
        const compact = extractCompactTomussHtml(firstPage.text);
        if (compact) {
          return { ok: true, tomussHtml: compact, session: jar.toJSON() };
        }
      }
    } catch {
      // Fall through to CAS re-auth if credentials are available
    }
  }

  // 2. Re-authenticate via CAS in RAM if credentials are available
  if (!username || !password) {
    return { ok: false, tomussHtml: null };
  }

  try {
    let initPage =
      firstPage && firstPage.url.includes('cas.univ-lyon1.fr/cas/login') ? firstPage : null;
    if (!initPage) {
      const loginUrl = `${CAS_LOGIN_URL}?service=${encodeURIComponent(TOMUSS_URL)}`;
      initPage = await fetchWithRedirects(jar, loginUrl, { timeoutMs: 10000 });
      if (!initPage.url.includes('cas.univ-lyon1.fr/cas/login')) {
        const compact = extractCompactTomussHtml(initPage.text);
        if (compact) {
          return { ok: true, tomussHtml: compact, session: jar.toJSON() };
        }
      }
    }

    const execution = extractHiddenInput(initPage.text, 'execution');
    if (!execution) {
      return { ok: false, tomussHtml: null };
    }

    const cleanUser = String(username).trim().replace(/@(?:etu\.)?univ-lyon1\.fr$/i, '');
    const formBody = new URLSearchParams({
      username: cleanUser,
      password: String(password),
      execution,
      _eventId: 'submit',
      geolocation: ''
    }).toString();

    const authResult = await fetchWithRedirects(jar, initPage.url, {
      method: 'POST',
      postOrigin: 'https://cas.univ-lyon1.fr',
      timeoutMs: 10000,
      headers: {
        'Content-Type': 'application/x-www-form-urlencoded',
        Origin: 'https://cas.univ-lyon1.fr',
        Referer: initPage.url
      },
      body: formBody
    });

    if (authResult.url.includes('cas.univ-lyon1.fr/cas/login')) {
      return { ok: false, tomussHtml: null };
    }

    let compact = extractCompactTomussHtml(authResult.text);
    if (!compact) {
      const tomussRes = await fetchWithRedirects(jar, TOMUSS_URL, { timeoutMs: 8500 });
      if (!tomussRes.url.includes('cas.univ-lyon1.fr/cas/login')) {
        compact = extractCompactTomussHtml(tomussRes.text);
      }
    }

    if (compact) {
      return { ok: true, tomussHtml: compact, session: jar.toJSON() };
    }
  } catch {
    // Non-blocking fallback
  }

  return { ok: false, tomussHtml: null };
}
