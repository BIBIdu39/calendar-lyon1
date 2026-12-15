import { nativeBridge, type NativeBootstrapState } from '#lib/native-bridge.ts';
import {
  IUT_DEPARTMENTS,
  detectDepartmentAndSemester,
  type DepartmentConfig
} from './iutDepartments';
import {
  calculateCompetencies,
  calculateSemester,
  isExplicitAverageGrade
} from './gradeCalculator';
import {
  isAbsenceOrAttendanceUe,
  isTomussPlaceholderUe,
  mergeRssIntoSemesters,
  parseTomussHtml,
  parseTomussRss,
  sanitizeAndDeduplicateSemesters
} from './tomussParser';
import { decodeQRToProfile, encodeProfileToQR } from './qrShareService';
import {
  DEFAULT_NOTES_SETTINGS,
  type CoefficientProfile,
  type CompetencyCalculationResult,
  type NotifAlertMode,
  type NotifDetailMode,
  type Semester,
  type SemesterCalculationResult,
  type SimulatedGrade,
  type SubjectSortOption,
  type UE
} from './types';

export type { SubjectSortOption, NotifAlertMode, NotifDetailMode };
export { DEFAULT_NOTES_SETTINGS };

interface PersistedNotesState {
  selectedDeptId: string;
  selectedSemesterId: string;
  selectedParcours: 'A' | 'B' | 'C';
  profiles: CoefficientProfile[];
  activeProfileByDept: Record<string, string>;
  simulationsMap: Record<string, SimulatedGrade[]>;
  hiddenUeIds: string[];
  showSearchBar: boolean;
  showAllFilter: boolean;
  showWaitingFilter: boolean;
  showEmptyFilter: boolean;
  showAbsenceSections: boolean;
  showAveragesTab: boolean;
  hidePendingInAverages: boolean;
  subjectSortOption: SubjectSortOption;
  notifAlertMode: NotifAlertMode;
  notifDetailMode: NotifDetailMode;
  hapticsEnabled: boolean;
  coefOnboardingDone: boolean;
  cachedSemesters?: Semester[];
}

function defaultProfile(deptId: string): CoefficientProfile {
  return {
    id: `default_official_${deptId}`,
    name: 'Officiel IUT Lyon 1',
    departmentId: deptId,
    semesterId: 'S1',
    isDefault: true,
    customOverrides: {},
    createdAt: Date.now(),
    updatedAt: Date.now()
  };
}

function generateProfileId(prefix = 'prof'): string {
  return `${prefix}_${Date.now().toString(36)}_${Math.random().toString(36).slice(2, 7)}`;
}

export function createNotesStore() {
  let semesters = $state<Semester[]>([]);
  let activeSemesterIndex = $state(0);
  let selectedDeptId = $state('info');
  let selectedSemesterId = $state('S1');
  let selectedParcours = $state<'A' | 'B' | 'C'>('A');
  let profiles = $state<CoefficientProfile[]>([defaultProfile('info')]);
  let activeProfileByDept = $state<Record<string, string>>({ info: 'default_official_info' });
  let simulationsMap = $state<Record<string, SimulatedGrade[]>>({});
  let hiddenUeIds = $state<string[]>([]);

  let showSearchBar = $state(DEFAULT_NOTES_SETTINGS.showSearchBar);
  let showAllFilter = $state(DEFAULT_NOTES_SETTINGS.showAllFilter);
  let showWaitingFilter = $state(DEFAULT_NOTES_SETTINGS.showWaitingFilter);
  let showEmptyFilter = $state(DEFAULT_NOTES_SETTINGS.showEmptyFilter);
  let showAbsenceSections = $state(DEFAULT_NOTES_SETTINGS.showAbsenceSections);
  let showAveragesTab = $state(DEFAULT_NOTES_SETTINGS.showAveragesTab);
  let hidePendingInAverages = $state(DEFAULT_NOTES_SETTINGS.hidePendingInAverages);
  let subjectSortOption = $state<SubjectSortOption>(DEFAULT_NOTES_SETTINGS.subjectSortOption);
  let notifAlertMode = $state<NotifAlertMode>(DEFAULT_NOTES_SETTINGS.notifAlertMode);
  let notifDetailMode = $state<NotifDetailMode>(DEFAULT_NOTES_SETTINGS.notifDetailMode);
  let hapticsEnabled = $state(DEFAULT_NOTES_SETTINGS.hapticsEnabled);
  let coefOnboardingDone = $state(DEFAULT_NOTES_SETTINGS.coefOnboardingDone);

  let hasTomussSource = $state(false);
  let tomussExpired = $state(false);
  let lastSyncMs = $state(0);
  let loading = $state(false);
  let error = $state<string | null>(null);
  let searchQuery = $state('');
  let lastParsedTomussSig = '';

  let currentSemester = $derived(semesters[activeSemesterIndex] || semesters[0] || null);

  let rawUes = $derived<UE[]>(
    (currentSemester?.ues || []).filter((u) => !isTomussPlaceholderUe(u))
  );

  let absenceUes = $derived.by<UE[]>(() => {
    return rawUes.filter((u) => isAbsenceOrAttendanceUe(u));
  });

  let visibleUes = $derived.by<UE[]>(() => {
    return rawUes.filter((u) => {
      if (hiddenUeIds.includes(u.id)) return false;
      if (!showAbsenceSections && isAbsenceOrAttendanceUe(u)) return false;
      return true;
    });
  });

  let hiddenUes = $derived.by<UE[]>(() => {
    if (!hiddenUeIds || hiddenUeIds.length === 0) return [];
    return rawUes.filter((u) => hiddenUeIds.includes(u.id));
  });

  let stats = $derived.by(() => {
    let scoredCount = 0;
    let waitingCount = 0;
    for (const ue of visibleUes) {
      for (const g of ue.grades || []) {
        if (isExplicitAverageGrade(g, ue.code)) continue;
        const num = parseFloat(g.value);
        if (g.value === 'En attente' || isNaN(num)) {
          waitingCount++;
        } else if (g.denominator > 0) {
          scoredCount++;
        }
      }
    }
    return { scoredCount, waitingCount };
  });

  let selectedDepartment = $derived<DepartmentConfig>(
    IUT_DEPARTMENTS.find((d) => d.id === selectedDeptId) || IUT_DEPARTMENTS[0]
  );

  let departmentProfiles = $derived(
    profiles.filter((p) => p.departmentId === selectedDeptId)
  );

  let activeProfile = $derived.by<CoefficientProfile>(() => {
    const deptList = profiles.filter((p) => p.departmentId === selectedDeptId);
    const activeId = activeProfileByDept[selectedDeptId];
    return deptList.find((p) => p.id === activeId) || deptList[0] || defaultProfile(selectedDeptId);
  });

  let semesterCalculation = $derived.by<SemesterCalculationResult>(() => {
    return calculateSemester(
      visibleUes,
      selectedDepartment,
      activeProfile.customOverrides || {},
      simulationsMap,
      selectedSemesterId
    );
  });

  let competencyCalculation = $derived.by<CompetencyCalculationResult | null>(() => {
    if (selectedDeptId !== 'info') return null;
    return calculateCompetencies(
      visibleUes,
      selectedSemesterId,
      selectedParcours,
      activeProfile.customOverrides || {},
      simulationsMap
    );
  });

  function persistNotesState() {
    const payload: PersistedNotesState = {
      selectedDeptId,
      selectedSemesterId,
      selectedParcours,
      profiles,
      activeProfileByDept,
      simulationsMap,
      hiddenUeIds,
      showSearchBar,
      showAllFilter,
      showWaitingFilter,
      showEmptyFilter,
      showAbsenceSections,
      showAveragesTab,
      hidePendingInAverages,
      subjectSortOption,
      notifAlertMode,
      notifDetailMode,
      hapticsEnabled,
      coefOnboardingDone,
      cachedSemesters: semesters
    };
    nativeBridge.saveNotesState(payload);
  }

  function hydrateFromBootstrap(boot: NativeBootstrapState) {
    tomussExpired = Boolean(boot.tomussExpired);
    lastSyncMs = boot.lastSyncTomussMs || 0;
    hasTomussSource = Boolean(boot.hasTomussRssUrl || boot.tomussHtml || boot.tomussRss);

    let savedState: Partial<PersistedNotesState> = {};
    try {
      if (boot.notesStateJson) {
        savedState = JSON.parse(boot.notesStateJson) as Partial<PersistedNotesState>;
      }
    } catch {
      savedState = {};
    }

    if (Array.isArray(savedState.profiles) && savedState.profiles.length > 0) {
      profiles = savedState.profiles;
    }
    if (savedState.activeProfileByDept && typeof savedState.activeProfileByDept === 'object') {
      activeProfileByDept = savedState.activeProfileByDept;
    }
    if (savedState.simulationsMap && typeof savedState.simulationsMap === 'object') {
      simulationsMap = savedState.simulationsMap;
    }
    if (Array.isArray(savedState.hiddenUeIds)) {
      hiddenUeIds = savedState.hiddenUeIds;
    }

    showSearchBar =
      typeof savedState.showSearchBar === 'boolean'
        ? savedState.showSearchBar
        : DEFAULT_NOTES_SETTINGS.showSearchBar;
    showAllFilter =
      typeof savedState.showAllFilter === 'boolean'
        ? savedState.showAllFilter
        : DEFAULT_NOTES_SETTINGS.showAllFilter;
    showWaitingFilter =
      typeof savedState.showWaitingFilter === 'boolean'
        ? savedState.showWaitingFilter
        : DEFAULT_NOTES_SETTINGS.showWaitingFilter;
    showEmptyFilter =
      typeof savedState.showEmptyFilter === 'boolean'
        ? savedState.showEmptyFilter
        : DEFAULT_NOTES_SETTINGS.showEmptyFilter;
    showAbsenceSections =
      typeof savedState.showAbsenceSections === 'boolean'
        ? savedState.showAbsenceSections
        : DEFAULT_NOTES_SETTINGS.showAbsenceSections;
    showAveragesTab =
      typeof savedState.showAveragesTab === 'boolean'
        ? savedState.showAveragesTab
        : DEFAULT_NOTES_SETTINGS.showAveragesTab;
    hidePendingInAverages =
      typeof savedState.hidePendingInAverages === 'boolean'
        ? savedState.hidePendingInAverages
        : DEFAULT_NOTES_SETTINGS.hidePendingInAverages;
    subjectSortOption = savedState.subjectSortOption || DEFAULT_NOTES_SETTINGS.subjectSortOption;
    notifAlertMode = savedState.notifAlertMode || DEFAULT_NOTES_SETTINGS.notifAlertMode;
    notifDetailMode = savedState.notifDetailMode || DEFAULT_NOTES_SETTINGS.notifDetailMode;
    hapticsEnabled =
      typeof savedState.hapticsEnabled === 'boolean'
        ? savedState.hapticsEnabled
        : DEFAULT_NOTES_SETTINGS.hapticsEnabled;
    coefOnboardingDone =
      typeof savedState.coefOnboardingDone === 'boolean'
        ? savedState.coefOnboardingDone
        : DEFAULT_NOTES_SETTINGS.coefOnboardingDone;

    if (savedState.selectedDeptId) selectedDeptId = savedState.selectedDeptId;
    if (savedState.selectedSemesterId) selectedSemesterId = savedState.selectedSemesterId;
    if (savedState.selectedParcours) selectedParcours = savedState.selectedParcours;

    const tomussSig = `${boot.tomussHtml || ''}\u0000${boot.tomussRss || ''}`;
    if (semesters.length > 0 && tomussSig === lastParsedTomussSig && tomussSig !== '\u0000') {
      return;
    }

    let builtSemesters: Semester[] = Array.isArray(savedState.cachedSemesters)
      ? sanitizeAndDeduplicateSemesters(savedState.cachedSemesters)
      : [];

    if (boot.tomussHtml) {
      try {
        const htmlSemesters = parseTomussHtml(boot.tomussHtml);
        if (htmlSemesters.length > 0) {
          builtSemesters = htmlSemesters;
        }
      } catch {
        // Keep existing cached semesters
      }
    }

    if (boot.tomussRss) {
      const rssSemesters = parseTomussRss(boot.tomussRss);
      if (rssSemesters.length > 0) {
        builtSemesters = mergeRssIntoSemesters(builtSemesters, rssSemesters);
      }
    }

    semesters = sanitizeAndDeduplicateSemesters(builtSemesters);
    lastParsedTomussSig = tomussSig;

    if (
      !savedState.selectedDeptId &&
      builtSemesters.length > 0 &&
      builtSemesters[0].ues.length > 0
    ) {
      const detected = detectDepartmentAndSemester(
        builtSemesters[0].ues,
        builtSemesters[0].name
      );
      selectedDeptId = detected.department.id;
      selectedSemesterId = detected.semesterId;
    }
  }

  async function syncNotes() {
    loading = true;
    error = null;
    try {
      const res = await nativeBridge.syncService('tomuss');
      if (res.bootstrap) {
        hydrateFromBootstrap(res.bootstrap);
        persistNotesState();
      }
      if (res.error) error = res.error;
    } catch (e: any) {
      error = e?.message || 'Erreur lors de la synchronisation Tomuss.';
    } finally {
      loading = false;
    }
  }

  function setDepartment(deptId: string) {
    selectedDeptId = deptId;
    if (!profiles.some((p) => p.departmentId === deptId)) {
      const prof = defaultProfile(deptId);
      profiles = [...profiles, prof];
      activeProfileByDept = { ...activeProfileByDept, [deptId]: prof.id };
    }
    persistNotesState();
  }

  function setSemesterId(semId: string) {
    selectedSemesterId = semId;
    persistNotesState();
  }

  function setParcours(parcours: 'A' | 'B' | 'C') {
    selectedParcours = parcours;
    persistNotesState();
  }

  function setShowSearchBar(val: boolean) {
    showSearchBar = val;
    if (!val) searchQuery = '';
    persistNotesState();
  }

  function setShowAllFilter(val: boolean) {
    showAllFilter = val;
    persistNotesState();
  }

  function setShowWaitingFilter(val: boolean) {
    showWaitingFilter = val;
    persistNotesState();
  }

  function setShowEmptyFilter(val: boolean) {
    showEmptyFilter = val;
    persistNotesState();
  }

  function setShowAbsenceSections(val: boolean) {
    showAbsenceSections = val;
    persistNotesState();
  }

  function setShowAveragesTab(val: boolean) {
    showAveragesTab = val;
    persistNotesState();
  }

  function setSortOption(sort: SubjectSortOption) {
    subjectSortOption = sort;
    persistNotesState();
  }

  function setHidePendingInAverages(val: boolean) {
    hidePendingInAverages = val;
    persistNotesState();
  }

  function setNotifAlertMode(mode: NotifAlertMode) {
    notifAlertMode = mode;
    persistNotesState();
  }

  function setNotifDetailMode(mode: NotifDetailMode) {
    notifDetailMode = mode;
    persistNotesState();
  }

  function setHapticsEnabled(val: boolean) {
    hapticsEnabled = val;
    persistNotesState();
  }

  function setCoefOnboardingDone(val: boolean) {
    coefOnboardingDone = val;
    persistNotesState();
  }

  function hideUe(ueId: string) {
    if (!hiddenUeIds.includes(ueId)) {
      hiddenUeIds = [...hiddenUeIds, ueId];
      persistNotesState();
    }
  }

  function unhideUe(ueId: string) {
    hiddenUeIds = hiddenUeIds.filter((id) => id !== ueId);
    persistNotesState();
  }

  function restoreAllHiddenUes() {
    hiddenUeIds = [];
    persistNotesState();
  }

  function setCustomCoefficient(key: string, coef: number) {
    const safeCoef = Math.max(0, Math.min(100, Number(coef) || 0));
    const current = activeProfile;
    const updated: CoefficientProfile = {
      ...current,
      customOverrides: { ...current.customOverrides, [key]: safeCoef },
      updatedAt: Date.now()
    };
    profiles = profiles.map((p) => (p.id === current.id ? updated : p));
    persistNotesState();
  }

  function setBatchCustomCoefficients(overrides: Record<string, number>) {
    const current = activeProfile;
    const cleaned: Record<string, number> = { ...current.customOverrides };
    for (const [k, v] of Object.entries(overrides)) {
      const n = Number(v);
      if (!isNaN(n) && n >= 0 && n <= 100) {
        cleaned[k] = n;
      }
    }
    const updated: CoefficientProfile = {
      ...current,
      customOverrides: cleaned,
      updatedAt: Date.now()
    };
    profiles = profiles.map((p) => (p.id === current.id ? updated : p));
    coefOnboardingDone = true;
    persistNotesState();
  }

  function setAllCoefficientsToOne() {
    const current = activeProfile;
    const overrides: Record<string, number> = { ...current.customOverrides };
    for (const u of visibleUes) {
      if (u.code) overrides[u.code.toUpperCase()] = 1.0;
      overrides[u.id] = 1.0;
    }
    const updated: CoefficientProfile = {
      ...current,
      customOverrides: overrides,
      updatedAt: Date.now()
    };
    profiles = profiles.map((p) => (p.id === current.id ? updated : p));
    persistNotesState();
  }

  function resetActiveCoefficients() {
    const current = activeProfile;
    const updated: CoefficientProfile = {
      ...current,
      customOverrides: {},
      updatedAt: Date.now()
    };
    profiles = profiles.map((p) => (p.id === current.id ? updated : p));
    persistNotesState();
  }

  function setActiveProfile(profileId: string) {
    const found = profiles.find((p) => p.id === profileId && p.departmentId === selectedDeptId);
    if (!found) return;
    activeProfileByDept = { ...activeProfileByDept, [selectedDeptId]: found.id };
    if (found.parcours) selectedParcours = found.parcours;
    persistNotesState();
  }

  function createProfile(name: string, baseProfileId?: string): CoefficientProfile {
    const base = baseProfileId ? profiles.find((p) => p.id === baseProfileId) : activeProfile;
    const prof: CoefficientProfile = {
      id: generateProfileId('prof'),
      name: name.trim() || 'Mon profil',
      departmentId: selectedDeptId,
      semesterId: selectedSemesterId,
      parcours: selectedParcours,
      isDefault: false,
      customOverrides: base ? { ...base.customOverrides } : {},
      createdAt: Date.now(),
      updatedAt: Date.now()
    };
    profiles = [...profiles, prof];
    activeProfileByDept = { ...activeProfileByDept, [selectedDeptId]: prof.id };
    persistNotesState();
    return prof;
  }

  function duplicateProfile(profileId: string): CoefficientProfile | null {
    const src = profiles.find((p) => p.id === profileId);
    if (!src) return null;
    return createProfile(`${src.name} (Copie)`, src.id);
  }

  function renameProfile(profileId: string, newName: string) {
    const clean = newName.trim();
    if (!clean) return;
    profiles = profiles.map((p) =>
      p.id === profileId ? { ...p, name: clean, updatedAt: Date.now() } : p
    );
    persistNotesState();
  }

  function deleteProfile(profileId: string): boolean {
    const target = profiles.find((p) => p.id === profileId);
    if (!target || target.isDefault) return false;
    profiles = profiles.filter((p) => p.id !== profileId);
    if (activeProfileByDept[target.departmentId] === profileId) {
      const fallback = profiles.find((p) => p.departmentId === target.departmentId);
      if (fallback) {
        activeProfileByDept = { ...activeProfileByDept, [target.departmentId]: fallback.id };
      }
    }
    persistNotesState();
    return true;
  }

  function exportActiveProfileCode(): string {
    return encodeProfileToQR({
      ...activeProfile,
      semesterId: selectedSemesterId,
      parcours: selectedParcours
    });
  }

  function importProfileFromCode(rawCode: string): { ok: boolean; profileName?: string; error?: string } {
    const decoded = decodeQRToProfile(rawCode);
    if (!decoded) {
      return { ok: false, error: 'Code de profil invalide (format TOMUSS_COEFS:1:... attendu).' };
    }
    const deptId = decoded.departmentId || selectedDeptId;
    const newProf: CoefficientProfile = {
      id: generateProfileId('import'),
      name: decoded.name || 'Profil importé',
      departmentId: deptId,
      semesterId: decoded.semesterId || selectedSemesterId,
      parcours: decoded.parcours,
      isDefault: false,
      customOverrides: decoded.customOverrides || {},
      createdAt: Date.now(),
      updatedAt: Date.now()
    };
    profiles = [...profiles, newProf];
    selectedDeptId = deptId;
    if (newProf.semesterId) selectedSemesterId = newProf.semesterId;
    if (newProf.parcours) selectedParcours = newProf.parcours;
    activeProfileByDept = { ...activeProfileByDept, [deptId]: newProf.id };
    persistNotesState();
    return { ok: true, profileName: newProf.name };
  }

  function addSimulation(ueId: string, title: string, score: number, denominator = 20) {
    if (isNaN(score) || denominator <= 0) return;
    const currentList = simulationsMap[ueId] || [];
    simulationsMap = {
      ...simulationsMap,
      [ueId]: [...currentList, { title: title.trim() || 'Simulation', score, denominator }]
    };
    persistNotesState();
  }

  function removeSimulation(ueId: string, index: number) {
    const currentList = simulationsMap[ueId] || [];
    const nextList = currentList.filter((_, i) => i !== index);
    const nextMap = { ...simulationsMap };
    if (nextList.length === 0) {
      delete nextMap[ueId];
    } else {
      nextMap[ueId] = nextList;
    }
    simulationsMap = nextMap;
    persistNotesState();
  }

  function clearAllLocal() {
    semesters = [];
    simulationsMap = {};
    hiddenUeIds = [];
    showSearchBar = DEFAULT_NOTES_SETTINGS.showSearchBar;
    showAllFilter = DEFAULT_NOTES_SETTINGS.showAllFilter;
    showWaitingFilter = DEFAULT_NOTES_SETTINGS.showWaitingFilter;
    showEmptyFilter = DEFAULT_NOTES_SETTINGS.showEmptyFilter;
    showAbsenceSections = DEFAULT_NOTES_SETTINGS.showAbsenceSections;
    showAveragesTab = DEFAULT_NOTES_SETTINGS.showAveragesTab;
    hidePendingInAverages = DEFAULT_NOTES_SETTINGS.hidePendingInAverages;
    subjectSortOption = DEFAULT_NOTES_SETTINGS.subjectSortOption;
    notifAlertMode = DEFAULT_NOTES_SETTINGS.notifAlertMode;
    notifDetailMode = DEFAULT_NOTES_SETTINGS.notifDetailMode;
    hapticsEnabled = DEFAULT_NOTES_SETTINGS.hapticsEnabled;
    coefOnboardingDone = DEFAULT_NOTES_SETTINGS.coefOnboardingDone;
    hasTomussSource = false;
    tomussExpired = false;
    lastSyncMs = 0;
    lastParsedTomussSig = '';
    error = null;
  }

  return {
    get semesters() {
      return semesters;
    },
    get activeSemesterIndex() {
      return activeSemesterIndex;
    },
    set activeSemesterIndex(idx: number) {
      activeSemesterIndex = idx;
    },
    get currentSemester() {
      return currentSemester;
    },
    get rawUes() {
      return rawUes;
    },
    get visibleUes() {
      return visibleUes;
    },
    get hiddenUes() {
      return hiddenUes;
    },
    get absenceUes() {
      return absenceUes;
    },
    get stats() {
      return stats;
    },
    get showSearchBar() {
      return showSearchBar;
    },
    get showAllFilter() {
      return showAllFilter;
    },
    get showWaitingFilter() {
      return showWaitingFilter;
    },
    get showEmptyFilter() {
      return showEmptyFilter;
    },
    get showAbsenceSections() {
      return showAbsenceSections;
    },
    get showAveragesTab() {
      return showAveragesTab;
    },
    get subjectSortOption() {
      return subjectSortOption;
    },
    get hidePendingInAverages() {
      return hidePendingInAverages;
    },
    get notifAlertMode() {
      return notifAlertMode;
    },
    get notifDetailMode() {
      return notifDetailMode;
    },
    get hapticsEnabled() {
      return hapticsEnabled;
    },
    get coefOnboardingDone() {
      return coefOnboardingDone;
    },
    get selectedDeptId() {
      return selectedDeptId;
    },
    get selectedDepartment() {
      return selectedDepartment;
    },
    get selectedSemesterId() {
      return selectedSemesterId;
    },
    get selectedParcours() {
      return selectedParcours;
    },
    get departmentProfiles() {
      return departmentProfiles;
    },
    get activeProfile() {
      return activeProfile;
    },
    get semesterCalculation() {
      return semesterCalculation;
    },
    get competencyCalculation() {
      return competencyCalculation;
    },
    get simulationsMap() {
      return simulationsMap;
    },
    get hasTomussSource() {
      return hasTomussSource;
    },
    get tomussExpired() {
      return tomussExpired;
    },
    get lastSyncMs() {
      return lastSyncMs;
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
    set searchQuery(q: string) {
      searchQuery = q;
    },
    hydrateFromBootstrap,
    syncNotes,
    setDepartment,
    setSemesterId,
    setParcours,
    setShowSearchBar,
    setShowAllFilter,
    setShowWaitingFilter,
    setShowEmptyFilter,
    setShowAbsenceSections,
    setShowAveragesTab,
    setSortOption,
    setHidePendingInAverages,
    setNotifAlertMode,
    setNotifDetailMode,
    setHapticsEnabled,
    setCoefOnboardingDone,
    hideUe,
    unhideUe,
    restoreAllHiddenUes,
    setCustomCoefficient,
    setBatchCustomCoefficients,
    setAllCoefficientsToOne,
    resetActiveCoefficients,
    setActiveProfile,
    createProfile,
    duplicateProfile,
    renameProfile,
    deleteProfile,
    exportActiveProfileCode,
    importProfileFromCode,
    addSimulation,
    removeSimulation,
    clearAllLocal
  };
}

export const notesStore = createNotesStore();
