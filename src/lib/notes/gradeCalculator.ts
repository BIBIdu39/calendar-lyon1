import type {
  CalculatedSubject,
  CompetencyAverageResult,
  CompetencyCalculationResult,
  Grade,
  SemesterCalculationResult,
  SimulatedGrade,
  UE
} from './types.ts';
import { IUT_DEPARTMENTS, type DepartmentConfig } from './iutDepartments.ts';
import {
  BUT_COMPETENCIES,
  BUT_COMPETENCY_NAMES,
  getSemesterMatrix,
  normalizeSemesterId,
  type ButSubjectMatrixItem,
  type CompetencyId
} from './butInformatiqueMatrix.ts';

import { cleanGradeTitle } from './tomussParser.ts';

function normalizeSearchKey(s?: string): string {
  if (!s) return '';
  return s
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toUpperCase()
    .replace(/[^A-Z0-9]/g, '');
}

function normalizeFuzzyKey(s?: string): string {
  if (!s) return '';
  return normalizeSearchKey(s)
    .replace(/MATHEMATIQUES|MATHEMATIQUE/g, 'MATH')
    .replace(/MATHS/g, 'MATH')
    .replace(/DEVELOPPEMENT/g, 'DEV')
    .replace(/DISCRETES|DISCRETE/g, 'DISCRET')
    .replace(/FONDAMENTAUX|FONDAMENTALE|FONDAMENTAL/g, 'FONDAMENT')
    .replace(/SYSTEMES|SYSTEME/g, 'SYS')
    .replace(/ARCHITECTURE/g, 'ARCHI')
    .replace(/COMMUNICATION/g, 'COMM')
    .replace(/PROFESSIONNELLE|PROFESSIONNEL/g, 'PROF')
    .replace(/ORGANISATIONS|ORGANISATION/g, 'ORGA')
    .replace(/NUMERIQUES|NUMERIQUE/g, 'NUM')
    .replace(/STATISTIQUES|STATISTIQUE/g, 'STAT')
    .replace(/PROBABILITES|PROBABILITE/g, 'PROBA')
    .replace(/CRYPTOGRAPHIE/g, 'CRYPTO');
}

function isSubdividedUE(u: UE, codePN: string): boolean {
  const normPN = normalizeSearchKey(codePN);
  const rawCode = (u.code || '').toUpperCase();
  const rawName = (u.name || '').toUpperCase();
  const normCode = normalizeSearchKey(u.code);
  const normName = normalizeSearchKey(u.name);

  const subCodeRegex = new RegExp(`${codePN}[\\s_\\-\\.]*([0-9]+)`, 'i');
  if (subCodeRegex.test(rawCode) || subCodeRegex.test(rawName)) return true;
  if (/PART(?:IE)?[\s_\-]*[1-9]/i.test(rawName) || /PART(?:IE)?[\s_\-]*[1-9]/i.test(rawCode)) return true;

  for (let i = 1; i <= 4; i++) {
    if (normCode.includes(`${normPN}${i}`) || normName.includes(`${normPN}${i}`)) return true;
  }
  return false;
}

function extractSubIndex(subCodeOrName?: string): string | null {
  if (!subCodeOrName) return null;
  const match =
    subCodeOrName.match(/[-_.\s]([0-9]+)$/) ||
    subCodeOrName.match(/PART(?:IE)?[\s_\-]*([0-9]+)/i);
  return match ? match[1] : null;
}

function hasConflictingSubCode(matrixItem: ButSubjectMatrixItem, u: UE): boolean {
  if (!matrixItem.subCodePN) return false;
  const targetSubIdx = extractSubIndex(matrixItem.subCodePN);
  if (!targetSubIdx) return false;

  const rawCode = (u.code || '').toUpperCase();
  const rawName = (u.name || '').toUpperCase();
  const normCode = normalizeSearchKey(u.code);
  const normName = normalizeSearchKey(u.name);
  const normPN = normalizeSearchKey(matrixItem.codePN);

  for (let j = 1; j <= 4; j++) {
    const otherIdx = String(j);
    if (otherIdx === targetSubIdx) continue;

    const otherSubPattern = new RegExp(`${matrixItem.codePN}[\\s_\\-\\.]*${otherIdx}(?![0-9])`, 'i');
    if (otherSubPattern.test(rawCode) || otherSubPattern.test(rawName)) return true;
    if (/PART(?:IE)?[\s_\-]*1/i.test(rawName) && targetSubIdx !== '1') return true;
    if (/PART(?:IE)?[\s_\-]*2/i.test(rawName) && targetSubIdx !== '2') return true;
    if (/PART(?:IE)?[\s_\-]*3/i.test(rawName) && targetSubIdx !== '3') return true;

    if (normCode.includes(`${normPN}${otherIdx}`) || normName.includes(`${normPN}${otherIdx}`)) {
      return true;
    }
  }
  return false;
}

export function findMatchingUEForMatrixItem(
  matrixItem: ButSubjectMatrixItem,
  ues: UE[]
): UE | undefined {
  const normApogee = normalizeSearchKey(matrixItem.codeApogee);
  const normSub = normalizeSearchKey(matrixItem.subCodePN);
  const normPN = normalizeSearchKey(matrixItem.codePN);
  const normName = normalizeSearchKey(matrixItem.name);

  if (normApogee) {
    const match = ues.find((u) => {
      const uCode = normalizeSearchKey(u.code);
      const uId = normalizeSearchKey(u.id);
      const uName = normalizeSearchKey(u.name);
      if (uCode === normApogee || uId === normApogee || uName === normApogee) return true;
      if (normApogee.length >= 6) {
        return uCode.includes(normApogee) || uId.includes(normApogee) || uName.includes(normApogee);
      }
      return false;
    });
    if (match) return match;
  }

  if (normSub) {
    const match = ues.find((u) => {
      if (hasConflictingSubCode(matrixItem, u)) return false;
      const uCode = normalizeSearchKey(u.code);
      const uId = normalizeSearchKey(u.id);
      const uName = normalizeSearchKey(u.name);
      return (
        uCode === normSub ||
        uId === normSub ||
        (normSub.length >= 4 &&
          (uCode.includes(normSub) || uId.includes(normSub) || uName.includes(normSub)))
      );
    });
    if (match) return match;
  }

  if (normPN) {
    const match = ues.find((u) => {
      if (matrixItem.subCodePN) {
        if (hasConflictingSubCode(matrixItem, u)) return false;
        if (isSubdividedUE(u, matrixItem.codePN)) return false;
      }
      const uCode = normalizeSearchKey(u.code);
      const uId = normalizeSearchKey(u.id);
      const uName = normalizeSearchKey(u.name);
      return (
        uCode === normPN ||
        uId === normPN ||
        (normPN.length >= 3 &&
          (uCode.includes(normPN) || uId.includes(normPN) || uName.includes(normPN)))
      );
    });
    if (match) return match;
  }

  if (normName && normName.length >= 4) {
    const fuzzyMatrix = normalizeFuzzyKey(matrixItem.name);
    const match = ues.find((u) => {
      if (matrixItem.subCodePN && hasConflictingSubCode(matrixItem, u)) return false;
      const uNorm = normalizeSearchKey(u.name);
      if (uNorm === normName) return true;
      if (uNorm.length >= 6 && (uNorm.includes(normName) || normName.includes(uNorm))) return true;

      const fuzzyU = normalizeFuzzyKey(u.name);
      const fuzzyUCode = normalizeFuzzyKey(u.code);
      if (fuzzyU === fuzzyMatrix || fuzzyUCode === fuzzyMatrix) return true;
      return (
        fuzzyMatrix.length >= 5 && (fuzzyU.includes(fuzzyMatrix) || fuzzyMatrix.includes(fuzzyU))
      );
    });
    if (match) return match;
  }

  const keywordsMap: Record<string, string[]> = {
    'R1.06': ['DISCRET', 'DISCRETE', 'DISCRETES'],
    'R1.07': ['FONDAMENT', 'FONDAMENTAL', 'FONDAMENTAUX', 'OUTILS MATH', 'OUTIL MATH'],
    'R1.03': ['ARCHI', 'ORDINATEUR'],
    'R1.04': ['SYSTEME', 'EXPLOITATION'],
    'R2.07': ['GRAPHE', 'GRAPHES'],
    'R2.08': ['STAT', 'STATS', 'DESCRIPTIV'],
    'R2.09': ['NUMERIQUE', 'NUMERIQUES', 'METHODES NUM'],
    'R3.08': ['PROBA', 'PROBABILITE', 'PROBABILITES'],
    'R3.09': ['CRYPTO', 'CRYPTOGRAPHIE']
  };

  const kwList = keywordsMap[matrixItem.codePN];
  if (kwList && kwList.length > 0) {
    const match = ues.find((u) => {
      if (matrixItem.subCodePN && hasConflictingSubCode(matrixItem, u)) return false;
      const combined = `${u.code || ''} ${u.name || ''}`.toUpperCase();
      return kwList.some((kw) => combined.includes(kw));
    });
    if (match) return match;
  }

  return undefined;
}

export function getGradeOutOf20(grade: Grade): number | null {
  if (grade.value === 'En attente') return null;
  if (!grade.denominator || grade.denominator <= 0) return null;
  return (grade.numerator / grade.denominator) * 20;
}

export function parseExamCoef(title: string): number {
  try {
    const match =
      title.match(/coef(?:ficient)?[:\s]*([0-9]+(?:\.[0-9]+)?)/i) ||
      title.match(/\[([0-9]+(?:\.[0-9]+)?)\]/);
    if (match && match[1]) {
      const val = parseFloat(match[1]);
      if (!isNaN(val) && val > 0 && val <= 10) return val;
    }
  } catch {
    // Fallback to default weight 1
  }
  return 1;
}

export function resolveCoefficient(
  ue: UE,
  dept: DepartmentConfig,
  customCoefs: Record<string, number>,
  semesterId = 'S1'
): number {
  const code = (ue.code || '').trim().toUpperCase();
  const name = (ue.name || '').trim().toUpperCase();
  const fullText = `${code} ${name}`;
  const id = ue.id;

  const normalize = (s: string) =>
    s.replace(/[\.\-_ \t]/g, '').replace(/[ÉÈÊË]/g, 'E').toUpperCase();
  const cleanFull = normalize(fullText);

  if (customCoefs[code] !== undefined) return customCoefs[code];
  if (customCoefs[id] !== undefined) return customCoefs[id];
  for (const [k, v] of Object.entries(customCoefs)) {
    if (normalize(k) === normalize(code) || (code && normalize(code).includes(normalize(k)))) {
      return v;
    }
  }

  const findInDict = (dict?: Record<string, number>): number | null => {
    if (!dict) return null;
    const sortedKeys = Object.keys(dict).sort((a, b) => b.length - a.length);
    for (const key of sortedKeys) {
      const uKey = key.toUpperCase();
      const normKey = normalize(key);
      if (fullText.includes(uKey) || code === uKey) return dict[key];
      if (normKey.length >= 3 && cleanFull.includes(normKey)) return dict[key];
    }
    return null;
  };

  if (dept.semesterCoefs) {
    const activeSemKey = Object.keys(dept.semesterCoefs).find(
      (k) => k.toUpperCase() === semesterId.toUpperCase()
    );
    if (activeSemKey && dept.semesterCoefs[activeSemKey]) {
      const semResult = findInDict(dept.semesterCoefs[activeSemKey]);
      if (semResult !== null) return semResult;
    }
  }

  if (dept.defaultSubjectCoefs) {
    const defaultResult = findInDict(dept.defaultSubjectCoefs);
    if (defaultResult !== null) return defaultResult;
  }

  if (
    code.includes('SAE') ||
    code.includes('SAÉ') ||
    cleanFull.includes('SAE') ||
    fullText.includes('PROJET')
  ) {
    return 5.0;
  }
  if (cleanFull.includes('STAGE') || cleanFull.includes('ALTERNANCE')) return 10.0;
  if (cleanFull.includes('PORTFOLIO') || cleanFull.includes('PPP')) return 3.0;
  if (code.startsWith('R') || /R[1-6]\d{2}/.test(cleanFull)) return 3.0;

  return 2.0;
}

const EXPLICIT_AVG_EXACT_RE = /^moyenne(?:\s*\/\s*20)?$/;
const EXPLICIT_AVG_EXTENDED_RE =
  /^moyenne\s+(?:generale|finale|ue|matiere|module|ressource|[rs]\d\.\d{2}(?:[-_]\d+)?)(?:\s*\/\s*20)?$/;

function normalizeGradeTitleForAverageCheck(title: string, ueCode?: string): string {
  return cleanGradeTitle(title || '', ueCode)
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/\s+/g, ' ')
    .trim();
}

export function isExplicitAverageGrade(grade: Grade, ueCode?: string): boolean {
  const cleaned = normalizeGradeTitleForAverageCheck(grade.title || '', ueCode);
  return EXPLICIT_AVG_EXACT_RE.test(cleaned) || EXPLICIT_AVG_EXTENDED_RE.test(cleaned);
}

export function findExplicitAverageGrade(grades: Grade[], ueCode?: string): Grade | undefined {
  if (!grades || grades.length === 0) return undefined;
  let fallback: Grade | undefined;
  for (const g of grades) {
    if (getGradeOutOf20(g) === null) continue;
    const cleaned = normalizeGradeTitleForAverageCheck(g.title || '', ueCode);
    if (EXPLICIT_AVG_EXACT_RE.test(cleaned)) {
      return g;
    }
    if (!fallback && EXPLICIT_AVG_EXTENDED_RE.test(cleaned)) {
      fallback = g;
    }
  }
  return fallback;
}

export function computeUEAverage(ue: UE, extraSimulations: SimulatedGrade[] = []): number | null {
  const grades = ue.grades || [];
  const explicitAvgGrade = findExplicitAverageGrade(grades, ue.code);
  if (explicitAvgGrade) {
    const explicitMark = getGradeOutOf20(explicitAvgGrade);
    if (explicitMark !== null) {
      if (extraSimulations.length === 0) {
        return Math.round(explicitMark * 100) / 100;
      }
      let otherWeight = 0;
      for (const g of grades) {
        if (g === explicitAvgGrade) continue;
        if (getGradeOutOf20(g) !== null) {
          const scaleWeight = g.denominator > 0 && g.denominator < 20 ? g.denominator / 20 : 1;
          otherWeight += parseExamCoef(g.title) * scaleWeight;
        }
      }
      const baseWeight = otherWeight > 0 ? otherWeight : 1;
      let simPoints = explicitMark * baseWeight;
      let simWeight = baseWeight;
      for (const sim of extraSimulations) {
        if (sim.denominator > 0) {
          const scaleWeight = sim.denominator < 20 ? sim.denominator / 20 : 1;
          simPoints += (sim.score / sim.denominator) * 20 * scaleWeight;
          simWeight += scaleWeight;
        }
      }
      return Math.round((simPoints / simWeight) * 100) / 100;
    }
  }

  let totalPoints = 0;
  let totalWeight = 0;

  if (grades.length > 0) {
    for (const g of grades) {
      const mark = getGradeOutOf20(g);
      if (mark !== null) {
        const scaleWeight = g.denominator > 0 && g.denominator < 20 ? g.denominator / 20 : 1;
        const weight = parseExamCoef(g.title) * scaleWeight;
        totalPoints += mark * weight;
        totalWeight += weight;
      }
    }
  }

  for (const sim of extraSimulations) {
    if (sim.denominator > 0) {
      const mark = (sim.score / sim.denominator) * 20;
      const scaleWeight = sim.denominator < 20 ? sim.denominator / 20 : 1;
      totalPoints += mark * scaleWeight;
      totalWeight += scaleWeight;
    }
  }

  if (totalWeight === 0) return null;
  return Math.round((totalPoints / totalWeight) * 100) / 100;
}

export function calculateSemester(
  ues: UE[],
  dept?: DepartmentConfig,
  customCoefs: Record<string, number> = {},
  simulationsMap: Record<string, SimulatedGrade[]> = {},
  semesterId = 'S1'
): SemesterCalculationResult {
  const safeDept = dept || IUT_DEPARTMENTS[0];
  const subjects: CalculatedSubject[] = [];

  let totalWeightedPoints = 0;
  let totalCoeffs = 0;
  let totalWeightedPointsSim = 0;
  let totalCoeffsSim = 0;
  let lowestMark: number | null = null;
  let hasEliminatoryMark = false;

  for (const ue of ues) {
    const coef = resolveCoefficient(ue, safeDept, customCoefs, semesterId);
    const displayGrades = (ue.grades || []).filter((g) => !isExplicitAverageGrade(g, ue.code));
    const gradedCount = displayGrades.filter((g) => g.value !== 'En attente').length;
    const pendingCount = displayGrades.filter((g) => g.value === 'En attente').length;
    const simList = simulationsMap[ue.id] || [];

    const currentAvg = computeUEAverage(ue, []);
    const avgWithSim = computeUEAverage(ue, simList);

    if (currentAvg !== null) {
      totalWeightedPoints += currentAvg * coef;
      totalCoeffs += coef;
      if (lowestMark === null || currentAvg < lowestMark) lowestMark = currentAvg;
      if (currentAvg < 8.0) hasEliminatoryMark = true;
    }

    const activeAvg = avgWithSim !== null ? avgWithSim : currentAvg;
    if (activeAvg !== null) {
      totalWeightedPointsSim += activeAvg * coef;
      totalCoeffsSim += coef;
    }

    subjects.push({
      ueId: ue.id,
      code: ue.code || '',
      name: ue.name,
      currentAverage: currentAvg,
      coefficient: coef,
      gradedCount,
      pendingCount,
      simulatedGrades: simList,
      averageWithSimulation: avgWithSim
    });
  }

  const overallAverage =
    totalCoeffs > 0 ? Math.round((totalWeightedPoints / totalCoeffs) * 100) / 100 : null;
  const overallAverageWithSimulation =
    totalCoeffsSim > 0
      ? Math.round((totalWeightedPointsSim / totalCoeffsSim) * 100) / 100
      : overallAverage;

  let validationStatus: SemesterCalculationResult['validationStatus'] = 'PENDING';
  let validationMessage = 'En attente de notes supplémentaires';

  if (overallAverage !== null) {
    if (hasEliminatoryMark) {
      validationStatus = 'FAILING';
      validationMessage = `Note éliminatoire détectée (${lowestMark?.toFixed(2)}/20 < 8.0/20)`;
    } else if (overallAverage >= 10.0) {
      if (lowestMark !== null && lowestMark < 10.0) {
        validationStatus = 'COMPENSATION';
        validationMessage = 'Semestre compensable (moyenne ≥ 10 mais matière < 10)';
      } else {
        validationStatus = 'VALIDATED';
        validationMessage = 'Semestre validé (toutes les matières ≥ 10.0)';
      }
    } else {
      validationStatus = 'FAILING';
      validationMessage = `Moyenne insuffisante (${overallAverage.toFixed(2)}/20 < 10.0)`;
    }
  }

  return {
    subjects,
    overallAverage,
    overallAverageWithSimulation,
    totalCoefficients: totalCoeffs,
    validationStatus,
    validationMessage,
    hasEliminatoryMark,
    lowestMark
  };
}

export function calculateCompetencies(
  ues: UE[],
  semesterId = 'S1',
  parcours?: string,
  customOverrides: Record<string, number> = {},
  simulationsMap: Record<string, SimulatedGrade[]> = {}
): CompetencyCalculationResult {
  const sem = normalizeSemesterId(semesterId);
  const semNum = sem.replace(/[^1-6]/g, '') || '1';
  const matrix = getSemesterMatrix(sem, parcours);

  const compKeys: CompetencyId[] = ['c1', 'c2', 'c3', 'c4', 'c5', 'c6'];
  const competencies: CompetencyAverageResult[] = [];
  let hasEliminatorySubjectMark = false;

  for (const compId of compKeys) {
    const compNum = compId.replace('c', '');
    const code = `UE ${semNum}${compNum}`;
    const name = BUT_COMPETENCY_NAMES[compId] || `Compétence ${compNum}`;

    const compSubjects = matrix.filter((item) => {
      const c = item.coeffs[compId];
      return typeof c === 'number' && c > 0;
    });

    let weightedSum = 0;
    let totalCoeffsApplied = 0;
    const contributingSubjects: Array<{ code: string; name: string; score: number | null; coef: number }> =
      [];

    for (const matrixItem of compSubjects) {
      let coef = matrixItem.coeffs[compId] || 0;
      const sub = matrixItem.subCodePN;
      const pn = matrixItem.codePN;

      if (sub && customOverrides[`${compId}:${sub}`] !== undefined) {
        coef = customOverrides[`${compId}:${sub}`];
      } else if (sub && customOverrides[`${compId}_${sub}`] !== undefined) {
        coef = customOverrides[`${compId}_${sub}`];
      } else if (customOverrides[`${compId}:${pn}`] !== undefined) {
        coef = customOverrides[`${compId}:${pn}`];
      } else if (customOverrides[`${compId}_${pn}`] !== undefined) {
        coef = customOverrides[`${compId}_${pn}`];
      } else if (sub && customOverrides[sub] !== undefined) {
        coef = customOverrides[sub];
      } else if (customOverrides[pn] !== undefined) {
        coef = customOverrides[pn];
      }

      if (coef <= 0) continue;

      const matchingUE = findMatchingUEForMatrixItem(matrixItem, ues);
      const simList = matchingUE ? simulationsMap[matchingUE.id] || [] : [];
      const score = matchingUE ? computeUEAverage(matchingUE, simList) : null;

      if (score !== null) {
        weightedSum += score * coef;
        totalCoeffsApplied += coef;
        if (score < 8.0) hasEliminatorySubjectMark = true;
      }

      contributingSubjects.push({
        code: matrixItem.subCodePN || matrixItem.codePN,
        name: matrixItem.name,
        score,
        coef
      });
    }

    const average =
      totalCoeffsApplied > 0 ? Math.round((weightedSum / totalCoeffsApplied) * 100) / 100 : null;

    let status: CompetencyAverageResult['status'] = 'PENDING';
    if (average !== null) {
      if (average >= 10.0) status = 'VALIDATED';
      else if (average >= 8.0) status = 'COMPENSATION';
      else status = 'FAILING';
    }

    const compMeta = BUT_COMPETENCIES.find((c) => c.id === compId);
    const totalPossibleCoeffs =
      compSubjects.reduce((acc, it) => acc + (it.coeffs[compId] || 0), 0) || 100;

    competencies.push({
      competencyId: compId,
      code,
      name,
      shortName: compMeta?.shortName || name,
      average,
      totalCoeffsApplied,
      totalPossibleCoeffs,
      status,
      contributingSubjects
    });
  }

  let validatedCount = 0;
  let compensationCount = 0;
  let failingCount = 0;
  let pendingCount = 0;
  let lowestCompetencyAverage: number | null = null;
  let totalCompAvg = 0;
  let evaluatedCount = 0;

  for (const comp of competencies) {
    if (comp.average !== null) {
      evaluatedCount++;
      totalCompAvg += comp.average;
      if (lowestCompetencyAverage === null || comp.average < lowestCompetencyAverage) {
        lowestCompetencyAverage = comp.average;
      }
      if (comp.status === 'VALIDATED') validatedCount++;
      else if (comp.status === 'COMPENSATION') compensationCount++;
      else if (comp.status === 'FAILING') failingCount++;
    } else {
      pendingCount++;
    }
  }

  const hasEliminatoryMark = failingCount > 0;
  const semesterOverallAverage =
    evaluatedCount > 0 ? Math.round((totalCompAvg / evaluatedCount) * 100) / 100 : null;

  let overallStatus: CompetencyCalculationResult['overallStatus'] = 'PENDING';
  let validationMessage = 'En attente de notes supplémentaires';

  if (hasEliminatoryMark) {
    overallStatus = 'FAILING';
    validationMessage = `Note éliminatoire de compétence (< 8.0/20) : ${lowestCompetencyAverage?.toFixed(2)}/20`;
  } else if (validatedCount === 6) {
    overallStatus = 'VALIDATED';
    validationMessage = 'Semestre validé : les 6 compétences sont validées (≥ 10.0/20)';
  } else if (evaluatedCount === 6) {
    if (validatedCount >= 4) {
      overallStatus = 'COMPENSATION';
      validationMessage = `Semestre compensable : ${validatedCount}/6 compétences validées (≥ 10.0), aucune < 8.0/20`;
    } else {
      overallStatus = 'FAILING';
      validationMessage = `Semestre non validé : seulement ${validatedCount}/6 compétences validées (minimum 4 requis)`;
    }
  } else if (validatedCount >= 4) {
    overallStatus = 'COMPENSATION';
    validationMessage = `${validatedCount}/6 compétences déjà validées (en attente de ${pendingCount} compétence(s))`;
  } else {
    overallStatus = 'PENDING';
    validationMessage = `En attente de notes supplémentaires (${validatedCount}/6 validée(s))`;
  }

  return {
    competencies,
    validatedCount,
    compensationCount,
    failingCount,
    pendingCount,
    hasEliminatoryMark,
    hasEliminatorySubjectMark,
    lowestCompetencyAverage,
    overallStatus,
    validationMessage,
    semesterOverallAverage
  };
}
