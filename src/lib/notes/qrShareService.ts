import type { CoefficientProfile } from './types.ts';

const QR_HEADER_PREFIX = 'TOMUSS_COEFS:1:';

interface CompactPayload {
  v?: number;
  n: string;
  d: string;
  s: string;
  p?: 'A' | 'B' | 'C';
  o: Record<string, number>;
}

function utf8ToBase64(str: string): string {
  const utf8Bytes: number[] = [];
  for (let i = 0; i < str.length; i++) {
    let charcode = str.charCodeAt(i);
    if (charcode < 0x80) {
      utf8Bytes.push(charcode);
    } else if (charcode < 0x800) {
      utf8Bytes.push(0xc0 | (charcode >> 6), 0x80 | (charcode & 0x3f));
    } else if (charcode < 0xd800 || charcode >= 0xe000) {
      utf8Bytes.push(
        0xe0 | (charcode >> 12),
        0x80 | ((charcode >> 6) & 0x3f),
        0x80 | (charcode & 0x3f)
      );
    } else {
      i++;
      charcode = 0x10000 + (((charcode & 0x3ff) << 10) | (str.charCodeAt(i) & 0x3ff));
      utf8Bytes.push(
        0xf0 | (charcode >> 18),
        0x80 | ((charcode >> 12) & 0x3f),
        0x80 | ((charcode >> 6) & 0x3f),
        0x80 | (charcode & 0x3f)
      );
    }
  }

  const chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  let result = '';
  let i = 0;
  while (i < utf8Bytes.length) {
    const b0 = utf8Bytes[i++];
    const b1 = i < utf8Bytes.length ? utf8Bytes[i++] : NaN;
    const b2 = i < utf8Bytes.length ? utf8Bytes[i++] : NaN;
    result += chars.charAt(b0 >> 2);
    result += chars.charAt(((b0 & 3) << 4) | (isNaN(b1) ? 0 : b1 >> 4));
    result += isNaN(b1) ? '=' : chars.charAt(((b1 & 15) << 2) | (isNaN(b2) ? 0 : b2 >> 6));
    result += isNaN(b2) ? '=' : chars.charAt(b2 & 63);
  }
  return result;
}

function base64ToUtf8(str: string): string {
  const chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  const cleanStr = str.replace(/[^A-Za-z0-9+/=]/g, '');
  const bytes: number[] = [];
  let i = 0;
  while (i < cleanStr.length) {
    const enc1 = chars.indexOf(cleanStr.charAt(i++));
    const enc2 = chars.indexOf(cleanStr.charAt(i++));
    const enc3 = chars.indexOf(cleanStr.charAt(i++));
    const enc4 = chars.indexOf(cleanStr.charAt(i++));
    if (enc1 < 0 || enc2 < 0) break;
    const chr1 = (enc1 << 2) | (enc2 >> 4);
    const chr2 = ((enc2 & 15) << 4) | (enc3 >> 2);
    const chr3 = ((enc3 & 3) << 6) | enc4;
    bytes.push(chr1);
    if (enc3 !== 64 && enc3 !== -1 && cleanStr.charAt(i - 2) !== '=') bytes.push(chr2);
    if (enc4 !== 64 && enc4 !== -1 && cleanStr.charAt(i - 1) !== '=') bytes.push(chr3);
  }

  let out = '';
  let idx = 0;
  while (idx < bytes.length) {
    const b1 = bytes[idx++];
    if (b1 < 128) {
      out += String.fromCharCode(b1);
    } else if (b1 > 191 && b1 < 224) {
      const b2 = bytes[idx++] ?? 0;
      out += String.fromCharCode(((b1 & 31) << 6) | (b2 & 63));
    } else if (b1 > 223 && b1 < 240) {
      const b2 = bytes[idx++] ?? 0;
      const b3 = bytes[idx++] ?? 0;
      out += String.fromCharCode(((b1 & 15) << 12) | ((b2 & 63) << 6) | (b3 & 63));
    } else {
      const b2 = bytes[idx++] ?? 0;
      const b3 = bytes[idx++] ?? 0;
      const b4 = bytes[idx++] ?? 0;
      let cp = ((b1 & 7) << 18) | ((b2 & 63) << 12) | ((b3 & 63) << 6) | (b4 & 63);
      cp -= 0x10000;
      out += String.fromCharCode(0xd800 + (cp >> 10), 0xdc00 + (cp & 0x3ff));
    }
  }
  return out;
}

export function encodeProfileToQR(profile: CoefficientProfile): string {
  const compact: CompactPayload = {
    v: 1,
    n: (profile.name || '').trim(),
    d: profile.departmentId || 'info',
    s: profile.semesterId || 'S1',
    p: profile.parcours,
    o: profile.customOverrides || {}
  };
  return `${QR_HEADER_PREFIX}${utf8ToBase64(JSON.stringify(compact))}`;
}

export function decodeQRToProfile(rawText: string): Partial<CoefficientProfile> | null {
  if (!rawText || typeof rawText !== 'string') return null;
  const trimmed = rawText.trim();
  if (!trimmed) return null;

  let jsonStr = '';
  try {
    if (trimmed.startsWith(QR_HEADER_PREFIX)) {
      jsonStr = base64ToUtf8(trimmed.slice(QR_HEADER_PREFIX.length).trim());
    } else if (trimmed.startsWith('{') && trimmed.endsWith('}')) {
      jsonStr = trimmed;
    } else {
      jsonStr = base64ToUtf8(trimmed);
    }

    const parsed = JSON.parse(jsonStr);
    if (!parsed || typeof parsed !== 'object') return null;

    const rawName = parsed.n ?? parsed.name;
    const rawDept = parsed.d ?? parsed.departmentId;
    const rawSem = parsed.s ?? parsed.semesterId;
    const rawParcours = parsed.p ?? parsed.parcours;
    const rawOverrides = parsed.o ?? parsed.customOverrides;

    const cleanName =
      typeof rawName === 'string' && rawName.trim().length > 0
        ? rawName.trim().slice(0, 60)
        : 'Profil Importé';

    const cleanDept =
      typeof rawDept === 'string' && rawDept.trim().length > 0
        ? rawDept.trim().toLowerCase().slice(0, 30)
        : 'info';

    const cleanSem =
      typeof rawSem === 'string' && rawSem.trim().length > 0
        ? rawSem.trim().toUpperCase().slice(0, 10)
        : 'S1';

    let cleanParcours: 'A' | 'B' | 'C' | undefined;
    if (rawParcours === 'A' || rawParcours === 'B' || rawParcours === 'C') {
      cleanParcours = rawParcours;
    }

    const cleanOverrides: Record<string, number> = {};
    if (rawOverrides && typeof rawOverrides === 'object') {
      for (const [key, val] of Object.entries(rawOverrides)) {
        if (typeof key === 'string' && key.trim().length > 0 && key.length <= 40) {
          const num = typeof val === 'number' ? val : parseFloat(String(val));
          if (isFinite(num) && num >= 0 && num <= 100) {
            cleanOverrides[key.trim()] = Math.round(num * 100) / 100;
          }
        }
      }
    }

    return {
      name: cleanName,
      departmentId: cleanDept,
      semesterId: cleanSem,
      parcours: cleanParcours,
      customOverrides: cleanOverrides
    };
  } catch {
    return null;
  }
}
