export type CourseType = 'CM' | 'TD' | 'TP' | 'EXAM' | 'PROJECT' | 'PERSO' | 'OTHER';

export interface CourseEvent {
  id: string;
  rawTitle: string;
  title: string;
  code?: string;
  group?: string;
  type: CourseType;
  start: Date;
  end: Date;
  location: string;
  room?: string;
  building?: string;
  teacher: string;
  description: string;
  notes?: string;
  color?: string;
  isCustom?: boolean;
  // Overlap positioning helper
  colIndex?: number;
  totalCols?: number;
}

export interface CustomEventRecord {
  id: string;
  title: string;
  type: CourseType;
  start: string; // ISO string
  end: string;   // ISO string
  location: string;
  notes?: string;
  color?: string;
}

export interface Lyon1Profile {
  connected: boolean;
  authMode: 'cas' | 'manual' | 'demo';
  username?: string;
  displayName?: string;
  formation?: string;
  group?: string;
  detectedGroups?: string[];
  projectId?: string;
  resourceIds?: string[];
  session?: Record<string, Record<string, string>>;
  connectedAt?: string;
}

export interface TeacherScheduleResult {
  source: 'ade' | 'local';
  teacherName: string;
  resourceId: string | null;
  events: CourseEvent[];
  hint?: string;
}

export type TeacherGradientId = 'blue' | 'indigo' | 'emerald' | 'sunset' | 'slate';

export interface Preferences {
  url: string;
  theme: 'dark' | 'light';
  teacherGradient: TeacherGradientId;
  density: 'compact' | 'comfortable';
  startHour: number;
  endHour: number;
  colors: Record<string, string>;
  notes: Record<string, string>;
  customEvents: CustomEventRecord[];
  teacherIds: Record<string, string>;
  lyon1: Lyon1Profile;
  lastSync?: string;
}
