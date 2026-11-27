export interface NativeBootstrapState {
  isAndroidNative: boolean;
  appVersion: string;
  setupComplete: boolean;
  authMode: 'cas_disposable' | 'manual' | '';
  hasAdeUrl: boolean;
  hasTomussRssUrl: boolean;
  adeExpired: boolean;
  tomussExpired: boolean;
  lastSyncAdeMs: number;
  lastSyncTomussMs: number;
  lastSyncMailMs: number;
  mailEnabled: boolean;
  mailHost: string;
  mailPort: number;
  mailUsername: string;
  adeIcs: string;
  tomussHtml: string;
  tomussRss: string;
  mailsJson: string;
  uiPrefsJson: string;
  notesStateJson: string;
}

export interface NativeActionResult {
  ok: boolean;
  error?: string;
  cancelled?: boolean;
  hasAde?: boolean;
  adeEventsCount?: number;
  hasTomussRss?: boolean;
  hasTomussSnapshot?: boolean;
  mailConnected?: boolean;
  mailError?: string;
  adeUpdated?: boolean;
  tomussUpdated?: boolean;
  mailUpdated?: boolean;
  adeExpired?: boolean;
  tomussExpired?: boolean;
  bootstrap?: NativeBootstrapState;
}

export interface GithubCheckNativeResult {
  status: 'ok' | 'throttled' | 'error';
  latestTag?: string;
  downloadUrl?: string;
  message?: string;
}

interface LaDouappAndroidInterface {
  getBootstrapState(): string;
  startCasSetup(reqId: string, enableMail: boolean): void;
  saveManualConfig(reqId: string, adeUrl: string, tomussRssUrl: string): void;
  syncAll(reqId: string, force: boolean): void;
  syncService(reqId: string, service: string): void;
  configureMail(reqId: string, host: string, port: number, username: string, password: string): void;
  disconnectMail(reqId: string): void;
  logoutAll(reqId: string): void;
  saveUiPrefs(json: string): void;
  saveNotesState(json: string): void;
  saveLocalAdeIcs(rawIcs: string): void;
  updateWidgetFromWeb(status: string, title: string, meta: string): void;
  requestNotificationPermission(): void;
  checkGithubUpdate(reqId: string, force: boolean): void;
  openExternalReleaseUrl(url: string): void;
}

declare global {
  interface Window {
    LaDouappNative?: LaDouappAndroidInterface;
    __ladouappResolve?: (reqId: string, payloadJson: string) => void;
  }
}

const pendingCalls = new Map<string, (rawJson: string) => void>();

if (typeof window !== 'undefined') {
  window.__ladouappResolve = (reqId: string, payloadJson: string) => {
    const resolver = pendingCalls.get(reqId);
    if (resolver) {
      pendingCalls.delete(reqId);
      resolver(payloadJson);
    }
  };
}

function getNative(): LaDouappAndroidInterface | null {
  if (typeof window !== 'undefined' && window.LaDouappNative) {
    return window.LaDouappNative;
  }
  return null;
}

function callNativeAsync<T>(invoker: (native: LaDouappAndroidInterface, reqId: string) => void): Promise<T> {
  const native = getNative();
  if (!native) {
    return Promise.reject(new Error('Native bridge unavailable'));
  }
  const reqId = `req_${Date.now()}_${Math.random().toString(36).slice(2, 8)}`;
  return new Promise<T>((resolve, reject) => {
    const timeout = setTimeout(() => {
      if (pendingCalls.has(reqId)) {
        pendingCalls.delete(reqId);
        reject(new Error('Délai de réponse dépassé.'));
      }
    }, 60000);

    pendingCalls.set(reqId, (rawJson: string) => {
      clearTimeout(timeout);
      try {
        resolve(JSON.parse(rawJson) as T);
      } catch {
        reject(new Error('Réponse native invalide.'));
      }
    });

    try {
      invoker(native, reqId);
    } catch (e) {
      clearTimeout(timeout);
      pendingCalls.delete(reqId);
      reject(e);
    }
  });
}

// Browser-only non-sensitive local fallback for `vite dev` UI preview (no secrets stored here on Android)
const DEV_KEYS = {
  UI_PREFS: 'ladouapp_dev_ui_prefs',
  NOTES_STATE: 'ladouapp_dev_notes_state',
  ADE_ICS: 'ladouapp_dev_ade_ics',
  SETUP: 'ladouapp_dev_setup'
};

export const nativeBridge = {
  isAndroid(): boolean {
    return getNative() !== null;
  },

  getBootstrapState(): NativeBootstrapState {
    const native = getNative();
    if (native) {
      try {
        return JSON.parse(native.getBootstrapState()) as NativeBootstrapState;
      } catch {
        // Fallback below
      }
    }

    const ls = typeof localStorage !== 'undefined' ? localStorage : null;
    const setupRaw = ls?.getItem(DEV_KEYS.SETUP);
    const devSetup = setupRaw ? JSON.parse(setupRaw) : {};
    return {
      isAndroidNative: false,
      appVersion: '2.0.0',
      setupComplete: Boolean(devSetup.setupComplete),
      authMode: devSetup.authMode || '',
      hasAdeUrl: Boolean(devSetup.hasAdeUrl),
      hasTomussRssUrl: Boolean(devSetup.hasTomussRssUrl),
      adeExpired: false,
      tomussExpired: false,
      lastSyncAdeMs: devSetup.lastSyncAdeMs || 0,
      lastSyncTomussMs: devSetup.lastSyncTomussMs || 0,
      lastSyncMailMs: 0,
      mailEnabled: false,
      mailHost: 'accesbv.univ-lyon1.fr',
      mailPort: 993,
      mailUsername: '',
      adeIcs: ls?.getItem(DEV_KEYS.ADE_ICS) || '',
      tomussHtml: '',
      tomussRss: '',
      mailsJson: '[]',
      uiPrefsJson: ls?.getItem(DEV_KEYS.UI_PREFS) || '{}',
      notesStateJson: ls?.getItem(DEV_KEYS.NOTES_STATE) || '{}'
    };
  },

  async startCasSetup(enableMail = true): Promise<NativeActionResult> {
    if (!getNative()) {
      return {
        ok: false,
        error: "La WebView CAS jetable s'exécute uniquement dans l'application Android LaDouapp."
      };
    }
    return callNativeAsync<NativeActionResult>((n, id) => n.startCasSetup(id, enableMail));
  },

  async saveManualConfig(adeUrl: string, tomussRssUrl: string): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) =>
        n.saveManualConfig(id, adeUrl, tomussRssUrl)
      );
    }
    if (typeof localStorage !== 'undefined') {
      localStorage.setItem(
        DEV_KEYS.SETUP,
        JSON.stringify({
          setupComplete: true,
          authMode: 'manual',
          hasAdeUrl: Boolean(adeUrl),
          hasTomussRssUrl: Boolean(tomussRssUrl),
          lastSyncAdeMs: Date.now()
        })
      );
    }
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  async syncAll(force = true): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.syncAll(id, force));
    }
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  async syncService(service: 'ade' | 'tomuss' | 'mail'): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.syncService(id, service));
    }
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  async configureMail(
    host: string,
    port: number,
    username: string,
    password: string
  ): Promise<NativeActionResult> {
    if (!getNative()) {
      return {
        ok: false,
        error: "Le client IMAP/TLS natif s'exécute uniquement dans l'application Android LaDouapp."
      };
    }
    return callNativeAsync<NativeActionResult>((n, id) =>
      n.configureMail(id, host, port, username, password)
    );
  },

  async disconnectMail(): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.disconnectMail(id));
    }
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  async logoutAll(): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.logoutAll(id));
    }
    if (typeof localStorage !== 'undefined') {
      Object.values(DEV_KEYS).forEach((k) => localStorage.removeItem(k));
    }
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  saveUiPrefs(prefs: unknown): void {
    const json = JSON.stringify(prefs);
    const native = getNative();
    if (native) {
      native.saveUiPrefs(json);
    } else if (typeof localStorage !== 'undefined') {
      localStorage.setItem(DEV_KEYS.UI_PREFS, json);
    }
  },

  saveNotesState(state: unknown): void {
    const json = JSON.stringify(state);
    const native = getNative();
    if (native) {
      native.saveNotesState(json);
    } else if (typeof localStorage !== 'undefined') {
      localStorage.setItem(DEV_KEYS.NOTES_STATE, json);
    }
  },

  saveLocalAdeIcs(rawIcs: string): void {
    const native = getNative();
    if (native) {
      native.saveLocalAdeIcs(rawIcs);
    } else if (typeof localStorage !== 'undefined') {
      localStorage.setItem(DEV_KEYS.ADE_ICS, rawIcs);
      localStorage.setItem(
        DEV_KEYS.SETUP,
        JSON.stringify({ setupComplete: true, authMode: 'manual', lastSyncAdeMs: Date.now() })
      );
    }
  },

  updateWidget(status: string, title: string, meta: string): void {
    getNative()?.updateWidgetFromWeb(status, title, meta);
  },

  requestNotificationPermission(): void {
    getNative()?.requestNotificationPermission();
  },

  async checkGithubUpdate(force = false): Promise<GithubCheckNativeResult> {
    if (getNative()) {
      return callNativeAsync<GithubCheckNativeResult>((n, id) => n.checkGithubUpdate(id, force));
    }
    return { status: 'throttled', message: 'Vérification disponible sur Android.' };
  },

  openExternalReleaseUrl(url: string): void {
    const native = getNative();
    if (native) {
      native.openExternalReleaseUrl(url);
    } else if (typeof window !== 'undefined') {
      window.open(url, '_blank', 'noopener,noreferrer');
    }
  }
};
