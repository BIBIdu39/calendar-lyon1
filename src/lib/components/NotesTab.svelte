<script lang="ts">
  import {
    notesStore,
    type NotifAlertMode,
    type NotifDetailMode,
    type SubjectSortOption
  } from '#lib/notes/notesStore.svelte.ts';
  import { IUT_DEPARTMENTS } from '#lib/notes/iutDepartments.ts';
  import {
    computeUEAverage,
    findExplicitAverageGrade,
    getGradeOutOf20,
    isExplicitAverageGrade,
    parseExamCoef
  } from '#lib/notes/gradeCalculator.ts';
  import type { UE } from '#lib/notes/types.ts';
  import { nativeBridge } from '#lib/native-bridge.ts';
  import { registerBackHandler } from '#lib/back-handler.ts';
  import { onMount } from 'svelte';
  import PullToRefresh from '#lib/components/PullToRefresh.svelte';
  import {
    Search,
    X,
    Award,
    BookOpen,
    AlertTriangle,
    Plus,
    Trash2,
    RotateCcw,
    ChevronDown,
    ChevronUp,
    Eye,
    EyeOff,
    FlaskConical,
    FolderOpen,
    Share2,
    Copy,
    Check,
    ArrowUpDown,
    Minus,
    SlidersHorizontal,
    ArrowLeft,
    Clock,
    Bell,
    Calculator,
    FileText
  } from 'lucide-svelte';

  let {
    onRequestReconfigure,
    openSettingsSignal = 0
  }: {
    onRequestReconfigure: () => void;
    openSettingsSignal?: number;
  } = $props();

  let subTab = $state<'grades' | 'averages'>('grades');
  let showWaitingPage = $state(false);
  let showNotesSettings = $state(false);
  let settingsTab = $state<'notes' | 'moyennes' | 'alertes'>('notes');

  // --- Mes notes states ---
  type FilterOption = 'graded' | 'all' | 'waiting' | 'empty';
  let activeFilter = $state<FilterOption>('graded');
  let expandedUeIds = $state<Record<string, boolean>>({});

  // --- Moyennes & Simu states ---
  let averagesMode = $state<'subjects' | 'competencies'>('subjects');
  let simActive = $state(false);
  let simTargetUeId = $state('');
  let simScoreInput = $state('16');
  let simTitleInput = $state('Simulation');
  let ignoredUeIds = $state<Record<string, boolean>>({});
  let expandedCompIds = $state<Record<string, boolean>>({});
  let showProfileModal = $state(false);
  let newProfileName = $state('');
  let renameTargetId = $state<string | null>(null);
  let renameInput = $state('');
  let importCodeInput = $state('');
  let profileFeedback = $state<string | null>(null);
  let copiedShare = $state(false);

  // --- Settings sub-modals / confirmations (App_Notes_V6 parity) ---
  let managingUes = $state(false);
  let showManualCoefModal = $state(false);
  let draftCoefs = $state<Record<string, string>>({});
  let pendingConfirmAction = $state<'reset_iut' | 'all_one' | null>(null);
  let settingsFeedback = $state<string | null>(null);

  const semesterOptions = ['S1', 'S2', 'S3', 'S4', 'S5', 'S6'];
  const parcoursOptions: { id: 'A' | 'B' | 'C'; label: string }[] = [
    { id: 'A', label: 'Parcours A · RACD' },
    { id: 'B', label: 'Parcours B · DACS' },
    { id: 'C', label: 'Parcours C · AGED' }
  ];
  const quickCoefChips = [0.5, 1, 1.5, 2, 3, 4];
  const sortOptionsList: { key: SubjectSortOption; label: string }[] = [
    { key: 'default', label: 'Ordre Tomuss' },
    { key: 'highest', label: 'Moyenne ↓' },
    { key: 'lowest', label: 'Moyenne ↑' },
    { key: 'alpha', label: 'A → Z' },
    { key: 'recent', label: 'Récentes' }
  ];

  function haptic(kind: 'light' | 'medium' | 'selection' = 'light') {
    if (!notesStore.hapticsEnabled) return;
    nativeBridge.haptic(kind);
  }

  onMount(() => {
    return registerBackHandler(70, () => {
      if (showProfileModal) {
        showProfileModal = false;
        return true;
      }
      if (showManualCoefModal) {
        showManualCoefModal = false;
        return true;
      }
      if (pendingConfirmAction) {
        pendingConfirmAction = null;
        return true;
      }
      if (showNotesSettings) {
        showNotesSettings = false;
        return true;
      }
      if (showWaitingPage) {
        showWaitingPage = false;
        return true;
      }
      if (subTab === 'averages') {
        subTab = 'grades';
        return true;
      }
      return false;
    });
  });

  $effect(() => {
    if (openSettingsSignal > 0) {
      settingsFeedback = null;
      pendingConfirmAction = null;
      showNotesSettings = true;
    }
  });

  // Enforce App_Notes_V6 behavior: when Averages tab is disabled, always display Mes notes
  $effect(() => {
    if (!notesStore.showAveragesTab && subTab === 'averages') {
      subTab = 'grades';
    }
  });

  let areAllThreeHidden = $derived(
    !notesStore.showAllFilter && !notesStore.showWaitingFilter && !notesStore.showEmptyFilter
  );

  let filterTabs = $derived.by(() => {
    const tabs: { id: FilterOption; label: string }[] = [
      { id: 'graded', label: 'Matières notées' }
    ];
    if (notesStore.showAllFilter) {
      tabs.push({ id: 'all', label: `Toutes (${notesStore.visibleUes.length})` });
    }
    if (notesStore.showWaitingFilter) {
      tabs.push({ id: 'waiting', label: 'En attente' });
    }
    if (notesStore.showEmptyFilter) {
      tabs.push({ id: 'empty', label: 'Sans note' });
    }
    return tabs;
  });

  $effect(() => {
    if (areAllThreeHidden) {
      activeFilter = 'graded';
      return;
    }
    if (activeFilter === 'all' && !notesStore.showAllFilter) activeFilter = 'graded';
    if (activeFilter === 'waiting' && !notesStore.showWaitingFilter) activeFilter = 'graded';
    if (activeFilter === 'empty' && !notesStore.showEmptyFilter) activeFilter = 'graded';
  });

  function getUeAverageNum(ue: UE): number | null {
    return computeUEAverage(ue, []);
  }

  function scoreToneClass(score: number | null): string {
    if (score === null) return 'text-amber-500';
    if (score >= 14) return 'text-emerald-500';
    if (score >= 10) return 'text-indigo-500 dark:text-indigo-400';
    if (score >= 8) return 'text-amber-500';
    return 'text-rose-500';
  }

  function scoreSoftClass(score: number | null): string {
    if (score === null) return 'bg-amber-500/12 text-amber-500';
    if (score >= 14) return 'bg-emerald-500/12 text-emerald-600 dark:text-emerald-400';
    if (score >= 10) return 'bg-indigo-500/12 text-indigo-600 dark:text-indigo-400';
    if (score >= 8) return 'bg-amber-500/12 text-amber-500';
    return 'bg-rose-500/12 text-rose-500';
  }

  function statusBadgeClasses(status: string): string {
    if (status === 'VALIDATED') return 'bg-emerald-500/15 text-emerald-600 dark:text-emerald-400';
    if (status === 'COMPENSATION') return 'bg-amber-500/15 text-amber-600 dark:text-amber-400';
    if (status === 'FAILING') return 'bg-rose-500/15 text-rose-500';
    return 'bg-surface-elevated text-text-muted';
  }

  function statusLabel(status: string): string {
    if (status === 'VALIDATED') return 'Validé ✓';
    if (status === 'COMPENSATION') return 'Compens.';
    if (status === 'FAILING') return 'Éliminatoire';
    return 'En cours';
  }

  function cycleSort() {
    haptic();
    const order: SubjectSortOption[] = ['default', 'highest', 'lowest', 'alpha', 'recent'];
    const idx = order.indexOf(notesStore.subjectSortOption);
    notesStore.setSortOption(order[(idx + 1) % order.length]);
  }

  function sortLabel(s: SubjectSortOption): string {
    switch (s) {
      case 'highest':
        return 'Moyenne ↓';
      case 'lowest':
        return 'Moyenne ↑';
      case 'alpha':
        return 'A → Z';
      case 'recent':
        return 'Récentes';
      default:
        return 'Ordre Tomuss';
    }
  }

  let filteredUes = $derived.by(() => {
    let list = [...notesStore.visibleUes];
    const q = notesStore.showSearchBar ? notesStore.searchQuery.trim().toLowerCase() : '';
    if (q) {
      list = list.filter(
        (ue) =>
          ue.name.toLowerCase().includes(q) ||
          (ue.code && ue.code.toLowerCase().includes(q)) ||
          (ue.teachers && ue.teachers.some((t) => t.toLowerCase().includes(q))) ||
          (ue.grades && ue.grades.some((g) => g.title.toLowerCase().includes(q)))
      );
    }

    const effFilter: FilterOption = areAllThreeHidden ? 'graded' : activeFilter;
    if (!q || effFilter !== 'all') {
      if (effFilter === 'graded') {
        list = list.filter((ue) =>
          (ue.grades || []).some((g) => g.value !== 'En attente' && !isNaN(parseFloat(g.value)))
        );
      } else if (effFilter === 'waiting') {
        list = list.filter((ue) =>
          (ue.grades || []).some(
            (g) =>
              !isExplicitAverageGrade(g, ue.code) &&
              (g.value === 'En attente' || isNaN(parseFloat(g.value)))
          )
        );
      } else if (effFilter === 'empty') {
        list = list.filter((ue) => !ue.grades || ue.grades.length === 0);
      }
    }

    const s = notesStore.subjectSortOption;
    if (s === 'alpha') {
      list.sort((a, b) => a.name.localeCompare(b.name, 'fr'));
    } else if (s === 'highest') {
      list.sort((a, b) => (getUeAverageNum(b) ?? -1) - (getUeAverageNum(a) ?? -1));
    } else if (s === 'lowest') {
      list.sort((a, b) => (getUeAverageNum(a) ?? 999) - (getUeAverageNum(b) ?? 999));
    } else if (s === 'recent') {
      list.reverse();
    }
    return list;
  });

  let waitingUes = $derived.by(() => {
    return notesStore.visibleUes.filter((ue) =>
      (ue.grades || []).some(
        (g) =>
          !isExplicitAverageGrade(g, ue.code) &&
          (g.value === 'En attente' || isNaN(parseFloat(g.value)))
      )
    );
  });

  $effect(() => {
    if (!simTargetUeId && notesStore.semesterCalculation.subjects.length > 0) {
      simTargetUeId = notesStore.semesterCalculation.subjects[0].ueId;
    }
  });

  let liveSimMetrics = $derived.by(() => {
    const calc = notesStore.semesterCalculation;
    const activeSubjects = calc.subjects.filter((s) => !ignoredUeIds[s.ueId]);

    let baseWeighted = 0;
    let baseCoefs = 0;
    let simWeighted = 0;
    let simCoefs = 0;

    const previewVal = parseFloat(simScoreInput.replace(',', '.'));
    const validPreview = simActive && !isNaN(previewVal) && previewVal >= 0 && previewVal <= 20;

    for (const sub of activeSubjects) {
      const c = sub.coefficient || 1;
      if (sub.currentAverage !== null) {
        baseWeighted += sub.currentAverage * c;
        baseCoefs += c;
      }

      let effectiveSim = sub.averageWithSimulation;
      if (validPreview && sub.ueId === simTargetUeId) {
        const totalGraded = Math.max(
          effectiveSim !== null ? 1 : 0,
          sub.gradedCount + sub.simulatedGrades.length
        );
        effectiveSim =
          effectiveSim !== null
            ? (effectiveSim * totalGraded + previewVal) / (totalGraded + 1)
            : previewVal;
      }

      if (effectiveSim !== null) {
        simWeighted += effectiveSim * c;
        simCoefs += c;
      }
    }

    const baseAvg = baseCoefs > 0 ? baseWeighted / baseCoefs : null;
    const simAvg = simCoefs > 0 ? simWeighted / simCoefs : null;
    const diff =
      simActive && baseAvg !== null && simAvg !== null ? simAvg - baseAvg : null;

    return { baseAvg, simAvg, diff, activeSubjects };
  });

  let displayedAveragesSubjects = $derived.by(() => {
    const all = notesStore.semesterCalculation.subjects;
    if (!notesStore.hidePendingInAverages) return all;
    return all.filter((s) => s.currentAverage !== null || s.ueId === simTargetUeId);
  });

  let ueById = $derived.by(() => {
    const map: Record<string, UE> = {};
    for (const u of notesStore.visibleUes) map[u.id] = u;
    return map;
  });

  function addPermanentSim(e: Event) {
    e.preventDefault();
    haptic();
    if (!simTargetUeId) return;
    const val = parseFloat(simScoreInput.replace(',', '.'));
    if (!isNaN(val) && val >= 0 && val <= 20) {
      notesStore.addSimulation(simTargetUeId, simTitleInput, val, 20);
    }
  }

  function adjustCoef(ueId: string, code: string, currentCoef: number, delta: number) {
    haptic();
    const next = Math.max(0.5, Math.round((currentCoef + delta) * 2) / 2);
    notesStore.setCustomCoefficient(code || ueId, next);
  }

  async function copyShareCode() {
    haptic();
    const code = notesStore.exportActiveProfileCode();
    try {
      await navigator.clipboard.writeText(code);
      copiedShare = true;
      profileFeedback = 'Code de profil copié dans le presse-papiers !';
      settingsFeedback = 'Code de profil copié dans le presse-papiers !';
      setTimeout(() => (copiedShare = false), 2000);
    } catch {
      profileFeedback = code;
      settingsFeedback = code;
    }
  }

  function handleImportProfile(e: Event) {
    e.preventDefault();
    haptic();
    const res = notesStore.importProfileFromCode(importCodeInput);
    if (res.ok) {
      profileFeedback = `Profil « ${res.profileName} » importé et activé.`;
      importCodeInput = '';
    } else {
      profileFeedback = res.error || 'Code invalide.';
    }
  }

  function openManualCoefModal() {
    haptic();
    const subjCoefMap = new Map<string, number>();
    for (const s of notesStore.semesterCalculation.subjects) {
      subjCoefMap.set(s.ueId, s.coefficient);
    }
    const draft: Record<string, string> = {};
    for (const u of notesStore.visibleUes) {
      const key = u.code ? u.code.toUpperCase() : u.id;
      draft[key] = String(subjCoefMap.get(u.id) ?? 1);
    }
    draftCoefs = draft;
    showManualCoefModal = true;
  }

  function saveManualCoefs() {
    haptic();
    const overrides: Record<string, number> = {};
    for (const [k, raw] of Object.entries(draftCoefs)) {
      const n = parseFloat(String(raw).replace(',', '.'));
      if (!isNaN(n) && n >= 0 && n <= 100) {
        overrides[k] = n;
      }
    }
    notesStore.setBatchCustomCoefficients(overrides);
    showManualCoefModal = false;
    settingsFeedback = 'Coefficients manuels enregistrés.';
  }

  function toggleAveragesTab(enabled: boolean) {
    haptic();
    notesStore.setShowAveragesTab(enabled);
    if (enabled && !notesStore.coefOnboardingDone && notesStore.visibleUes.length > 0) {
      openManualCoefModal();
    }
  }
</script>

<div class="flex-1 flex flex-col overflow-hidden">
  {#if showWaitingPage}
    <!-- ================= SOUS-VUE DÉDIÉE NOTES EN ATTENTE ================= -->
    <PullToRefresh
      refreshing={notesStore.loading}
      onRefresh={() => notesStore.syncNotes()}
      class="px-5 pb-28 space-y-3"
    >
      <div class="flex items-center justify-between gap-2 pt-1">
        <button
          type="button"
          onclick={() => {
            haptic();
            showWaitingPage = false;
          }}
          class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface border border-border text-xs font-bold active:scale-95"
        >
          <ArrowLeft size={14} />
          <span>Retour aux notes</span>
        </button>
        <span class="text-[11px] font-bold text-amber-500">
          {notesStore.stats.waitingCount} en attente
        </span>
      </div>

      <div>
        <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted">Évaluations</div>
        <h2 class="text-lg font-extrabold tracking-tight">Notes en attente</h2>
      </div>

      {#if waitingUes.length === 0}
        <div class="rounded-[24px] bg-surface border border-border p-7 text-center space-y-2">
          <Clock size={24} class="mx-auto text-text-faint" />
          <div class="text-sm font-bold">Aucune note en attente</div>
          <p class="text-xs text-text-muted">Toutes vos épreuves publiées sont déjà notées.</p>
        </div>
      {:else}
        {#each waitingUes as ue (ue.id)}
          {@const pendingGrades = (ue.grades || []).filter(
            (g) =>
              !isExplicitAverageGrade(g, ue.code) &&
              (g.value === 'En attente' || isNaN(parseFloat(g.value)))
          )}
          <div class="rounded-[22px] bg-surface border border-border p-4 shadow-sm space-y-2">
            <div class="flex items-start justify-between gap-2">
              <div class="min-w-0">
                <div class="text-[10px] font-semibold text-text-muted">
                  {ue.code ? `${ue.code} · ` : ''}{pendingGrades.length} éval. en attente
                </div>
                <div class="text-sm font-bold leading-snug">{ue.name}</div>
              </div>
              <span class="px-2.5 py-1 rounded-xl bg-amber-500/12 text-amber-500 text-xs font-bold shrink-0">
                ⏳ Attente
              </span>
            </div>

            <div class="space-y-1.5 pt-1">
              {#each pendingGrades as g, idx (g.id || idx)}
                <div class="px-3 py-2 rounded-xl bg-surface-elevated border border-border flex items-center justify-between gap-2 text-xs">
                  <span class="font-semibold truncate">{g.title}</span>
                  <span class="font-bold text-amber-500 shrink-0">En attente</span>
                </div>
              {/each}
            </div>
          </div>
        {/each}
      {/if}
    </PullToRefresh>
  {:else}
    <!-- ================= EN-TÊTE NOTES ================= -->
    <div class="px-5 pb-2.5 flex items-center justify-between gap-2 shrink-0">
      {#if notesStore.showAveragesTab}
        <div class="flex-1 p-1 rounded-full bg-surface border border-border grid grid-cols-2 gap-1">
          <button
            type="button"
            onclick={() => {
              haptic();
              subTab = 'grades';
            }}
            class="py-1.5 rounded-full text-xs font-bold transition-all {subTab === 'grades'
              ? 'bg-primary text-primary-fg shadow-sm'
              : 'text-text-muted'}"
          >
            Mes notes
          </button>
          <button
            type="button"
            onclick={() => {
              haptic();
              subTab = 'averages';
            }}
            class="py-1.5 rounded-full text-xs font-bold transition-all {subTab === 'averages'
              ? 'bg-primary text-primary-fg shadow-sm'
              : 'text-text-muted'}"
          >
            Moyennes & Simu
          </button>
        </div>
      {:else}
        <div class="flex items-center gap-2 min-w-0">
          <span class="text-xs font-bold uppercase tracking-wider text-text-muted truncate">
            Mes notes
          </span>
        </div>
      {/if}

      <div class="flex items-center gap-1.5 shrink-0">
        <button
          type="button"
          onclick={() => {
            haptic();
            settingsFeedback = null;
            pendingConfirmAction = null;
            showNotesSettings = true;
          }}
          title="Réglages des notes & moyennes"
          class="w-9 h-9 rounded-full bg-surface border border-border flex items-center justify-center shrink-0 active:scale-95"
        >
          <SlidersHorizontal size={15} />
        </button>
      </div>
    </div>

    <!-- Expiration Banner (401/404 semester change) -->
    {#if notesStore.tomussExpired}
      <div class="mx-5 mb-2.5 p-3 rounded-2xl bg-amber-500/12 border border-amber-500/30 text-xs flex items-center justify-between gap-2 shrink-0">
        <div class="flex items-center gap-2 min-w-0">
          <AlertTriangle size={15} class="text-amber-500 shrink-0" />
          <span class="truncate">Flux Tomuss expiré (changement de semestre ?).</span>
        </div>
        <button
          type="button"
          onclick={onRequestReconfigure}
          class="px-3 py-1.5 rounded-full bg-primary text-primary-fg text-[11px] font-bold shrink-0"
        >
          Rafraîchir en 1 clic
        </button>
      </div>
    {/if}

    {#if subTab === 'grades'}
      <!-- ================= MES NOTES ================= -->
      <PullToRefresh
        refreshing={notesStore.loading}
        onRefresh={() => notesStore.syncNotes()}
        class="px-5 pb-28 space-y-3"
      >
        <!-- Synthesis Card (Moyenne générale + Notées + Attente) -->
        {#if notesStore.visibleUes.length > 0}
          {@const overall = notesStore.semesterCalculation.overallAverage}
          <div class="rounded-[24px] bg-surface border border-border p-4 shadow-sm flex items-center justify-between gap-3">
            <div>
              <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted">
                Moyenne générale
              </div>
              <div class="flex items-baseline gap-1 mt-0.5">
                <span class="text-2xl font-extrabold tabular-nums">
                  {overall !== null ? overall.toFixed(2) : '--'}
                </span>
                <span class="text-xs font-semibold text-text-muted">/ 20</span>
              </div>
            </div>

            <div class="flex items-center gap-2">
              <button
                type="button"
                onclick={() => {
                  haptic();
                  if (!areAllThreeHidden) activeFilter = 'graded';
                }}
                class="px-3 py-2 rounded-2xl bg-surface-elevated border border-border text-center active:scale-95"
              >
                <div class="text-sm font-extrabold text-emerald-500 tabular-nums">
                  {notesStore.stats.scoredCount}
                </div>
                <div class="text-[10px] text-text-muted font-semibold">Notées</div>
              </button>
              <button
                type="button"
                onclick={() => {
                  haptic();
                  if (areAllThreeHidden) {
                    showWaitingPage = true;
                  } else if (notesStore.showWaitingFilter) {
                    activeFilter = 'waiting';
                  } else {
                    showWaitingPage = true;
                  }
                }}
                class="px-3 py-2 rounded-2xl bg-surface-elevated border border-border text-center active:scale-95 {notesStore.stats.waitingCount > 0 ? 'border-amber-500/40' : ''}"
              >
                <div class="text-sm font-extrabold text-amber-500 tabular-nums">
                  {notesStore.stats.waitingCount}
                </div>
                <div class="text-[10px] text-text-muted font-semibold">Attente</div>
              </button>
            </div>
          </div>
        {/if}

        <!-- Semester Pills -->
        {#if notesStore.semesters.length > 1}
          <div class="flex items-center gap-1.5 overflow-x-auto no-scrollbar">
            {#each notesStore.semesters as sem, idx}
              <button
                type="button"
                onclick={() => {
                  haptic();
                  notesStore.activeSemesterIndex = idx;
                }}
                class="px-3 py-1 rounded-full text-[11px] font-bold shrink-0 {notesStore.activeSemesterIndex === idx
                  ? 'bg-primary text-primary-fg'
                  : 'bg-surface border border-border text-text-muted'}"
              >
                {sem.name}
              </button>
            {/each}
          </div>
        {/if}

        <!-- Search + Sort (Hidden by default per App_Notes_V6; enabled via Notes Settings) -->
        {#if notesStore.showSearchBar}
          <div class="flex items-center gap-2">
            <div class="relative flex-1">
              <Search size={14} class="absolute left-3.5 top-1/2 -translate-y-1/2 text-text-faint pointer-events-none" />
              <input
                type="text"
                bind:value={notesStore.searchQuery}
                placeholder="Matière, note, prof…"
                class="w-full h-9 pl-9 pr-8 rounded-full bg-surface border border-border text-xs outline-none focus:border-text/40"
              />
              {#if notesStore.searchQuery}
                <button
                  type="button"
                  onclick={() => (notesStore.searchQuery = '')}
                  class="absolute right-3 top-1/2 -translate-y-1/2 text-text-faint"
                >
                  <X size={13} />
                </button>
              {/if}
            </div>

            <button
              type="button"
              onclick={cycleSort}
              class="h-9 px-3 rounded-full bg-surface border border-border text-[11px] font-bold inline-flex items-center gap-1.5 shrink-0 active:scale-95"
            >
              <ArrowUpDown size={12} />
              <span>{sortLabel(notesStore.subjectSortOption)}</span>
            </button>
          </div>
        {/if}

        <!-- Filter Pills (Hidden when all 3 filter toggles are off, just like App_Notes_V6) -->
        {#if !areAllThreeHidden}
          <div class="flex items-center gap-1.5 overflow-x-auto no-scrollbar">
            {#each filterTabs as tab}
              <button
                type="button"
                onclick={() => {
                  haptic();
                  activeFilter = tab.id;
                }}
                class="px-3 py-1 rounded-full text-[11px] font-semibold shrink-0 transition-all {activeFilter === tab.id
                  ? 'bg-primary text-primary-fg'
                  : 'bg-surface-elevated text-text-muted'}"
              >
                {tab.label}
              </button>
            {/each}
          </div>
        {/if}

        <!-- Restore hidden UEs bar -->
        {#if notesStore.hiddenUes.length > 0}
          <div class="px-3.5 py-2 rounded-2xl bg-surface-elevated border border-border flex items-center justify-between text-[11px]">
            <span class="text-text-muted">
              {notesStore.hiddenUes.length} matière(s) masquée(s)
            </span>
            <button
              type="button"
              onclick={() => {
                haptic();
                notesStore.restoreAllHiddenUes();
              }}
              class="font-bold text-text underline"
            >
              Tout réafficher
            </button>
          </div>
        {/if}

        {#if filteredUes.length === 0}
          <div class="rounded-[24px] bg-surface border border-border p-7 text-center space-y-3 mt-2">
            <BookOpen size={24} class="mx-auto text-text-faint" />
            <div class="text-sm font-bold">
              {notesStore.searchQuery
                ? 'Aucun résultat pour cette recherche'
                : notesStore.visibleUes.length > 0
                  ? 'Aucune matière notée pour l’instant'
                  : 'Aucune note Tomuss disponible'}
            </div>
            <p class="text-xs text-text-muted leading-relaxed">
              {notesStore.searchQuery
                ? 'Essaie un autre mot-clé.'
                : notesStore.hasTomussSource
                  ? 'Les matières notées apparaîtront ici dès publication (activez « Toutes » dans Réglages si besoin).'
                  : 'Configure Tomuss en 1 clic ou via ton lien RSS.'}
            </p>
            {#if !notesStore.hasTomussSource}
              <button
                type="button"
                onclick={onRequestReconfigure}
                class="px-4 py-2 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95"
              >
                Configurer Tomuss
              </button>
            {/if}
          </div>
        {:else}
          {#each filteredUes as ue (ue.id)}
            {@const avgNum = getUeAverageNum(ue)}
            {@const isExpanded = !!expandedUeIds[ue.id]}
            {@const allGrades = ue.grades || []}
            {@const isSubjectFinished = Boolean(findExplicitAverageGrade(allGrades, ue.code))}
            {@const grades = allGrades.filter((g) => !isExplicitAverageGrade(g, ue.code))}
            {@const waitingCount = grades.filter((g) => g.value === 'En attente' || isNaN(parseFloat(g.value))).length}
            {@const gradedCount = grades.length - waitingCount}

            <div class="rounded-[22px] bg-surface border border-border shadow-sm overflow-hidden">
              <button
                type="button"
                onclick={() => {
                  haptic();
                  expandedUeIds = { ...expandedUeIds, [ue.id]: !isExpanded };
                }}
                class="w-full text-left p-4 space-y-2.5 active:opacity-85 transition-opacity"
              >
                <div class="flex items-start justify-between gap-3">
                  <div class="min-w-0 flex-1">
                    <div class="text-[10px] font-semibold text-text-muted">
                      {ue.code ? `${ue.code} · ` : ''}
                      {#if grades.length === 0}
                        {isSubjectFinished ? 'Note finale publiée' : 'Aucune évaluation'}
                      {:else if waitingCount > 0}
                        {gradedCount} éval. · {waitingCount} en attente
                      {:else}
                        {gradedCount} évaluation{gradedCount > 1 ? 's' : ''}
                      {/if}
                    </div>
                    <h3 class="text-sm font-bold leading-snug mt-0.5">{ue.name}</h3>
                  </div>

                  <div class="flex items-center gap-2 shrink-0">
                    <div class="px-2.5 py-1 rounded-xl font-mono text-xs font-extrabold tabular-nums {scoreSoftClass(avgNum)}">
                      {avgNum !== null ? `${avgNum.toFixed(2)}/20` : '--'}
                    </div>
                    {#if isExpanded}
                      <ChevronUp size={15} class="text-text-faint" />
                    {:else}
                      <ChevronDown size={15} class="text-text-faint" />
                    {/if}
                  </div>
                </div>

                <!-- Preview Grade Chips + Matière Terminée -->
                {#if grades.length > 0 || isSubjectFinished}
                  <div class="flex items-end justify-between gap-2">
                    <div class="flex flex-wrap gap-1.5 flex-1 min-w-0">
                      {#each grades as g, idx (g.id || idx)}
                        {@const isWait = g.value === 'En attente' || isNaN(parseFloat(g.value))}
                        {@const on20 = getGradeOutOf20(g)}
                        <span class="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-surface-elevated border border-border text-[10px]">
                          <span class="text-text-muted truncate max-w-[110px]">{g.title}:</span>
                          <span class="font-bold tabular-nums {isWait ? 'text-amber-500' : scoreToneClass(on20)}">
                            {isWait ? '⏳' : `${g.value}/${g.denominator}`}
                          </span>
                        </span>
                      {/each}
                    </div>
                    {#if isSubjectFinished}
                      <span class="shrink-0 inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-emerald-500/12 text-emerald-600 dark:text-emerald-400 text-[10px] font-bold">
                        <Check size={10} strokeWidth={3} />
                        <span>Matière Terminée</span>
                      </span>
                    {/if}
                  </div>
                {/if}
              </button>

              {#if isExpanded}
                <div class="px-4 pb-4 pt-2 border-t border-border-subtle space-y-2">
                  {#if grades.length === 0}
                    <p class="text-xs text-text-muted text-center py-2">
                      {isSubjectFinished
                        ? 'Moyenne finale publiée pour cette matière.'
                        : 'Aucune évaluation publiée dans cette matière.'}
                    </p>
                  {:else}
                    {#each grades as grade, gIdx (grade.id || gIdx)}
                      {@const isWaiting = grade.value === 'En attente' || isNaN(parseFloat(grade.value))}
                      {@const on20 = getGradeOutOf20(grade)}
                      {@const diffPromo = on20 !== null && grade.average > 0 ? on20 - grade.average : null}
                      {@const coef = parseExamCoef(grade.title)}
                      <div class="p-3 rounded-2xl bg-surface-elevated border border-border flex items-center justify-between gap-3">
                        <div class="min-w-0 flex-1">
                          <div class="text-xs font-bold truncate">{grade.title}</div>
                          <div class="text-[10px] text-text-muted mt-0.5 flex flex-wrap items-center gap-1.5">
                            <span>Coef {coef}</span>
                            {#if grade.average > 0}
                              <span>
                                · Moy. promo {grade.average.toFixed(2)}/20
                                {#if diffPromo !== null}
                                  ({diffPromo >= 0 ? '+' : ''}{diffPromo.toFixed(1)})
                                {/if}
                              </span>
                            {/if}
                            {#if grade.rank > 0}
                              <span class="font-bold text-amber-500">
                                · Rang {grade.totalStudents > 0 ? `${grade.rank}/${grade.totalStudents}` : grade.rank}
                              </span>
                            {/if}
                          </div>
                        </div>
                        <div class="text-xs font-mono font-extrabold tabular-nums shrink-0 {isWaiting ? 'text-amber-500' : scoreToneClass(on20)}">
                          {isWaiting ? 'Attente' : `${grade.value}/${grade.denominator}`}
                        </div>
                      </div>
                    {/each}
                  {/if}

                  <div class="pt-1 flex items-center justify-between text-[11px]">
                    <span class="text-text-faint truncate">{ue.teachers.join(', ')}</span>
                    <button
                      type="button"
                      onclick={() => {
                        haptic();
                        notesStore.hideUe(ue.id);
                      }}
                      class="inline-flex items-center gap-1 text-text-muted hover:text-rose-500 font-semibold shrink-0"
                    >
                      <EyeOff size={12} />
                      <span>Masquer</span>
                    </button>
                  </div>
                </div>
              {/if}
            </div>
          {/each}
        {/if}
      </PullToRefresh>

    {:else}
      <!-- ================= MOYENNES & SIMULATEUR ================= -->
      {@const semCalc = notesStore.semesterCalculation}
      {@const compCalc = notesStore.competencyCalculation}
      {@const displayAvg = simActive ? liveSimMetrics.simAvg : liveSimMetrics.baseAvg}

      <PullToRefresh
        refreshing={notesStore.loading}
        onRefresh={() => notesStore.syncNotes()}
        class="px-5 pb-28 space-y-3.5"
      >
        <div class="rounded-[22px] bg-surface border border-border p-3.5 space-y-2.5 shadow-sm">
          <div class="flex items-center gap-2">
            <select
              aria-label="Département IUT"
              value={notesStore.selectedDeptId}
              onchange={(e) => notesStore.setDepartment((e.target as HTMLSelectElement).value)}
              class="flex-1 min-w-0 px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-bold outline-none"
            >
              {#each IUT_DEPARTMENTS as dept}
                <option value={dept.id}>{dept.name}</option>
              {/each}
            </select>

            <select
              aria-label="Semestre"
              value={notesStore.selectedSemesterId}
              onchange={(e) => notesStore.setSemesterId((e.target as HTMLSelectElement).value)}
              class="px-2.5 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-bold outline-none"
            >
              {#each semesterOptions as semId}
                <option value={semId}>{semId}</option>
              {/each}
            </select>

            <button
              type="button"
              onclick={() => {
                haptic();
                simActive = !simActive;
              }}
              class="px-3 py-2 rounded-xl text-xs font-bold inline-flex items-center gap-1 shrink-0 transition-all {simActive
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'bg-surface-elevated border border-border text-text-muted'}"
            >
              <FlaskConical size={13} />
              <span>{simActive ? 'Simu On' : 'Simu Off'}</span>
            </button>
          </div>

          {#if notesStore.selectedDeptId === 'info' && (notesStore.selectedSemesterId === 'S3' || notesStore.selectedSemesterId === 'S4')}
            <div class="flex flex-wrap gap-1.5">
              {#each parcoursOptions as p}
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    notesStore.setParcours(p.id);
                  }}
                  class="px-2.5 py-1 rounded-full text-[11px] font-bold {notesStore.selectedParcours === p.id
                    ? 'bg-primary text-primary-fg'
                    : 'bg-surface-elevated text-text-muted border border-border'}"
                >
                  {p.label}
                </button>
              {/each}
            </div>
          {/if}
        </div>

        <!-- Overall Synthesis Card -->
        <div class="rounded-[24px] bg-surface border border-border p-4 shadow-sm space-y-2.5 {simActive ? 'border-indigo-500/40' : ''}">
          <div class="flex items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <Award size={16} class="text-text-muted" />
              <span class="text-[11px] font-bold uppercase tracking-wider text-text-muted">
                {averagesMode === 'competencies' && compCalc
                  ? simActive
                    ? 'Moyenne simulée (APC)'
                    : 'Moyenne des compétences (APC)'
                  : simActive
                    ? 'Moyenne simulée'
                    : 'Moyenne générale'}
              </span>
            </div>
            <span
              class="text-[10px] font-bold px-2.5 py-0.5 rounded-full {statusBadgeClasses(
                compCalc ? compCalc.overallStatus : semCalc.validationStatus
              )}"
            >
              {statusLabel(compCalc ? compCalc.overallStatus : semCalc.validationStatus)}
            </span>
          </div>

          <div class="flex items-baseline justify-between gap-3">
            <div class="flex items-baseline gap-2">
              <span class="text-2xl font-extrabold tabular-nums">
                {#if averagesMode === 'competencies' && compCalc}
                  {compCalc.semesterOverallAverage !== null
                    ? compCalc.semesterOverallAverage.toFixed(2)
                    : '--'}
                {:else}
                  {displayAvg !== null ? displayAvg.toFixed(2) : '--'}
                {/if}
              </span>
              <span class="text-xs font-semibold text-text-muted">/ 20</span>

              {#if liveSimMetrics.diff !== null && averagesMode !== 'competencies'}
                <span
                  class="text-[11px] font-bold px-2 py-0.5 rounded-full {liveSimMetrics.diff >= 0
                    ? 'bg-emerald-500/15 text-emerald-600 dark:text-emerald-400'
                    : 'bg-rose-500/15 text-rose-500'}"
                >
                  {liveSimMetrics.diff >= 0 ? '+' : ''}{liveSimMetrics.diff.toFixed(2)} pt
                </span>
              {/if}
            </div>

            {#if compCalc}
              <div class="text-xs font-bold text-text-muted tabular-nums">
                {compCalc.validatedCount}/6 validées
              </div>
            {/if}
          </div>

          <p class="text-[11px] text-text-muted">
            {compCalc ? compCalc.validationMessage : semCalc.validationMessage}
          </p>
        </div>

        <!-- Interactive "Et si..." Simulator Box -->
        {#if simActive}
          <div class="rounded-[24px] bg-surface border border-indigo-500/35 p-4 shadow-sm space-y-3">
            <div class="flex items-center justify-between">
              <div>
                <div class="text-xs font-bold">Simulateur « Et si… »</div>
                <div class="text-[10px] text-text-muted">Teste l’impact d’une note à venir</div>
              </div>
            </div>

            <div class="flex items-center gap-1.5 overflow-x-auto no-scrollbar pb-0.5">
              {#each semCalc.subjects as sub (sub.ueId)}
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    simTargetUeId = sub.ueId;
                  }}
                  class="px-3 py-1.5 rounded-full text-[11px] font-bold shrink-0 max-w-[160px] truncate {simTargetUeId === sub.ueId
                    ? 'bg-primary text-primary-fg'
                    : 'bg-surface-elevated border border-border text-text-muted'}"
                >
                  {sub.code || sub.name}
                </button>
              {/each}
            </div>

            <form onsubmit={addPermanentSim} class="flex items-center justify-between gap-2">
              <div class="flex items-center gap-1">
                {#each [10, 12, 14, 16, 18] as preset}
                  <button
                    type="button"
                    onclick={() => {
                      haptic();
                      simScoreInput = String(preset);
                    }}
                    class="w-8 h-8 rounded-xl text-xs font-extrabold border {simScoreInput === String(preset)
                      ? 'bg-primary text-primary-fg border-primary'
                      : 'bg-surface-elevated border-border text-text'}"
                  >
                    {preset}
                  </button>
                {/each}
              </div>

              <div class="flex items-center gap-1.5">
                <input
                  type="text"
                  bind:value={simScoreInput}
                  aria-label="Note simulée sur 20"
                  class="w-12 h-8 px-2 rounded-xl bg-surface-elevated border border-border text-xs font-mono font-bold text-center"
                />
                <button
                  type="submit"
                  title="Ajouter la note simulée à cette matière"
                  class="h-8 px-2.5 rounded-xl bg-primary text-primary-fg text-xs font-bold inline-flex items-center gap-1"
                >
                  <Plus size={13} />
                  <span>Fixer</span>
                </button>
              </div>
            </form>

            {#if simTargetUeId && (notesStore.simulationsMap[simTargetUeId]?.length || 0) > 0}
              <div class="flex flex-wrap gap-1.5 pt-1 border-t border-border-subtle">
                {#each notesStore.simulationsMap[simTargetUeId] as s, idx}
                  <span class="inline-flex items-center gap-1 px-2.5 py-0.5 rounded-full bg-surface-elevated border border-border text-[10px] font-bold">
                    <span>{s.score}/{s.denominator}</span>
                    <button
                      type="button"
                      onclick={() => notesStore.removeSimulation(simTargetUeId, idx)}
                      aria-label="Supprimer simulation"
                    >
                      <Trash2 size={10} />
                    </button>
                  </span>
                {/each}
              </div>
            {/if}
          </div>
        {/if}

        <!-- Toggle Subjects / BUT APC Competencies -->
        {#if compCalc && compCalc.competencies.some((c) => c.contributingSubjects.length > 0)}
          <div class="p-1 rounded-full bg-surface border border-border grid grid-cols-2 gap-1">
            <button
              type="button"
              onclick={() => {
                haptic();
                averagesMode = 'subjects';
              }}
              class="py-1.5 rounded-full text-xs font-bold {averagesMode === 'subjects'
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'text-text-muted'}"
            >
              Matières ({displayedAveragesSubjects.length})
            </button>
            <button
              type="button"
              onclick={() => {
                haptic();
                averagesMode = 'competencies';
              }}
              class="py-1.5 rounded-full text-xs font-bold {averagesMode === 'competencies'
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'text-text-muted'}"
            >
              Compétences BUT ({compCalc.validatedCount}/6)
            </button>
          </div>
        {/if}

        {#if averagesMode === 'competencies' && compCalc}
          <!-- 6 APC Competency Accordion Cards -->
          <div class="space-y-2.5">
            {#each compCalc.competencies as comp (comp.competencyId)}
              {@const isCompExp = !!expandedCompIds[comp.competencyId]}
              {@const barWidth = comp.average !== null ? Math.min(100, Math.max(4, (comp.average / 20) * 100)) : 0}
              <div class="rounded-[22px] bg-surface border border-border shadow-sm overflow-hidden">
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    expandedCompIds = { ...expandedCompIds, [comp.competencyId]: !isCompExp };
                  }}
                  class="w-full text-left p-4 space-y-2.5"
                >
                  <div class="flex items-start justify-between gap-2">
                    <div class="min-w-0 flex-1">
                      <div class="text-[10px] font-bold text-text-muted">
                        {comp.code} · {comp.totalCoeffsApplied}/{comp.totalPossibleCoeffs} pts évalués
                      </div>
                      <div class="text-sm font-bold leading-snug mt-0.5">{comp.name}</div>
                    </div>
                    <div class="text-right shrink-0 space-y-1">
                      <div class="px-2.5 py-1 rounded-xl font-mono text-xs font-extrabold tabular-nums {scoreSoftClass(comp.average)}">
                        {comp.average !== null ? `${comp.average.toFixed(2)}/20` : '--'}
                      </div>
                      <div class="text-[10px] font-bold {scoreToneClass(comp.average)}">
                        {statusLabel(comp.status)}
                      </div>
                    </div>
                  </div>

                  <div class="w-full h-1.5 rounded-full bg-surface-elevated overflow-hidden">
                    <div
                      class="h-full rounded-full transition-all {comp.average !== null && comp.average >= 10
                        ? 'bg-emerald-500'
                        : comp.average !== null && comp.average >= 8
                          ? 'bg-amber-500'
                          : 'bg-rose-500'}"
                      style="width: {barWidth}%;"
                    ></div>
                  </div>

                  <div class="flex items-center justify-between text-[11px] text-text-muted">
                    <span>{comp.contributingSubjects.length} matière(s) contributrice(s)</span>
                    <span class="font-bold text-text">{isCompExp ? 'Masquer' : 'Détails'}</span>
                  </div>
                </button>

                {#if isCompExp}
                  <div class="px-4 pb-3 pt-2 border-t border-border-subtle space-y-1.5">
                    {#each comp.contributingSubjects as sub, idx (sub.code + idx)}
                      <div class="flex items-center justify-between gap-2 py-1.5 text-xs border-b last:border-b-0 border-border-subtle">
                        <div class="min-w-0 flex-1">
                          <div class="font-semibold truncate">{sub.code} · {sub.name}</div>
                          <div class="text-[10px] text-text-muted">
                            Coef {sub.coef} ({Math.round((sub.coef / comp.totalPossibleCoeffs) * 100)}% de l’UE)
                          </div>
                        </div>
                        <div class="font-mono font-bold tabular-nums shrink-0 {scoreToneClass(sub.score)}">
                          {sub.score !== null ? `${sub.score.toFixed(2)}/20` : 'Attente'}
                        </div>
                      </div>
                    {/each}
                  </div>
                {/if}
              </div>
            {/each}
          </div>
        {:else}
          <!-- Pondération par matière + Profils + Stepper -->
          <div class="flex items-center justify-between gap-2 px-0.5">
            <div>
              <div class="text-xs font-bold">Pondération par matière</div>
              <button
                type="button"
                onclick={() => {
                  haptic();
                  notesStore.setHidePendingInAverages(!notesStore.hidePendingInAverages);
                }}
                class="text-[10px] text-text-muted underline"
              >
                {notesStore.hidePendingInAverages ? 'Afficher aussi sans notes' : 'Masquer les matières sans notes'}
              </button>
            </div>
            <div class="flex items-center gap-1.5">
              <button
                type="button"
                onclick={() => {
                  haptic();
                  profileFeedback = null;
                  showProfileModal = true;
                }}
                class="px-2.5 py-1.5 rounded-full bg-surface border border-border text-[11px] font-bold inline-flex items-center gap-1"
              >
                <FolderOpen size={12} />
                <span class="max-w-[78px] truncate">{notesStore.activeProfile.name}</span>
              </button>
              <button
                type="button"
                onclick={() => {
                  haptic();
                  ignoredUeIds = {};
                  notesStore.resetActiveCoefficients();
                }}
                title="Réinitialiser les coefficients"
                class="p-1.5 rounded-full bg-surface border border-border text-text-muted"
              >
                <RotateCcw size={12} />
              </button>
            </div>
          </div>

          <div class="space-y-2.5">
            {#each displayedAveragesSubjects as sub (sub.ueId)}
              {@const isIgnored = !!ignoredUeIds[sub.ueId]}
              {@const avg = sub.averageWithSimulation ?? sub.currentAverage}
              {@const ueObj = ueById[sub.ueId]}
              {@const allGrades = ueObj?.grades || []}
              {@const isSubjectFinished = Boolean(findExplicitAverageGrade(allGrades, ueObj?.code || sub.code))}
              {@const grades = allGrades.filter((g) => !isExplicitAverageGrade(g, ueObj?.code || sub.code))}
              {@const barWidth = avg !== null ? Math.min(100, Math.max(4, (avg / 20) * 100)) : 0}

              <div class="rounded-[22px] bg-surface border border-border p-4 space-y-2.5 shadow-sm transition-opacity {isIgnored ? 'opacity-45' : ''}">
                <div class="flex items-start justify-between gap-2">
                  <div class="min-w-0 flex-1">
                    <div class="text-[10px] font-semibold text-text-muted">
                      {sub.code ? `${sub.code} · ` : ''}{sub.gradedCount > 0 ? `${sub.gradedCount} évaluation(s)` : isSubjectFinished ? 'Note finale publiée' : '0 évaluation'}
                    </div>
                    <div class="text-sm font-bold leading-snug">{sub.name}</div>
                  </div>
                  <div class="px-2.5 py-1 rounded-xl font-mono text-xs font-extrabold tabular-nums shrink-0 {scoreSoftClass(avg)}">
                    {avg !== null ? `${avg.toFixed(2)}/20` : '--'}
                  </div>
                </div>

                {#if grades.length > 0 || isSubjectFinished}
                  <div class="flex items-end justify-between gap-2">
                    <div class="flex flex-wrap gap-1.5 flex-1 min-w-0">
                      {#each grades as g, idx (g.id || idx)}
                        {@const isWait = g.value === 'En attente' || isNaN(parseFloat(g.value))}
                        {@const on20 = getGradeOutOf20(g)}
                        <span class="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-surface-elevated border border-border text-[10px]">
                          <span class="text-text-muted truncate max-w-[100px]">{g.title}:</span>
                          <span class="font-bold tabular-nums {isWait ? 'text-amber-500' : scoreToneClass(on20)}">
                            {isWait ? '⏳' : `${g.value}/${g.denominator}`}
                          </span>
                        </span>
                      {/each}
                    </div>
                    {#if isSubjectFinished}
                      <span class="shrink-0 inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-emerald-500/12 text-emerald-600 dark:text-emerald-400 text-[10px] font-bold">
                        <Check size={10} strokeWidth={3} />
                        <span>Matière Terminée</span>
                      </span>
                    {/if}
                  </div>
                {/if}

                <div class="pt-2 border-t border-border-subtle flex items-center gap-2.5">
                  <button
                    type="button"
                    onclick={() => {
                      haptic();
                      ignoredUeIds = { ...ignoredUeIds, [sub.ueId]: !isIgnored };
                    }}
                    title={isIgnored ? 'Réinclure dans la moyenne' : 'Ignorer temporairement'}
                    class="w-7 h-7 rounded-full bg-surface-elevated border border-border flex items-center justify-center shrink-0"
                  >
                    {#if isIgnored}
                      <EyeOff size={13} class="text-text-muted" />
                    {:else}
                      <Eye size={13} class="text-text" />
                    {/if}
                  </button>

                  <div class="flex-1 h-1.5 rounded-full bg-surface-elevated overflow-hidden">
                    <div
                      class="h-full rounded-full {avg !== null && avg >= 10 ? 'bg-emerald-500' : 'bg-amber-500'}"
                      style="width: {barWidth}%;"
                    ></div>
                  </div>

                  <div class="inline-flex items-center rounded-full bg-surface-elevated border border-border px-1 py-0.5 gap-1 shrink-0">
                    <button
                      type="button"
                      onclick={() => adjustCoef(sub.ueId, sub.code, sub.coefficient, -0.5)}
                      class="w-6 h-6 rounded-full flex items-center justify-center text-text-muted hover:text-text"
                      aria-label="Diminuer coefficient"
                    >
                      <Minus size={11} />
                    </button>
                    <span class="text-[11px] font-mono font-bold tabular-nums px-1">
                      coef {sub.coefficient}
                    </span>
                    <button
                      type="button"
                      onclick={() => adjustCoef(sub.ueId, sub.code, sub.coefficient, 0.5)}
                      class="w-6 h-6 rounded-full flex items-center justify-center text-text-muted hover:text-text"
                      aria-label="Augmenter coefficient"
                    >
                      <Plus size={11} />
                    </button>
                  </div>
                </div>
              </div>
            {/each}
          </div>
        {/if}
      </PullToRefresh>
    {/if}
  {/if}
</div>

<!-- ================= RÉGLAGES NOTES COMPLET (App_Notes_V6 Parity) ================= -->
{#if showNotesSettings}
  <button
    type="button"
    onclick={() => (showNotesSettings = false)}
    aria-label="Fermer les réglages Notes"
    class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-40"
  ></button>
  <div class="fixed left-0 right-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl max-h-[88dvh] flex flex-col space-y-3.5">
    <div class="flex items-center justify-between">
      <div>
        <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted">Centre de contrôle</div>
        <h3 class="text-base font-bold">Réglages des Notes</h3>
      </div>
      <button type="button" onclick={() => (showNotesSettings = false)} class="p-1.5 rounded-full bg-surface-elevated text-text-muted">
        <X size={16} />
      </button>
    </div>

    <!-- 3 Tabs: Notes | Moyenne | Alertes -->
    <div class="p-1 rounded-full bg-surface-elevated border border-border grid grid-cols-3 gap-1 shrink-0">
      <button
        type="button"
        onclick={() => {
          haptic();
          settingsTab = 'notes';
        }}
        class="py-1.5 rounded-full text-xs font-bold inline-flex items-center justify-center gap-1 {settingsTab === 'notes'
          ? 'bg-primary text-primary-fg shadow-sm'
          : 'text-text-muted'}"
      >
        <FileText size={12} />
        <span>Notes</span>
      </button>
      <button
        type="button"
        onclick={() => {
          haptic();
          settingsTab = 'moyennes';
        }}
        class="py-1.5 rounded-full text-xs font-bold inline-flex items-center justify-center gap-1 {settingsTab === 'moyennes'
          ? 'bg-primary text-primary-fg shadow-sm'
          : 'text-text-muted'}"
      >
        <Calculator size={12} />
        <span>Moyenne</span>
      </button>
      <button
        type="button"
        onclick={() => {
          haptic();
          settingsTab = 'alertes';
        }}
        class="py-1.5 rounded-full text-xs font-bold inline-flex items-center justify-center gap-1 {settingsTab === 'alertes'
          ? 'bg-primary text-primary-fg shadow-sm'
          : 'text-text-muted'}"
      >
        <Bell size={12} />
        <span>Alertes</span>
      </button>
    </div>

    {#if settingsFeedback}
      <div class="p-2.5 rounded-2xl bg-surface-elevated border border-border text-[11px] font-semibold">
        {settingsFeedback}
      </div>
    {/if}

    <div class="flex-1 overflow-y-auto no-scrollbar space-y-3 pr-0.5">
      {#if settingsTab === 'notes'}
        <div class="rounded-[22px] bg-surface-elevated border border-border p-3.5 space-y-3">
          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Barre de recherche</div>
              <div class="text-[11px] text-text-muted">Afficher la recherche et le bouton de tri</div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.showSearchBar}
              onchange={(e) => {
                haptic();
                notesStore.setShowSearchBar((e.target as HTMLInputElement).checked);
              }}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>

          <div class="h-px bg-border-subtle"></div>

          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Bouton « Toutes »</div>
              <div class="text-[11px] text-text-muted">Voir la totalité des matières inscrites</div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.showAllFilter}
              onchange={(e) => {
                haptic();
                notesStore.setShowAllFilter((e.target as HTMLInputElement).checked);
              }}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>

          <div class="h-px bg-border-subtle"></div>

          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Bouton « Notes en attente »</div>
              <div class="text-[11px] text-text-muted">Filtrer les épreuves en attente</div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.showWaitingFilter}
              onchange={(e) => {
                haptic();
                notesStore.setShowWaitingFilter((e.target as HTMLInputElement).checked);
              }}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>

          <div class="h-px bg-border-subtle"></div>

          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Bouton « Sans note »</div>
              <div class="text-[11px] text-text-muted">Filtrer les cours sans note saisie</div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.showEmptyFilter}
              onchange={(e) => {
                haptic();
                notesStore.setShowEmptyFilter((e.target as HTMLInputElement).checked);
              }}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>

          <div class="h-px bg-border-subtle"></div>

          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Sections avec absences (Sport, Options…)</div>
              <div class="text-[11px] text-text-muted">
                Afficher les modules d’assiduité ou sport ({notesStore.absenceUes.length} détectée{notesStore.absenceUes.length > 1 ? 's' : ''})
              </div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.showAbsenceSections}
              onchange={(e) => {
                haptic();
                notesStore.setShowAbsenceSections((e.target as HTMLInputElement).checked);
              }}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>

          {#if areAllThreeHidden}
            <div class="p-2.5 rounded-2xl bg-indigo-500/10 border border-indigo-500/25 text-[11px] font-semibold text-indigo-500 dark:text-indigo-400">
              Les 3 boutons étant masqués, « Matières notées » est masqué et seules vos matières notées s’affichent par défaut. Touche « Attente » pour voir les épreuves en attente.
            </div>
          {/if}
        </div>

        <div class="rounded-[22px] bg-surface-elevated border border-border p-3.5 space-y-2.5">
          <div class="text-xs font-bold">Tri par défaut des matières</div>
          <div class="flex flex-wrap gap-1.5">
            {#each sortOptionsList as opt}
              <button
                type="button"
                onclick={() => {
                  haptic();
                  notesStore.setSortOption(opt.key);
                }}
                class="px-3 py-1.5 rounded-full text-[11px] font-bold {notesStore.subjectSortOption === opt.key
                  ? 'bg-primary text-primary-fg'
                  : 'bg-surface border border-border text-text-muted'}"
              >
                {opt.label}
              </button>
            {/each}
          </div>
        </div>

      {:else if settingsTab === 'moyennes'}
        <div class="rounded-[22px] bg-surface-elevated border border-border p-3.5 space-y-3">
          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Activer l’onglet Moyennes & Simu</div>
              <div class="text-[11px] text-text-muted">Afficher le calculateur pondéré et le simulateur</div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.showAveragesTab}
              onchange={(e) => toggleAveragesTab((e.target as HTMLInputElement).checked)}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>

          <div class="h-px bg-border-subtle"></div>

          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Masquer les matières sans note</div>
              <div class="text-[11px] text-text-muted">N’afficher que les matières notées dans Moyennes</div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.hidePendingInAverages}
              onchange={(e) => {
                haptic();
                notesStore.setHidePendingInAverages((e.target as HTMLInputElement).checked);
              }}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>

          <div class="h-px bg-border-subtle"></div>

          <div class="space-y-1.5">
            <div class="text-xs font-bold">Filière & Semestre ({notesStore.selectedSemesterId})</div>
            <div class="flex gap-2">
              <select
                value={notesStore.selectedDeptId}
                onchange={(e) => notesStore.setDepartment((e.target as HTMLSelectElement).value)}
                class="flex-1 min-w-0 px-2.5 py-1.5 rounded-xl bg-surface border border-border text-xs font-semibold"
              >
                {#each IUT_DEPARTMENTS as dept}
                  <option value={dept.id}>{dept.name}</option>
                {/each}
              </select>
              <select
                value={notesStore.selectedSemesterId}
                onchange={(e) => notesStore.setSemesterId((e.target as HTMLSelectElement).value)}
                class="px-2.5 py-1.5 rounded-xl bg-surface border border-border text-xs font-semibold"
              >
                {#each semesterOptions as semId}
                  <option value={semId}>{semId}</option>
                {/each}
              </select>
            </div>
          </div>
        </div>

        <!-- Profil actif -->
        <div class="rounded-[22px] bg-surface-elevated border border-border p-3.5 space-y-2.5">
          <div class="flex items-center justify-between gap-2">
            <div class="min-w-0">
              <div class="flex items-center gap-1.5">
                <span class="text-xs font-bold truncate">{notesStore.activeProfile.name}</span>
                {#if notesStore.activeProfile.isDefault}
                  <span class="px-1.5 py-0.5 rounded-md bg-indigo-500/15 text-indigo-500 text-[10px] font-bold">Officiel</span>
                {/if}
              </div>
              <div class="text-[11px] text-text-muted">
                {Object.keys(notesStore.activeProfile.customOverrides || {}).length === 0
                  ? 'Maquette officielle par défaut (0 surcharge)'
                  : `${Object.keys(notesStore.activeProfile.customOverrides || {}).length} surcharge(s) active(s)`}
              </div>
            </div>
            <span class="px-2 py-0.5 rounded-full bg-emerald-500/15 text-emerald-500 text-[10px] font-extrabold">ACTIF</span>
          </div>

          <button
            type="button"
            onclick={() => {
              haptic();
              profileFeedback = null;
              showProfileModal = true;
            }}
            class="w-full py-2 rounded-xl bg-surface border border-border text-xs font-bold inline-flex items-center justify-center gap-1.5"
          >
            <FolderOpen size={13} />
            <span>Changer ou gérer les profils (multi-profils)</span>
          </button>
        </div>

        <!-- Actions sur les coefficients -->
        <div class="rounded-[22px] bg-surface-elevated border border-border p-3.5 space-y-2">
          <div class="text-xs font-bold">Actions sur les coefficients</div>

          <button
            type="button"
            onclick={openManualCoefModal}
            class="w-full p-2.5 rounded-xl bg-surface border border-border text-left flex items-center justify-between gap-2"
          >
            <div>
              <div class="text-xs font-bold">Reconfigurer soi-même</div>
              <div class="text-[10px] text-text-muted">Ajuster manuellement matière par matière</div>
            </div>
            <span class="text-xs font-bold text-text-muted">→</span>
          </button>

          {#if pendingConfirmAction === 'reset_iut'}
            <div class="p-2.5 rounded-xl bg-surface border border-border space-y-2 text-xs">
              <div>Appliquer les coefficients officiels ({notesStore.selectedDepartment.shortName} · {notesStore.selectedSemesterId}) ?</div>
              <div class="flex gap-2">
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    notesStore.resetActiveCoefficients();
                    pendingConfirmAction = null;
                    settingsFeedback = 'Coefficients officiels IUT appliqués.';
                  }}
                  class="flex-1 py-1.5 rounded-full bg-primary text-primary-fg font-bold"
                >
                  Appliquer
                </button>
                <button
                  type="button"
                  onclick={() => (pendingConfirmAction = null)}
                  class="px-3 py-1.5 rounded-full bg-surface-elevated text-text-muted"
                >
                  Annuler
                </button>
              </div>
            </div>
          {:else}
            <button
              type="button"
              onclick={() => (pendingConfirmAction = 'reset_iut')}
              class="w-full p-2.5 rounded-xl bg-surface border border-border text-left flex items-center justify-between gap-2"
            >
              <div>
                <div class="text-xs font-bold">Appliquer les coefs prédéfinis IUT</div>
                <div class="text-[10px] text-text-muted">Maquette {notesStore.selectedDepartment.shortName} ({notesStore.selectedSemesterId})</div>
              </div>
              <span class="text-xs font-bold text-text-muted">→</span>
            </button>
          {/if}

          {#if pendingConfirmAction === 'all_one'}
            <div class="p-2.5 rounded-xl bg-surface border border-border space-y-2 text-xs">
              <div>Mettre toutes les matières à coefficient 1.0 sur ce profil ?</div>
              <div class="flex gap-2">
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    notesStore.setAllCoefficientsToOne();
                    pendingConfirmAction = null;
                    settingsFeedback = 'Toutes les matières passées à coef 1.0.';
                  }}
                  class="flex-1 py-1.5 rounded-full bg-primary text-primary-fg font-bold"
                >
                  Appliquer
                </button>
                <button
                  type="button"
                  onclick={() => (pendingConfirmAction = null)}
                  class="px-3 py-1.5 rounded-full bg-surface-elevated text-text-muted"
                >
                  Annuler
                </button>
              </div>
            </div>
          {:else}
            <button
              type="button"
              onclick={() => (pendingConfirmAction = 'all_one')}
              class="w-full p-2.5 rounded-xl bg-surface border border-border text-left flex items-center justify-between gap-2"
            >
              <div>
                <div class="text-xs font-bold">Tout remettre à 1.0</div>
                <div class="text-[10px] text-text-muted">Moyenne arithmétique simple (poids égaux)</div>
              </div>
              <span class="text-xs font-bold text-text-muted">→</span>
            </button>
          {/if}

          <div class="grid grid-cols-2 gap-2 pt-0.5">
            <button
              type="button"
              onclick={copyShareCode}
              class="py-2 rounded-xl bg-surface border border-border text-[11px] font-bold inline-flex items-center justify-center gap-1"
            >
              <Share2 size={12} />
              <span>Partager (code)</span>
            </button>
            <button
              type="button"
              onclick={() => {
                haptic();
                profileFeedback = null;
                showProfileModal = true;
              }}
              class="py-2 rounded-xl bg-surface border border-border text-[11px] font-bold inline-flex items-center justify-center gap-1"
            >
              <Copy size={12} />
              <span>Importer (code)</span>
            </button>
          </div>
        </div>

        <!-- Gestion des matières masquées -->
        <div class="rounded-[22px] bg-surface-elevated border border-border p-3.5 space-y-2.5">
          <div class="flex items-center justify-between gap-2">
            <div>
              <div class="text-xs font-bold">Gestion des matières ({notesStore.hiddenUes.length} masquée{notesStore.hiddenUes.length > 1 ? 's' : ''})</div>
              <div class="text-[10px] text-text-muted">Masquez ou rétablissez des matières</div>
            </div>
            <button
              type="button"
              onclick={() => {
                haptic();
                managingUes = !managingUes;
              }}
              class="px-3 py-1 rounded-xl bg-surface border border-border text-[11px] font-bold"
            >
              {managingUes ? 'Fermer' : 'Gérer'}
            </button>
          </div>

          {#if notesStore.hiddenUes.length > 0}
            <div class="space-y-1.5 pt-1">
              <div class="flex items-center justify-between text-[11px]">
                <span class="font-bold">Matières masquées :</span>
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    notesStore.restoreAllHiddenUes();
                  }}
                  class="font-bold underline"
                >
                  Tout rétablir
                </button>
              </div>
              {#each notesStore.hiddenUes as u (u.id)}
                <div class="flex items-center justify-between gap-2 py-1 text-xs">
                  <span class="truncate flex-1">{u.name}</span>
                  <button
                    type="button"
                    onclick={() => {
                      haptic();
                      notesStore.unhideUe(u.id);
                    }}
                    class="px-2.5 py-1 rounded-lg bg-surface border border-border text-[11px] font-bold shrink-0"
                  >
                    Rétablir
                  </button>
                </div>
              {/each}
            </div>
          {/if}

          {#if managingUes}
            <div class="space-y-1.5 pt-1 border-t border-border-subtle">
              <div class="text-[11px] text-text-muted">Matières actives :</div>
              {#each notesStore.visibleUes as u (u.id)}
                <div class="flex items-center justify-between gap-2 py-1 text-xs">
                  <span class="truncate flex-1">{u.name}</span>
                  <button
                    type="button"
                    onclick={() => {
                      haptic();
                      notesStore.hideUe(u.id);
                    }}
                    class="px-2.5 py-1 rounded-lg bg-rose-500/12 text-rose-500 text-[11px] font-bold shrink-0"
                  >
                    Masquer
                  </button>
                </div>
              {/each}
            </div>
          {/if}
        </div>

      {:else}
        <!-- ONGLET ALERTES -->
        <div class="rounded-[22px] bg-surface-elevated border border-border p-3.5 space-y-3.5">
          <div class="space-y-2">
            <div class="text-xs font-bold">Mode d’alerte Android</div>
            <div class="text-[11px] text-text-muted">
              Comportement lors de la détection d’une nouvelle note Tomuss.
            </div>
            <div class="grid grid-cols-3 gap-1.5">
              {#each [
                { key: 'high', label: 'Son & Vibreur' },
                { key: 'normal', label: 'Standard' },
                { key: 'silent', label: 'Discret' }
              ] as item}
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    notesStore.setNotifAlertMode(item.key as NotifAlertMode);
                  }}
                  class="py-2 px-2 rounded-xl text-[11px] font-bold border {notesStore.notifAlertMode === item.key
                    ? 'bg-primary text-primary-fg border-primary'
                    : 'bg-surface border-border text-text-muted'}"
                >
                  {item.label}
                </button>
              {/each}
            </div>
          </div>

          <div class="h-px bg-border-subtle"></div>

          <div class="space-y-2">
            <div class="text-xs font-bold">Contenu de la notification</div>
            <div class="text-[11px] text-text-muted">
              Masquez la note sur l’écran verrouillé si vous préférez rester discret.
            </div>
            <div class="grid grid-cols-2 gap-2">
              {#each [
                { key: 'detailed', label: 'Détaillé (Note & rang)' },
                { key: 'discrete', label: 'Discret (Sans note)' }
              ] as item}
                <button
                  type="button"
                  onclick={() => {
                    haptic();
                    notesStore.setNotifDetailMode(item.key as NotifDetailMode);
                  }}
                  class="py-2 px-2 rounded-xl text-[11px] font-bold border {notesStore.notifDetailMode === item.key
                    ? 'bg-primary text-primary-fg border-primary'
                    : 'bg-surface border-border text-text-muted'}"
                >
                  {item.label}
                </button>
              {/each}
            </div>
          </div>

          <div class="h-px bg-border-subtle"></div>

          <label class="flex items-center justify-between gap-3 cursor-pointer">
            <div class="min-w-0">
              <div class="text-xs font-bold">Retours haptiques (Vibrations)</div>
              <div class="text-[11px] text-text-muted">Légère vibration lors des interactions</div>
            </div>
            <input
              type="checkbox"
              checked={notesStore.hapticsEnabled}
              onchange={(e) => notesStore.setHapticsEnabled((e.target as HTMLInputElement).checked)}
              class="w-4 h-4 accent-black dark:accent-white"
            />
          </label>
        </div>
      {/if}
    </div>
  </div>
{/if}

<!-- ================= MODAL COEFFICIENTS MANUELS (InitialCoefModal Parity) ================= -->
{#if showManualCoefModal}
  <button
    type="button"
    onclick={() => (showManualCoefModal = false)}
    aria-label="Fermer"
    class="fixed inset-0 bg-black/60 backdrop-blur-[3px] z-50"
  ></button>
  <div class="fixed left-0 right-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-[60] bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl max-h-[85dvh] flex flex-col space-y-3">
    <div class="flex items-center justify-between">
      <div>
        <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted">Profil « {notesStore.activeProfile.name} »</div>
        <h3 class="text-base font-bold">Coefficients par matière</h3>
      </div>
      <button type="button" onclick={() => (showManualCoefModal = false)} class="p-1.5 rounded-full bg-surface-elevated text-text-muted">
        <X size={16} />
      </button>
    </div>

    <div class="flex-1 overflow-y-auto no-scrollbar space-y-2.5 pr-0.5">
      {#each notesStore.visibleUes as u (u.id)}
        {@const key = u.code ? u.code.toUpperCase() : u.id}
        <div class="p-3 rounded-2xl bg-surface-elevated border border-border space-y-2">
          <div class="flex items-center justify-between gap-2">
            <div class="min-w-0 flex-1">
              <div class="text-[10px] font-bold text-text-muted">{u.code || 'UE'}</div>
              <div class="text-xs font-bold truncate">{u.name}</div>
            </div>
            <input
              type="text"
              value={draftCoefs[key] ?? '1'}
              oninput={(e) => {
                draftCoefs = { ...draftCoefs, [key]: (e.target as HTMLInputElement).value };
              }}
              aria-label="Coefficient pour {u.name}"
              class="w-14 h-8 px-2 rounded-xl bg-surface border border-border text-xs font-mono font-bold text-center"
            />
          </div>
          <div class="flex flex-wrap gap-1">
            {#each quickCoefChips as chip}
              <button
                type="button"
                onclick={() => {
                  haptic();
                  draftCoefs = { ...draftCoefs, [key]: String(chip) };
                }}
                class="px-2 py-0.5 rounded-full text-[10px] font-bold border {draftCoefs[key] === String(chip)
                  ? 'bg-primary text-primary-fg border-primary'
                  : 'bg-surface border-border text-text-muted'}"
              >
                ×{chip}
              </button>
            {/each}
          </div>
        </div>
      {/each}
    </div>

    <div class="flex gap-2 pt-1">
      <button
        type="button"
        onclick={() => {
          haptic();
          notesStore.resetActiveCoefficients();
          notesStore.setCoefOnboardingDone(true);
          showManualCoefModal = false;
          settingsFeedback = 'Coefficients officiels IUT appliqués.';
        }}
        class="px-3.5 py-2.5 rounded-full bg-surface-elevated border border-border text-xs font-bold"
      >
        Coefs officiels IUT
      </button>
      <button
        type="button"
        onclick={saveManualCoefs}
        class="flex-1 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold"
      >
        Enregistrer
      </button>
    </div>
  </div>
{/if}

<!-- Profile Manager & Share Code Modal -->
{#if showProfileModal}
  <button
    type="button"
    onclick={() => (showProfileModal = false)}
    aria-label="Fermer"
    class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-[55]"
  ></button>
  <div class="fixed left-0 right-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-[65] bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl max-h-[85dvh] flex flex-col space-y-3.5">
    <div class="flex items-center justify-between">
      <h3 class="text-base font-bold">Profils de coefficients</h3>
      <button type="button" onclick={() => (showProfileModal = false)} class="p-1 text-text-muted">
        <X size={16} />
      </button>
    </div>

    {#if profileFeedback}
      <div class="p-2.5 rounded-2xl bg-surface-elevated border border-border text-[11px] break-all">
        {profileFeedback}
      </div>
    {/if}

    <div class="overflow-y-auto no-scrollbar space-y-2 flex-1">
      {#each notesStore.departmentProfiles as prof (prof.id)}
        {@const isActive = prof.id === notesStore.activeProfile.id}
        <div class="p-3 rounded-2xl border {isActive ? 'bg-surface-elevated border-primary/40' : 'bg-surface border-border'} space-y-2">
          <div class="flex items-center justify-between gap-2">
            <button
              type="button"
              onclick={() => {
                haptic();
                notesStore.setActiveProfile(prof.id);
              }}
              class="text-left min-w-0 flex-1"
            >
              <div class="text-xs font-bold truncate">
                {prof.name} {isActive ? '· Actif' : ''}
              </div>
              <div class="text-[10px] text-text-muted">
                {Object.keys(prof.customOverrides || {}).length} surcharge(s)
              </div>
            </button>

            <div class="flex items-center gap-1 shrink-0">
              <button
                type="button"
                onclick={() => notesStore.duplicateProfile(prof.id)}
                class="px-2 py-1 rounded-lg bg-surface border border-border text-[10px] font-semibold"
              >
                Copier
              </button>
              {#if !prof.isDefault}
                <button
                  type="button"
                  onclick={() => {
                    renameTargetId = prof.id;
                    renameInput = prof.name;
                  }}
                  class="px-2 py-1 rounded-lg bg-surface border border-border text-[10px] font-semibold"
                >
                  Renommer
                </button>
                <button
                  type="button"
                  onclick={() => notesStore.deleteProfile(prof.id)}
                  class="p-1 rounded-lg text-rose-500"
                  aria-label="Supprimer profil"
                >
                  <Trash2 size={13} />
                </button>
              {/if}
            </div>
          </div>

          {#if renameTargetId === prof.id}
            <form
              onsubmit={(e) => {
                e.preventDefault();
                notesStore.renameProfile(prof.id, renameInput);
                renameTargetId = null;
              }}
              class="flex gap-1.5"
            >
              <input
                type="text"
                bind:value={renameInput}
                class="flex-1 px-2.5 py-1 rounded-xl bg-surface border border-border text-xs"
              />
              <button type="submit" class="px-3 py-1 rounded-xl bg-primary text-primary-fg text-xs font-bold">
                OK
              </button>
            </form>
          {/if}
        </div>
      {/each}

      <!-- Quick create + all coefs = 1 -->
      <form
        onsubmit={(e) => {
          e.preventDefault();
          if (newProfileName.trim()) {
            notesStore.createProfile(newProfileName);
            newProfileName = '';
          }
        }}
        class="flex gap-1.5 pt-1"
      >
        <input
          type="text"
          bind:value={newProfileName}
          placeholder="Nouveau profil (ex: Simulation)"
          class="flex-1 px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs"
        />
        <button type="submit" class="px-3.5 py-2 rounded-xl bg-primary text-primary-fg text-xs font-bold">
          Créer
        </button>
      </form>

      <!-- Share & Import code TOMUSS_COEFS:1:... -->
      <div class="pt-2 border-t border-border-subtle space-y-2">
        <div class="flex items-center justify-between gap-2">
          <button
            type="button"
            onclick={copyShareCode}
            class="flex-1 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-bold inline-flex items-center justify-center gap-1.5"
          >
            {#if copiedShare}
              <Check size={13} class="text-emerald-500" />
            {:else}
              <Share2 size={13} />
            {/if}
            <span>Partager le profil actif</span>
          </button>
          <button
            type="button"
            onclick={() => {
              haptic();
              notesStore.setAllCoefficientsToOne();
            }}
            class="px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-semibold"
          >
            Tous coef = 1
          </button>
        </div>

        <form onsubmit={handleImportProfile} class="flex gap-1.5">
          <input
            type="text"
            bind:value={importCodeInput}
            placeholder="Coller un code TOMUSS_COEFS:1:..."
            class="flex-1 px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-mono"
          />
          <button
            type="submit"
            class="px-3 py-2 rounded-xl bg-primary text-primary-fg text-xs font-bold inline-flex items-center gap-1"
          >
            <Copy size={12} />
            <span>Importer</span>
          </button>
        </form>
      </div>
    </div>
  </div>
{/if}
