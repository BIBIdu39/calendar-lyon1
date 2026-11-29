import DOMPurify from 'dompurify';

const FORBIDDEN_TAGS = [
  'script',
  'iframe',
  'object',
  'embed',
  'applet',
  'form',
  'input',
  'button',
  'textarea',
  'select',
  'option',
  'style',
  'link',
  'meta',
  'base',
  'svg',
  'math',
  'template',
  'noscript'
];

const FORBIDDEN_ATTRS = [
  'style',
  'srcdoc',
  'formaction',
  'xlink:href',
  'xmlns'
];

const SAFE_EXTERNAL_URL_RE = /^https?:\/\/[^\s<>"'`]+$/i;
const SAFE_MAILTO_URL_RE = /^mailto:[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}$/i;
const URL_TOKEN_RE = /(https?:\/\/[^\s<>"'`()[\]{}]+)/gi;

function stripDangerousTagsFallback(input: string): string {
  return input
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/<(script|style|iframe|object|embed|applet|svg|math|noscript|head)\b[^>]*>[\s\S]*?<\/\1>/gi, ' ')
    .replace(/<\/?(script|style|iframe|object|embed|applet|form|input|button|svg|math|meta|link|base)\b[^>]*>/gi, ' ')
    .replace(/\bon[a-z]+\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+)/gi, '')
    .replace(/(?:javascript|vbscript|data)\s*:/gi, '');
}

/**
 * Strictly sanitizes external HTML using DOMPurify (removing <script>, <iframe>,
 * <object>, <embed>, on* event handlers, and javascript:/data:/vbscript: links).
 */
export function sanitizeExternalHtml(dirty: string): string {
  if (!dirty || typeof dirty !== 'string') return '';

  if (typeof window !== 'undefined' && DOMPurify && DOMPurify.isSupported) {
    return DOMPurify.sanitize(dirty, {
      FORBID_TAGS: FORBIDDEN_TAGS,
      FORBID_ATTR: FORBIDDEN_ATTRS,
      ALLOW_DATA_ATTR: false,
      ALLOW_UNKNOWN_PROTOCOLS: false,
      ALLOWED_URI_REGEXP: /^(?:https?|mailto):/i,
      RETURN_TRUSTED_TYPE: false
    });
  }

  return stripDangerousTagsFallback(dirty).trim();
}

/**
 * Strips all HTML markup down to safe plain text (used as defense-in-depth
 * for Zimbra emails and external text before rendering in Svelte).
 */
export function sanitizePlainText(raw: string): string {
  if (!raw || typeof raw !== 'string') return '';

  if (typeof window !== 'undefined' && DOMPurify && DOMPurify.isSupported) {
    const stripped = DOMPurify.sanitize(raw, {
      ALLOWED_TAGS: [],
      ALLOWED_ATTR: [],
      KEEP_CONTENT: true,
      FORBID_TAGS: FORBIDDEN_TAGS,
      RETURN_TRUSTED_TYPE: false
    });
    return stripped
      .replace(/&nbsp;/gi, ' ')
      .replace(/&amp;/gi, '&')
      .replace(/&lt;/gi, '<')
      .replace(/&gt;/gi, '>')
      .replace(/&quot;/gi, '"')
      .replace(/&#39;/gi, "'");
  }

  return stripDangerousTagsFallback(raw)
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

/**
 * Validates that a URL is safe to open in the external system browser.
 * Strictly allows only http://, https:// (non-private), or mailto:.
 */
export function isSafeExternalUrl(rawUrl: string): boolean {
  if (!rawUrl || typeof rawUrl !== 'string') return false;
  const trimmed = rawUrl.trim();
  if (!trimmed) return false;
  if (SAFE_MAILTO_URL_RE.test(trimmed)) return true;
  if (!SAFE_EXTERNAL_URL_RE.test(trimmed)) return false;

  try {
    const parsed = new URL(trimmed);
    if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') return false;
    const host = parsed.hostname.toLowerCase();
    if (
      !host ||
      host === 'localhost' ||
      host.startsWith('127.') ||
      host.startsWith('10.') ||
      host.startsWith('192.168.') ||
      host.startsWith('169.254.') ||
      host === '0.0.0.0' ||
      host === '[::1]' ||
      host.endsWith('.local') ||
      host.endsWith('.internal')
    ) {
      return false;
    }
    return true;
  } catch {
    return false;
  }
}

export type SafeTextToken =
  | { type: 'text'; value: string }
  | { type: 'link'; href: string; label: string };

/**
 * Tokenizes plain text into plain text segments and validated external links,
 * avoiding any raw HTML injection ({@html} / innerHTML) while allowing users
 * to safely open email links in the system browser.
 */
export function tokenizeTextWithSafeLinks(text: string): SafeTextToken[] {
  if (!text) return [];
  const tokens: SafeTextToken[] = [];
  let lastIndex = 0;

  for (const match of text.matchAll(URL_TOKEN_RE)) {
    const rawMatch = match[0];
    const start = match.index ?? 0;
    if (start > lastIndex) {
      tokens.push({ type: 'text', value: text.slice(lastIndex, start) });
    }

    // Strip common trailing punctuation from matched URLs
    const cleaned = rawMatch.replace(/[.,;:!?]+$/, '');
    const trailing = rawMatch.slice(cleaned.length);

    if (isSafeExternalUrl(cleaned)) {
      tokens.push({ type: 'link', href: cleaned, label: cleaned });
      if (trailing) {
        tokens.push({ type: 'text', value: trailing });
      }
    } else {
      tokens.push({ type: 'text', value: rawMatch });
    }
    lastIndex = start + rawMatch.length;
  }

  if (lastIndex < text.length) {
    tokens.push({ type: 'text', value: text.slice(lastIndex) });
  }
  return tokens;
}
