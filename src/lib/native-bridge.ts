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
  mailFromAddress?: string;
  notificationsGranted?: boolean;
  syncIntervalMinutes?: number;
  quietHoursEnabled?: boolean;
  studentGroup?: string;
  studentFormation?: string;
  lastAdeDiagnostic?: string;
  adeCandidatesJson?: string;
  adeSelectedResourceId?: string;
  adeIcs: string;
  tomussHtml: string;
  tomussRss: string;
  mailsJson: string;
  sentMailsJson?: string;
  uiPrefsJson: string;
  notesStateJson: string;
}

export interface NativeActionResult {
  ok: boolean;
  error?: string;
  cancelled?: boolean;
  hasAde?: boolean;
  adeEventsCount?: number;
  adeDiagnostic?: string;
  detectedGroup?: string;
  detectedFormation?: string;
  hasTomussRss?: boolean;
  hasTomussSnapshot?: boolean;
  mailConnected?: boolean;
  mailError?: string;
  adeUpdated?: boolean;
  tomussUpdated?: boolean;
  mailUpdated?: boolean;
  adeExpired?: boolean;
  tomussExpired?: boolean;
  fromAddress?: string;
  mailsJson?: string;
  hasMore?: boolean;
  sentMailsJson?: string;
  source?: 'ade' | 'local';
  resourceId?: string;
  projectId?: string;
  icsContent?: string;
  hint?: string;
  notificationsGranted?: boolean;
  bootstrap?: NativeBootstrapState;
}

export interface GithubCheckNativeResult {
  status: 'ok' | 'up-to-date' | 'throttled' | 'error';
  latestTag?: string;
  downloadUrl?: string;
  htmlUrl?: string;
  releaseNotes?: string;
  releasesUrl?: string;
  message?: string;
}

interface LaDouappAndroidInterface {
  getBootstrapState(): string;
  startCasSetup(reqId: string, enableMail: boolean): void;
  saveManualConfig(reqId: string, adeUrl: string, tomussRssUrl: string): void;
  syncAll(reqId: string, force: boolean): void;
  syncService(reqId: string, service: string): void;
  selectAdeCandidate(reqId: string, resourceId: string, projectId: string, groupName: string): void;
  configureMail(reqId: string, host: string, port: number, username: string, password: string): void;
  disconnectMail(reqId: string): void;
  sendMail(reqId: string, to: string, subject: string, body: string, fromAddress: string): void;
  fetchSentMails(reqId: string): void;
  fetchOlderMails(reqId: string, oldestUid: number): void;
  markMailsAsRead(uidsJson: string): void;
  fetchTeacherSchedule(reqId: string, teacherName: string, explicitResourceId: string): void;
  triggerHaptic(kind: string): void;
  updateSyncSettings(intervalMinutes: number, quietHoursEnabled: boolean): void;
  sendTestNotification(reqId: string): void;
  logoutAll(reqId: string): void;
  saveUiPrefs(json: string): void;
  saveNotesState(json: string): void;
  saveLocalAdeIcs(rawIcs: string): void;
  requestNotificationPermission(): void;
  checkGithubUpdate(reqId: string, force: boolean): void;
  openExternalReleaseUrl(url: string): void;
  downloadAndInstallApk(reqId: string, url: string): void;
}

declare global {
  interface Window {
    LaDouappNative?: LaDouappAndroidInterface;
    __ladouappResolve?: (reqId: string, payloadJson: string) => void;
    __ladouappUpdateProgress?: (percent: number) => void;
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

function callNativeAsync<T>(
  invoker: (native: LaDouappAndroidInterface, reqId: string) => void,
  timeoutMs = 60000
): Promise<T> {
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
    }, timeoutMs);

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
      appVersion: '2.1.3',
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
      studentGroup: '',
      studentFormation: '',
      adeCandidatesJson: '[]',
      adeSelectedResourceId: '',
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
        error: "La WebView CAS jetable s'exécute uniquement dans l'application Android Douapp."
      };
    }
    return callNativeAsync<NativeActionResult>((n, id) => n.startCasSetup(id, enableMail), 300000);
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

  async selectAdeCandidate(
    resourceId: string,
    projectId: string,
    groupName: string
  ): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) =>
        n.selectAdeCandidate(id, resourceId, projectId, groupName)
      );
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
        error: "Le client IMAP/TLS natif s'exécute uniquement dans l'application Android Douapp."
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

  async sendMail(
    to: string,
    subject: string,
    body: string,
    fromAddress = ''
  ): Promise<NativeActionResult> {
    if (!getNative()) {
      return {
        ok: false,
        error: "L'envoi SMTP natif s'exécute uniquement dans l'application Android Douapp."
      };
    }
    return callNativeAsync<NativeActionResult>((n, id) =>
      n.sendMail(id, to, subject, body, fromAddress)
    );
  },

  async fetchSentMails(): Promise<NativeActionResult> {
    if (!getNative()) {
      return { ok: true, sentMailsJson: '[]' };
    }
    return callNativeAsync<NativeActionResult>((n, id) => n.fetchSentMails(id));
  },

  async fetchOlderMails(oldestUid: number): Promise<NativeActionResult> {
    if (!getNative()) {
      return { ok: true, mailsJson: '[]', hasMore: false };
    }
    return callNativeAsync<NativeActionResult>(
      (n, id) => n.fetchOlderMails(id, oldestUid),
      45000
    );
  },

  markMailsAsRead(uids: number[]): void {
    const native = getNative();
    if (native && typeof native.markMailsAsRead === 'function' && uids.length > 0) {
      try {
        native.markMailsAsRead(JSON.stringify(uids));
      } catch {
        // Non-blocking
      }
    }
  },

  async fetchTeacherSchedule(
    teacherName: string,
    explicitResourceId = ''
  ): Promise<NativeActionResult> {
    if (!getNative()) {
      return {
        ok: false,
        source: 'local',
        hint: "La recherche ADE directe des enseignants s'exécute sur l'application Android."
      };
    }
    return callNativeAsync<NativeActionResult>(
      (n, id) => n.fetchTeacherSchedule(id, teacherName, explicitResourceId),
      35000
    );
  },

  haptic(kind: 'light' | 'medium' | 'selection' = 'light'): void {
    const native = getNative();
    if (native && typeof native.triggerHaptic === 'function') {
      try {
        native.triggerHaptic(kind);
        return;
      } catch {
        // Fallback below
      }
    }
    if (typeof navigator !== 'undefined' && 'vibrate' in navigator) {
      try {
        navigator.vibrate(kind === 'medium' ? 16 : 9);
      } catch {
        // Ignore on unsupported devices
      }
    }
  },

  updateSyncSettings(intervalMinutes: number, quietHoursEnabled: boolean): void {
    getNative()?.updateSyncSettings(intervalMinutes, quietHoursEnabled);
  },

  async sendTestNotification(): Promise<NativeActionResult> {
    if (!getNative()) {
      return {
        ok: false,
        error: "Les notifications natives Android se testent sur l'application mobile."
      };
    }
    return callNativeAsync<NativeActionResult>((n, id) => n.sendTestNotification(id), 15000);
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

  requestNotificationPermission(): void {
    getNative()?.requestNotificationPermission();
  },

  async checkGithubUpdate(force = false): Promise<GithubCheckNativeResult> {
    if (getNative()) {
      return callNativeAsync<GithubCheckNativeResult>((n, id) => n.checkGithubUpdate(id, force));
    }
    const releasesUrl = 'https://github.com/BIBIdu39/calendar-lyon1/releases';
    try {
      const headers = { Accept: 'application/vnd.github+json' };
      let res = await fetch('https://api.github.com/repos/BIBIdu39/calendar-lyon1/releases/latest', {
        headers,
        cache: 'no-store'
      });
      if (res.status === 404) {
        res = await fetch('https://api.github.com/repos/BIBIdu39/calendar-lyon1/releases?per_page=1', {
          headers,
          cache: 'no-store'
        });
      }
      if (res.status === 404) {
        return {
          status: 'up-to-date',
          message: 'Aucune release publiée pour le moment sur GitHub.',
          releasesUrl
        };
      }
      if (!res.ok) {
        return {
          status: 'error',
          message: `API GitHub indisponible (HTTP ${res.status}).`,
          releasesUrl
        };
      }
      const data = await res.json();
      const rel = Array.isArray(data) ? data[0] : data;
      if (!rel) {
        return {
          status: 'up-to-date',
          message: 'Aucune release publiée pour le moment sur GitHub.',
          releasesUrl
        };
      }
      const tag = String(rel.tag_name || '').replace(/^v/i, '');
      const apkAsset = Array.isArray(rel.assets)
        ? rel.assets.find((a: any) => String(a?.name || '').toLowerCase().endsWith('.apk'))
        : null;
      return {
        status: 'ok',
        latestTag: tag,
        downloadUrl: apkAsset?.browser_download_url || rel.html_url || `${releasesUrl}/latest`,
        htmlUrl: rel.html_url || `${releasesUrl}/latest`,
        releaseNotes: typeof rel.body === 'string' ? rel.body.slice(0, 240) : undefined,
        releasesUrl
      };
    } catch {
      return {
        status: 'error',
        message: 'Impossible de contacter GitHub Releases.',
        releasesUrl
      };
    }
  },

  openExternalReleaseUrl(url: string): void {
    const native = getNative();
    if (native) {
      native.openExternalReleaseUrl(url);
    } else if (typeof window !== 'undefined') {
      window.open(url, '_blank', 'noopener,noreferrer');
    }
  },

  async downloadAndInstallApk(
    url: string,
    onProgress?: (percent: number) => void
  ): Promise<{ ok: boolean; status?: string; message?: string; error?: string }> {
    const native = getNative();
    if (!native || typeof native.downloadAndInstallApk !== 'function') {
      if (typeof window !== 'undefined') {
        const a = document.createElement('a');
        a.href = url;
        a.download = 'LaDouapp.apk';
        a.rel = 'noopener noreferrer';
        document.body.appendChild(a);
        a.click();
        a.remove();
      }
      return { ok: true, status: 'opened_browser' };
    }
    if (typeof window !== 'undefined' && onProgress) {
      window.__ladouappUpdateProgress = (pct: number) => onProgress(pct);
    }
    try {
      return await callNativeAsync<{ ok: boolean; status?: string; message?: string; error?: string }>(
        (n, id) => n.downloadAndInstallApk(id, url),
        180000
      );
    } finally {
      if (typeof window !== 'undefined') {
        delete window.__ladouappUpdateProgress;
      }
    }
  }
};
