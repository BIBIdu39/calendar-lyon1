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
  colIndex?: number;
  totalCols?: number;
}

export interface CustomEventRecord {
  id: string;
  title: string;
  type: CourseType;
  start: string;
  end: string;
  location: string;
  notes?: string;
  color?: string;
}

export interface HomeworkItem {
  id: string;
  title: string;
  subject?: string;
  dueDate: string; // YYYY-MM-DD
  dueTime?: string; // HH:mm
  notes?: string;
  done: boolean;
  createdAt: number;
}

export interface AdeCandidate {
  resourceId: string;
  projectId: string;
  name: string;
  eventsCount: number;
  activeWeeks: number;
  isAlternance?: boolean;
}

export interface Lyon1Profile {
  connected: boolean;
  authMode: 'cas_disposable' | 'manual' | 'none';
  displayName?: string;
  formation?: string;
  group?: string;
  detectedGroups?: string[];
  connectedAt?: string;
}

export interface TeacherScheduleResult {
  source: 'ade' | 'local';
  teacherName: string;
  events: CourseEvent[];
  resourceId?: string;
  hint?: string;
}

export type TeacherGradientId = 'blue' | 'indigo' | 'emerald' | 'sunset' | 'slate';

export interface Preferences {
  theme: 'dark' | 'light';
  teacherGradient: TeacherGradientId;
  density: 'compact' | 'comfortable';
  startHour: number;
  endHour: number;
  colors: Record<string, string>;
  notes: Record<string, string>;
  customEvents: CustomEventRecord[];
  homeworks: HomeworkItem[];
  teacherIds?: Record<string, string>;
  lyon1: Lyon1Profile;
  lastSync?: string;
}
