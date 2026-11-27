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

        const colStats = stats[col.the_id] || {};
        const hasStats =
          (colStats.average !== undefined && colStats.average !== null && colStats.average !== -1) ||
          (colStats.rank !== undefined && colStats.rank !== null && colStats.rank !== -1) ||
          (colStats.nr !== undefined && colStats.nr !== null && Number(colStats.nr) > 0);
        const hasMinMax = Boolean(col.minmax && String(col.minmax).trim().length > 0);
        const isExplicitGradeType = EXPLICIT_GRADE_COLUMN_TYPES.has(type);

        const cellEntry = line[idx];
        const rawCellVal = Array.isArray(cellEntry)
          ? cellEntry.length > 0
            ? cellEntry[0]
            : null
          : cellEntry;

        let valNum: number | null = null;
        if (rawCellVal !== null && rawCellVal !== undefined && rawCellVal !== '') {
          if (typeof rawCellVal === 'number' && !isNaN(rawCellVal)) {
            valNum = rawCellVal;
          } else {
            const rawStr = String(rawCellVal).trim();
            if (isExplicitGradeType || hasMinMax || hasStats) {
              const parsed = parseFloat(rawStr.replace(',', '.'));
              if (!isNaN(parsed)) valNum = parsed;
            } else {
              const numMatch = rawStr.match(/^(-?\d+(?:[.,]\d+)?)(?:\s*\/\s*(\d+(?:[.,]\d+)?))?$/);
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
        }

        const isGenuineGradeColumn = isExplicitGradeType || (hasMinMax && denom > 1) || hasStats;
        if (!isGenuineGradeColumn) return;
        if (denom <= 1 && !isExplicitGradeType) return;

        if (valNum !== null || title || hasMinMax || hasStats) {
          grades.push({
            id: col.the_id || `grade_${idx}`,
            title: title || col.the_id || `Note ${idx + 1}`,
            value: valNum !== null ? String(Math.round(valNum * 1000) / 1000) : 'En attente',
            numerator: valNum !== null ? valNum : 0,
            denominator: denom,
            average:
              colStats.average !== undefined &&
              colStats.average !== null &&
              !isNaN(parseFloat(colStats.average)) &&
              parseFloat(colStats.average) >= 0
                ? parseFloat(colStats.average)
                : 0,
            rank:
              colStats.rank !== undefined &&
              colStats.rank !== null &&
              !isNaN(parseInt(colStats.rank, 10))
                ? parseInt(colStats.rank, 10)
                : -1,
            totalStudents:
              colStats.nr !== undefined &&
              colStats.nr !== null &&
              !isNaN(parseInt(colStats.nr, 10))
                ? parseInt(colStats.nr, 10)
                : -1
          });
        }
      });

      const isCoreButResource = /^[RS]\d\.\d{2}/i.test(ueCode.trim());
      const isSportOrAbsenceName =
        SPORT_OR_ABSENCE_UE_REGEX.test(ueName) || SPORT_OR_ABSENCE_UE_REGEX.test(ueCode);
      const candidateUe: UE = {
        id: ueId,
        code: ueCode,
        name: ueName,
        teachers: masters,
        grades
      };
      const hasAbsenceSection =
        (rawHasAbsenceCol &&
          !isCoreButResource &&
          (grades.length === 0 ||
            grades.every((g) => ABSENCE_TITLE_REGEX.test(g.title)) ||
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
    ues: uesList,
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

function extractScoreAndDenom(text: string): { numerator: number; denominator: number } | null {
  // Strip URLs, calendar dates (dd/mm, dd/mm/yyyy, yyyy-mm-dd) and academic years (2026/2027)
  // so RSS notifications or module headers never produce fake grades.
  const cleaned = text
    .replace(/https?:\/\/\S+/gi, ' ')
    .replace(/\b20\d{2}\s*\/\s*20\d{2}\b/g, ' ')
    .replace(/\b\d{4}-\d{2}-\d{2}\b/g, ' ')
    .replace(/\b\d{1,2}\/\d{1,2}(?:\/\d{2,4})?\b/g, (m) => {
      // Preserve genuine integer scores over 20 or when surrounded by score labels; drop obvious dates dd/mm
      const parts = m.split('/').map((n) => parseInt(n, 10));
      if (parts.length === 2 && parts[1] >= 1 && parts[1] <= 12 && parts[0] >= 1 && parts[0] <= 31) {
        return ' ';
      }
      return m;
    });

  const frac = cleaned.match(/(-?\d+(?:[.,]\d+)?)\s*\/\s*(\d+(?:[.,]\d+)?)/);
  if (frac) {
    const num = parseFloat(frac[1].replace(',', '.'));
    const den = parseFloat(frac[2].replace(',', '.'));
    if (!isNaN(num) && !isNaN(den) && den > 1 && den <= 100 && num >= 0 && num <= den * 1.25) {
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
    const uePrefix = rawTitle.match(/^([A-Z0-9._-]{3,18})\s*[-–:]\s*(.+)$/);
    if (uePrefix) {
      ueCode = uePrefix[1].trim();
      ueName = ueCode;
      gradeTitle = uePrefix[2].trim();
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
      /\b([RS]\d\.\d{2}(?:[-_]\d+)?|LIF[A-Z0-9]{2,6}|UE[A-Z0-9_-]{2,10})\b/i
    );
    if (tokenMatch) {
      ueCode = tokenMatch[1].toUpperCase();
      ueName = ueCode;
    }
  }

  if (/^tomuss$/i.test(ueCode)) ueCode = '';
  if (/^tomuss$/i.test(ueName)) ueName = '';

  // Strip trailing ": 15.5/20" from the grade title for clean display
  gradeTitle = gradeTitle
    .replace(/\s*[:=]\s*-?\d+(?:[.,]\d+)?(?:\s*\/\s*\d+(?:[.,]\d+)?)?\s*$/, '')
    .trim();

  return {
    ueCode,
    ueName,
    gradeTitle: gradeTitle || rawTitle
  };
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

      const { ueCode, ueName, gradeTitle } = extractUeAndTitleFromRss(title, description, link);
      const ueKey = ueCode ? ueCode.toUpperCase() : ueName ? ueName.toUpperCase() : '__UNMATCHED__';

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
      ue.grades.push({
        id: guid,
        title: gradeTitle,
        value: String(Math.round(parsedScore.numerator * 1000) / 1000),
        numerator: parsedScore.numerator,
        denominator: parsedScore.denominator,
        average: 0,
        rank: -1,
        totalStudents: -1,
        dateIso: pubDate || undefined
      });
    } catch {
      // Defensive: skip invalid RSS item
    }
  }

  const ues = Array.from(ueMap.values());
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
  const rName = rUe.name?.trim().toLowerCase() || '';
  const rNormName = normalizeForUeMatch(rUe.name);
  const rToken = extractModuleToken(`${rUe.code} ${rUe.name}`);

  return ues.find((u) => {
    const uCode = u.code?.trim().toLowerCase() || '';
    const uName = u.name?.trim().toLowerCase() || '';
    if (uCode && rCode && uCode === rCode) return true;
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

function isSameRssGrade(existing: Grade, candidate: Grade): boolean {
  if (existing.id === candidate.id) return true;
  const normA = normalizeForUeMatch(existing.title);
  const normB = normalizeForUeMatch(candidate.title);
  if (normA && normB && normA === normB) return true;

  const sameScore =
    existing.denominator === candidate.denominator &&
    Math.abs(existing.numerator - candidate.numerator) < 0.001;
  if (sameScore && normA.length >= 4 && normB.length >= 4) {
    if (normA.includes(normB) || normB.includes(normA) || normA.slice(0, 6) === normB.slice(0, 6)) {
      return true;
    }
  }
  return false;
}

export function mergeRssIntoSemesters(
  existingSemesters: Semester[],
  rssSemesters: Semester[]
): Semester[] {
  const cleanExisting = (existingSemesters || []).map((s) => ({
    ...s,
    ues: (s.ues || [])
      .filter((u) => !isTomussPlaceholderUe(u))
      .map((u) => ({ ...u, grades: [...u.grades] }))
  }));

  if (!rssSemesters || rssSemesters.length === 0) return cleanExisting;

  if (cleanExisting.length === 0) {
    const filteredRssUes = (rssSemesters[0]?.ues || []).filter((u) => !isTomussPlaceholderUe(u));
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
        const needle = normalizeForUeMatch(rGrade.title);
        if (!needle) continue;
        for (const existingUe of currentSem.ues) {
          const existingIdx = existingUe.grades.findIndex((g) => isSameRssGrade(g, rGrade));
          if (existingIdx >= 0) {
            existingUe.grades[existingIdx] = {
              ...existingUe.grades[existingIdx],
              value: rGrade.value,
              numerator: rGrade.numerator,
              denominator: rGrade.denominator
            };
          }
        }
      }
      continue;
    }

    const targetUe = findMatchingUeForRss(currentSem.ues, rUe);
    if (!targetUe) {
      // Never create extra/duplicate module cards from RSS notifications when HTML already loaded the semester UEs
      if (!hasHtmlSubjects) {
        currentSem.ues.push(rUe);
      }
    } else {
      for (const rGrade of rUe.grades) {
        const existingIdx = targetUe.grades.findIndex((g) => isSameRssGrade(g, rGrade));
        if (existingIdx >= 0) {
          targetUe.grades[existingIdx] = {
            ...targetUe.grades[existingIdx],
            value: rGrade.value,
            numerator: rGrade.numerator,
            denominator: rGrade.denominator
          };
        } else {
          targetUe.grades.push(rGrade);
        }
      }
    }
  }

  currentSem.ues = currentSem.ues.filter((u) => !isTomussPlaceholderUe(u));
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
