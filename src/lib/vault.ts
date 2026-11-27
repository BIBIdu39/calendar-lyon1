// Persistent IndexedDB vault with Web Crypto AES-GCM protection for the Lyon 1 session.
// Survives app restarts, Service Worker updates, and cache refreshes so the user never has to log in again.

const DB_NAME = 'CalendarLyon1Vault';
const DB_VERSION = 1;
const STORE_KV = 'kv';
const KEY_ID = 'device_aes_key';

function openVaultDb(): Promise<IDBDatabase | null> {
  if (typeof indexedDB === 'undefined') return Promise.resolve(null);
  return new Promise((resolve) => {
    try {
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains(STORE_KV)) {
          db.createObjectStore(STORE_KV);
        }
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

async function idbGet<T>(key: string): Promise<T | null> {
  const db = await openVaultDb();
  if (!db) return null;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(STORE_KV, 'readonly');
      const req = tx.objectStore(STORE_KV).get(key);
      req.onsuccess = () => resolve((req.result as T) ?? null);
      req.onerror = () => resolve(null);
    } catch {
      resolve(null);
    }
  });
}

async function idbSet(key: string, value: unknown): Promise<void> {
  const db = await openVaultDb();
  if (!db) return;
  return new Promise((resolve) => {
    try {
      const tx = db.transaction(STORE_KV, 'readwrite');
      tx.objectStore(STORE_KV).put(value, key);
      tx.oncomplete = () => resolve();
      tx.onerror = () => resolve();
    } catch {
      resolve();
    }
  });
}

async function getOrCreateDeviceKey(): Promise<CryptoKey | null> {
  if (typeof crypto === 'undefined' || !crypto.subtle) return null;
  try {
    const existing = await idbGet<CryptoKey>(KEY_ID);
    if (existing) return existing;

    const generated = await crypto.subtle.generateKey(
      { name: 'AES-GCM', length: 256 },
      false, // non-extractable hardware/browser-bound key
      ['encrypt', 'decrypt']
    );
    await idbSet(KEY_ID, generated);
    return generated;
  } catch {
    return null;
  }
}

export async function saveSecureSession(session: unknown): Promise<void> {
  const isEmpty =
    !session ||
    (Array.isArray(session) && session.length === 0) ||
    (typeof session === 'object' && !Array.isArray(session) && Object.keys(session as object).length === 0);
  if (isEmpty) {
    await idbSet('lyon1_session_enc', null);
    return;
  }
  const key = await getOrCreateDeviceKey();
  if (!key) {
    await idbSet('lyon1_session_enc', { plain: session });
    return;
  }
  try {
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const encoded = new TextEncoder().encode(JSON.stringify(session));
    const cipher = await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, encoded);
    await idbSet('lyon1_session_enc', {
      iv: Array.from(iv),
      data: Array.from(new Uint8Array(cipher))
    });
  } catch {
    await idbSet('lyon1_session_enc', { plain: session });
  }
}

export async function loadSecureSession(): Promise<any> {
  const blob = await idbGet<any>('lyon1_session_enc');
  if (!blob) return null;
  if (blob.plain) return blob.plain;
  if (!blob.iv || !blob.data) return null;

  const key = await getOrCreateDeviceKey();
  if (!key) return null;
  try {
    const decrypted = await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: new Uint8Array(blob.iv) },
      key,
      new Uint8Array(blob.data)
    );
    const json = new TextDecoder().decode(decrypted);
    return JSON.parse(json);
  } catch {
    return null;
  }
}

export async function saveVaultPreferences(prefs: unknown): Promise<void> {
  await idbSet('preferences_backup', prefs);
}

export async function loadVaultPreferences<T>(): Promise<T | null> {
  return idbGet<T>('preferences_backup');
}

export async function saveVaultIcs(rawICS: string): Promise<void> {
  await idbSet('cached_ics_backup', rawICS);
}

export async function loadVaultIcs(): Promise<string | null> {
  return idbGet<string>('cached_ics_backup');
}
