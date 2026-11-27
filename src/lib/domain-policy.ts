const PRIVATE_IP_OR_HOST_RE =
  /^(localhost|127\.|10\.|192\.168\.|169\.254\.|0\.0\.0\.0|172\.(1[6-9]|2\d|3[0-1])\.|\[?::1\]?|\[?fe80:|\[?fc00:|\[?fd)/i;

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
