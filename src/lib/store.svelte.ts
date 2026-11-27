import type {
  CourseEvent,
  Preferences,
  CourseType,
  CustomEventRecord,
  Lyon1Profile,
  TeacherScheduleResult,
  TeacherGradientId
} from './types';
import { parseICS } from './parser';
import { isTauri, invoke } from '@tauri-apps/api/core';
import { DEFAULT_RAW_ICS } from './default-data';
import {
  saveSecureSession,
  loadSecureSession,
  saveVaultPreferences,
  loadVaultPreferences,
  saveVaultIcs,
  loadVaultIcs
} from './vault';

export const WORKING_LYON1_URL =
  'https://edt.univ-lyon1.fr/jsp/custom/modules/plannings/anonymous_cal.jsp?resources=47168,12102&projectId=1&calType=ical&firstDate=2026-08-18&lastDate=2027-08-01';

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

export function normalizeCalendarUrl(input?: string): string {
  let url = (input || '').trim().replace(/^["']|["']$/g, '').trim();
  if (!url) return WORKING_LYON1_URL;

  if (/^webcal:\/\//i.test(url)) {
    url = url.replace(/^webcal:\/\//i, 'https://');
  } else if (/^webcals:\/\//i.test(url)) {
    url = url.replace(/^webcals:\/\//i, 'https://');
  }

  if (
    url.includes('edt.univ-lyon1.fr') &&
    (url.includes('portal') || url.includes('encryptedUrl') || !url.includes('anonymous_cal.jsp'))
  ) {
    return WORKING_LYON1_URL;
  }

  return url;
}

const defaultLyon1: Lyon1Profile = {
  connected: false,
  authMode: 'cas',
  formation: 'Université Claude Bernard Lyon 1',
  detectedGroups: [],
  projectId: '1',
  resourceIds: []
};

const defaultPreferences: Preferences = {
  url: WORKING_LYON1_URL,
  theme: 'light', // App opens in Light (Porcelain White) by default
  teacherGradient: 'blue', // Teacher schedule defaults to Blue gradient
  density: 'comfortable',
  startHour: 8,
  endHour: 20,
  colors: {},
  notes: {},
  customEvents: [],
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
  '#6366f1',
  '#10b981',
  '#8b5cf6',
  '#0ea5e9',
  '#f59e0b',
  '#f43f5e',
  '#ec4899',
  '#14b8a6',
  '#3b82f6',
  '#ea580c',
  '#a855f7',
  '#059669'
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

// Strip raw CAS session cookies before storing preferences in localStorage (cookies go ONLY to AES-GCM IndexedDB vault!)
function stripSessionForPlainStorage(prefs: Preferences): Preferences {
  return {
    ...prefs,
    lyon1: {
      ...prefs.lyon1,
      session: undefined
    }
  };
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
    url: normalizeCalendarUrl(parsed.url || WORKING_LYON1_URL),
    colors: parsed.colors || {},
    notes: parsed.notes || {},
    customEvents: Array.isArray(parsed.customEvents) ? parsed.customEvents : [],
    teacherIds: parsed.teacherIds || {},
    lyon1: { ...defaultLyon1, ...(parsed.lyon1 || {}) }
  };
}

function getInitialPreferences(): Preferences {
  try {
    if (typeof localStorage !== 'undefined') {
      const localPrefs =
        localStorage.getItem('cal_preferences_v2') ||
        localStorage.getItem('cal_preferences') ||
        localStorage.getItem('preferences');
      if (localPrefs) {
        return mergePreferences(JSON.parse(localPrefs));
      }
    }
  } catch (e) {
    console.warn('Erreur lecture localStorage initial :', e);
  }
  return { ...defaultPreferences, lyon1: { ...defaultLyon1 } };
}

function getInitialIcsEvents(): CourseEvent[] {
  try {
    if (typeof localStorage !== 'undefined') {
      const localCache =
        localStorage.getItem('cal_events_cache') ||
        localStorage.getItem('calendar_cache') ||
        localStorage.getItem('cached_events');
      if (localCache && localCache.toUpperCase().includes('BEGIN:VCALENDAR')) {
        const parsed = parseICS(localCache);
        if (parsed.length > 0) return parsed;
      }
    }
  } catch (e) {
    console.warn('Erreur lecture cache initial :', e);
  }

  if (DEFAULT_RAW_ICS) {
    try {
      const parsed = parseICS(DEFAULT_RAW_ICS);
      if (parsed.length > 0) return parsed;
    } catch (e) {
      console.warn('Erreur parsing DEFAULT_RAW_ICS :', e);
    }
  }

  return [];
}

export function createCalendarStore() {
  let preferences = $state<Preferences>(getInitialPreferences());
  let icsEvents = $state<CourseEvent[]>(getInitialIcsEvents());
  let decryptedSession = $state<any>([]);
  let hydrated = $state(false);
  let loading = $state(false);
  let error = $state<string | null>(null);
  let searchQuery = $state('');
  let selectedEvent = $state<CourseEvent | null>(null);

  let events = $derived.by(() => {
    const customList = (preferences.customEvents || []).map(customRecordToCourseEvent);
    return computeOverlapLayout([...icsEvents, ...customList]);
  });

  async function savePreferences() {
    const safePrefs = stripSessionForPlainStorage(preferences);
    try {
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem('cal_preferences_v2', JSON.stringify(safePrefs));
        localStorage.setItem('cal_preferences', JSON.stringify(safePrefs));
      }
      // Redundant IndexedDB backup (survives online SW updates & cache refreshes)
      await saveVaultPreferences(safePrefs);
      await saveSecureSession(decryptedSession);

      if (isTauri()) {
        const { LazyStore } = await import('@tauri-apps/plugin-store');
        const tauriStore = new LazyStore('calendar_preferences.json');
        await tauriStore.set('preferences', safePrefs);
        await tauriStore.save();
      }
    } catch (e) {
      console.warn('Note sauvegarde préférences :', e);
    }
  }

  async function saveIcsCache(rawICS: string) {
    try {
      if (typeof localStorage !== 'undefined') {
        localStorage.setItem('cal_events_cache', rawICS);
      }
      await saveVaultIcs(rawICS);
      if (isTauri()) {
        const { LazyStore } = await import('@tauri-apps/plugin-store');
        const tauriStore = new LazyStore('calendar_preferences.json');
        await tauriStore.set('cached_events', rawICS);
        await tauriStore.save();
      }
    } catch (e) {
      console.warn('Note sauvegarde cache ICS :', e);
    }
  }

  async function loadPreferences() {
    try {
      // 1. Restore from IndexedDB Vault if localStorage was ever cleared by an OS/update cleanup
      const vaultPrefs = await loadVaultPreferences<Partial<Preferences>>();
      if (vaultPrefs) {
        // Never overwrite an already-connected state with an unconnected one
        if (!preferences.lyon1.connected && vaultPrefs.lyon1?.connected) {
          preferences = mergePreferences(vaultPrefs);
        } else if (
          (!preferences.customEvents || preferences.customEvents.length === 0) &&
          vaultPrefs.customEvents &&
          vaultPrefs.customEvents.length > 0
        ) {
          preferences = mergePreferences({ ...vaultPrefs, ...preferences, customEvents: vaultPrefs.customEvents });
        }
      }

      // 2. Decrypt stored CAS session from AES-GCM IndexedDB vault
      const restoredSession = await loadSecureSession();
      if (
        restoredSession &&
        ((Array.isArray(restoredSession) && restoredSession.length > 0) ||
          (!Array.isArray(restoredSession) && Object.keys(restoredSession).length > 0))
      ) {
        decryptedSession = restoredSession;
      }

      // 3. Restore ICS cache from vault if empty
      if (icsEvents.length === 0) {
        const vaultIcs = await loadVaultIcs();
        if (vaultIcs && vaultIcs.toUpperCase().includes('BEGIN:VCALENDAR')) {
          const parsed = parseICS(vaultIcs);
          if (parsed.length > 0) icsEvents = parsed;
        }
      }

      // 4. Tauri native store fallback
      if (isTauri()) {
        const { LazyStore } = await import('@tauri-apps/plugin-store');
        const tauriStore = new LazyStore('calendar_preferences.json');
        const loadedPrefs = await tauriStore.get<Partial<Preferences>>('preferences');
        if (loadedPrefs && loadedPrefs.lyon1?.connected && !preferences.lyon1.connected) {
          preferences = mergePreferences(loadedPrefs);
        }
        if (icsEvents.length === 0) {
          const cachedRaw = await tauriStore.get<string>('cached_events');
          if (cachedRaw && cachedRaw.toUpperCase().includes('BEGIN:VCALENDAR')) {
            const parsed = parseICS(cachedRaw);
            if (parsed.length > 0) icsEvents = parsed;
          }
        }
      }
    } catch (e) {
      console.warn('Note restauration préférences :', e);
    } finally {
      hydrated = true;
    }
  }

  async function fetchICSData(targetUrl: string): Promise<string> {
    const url = normalizeCalendarUrl(targetUrl);

    try {
      const authRes = await window.fetch('/api/lyon1', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          action: 'fetch_ics',
          url,
          session: decryptedSession
        })
      });
      if (authRes.ok) {
        const data = await authRes.json();
        if (data?.ok && data.icsContent && data.icsContent.toUpperCase().includes('BEGIN:VCALENDAR')) {
          return data.icsContent;
        }
      }
    } catch {}

    if (isTauri()) {
      try {
        const text = await invoke<string>('fetch_calendar', { url });
        if (text && text.toUpperCase().includes('BEGIN:VCALENDAR')) return text;
      } catch {}
      try {
        const { fetch: tauriFetch } = await import('@tauri-apps/plugin-http');
        const res = await tauriFetch(url);
        if (res.ok) {
          const text = await res.text();
          if (text.toUpperCase().includes('BEGIN:VCALENDAR')) return text;
        }
      } catch {}
    }

    for (const endpoint of [
      `/api/proxy?url=${encodeURIComponent(url)}`,
      `/api/proxy-calendar?url=${encodeURIComponent(url)}`
    ]) {
      try {
        const proxyRes = await window.fetch(endpoint);
        if (proxyRes.ok) {
          const text = await proxyRes.text();
          if (text && text.toUpperCase().includes('BEGIN:VCALENDAR')) return text;
        }
      } catch {}
    }

    try {
      const directRes = await window.fetch(url);
      if (directRes.ok) {
        const text = await directRes.text();
        if (text && text.toUpperCase().includes('BEGIN:VCALENDAR')) return text;
      }
    } catch {}

    if (icsEvents.length > 0) return '';

    throw new Error(
      "Impossible de joindre le serveur iCal de l'université. Vos cours enregistrés restent consultables."
    );
  }

  async function syncEvents() {
    const cleanUrl = normalizeCalendarUrl(preferences.url || '');
    loading = true;
    error = null;

    try {
      preferences.url = cleanUrl;
      const rawICS = await fetchICSData(cleanUrl);

      if (rawICS && rawICS.toUpperCase().includes('BEGIN:VCALENDAR')) {
        const parsed = parseICS(rawICS);
        if (parsed.length > 0) {
          icsEvents = parsed;
          const inferredGroups = extractGroupsFromEvents(parsed);
          if (!preferences.lyon1.group && inferredGroups.length > 0) {
            preferences.lyon1.group = inferredGroups[0];
          }
          if (inferredGroups.length > 0) {
            preferences.lyon1.detectedGroups = [
              ...new Set([...(preferences.lyon1.detectedGroups || []), ...inferredGroups])
            ];
          }
          preferences.lastSync = new Date().toLocaleTimeString('fr-FR', {
            hour: '2-digit',
            minute: '2-digit'
          });
          await saveIcsCache(rawICS);
          await savePreferences();
        }
      } else if (icsEvents.length > 0) {
        preferences.lastSync =
          new Date().toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' }) +
          ' (cache)';
        await savePreferences();
      } else {
        throw new Error("Le flux universitaire n'a pas renvoyé de calendrier valide.");
      }
    } catch (err: any) {
      error = err?.message || 'Échec de synchronisation avec le serveur Lyon 1';
    } finally {
      loading = false;
    }
  }

  async function loginWithLyon1(username: string, password: string): Promise<{
    ok: boolean;
    error?: string;
    user?: Lyon1Profile;
  }> {
    error = null;
    try {
      const res = await window.fetch('/api/lyon1', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ action: 'login', username, password })
      });

      const data = await res.json();
      if (!res.ok || !data?.ok) {
        return { ok: false, error: data?.error || 'Échec de la connexion au portail Lyon 1.' };
      }

      if (data.calendarUrl) {
        preferences.url = normalizeCalendarUrl(data.calendarUrl);
      }

      if (data.icsContent && data.icsContent.toUpperCase().includes('BEGIN:VCALENDAR')) {
        const parsed = parseICS(data.icsContent);
        if (parsed.length > 0) {
          icsEvents = parsed;
          await saveIcsCache(data.icsContent);
        }
      }

      const inferredGroups = extractGroupsFromEvents(icsEvents);
      const mergedGroups = [...new Set([...(data.user?.detectedGroups || []), ...inferredGroups])];

      decryptedSession = data.session || {};

      const profile: Lyon1Profile = {
        connected: true,
        authMode: 'cas',
        username: data.user?.username || username.trim(),
        displayName: data.user?.displayName || username.trim(),
        formation: data.user?.formation || 'Université Claude Bernard Lyon 1',
        group: data.user?.group || mergedGroups[0] || 'Groupe détecté',
        detectedGroups: mergedGroups,
        projectId: data.user?.projectId || '1',
        resourceIds: data.user?.resourceIds || [],
        connectedAt: new Date().toLocaleDateString('fr-FR', {
          day: '2-digit',
          month: 'short',
          hour: '2-digit',
          minute: '2-digit'
        })
      };

      preferences.lyon1 = profile;
      preferences.lastSync = new Date().toLocaleTimeString('fr-FR', {
        hour: '2-digit',
        minute: '2-digit'
      });
      await savePreferences();

      if (!data.icsContent) {
        await syncEvents();
      }

      return { ok: true, user: profile };
    } catch (err: any) {
      return {
        ok: false,
        error: err?.message || 'Impossible de contacter le portail CAS Lyon 1.'
      };
    }
  }

  async function connectManualOrDemo(mode: 'manual' | 'demo', customUrl?: string) {
    if (customUrl) {
      preferences.url = normalizeCalendarUrl(customUrl);
    }
    const inferredGroups = extractGroupsFromEvents(icsEvents);
    preferences.lyon1 = {
      connected: true,
      authMode: mode,
      displayName: mode === 'demo' ? 'Étudiant Lyon 1' : 'Connexion Lien ADE',
      formation: 'IUT Lyon 1 · BUT Informatique',
      group: inferredGroups[0] || 'G1S1B',
      detectedGroups: inferredGroups.length > 0 ? inferredGroups : ['G1S1B', 'G1S1A'],
      projectId: '1',
      connectedAt: new Date().toLocaleDateString('fr-FR', { day: '2-digit', month: 'short' })
    };
    await savePreferences();
    if (customUrl) {
      await syncEvents();
    }
  }

  async function logoutLyon1() {
    decryptedSession = {};
    preferences.lyon1 = { ...defaultLyon1, connected: false };
    await savePreferences();
  }

  async function setStudentGroup(group: string) {
    preferences.lyon1 = { ...preferences.lyon1, group };
    await savePreferences();
  }

  async function getTeacherSchedule(
    teacherName: string,
    explicitResourceId?: string
  ): Promise<TeacherScheduleResult> {
    const cleanName = (teacherName || '').trim();
    const savedResourceId = explicitResourceId || preferences.teacherIds[cleanName] || null;

    if (explicitResourceId && cleanName) {
      preferences.teacherIds[cleanName] = explicitResourceId.trim();
      await savePreferences();
    }

    let serverHint: string | null = null;

    try {
      const res = await window.fetch('/api/lyon1', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          action: 'teacher_schedule',
          teacherName: cleanName,
          session: decryptedSession,
          projectId: preferences.lyon1?.projectId || '1',
          resourceId: savedResourceId
        })
      });

      if (res.ok) {
        const data = await res.json();
        if (Array.isArray(data?.session) && data.session.length > 0) {
          decryptedSession = data.session;
          await saveSecureSession(decryptedSession);
        }
        if (data?.hint && typeof data.hint === 'string') {
          serverHint = data.hint;
        }
        if (data?.ok && data.source === 'ade' && data.icsContent) {
          const parsed = computeOverlapLayout(parseICS(data.icsContent));
          if (data.resourceId && cleanName) {
            preferences.teacherIds[cleanName] = data.resourceId;
            if (data.projectId) {
              preferences.lyon1 = { ...preferences.lyon1, projectId: String(data.projectId) };
            }
            await savePreferences();
          }
          return {
            source: 'ade',
            teacherName: cleanName,
            resourceId: data.resourceId,
            events: parsed
          };
        }
      }
    } catch {}

    const needle = cleanName.toLowerCase();
    const localMatches = computeOverlapLayout(
      icsEvents.filter((e) => e.teacher && e.teacher.toLowerCase().includes(needle))
    );

    return {
      source: 'local',
      teacherName: cleanName,
      resourceId: savedResourceId,
      events: localMatches,
      hint:
        serverHint ||
        (preferences.lyon1.authMode === 'cas'
          ? 'Affichage des séances détectées. Tu peux aussi associer l’ID ressource ADE de cet enseignant.'
          : 'Connecte-toi via le portail CAS Lyon 1 ou associe son ID ADE pour charger son planning complet.')
    };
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
      const inferredGroups = extractGroupsFromEvents(parsed);
      if (inferredGroups.length > 0) {
        preferences.lyon1.group = inferredGroups[0];
        preferences.lyon1.detectedGroups = inferredGroups;
      }
      preferences.lyon1.connected = true;
      preferences.lastSync =
        new Date().toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' }) +
        ' (import)';
      saveIcsCache(rawICS);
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

  function setUrl(url: string) {
    preferences.url = normalizeCalendarUrl(url);
    savePreferences();
    syncEvents();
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
    get loading() {
      return loading;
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
    set searchQuery(val: string) {
      searchQuery = val;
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
    loginWithLyon1,
    connectManualOrDemo,
    logoutLyon1,
    setStudentGroup,
    getTeacherSchedule,
    importICSContent,
    addCustomEvent,
    deleteCustomEvent,
    setUrl,
    setSubjectColor,
    setEventNote,
    setTheme,
    setTeacherGradient
  };
}

export const calendarStore = createCalendarStore();
