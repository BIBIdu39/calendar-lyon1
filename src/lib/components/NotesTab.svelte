<script lang="ts">
  import { notesStore, type SubjectSortOption } from '$lib/notes/notesStore.svelte';
  import { IUT_DEPARTMENTS } from '$lib/notes/iutDepartments';
  import { computeUEAverage, getGradeOutOf20, parseExamCoef } from '$lib/notes/gradeCalculator';
  import type { UE } from '$lib/notes/types';
  import {
    Search,
    X,
    Award,
    BookOpen,
    AlertTriangle,
    Plus,
    Trash2,
    RotateCcw,
    RefreshCw,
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
    Minus
  } from 'lucide-svelte';

  let {
    onRequestReconfigure
  }: {
    onRequestReconfigure: () => void;
  } = $props();

  let subTab = $state<'grades' | 'averages'>('grades');

  // --- Mes notes states ---
  type FilterOption = 'all' | 'graded' | 'waiting' | 'empty';
  let activeFilter = $state<FilterOption>('all');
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

  const semesterOptions = ['S1', 'S2', 'S3', 'S4', 'S5', 'S6'];
  const parcoursOptions: { id: 'A' | 'B' | 'C'; label: string }[] = [
    { id: 'A', label: 'Parcours A · RACD' },
    { id: 'B', label: 'Parcours B · DACS' },
    { id: 'C', label: 'Parcours C · AGED' }
  ];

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
    const q = notesStore.searchQuery.trim().toLowerCase();
    if (q) {
      list = list.filter(
        (ue) =>
          ue.name.toLowerCase().includes(q) ||
          (ue.code && ue.code.toLowerCase().includes(q)) ||
          (ue.teachers && ue.teachers.some((t) => t.toLowerCase().includes(q))) ||
          (ue.grades && ue.grades.some((g) => g.title.toLowerCase().includes(q)))
      );
    }

    if (activeFilter === 'graded') {
      list = list.filter((ue) =>
        (ue.grades || []).some((g) => g.value !== 'En attente' && !isNaN(parseFloat(g.value)))
      );
    } else if (activeFilter === 'waiting') {
      list = list.filter((ue) =>
        (ue.grades || []).some((g) => g.value === 'En attente' || isNaN(parseFloat(g.value)))
      );
    } else if (activeFilter === 'empty') {
      list = list.filter((ue) => !ue.grades || ue.grades.length === 0);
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

  // Ensure a default target UE is selected when entering simulator
  $effect(() => {
    if (!simTargetUeId && notesStore.semesterCalculation.subjects.length > 0) {
      simTargetUeId = notesStore.semesterCalculation.subjects[0].ueId;
    }
  });

  // Live "Et si..." quick simulation + multi-simulations per UE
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
        const totalGraded = sub.gradedCount + sub.simulatedGrades.length;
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
    if (!simTargetUeId) return;
    const val = parseFloat(simScoreInput.replace(',', '.'));
    if (!isNaN(val) && val >= 0 && val <= 20) {
      notesStore.addSimulation(simTargetUeId, simTitleInput, val, 20);
    }
  }

  function adjustCoef(ueId: string, code: string, currentCoef: number, delta: number) {
    const next = Math.max(0.5, Math.round((currentCoef + delta) * 2) / 2);
    notesStore.setCustomCoefficient(code || ueId, next);
  }

  async function copyShareCode() {
    const code = notesStore.exportActiveProfileCode();
    try {
      await navigator.clipboard.writeText(code);
      copiedShare = true;
      profileFeedback = 'Code de profil copié dans le presse-papiers !';
      setTimeout(() => (copiedShare = false), 2000);
    } catch {
      profileFeedback = code;
    }
  }

  function handleImportProfile(e: Event) {
    e.preventDefault();
    const res = notesStore.importProfileFromCode(importCodeInput);
    if (res.ok) {
      profileFeedback = `Profil « ${res.profileName} » importé et activé.`;
      importCodeInput = '';
    } else {
      profileFeedback = res.error || 'Code invalide.';
    }
  }
</script>

<div class="flex-1 flex flex-col overflow-hidden">
  <!-- Segmented Switcher: Mes notes | Moyennes & Simu -->
  <div class="px-5 pb-2.5 flex items-center justify-between gap-2 shrink-0">
    <div class="flex-1 p-1 rounded-full bg-surface border border-border grid grid-cols-2 gap-1">
      <button
        type="button"
        onclick={() => (subTab = 'grades')}
        class="py-1.5 rounded-full text-xs font-bold transition-all {subTab === 'grades'
          ? 'bg-primary text-primary-fg shadow-sm'
          : 'text-text-muted'}"
      >
        Mes notes
      </button>
      <button
        type="button"
        onclick={() => (subTab = 'averages')}
        class="py-1.5 rounded-full text-xs font-bold transition-all {subTab === 'averages'
          ? 'bg-primary text-primary-fg shadow-sm'
          : 'text-text-muted'}"
      >
        Moyennes & Simu
      </button>
    </div>

    <button
      type="button"
      onclick={() => notesStore.syncNotes()}
      disabled={notesStore.loading}
      title="Rafraîchir Tomuss"
      class="w-9 h-9 rounded-full bg-surface border border-border flex items-center justify-center shrink-0 active:scale-95 disabled:opacity-50"
    >
      <RefreshCw size={15} class={notesStore.loading ? 'animate-spin' : ''} />
    </button>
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
    <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pb-28 space-y-3">
      <!-- Synthesis Card (Moyenne générale + Notées + En attente) -->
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
              onclick={() => (activeFilter = 'graded')}
              class="px-3 py-2 rounded-2xl bg-surface-elevated border border-border text-center active:scale-95"
            >
              <div class="text-sm font-extrabold text-emerald-500 tabular-nums">
                {notesStore.stats.scoredCount}
              </div>
              <div class="text-[10px] text-text-muted font-semibold">Notées</div>
            </button>
            <button
              type="button"
              onclick={() => (activeFilter = 'waiting')}
              class="px-3 py-2 rounded-2xl bg-surface-elevated border border-border text-center active:scale-95"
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
              onclick={() => (notesStore.activeSemesterIndex = idx)}
              class="px-3 py-1 rounded-full text-[11px] font-bold shrink-0 {notesStore.activeSemesterIndex === idx
                ? 'bg-primary text-primary-fg'
                : 'bg-surface border border-border text-text-muted'}"
            >
              {sem.name}
            </button>
          {/each}
        </div>
      {/if}

      <!-- Search + Sort -->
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

      <!-- Filter Pills -->
      <div class="flex items-center gap-1.5 overflow-x-auto no-scrollbar">
        {#each [
          { id: 'all', label: `Toutes (${notesStore.visibleUes.length})` },
          { id: 'graded', label: 'Notées' },
          { id: 'waiting', label: 'En attente' },
          { id: 'empty', label: 'Sans note' }
        ] as tab}
          <button
            type="button"
            onclick={() => (activeFilter = tab.id as FilterOption)}
            class="px-3 py-1 rounded-full text-[11px] font-semibold shrink-0 transition-all {activeFilter === tab.id
              ? 'bg-primary text-primary-fg'
              : 'bg-surface-elevated text-text-muted'}"
          >
            {tab.label}
          </button>
        {/each}
      </div>

      <!-- Restore hidden UEs bar -->
      {#if notesStore.hiddenUes.length > 0}
        <div class="px-3.5 py-2 rounded-2xl bg-surface-elevated border border-border flex items-center justify-between text-[11px]">
          <span class="text-text-muted">
            {notesStore.hiddenUes.length} matière(s) masquée(s)
          </span>
          <button
            type="button"
            onclick={() => notesStore.restoreAllHiddenUes()}
            class="font-bold text-text underline"
          >
            Tout réafficher
          </button>
        </div>
      {/if}

      {#if filteredUes.length === 0}
        <div class="rounded-[24px] bg-surface border border-border p-7 text-center space-y-3 mt-2">
          <BookOpen size={24} class="mx-auto text-text-faint" />
          <div class="text-sm font-bold">Aucune note Tomuss disponible</div>
          <p class="text-xs text-text-muted leading-relaxed">
            {notesStore.hasTomussSource
              ? 'Les nouvelles notes apparaîtront dès publication sur Tomuss.'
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
          {@const grades = ue.grades || []}
          {@const waitingCount = grades.filter((g) => g.value === 'En attente' || isNaN(parseFloat(g.value))).length}
          {@const gradedCount = grades.length - waitingCount}

          <div class="rounded-[22px] bg-surface border border-border shadow-sm overflow-hidden">
            <button
              type="button"
              onclick={() => (expandedUeIds = { ...expandedUeIds, [ue.id]: !isExpanded })}
              class="w-full text-left p-4 space-y-2.5 active:opacity-85 transition-opacity"
            >
              <div class="flex items-start justify-between gap-3">
                <div class="min-w-0 flex-1">
                  <div class="text-[10px] font-semibold text-text-muted">
                    {ue.code ? `${ue.code} · ` : ''}
                    {#if grades.length === 0}
                      Aucune évaluation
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

              <!-- Preview Grade Chips -->
              {#if grades.length > 0}
                <div class="flex flex-wrap gap-1.5">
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
              {/if}
            </button>

            {#if isExpanded}
              <div class="px-4 pb-4 pt-2 border-t border-border-subtle space-y-2">
                {#if grades.length === 0}
                  <p class="text-xs text-text-muted text-center py-2">
                    Aucune évaluation publiée dans cette matière.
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
                          {#if grade.rank > 0 && grade.totalStudents > 0}
                            <span class="font-bold text-amber-500">
                              · Rang {grade.rank}/{grade.totalStudents}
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
                    onclick={() => notesStore.hideUe(ue.id)}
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
    </div>

  {:else}
    <!-- ================= MOYENNES & SIMULATEUR ================= -->
    {@const semCalc = notesStore.semesterCalculation}
    {@const compCalc = notesStore.competencyCalculation}
    {@const displayAvg = simActive ? liveSimMetrics.simAvg : liveSimMetrics.baseAvg}

    <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pb-28 space-y-3.5">
      <!-- Top Row: Filière / Semestre / Simu On-Off / Profils -->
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
            onclick={() => (simActive = !simActive)}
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
                onclick={() => notesStore.setParcours(p.id)}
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
                onclick={() => (simTargetUeId = sub.ueId)}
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
                  onclick={() => (simScoreInput = String(preset))}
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
            onclick={() => (averagesMode = 'subjects')}
            class="py-1.5 rounded-full text-xs font-bold {averagesMode === 'subjects'
              ? 'bg-primary text-primary-fg shadow-sm'
              : 'text-text-muted'}"
          >
            Matières ({displayedAveragesSubjects.length})
          </button>
          <button
            type="button"
            onclick={() => (averagesMode = 'competencies')}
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
                onclick={() =>
                  (expandedCompIds = { ...expandedCompIds, [comp.competencyId]: !isCompExp })}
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
              onclick={() => notesStore.setHidePendingInAverages(!notesStore.hidePendingInAverages)}
              class="text-[10px] text-text-muted underline"
            >
              {notesStore.hidePendingInAverages ? 'Afficher aussi sans notes' : 'Masquer les matières sans notes'}
            </button>
          </div>
          <div class="flex items-center gap-1.5">
            <button
              type="button"
              onclick={() => {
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
            {@const grades = ueObj?.grades || []}
            {@const barWidth = avg !== null ? Math.min(100, Math.max(4, (avg / 20) * 100)) : 0}

            <div class="rounded-[22px] bg-surface border border-border p-4 space-y-2.5 shadow-sm transition-opacity {isIgnored ? 'opacity-45' : ''}">
              <div class="flex items-start justify-between gap-2">
                <div class="min-w-0 flex-1">
                  <div class="text-[10px] font-semibold text-text-muted">
                    {sub.code ? `${sub.code} · ` : ''}{sub.gradedCount} évaluation(s)
                  </div>
                  <div class="text-sm font-bold leading-snug">{sub.name}</div>
                </div>
                <div class="px-2.5 py-1 rounded-xl font-mono text-xs font-extrabold tabular-nums shrink-0 {scoreSoftClass(avg)}">
                  {avg !== null ? `${avg.toFixed(2)}/20` : '--'}
                </div>
              </div>

              {#if grades.length > 0}
                <div class="flex flex-wrap gap-1.5">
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
              {/if}

              <div class="pt-2 border-t border-border-subtle flex items-center gap-2.5">
                <button
                  type="button"
                  onclick={() => (ignoredUeIds = { ...ignoredUeIds, [sub.ueId]: !isIgnored })}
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
    </div>
  {/if}
</div>

<!-- Profile Manager & Share Code Modal -->
{#if showProfileModal}
  <button
    type="button"
    onclick={() => (showProfileModal = false)}
    aria-label="Fermer"
    class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-40"
  ></button>
  <div class="fixed left-0 right-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-7 sheet-enter shadow-2xl max-h-[85dvh] flex flex-col space-y-3.5">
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
              onclick={() => notesStore.setActiveProfile(prof.id)}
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
            onclick={() => notesStore.setAllCoefficientsToOne()}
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
