import { nativeBridge, type NativeBootstrapState } from '#lib/native-bridge.ts';
import type { MailMessage } from './types';

const READ_UIDS_STORAGE_KEY = 'douapp_mail_read_uids';

function loadPersistedReadUids(): number[] {
  if (typeof window === 'undefined') return [];
  try {
    const raw = window.localStorage.getItem(READ_UIDS_STORAGE_KEY);
    if (!raw) return [];
    const parsed = JSON.parse(raw);
    return Array.isArray(parsed) ? parsed.filter((n) => typeof n === 'number' && n > 0) : [];
  } catch {
    return [];
  }
}

function savePersistedReadUids(uids: number[]) {
  if (typeof window === 'undefined') return;
  try {
    // Keep up to the 2000 most recent read UIDs
    window.localStorage.setItem(READ_UIDS_STORAGE_KEY, JSON.stringify(uids.slice(-2000)));
  } catch {
    // Ignore storage quota errors
  }
}

export function createMailStore() {
  let configured = $state(false);
  let host = $state('accesbv.univ-lyon1.fr');
  let port = $state(993);
  let username = $state('');
  let fromAddress = $state('');
  let messages = $state<MailMessage[]>([]);
  let sentMessages = $state<MailMessage[]>([]);
  let activeFolder = $state<'inbox' | 'sent'>('inbox');
  let selectedMessage = $state<MailMessage | null>(null);
  let locallyReadUids = $state<number[]>(loadPersistedReadUids());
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

  let unreadCount = $derived(
    messages.filter((m) => !m.seen && !locallyReadUids.includes(m.uid)).length
  );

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
        messages = Array.isArray(parsed) ? parsed : [];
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
        sentMessages = Array.isArray(parsedSent) ? parsedSent : [];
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
    locallyReadUids = [];
    savePersistedReadUids([]);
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
      return messages;
    },
    get sentMessages() {
      return sentMessages;
    },
    get activeFolder() {
      return activeFolder;
    },
    set activeFolder(folder: 'inbox' | 'sent') {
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
    markAllAsRead,
    clearAllLocal
  };
}

export const mailStore = createMailStore();
