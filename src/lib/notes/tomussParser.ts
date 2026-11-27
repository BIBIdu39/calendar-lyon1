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

const ADMIN_COLUMN_EXACT_REGEX =
  /^(nom|pr[eé]nom|surname|first[_\s-]?name|last[_\s-]?name|num[eé]ro\s*[eé]tudiant|etu|id_etu|ine|login|mail|email|courriel|groupe|group|groupe\s*td|groupe\s*tp|sous[-_\s]?groupe|demi[-_\s]?groupe|parcours|cursus|photo|image|statut|tiers[-_\s]?temps|am[eé]nagement|commentaire|remarque|observation|inscription|pr[eé]sence|appel|signature|contrat)$/i;

export class SessionExpiredError extends Error {
  constructor(message = 'Session Expired') {
    super(message);
    this.name = 'SessionExpiredError';
    Object.setPrototypeOf(this, SessionExpiredError.prototype);
  }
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

      const grades: Grade[] = [];
      columns.forEach((col: any, idx: number) => {
        if (!col || typeof col !== 'object') return;

        const type = String(col.type || '').trim().toLowerCase();
        const title = String(col.title || '').trim();
        const colId = String(col.the_id || '').trim();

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

      uesList.push({
        id: rawUe.ue || `ue_${uesList.length}`,
        code: rawUe.ue || '',
        name: rawUe.table_title || rawUe.ue || 'Matière',
        teachers: masters,
        grades
      });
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
  const frac = text.match(/(-?\d+(?:[.,]\d+)?)\s*\/\s*(\d+(?:[.,]\d+)?)/);
  if (frac) {
    const num = parseFloat(frac[1].replace(',', '.'));
    const den = parseFloat(frac[2].replace(',', '.'));
    if (!isNaN(num) && !isNaN(den) && den > 0) {
      return { numerator: num, denominator: den };
    }
  }
  const single = text.match(/:\s*(-?\d+(?:[.,]\d+)?)\s*$/);
  if (single) {
    const num = parseFloat(single[1].replace(',', '.'));
    if (!isNaN(num)) {
      return { numerator: num, denominator: 20 };
    }
  }
  return null;
}

function extractUeAndTitleFromRss(rawTitle: string, rawDescription: string): {
  ueCode: string;
  ueName: string;
  gradeTitle: string;
} {
  let ueCode = '';
  let ueName = 'Tomuss';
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

  // Strip trailing ": 15.5/20" from the grade title for clean display
  gradeTitle = gradeTitle
    .replace(/\s*[:=]\s*-?\d+(?:[.,]\d+)?(?:\s*\/\s*\d+(?:[.,]\d+)?)?\s*$/, '')
    .trim();

  return {
    ueCode: ueCode || ueName,
    ueName,
    gradeTitle: gradeTitle || rawTitle
  };
}

/**
 * Defensive Tomuss RSS / Atom parser.
 * Ignores malformed entries or broken encodings without throwing.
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
      const guid = extractTagValue(block, 'guid') || extractTagValue(block, 'id') || `rss_${i}_${title}`;
      const pubDate =
        extractTagValue(block, 'pubDate') ||
        extractTagValue(block, 'updated') ||
        extractTagValue(block, 'published');

      if (!title && !description) continue;

      const parsedScore = extractScoreAndDenom(`${title} ${description}`);
      if (!parsedScore) continue;

      const { ueCode, ueName, gradeTitle } = extractUeAndTitleFromRss(title, description);
      const ueKey = ueCode.toUpperCase();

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

export function mergeRssIntoSemesters(
  existingSemesters: Semester[],
  rssSemesters: Semester[]
): Semester[] {
  if (!rssSemesters || rssSemesters.length === 0) return existingSemesters;
  if (!existingSemesters || existingSemesters.length === 0) return rssSemesters;

  const base = existingSemesters.map((s) => ({
    ...s,
    ues: s.ues.map((u) => ({ ...u, grades: [...u.grades] }))
  }));

  const currentSem = base[0];
  const rssUes = rssSemesters[0]?.ues || [];

  for (const rUe of rssUes) {
    const targetUe = currentSem.ues.find(
      (u) =>
        (u.code && rUe.code && u.code.toLowerCase() === rUe.code.toLowerCase()) ||
        u.name.toLowerCase() === rUe.name.toLowerCase()
    );
    if (!targetUe) {
      currentSem.ues.push(rUe);
    } else {
      for (const rGrade of rUe.grades) {
        const existingIdx = targetUe.grades.findIndex(
          (g) =>
            g.id === rGrade.id ||
            g.title.trim().toLowerCase() === rGrade.title.trim().toLowerCase()
        );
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

  return base;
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
