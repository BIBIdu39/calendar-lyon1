import { nativeBridge, type NativeBootstrapState } from '#lib/native-bridge.ts';
import type { MailDraft, MailFolder, MailMessage } from './types';

const READ_UIDS_STORAGE_KEY = 'douapp_mail_read_uids';
const STARRED_UIDS_STORAGE_KEY = 'douapp_mail_starred_uids';
const TRASH_UIDS_STORAGE_KEY = 'douapp_mail_trash_uids';
const DELETED_UIDS_STORAGE_KEY = 'douapp_mail_deleted_uids';
const DRAFTS_STORAGE_KEY = 'douapp_mail_drafts';

function loadPersistedDrafts(): MailDraft[] {
  if (typeof window === 'undefined') return [];
  try {
    const raw = window.localStorage.getItem(DRAFTS_STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    if (!Array.isArray(parsed)) return [];
    return parsed
      .filter((d) => d && typeof d.id === 'string' && typeof d.updatedAtIso === 'string')
      .slice(0, 50);
  } catch {
    return [];
  }
}

function savePersistedDrafts(drafts: MailDraft[]) {
  if (typeof window === 'undefined') return;
  try {
    window.localStorage.setItem(DRAFTS_STORAGE_KEY, JSON.stringify(drafts.slice(0, 50)));
  } catch {
    // Ignore storage quota errors
  }
}

const CACHED_HTML_ENTITIES: Record<string, string> = {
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

function cleanCachedMailText(raw: string): string {
  if (!raw) return '';
  return raw
    .replace(/\r\n/g, '\n')
    .replace(/\r/g, '\n')
    // Strip leaked Outlook/Word XML metadata from previously cached messages
    .replace(
      /^(?:\s*(?:96|90|72|Normal)\s+)?(?:(?:Clean|Normal)\s+)?(?:\d+\s+){0,2}(?:(?:true|false)\s+){2,6}[A-Z]{2,3}(?:-[A-Z]{2,4})?\s+X-NONE\s+X-NONE(?:\s+(?:MicrosoftInternetExplorer4|0\s+2))?\s*/i,
      ''
    )
    .replace(/\[cid:[^\]]+\]/gi, '')
    .replace(/<mailto:([^>\s]+)>/gi, '$1')
    .replace(/&(#x[0-9a-f]+|#[0-9]+|[a-z]+);/gi, (full, token: string) => {
      if (token.startsWith('#x') || token.startsWith('#X')) {
        const cp = parseInt(token.slice(2), 16);
        return Number.isFinite(cp) && cp >= 32 && cp <= 0x10ffff ? String.fromCodePoint(cp) : ' ';
      }
      if (token.startsWith('#')) {
        const cp = parseInt(token.slice(1), 10);
        return Number.isFinite(cp) && cp >= 32 && cp <= 0x10ffff ? String.fromCodePoint(cp) : ' ';
      }
      return CACHED_HTML_ENTITIES[token] ?? full;
    })
    .replace(/[\u200B-\u200D\uFEFF\u00AD]/g, '')
    .replace(/[ \t\f\u00A0]+/g, ' ')
    .replace(/ *\n */g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

function sanitizeMailMessage(msg: MailMessage): MailMessage {
  const body = cleanCachedMailText(msg.body || '');
  const cleanedSnippet = cleanCachedMailText(msg.snippet || '');
  const snippet = cleanedSnippet || body.replace(/\s+/g, ' ').slice(0, 160);
  if (body === msg.body && snippet === msg.snippet) return msg;
  return { ...msg, body, snippet };
}

function loadPersistedUids(key: string): number[] {
  if (typeof window === 'undefined') return [];
  try {
    const raw = window.localStorage.getItem(key);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((n) => typeof n === 'number' && n > 0) : [];
  } catch {
    return [];
  }
}

function savePersistedUids(key: string, uids: number[]) {
  if (typeof window === 'undefined') return;
  try {
    // Keep up to the 2000 most recent UIDs
    window.localStorage.setItem(key, JSON.stringify(uids.slice(-2000)));
  } catch {
    // Ignore storage quota errors
  }
}

function loadPersistedReadUids(): number[] {
  return loadPersistedUids(READ_UIDS_STORAGE_KEY);
}

function savePersistedReadUids(uids: number[]) {
  savePersistedUids(READ_UIDS_STORAGE_KEY, uids);
}

export function createMailStore() {
  let configured = $state(false);
  let host = $state('accesbv.univ-lyon1.fr');
  let port = $state(993);
  let username = $state('');
  let fromAddress = $state('');
  let messages = $state<MailMessage[]>([]);
  let sentMessages = $state<MailMessage[]>([]);
  let activeFolder = $state<MailFolder>('inbox');
  let selectedMessage = $state<MailMessage | null>(null);
  let locallyReadUids = $state<number[]>(loadPersistedReadUids());
  let starredUids = $state<number[]>(loadPersistedUids(STARRED_UIDS_STORAGE_KEY));
  let trashedUids = $state<number[]>(loadPersistedUids(TRASH_UIDS_STORAGE_KEY));
  let deletedUids = $state<number[]>(loadPersistedUids(DELETED_UIDS_STORAGE_KEY));
  let drafts = $state<MailDraft[]>(loadPersistedDrafts());
  let lastSyncMs = $state(0);
  let loading = $state(false);
  let loadingOlder = $state(false);
  let hasMoreOlder = $state(true);
  let loadingSent = $state(false);
  let sending = $state(false);
  let error = $state<string | null>(null);
  let searchQuery = $state('');
  let lastMailsJson = '';
  let lastSentMailsJson = '';

  let inboxMessages = $derived(
    messages.filter((m) => !trashedUids.includes(m.uid) && !deletedUids.includes(m.uid))
  );

  let starredMessages = $derived(
    inboxMessages.filter((m) => starredUids.includes(m.uid))
  );

  let trashMessages = $derived(
    messages.filter((m) => trashedUids.includes(m.uid) && !deletedUids.includes(m.uid))
  );

  let unreadCount = $derived(
    inboxMessages.filter((m) => !m.seen && !locallyReadUids.includes(m.uid)).length
  );

  let starredCount = $derived(starredMessages.length);
  let trashCount = $derived(trashMessages.length);
  let draftsCount = $derived(drafts.length);

  function isStarred(msg: MailMessage): boolean {
    return starredUids.includes(msg.uid);
  }

  function isTrashed(msg: MailMessage): boolean {
    return trashedUids.includes(msg.uid);
  }

  function toggleStar(msg: MailMessage): boolean {
    const exists = starredUids.includes(msg.uid);
    starredUids = exists
      ? starredUids.filter((u) => u !== msg.uid)
      : [...starredUids, msg.uid];
    savePersistedUids(STARRED_UIDS_STORAGE_KEY, starredUids);
    return !exists;
  }

  function moveToTrash(msg: MailMessage) {
    if (!trashedUids.includes(msg.uid)) {
      trashedUids = [...trashedUids, msg.uid];
      savePersistedUids(TRASH_UIDS_STORAGE_KEY, trashedUids);
    }
    if (selectedMessage?.uid === msg.uid) {
      selectedMessage = null;
    }
  }

  function restoreFromTrash(msg: MailMessage) {
    trashedUids = trashedUids.filter((u) => u !== msg.uid);
    savePersistedUids(TRASH_UIDS_STORAGE_KEY, trashedUids);
    if (selectedMessage?.uid === msg.uid && activeFolder === 'trash') {
      selectedMessage = null;
    }
  }

  function deletePermanently(msg: MailMessage) {
    trashedUids = trashedUids.filter((u) => u !== msg.uid);
    savePersistedUids(TRASH_UIDS_STORAGE_KEY, trashedUids);
    starredUids = starredUids.filter((u) => u !== msg.uid);
    savePersistedUids(STARRED_UIDS_STORAGE_KEY, starredUids);
    if (!deletedUids.includes(msg.uid)) {
      deletedUids = [...deletedUids, msg.uid];
      savePersistedUids(DELETED_UIDS_STORAGE_KEY, deletedUids);
    }
    if (selectedMessage?.uid === msg.uid) {
      selectedMessage = null;
    }
  }

  function emptyTrash() {
    const toDelete = trashMessages.map((m) => m.uid);
    if (toDelete.length === 0) return;
    deletedUids = [...new Set([...deletedUids, ...toDelete])];
    savePersistedUids(DELETED_UIDS_STORAGE_KEY, deletedUids);
    trashedUids = [];
    savePersistedUids(TRASH_UIDS_STORAGE_KEY, []);
    starredUids = starredUids.filter((u) => !toDelete.includes(u));
    savePersistedUids(STARRED_UIDS_STORAGE_KEY, starredUids);
    if (activeFolder === 'trash') {
      selectedMessage = null;
    }
  }

  function saveDraft(input: {
    id?: string | null;
    to: string;
    subject: string;
    body: string;
    fromAddress?: string;
    mode: 'new' | 'reply' | 'forward';
  }): MailDraft {
    const id = input.id || `draft-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
    const draft: MailDraft = {
      id,
      to: input.to,
      subject: input.subject,
      body: input.body,
      fromAddress: input.fromAddress,
      mode: input.mode,
      updatedAtIso: new Date().toISOString()
    };
    drafts = [draft, ...drafts.filter((d) => d.id !== id)];
    savePersistedDrafts(drafts);
    return draft;
  }

  function deleteDraft(id: string) {
    drafts = drafts.filter((d) => d.id !== id);
    savePersistedDrafts(drafts);
  }

  function clearPersistedMailMetadata() {
    locallyReadUids = [];
    savePersistedReadUids([]);
    starredUids = [];
    savePersistedUids(STARRED_UIDS_STORAGE_KEY, []);
    trashedUids = [];
    savePersistedUids(TRASH_UIDS_STORAGE_KEY, []);
    deletedUids = [];
    savePersistedUids(DELETED_UIDS_STORAGE_KEY, []);
    drafts = [];
    savePersistedDrafts([]);
  }

  function hydrateFromBootstrap(boot: NativeBootstrapState) {
    configured = Boolean(boot.mailEnabled);
    host = boot.mailHost || 'accesbv.univ-lyon1.fr';
    port = boot.mailPort || 993;
    username = boot.mailUsername || '';
    if (boot.mailFromAddress) {
      fromAddress = boot.mailFromAddress;
    } else if (!fromAddress && username) {
      fromAddress = username.includes('@') ? username : `${username}@etu.univ-lyon1.fr`;
    }
    lastSyncMs = boot.lastSyncMailMs || 0;

    const rawJson = boot.mailsJson || '[]';
    if (rawJson !== lastMailsJson) {
      try {
        const parsed = JSON.parse(rawJson);
        messages = Array.isArray(parsed) ? parsed.map(sanitizeMailMessage) : [];
        lastMailsJson = rawJson;
      } catch {
        messages = [];
        lastMailsJson = '';
      }
    }

    const rawSent = boot.sentMailsJson || '[]';
    if (rawSent !== lastSentMailsJson) {
      try {
        const parsedSent = JSON.parse(rawSent);
        sentMessages = Array.isArray(parsedSent) ? parsedSent.map(sanitizeMailMessage) : [];
        lastSentMailsJson = rawSent;
      } catch {
        sentMessages = [];
        lastSentMailsJson = '';
      }
    }
  }

  async function configure(
    mailHost: string,
    mailPort: number,
    mailUsername: string,
    mailPassword: string
  ): Promise<{ ok: boolean; error?: string }> {
    loading = true;
    error = null;
    try {
      const res = await nativeBridge.configureMail(mailHost, mailPort, mailUsername, mailPassword);
      if (res.bootstrap) {
        hydrateFromBootstrap(res.bootstrap);
      }
      if (!res.ok) {
        error = res.error || 'Connexion IMAP refusée.';
        return { ok: false, error };
      }
      return { ok: true };
    } catch (e: any) {
      const msg = e?.message || 'Erreur lors de la connexion à la messagerie.';
      error = msg;
      return { ok: false, error: msg };
    } finally {
      loading = false;
    }
  }

  async function syncMail() {
    if (!configured) return;
    loading = true;
    error = null;
    try {
      const res = await nativeBridge.syncService('mail');
      if (res.bootstrap) {
        hydrateFromBootstrap(res.bootstrap);
      }
      if (res.error) error = res.error;
    } catch (e: any) {
      error = e?.message || 'Erreur lors de la synchronisation mail.';
    } finally {
      loading = false;
    }
  }

  async function disconnect() {
    loading = true;
    error = null;
    try {
      const res = await nativeBridge.disconnectMail();
      if (!res.ok) {
        error = res.error || 'Impossible de déconnecter la messagerie.';
        return;
      }
      clearPersistedMailMetadata();
      selectedMessage = null;
      activeFolder = 'inbox';
      if (res.bootstrap) {
        hydrateFromBootstrap(res.bootstrap);
      } else {
        configured = false;
        messages = [];
        selectedMessage = null;
        username = '';
      }
    } finally {
      loading = false;
    }
  }

  function openMessage(msg: MailMessage) {
    selectedMessage = msg;
    if (activeFolder === 'inbox') {
      const wasUnread = !msg.seen && !locallyReadUids.includes(msg.uid);
      if (!locallyReadUids.includes(msg.uid)) {
        locallyReadUids = [...locallyReadUids, msg.uid];
        savePersistedReadUids(locallyReadUids);
      }
      if (!msg.seen) {
        messages = messages.map((m) => (m.uid === msg.uid ? { ...m, seen: true } : m));
      }
      if (wasUnread) {
        nativeBridge.markMailsAsRead([msg.uid]);
      }
    }
  }

  function isMessageRead(msg: MailMessage): boolean {
    return msg.seen || locallyReadUids.includes(msg.uid);
  }

  function markAllAsRead() {
    const unreadUids = messages.filter((m) => !isMessageRead(m)).map((m) => m.uid);
    const allUids = messages.map((m) => m.uid);
    locallyReadUids = [...new Set([...locallyReadUids, ...allUids])];
    savePersistedReadUids(locallyReadUids);
    messages = messages.map((m) => (m.seen ? m : { ...m, seen: true }));
    if (unreadUids.length > 0) {
      nativeBridge.markMailsAsRead(unreadUids);
    }
  }

  async function loadOlderMails() {
    if (!configured || loadingOlder || messages.length === 0) return;
    loadingOlder = true;
    error = null;
    try {
      const oldestUid = messages.reduce((min, m) => (m.uid < min ? m.uid : min), messages[0].uid);
      const res = await nativeBridge.fetchOlderMails(oldestUid);
      if (res.mailsJson) {
        try {
          const parsed = JSON.parse(res.mailsJson);
          if (Array.isArray(parsed)) {
            messages = parsed;
            lastMailsJson = res.mailsJson;
          }
        } catch {
          // Ignore
        }
      }
      hasMoreOlder = Boolean(res.hasMore);
      if (!res.ok && res.error) error = res.error;
    } catch (e: any) {
      error = e?.message || 'Erreur lors du chargement des anciens mails.';
    } finally {
      loadingOlder = false;
    }
  }

  async function sendMail(
    to: string,
    subject: string,
    body: string,
    customFrom?: string
  ): Promise<{ ok: boolean; error?: string }> {
    sending = true;
    error = null;
    try {
      const res = await nativeBridge.sendMail(to, subject, body, customFrom || fromAddress);
      if (res.fromAddress) {
        fromAddress = res.fromAddress;
      }
      if (res.sentMailsJson) {
        try {
          const parsedSent = JSON.parse(res.sentMailsJson);
          if (Array.isArray(parsedSent)) {
            sentMessages = parsedSent;
            lastSentMailsJson = res.sentMailsJson;
          }
        } catch {
          // Ignore
        }
      }
      if (!res.ok) {
        const msg = res.error || "Impossible d'envoyer le message.";
        error = msg;
        return { ok: false, error: msg };
      }
      return { ok: true };
    } catch (e: any) {
      const msg = e?.message || "Erreur lors de l'envoi du message.";
      error = msg;
      return { ok: false, error: msg };
    } finally {
      sending = false;
    }
  }

  async function syncSentMails() {
    if (!configured) return;
    loadingSent = true;
    error = null;
    try {
      const res = await nativeBridge.fetchSentMails();
      if (res.sentMailsJson) {
        try {
          const parsed = JSON.parse(res.sentMailsJson);
          if (Array.isArray(parsed)) {
            sentMessages = parsed;
            lastSentMailsJson = res.sentMailsJson;
          }
        } catch {
          // Ignore
        }
      }
      if (!res.ok && res.error) error = res.error;
    } catch (e: any) {
      error = e?.message || 'Erreur lors du chargement des messages envoyés.';
    } finally {
      loadingSent = false;
    }
  }

  function clearAllLocal() {
    configured = false;
    username = '';
    fromAddress = '';
    messages = [];
    sentMessages = [];
    activeFolder = 'inbox';
    selectedMessage = null;
    clearPersistedMailMetadata();
    hasMoreOlder = true;
    lastSyncMs = 0;
    lastMailsJson = '';
    lastSentMailsJson = '';
    error = null;
  }

  return {
    get configured() {
      return configured;
    },
    get host() {
      return host;
    },
    get port() {
      return port;
    },
    get username() {
      return username;
    },
    get fromAddress() {
      return fromAddress;
    },
    get messages() {
      return inboxMessages;
    },
    get starredMessages() {
      return starredMessages;
    },
    get trashMessages() {
      return trashMessages;
    },
    get drafts() {
      return drafts;
    },
    get sentMessages() {
      return sentMessages;
    },
    get activeFolder() {
      return activeFolder;
    },
    set activeFolder(folder: MailFolder) {
      activeFolder = folder;
    },
    get selectedMessage() {
      return selectedMessage;
    },
    set selectedMessage(msg: MailMessage | null) {
      selectedMessage = msg;
    },
    get unreadCount() {
      return unreadCount;
    },
    get starredCount() {
      return starredCount;
    },
    get trashCount() {
      return trashCount;
    },
    get draftsCount() {
      return draftsCount;
    },
    get lastSyncMs() {
      return lastSyncMs;
    },
    get loading() {
      return loading;
    },
    get loadingOlder() {
      return loadingOlder;
    },
    get hasMoreOlder() {
      return hasMoreOlder;
    },
    get loadingSent() {
      return loadingSent;
    },
    get sending() {
      return sending;
    },
    get error() {
      return error;
    },
    set error(val: string | null) {
      error = val;
    },
    get searchQuery() {
      return searchQuery;
    },
    set searchQuery(q: string) {
      searchQuery = q;
    },
    hydrateFromBootstrap,
    configure,
    syncMail,
    loadOlderMails,
    syncSentMails,
    sendMail,
    disconnect,
    openMessage,
    isMessageRead,
    isStarred,
    isTrashed,
    toggleStar,
    moveToTrash,
    restoreFromTrash,
    deletePermanently,
    emptyTrash,
    saveDraft,
    deleteDraft,
    markAllAsRead,
    clearAllLocal
  };
}

export const mailStore = createMailStore();
