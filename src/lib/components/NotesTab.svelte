<script lang="ts">
  import { notesStore } from '$lib/notes/notesStore.svelte';
  import { IUT_DEPARTMENTS } from '$lib/notes/iutDepartments';
  import { computeUEAverage, getGradeOutOf20 } from '$lib/notes/gradeCalculator';
  import { getEventTheme } from '$lib/store.svelte';
  import {
    Search,
    X,
    Award,
    BookOpen,
    AlertTriangle,
    Plus,
    Trash2,
    RotateCcw,
    SlidersHorizontal,
    RefreshCw
  } from 'lucide-svelte';

  let {
    onRequestReconfigure
  }: {
    onRequestReconfigure: () => void;
  } = $props();

  let subTab = $state<'grades' | 'averages'>('grades');
  let showCoefEditor = $state(false);
  let simUeId = $state<string | null>(null);
  let simScore = $state('14');
  let simDenom = $state('20');
  let simTitle = $state('Simulation');

  const semesterOptions = ['S1', 'S2', 'S3', 'S4', 'S5', 'S6'];
  const parcoursOptions: { id: 'A' | 'B' | 'C'; label: string }[] = [
    { id: 'A', label: 'Parcours A · RACD' },
    { id: 'B', label: 'Parcours B · DACS' },
    { id: 'C', label: 'Parcours C · AGED' }
  ];

  let filteredUes = $derived.by(() => {
    const ues = notesStore.currentSemester?.ues || [];
    const q = notesStore.searchQuery.trim().toLowerCase();
    if (!q) return ues;
    return ues.filter(
      (u) =>
        u.name.toLowerCase().includes(q) ||
        u.code.toLowerCase().includes(q) ||
        u.grades.some((g) => g.title.toLowerCase().includes(q))
    );
  });

  function statusBadgeClasses(status: string): string {
    if (status === 'VALIDATED') return 'bg-emerald-500/15 text-emerald-600 dark:text-emerald-400';
    if (status === 'COMPENSATION') return 'bg-amber-500/15 text-amber-600 dark:text-amber-400';
    if (status === 'FAILING') return 'bg-rose-500/15 text-rose-500';
    return 'bg-surface-elevated text-text-muted';
  }

  function statusLabel(status: string): string {
    if (status === 'VALIDATED') return 'Validé';
    if (status === 'COMPENSATION') return 'Compensable';
    if (status === 'FAILING') return 'Non validé';
    return 'En attente';
  }

  function submitSimulation(e: Event) {
    e.preventDefault();
    if (!simUeId) return;
    const score = parseFloat(simScore.replace(',', '.'));
    const denom = parseFloat(simDenom.replace(',', '.'));
    if (!isNaN(score) && !isNaN(denom) && denom > 0) {
      notesStore.addSimulation(simUeId, simTitle, score, denom);
      simUeId = null;
      simScore = '14';
      simDenom = '20';
    }
  }
</script>

<div class="flex-1 flex flex-col overflow-hidden">
  <!-- Segmented Switcher: Mes notes | Moyennes BUT -->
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
        Moyennes BUT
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
    <!-- Search & Semester Pills -->
    <div class="px-5 pb-2.5 space-y-2 shrink-0">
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

      <div class="relative">
        <Search size={14} class="absolute left-3.5 top-1/2 -translate-y-1/2 text-text-faint pointer-events-none" />
        <input
          type="text"
          bind:value={notesStore.searchQuery}
          placeholder="Rechercher une matière ou évaluation…"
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
    </div>

    <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pb-28 space-y-3">
      {#if filteredUes.length === 0}
        <div class="rounded-[24px] bg-surface border border-border p-7 text-center space-y-3 mt-2">
          <BookOpen size={24} class="mx-auto text-text-faint" />
          <div class="text-sm font-bold">Aucune note Tomuss disponible</div>
          <p class="text-xs text-text-muted leading-relaxed">
            {notesStore.hasTomussSource
              ? 'Les nouvelles notes apparaîtront dès publication sur ton flux RSS Tomuss.'
              : 'Configure Tomuss en 1 clic ou via ton lien RSS dans les options.'}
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
          {@const theme = getEventTheme(ue.name)}
          {@const ueAvg = computeUEAverage(ue, notesStore.simulationsMap[ue.id] || [])}
          <div class="rounded-[22px] bg-surface border border-border p-4 shadow-sm space-y-2.5">
            <div class="flex items-start justify-between gap-2">
              <div class="min-w-0">
                {#if ue.code}
                  <span
                    class="inline-block text-[10px] font-bold px-2 py-0.5 rounded-full mb-1"
                    style="background-color: {theme.badgeBg}; color: {theme.badgeText};"
                  >
                    {ue.code}
                  </span>
                {/if}
                <h3 class="text-sm font-bold leading-snug">{ue.name}</h3>
                {#if ue.teachers.length > 0}
                  <p class="text-[11px] text-text-muted truncate">{ue.teachers.join(', ')}</p>
                {/if}
              </div>

              <div class="text-right shrink-0">
                {#if ueAvg !== null}
                  <div class="text-base font-extrabold tabular-nums">{ueAvg.toFixed(2)}</div>
                  <div class="text-[10px] text-text-muted">/ 20</div>
                {:else}
                  <div class="text-[11px] text-text-faint">—</div>
                {/if}
              </div>
            </div>

            {#if ue.grades.length > 0}
              <div class="space-y-1.5 pt-1 border-t border-border-subtle">
                {#each ue.grades as g (g.id)}
                  {@const out20 = getGradeOutOf20(g)}
                  <div class="flex items-center justify-between gap-2 text-xs py-1">
                    <div class="min-w-0 flex-1">
                      <div class="font-medium truncate">{g.title}</div>
                      <div class="text-[10px] text-text-muted flex items-center gap-2">
                        {#if g.average > 0}
                          <span>Promo : {g.average.toFixed(2)}</span>
                        {/if}
                        {#if g.rank > 0 && g.totalStudents > 0}
                          <span>· Rang {g.rank}/{g.totalStudents}</span>
                        {/if}
                      </div>
                    </div>
                    <div class="text-right shrink-0 font-mono tabular-nums">
                      {#if g.value === 'En attente'}
                        <span class="text-[11px] text-text-faint">En attente</span>
                      {:else}
                        <span class="font-bold {out20 !== null && out20 < 8 ? 'text-rose-500' : ''}">
                          {g.value}/{g.denominator}
                        </span>
                      {/if}
                    </div>
                  </div>
                {/each}
              </div>
            {/if}
          </div>
        {/each}
      {/if}
    </div>

  {:else}
    <!-- ========== MOYENNES BUT VIEW ========== -->
    {@const semCalc = notesStore.semesterCalculation}
    {@const compCalc = notesStore.competencyCalculation}

    <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pb-28 space-y-3.5">
      <!-- Department / Semester / Parcours selectors -->
      <div class="rounded-[22px] bg-surface border border-border p-3.5 space-y-2.5 shadow-sm">
        <div class="flex items-center justify-between gap-2">
          <select
            aria-label="Département IUT"
            value={notesStore.selectedDeptId}
            onchange={(e) => notesStore.setDepartment((e.target as HTMLSelectElement).value)}
            class="flex-1 px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-bold outline-none"
          >
            {#each IUT_DEPARTMENTS as dept}
              <option value={dept.id}>{dept.name}</option>
            {/each}
          </select>

          <select
            aria-label="Semestre"
            value={notesStore.selectedSemesterId}
            onchange={(e) => notesStore.setSemesterId((e.target as HTMLSelectElement).value)}
            class="px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-bold outline-none"
          >
            {#each semesterOptions as semId}
              <option value={semId}>{semId}</option>
            {/each}
          </select>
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
      <div class="rounded-[24px] bg-surface border border-border p-4 shadow-sm space-y-2">
        <div class="flex items-center justify-between gap-2">
          <div class="flex items-center gap-2">
            <Award size={16} class="text-text-muted" />
            <span class="text-xs font-bold uppercase tracking-wider text-text-muted">
              Bilan {notesStore.selectedSemesterId}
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

        <div class="flex items-baseline justify-between">
          <div>
            <div class="text-2xl font-extrabold tabular-nums">
              {#if (compCalc?.semesterOverallAverage ?? semCalc.overallAverageWithSimulation) !== null}
                {(compCalc?.semesterOverallAverage ?? semCalc.overallAverageWithSimulation)?.toFixed(2)}
                <span class="text-xs font-semibold text-text-muted">/ 20</span>
              {:else}
                — / 20
              {/if}
            </div>
            <p class="text-[11px] text-text-muted mt-0.5">
              {compCalc ? compCalc.validationMessage : semCalc.validationMessage}
            </p>
          </div>
        </div>
      </div>

      <!-- 6 APC Competencies for BUT Info (S1-S4) -->
      {#if compCalc && compCalc.competencies.some((c) => c.contributingSubjects.length > 0)}
        <div class="space-y-2">
          <div class="text-[11px] font-bold uppercase tracking-wider text-text-muted px-1">
            Compétences APC (100 pts / UE)
          </div>
          {#each compCalc.competencies as comp}
            <div class="rounded-[20px] bg-surface border border-border p-3.5 space-y-2">
              <div class="flex items-center justify-between gap-2">
                <div class="min-w-0">
                  <div class="text-xs font-bold truncate">
                    {comp.code} · {comp.shortName}
                  </div>
                  <div class="text-[10px] text-text-muted truncate">{comp.name}</div>
                </div>
                <div class="flex items-center gap-2 shrink-0">
                  <span class="text-sm font-extrabold tabular-nums">
                    {comp.average !== null ? `${comp.average.toFixed(2)}` : '—'}
                  </span>
                  <span class="text-[10px] font-bold px-2 py-0.5 rounded-full {statusBadgeClasses(comp.status)}">
                    {statusLabel(comp.status)}
                  </span>
                </div>
              </div>

              {#if comp.average !== null}
                <div class="w-full h-1.5 rounded-full bg-surface-elevated overflow-hidden">
                  <div
                    class="h-full rounded-full transition-all {comp.average >= 10
                      ? 'bg-emerald-500'
                      : comp.average >= 8
                        ? 'bg-amber-500'
                        : 'bg-rose-500'}"
                    style="width: {Math.min(100, Math.max(0, (comp.average / 20) * 100))}%;"
                  ></div>
                </div>
              {/if}
            </div>
          {/each}
        </div>
      {/if}

      <!-- Subjects Weighted Table + Simulator + Coefficient Overrides -->
      <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3 shadow-sm">
        <div class="flex items-center justify-between gap-2">
          <span class="text-xs font-bold uppercase tracking-wider text-text-muted">
            Détail par ressource & simulations
          </span>
          <div class="flex items-center gap-1.5">
            <button
              type="button"
              onclick={() => (showCoefEditor = !showCoefEditor)}
              class="px-2.5 py-1 rounded-full bg-surface-elevated border border-border text-[10px] font-bold inline-flex items-center gap-1"
            >
              <SlidersHorizontal size={11} />
              <span>Coefs</span>
            </button>
            <button
              type="button"
              onclick={() => notesStore.resetActiveCoefficients()}
              title="Réinitialiser les coefficients"
              class="p-1.5 rounded-full bg-surface-elevated border border-border text-text-muted"
            >
              <RotateCcw size={11} />
            </button>
          </div>
        </div>

        {#if semCalc.subjects.length === 0}
          <p class="text-xs text-text-muted">Aucune matière Tomuss chargée.</p>
        {:else}
          <div class="space-y-2.5">
            {#each semCalc.subjects as subj (subj.ueId)}
              {@const sims = notesStore.simulationsMap[subj.ueId] || []}
              <div class="p-3 rounded-2xl bg-surface-elevated border border-border space-y-1.5">
                <div class="flex items-center justify-between gap-2">
                  <div class="min-w-0 flex-1">
                    <div class="text-xs font-bold truncate">
                      {subj.code ? `${subj.code} · ` : ''}{subj.name}
                    </div>
                    <div class="text-[10px] text-text-muted">
                      Coef {subj.coefficient} · {subj.gradedCount} note(s)
                    </div>
                  </div>
                  <div class="flex items-center gap-2 shrink-0">
                    <span class="text-xs font-extrabold tabular-nums">
                      {subj.averageWithSimulation !== null
                        ? `${subj.averageWithSimulation.toFixed(2)}/20`
                        : '—'}
                    </span>
                    <button
                      type="button"
                      onclick={() => (simUeId = simUeId === subj.ueId ? null : subj.ueId)}
                      title="Simuler une note"
                      class="w-7 h-7 rounded-full bg-surface border border-border flex items-center justify-center"
                    >
                      <Plus size={12} />
                    </button>
                  </div>
                </div>

                {#if showCoefEditor}
                  <div class="flex items-center justify-between gap-2 pt-1 text-[11px]">
                    <span class="text-text-muted">Coefficient personnalisé :</span>
                    <input
                      type="number"
                      step="0.5"
                      min="0"
                      max="100"
                      value={subj.coefficient}
                      onchange={(e) =>
                        notesStore.setCustomCoefficient(
                          subj.code || subj.ueId,
                          parseFloat((e.target as HTMLInputElement).value)
                        )}
                      class="w-20 px-2 py-1 rounded-xl bg-surface border border-border text-xs font-mono text-right"
                    />
                  </div>
                {/if}

                {#if sims.length > 0}
                  <div class="flex flex-wrap gap-1.5 pt-1">
                    {#each sims as s, idx}
                      <span class="inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-primary/10 text-text text-[10px] font-semibold">
                        <span>{s.title}: {s.score}/{s.denominator}</span>
                        <button
                          type="button"
                          onclick={() => notesStore.removeSimulation(subj.ueId, idx)}
                          aria-label="Supprimer simulation"
                        >
                          <Trash2 size={10} />
                        </button>
                      </span>
                    {/each}
                  </div>
                {/if}

                {#if simUeId === subj.ueId}
                  <form onsubmit={submitSimulation} class="flex items-center gap-1.5 pt-1.5">
                    <input
                      type="text"
                      bind:value={simTitle}
                      placeholder="Titre"
                      class="flex-1 min-w-0 px-2.5 py-1.5 rounded-xl bg-surface border border-border text-[11px]"
                    />
                    <input
                      type="text"
                      bind:value={simScore}
                      class="w-12 px-2 py-1.5 rounded-xl bg-surface border border-border text-[11px] font-mono text-center"
                    />
                    <span class="text-[11px] text-text-muted">/</span>
                    <input
                      type="text"
                      bind:value={simDenom}
                      class="w-12 px-2 py-1.5 rounded-xl bg-surface border border-border text-[11px] font-mono text-center"
                    />
                    <button
                      type="submit"
                      class="px-3 py-1.5 rounded-xl bg-primary text-primary-fg text-[11px] font-bold"
                    >
                      OK
                    </button>
                  </form>
                {/if}
              </div>
            {/each}
          </div>
        {/if}
      </div>
    </div>
  {/if}
</div>
