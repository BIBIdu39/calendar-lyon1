import type {
  CourseEvent,
  Preferences,
  CourseType,
  CustomEventRecord,
  HomeworkItem,
  Lyon1Profile,
  AdeCandidate,
  TeacherScheduleResult,
  TeacherGradientId
} from './types';
import { parseICS } from './parser';
import { nativeBridge, type NativeBootstrapState } from './native-bridge';
import { notesStore } from './notes/notesStore.svelte';
import { mailStore } from './mail/mailStore.svelte';

export const TEACHER_GRADIENTS: Record<
  TeacherGradientId,
  { name: string; preview: string; cssLight: string; cssDark: string }
> = {
  blue: {
    name: 'Bleu Océan',
    preview: 'linear-gradient(135deg, #2563eb, #38bdf8)',
    cssLight: 'linear-gradient(160deg, #dbeafe 0%, #eff6ff 42%, #e0f2fe 100%)',
    cssDark: 'linear-gradient(160deg, #0c1f4a 0%, #0b1426 48%, #081829 100%)'
  },
  indigo: {
    name: 'Violet Aurore',
    preview: 'linear-gradient(135deg, #6366f1, #a855f7)',
    cssLight: 'linear-gradient(160deg, #e0e7ff 0%, #f5f3ff 48%, #fae8ff 100%)',
    cssDark: 'linear-gradient(160deg, #1e1646 0%, #14102a 50%, #241033 100%)'
  },
  emerald: {
    name: 'Émeraude',
    preview: 'linear-gradient(135deg, #059669, #34d399)',
    cssLight: 'linear-gradient(160deg, #d1fae5 0%, #ecfdf5 45%, #ccfbf1 100%)',
    cssDark: 'linear-gradient(160deg, #072c22 0%, #091c18 50%, #072629 100%)'
  },
  sunset: {
    name: 'Corail',
    preview: 'linear-gradient(135deg, #f43f5e, #fb923c)',
    cssLight: 'linear-gradient(160deg, #ffe4e6 0%, #fff1f2 45%, #ffedd5 100%)',
    cssDark: 'linear-gradient(160deg, #3b101d 0%, #1e0f17 50%, #33190c 100%)'
  },
  slate: {
    name: 'Ardoise',
    preview: 'linear-gradient(135deg, #334155, #64748b)',
    cssLight: 'linear-gradient(160deg, #e2e8f0 0%, #f1f5f9 50%, #e2e8f0 100%)',
    cssDark: 'linear-gradient(160deg, #182030 0%, #0f141e 50%, #171d29 100%)'
  }
};

const defaultLyon1: Lyon1Profile = {
  connected: false,
  authMode: 'none',
  formation: 'IUT Lyon 1',
  detectedGroups: []
};

const defaultPreferences: Preferences = {
  theme: 'light',
  teacherGradient: 'blue',
  density: 'comfortable',
  startHour: 8,
  endHour: 20,
  colors: {},
  notes: {},
  customEvents: [],
  homeworks: [],
  teacherIds: {},
  lyon1: { ...defaultLyon1 },
  lastSync: undefined
};

export const TYPE_STYLES: Record<CourseType, { label: string; short: string; accent: string }> = {
  CM: { label: 'Cours Magistral', short: 'CM', accent: '#6366f1' },
  TD: { label: 'Travaux Dirigés', short: 'TD', accent: '#8b5cf6' },
  TP: { label: 'Travaux Pratiques', short: 'TP', accent: '#10b981' },
  EXAM: { label: 'Examen / DS', short: 'DS', accent: '#f43f5e' },
  PROJECT: { label: 'SAÉ / Projet', short: 'SAÉ', accent: '#f59e0b' },
  PERSO: { label: 'Personnel', short: 'Perso', accent: '#ec4899' },
  OTHER: { label: 'Autre', short: 'Cours', accent: '#0ea5e9' }
};

export interface SubjectTheme {
  bg: string;
  bgSolid: string;
  border: string;
  accent: string;
  badgeBg: string;
  badgeText: string;
}

export const MODERN_PALETTES = [
  '#6366f1', '#10b981', '#8b5cf6', '#0ea5e9',
  '#f59e0b', '#f43f5e', '#ec4899', '#14b8a6',
  '#3b82f6', '#ea580c', '#a855f7', '#059669'
];

export function getSubjectColor(title: string, customColor?: string): string {
  if (customColor) return customColor;
  let hash = 0;
  for (let i = 0; i < title.length; i++) {
    hash = title.charCodeAt(i) + ((hash << 5) - hash);
  }
  return MODERN_PALETTES[Math.abs(hash) % MODERN_PALETTES.length];
}

export function getEventTheme(title: string, customColor?: string, type?: CourseType): SubjectTheme {
  const accent =
    customColor ||
    (type === 'EXAM' ? '#f43f5e' : type === 'PERSO' ? '#ec4899' : getSubjectColor(title));

  let hex = accent.replace('#', '');
  if (hex.length === 3) hex = hex.split('').map((c) => c + c).join('');
  const r = parseInt(hex.substring(0, 2), 16) || 99;
  const g = parseInt(hex.substring(2, 4), 16) || 102;
  const b = parseInt(hex.substring(4, 6), 16) || 241;

  return {
    bg: `rgba(${r}, ${g}, ${b}, 0.14)`,
    bgSolid: `rgba(${r}, ${g}, ${b}, 0.90)`,
    border: `rgba(${r}, ${g}, ${b}, 0.42)`,
    accent,
    badgeBg: `rgba(${r}, ${g}, ${b}, 0.16)`,
    badgeText: accent
  };
}

export function computeOverlapLayout(events: CourseEvent[]): CourseEvent[] {
  if (!events || events.length === 0) return [];

  const dayGroups: Record<string, CourseEvent[]> = {};
  for (const e of events) {
    const key = new Date(e.start).toDateString();
    if (!dayGroups[key]) dayGroups[key] = [];
    dayGroups[key].push({ ...e });
  }

  const result: CourseEvent[] = [];

  for (const dayKey in dayGroups) {
    const dayEvents = dayGroups[dayKey].sort(
      (a, b) => new Date(a.start).getTime() - new Date(b.start).getTime()
    );

    const clusters: CourseEvent[][] = [];
    let currentCluster: CourseEvent[] = [];
    let clusterEnd = 0;

    for (const ev of dayEvents) {
      const evStart = new Date(ev.start).getTime();
      const evEnd = new Date(ev.end).getTime();

      if (currentCluster.length === 0) {
        currentCluster.push(ev);
        clusterEnd = evEnd;
      } else if (evStart < clusterEnd) {
        currentCluster.push(ev);
        clusterEnd = Math.max(clusterEnd, evEnd);
      } else {
        clusters.push(currentCluster);
        currentCluster = [ev];
        clusterEnd = evEnd;
      }
    }
    if (currentCluster.length > 0) clusters.push(currentCluster);

    for (const cluster of clusters) {
      const columns: CourseEvent[][] = [];
      for (const ev of cluster) {
        let placed = false;
        for (let colIdx = 0; colIdx < columns.length; colIdx++) {
          const lastInCol = columns[colIdx][columns[colIdx].length - 1];
          if (new Date(lastInCol.end).getTime() <= new Date(ev.start).getTime()) {
            columns[colIdx].push(ev);
            ev.colIndex = colIdx;
            placed = true;
            break;
          }
        }
        if (!placed) {
          ev.colIndex = columns.length;
          columns.push([ev]);
        }
      }

      const totalCols = columns.length;
      for (const ev of cluster) {
        ev.totalCols = totalCols;
        result.push(ev);
      }
    }
  }

  return result.sort((a, b) => new Date(a.start).getTime() - new Date(b.start).getTime());
}

function customRecordToCourseEvent(rec: CustomEventRecord): CourseEvent {
  return {
    id: rec.id,
    rawTitle: rec.title,
    title: rec.title,
    type: rec.type || 'PERSO',
    start: new Date(rec.start),
    end: new Date(rec.end),
    location: rec.location || 'Personnel',
    room: rec.location || 'Personnel',
    teacher: 'Ajout personnel',
    description: rec.notes || '',
    notes: rec.notes || '',
    color: rec.color || TYPE_STYLES[rec.type || 'PERSO']?.accent || '#ec4899',
    isCustom: true
  };
}

export function extractGroupsFromEvents(events: CourseEvent[]): string[] {
  const counts = new Map<string, number>();
  for (const ev of events) {
    const matches = (ev.description || '').match(/\b(G\d+S\d+[A-Z]?|BUT\d+\s*[A-Z]+)\b/g);
    if (matches) {
      for (const m of matches) {
        counts.set(m, (counts.get(m) || 0) + 1);
      }
    }
  }
  return [...counts.entries()]
    .sort((a, b) => b[1] - a[1])
    .map(([g]) => g)
    .slice(0, 8);
}

function formatSyncTimestamp(ms: number): string | undefined {
  if (!ms || ms <= 0) return undefined;
  return new Date(ms).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
}

function mergePreferences(parsed: Partial<Preferences>): Preferences {
  const theme: 'dark' | 'light' =
    parsed.theme === 'dark' ? 'dark' : parsed.theme === 'light' ? 'light' : 'light';
  const teacherGradient: TeacherGradientId =
    parsed.teacherGradient && parsed.teacherGradient in TEACHER_GRADIENTS
      ? parsed.teacherGradient
      : 'blue';

  return {
    ...defaultPreferences,
    ...parsed,
    theme,
    teacherGradient,
    colors: parsed.colors || {},
    notes: parsed.notes || {},
    customEvents: Array.isArray(parsed.customEvents) ? parsed.customEvents : [],
    homeworks: Array.isArray(parsed.homeworks) ? parsed.homeworks : [],
    teacherIds: parsed.teacherIds || {},
    lyon1: { ...defaultLyon1, ...(parsed.lyon1 || {}) }
  };
}

const PARSED_ICS_CACHE_KEY = 'douapp_parsed_ics_cache_v1';

function hashIcsContent(raw: string): string {
  let h1 = 0x811c9dc5;
  let h2 = 0x01000193;
  for (let i = 0; i < raw.length; i++) {
    const c = raw.charCodeAt(i);
    h1 = Math.imul(h1 ^ c, 0x01000193);
    h2 = Math.imul(h2 ^ (c + i), 0x85ebca6b);
  }
  return `${raw.length}:${h1 >>> 0}:${h2 >>> 0}`;
}

function readParsedIcsCache(sig: string): CourseEvent[] | null {
  if (typeof localStorage === 'undefined') return null;
  try {
    const raw = localStorage.getItem(PARSED_ICS_CACHE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as { sig?: string; events?: any[] };
    if (parsed?.sig !== sig || !Array.isArray(parsed.events) || parsed.events.length === 0) {
      return null;
    }
    return parsed.events.map((ev) => ({
      ...ev,
      start: new Date(ev.start),
      end: new Date(ev.end)
    }));
  } catch {
    return null;
  }
}

function writeParsedIcsCache(sig: string, events: CourseEvent[]) {
  if (typeof localStorage === 'undefined') return;
  try {
    const compact = events.map((ev) => ({
      ...ev,
      start: ev.start instanceof Date ? ev.start.getTime() : new Date(ev.start).getTime(),
      end: ev.end instanceof Date ? ev.end.getTime() : new Date(ev.end).getTime()
    }));
    localStorage.setItem(PARSED_ICS_CACHE_KEY, JSON.stringify({ sig, events: compact }));
  } catch {
    // Ignore storage quota errors
  }
}

function clearParsedIcsCache() {
  if (typeof localStorage === 'undefined') return;
  try {
    localStorage.removeItem(PARSED_ICS_CACHE_KEY);
  } catch {
    // Ignore
  }
}

export function createCalendarStore() {
  let preferences = $state<Preferences>({ ...defaultPreferences, lyon1: { ...defaultLyon1 } });
  let icsEvents = $state<CourseEvent[]>([]);
  let lastParsedAdeIcsSig = '';
  let hydrated = $state(false);
  let secondaryHydrated = $state(false);
  let bootstrapGeneration = 0;
  let loading = $state(false);
  let autoSyncing = $state(false);
  let error = $state<string | null>(null);
  let adeExpired = $state(false);
  let hasAdeSource = $state(false);
  let lastAdeDiagnostic = $state('');
  let adeCandidates = $state<AdeCandidate[]>([]);
  let adeSelectedResourceId = $state('');
  let lastSyncMs = $state(0);
  let appVersion = $state('2.2.0');
  let notificationsGranted = $state(true);
  let syncIntervalMinutes = $state(15);
  let quietHoursEnabled = $state(false);
  let selectedEvent = $state<CourseEvent | null>(null);

  let events = $derived.by(() => {
    const customList = (preferences.customEvents || []).map(customRecordToCourseEvent);
    return computeOverlapLayout([...icsEvents, ...customList]);
  });

  function applyBootstrap(
    boot: NativeBootstrapState,
    scope: 'all' | 'ade' | 'startup' | 'secondary' = 'all'
  ) {
    if (scope === 'secondary') {
      notesStore.hydrateFromBootstrap(boot);
      mailStore.hydrateFromBootstrap(boot);
      secondaryHydrated = true;
      return;
    }

    appVersion = boot.appVersion || '2.2.0';
    if (typeof boot.notificationsGranted === 'boolean') {
      notificationsGranted = boot.notificationsGranted;
    }
    if (typeof boot.syncIntervalMinutes === 'number' && boot.syncIntervalMinutes >= 15) {
      syncIntervalMinutes = boot.syncIntervalMinutes;
    }
    if (typeof boot.quietHoursEnabled === 'boolean') {
      quietHoursEnabled = boot.quietHoursEnabled;
    }
    adeExpired = Boolean(boot.adeExpired);
    hasAdeSource = Boolean(boot.hasAdeUrl || boot.adeIcs);
    lastAdeDiagnostic = boot.lastAdeDiagnostic || '';
    adeSelectedResourceId = boot.adeSelectedResourceId || '';
    try {
      const parsedCands = boot.adeCandidatesJson ? JSON.parse(boot.adeCandidatesJson) : [];
      adeCandidates = Array.isArray(parsedCands) ? (parsedCands as AdeCandidate[]) : [];
    } catch {
      adeCandidates = [];
    }
    lastSyncMs = Math.max(
      boot.lastSyncAdeMs || 0,
      boot.lastSyncTomussMs || 0,
      boot.lastSyncMailMs || 0
    );

    const includeUiPrefs = scope === 'all' || scope === 'startup';
    let parsedUi: Partial<Preferences> = {};
    if (includeUiPrefs) {
      try {
        if (boot.uiPrefsJson) {
          parsedUi = JSON.parse(boot.uiPrefsJson) as Partial<Preferences>;
        }
      } catch {
        parsedUi = {};
      }
    }

    const merged = includeUiPrefs
      ? mergePreferences(parsedUi)
      : { ...preferences, lyon1: { ...preferences.lyon1 } };
    if (boot.adeIcs && boot.adeIcs.toUpperCase().includes('BEGIN:VCALENDAR')) {
      const icsSig = hashIcsContent(boot.adeIcs);
      if (icsSig !== lastParsedAdeIcsSig) {
        const cached = readParsedIcsCache(icsSig);
        const parsed = cached ?? parseICS(boot.adeIcs);
        if (parsed.length > 0) {
          if (!cached) writeParsedIcsCache(icsSig, parsed);
          icsEvents = parsed;
          lastParsedAdeIcsSig = icsSig;
          const inferredGroups = extractGroupsFromEvents(parsed);
          if (!merged.lyon1.group && inferredGroups.length > 0) {
            merged.lyon1.group = inferredGroups[0];
          }
          if (inferredGroups.length > 0) {
            merged.lyon1.detectedGroups = [
              ...new Set([...(merged.lyon1.detectedGroups || []), ...inferredGroups])
            ];
          }
        }
      }
    } else if (!boot.setupComplete) {
      icsEvents = [];
      lastParsedAdeIcsSig = '';
      clearParsedIcsCache();
    }

    merged.lyon1 = {
      ...merged.lyon1,
      connected: boot.setupComplete,
      authMode: boot.authMode || (boot.setupComplete ? 'manual' : 'none'),
      formation: boot.studentFormation || merged.lyon1.formation,
      group: boot.studentGroup || merged.lyon1.group || undefined,
      detectedGroups: boot.studentGroup
        ? [...new Set([boot.studentGroup, ...(merged.lyon1.detectedGroups || [])])]
        : merged.lyon1.detectedGroups
    };

    const ts = formatSyncTimestamp(lastSyncMs);
    if (ts) merged.lastSync = ts;

    preferences = merged;
    if (scope === 'all') {
      notesStore.hydrateFromBootstrap(boot);
      mailStore.hydrateFromBootstrap(boot);
      secondaryHydrated = true;
    }
  }

  async function savePreferences() {
    nativeBridge.saveUiPrefs(preferences);
  }

  async function loadPreferences() {
    const gen = bootstrapGeneration;
    let secondaryBootPromise: Promise<NativeBootstrapState | null> | null = null;
    try {
      if (nativeBridge.isAndroid()) {
        const startupBoot = await nativeBridge.loadBootstrapState('startup');
        if (gen !== bootstrapGeneration) return;
        applyBootstrap(startupBoot, 'startup');
        secondaryBootPromise = nativeBridge.loadBootstrapState('secondary').catch(() => null);
      } else {
        const fullBoot = await nativeBridge.loadBootstrapState('all');
        if (gen !== bootstrapGeneration) return;
        applyBootstrap(fullBoot, 'startup');
        secondaryBootPromise = Promise.resolve(fullBoot);
      }
    } finally {
      hydrated = true;
    }

    if (secondaryBootPromise) {
      const runSecondary = () => {
        void secondaryBootPromise!
          .then((secBoot) => {
            if (gen !== bootstrapGeneration) return;
            if (secBoot) {
              applyBootstrap(secBoot, 'secondary');
            } else {
              secondaryHydrated = true;
            }
          })
          .catch(() => {
            if (gen === bootstrapGeneration) secondaryHydrated = true;
          });
      };
      if (typeof requestAnimationFrame === 'function') {
        requestAnimationFrame(() => setTimeout(runSecondary, 0));
      } else {
        setTimeout(runSecondary, 0);
      }
    } else {
      secondaryHydrated = true;
    }
  }

  async function syncEvents(manual = true) {
    if (manual) {
      loading = true;
    } else {
      autoSyncing = true;
    }
    error = null;
    try {
      const res = await nativeBridge.syncService('ade');
      if (res.bootstrap) {
        applyBootstrap(res.bootstrap, 'ade');
        await savePreferences();
      }
      if (res.error) error = res.error;
    } catch (err: any) {
      error = err?.message || 'Échec de synchronisation avec Lyon 1.';
    } finally {
      if (manual) {
        loading = false;
      } else {
        autoSyncing = false;
      }
    }
  }

  async function setupViaDisposableCas(enableMail = true): Promise<{
    ok: boolean;
    error?: string;
    hasAde?: boolean;
    adeEventsCount?: number;
    adeDiagnostic?: string;
    detectedGroup?: string;
    detectedFormation?: string;
    hasTomussRss?: boolean;
    hasTomussSnapshot?: boolean;
    mailConnected?: boolean;
    mailError?: string;
  }> {
    error = null;
    bootstrapGeneration += 1;
    try {
      const res = await nativeBridge.startCasSetup(enableMail);
      if (res.bootstrap) {
        applyBootstrap(res.bootstrap);
        await savePreferences();
      }
      return {
        ok: Boolean(res.ok),
        error: res.error,
        hasAde: res.hasAde,
        adeEventsCount: res.adeEventsCount,
        adeDiagnostic: res.adeDiagnostic,
        detectedGroup: res.detectedGroup,
        detectedFormation: res.detectedFormation,
        hasTomussRss: res.hasTomussRss,
        hasTomussSnapshot: res.hasTomussSnapshot,
        mailConnected: res.mailConnected,
        mailError: res.mailError
      };
    } catch (e: any) {
      return {
        ok: false,
        error: e?.message || 'Erreur lors de la configuration CAS.'
      };
    }
  }

  async function setupViaWebCas(
    username: string,
    password: string,
    enableMail = true
  ): Promise<{
    ok: boolean;
    error?: string;
    hasAde?: boolean;
    adeEventsCount?: number;
    adeDiagnostic?: string;
    detectedGroup?: string;
    detectedFormation?: string;
    hasTomussRss?: boolean;
    hasTomussSnapshot?: boolean;
    mailConnected?: boolean;
    mailError?: string;
  }> {
    error = null;
    bootstrapGeneration += 1;
    try {
      const res = await nativeBridge.loginWebCas(username, password, enableMail);
      if (res.bootstrap) {
        applyBootstrap(res.bootstrap);
        await savePreferences();
      }
      return {
        ok: Boolean(res.ok),
        error: res.error,
        hasAde: res.hasAde,
        adeEventsCount: res.adeEventsCount,
        adeDiagnostic: res.adeDiagnostic,
        detectedGroup: res.detectedGroup,
        detectedFormation: res.detectedFormation,
        hasTomussRss: res.hasTomussRss,
        hasTomussSnapshot: res.hasTomussSnapshot,
        mailConnected: res.mailConnected,
        mailError: res.mailError
      };
    } catch (e: any) {
      return {
        ok: false,
        error: e?.message || 'Erreur lors de la connexion CAS.'
      };
    }
  }

  async function setupManualLinks(
    adeUrl: string,
    tomussRssUrl: string
  ): Promise<{ ok: boolean; error?: string }> {
    error = null;
    loading = true;
    bootstrapGeneration += 1;
    try {
      const res = await nativeBridge.saveManualConfig(adeUrl, tomussRssUrl);
      if (res.bootstrap) {
        applyBootstrap(res.bootstrap);
        await savePreferences();
      }
      if (!res.ok) {
        return { ok: false, error: res.error || 'Impossible de valider ces liens.' };
      }
      return { ok: true };
    } catch (e: any) {
      return { ok: false, error: e?.message || 'Erreur lors de la configuration.' };
    } finally {
      loading = false;
    }
  }

  async function logoutAll() {
    bootstrapGeneration += 1;
    const res = await nativeBridge.logoutAll();
    if (!res.ok) {
      error = res.error || 'Impossible de supprimer les données locales.';
      return;
    }
    icsEvents = [];
    lastParsedAdeIcsSig = '';
    clearParsedIcsCache();
    adeExpired = false;
    hasAdeSource = false;
    adeCandidates = [];
    adeSelectedResourceId = '';
    lastSyncMs = 0;
    error = null;
    preferences = {
      ...defaultPreferences,
      theme: preferences.theme,
      lyon1: { ...defaultLyon1, connected: false, authMode: 'none' }
    };
    notesStore.clearAllLocal();
    mailStore.clearAllLocal();
  }

  async function setStudentGroup(group: string) {
    preferences.lyon1 = { ...preferences.lyon1, group };
    await savePreferences();
  }

  async function selectAdeCandidate(cand: AdeCandidate): Promise<boolean> {
    loading = true;
    error = null;
    try {
      const res = await nativeBridge.selectAdeCandidate(cand.resourceId, cand.projectId, cand.name);
      if (res.bootstrap) {
        applyBootstrap(res.bootstrap, 'ade');
        await savePreferences();
      }
      if (!res.ok) {
        error = res.error || 'Impossible de charger ce groupe ADE.';
        return false;
      }
      return true;
    } catch (e: any) {
      error = e?.message || 'Impossible de changer de groupe ADE.';
      return false;
    } finally {
      loading = false;
    }
  }

  async function getTeacherSchedule(
    teacherName: string,
    explicitResourceId?: string
  ): Promise<TeacherScheduleResult> {
    const cleanName = (teacherName || '').trim();
    const savedId = (explicitResourceId || preferences.teacherIds?.[cleanName] || '').trim();

    if (explicitResourceId && cleanName) {
      preferences.teacherIds = { ...(preferences.teacherIds || {}), [cleanName]: explicitResourceId.trim() };
      savePreferences();
    }

    let remoteHint: string | undefined;
    try {
      const res = await nativeBridge.fetchTeacherSchedule(cleanName, savedId);
      if (res.ok && res.icsContent && res.icsContent.toUpperCase().includes('BEGIN:VCALENDAR')) {
        const parsed = computeOverlapLayout(parseICS(res.icsContent));
        if (res.resourceId && cleanName) {
          preferences.teacherIds = { ...(preferences.teacherIds || {}), [cleanName]: res.resourceId };
          savePreferences();
        }
        return {
          source: 'ade',
          teacherName: cleanName,
          events: parsed,
          resourceId: res.resourceId || savedId || undefined,
          hint: parsed.length > 0
            ? 'Emploi du temps complet de cet enseignant sur ADE Lyon 1.'
            : 'Aucun cours trouvé sur ADE pour cet enseignant cette année.'
        };
      }
      if (res.hint) remoteHint = res.hint;
    } catch {
      // Fall back to local schedule matches
    }

    const needle = cleanName.toLowerCase();
    const localMatches = computeOverlapLayout(
      icsEvents.filter((e) => e.teacher && e.teacher.toLowerCase().includes(needle))
    );

    return {
      source: 'local',
      teacherName: cleanName,
      events: localMatches,
      resourceId: savedId || undefined,
      hint: remoteHint || 'Séances détectées dans ton emploi du temps local.'
    };
  }

  function updateSyncSettings(intervalMin: number, quietEnabled: boolean) {
    syncIntervalMinutes = Math.max(15, Math.min(120, Math.round(intervalMin)));
    quietHoursEnabled = quietEnabled;
    nativeBridge.updateSyncSettings(syncIntervalMinutes, quietHoursEnabled);
  }

  async function sendTestNotification(): Promise<{ ok: boolean; error?: string }> {
    const res = await nativeBridge.sendTestNotification();
    if (res.notificationsGranted) {
      notificationsGranted = true;
    }
    return { ok: Boolean(res.ok), error: res.error };
  }

  function importICSContent(rawICS: string): boolean {
    error = null;
    try {
      if (!rawICS || !rawICS.toUpperCase().includes('BEGIN:VCALENDAR')) {
        throw new Error('Le fichier fourni ne contient pas de données iCalendar (.ics) valides.');
      }
      const parsed = parseICS(rawICS);
      if (parsed.length === 0) {
        throw new Error('Aucun cours trouvé dans ce fichier iCalendar.');
      }
      icsEvents = parsed;
      const icsSig = hashIcsContent(rawICS);
      lastParsedAdeIcsSig = icsSig;
      writeParsedIcsCache(icsSig, parsed);
      hasAdeSource = true;
      const inferredGroups = extractGroupsFromEvents(parsed);
      if (inferredGroups.length > 0) {
        preferences.lyon1.group = inferredGroups[0];
        preferences.lyon1.detectedGroups = inferredGroups;
      }
      preferences.lyon1.connected = true;
      if (preferences.lyon1.authMode === 'none') {
        preferences.lyon1.authMode = 'manual';
      }
      preferences.lastSync = new Date().toLocaleTimeString('fr-FR', {
        hour: '2-digit',
        minute: '2-digit'
      });
      nativeBridge.saveLocalAdeIcs(rawICS);
      savePreferences();
      return true;
    } catch (e: any) {
      error = e?.message || 'Erreur lors de la lecture du fichier .ics';
      return false;
    }
  }

  function addCustomEvent(input: Omit<CustomEventRecord, 'id'>) {
    const record: CustomEventRecord = {
      ...input,
      id: `custom-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`
    };
    preferences.customEvents = [...(preferences.customEvents || []), record];
    savePreferences();
  }

  function deleteCustomEvent(id: string) {
    preferences.customEvents = (preferences.customEvents || []).filter((e) => e.id !== id);
    if (selectedEvent?.id === id) selectedEvent = null;
    savePreferences();
  }

  function addHomework(input: Omit<HomeworkItem, 'id' | 'done' | 'createdAt'>) {
    const item: HomeworkItem = {
      ...input,
      id: `hw-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      done: false,
      createdAt: Date.now()
    };
    preferences.homeworks = [...(preferences.homeworks || []), item];
    savePreferences();
  }

  function toggleHomework(id: string) {
    preferences.homeworks = (preferences.homeworks || []).map((hw) =>
      hw.id === id ? { ...hw, done: !hw.done } : hw
    );
    savePreferences();
  }

  function deleteHomework(id: string) {
    preferences.homeworks = (preferences.homeworks || []).filter((hw) => hw.id !== id);
    savePreferences();
  }

  function clearCompletedHomeworks() {
    preferences.homeworks = (preferences.homeworks || []).filter((hw) => !hw.done);
    savePreferences();
  }

  function setSubjectColor(subject: string, color: string) {
    preferences.colors[subject] = color;
    savePreferences();
  }

  function setEventNote(id: string, note: string) {
    preferences.notes[id] = note;
    savePreferences();
  }

  function setTheme(theme: Preferences['theme']) {
    preferences.theme = theme;
    savePreferences();
    if (typeof document !== 'undefined') {
      document.documentElement.setAttribute('data-theme', theme);
    }
  }

  function setTeacherGradient(gradient: TeacherGradientId) {
    preferences.teacherGradient = gradient;
    savePreferences();
  }

  return {
    get events() {
      return events;
    },
    get preferences() {
      return preferences;
    },
    get hydrated() {
      return hydrated;
    },
    get secondaryHydrated() {
      return secondaryHydrated;
    },
    get loading() {
      return loading;
    },
    get autoSyncing() {
      return autoSyncing;
    },
    get error() {
      return error;
    },
    set error(val: string | null) {
      error = val;
    },
    get adeExpired() {
      return adeExpired;
    },
    get hasAdeSource() {
      return hasAdeSource;
    },
    get lastAdeDiagnostic() {
      return lastAdeDiagnostic;
    },
    get adeCandidates() {
      return adeCandidates;
    },
    get adeSelectedResourceId() {
      return adeSelectedResourceId;
    },
    get lastSyncMs() {
      return lastSyncMs;
    },
    get appVersion() {
      return appVersion;
    },
    get notificationsGranted() {
      return notificationsGranted;
    },
    get syncIntervalMinutes() {
      return syncIntervalMinutes;
    },
    get quietHoursEnabled() {
      return quietHoursEnabled;
    },
    get selectedEvent() {
      return selectedEvent;
    },
    set selectedEvent(ev: CourseEvent | null) {
      selectedEvent = ev;
    },
    loadPreferences,
    savePreferences,
    syncEvents,
    setupViaDisposableCas,
    setupViaWebCas,
    setupManualLinks,
    logoutAll,
    setStudentGroup,
    selectAdeCandidate,
    getTeacherSchedule,
    updateSyncSettings,
    sendTestNotification,
    importICSContent,
    addCustomEvent,
    deleteCustomEvent,
    addHomework,
    toggleHomework,
    deleteHomework,
    clearCompletedHomeworks,
    setSubjectColor,
    setEventNote,
    setTheme,
    setTeacherGradient
  };
}

export const calendarStore = createCalendarStore();
