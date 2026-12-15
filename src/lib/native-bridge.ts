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
  requestBootstrapState(reqId: string, scope?: string): void;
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
    LaDouappMessages?: { postMessage(message: string): void };
    __ladouappResolve?: (reqId: string, payloadJson: string) => void;
    __ladouappUpdateProgress?: (percent: number) => void;
  }
}

const pendingCalls = new Map<string, (rawJson: string) => void>();

const webMessageBridge = new Proxy({} as LaDouappAndroidInterface, {
  get(_target, method) {
    return (...args: unknown[]) => window.LaDouappMessages?.postMessage(JSON.stringify({ method, args }));
  }
});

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
  if (typeof window !== 'undefined' && window.LaDouappMessages) return webMessageBridge;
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

// Local browser storage keys used on Web / iPhone (Vercel PWA). Never used for secrets on Android native.
const DEV_KEYS = {
  UI_PREFS: 'ladouapp_dev_ui_prefs',
  NOTES_STATE: 'ladouapp_dev_notes_state',
  ADE_ICS: 'ladouapp_dev_ade_ics',
  TOMUSS_HTML: 'douapp_web_tomuss_html',
  TOMUSS_RSS: 'douapp_web_tomuss_rss',
  CAS_SESSION: 'douapp_web_cas_session',
  MAIL_CFG: 'douapp_web_mail_cfg',
  MAILS_JSON: 'douapp_web_mails_json',
  SENT_MAILS_JSON: 'douapp_web_sent_mails_json',
  SETUP: 'ladouapp_dev_setup'
};

const WEB_SESSION_REVISION = 'douapp_web_session_revision';
const WEB_MAIL_REVISION = 'douapp_web_mail_revision';
const webRevisions = new Map<string, string>();

function readWebRevision(key: string): string {
  return webRevisions.get(key) ?? localStorage.getItem(key) ?? '';
}

function advanceWebRevision(key: string): void {
  const revision = Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-');
  if (safeLsSet(key, revision)) webRevisions.delete(key);
  else webRevisions.set(key, revision);
}

function captureWebScope(mail = false): () => boolean {
  if (typeof localStorage === 'undefined') return () => true;
  const sessionRevision = readWebRevision(WEB_SESSION_REVISION);
  const mailRevision = mail ? readWebRevision(WEB_MAIL_REVISION) : '';
  return () => sessionRevision === readWebRevision(WEB_SESSION_REVISION)
    && (!mail || mailRevision === readWebRevision(WEB_MAIL_REVISION));
}

const MAIL_METADATA_KEYS = [
  'douapp_mail_read_uids',
  'douapp_mail_starred_uids',
  'douapp_mail_trash_uids',
  'douapp_mail_deleted_uids',
  'douapp_mail_drafts'
];

function clearWebMailCache(): void {
  for (const key of [DEV_KEYS.MAILS_JSON, DEV_KEYS.SENT_MAILS_JSON, ...MAIL_METADATA_KEYS]) {
    localStorage.removeItem(key);
  }
}

interface WebSetupRecord {
  setupComplete?: boolean;
  authMode?: 'cas_disposable' | 'manual' | '';
  lastAdeDiagnostic?: string;
  adeUrl?: string;
  tomussRssUrl?: string;
  hasAdeUrl?: boolean;
  hasTomussRssUrl?: boolean;
  studentGroup?: string;
  studentFormation?: string;
  projectId?: string;
  lastSyncAdeMs?: number;
  lastSyncTomussMs?: number;
  lastSyncMailMs?: number;
}

interface WebMailConfig {
  enabled: boolean;
  host: string;
  port: number;
  username: string;
  password?: string; // Only present on records written by older web builds.
  fromAddress?: string;
  uidValidity?: string;
}

function readWebSetup(): WebSetupRecord {
  if (typeof localStorage === 'undefined') return {};
  try {
    const raw = localStorage.getItem(DEV_KEYS.SETUP);
    return raw ? (JSON.parse(raw) as WebSetupRecord) : {};
  } catch {
    return {};
  }
}

function safeLsSet(key: string, value: string): boolean {
  if (typeof localStorage === 'undefined') return false;
  try {
    localStorage.setItem(key, value);
    return true;
  } catch {
    // QuotaExceededError (Safari 5MB cap): trim heavy caches and retry once
    try {
      localStorage.removeItem(DEV_KEYS.SENT_MAILS_JSON);
      if (key !== DEV_KEYS.TOMUSS_HTML) localStorage.removeItem(DEV_KEYS.TOMUSS_HTML);
      localStorage.setItem(key, value);
      return true;
    } catch {
      return false;
    }
  }
}

function writeWebSetup(patch: Partial<WebSetupRecord>) {
  if (typeof localStorage === 'undefined') return;
  const merged = { ...readWebSetup(), ...patch };
  safeLsSet(DEV_KEYS.SETUP, JSON.stringify(merged));
}

function readWebMailCfg(): WebMailConfig | null {
  if (typeof localStorage === 'undefined') return null;
  try {
    const raw = localStorage.getItem(DEV_KEYS.MAIL_CFG);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as WebMailConfig;
    return parsed?.enabled && parsed.username ? parsed : null;
  } catch {
    return null;
  }
}

function readWebCasSession(): unknown[] {
  if (typeof localStorage === 'undefined') return [];
  try {
    const raw = localStorage.getItem(DEV_KEYS.CAS_SESSION);
    const parsed = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed : [];
  } catch {
    return [];
  }
}

async function postJsonApiRaw<T = any>(path: string, payload: Record<string, unknown>): Promise<T> {
  const csrf = typeof document === 'undefined' ? '' : document.cookie.split('; ')
    .find((entry) => entry.startsWith('__Host-douapp-csrf='))?.split('=')[1] || '';
  const res = await fetch(path, {
    method: 'POST',
    credentials: 'same-origin',
    headers: {
      'Content-Type': 'application/json',
      'X-Douapp-Request': '1',
      ...(csrf ? { 'X-Douapp-CSRF': csrf } : {})
    },
    body: JSON.stringify(payload)
  });
  const data = await res.json().catch(() => ({ ok: false, error: `Erreur HTTP ${res.status}` }));
  return { ...data, status: res.status } as T;
}

let legacyMigration: Promise<void> | undefined;

function migrateLegacyWebSession(): Promise<void> {
  if (legacyMigration) return legacyMigration;
  legacyMigration = (async () => {
    if (typeof localStorage === 'undefined') return;
    const isCurrent = captureWebScope(true);
    const snapshot = localStorage.getItem(DEV_KEYS.TOMUSS_HTML);
    if (snapshot) {
      const payload = snapshot.match(/display_update\([\s\S]*?,\s*["']Top["']/i);
      if (payload) {
        const compact = `<script>${payload[0]})</script>`;
        if (snapshot !== compact) safeLsSet(DEV_KEYS.TOMUSS_HTML, compact);
      } else {
        localStorage.removeItem(DEV_KEYS.TOMUSS_HTML);
      }
    }
    const setup = readWebSetup();
    const cookies = readWebCasSession();
    if (cookies.length || setup.adeUrl || setup.tomussRssUrl) {
      const result = await postJsonApiRaw('/api/lyon1', {
        action: 'import', ade: setup.adeUrl || '', tomuss: setup.tomussRssUrl || '', session: cookies
      });
      if (!isCurrent()) return;
      if (result?.ok || result?.status === 400) {
        const { adeUrl, tomussRssUrl, ...metadata } = readWebSetup();
        const saved = safeLsSet(DEV_KEYS.SETUP, JSON.stringify({
          ...metadata,
          hasAdeUrl: metadata.hasAdeUrl || Boolean(adeUrl),
          hasTomussRssUrl: metadata.hasTomussRssUrl || Boolean(tomussRssUrl)
        }));
        if (saved) localStorage.removeItem(DEV_KEYS.CAS_SESSION);
      }
    }
    const mail = readWebMailCfg();
    if (mail?.password) {
      const result = await postJsonApiRaw('/api/mail', {
        action: 'import', host: mail.host, port: mail.port, username: mail.username, password: mail.password
      });
      if (!isCurrent()) return;
      if (result?.ok || [400, 401].includes(result?.status)) {
        const { password, ...metadata } = mail;
        safeLsSet(DEV_KEYS.MAIL_CFG, JSON.stringify(metadata));
      }
    }
  })().catch(() => {
    // Preserve the existing local configuration during a temporary migration outage.
  }).finally(() => { legacyMigration = undefined; });
  return legacyMigration;
}

async function postJsonApi<T = any>(path: string, payload: Record<string, unknown>, isCurrent: () => boolean): Promise<T> {
  if (!['logout', 'disconnect'].includes(String(payload.action))) await migrateLegacyWebSession();
  else if (legacyMigration) await legacyMigration;
  if (!isCurrent()) throw new Error('La session web a changé.');
  return postJsonApiRaw<T>(path, payload);
}

// iOS Safari 17.4+ subtle native Taptic Engine trigger via offscreen <input type="checkbox" switch>
let iosSwitchInput: HTMLInputElement | null = null;
let iosSwitchLabel: HTMLLabelElement | null = null;

function triggerIosWebHaptic(): boolean {
  if (typeof document === 'undefined' || typeof navigator === 'undefined') return false;
  const isIos = /iPad|iPhone|iPod/.test(navigator.userAgent) ||
    (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);
  if (!isIos) return false;
  try {
    if (!iosSwitchInput || !iosSwitchLabel) {
      const id = '__douapp_ios_haptic';
      const input = document.createElement('input');
      input.type = 'checkbox';
      input.setAttribute('switch', '');
      input.id = id;
      input.setAttribute('aria-hidden', 'true');
      input.tabIndex = -1;
      input.style.cssText =
        'position:fixed;left:-9999px;top:-9999px;width:1px;height:1px;opacity:0;pointer-events:none;';
      const label = document.createElement('label');
      label.htmlFor = id;
      label.setAttribute('aria-hidden', 'true');
      label.style.cssText =
        'position:fixed;left:-9999px;top:-9999px;width:1px;height:1px;opacity:0;pointer-events:none;';
      document.body.appendChild(input);
      document.body.appendChild(label);
      iosSwitchInput = input;
      iosSwitchLabel = label;
    }
    iosSwitchLabel.click();
    return true;
  } catch {
    return false;
  }
}

export const nativeBridge = {
  isAndroid(): boolean {
    return getNative() !== null;
  },

  getBootstrapState(): NativeBootstrapState {
    const ls = typeof localStorage !== 'undefined' ? localStorage : null;
    const webSetup = readWebSetup();
    const mailCfg = readWebMailCfg();
    return {
      isAndroidNative: false,
      appVersion: '2.2.0',
      setupComplete: Boolean(webSetup.setupComplete),
      authMode: webSetup.authMode || '',
      hasAdeUrl: Boolean(webSetup.adeUrl || webSetup.hasAdeUrl || ls?.getItem(DEV_KEYS.ADE_ICS)),
      hasTomussRssUrl: Boolean(
        webSetup.tomussRssUrl ||
          webSetup.hasTomussRssUrl ||
          ls?.getItem(DEV_KEYS.TOMUSS_HTML) ||
          ls?.getItem(DEV_KEYS.TOMUSS_RSS)
      ),
      adeExpired: false,
      tomussExpired: false,
      lastSyncAdeMs: webSetup.lastSyncAdeMs || 0,
      lastSyncTomussMs: webSetup.lastSyncTomussMs || 0,
      lastSyncMailMs: webSetup.lastSyncMailMs || 0,
      mailEnabled: Boolean(mailCfg?.enabled),
      mailHost: mailCfg?.host || 'accesbv.univ-lyon1.fr',
      mailPort: mailCfg?.port || 993,
      mailUsername: mailCfg?.username || '',
      mailFromAddress: mailCfg?.fromAddress || '',
      notificationsGranted:
        typeof Notification !== 'undefined' ? Notification.permission === 'granted' : false,
      syncIntervalMinutes: 15,
      quietHoursEnabled: false,
      studentGroup: webSetup.studentGroup || '',
      studentFormation: webSetup.studentFormation || '',
      lastAdeDiagnostic: webSetup.lastAdeDiagnostic || '',
      adeCandidatesJson: '[]',
      adeSelectedResourceId: '',
      adeIcs: ls?.getItem(DEV_KEYS.ADE_ICS) || '',
      tomussHtml: ls?.getItem(DEV_KEYS.TOMUSS_HTML) || '',
      tomussRss: ls?.getItem(DEV_KEYS.TOMUSS_RSS) || '',
      mailsJson: ls?.getItem(DEV_KEYS.MAILS_JSON) || '[]',
      sentMailsJson: ls?.getItem(DEV_KEYS.SENT_MAILS_JSON) || '[]',
      uiPrefsJson: ls?.getItem(DEV_KEYS.UI_PREFS) || '{}',
      notesStateJson: ls?.getItem(DEV_KEYS.NOTES_STATE) || '{}'
    };
  },

  async loadBootstrapState(scope: 'all' | 'startup' | 'secondary' = 'all'): Promise<NativeBootstrapState> {
    if (getNative()) {
      return callNativeAsync<NativeBootstrapState>((native, id) =>
        native.requestBootstrapState(id, scope === 'all' ? '' : scope)
      );
    }
    void migrateLegacyWebSession();
    return this.getBootstrapState();
  },

  async startCasSetup(enableMail = true): Promise<NativeActionResult> {
    if (!getNative()) {
      return {
        ok: false,
        error: 'Utilise le formulaire de connexion CAS ci-dessous sur navigateur / iPhone.'
      };
    }
    return callNativeAsync<NativeActionResult>((n, id) => n.startCasSetup(id, enableMail), 300000);
  },

  async loginWebCas(
    username: string,
    password: string,
    enableMail = true
  ): Promise<NativeActionResult> {
    const cleanUser = username.trim();
    if (!cleanUser || !password) {
      return { ok: false, error: 'Identifiant et mot de passe Lyon 1 requis.' };
    }
    try {
      const isCurrent = captureWebScope();
      const loginRes = await postJsonApi<any>('/api/lyon1', {
        action: 'login',
        username: cleanUser,
        password
      }, isCurrent);
      if (!isCurrent()) return { ok: false };
      if (!loginRes?.ok) {
        return {
          ok: false,
          error: loginRes?.error || 'Identifiant ou mot de passe Lyon 1 incorrect.'
        };
      }

      advanceWebRevision(WEB_SESSION_REVISION);
      const isLoginCurrent = captureWebScope();
      for (const key of [DEV_KEYS.ADE_ICS, DEV_KEYS.TOMUSS_HTML, DEV_KEYS.TOMUSS_RSS]) {
        localStorage.removeItem(key);
      }
      const now = Date.now();
      if (loginRes.icsContent) safeLsSet(DEV_KEYS.ADE_ICS, loginRes.icsContent);
      if (loginRes.tomussHtml) safeLsSet(DEV_KEYS.TOMUSS_HTML, loginRes.tomussHtml);
      if (loginRes.tomussRss) safeLsSet(DEV_KEYS.TOMUSS_RSS, loginRes.tomussRss);

      writeWebSetup({
        setupComplete: true,
        authMode: 'cas_disposable',
        adeUrl: undefined,
        tomussRssUrl: undefined,
        hasAdeUrl: Boolean(loginRes.hasAdeUrl || loginRes.icsContent),
        lastAdeDiagnostic: loginRes.hasAdeUrl && !loginRes.icsContent
          ? 'Serveur ADE Lyon 1 temporairement injoignable. Glisse vers le bas pour réessayer.'
          : '',
        hasTomussRssUrl: Boolean(loginRes.hasTomussRssUrl || loginRes.tomussHtml),
        studentGroup: loginRes.user?.group || '',
        studentFormation: loginRes.user?.formation || '',
        projectId: loginRes.user?.projectId || '1',
        lastSyncAdeMs: loginRes.icsContent ? now : 0,
        lastSyncTomussMs: loginRes.tomussHtml || loginRes.tomussRss ? now : 0
      });

      let mailConnected = false;
      let mailError: string | undefined;
      if (enableMail) {
        const mailRes = await this.configureMail(
          'accesbv.univ-lyon1.fr',
          993,
          cleanUser,
          password
        );
        if (!isLoginCurrent()) return { ok: false };
        mailConnected = mailRes.ok;
        if (!mailRes.ok) mailError = mailRes.error;
      }

      const adeCount = loginRes.icsContent
        ? (loginRes.icsContent.match(/BEGIN:VEVENT/gi) || []).length
        : 0;

      return {
        ok: true,
        hasAde: Boolean(loginRes.icsContent),
        adeEventsCount: adeCount,
        adeDiagnostic: loginRes.adeDiagnostic || undefined,
        detectedGroup: loginRes.user?.group || '',
        detectedFormation: loginRes.user?.formation || '',
        hasTomussRss: Boolean(loginRes.tomussRss),
        hasTomussSnapshot: Boolean(loginRes.tomussHtml),
        mailConnected,
        mailError,
        bootstrap: this.getBootstrapState()
      };
    } catch (e: any) {
      return {
        ok: false,
        error: e?.message || 'Impossible de contacter le serveur Lyon 1.'
      };
    }
  },

  async saveManualConfig(adeUrl: string, tomussRssUrl: string): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) =>
        n.saveManualConfig(id, adeUrl, tomussRssUrl)
      );
    }
    const now = Date.now();
    const isCurrent = captureWebScope();
    const result = await postJsonApi('/api/lyon1', {
      action: 'configure', ade: adeUrl.trim(), tomuss: tomussRssUrl.trim()
    }, isCurrent).catch(() => ({ ok: false, error: 'Impossible de joindre Lyon 1.' }));
    if (!isCurrent()) return { ok: false };
    if (!result?.ok) return { ok: false, error: result?.error, bootstrap: this.getBootstrapState() };
    advanceWebRevision(WEB_SESSION_REVISION);
    const ade = result.adeResult;
    const tomuss = result.tomussResult;
    const adeOk = Boolean(ade?.ok && ade.content?.toUpperCase().includes('BEGIN:VCALENDAR'));
    const tomussOk = Boolean(tomuss?.ok && tomuss.content);
    if (adeOk) safeLsSet(DEV_KEYS.ADE_ICS, ade.content);
    if (tomussOk) safeLsSet(DEV_KEYS.TOMUSS_RSS, tomuss.content);
    const lastErr = ade?.error || tomuss?.error;
    writeWebSetup({
      setupComplete: true,
      authMode: 'manual',
      adeUrl: undefined,
      tomussRssUrl: undefined,
      hasAdeUrl: Boolean(adeUrl.trim()),
      hasTomussRssUrl: Boolean(tomussRssUrl.trim()),
      lastSyncAdeMs: adeOk ? now : readWebSetup().lastSyncAdeMs,
      lastSyncTomussMs: tomussOk ? now : readWebSetup().lastSyncTomussMs
    });

    if (!adeOk && !tomussOk && lastErr) {
      return { ok: false, error: lastErr, bootstrap: this.getBootstrapState() };
    }
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  async syncAll(force = true): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.syncAll(id, force));
    }
    const isCurrent = captureWebScope();
    await Promise.allSettled([
      this.syncService('ade'),
      this.syncService('tomuss'),
      this.syncService('mail')
    ]);
    if (!isCurrent()) return { ok: false };
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  async syncService(service: 'ade' | 'tomuss' | 'mail'): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.syncService(id, service));
    }
    const ls = typeof localStorage !== 'undefined' ? localStorage : null;
    const setup = readWebSetup();

    if (service === 'ade') {
      if (!setup.hasAdeUrl && !setup.adeUrl) return { ok: true, bootstrap: this.getBootstrapState() };
      try {
        const isCurrent = captureWebScope();
        const res = await postJsonApi<any>('/api/lyon1', {
          action: 'fetch_feed',
          service: 'ade'
        }, isCurrent);
        if (!isCurrent()) return { ok: false };
        if (res?.ok && res.content && res.content.toUpperCase().includes('BEGIN:VCALENDAR')) {
          safeLsSet(DEV_KEYS.ADE_ICS, res.content);
          writeWebSetup({ lastSyncAdeMs: Date.now(), lastAdeDiagnostic: '' });
          return { ok: true, adeUpdated: true, bootstrap: this.getBootstrapState() };
        }
        return {
          ok: false,
          adeExpired: Boolean(res?.expired || res?.status === 401),
          error: res?.error,
          bootstrap: this.getBootstrapState()
        };
      } catch (e: any) {
        return { ok: false, error: e?.message, bootstrap: this.getBootstrapState() };
      }
    }

    if (service === 'tomuss') {
      const hasAnyTomuss = Boolean(
        setup.hasTomussRssUrl ||
          setup.tomussRssUrl ||
          ls?.getItem(DEV_KEYS.TOMUSS_HTML) ||
          ls?.getItem(DEV_KEYS.TOMUSS_RSS)
      );
      if (!hasAnyTomuss) return { ok: true, bootstrap: this.getBootstrapState() };
      try {
        const isCurrent = captureWebScope();
        const res = await postJsonApi<any>('/api/lyon1', {
          action: 'fetch_feed',
          service: 'tomuss'
        }, isCurrent);
        if (!isCurrent()) return { ok: false };
        if (res?.ok && (res.content || res.tomussHtml)) {
          if (res.content) safeLsSet(DEV_KEYS.TOMUSS_RSS, res.content);
          if (res.tomussHtml) safeLsSet(DEV_KEYS.TOMUSS_HTML, res.tomussHtml);
          writeWebSetup({ lastSyncTomussMs: Date.now() });
          return { ok: true, tomussUpdated: true, bootstrap: this.getBootstrapState() };
        }
        return {
          ok: false,
          tomussExpired: Boolean(res?.expired || res?.status === 401),
          error: res?.error,
          bootstrap: this.getBootstrapState()
        };
      } catch (e: any) {
        return { ok: false, error: e?.message, bootstrap: this.getBootstrapState() };
      }
    }

    // service === 'mail'
    const cfg = readWebMailCfg();
    if (!cfg) return { ok: true, bootstrap: this.getBootstrapState() };
    try {
      const isCurrent = captureWebScope(true);
      const res = await postJsonApi<any>('/api/mail', {
        action: 'sync',
      }, isCurrent);
      if (!isCurrent()) return { ok: false };
      if (!res?.ok) {
        return { ok: false, error: res?.error, bootstrap: this.getBootstrapState() };
      }
      const incoming = Array.isArray(res.messages) ? res.messages : [];
      const currentMail = readWebMailCfg() || cfg;
      const newValidity = typeof res.uidValidity === 'string' ? res.uidValidity : '';
      const changedMailbox = Boolean(currentMail.uidValidity && newValidity &&
        currentMail.uidValidity !== newValidity);
      if (newValidity && newValidity !== currentMail.uidValidity) {
        const { password, ...metadata } = currentMail;
        safeLsSet(DEV_KEYS.MAIL_CFG, JSON.stringify({ ...metadata, uidValidity: newValidity }));
      }
      if (changedMailbox) {
        advanceWebRevision(WEB_MAIL_REVISION);
        clearWebMailCache();
      }
      // Merge with existing older cached messages so we never wipe loaded history
      let existing: any[] = [];
      try {
        if (!changedMailbox) existing = JSON.parse(ls?.getItem(DEV_KEYS.MAILS_JSON) || '[]');
      } catch {
        existing = [];
      }
      const byUid = new Map<number, any>();
      for (const old of existing) {
        if (old?.uid) byUid.set(Number(old.uid), old);
      }
      for (const m of incoming) {
        const prev = byUid.get(Number(m.uid));
        byUid.set(Number(m.uid), { ...m, seen: Boolean(m.seen || prev?.seen) });
      }
      const merged = [...byUid.values()].sort((a, b) => Number(b.uid) - Number(a.uid));
      safeLsSet(DEV_KEYS.MAILS_JSON, JSON.stringify(merged));
      writeWebSetup({ lastSyncMailMs: Date.now() });
      return { ok: true, mailUpdated: true, bootstrap: this.getBootstrapState() };
    } catch (e: any) {
      return { ok: false, error: e?.message, bootstrap: this.getBootstrapState() };
    }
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
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) =>
        n.configureMail(id, host, port, username, password)
      );
    }
    try {
      const isCurrent = captureWebScope(true);
      const res = await postJsonApi<any>('/api/mail', {
        action: 'connect',
        host,
        port,
        username,
        password
      }, isCurrent);
      if (!isCurrent()) return { ok: false };
      if (!res?.ok) {
        return { ok: false, error: res?.error || 'Connexion IMAP refusée.' };
      }
      const previous = readWebMailCfg();
      advanceWebRevision(WEB_MAIL_REVISION);
      if (previous?.username !== username || previous.host !== host || previous.port !== port) {
        clearWebMailCache();
      }
      const fromAddress = username.includes('@') ? username : `${username}@etu.univ-lyon1.fr`;
      safeLsSet(
        DEV_KEYS.MAIL_CFG,
        JSON.stringify({ enabled: true, host, port, username, fromAddress, uidValidity: res.uidValidity })
      );
      safeLsSet(DEV_KEYS.MAILS_JSON, JSON.stringify(Array.isArray(res.messages) ? res.messages : []));
      writeWebSetup({ lastSyncMailMs: Date.now() });
      return { ok: true, bootstrap: this.getBootstrapState() };
    } catch (e: any) {
      return { ok: false, error: e?.message || 'Impossible de joindre le serveur mail.' };
    }
  },

  async disconnectMail(): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.disconnectMail(id));
    }
    const isCurrent = captureWebScope(true);
    const response = await postJsonApi('/api/mail', { action: 'disconnect' }, isCurrent).catch(() => null);
    if (!isCurrent()) return { ok: false };
    if (!response?.ok) return { ok: false, error: response?.error || 'Déconnexion indisponible.' };
    if (typeof localStorage !== 'undefined') {
      advanceWebRevision(WEB_MAIL_REVISION);
      localStorage.removeItem(DEV_KEYS.MAIL_CFG);
      clearWebMailCache();
    }
    return { ok: true, bootstrap: this.getBootstrapState() };
  },

  async sendMail(
    to: string,
    subject: string,
    body: string,
    fromAddress = ''
  ): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) =>
        n.sendMail(id, to, subject, body, fromAddress)
      );
    }
    const cfg = readWebMailCfg();
    if (!cfg) {
      return { ok: false, error: 'Messagerie non configurée.' };
    }
    try {
      const isCurrent = captureWebScope(true);
      const res = await postJsonApi<any>('/api/mail', {
        action: 'send',
        to,
        subject,
        body,
        fromAddress: fromAddress || cfg.fromAddress
      }, isCurrent);
      if (!isCurrent()) return { ok: false };
      if (!res?.ok) {
        return { ok: false, error: res?.error || "Impossible d'envoyer le message." };
      }
      const ls = typeof localStorage !== 'undefined' ? localStorage : null;
      let existingSent: any[] = [];
      try {
        existingSent = JSON.parse(ls?.getItem(DEV_KEYS.SENT_MAILS_JSON) || '[]');
      } catch {
        existingSent = [];
      }
      const sentItem = {
        uid: Date.now(),
        subject: subject || '(Sans objet)',
        from: res.fromAddress || fromAddress || cfg.fromAddress || cfg.username,
        to,
        dateIso: new Date().toISOString(),
        seen: true,
        snippet: body.replace(/\s+/g, ' ').trim().slice(0, 160),
        body
      };
      const mergedSent = [sentItem, ...existingSent].slice(0, 100);
      const sentMailsJson = JSON.stringify(mergedSent);
      safeLsSet(DEV_KEYS.SENT_MAILS_JSON, sentMailsJson);
      return { ok: true, fromAddress: res.fromAddress, sentMailsJson };
    } catch (e: any) {
      return { ok: false, error: e?.message || "Erreur lors de l'envoi du message." };
    }
  },

  async fetchSentMails(): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.fetchSentMails(id));
    }
    const cfg = readWebMailCfg();
    if (!cfg) return { ok: true, sentMailsJson: '[]' };
    try {
      const isCurrent = captureWebScope(true);
      const res = await postJsonApi<any>('/api/mail', {
        action: 'sent',
      }, isCurrent);
      if (!isCurrent()) return { ok: false };
      if (!res?.ok) {
        return {
          ok: false,
          sentMailsJson: localStorage.getItem(DEV_KEYS.SENT_MAILS_JSON) || '[]',
          error: res?.error
        };
      }
      const sentMailsJson = JSON.stringify(Array.isArray(res.messages) ? res.messages : []);
      localStorage.setItem(DEV_KEYS.SENT_MAILS_JSON, sentMailsJson);
      return { ok: true, sentMailsJson };
    } catch (e: any) {
      return { ok: false, sentMailsJson: '[]', error: e?.message };
    }
  },

  async fetchOlderMails(oldestUid: number): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>(
        (n, id) => n.fetchOlderMails(id, oldestUid),
        45000
      );
    }
    const cfg = readWebMailCfg();
    if (!cfg) return { ok: true, mailsJson: '[]', hasMore: false };
    try {
      const isCurrent = captureWebScope(true);
      const res = await postJsonApi<any>('/api/mail', {
        action: 'older',
        oldestUid
      }, isCurrent);
      if (!isCurrent()) return { ok: false };
      if (!res?.ok) {
        return { ok: false, hasMore: true, error: res?.error };
      }
      const ls = typeof localStorage !== 'undefined' ? localStorage : null;
      let existing: any[] = [];
      try {
        existing = JSON.parse(ls?.getItem(DEV_KEYS.MAILS_JSON) || '[]');
      } catch {
        existing = [];
      }
      const byUid = new Map<number, any>();
      for (const m of existing) if (m?.uid) byUid.set(Number(m.uid), m);
      for (const m of Array.isArray(res.messages) ? res.messages : []) {
        if (m?.uid && !byUid.has(Number(m.uid))) byUid.set(Number(m.uid), m);
      }
      const merged = [...byUid.values()].sort((a, b) => Number(b.uid) - Number(a.uid));
      const mailsJson = JSON.stringify(merged);
      safeLsSet(DEV_KEYS.MAILS_JSON, mailsJson);
      return { ok: true, mailsJson, hasMore: Boolean(res.hasMore) };
    } catch (e: any) {
      return { ok: false, hasMore: true, error: e?.message };
    }
  },

  markMailsAsRead(uids: number[]): void {
    if (uids.length === 0) return;
    const native = getNative();
    if (native && typeof native.markMailsAsRead === 'function') {
      try {
        native.markMailsAsRead(JSON.stringify(uids));
      } catch {
        // Non-blocking
      }
      return;
    }
    const ls = typeof localStorage !== 'undefined' ? localStorage : null;
    try {
      const uidSet = new Set(uids);
      const existing = JSON.parse(ls?.getItem(DEV_KEYS.MAILS_JSON) || '[]');
      if (Array.isArray(existing)) {
        const updated = existing.map((m: any) =>
          uidSet.has(Number(m.uid)) ? { ...m, seen: true } : m
        );
        safeLsSet(DEV_KEYS.MAILS_JSON, JSON.stringify(updated));
      }
    } catch {
      // ignore
    }
    const cfg = readWebMailCfg();
    if (cfg) {
      postJsonApi('/api/mail', {
        action: 'mark_read',
        uids
      }, captureWebScope(true)).catch(() => {});
    }
  },

  async fetchTeacherSchedule(
    teacherName: string,
    explicitResourceId = ''
  ): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>(
        (n, id) => n.fetchTeacherSchedule(id, teacherName, explicitResourceId),
        35000
      );
    }
    try {
      const setup = readWebSetup();
      const isCurrent = captureWebScope(true);
      const res = await postJsonApi<any>('/api/lyon1', {
        action: 'teacher_schedule',
        teacherName,
        projectId: setup.projectId || '1',
        resourceId: explicitResourceId || null
      }, isCurrent);
      if (!isCurrent()) return { ok: false };
      return {
        ok: Boolean(res?.ok && res?.icsContent),
        source: res?.source === 'ade' ? 'ade' : 'local',
        resourceId: res?.resourceId || undefined,
        projectId: res?.projectId || undefined,
        icsContent: res?.icsContent || undefined,
        hint: res?.hint || undefined
      };
    } catch (e: any) {
      return {
        ok: false,
        source: 'local',
        hint: e?.message || 'Recherche ADE enseignant indisponible.'
      };
    }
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
    if (triggerIosWebHaptic()) return;
    if (typeof navigator !== 'undefined' && 'vibrate' in navigator) {
      try {
        navigator.vibrate(kind === 'medium' ? 18 : kind === 'selection' ? 8 : 11);
      } catch {
        // Ignore on unsupported devices
      }
    }
  },

  updateSyncSettings(intervalMinutes: number, quietHoursEnabled: boolean): void {
    getNative()?.updateSyncSettings(intervalMinutes, quietHoursEnabled);
  },

  async sendTestNotification(): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.sendTestNotification(id), 15000);
    }
    if (typeof Notification === 'undefined') {
      return {
        ok: false,
        error: 'Sur iPhone, ajoute Douapp à l’écran d’accueil pour activer les notifications Web.'
      };
    }
    try {
      const perm =
        Notification.permission === 'granted'
          ? 'granted'
          : await Notification.requestPermission();
      if (perm !== 'granted') {
        return { ok: false, error: 'Permission notifications refusée dans le navigateur.' };
      }
      new Notification('Notifications Douapp actives', {
        body: 'Tu recevras tes alertes Douapp directement sur cet appareil.',
        icon: '/icon-192.png'
      });
      return { ok: true, notificationsGranted: true };
    } catch {
      return { ok: false, error: 'Notifications Web non prises en charge dans ce mode.' };
    }
  },

  async logoutAll(): Promise<NativeActionResult> {
    if (getNative()) {
      return callNativeAsync<NativeActionResult>((n, id) => n.logoutAll(id));
    }
    const response = await postJsonApi('/api/lyon1', { action: 'logout' }, () => true).catch(() => null);
    if (!response?.ok) return { ok: false, error: response?.error || 'Déconnexion indisponible.' };
    if (typeof localStorage !== 'undefined') {
      advanceWebRevision(WEB_SESSION_REVISION);
      Object.values(DEV_KEYS).forEach((k) => localStorage.removeItem(k));
      for (const key of MAIL_METADATA_KEYS) {
        localStorage.removeItem(key);
      }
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
