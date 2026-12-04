const PRIVATE_IP_OR_HOST_RE =
  /^(localhost|127\.|10\.|192\.168\.|169\.254\.|0\.0\.0\.0|172\.(1[6-9]|2\d|3[0-1])\.|\[?::1\]?|\[?fe80:|\[?fc00:|\[?fd)/i;

const IPV4_LITERAL_RE = /^\d{1,3}(\.\d{1,3}){3}$/;

export interface ValidatedExternalUrl {
  href: string;
  hostname: string;
  isLyon1: boolean;
  isPunycode: boolean;
}

export function isLyon1Host(hostname: string): boolean {
  const h = (hostname || '').trim().toLowerCase().replace(/\.$/, '');
  if (!h || PRIVATE_IP_OR_HOST_RE.test(h) || h.endsWith('.local') || h.endsWith('.internal')) {
    return false;
  }
  return h === 'univ-lyon1.fr' || h.endsWith('.univ-lyon1.fr');
}

export function normalizeCalendarUrl(input?: string): string {
  let url = (input || '')
    .trim()
    .replace(/^["']|["']$/g, '')
    .trim()
    .replace(/&amp;/gi, '&');
  if (!url) return '';
  if (/^webcal:\/\//i.test(url)) {
    url = url.replace(/^webcal:\/\//i, 'https://');
  } else if (/^webcals:\/\//i.test(url)) {
    url = url.replace(/^webcals:\/\//i, 'https://');
  } else if (/^http:\/\//i.test(url)) {
    try {
      const parsed = new URL(url);
      if (isLyon1Host(parsed.hostname)) {
        url = url.replace(/^http:\/\//i, 'https://');
      }
    } catch {
      // Leave invalid URL unchanged
    }
  }
  return url;
}

export function validateLyon1FeedUrl(rawUrl: string): { ok: true; url: string } | { ok: false; error: string } {
  const normalized = normalizeCalendarUrl(rawUrl);
  if (!normalized) {
    return { ok: false, error: 'URL vide.' };
  }
  let parsed: URL;
  try {
    parsed = new URL(normalized);
  } catch {
    return { ok: false, error: 'Format d’URL invalide.' };
  }
  if (parsed.protocol !== 'https:') {
    return { ok: false, error: 'Seules les URLs HTTPS sont autorisées.' };
  }
  if (!isLyon1Host(parsed.hostname)) {
    return { ok: false, error: 'Seuls les serveurs officiels *.univ-lyon1.fr sont autorisés.' };
  }
  return { ok: true, url: parsed.toString() };
}

/**
 * Strictly validates an untrusted URL extracted from an email body:
 * - Upgrades http:// to https:// ONLY for official *.univ-lyon1.fr hosts; rejects all other non-HTTPS schemes.
 * - Rejects embedded credentials (user:pass@host spoofing), custom ports, control chars, backslashes, > 2048 chars.
 * - Rejects localhost, private/link-local ranges, .local/.internal, and raw IPv4/IPv6 literals.
 */
export function validateExternalMailUrl(rawUrl: string): ValidatedExternalUrl | null {
  let candidate = (rawUrl || '').trim();
  if (!candidate || candidate.length > 2048 || /[\u0000-\u0020\\<>]/.test(candidate)) {
    return null;
  }
  if (/^http:\/\//i.test(candidate)) {
    try {
      const prelim = new URL(candidate);
      if (isLyon1Host(prelim.hostname)) {
        candidate = candidate.replace(/^http:\/\//i, 'https://');
      } else {
        return null;
      }
    } catch {
      return null;
    }
  }
  let parsed: URL;
  try {
    parsed = new URL(candidate);
  } catch {
    return null;
  }
  if (
    parsed.protocol !== 'https:' ||
    (parsed.port !== '' && parsed.port !== '443') ||
    parsed.username !== '' ||
    parsed.password !== ''
  ) {
    return null;
  }
  const host = parsed.hostname.trim().toLowerCase().replace(/\.$/, '');
  if (
    !host ||
    !host.includes('.') ||
    PRIVATE_IP_OR_HOST_RE.test(host) ||
    IPV4_LITERAL_RE.test(host) ||
    host.includes(':') ||
    host.endsWith('.local') ||
    host.endsWith('.internal')
  ) {
    return null;
  }
  return {
    href: parsed.toString(),
    hostname: host,
    isLyon1: isLyon1Host(host),
    isPunycode: host.includes('xn--')
  };
}

/**
 * Validates and normalizes a single email address extracted from untrusted mail text
 * to prevent CRLF / header or multiple-recipient injection when prefilling Compose.
 */
export function sanitizeMailAddress(raw: string): string | null {
  const trimmed = (raw || '').trim();
  if (!trimmed || trimmed.length > 254 || /[\r\n\t\s,;<>()"'\\]/.test(trimmed)) {
    return null;
  }
  if (!/^[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}$/i.test(trimmed)) {
    return null;
  }
  return trimmed;
}
