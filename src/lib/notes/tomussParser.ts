import type { Grade, Semester, UE } from './types.ts';

const EXPLICIT_GRADE_COLUMN_TYPES = new Set([
  'note', 'moy', 'cow', 'max', 'min', 'ue_grade', 'normalize',
  'somme', 'sum', 'bonus', 'malus', 'score', 'pts', 'points',
  'grade', 'eval', 'ratt', 'number', 'float', 'int'
]);

const NON_GRADE_COLUMN_TYPES = new Set([
  'login', 'mail', 'mega_mail', 'group', 'groupe', 'image', 'photo',
  'bool', 'boolean', 'checkbox', 'upload', 'file', 'date', 'url',
  'rang', 'rank', 'abst', 'absent', 'coef', 'ects', 'prst',
  'presence', 'présence', 'stage_code', 'enumeration', 'enum',
  'annotateur', 'annote', 'comment', 'commentaire', 'texte', 'text',
  'str', 'string', 'qcm', 'analyser', 'civilite', 'civilité',
  'repartiteur', 'répartiteur', 'personnes', 'inscription', 'validation'
]);

const ABSENCE_COLUMN_TYPES = new Set(['abst', 'absent', 'prst', 'presence', 'présence']);

const ABSENCE_TITLE_REGEX =
  /\b(absen[ct]e?s?|abs|abj|abi|assiduit[eé]|pr[eé]sence?s?|injustifi[eé]e?s?|justifi[eé]e?s?|retard?s?)\b/i;

const SPORT_OR_ABSENCE_UE_REGEX =
  /\b(suaps|sport|handball|football|basket|volley|badminton|tennis|natation|escalade|musculation|fitness|athl[eé]tisme|rugby|danse|boxe|judo|yoga|pilates|absen[ct]e?s?|assiduit[eé])\b/i;

const ADMIN_COLUMN_EXACT_REGEX =
  /^(nom|pr[eé]nom|surname|first[_\s-]?name|last[_\s-]?name|num[eé]ro\s*[eé]tudiant|etu|id_etu|ine|login|mail|email|courriel|groupe|group|groupe\s*td|groupe\s*tp|sous[-_\s]?groupe|demi[-_\s]?groupe|parcours|cursus|photo|image|statut|tiers[-_\s]?temps|am[eé]nagement|commentaire|remarque|observation|inscription|pr[eé]sence|appel|signature|contrat)$/i;

export class SessionExpiredError extends Error {
  constructor(message = 'Session Expired') {
    super(message);
    this.name = 'SessionExpiredError';
    Object.setPrototypeOf(this, SessionExpiredError.prototype);
  }
}

export function isTomussPlaceholderUe(ue: Pick<UE, 'id' | 'code' | 'name'>): boolean {
  const id = (ue.id || '').trim();
  const code = (ue.code || '').trim();
  const name = (ue.name || '').trim();
  return (
    id === '__UNMATCHED__' ||
    /^tomuss$/i.test(id) ||
    /^tomuss$/i.test(code) ||
    /^tomuss$/i.test(name)
  );
}

export function isAbsenceOrAttendanceUe(ue: UE): boolean {
  if (ue.hasAbsenceSection === true) return true;
  const code = (ue.code || '').trim();
  const name = (ue.name || '').trim();
  const isCoreButResource = /^[RS]\d\.\d{2}/i.test(code);
  const grades = ue.grades || [];
  const absenceGradesCount = grades.filter((g) => ABSENCE_TITLE_REGEX.test(g.title || '')).length;

  if (grades.length > 0 && absenceGradesCount === grades.length) return true;
  if (absenceGradesCount > 0 && !isCoreButResource) return true;
  if ((SPORT_OR_ABSENCE_UE_REGEX.test(name) || SPORT_OR_ABSENCE_UE_REGEX.test(code)) && !isCoreButResource) {
    return true;
  }
  return false;
}

export function cleanGradeTitle(rawTitle: string, ueCode?: string): string {
  let t = (rawTitle || '').trim();
  if (!t) return '';

  for (let pass = 0; pass < 3; pass++) {
    const before = t;

    // Strip leading [UE-...] or (UE-...)
    t = t.replace(/^[\[(]\s*UE[-_][^\])]+[\])]\s*[-–—:|/]*\s*/i, '');

    // Strip leading UE-<code...> followed by separator (: / | - with/without spaces) or whitespace
    const colonOrPipeMatch = t.match(/^UE[-_][A-Za-z0-9._-]+\s*[:|\/]\s*(.+)$/i);
    if (colonOrPipeMatch && colonOrPipeMatch[1].trim()) {
      t = colonOrPipeMatch[1].trim();
    } else {
      const dashOrSpaceMatch = t.match(/^UE[-_][^\s:|\/]+(?:\s+[-–—]\s+|\s*[-–—]\s+|\s+)(.+)$/i);
      if (dashOrSpaceMatch && dashOrSpaceMatch[1].trim()) {
        t = dashOrSpaceMatch[1].trim();
      }
    }

    // Strip known ueCode prefix if present at the start of the grade title
    if (ueCode && ueCode.trim().length >= 3) {
      const escaped = ueCode.trim().replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      const ueRe = new RegExp(`^(?:[\\[(])?${escaped}(?:[\\])])?\\s*[-–—:|\\/\\s]+(.+)$`, 'i');
      const m = t.match(ueRe);
      if (m && m[1].trim()) {
        t = m[1].trim();
      }
    }

    t = t.replace(/^[-–—:|\/]+\s*/, '').trim();
    if (t === before) break;
  }

  // Strip trailing ": 15.5/20" or "= 14/20" score suffixes
  t = t
    .replace(/\s*[:=]\s*-?\d+(?:[.,]\d+)?(?:\s*\/\s*\d+(?:[.,]\d+)?)?\s*$/, '')
    .trim();

  return t || rawTitle.trim();
}

export function compactGradeKey(title: string | undefined | null, ueCode?: string): string {
  const cleaned = cleanGradeTitle(title || '', ueCode);
  return cleaned
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '');
}

function isScoredGrade(g: Grade): boolean {
  return g.value !== 'En attente' && !isNaN(parseFloat(g.value)) && g.denominator > 0;
}

function parseDateMs(dateIso?: string): number {
  if (!dateIso) return 0;
  const ms = Date.parse(dateIso);
  return Number.isFinite(ms) ? ms : 0;
}

function mergeTwoGrades(existing: Grade, incoming: Grade, preferIncomingScore: boolean, ueCode?: string): Grade {
  const cleanExistingTitle = cleanGradeTitle(existing.title, ueCode);
  const cleanIncomingTitle = cleanGradeTitle(incoming.title, ueCode);
  const existingHadUePrefix = /^[\[(]?\s*UE[-_]/i.test(existing.title.trim());
  const incomingHadUePrefix = /^[\[(]?\s*UE[-_]/i.test(incoming.title.trim());

  let chosenTitle = cleanExistingTitle;
  if (existingHadUePrefix && !incomingHadUePrefix && cleanIncomingTitle) {
    chosenTitle = cleanIncomingTitle;
  } else if (!chosenTitle && cleanIncomingTitle) {
    chosenTitle = cleanIncomingTitle;
  }

  const existingScored = isScoredGrade(existing);
  const incomingScored = isScoredGrade(incoming);

  let useIncomingScore = false;
  if (incomingScored && !existingScored) {
    useIncomingScore = true;
  } else if (incomingScored && existingScored) {
    if (preferIncomingScore) {
      const existingMs = parseDateMs(existing.dateIso);
      const incomingMs = parseDateMs(incoming.dateIso);
      useIncomingScore = incomingMs === 0 || existingMs === 0 || incomingMs >= existingMs;
    } else {
      const existingMs = parseDateMs(existing.dateIso);
      const incomingMs = parseDateMs(incoming.dateIso);
      useIncomingScore = incomingMs > existingMs;
    }
  }

  const incomingHasBetterRank =
    incoming.rank > 0 &&
    (existing.rank <= 0 ||
      (preferIncomingScore &&
        (incoming.totalStudents >= existing.totalStudents || existing.totalStudents <= 0)) ||
      incoming.totalStudents > existing.totalStudents);
  const incomingHasBetterAvg =
    incoming.average > 0 && (existing.average <= 0 || preferIncomingScore);

  const chosenRank = incomingHasBetterRank ? incoming.rank : existing.rank;
  const chosenTotal = incomingHasBetterRank
    ? incoming.totalStudents > 0
      ? incoming.totalStudents
      : existing.totalStudents
    : existing.totalStudents > 0
      ? existing.totalStudents
      : incoming.totalStudents;

  return {
    ...existing,
    id: existing.id || incoming.id,
    title: chosenTitle,
    value: useIncomingScore ? incoming.value : existing.value,
    numerator: useIncomingScore ? incoming.numerator : existing.numerator,
    denominator: useIncomingScore ? incoming.denominator : existing.denominator,
    average: incomingHasBetterAvg ? incoming.average : existing.average,
    rank: chosenRank,
    totalStudents: chosenTotal,
    dateIso:
      parseDateMs(incoming.dateIso) > parseDateMs(existing.dateIso)
        ? incoming.dateIso
        : existing.dateIso || incoming.dateIso
  };
}

export function isDuplicateGrade(a: Grade, b: Grade, ueCode?: string): boolean {
  if (a.id && b.id && a.id === b.id) return true;

  const keyA = compactGradeKey(a.title, ueCode);
  const keyB = compactGradeKey(b.title, ueCode);
  if (keyA && keyB && keyA === keyB) return true;

  const sameScore =
    isScoredGrade(a) &&
    isScoredGrade(b) &&
    a.denominator === b.denominator &&
    Math.abs(a.numerator - b.numerator) < 0.001;

  if (sameScore && keyA.length >= 2 && keyB.length >= 2) {
    if (keyA.includes(keyB) || keyB.includes(keyA)) {
      return true;
    }
    const minLen = Math.min(keyA.length, keyB.length);
    if (minLen >= 5 && keyA.slice(0, 6) === keyB.slice(0, 6)) {
      return true;
    }
  }

  return false;
}

export function deduplicateGrades(
  grades: Grade[],
  ueCode?: string,
  preferIncomingScore = false
): Grade[] {
  const deduped: Grade[] = [];
  for (const raw of grades || []) {
    const cleaned: Grade = {
      ...raw,
      title: cleanGradeTitle(raw.title, ueCode)
    };
    const idx = deduped.findIndex((existing) => isDuplicateGrade(existing, cleaned, ueCode));
    if (idx >= 0) {
      deduped[idx] = mergeTwoGrades(deduped[idx], cleaned, preferIncomingScore, ueCode);
    } else {
      deduped.push(cleaned);
    }
  }
  return deduped;
}

function extractSubPartIndex(ue: Pick<UE, 'code' | 'name'>): string | null {
  const combined = `${ue.code || ''} ${ue.name || ''}`;
  const partMatch = combined.match(/\bpart(?:ie)?\s*[-_.]?\s*([1-9])\b/i);
  if (partMatch) return partMatch[1];
  const pnSubMatch = combined.match(/\b[RS]\d\.\d{2}[-_.]([1-9])\b/i);
  if (pnSubMatch) return pnSubMatch[1];
  return null;
}

function extractButResourceToken(ue: Pick<UE, 'code' | 'name'>): string | null {
  const combined = `${ue.code || ''} ${ue.name || ''}`;
  const pnMatch = combined.match(/\b([RS]\d\.\d{2}(?:[-_][1-9])?|LIF[A-Z0-9]{2,6})\b/i);
  return pnMatch ? pnMatch[1].toUpperCase().replace('_', '-') : null;
}

function normalizeUeCodeForDedup(code?: string): string {
  if (!code) return '';
  return code
    .trim()
    .toLowerCase()
    .replace(/^ue[-_]?/, '')
    .replace(/[^a-z0-9]+/g, '');
}

function normalizeUeNameForDedup(name?: string): string {
  if (!name) return '';
  const cleaned = name
    .replace(/^[\[(]?\s*UE[-_][A-Za-z0-9._\/-]+[\])]?\s*[-–—:|\/]?\s*/i, '')
    .replace(/^\s*[RS]\d\.\d{2}(?:[-_][1-9])?\s*[-–—:|\/]?\s*/i, '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
  return cleaned;
}

function isBareCodeLikeName(name?: string): boolean {
  const t = (name || '').trim();
  if (!t) return true;
  return /^(?:UE[-_]?[A-Z0-9._-]+|[RS]\d\.\d{2}(?:[-_][1-9])?|LIF[A-Z0-9]{2,6})$/i.test(t);
}

function hasSubsetScoredGrades(smaller: UE, larger: UE): boolean {
  const smallerScored = (smaller.grades || []).filter(isScoredGrade);
  const largerScored = (larger.grades || []).filter(isScoredGrade);
  if (smallerScored.length === 0 || largerScored.length < smallerScored.length) return false;
  return smallerScored.every((sg) =>
    largerScored.some(
      (lg) =>
        isDuplicateGrade(lg, sg, larger.code) &&
        lg.denominator === sg.denominator &&
        Math.abs(lg.numerator - sg.numerator) < 0.001
    )
  );
}

export function areDuplicateUes(a: UE, b: UE): boolean {
  if (a.id && b.id && a.id === b.id) return true;

  // Never merge distinct subdivided parts (e.g. R1.01-1 vs R1.01-2 or Partie 1 vs Partie 2)
  const subA = extractSubPartIndex(a);
  const subB = extractSubPartIndex(b);
  if (subA && subB && subA !== subB) return false;

  const codeA = normalizeUeCodeForDedup(a.code);
  const codeB = normalizeUeCodeForDedup(b.code);
  if (codeA.length >= 3 && codeB.length >= 3 && codeA === codeB) {
    return true;
  }

  const pnA = extractButResourceToken(a);
  const pnB = extractButResourceToken(b);
  if (pnA && pnB && pnA === pnB) {
    return true;
  }

  const nameA = normalizeUeNameForDedup(a.name);
  const nameB = normalizeUeNameForDedup(b.name);
  if (nameA.length >= 4 && nameB.length >= 4 && nameA === nameB && !(subA || subB)) {
    return true;
  }
  if (nameA.length >= 4 && nameB.length >= 4 && nameA === nameB && subA === subB) {
    return true;
  }

  const rawNormA = normalizeForUeMatch(a.name);
  const rawNormB = normalizeForUeMatch(b.name);
  if (rawNormA.length >= 5 && rawNormB.length >= 5 && rawNormA === rawNormB) {
    return true;
  }

  // Subset-grade + similar name check (catches same subject appearing twice under different Tomuss table IDs with 1 fewer grade)
  const nameRelated =
    (nameA.length >= 4 && nameB.length >= 4 && (nameA.includes(nameB) || nameB.includes(nameA))) ||
    (rawNormA.length >= 5 && rawNormB.length >= 5 && (rawNormA.includes(rawNormB) || rawNormB.includes(rawNormA)));

  if (nameRelated) {
    const aLen = (a.grades || []).length;
    const bLen = (b.grades || []).length;
    const [smaller, larger] = aLen <= bLen ? [a, b] : [b, a];
    if (hasSubsetScoredGrades(smaller, larger)) {
      return true;
    }
  }

  return false;
}

function mergeTwoUes(a: UE, b: UE): UE {
  const aGrades = a.grades || [];
  const bGrades = b.grades || [];
  const aScored = aGrades.filter(isScoredGrade).length;
  const bScored = bGrades.filter(isScoredGrade).length;

  const bIsRicher =
    bGrades.length > aGrades.length ||
    (bGrades.length === aGrades.length && bScored > aScored) ||
    (bGrades.length === aGrades.length &&
      bScored === aScored &&
      isBareCodeLikeName(a.name) &&
      !isBareCodeLikeName(b.name));

  const primary = bIsRicher ? b : a;
  const secondary = bIsRicher ? a : b;

  let chosenName = primary.name;
  if (isBareCodeLikeName(primary.name) && !isBareCodeLikeName(secondary.name)) {
    chosenName = secondary.name;
  } else if (
    !isBareCodeLikeName(secondary.name) &&
    secondary.name.trim().length > primary.name.trim().length
  ) {
    chosenName = secondary.name;
  }

  const chosenCode = primary.code || secondary.code || '';
  const mergedTeachers = [
    ...new Set([...(primary.teachers || []), ...(secondary.teachers || [])].filter(Boolean))
  ];
  const mergedGrades = deduplicateGrades(
    [...(primary.grades || []), ...(secondary.grades || [])],
    chosenCode,
    false
  );

  const merged: UE = {
    ...primary,
    code: chosenCode,
    name: chosenName,
    teachers: mergedTeachers,
    grades: mergedGrades
  };
  if (primary.hasAbsenceSection && secondary.hasAbsenceSection) {
    merged.hasAbsenceSection = true;
  } else {
    delete merged.hasAbsenceSection;
  }
  return merged;
}

export function deduplicateUes(ues: UE[]): UE[] {
  const deduped: UE[] = [];
  for (const rawUe of ues || []) {
    if (isTomussPlaceholderUe(rawUe)) continue;
    const cleanedUe: UE = {
      ...rawUe,
      grades: deduplicateGrades(rawUe.grades || [], rawUe.code, false)
    };
    const idx = deduped.findIndex((existing) => areDuplicateUes(existing, cleanedUe));
    if (idx >= 0) {
      deduped[idx] = mergeTwoUes(deduped[idx], cleanedUe);
    } else {
      deduped.push(cleanedUe);
    }
  }
  return deduped;
}

export function sanitizeAndDeduplicateSemesters(semesters: Semester[]): Semester[] {
  return (semesters || []).map((s) => ({
    ...s,
    ues: deduplicateUes(s.ues || [])
  }));
}

export function normalizeSemesterUrl(rawPath: string): string {
  if (!rawPath) return '/';
  const trimmed = rawPath.trim();
  if (trimmed === '/' || trimmed === '') return '/';
  try {
    if (trimmed.startsWith('http://') || trimmed.startsWith('https://')) {
      const parsed = new URL(trimmed);
      return parsed.pathname + (parsed.search || '');
    }
  } catch {
    // Keep trimmed path fallback
  }
  return trimmed.startsWith('/') ? trimmed : '/' + trimmed;
}

/**
 * Defensive Tomuss HTML payload parser reused from App_Notes_V6.
 * Handles UTF-8 / Latin-1 \x escapes without crashing on literal '%' characters.
 */
export function parseTomussHtml(html: string): Semester[] {
  if (!html || typeof html !== 'string') return [];

  const match = html.match(/display_update\(([\s\S]*?),\s*["']Top["']/i);
  if (!match) {
    if (
      html.includes('cas.univ-lyon1.fr/cas/login') ||
      html.includes('name="execution"') ||
      (html.includes('name="username"') && html.includes('name="password"'))
    ) {
      throw new SessionExpiredError('CAS login page detected - session has expired');
    }
    return [];
  }

  let rawJson = match[1];
  rawJson = rawJson.replace(/(?:\\x[0-9A-Fa-f]{2})+/g, (seq) => {
    try {
      return decodeURIComponent(seq.replace(/\\x/g, '%'));
    } catch {
      return seq.replace(/\\x([0-9A-Fa-f]{2})/g, '\\u00$1');
    }
  });
  rawJson = rawJson.replace(/\bNaN\b/g, 'null').replace(/\bundefined\b/g, 'null');

  let data: unknown;
  try {
    data = JSON.parse(rawJson);
  } catch {
    return [];
  }

  if (!Array.isArray(data)) return [];

  const semestersEntry = data.find((item) => Array.isArray(item) && item[0] === 'Semesters') as
    | [string, Record<string, string>]
    | undefined;
  const gradesEntry = data.find((item) => Array.isArray(item) && item[0] === 'Grades') as
    | [string, unknown[]]
    | undefined;

  const uesList: UE[] = [];

  if (gradesEntry && Array.isArray(gradesEntry[1]) && Array.isArray(gradesEntry[1][0])) {
    const rawUes = gradesEntry[1][0] as any[];
    for (const rawUe of rawUes) {
      if (!rawUe || typeof rawUe !== 'object') continue;
      const columns: any[] = Array.isArray(rawUe.columns) ? rawUe.columns : [];
      const line: any[] = Array.isArray(rawUe.line) ? rawUe.line : [];
      const stats: Record<string, any> =
        rawUe.stats && typeof rawUe.stats === 'object' ? rawUe.stats : {};
      const masters: string[] = Array.isArray(rawUe.masters)
        ? rawUe.masters.map((m: any) => (Array.isArray(m) ? `${m[0]} ${m[1]}`.trim() : String(m)))
        : [];

      const ueCode = String(rawUe.ue || '');
      const ueName = String(rawUe.table_title || rawUe.ue || 'Matière');
      const ueId = ueCode || `ue_${uesList.length}`;

      if (isTomussPlaceholderUe({ id: ueId, code: ueCode, name: ueName })) {
        continue;
      }

      let rawHasAbsenceCol = false;
      const grades: Grade[] = [];
      columns.forEach((col: any, idx: number) => {
        if (!col || typeof col !== 'object') return;

        const type = String(col.type || '').trim().toLowerCase();
        const title = String(col.title || '').trim();
        const colId = String(col.the_id || '').trim();

        if (
          ABSENCE_COLUMN_TYPES.has(type) ||
          ABSENCE_TITLE_REGEX.test(title) ||
          ABSENCE_TITLE_REGEX.test(colId)
        ) {
          rawHasAbsenceCol = true;
        }

        if (NON_GRADE_COLUMN_TYPES.has(type)) return;
        const isAdminCol =
          ADMIN_COLUMN_EXACT_REGEX.test(title) ||
          ADMIN_COLUMN_EXACT_REGEX.test(colId) ||
          ['0_0', '0_1', '0_2'].includes(colId);
        if (isAdminCol && !EXPLICIT_GRADE_COLUMN_TYPES.has(type)) return;

        const colStats = stats[col.the_id] ?? stats[String(idx)] ?? {};
        const rawAvgStat = colStats.average ?? colStats.mean ?? colStats.moy;
        const rawRankStat = colStats.rank ?? colStats.rang;
        const rawTotalStat = colStats.nr ?? colStats.total ?? colStats.count ?? colStats.n;
        const hasStats =
          (rawAvgStat !== undefined && rawAvgStat !== null && Number(rawAvgStat) >= 0) ||
          (rawRankStat !== undefined && rawRankStat !== null && Number(rawRankStat) > 0) ||
          (rawTotalStat !== undefined && rawTotalStat !== null && Number(rawTotalStat) > 0);
        const hasMinMax = Boolean(col.minmax && String(col.minmax).trim().length > 0);
        const isExplicitGradeType = EXPLICIT_GRADE_COLUMN_TYPES.has(type);

        const cellEntry = line[idx];
        const rawCellVal = Array.isArray(cellEntry)
          ? cellEntry.length > 0
            ? cellEntry[0]
            : null
          : cellEntry;

        let valNum: number | null = null;
        let cellDenom: number | null = null;
        if (rawCellVal !== null && rawCellVal !== undefined && rawCellVal !== '') {
          if (typeof rawCellVal === 'number' && !isNaN(rawCellVal)) {
            valNum = rawCellVal;
          } else {
            const rawStr = String(rawCellVal).trim();
            const fracMatch = rawStr.match(/^(-?\d+(?:[.,]\d+)?)\s*\/\s*(\d+(?:[.,]\d+)?)$/);
            if (fracMatch) {
              const parsed = parseFloat(fracMatch[1].replace(',', '.'));
              const parsedDen = parseFloat(fracMatch[2].replace(',', '.'));
              if (!isNaN(parsed)) valNum = parsed;
              if (!isNaN(parsedDen) && parsedDen > 0) cellDenom = parsedDen;
            } else if (isExplicitGradeType || hasMinMax || hasStats) {
              const parsed = parseFloat(rawStr.replace(',', '.'));
              if (!isNaN(parsed)) valNum = parsed;
            } else {
              const numMatch = rawStr.match(/^(-?\d+(?:[.,]\d+)?)$/);
              if (numMatch) {
                const parsed = parseFloat(numMatch[1].replace(',', '.'));
                if (!isNaN(parsed)) valNum = parsed;
              }
            }
          }
        }

        let denom = 20;
        if (col.minmax) {
          const parts = String(col.minmax).replace(/[\[\]]/g, '').split(';');
          const last = parseFloat(parts[parts.length - 1]);
          if (!isNaN(last) && last > 0) denom = last;
        } else if (cellDenom !== null) {
          denom = cellDenom;
        }

        const isGenuineGradeColumn = isExplicitGradeType || (hasMinMax && denom > 1) || hasStats;
        if (!isGenuineGradeColumn) return;
        if (denom <= 1 && !isExplicitGradeType) return;

        if (valNum !== null || title || hasMinMax || hasStats) {
          const cleanedTitle = cleanGradeTitle(title || col.the_id || `Note ${idx + 1}`, ueCode);
          grades.push({
            id: col.the_id || `grade_${idx}`,
            title: cleanedTitle || `Note ${idx + 1}`,
            value: valNum !== null ? String(Math.round(valNum * 1000) / 1000) : 'En attente',
            numerator: valNum !== null ? valNum : 0,
            denominator: denom,
            average:
              rawAvgStat !== undefined &&
              rawAvgStat !== null &&
              !isNaN(parseFloat(String(rawAvgStat))) &&
              parseFloat(String(rawAvgStat)) >= 0
                ? parseFloat(String(rawAvgStat))
                : 0,
            rank:
              rawRankStat !== undefined &&
              rawRankStat !== null &&
              !isNaN(parseInt(String(rawRankStat), 10))
                ? parseInt(String(rawRankStat), 10)
                : -1,
            totalStudents:
              rawTotalStat !== undefined &&
              rawTotalStat !== null &&
              !isNaN(parseInt(String(rawTotalStat), 10))
                ? parseInt(String(rawTotalStat), 10)
                : -1
          });
        }
      });

      const dedupedGrades = deduplicateGrades(grades, ueCode, false);
      const isCoreButResource = /^[RS]\d\.\d{2}/i.test(ueCode.trim());
      const isSportOrAbsenceName =
        SPORT_OR_ABSENCE_UE_REGEX.test(ueName) || SPORT_OR_ABSENCE_UE_REGEX.test(ueCode);
      const candidateUe: UE = {
        id: ueId,
        code: ueCode,
        name: ueName,
        teachers: masters,
        grades: dedupedGrades
      };
      const hasAbsenceSection =
        (rawHasAbsenceCol &&
          !isCoreButResource &&
          (dedupedGrades.length === 0 ||
            dedupedGrades.every((g) => ABSENCE_TITLE_REGEX.test(g.title)) ||
            isSportOrAbsenceName)) ||
        isAbsenceOrAttendanceUe(candidateUe);

      if (hasAbsenceSection) {
        candidateUe.hasAbsenceSection = true;
      }

      uesList.push(candidateUe);
    }
  }

  const semestersList: Semester[] = [];
  let currentSemName = 'Semestre Actuel';
  if (semestersEntry && semestersEntry[1] && typeof semestersEntry[1] === 'object') {
    for (const [name, rawPath] of Object.entries(semestersEntry[1])) {
      if (rawPath === '/' || rawPath === '' || rawPath === '/current') {
        currentSemName = name;
        break;
      }
    }
    if (currentSemName === 'Semestre Actuel') {
      const entries = Object.entries(semestersEntry[1]);
      if (entries.length > 0 && typeof entries[0][0] === 'string') {
        currentSemName = entries[0][0];
      }
    }
  }

  semestersList.push({
    id: 'current',
    name: currentSemName,
    ues: deduplicateUes(uesList),
    url: '/'
  });

  if (semestersEntry && semestersEntry[1] && typeof semestersEntry[1] === 'object') {
    for (const [name, rawPath] of Object.entries(semestersEntry[1])) {
      if (name && rawPath && typeof rawPath === 'string') {
        const normPath = normalizeSemesterUrl(rawPath);
        if (name !== 'current' && name !== currentSemName && normPath !== '/' && normPath !== '') {
          semestersList.push({
            id: normPath,
            name,
            ues: [],
            url: normPath
          });
        }
      }
    }
  }

  return semestersList;
}

function decodeXmlEntities(text: string): string {
  return text
    .replace(/<!\[CDATA\[([\s\S]*?)\]\]>/g, '$1')
    .replace(/&amp;/g, '&')
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&nbsp;/g, ' ')
    .replace(/&#(\d+);/g, (_, n) => {
      const code = parseInt(n, 10);
      return Number.isFinite(code) ? String.fromCharCode(code) : '';
    })
    .replace(/<[^>]+>/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}

function extractTagValue(block: string, tag: string): string {
  const m = block.match(new RegExp(`<${tag}(?:\\s[^>]*)?>([\\s\\S]*?)<\\/${tag}>`, 'i'));
  return m ? decodeXmlEntities(m[1]) : '';
}

function isValidScoreFraction(num: number, den: number): boolean {
  return !isNaN(num) && !isNaN(den) && den > 1 && den <= 100 && num >= 0 && num <= den * 1.25;
}

function stripDatesAndNoise(text: string): string {
  return text
    .replace(/https?:\/\/\S+/gi, ' ')
    // Academic years: 2025/2026, 2026/2027
    .replace(/\b20\d{2}\s*\/\s*20\d{2}\b/g, ' ')
    // ISO dates: 2026-12-04
    .replace(/\b\d{4}-\d{2}-\d{2}\b/g, ' ')
    // Full slash dates: dd/mm/yyyy, dd/mm/yy, yyyy/mm/dd (never inside decimals)
    .replace(/(?<![\d.,/])\d{1,2}\/\d{1,2}\/\d{2,4}(?![\d.,/])/g, ' ')
    .replace(/(?<![\d.,/])\d{4}\/\d{1,2}\/\d{1,2}(?![\d.,/])/g, ' ')
    // Short dates preceded by French date prepositions: le 04/12, du 14/11, au 5/12, date : 4/12
    .replace(
      /(?:^|[\s(,;:])(?:le|du|au|pour\s+le|avant\s+le|jusqu['’]au|d[eè]s\s+le|date\s*[:=]?)\s+\d{1,2}\/\d{1,2}(?![\d.,/])/gi,
      ' '
    )
    // Parenthesized short dates like (04/12) or (14/11)
    .replace(/\(\s*\d{1,2}\/\d{1,2}\s*\)/g, (m) => {
      const inner = m.slice(1, -1).trim();
      const [d, mo] = inner.split('/').map((n) => parseInt(n, 10));
      if (d >= 1 && d <= 31 && mo >= 1 && mo <= 12) return ' ';
      return m;
    })
    // Zero-padded dd/mm dates like 04/12 or 09/03
    .replace(/(?<![\d.,/])0[1-9]\/(?:0[1-9]|1[0-2])(?![\d.,/])/g, ' ');
}

function extractScoreAndDenom(text: string): { numerator: number; denominator: number } | null {
  // Strip URLs, calendar dates (dd/mm, dd/mm/yyyy, yyyy-mm-dd) and academic years (2026/2027)
  // so RSS notifications or module headers never produce fake grades, while preserving
  // decimal scores on small scales (e.g. 5.5/9) and integer scores (e.g. 5/9, 8/10).
  const baseCleaned = stripDatesAndNoise(text);

  // 1. Prefer explicitly labeled scores (handles integer grades on <=12 scales like "Note : 5/9" or "Note : 8/10")
  const labeledFrac = baseCleaned.match(
    /(?:note|score|r[eé]sultat|moyenne|note\s+obtenue|vous\s+avez\s+eu|obtenu)\s*(?:[:=]|de)?\s*(-?\d+(?:[.,]\d+)?)\s*\/\s*(\d+(?:[.,]\d+)?)/i
  );
  if (labeledFrac) {
    const num = parseFloat(labeledFrac[1].replace(',', '.'));
    const den = parseFloat(labeledFrac[2].replace(',', '.'));
    if (isValidScoreFraction(num, den)) {
      return { numerator: num, denominator: den };
    }
  }

  // 2. For unlabeled fractions, drop remaining ambiguous bare integer dd/mm while never touching
  //    decimal fractions like 5.5/9 or 7,5/10 and preserving title scores like "TP1 : 8/10".
  const cleaned = baseCleaned.replace(/(?<![\d.,/])\d{1,2}\/\d{1,2}(?![\d.,/])/g, (m, offset, full) => {
    const parts = m.split('/').map((n) => parseInt(n, 10));
    if (parts.length === 2 && parts[1] >= 1 && parts[1] <= 12 && parts[0] >= 1 && parts[0] <= 31) {
      const before = full.slice(Math.max(0, offset - 24), offset);
      if (
        /(?:modules?|s[eé]ances?|groupes?|parties?|[eé]tapes?|semaines?|pages?|exercices?)\s*[:=]?\s*$/i.test(
          before
        )
      ) {
        return ' ';
      }
      if (/[:=]\s*$/.test(before) && parts[0] <= parts[1] * 1.25) {
        return m;
      }
      return ' ';
    }
    return m;
  });

  const frac = cleaned.match(/(-?\d+(?:[.,]\d+)?)\s*\/\s*(\d+(?:[.,]\d+)?)/);
  if (frac) {
    const num = parseFloat(frac[1].replace(',', '.'));
    const den = parseFloat(frac[2].replace(',', '.'));
    if (isValidScoreFraction(num, den)) {
      return { numerator: num, denominator: den };
    }
  }
  const single = cleaned.match(
    /(?:note|score|r[eé]sultat|moyenne|ds|tp|td|cc|exam(?:en)?|partiel|[eé]val(?:uation)?)\s*[:-]\s*(-?\d+(?:[.,]\d+)?)\s*$/i
  );
  if (single) {
    const num = parseFloat(single[1].replace(',', '.'));
    if (!isNaN(num) && num >= 0 && num <= 20) {
      return { numerator: num, denominator: 20 };
    }
  }
  return null;
}

function extractUeAndTitleFromRss(
  rawTitle: string,
  rawDescription: string,
  rawLink = ''
): {
  ueCode: string;
  ueName: string;
  gradeTitle: string;
} {
  let ueCode = '';
  let ueName = '';
  let gradeTitle = rawTitle;

  const bracketMatch = rawTitle.match(/^\[([^\]]+)\]\s*(.+)$/);
  if (bracketMatch) {
    ueCode = bracketMatch[1].trim();
    ueName = ueCode;
    gradeTitle = bracketMatch[2].trim();
  } else {
    const ueLongPrefix = rawTitle.match(/^(UE[-_][A-Za-z0-9._\/-]{2,64})\s*(?:[-–—:|\/]\s*|\s+)(.+)$/i);
    if (ueLongPrefix) {
      ueCode = ueLongPrefix[1].trim();
      ueName = ueCode;
      gradeTitle = ueLongPrefix[2].trim();
    } else {
      const uePrefix = rawTitle.match(/^([A-Z0-9._-]{3,32})\s*[-–—:]\s*(.+)$/);
      if (uePrefix) {
        ueCode = uePrefix[1].trim();
        ueName = ueCode;
        gradeTitle = uePrefix[2].trim();
      }
    }
  }

  const ueInDesc = rawDescription.match(/(?:UE|Mati[eè]re|Cours)\s*:\s*([^|\n]+)/i);
  if (ueInDesc) {
    const descUe = ueInDesc[1].trim();
    if (!ueCode) ueCode = descUe.split(/\s+/)[0] || descUe;
    ueName = descUe;
  }

  if (!ueCode) {
    const tokenMatch = `${rawTitle} ${rawDescription} ${rawLink}`.match(
      /\b([RS]\d\.\d{2}(?:[-_]\d+)?|LIF[A-Z0-9]{2,6}|UE[-_]?[A-Z0-9._-]{2,32})\b/i
    );
    if (tokenMatch) {
      ueCode = tokenMatch[1].toUpperCase();
      ueName = ueCode;
    }
  }

  if (/^tomuss$/i.test(ueCode)) ueCode = '';
  if (/^tomuss$/i.test(ueName)) ueName = '';

  gradeTitle = cleanGradeTitle(gradeTitle, ueCode);

  return {
    ueCode,
    ueName,
    gradeTitle: gradeTitle || rawTitle
  };
}

function extractStatsFromRssText(
  text: string,
  scoreDenominator = 20
): { average: number; rank: number; totalStudents: number } {
  let average = 0;
  let rank = -1;
  let totalStudents = -1;
  if (!text) return { average, rank, totalStudents };

  const cleaned = stripDatesAndNoise(text);

  const rankPairMatch =
    cleaned.match(
      /(?:rang|classement|position|rank)\s*(?:[:=]|de|est)?\s*#?\s*(\d{1,4})(?:\s*(?:er|[eè]re|e|[eè]me|st|nd|rd|th))?\s*(?:\/|sur|out\s+of)\s*(\d{1,4})/i
    ) ||
    cleaned.match(/\b(\d{1,4})\s*(?:er|[eè]re|[eè]me)\s*(?:\/|sur)\s*(\d{1,4})\b/i);

  if (rankPairMatch) {
    const r = parseInt(rankPairMatch[1], 10);
    const total = parseInt(rankPairMatch[2], 10);
    if (!isNaN(r) && !isNaN(total) && r >= 1 && total >= r && total <= 5000) {
      rank = r;
      totalStudents = total;
    }
  } else {
    const rankOnlyMatch = cleaned.match(
      /(?:rang|classement|position|rank)\s*(?:[:=]|est)?\s*#?\s*(\d{1,4})(?:\s*(?:er|[eè]re|e|[eè]me|st|nd|rd|th))?(?![\d.,/])/i
    );
    if (rankOnlyMatch) {
      const r = parseInt(rankOnlyMatch[1], 10);
      if (!isNaN(r) && r >= 1 && r <= 5000) {
        rank = r;
      }
    }
  }

  const avgMatch = cleaned.match(
    /(?:moyenne(?:\s+(?:de\s+la|de|du))?\s+(?:promo(?:tion)?|classe|groupe|[eé]preuve)|moy\.?\s*promo|average)\s*(?:[:=]|de)?\s*(\d+(?:[.,]\d+)?)(?:\s*\/\s*(\d+(?:[.,]\d+)?))?/i
  );
  if (avgMatch) {
    const avgNum = parseFloat(avgMatch[1].replace(',', '.'));
    const avgDen = avgMatch[2] ? parseFloat(avgMatch[2].replace(',', '.')) : scoreDenominator;
    if (!isNaN(avgNum) && avgNum >= 0 && !isNaN(avgDen) && avgDen > 0 && avgNum <= avgDen * 1.25) {
      average = Math.round(((avgNum / avgDen) * 20) * 1000) / 1000;
    }
  }

  return { average, rank, totalStudents };
}

/**
 * Defensive Tomuss RSS / Atom parser.
 * Ignores malformed entries or broken encodings without throwing,
 * and never emits a synthetic "Tomuss" placeholder UE.
 */
export function parseTomussRss(xml: string): Semester[] {
  if (!xml || typeof xml !== 'string') return [];

  const itemMatches = [
    ...(xml.match(/<item\b[\s\S]*?<\/item>/gi) || []),
    ...(xml.match(/<entry\b[\s\S]*?<\/entry>/gi) || [])
  ];

  if (itemMatches.length === 0) return [];

  const ueMap = new Map<string, UE>();

  for (let i = 0; i < itemMatches.length; i++) {
    try {
      const block = itemMatches[i];
      const title = extractTagValue(block, 'title');
      const description = extractTagValue(block, 'description') || extractTagValue(block, 'summary');
      const link = extractTagValue(block, 'link');
      const guid = extractTagValue(block, 'guid') || extractTagValue(block, 'id') || `rss_${i}_${title}`;
      const pubDate =
        extractTagValue(block, 'pubDate') ||
        extractTagValue(block, 'updated') ||
        extractTagValue(block, 'published');

      if (!title && !description) continue;

      const parsedScore = extractScoreAndDenom(`${title} ${description}`);
      if (!parsedScore) continue;

      const parsedStats = extractStatsFromRssText(`${title} ${description}`, parsedScore.denominator);
      const { ueCode, ueName, gradeTitle } = extractUeAndTitleFromRss(title, description, link);
      const moduleTok = extractModuleToken(`${ueCode} ${ueName}`);
      const normUeCodeKey = ueCode ? ueCode.toUpperCase().replace(/^UE[-_]/, '') : '';
      const ueKey = moduleTok || normUeCodeKey || (ueName ? ueName.toUpperCase() : '__UNMATCHED__');

      if (!ueMap.has(ueKey)) {
        ueMap.set(ueKey, {
          id: ueKey,
          code: ueCode,
          name: ueName,
          teachers: [],
          grades: []
        });
      }

      const ue = ueMap.get(ueKey)!;
      const incomingGrade: Grade = {
        id: guid,
        title: gradeTitle,
        value: String(Math.round(parsedScore.numerator * 1000) / 1000),
        numerator: parsedScore.numerator,
        denominator: parsedScore.denominator,
        average: parsedStats.average,
        rank: parsedStats.rank,
        totalStudents: parsedStats.totalStudents,
        dateIso: pubDate || undefined
      };
      const dupIdx = ue.grades.findIndex((g) => isDuplicateGrade(g, incomingGrade, ue.code));
      if (dupIdx >= 0) {
        ue.grades[dupIdx] = mergeTwoGrades(ue.grades[dupIdx], incomingGrade, false, ue.code);
      } else {
        ue.grades.push(incomingGrade);
      }
    } catch {
      // Defensive: skip invalid RSS item
    }
  }

  const ues = deduplicateUes(Array.from(ueMap.values()));
  if (ues.length === 0) return [];

  return [
    {
      id: 'current',
      name: 'Semestre Actuel',
      ues,
      url: '/'
    }
  ];
}

function normalizeForUeMatch(value: string | undefined | null): string {
  if (!value) return '';
  return value
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

function extractModuleToken(value: string | undefined | null): string | null {
  if (!value) return null;
  const m = value.match(/\b([RS]\d\.\d{2}(?:[-_][A-Z0-9]+)?|LIF[A-Z0-9]{2,}|UE[-_]?[A-Z0-9]{4,})\b/i);
  return m ? m[1].toUpperCase().replace(/^UE[-_]?/, '') : null;
}

function findMatchingUeForRss(ues: UE[], rUe: UE): UE | undefined {
  const rCode = rUe.code?.trim().toLowerCase() || '';
  const rCodeStripped = rCode.replace(/^ue[-_]/, '');
  const rName = rUe.name?.trim().toLowerCase() || '';
  const rNormName = normalizeForUeMatch(rUe.name);
  const rToken = extractModuleToken(`${rUe.code} ${rUe.name}`);

  return ues.find((u) => {
    const uCode = u.code?.trim().toLowerCase() || '';
    const uCodeStripped = uCode.replace(/^ue[-_]/, '');
    const uName = u.name?.trim().toLowerCase() || '';
    if (uCode && rCode && (uCode === rCode || (uCodeStripped && uCodeStripped === rCodeStripped))) return true;
    if (uName && rName && uName === rName) return true;

    const uToken = extractModuleToken(`${u.code} ${u.name}`);
    if (rToken && uToken && (uToken === rToken || uToken.startsWith(rToken) || rToken.startsWith(uToken))) {
      return true;
    }

    const uNormName = normalizeForUeMatch(u.name);
    if (rNormName.length >= 5 && uNormName.length >= 5) {
      if (uNormName === rNormName || uNormName.includes(rNormName) || rNormName.includes(uNormName)) {
        return true;
      }
    }
    return false;
  });
}

function isSameRssGrade(existing: Grade, candidate: Grade, ueCode?: string): boolean {
  return isDuplicateGrade(existing, candidate, ueCode);
}

export function mergeRssIntoSemesters(
  existingSemesters: Semester[],
  rssSemesters: Semester[]
): Semester[] {
  const cleanExisting = sanitizeAndDeduplicateSemesters(existingSemesters);

  if (!rssSemesters || rssSemesters.length === 0) return cleanExisting;

  if (cleanExisting.length === 0) {
    const filteredRssUes = (rssSemesters[0]?.ues || [])
      .filter((u) => !isTomussPlaceholderUe(u))
      .map((u) => ({ ...u, grades: deduplicateGrades(u.grades || [], u.code, false) }));
    if (filteredRssUes.length === 0) return [];
    return [
      {
        ...rssSemesters[0],
        ues: filteredRssUes
      }
    ];
  }

  const currentSem = cleanExisting[0];
  const hasHtmlSubjects = currentSem.ues.length > 0;
  const rssUes = rssSemesters[0]?.ues || [];

  for (const rUe of rssUes) {
    if (isTomussPlaceholderUe(rUe)) {
      // Only update matching grade titles inside already-known subjects; never create a "Tomuss" section
      for (const rGrade of rUe.grades) {
        const needle = compactGradeKey(rGrade.title);
        if (!needle) continue;
        for (const existingUe of currentSem.ues) {
          const existingIdx = existingUe.grades.findIndex((g) =>
            isSameRssGrade(g, rGrade, existingUe.code)
          );
          if (existingIdx >= 0) {
            existingUe.grades[existingIdx] = mergeTwoGrades(
              existingUe.grades[existingIdx],
              rGrade,
              true,
              existingUe.code
            );
          }
        }
      }
      continue;
    }

    const targetUe = findMatchingUeForRss(currentSem.ues, rUe);
    if (!targetUe) {
      // Never create extra/duplicate module cards from RSS notifications when HTML already loaded the semester UEs
      if (!hasHtmlSubjects) {
        currentSem.ues.push({
          ...rUe,
          grades: deduplicateGrades(rUe.grades || [], rUe.code, false)
        });
      }
    } else {
      for (const rGrade of rUe.grades) {
        const cleanedRGrade: Grade = {
          ...rGrade,
          title: cleanGradeTitle(rGrade.title, targetUe.code)
        };
        const existingIdx = targetUe.grades.findIndex((g) =>
          isSameRssGrade(g, cleanedRGrade, targetUe.code)
        );
        if (existingIdx >= 0) {
          targetUe.grades[existingIdx] = mergeTwoGrades(
            targetUe.grades[existingIdx],
            cleanedRGrade,
            true,
            targetUe.code
          );
        } else {
          targetUe.grades.push(cleanedRGrade);
        }
      }
      targetUe.grades = deduplicateGrades(targetUe.grades, targetUe.code, false);
    }
  }

  currentSem.ues = deduplicateUes(currentSem.ues);
  return cleanExisting;
}

export function countScoredGrades(semesters?: Semester[] | null): number {
  if (!semesters || semesters.length === 0) return 0;
  let total = 0;
  for (const sem of semesters) {
    for (const ue of sem.ues || []) {
      for (const g of ue.grades || []) {
        if (g.value !== 'En attente' && !isNaN(parseFloat(g.value))) {
          total++;
        }
      }
    }
  }
  return total;
}

export function findNewGrades(
  oldSemesters: Semester[] | null | undefined,
  newSemesters: Semester[] | null | undefined
): { ue: string; grade: Grade }[] {
  if (!oldSemesters || oldSemesters.length === 0 || !newSemesters || newSemesters.length === 0) {
    return [];
  }

  const oldGradeMap = new Map<string, string>();
  let hadPreviousSubjects = false;

  for (const sem of oldSemesters) {
    for (const ue of sem.ues || []) {
      hadPreviousSubjects = true;
      for (const g of ue.grades || []) {
        oldGradeMap.set(`${ue.code || ue.name}_${g.id || g.title}`, g.value);
      }
    }
  }

  if (!hadPreviousSubjects) return [];

  const newGradesList: { ue: string; grade: Grade }[] = [];
  for (const sem of newSemesters) {
    for (const ue of sem.ues || []) {
      for (const g of ue.grades || []) {
        const key = `${ue.code || ue.name}_${g.id || g.title}`;
        const oldVal = oldGradeMap.get(key);
        if (oldVal === undefined || oldVal !== g.value) {
          if (g.value && g.value !== 'En attente' && !isNaN(parseFloat(g.value))) {
            newGradesList.push({ ue: ue.name || ue.code, grade: g });
          }
        }
      }
    }
  }

  return newGradesList;
}
