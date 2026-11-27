export interface Grade {
  id: string;
  title: string;
  value: string;
  numerator: number;
  denominator: number;
  average: number;
  rank: number;
  totalStudents: number;
  dateIso?: string;
}

export interface UE {
  id: string;
  name: string;
  code: string;
  teachers: string[];
  grades: Grade[];
}

export interface Semester {
  id: string;
  name: string;
  ues: UE[];
  url?: string;
}

export interface CoefficientProfile {
  id: string;
  name: string;
  departmentId: string;
  semesterId: string;
  parcours?: 'A' | 'B' | 'C';
  isDefault?: boolean;
  customOverrides: Record<string, number>;
  createdAt: number;
  updatedAt: number;
}

export interface SimulatedGrade {
  title: string;
  score: number;
  denominator: number;
}

export interface CalculatedSubject {
  ueId: string;
  code: string;
  name: string;
  currentAverage: number | null;
  coefficient: number;
  gradedCount: number;
  pendingCount: number;
  simulatedGrades: SimulatedGrade[];
  averageWithSimulation: number | null;
}

export interface SemesterCalculationResult {
  subjects: CalculatedSubject[];
  overallAverage: number | null;
  overallAverageWithSimulation: number | null;
  totalCoefficients: number;
  validationStatus: 'VALIDATED' | 'COMPENSATION' | 'FAILING' | 'PENDING';
  validationMessage: string;
  hasEliminatoryMark: boolean;
  lowestMark: number | null;
}

export interface CompetencyAverageResult {
  competencyId: 'c1' | 'c2' | 'c3' | 'c4' | 'c5' | 'c6';
  code: string;
  name: string;
  shortName: string;
  average: number | null;
  totalCoeffsApplied: number;
  totalPossibleCoeffs: number;
  status: 'VALIDATED' | 'COMPENSATION' | 'FAILING' | 'PENDING';
  contributingSubjects: Array<{ code: string; name: string; score: number | null; coef: number }>;
}

export interface CompetencyCalculationResult {
  competencies: CompetencyAverageResult[];
  validatedCount: number;
  compensationCount: number;
  failingCount: number;
  pendingCount: number;
  hasEliminatoryMark: boolean;
  hasEliminatorySubjectMark: boolean;
  lowestCompetencyAverage: number | null;
  overallStatus: 'VALIDATED' | 'COMPENSATION' | 'FAILING' | 'PENDING';
  validationMessage: string;
  semesterOverallAverage: number | null;
}
