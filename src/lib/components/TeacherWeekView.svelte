<script lang="ts">
  import {
    calendarStore,
    TEACHER_GRADIENTS,
    getEventTheme,
    TYPE_STYLES
  } from '$lib/store.svelte';
  import type { CourseEvent, TeacherScheduleResult } from '$lib/types';
  import {
    ArrowLeft,
    ChevronLeft,
    ChevronRight,
    Loader2,
    Link2,
    MapPin,
    Clock,
    X
  } from 'lucide-svelte';
  import {
    format,
    startOfWeek,
    addDays,
    isSameDay,
    differenceInMinutes
  } from 'date-fns';
  import { fr } from 'date-fns/locale';
  import { onMount } from 'svelte';

  let {
    teacherName,
    initialDate,
    onBack,
    onRequestLogin
  }: {
    teacherName: string;
    initialDate: Date;
    onBack: () => void;
    onRequestLogin?: () => void;
  } = $props();

  let currentDate = $state(new Date());
  let loading = $state(true);
  let result = $state<TeacherScheduleResult | null>(null);
  let showBindId = $state(false);
  let customResourceId = $state('');
  let inspectedEvent = $state<CourseEvent | null>(null);
  let currentTime = $state(new Date());

  const HOUR_HEIGHT = 54;
  const startHour = 8;
  const endHour = 19;
  const totalHours = endHour - startHour;
  const totalGridHeight = totalHours * HOUR_HEIGHT;
  const hours = Array.from({ length: totalHours + 1 }).map((_, i) => i + startHour);

  const SEMESTER_START_MONDAY = new Date('2026-09-07T00:00:00');
  function getAcademicWeek(date: Date): number {
    const monday = startOfWeek(date, { weekStartsOn: 1 });
    const diffWeeks = Math.floor(
      (monday.getTime() - SEMESTER_START_MONDAY.getTime()) / (7 * 24 * 3600 * 1000)
    );
    return Math.max(1, diffWeeks + 1);
  }

  async function loadSchedule(explicitId?: string) {
    loading = true;
    result = await calendarStore.getTeacherSchedule(teacherName, explicitId);
    loading = false;
  }

  onMount(() => {
    currentDate = new Date(initialDate);
    customResourceId = calendarStore.preferences.teacherIds[teacherName] || '';
    loadSchedule();

    const interval = setInterval(() => {
      currentTime = new Date();
    }, 60000);
    return () => clearInterval(interval);
  });

  let gradientBg = $derived.by(() => {
    const preset =
      TEACHER_GRADIENTS[calendarStore.preferences.teacherGradient] || TEACHER_GRADIENTS.blue;
    return calendarStore.preferences.theme === 'dark' ? preset.cssDark : preset.cssLight;
  });

  let weekDays = $derived.by(() => {
    const monday = startOfWeek(currentDate, { weekStartsOn: 1 });
    const sat = addDays(monday, 5);
    const hasSat = (result?.events || []).some((e) => isSameDay(new Date(e.start), sat));
    return Array.from({ length: hasSat ? 6 : 5 }).map((_, i) => addDays(monday, i));
  });

  let academicWeekNumber = $derived(getAcademicWeek(currentDate));

  let weekRangeLabel = $derived.by(() => {
    const first = weekDays[0];
    const last = weekDays[weekDays.length - 1];
    if (!first || !last) return '';
    if (first.getMonth() === last.getMonth()) {
      return `${format(first, 'd', { locale: fr })}–${format(last, 'd MMM', { locale: fr })}`;
    }
    return `${format(first, 'd MMM', { locale: fr })}–${format(last, 'd MMM', { locale: fr })}`;
  });

  let isCurrentWeek = $derived(
    isSameDay(
      startOfWeek(currentDate, { weekStartsOn: 1 }),
      startOfWeek(currentTime, { weekStartsOn: 1 })
    )
  );

  let currentTimePositionPx = $derived.by(() => {
    const mins = (currentTime.getHours() - startHour) * 60 + currentTime.getMinutes();
    return Math.round((mins / 60) * HOUR_HEIGHT);
  });

  function getEventsForDay(day: Date): CourseEvent[] {
    return (result?.events || []).filter((e) => isSameDay(new Date(e.start), day));
  }

  function calculateCardStyle(event: CourseEvent) {
    const start = new Date(event.start);
    const end = new Date(event.end);
    const startMins = (start.getHours() - startHour) * 60 + start.getMinutes();
    const durationMins = Math.max(30, differenceInMinutes(end, start));
    const topPx = Math.max(0, Math.round((startMins / 60) * HOUR_HEIGHT) + 2);
    const heightPx = Math.max(30, Math.round((durationMins / 60) * HOUR_HEIGHT) - 4);

    const totalCols = event.totalCols || 1;
    const colIndex = event.colIndex || 0;
    const widthPct = 100 / totalCols;
    const leftPct = widthPct * colIndex;

    const customColor = calendarStore.preferences.colors[event.title] || event.color;
    const theme = getEventTheme(event.title, customColor, event.type);

    return `top:${topPx}px; height:${heightPx}px; width:calc(${widthPct}% - 4px); left:calc(${leftPct}% + 2px); background-color:${theme.bgSolid}; box-shadow:0 3px 10px ${theme.bg};`;
  }

  async function handleBindSubmit(e: Event) {
    e.preventDefault();
    let val = customResourceId.trim();
    if (!val) return;
    // Allow pasting a full ADE iCal URL and auto-extract its resources=... ID
    const resMatch = val.match(/[?&]resources=([0-9,]+)/i);
    if (resMatch) {
      val = resMatch[1];
      customResourceId = val;
    }
    showBindId = false;
    await loadSchedule(val);
  }
</script>

<div
  class="fixed inset-0 z-40 flex flex-col text-text overflow-hidden pt-safe"
  style="background: {gradientBg};"
>
  <div class="flex flex-col h-full w-full max-w-4xl mx-auto overflow-hidden relative">
    <!-- Top Header with Back Button top-left -->
    <header class="px-4 pt-3.5 pb-2.5 flex items-center justify-between gap-2 shrink-0">
      <div class="flex items-center gap-2.5 min-w-0">
        <button
          type="button"
          onclick={onBack}
          aria-label="Retour à mon emploi du temps"
          class="w-10 h-10 rounded-full bg-surface/90 backdrop-blur-md border border-border flex items-center justify-center shadow-sm active:scale-95 transition-transform shrink-0"
        >
          <ArrowLeft size={18} />
        </button>
        <div class="min-w-0">
          <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted flex items-center gap-1.5">
            <span>Agenda du professeur</span>
            {#if !loading && result?.source === 'ade'}
              <span class="px-1.5 py-0.2 rounded-full bg-emerald-500/20 text-emerald-600 dark:text-emerald-400">Complet ADE</span>
            {/if}
          </div>
          <h1 class="text-base font-bold tracking-tight truncate">{teacherName}</h1>
        </div>
      </div>

      <button
        type="button"
        onclick={() => (showBindId = !showBindId)}
        class="h-9 px-3 rounded-full bg-surface/85 backdrop-blur-md border border-border text-[11px] font-bold inline-flex items-center gap-1.5 shrink-0 active:scale-95 transition-transform shadow-sm"
      >
        <Link2 size={13} />
        <span>{result?.source === 'ade' ? 'ADE ✓' : 'ID ADE'}</span>
      </button>
    </header>

    <!-- Optional inline ADE resource ID binder -->
    {#if showBindId}
      <form
        onsubmit={handleBindSubmit}
        class="mx-4 mb-2.5 p-2.5 rounded-2xl bg-surface/90 backdrop-blur-md border border-border flex items-center gap-2 shrink-0 shadow-sm"
      >
        <input
          type="text"
          bind:value={customResourceId}
          placeholder="ID ressource ADE ou URL (ex: 14820)"
          class="flex-1 px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-mono outline-none"
        />
        <button
          type="submit"
          class="px-3.5 py-2 rounded-xl bg-primary text-primary-fg text-xs font-bold active:scale-95"
        >
          Charger
        </button>
      </form>
    {:else if !loading && result?.source === 'local'}
      <div class="mx-4 mb-2 px-3.5 py-2.5 rounded-2xl bg-surface/85 backdrop-blur-md border border-border flex items-center justify-between gap-2 text-[11px] shrink-0 overflow-hidden">
        <span class="text-text-muted leading-snug min-w-0 break-words">{result.hint || 'Affichage issu de ton emploi du temps.'}</span>
        {#if onRequestLogin}
          <button
            type="button"
            onclick={onRequestLogin}
            class="px-3 py-1.5 rounded-full bg-primary text-primary-fg text-[10px] font-bold shrink-0 active:scale-95"
          >
            {calendarStore.preferences.lyon1?.authMode === 'cas' ? 'Reconnecter' : 'Connexion'}
          </button>
        {/if}
      </div>
    {/if}

    <!-- Week Switcher -->
    <div class="px-5 pb-2 flex items-center justify-between gap-2 shrink-0">
      <button
        type="button"
        onclick={() => (currentDate = addDays(currentDate, -7))}
        aria-label="Semaine précédente"
        class="w-8 h-8 rounded-full bg-surface/85 backdrop-blur-md border border-border flex items-center justify-center active:scale-95 transition-transform shadow-sm"
      >
        <ChevronLeft size={16} />
      </button>
      <span class="text-xs font-bold tabular-nums capitalize">
        Semaine {academicWeekNumber} · {weekRangeLabel}
      </span>
      <button
        type="button"
        onclick={() => (currentDate = addDays(currentDate, 7))}
        aria-label="Semaine suivante"
        class="w-8 h-8 rounded-full bg-surface/85 backdrop-blur-md border border-border flex items-center justify-center active:scale-95 transition-transform shadow-sm"
      >
        <ChevronRight size={16} />
      </button>
    </div>

    <!-- Floating Day Pills Header -->
    <div class="flex shrink-0 pr-2 pb-2">
      <div class="w-10 shrink-0"></div>
      <div
        class="flex-1 grid gap-1"
        style="grid-template-columns: repeat({weekDays.length}, minmax(0, 1fr));"
      >
        {#each weekDays as day}
          {@const isTodayCol = isSameDay(day, currentTime)}
          <div
            class="flex flex-col items-center justify-center py-1.5 rounded-2xl transition-all {isTodayCol
              ? 'bg-primary text-primary-fg shadow-sm'
              : 'bg-surface/85 backdrop-blur-md text-text-muted border border-border'}"
          >
            <span class="text-[9px] font-bold uppercase tracking-wide opacity-80">
              {format(day, 'EEE', { locale: fr }).replace('.', '')}
            </span>
            <span class="text-xs font-extrabold tabular-nums leading-tight mt-0.5">
              {format(day, 'd')}
            </span>
          </div>
        {/each}
      </div>
    </div>

    <!-- Time Grid -->
    {#if loading}
      <div class="flex-1 flex flex-col items-center justify-center gap-2.5 text-xs text-text-muted">
        <Loader2 size={24} class="animate-spin text-text" />
        <span>Chargement de l’emploi du temps de {teacherName}…</span>
      </div>
    {:else}
      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll pr-2 pb-16">
        <div class="flex relative py-2">
          <!-- Hours Column -->
          <div class="w-10 shrink-0 relative" style="height: {totalGridHeight}px;">
            {#each hours as h, i}
              <div
                class="absolute right-1.5 text-[10px] font-mono tabular-nums text-text-muted"
                style="top: {i * HOUR_HEIGHT - 6}px;"
              >
                {String(h).padStart(2, '0')}h
              </div>
            {/each}
          </div>

          <!-- Day Columns -->
          <div class="flex-1 flex">
            {#each weekDays as day}
              {@const isTodayCol = isSameDay(day, currentTime)}
              {@const colEvents = getEventsForDay(day)}
              <div
                class="relative flex-1 border-l border-border"
                style="height: {totalGridHeight}px;"
              >
                {#each hours.slice(0, -1) as _, i}
                  <div
                    class="absolute left-0 right-0 border-t border-border-subtle pointer-events-none"
                    style="top: {i * HOUR_HEIGHT}px;"
                  ></div>
                {/each}

                {#each colEvents as ev (ev.id)}
                  <button
                    type="button"
                    onclick={() => (inspectedEvent = ev)}
                    style={calculateCardStyle(ev)}
                    class="absolute text-left rounded-xl p-1.5 overflow-hidden text-white active:scale-95 transition-transform"
                  >
                    <div class="text-[9.5px] sm:text-[11px] font-bold leading-tight line-clamp-2 text-white">
                      {ev.title}
                    </div>
                    <div class="text-[8.5px] sm:text-[10px] font-medium truncate mt-0.5 text-white/85">
                      {ev.location}
                    </div>
                  </button>
                {/each}

                {#if isTodayCol && currentTimePositionPx >= 0 && currentTimePositionPx <= totalGridHeight}
                  <div
                    class="absolute left-0 right-0 z-10 flex items-center pointer-events-none"
                    style="top: {currentTimePositionPx}px;"
                  >
                    <div class="w-2 h-2 rounded-full bg-rose-500 -ml-1"></div>
                    <div class="flex-1 h-[1.5px] bg-rose-500"></div>
                  </div>
                {/if}
              </div>
            {/each}
          </div>
        </div>
      </div>
    {/if}

    <!-- Floating Aujourd'hui pill when away from current week -->
    {#if !isCurrentWeek}
      <button
        type="button"
        onclick={() => (currentDate = new Date())}
        class="fixed bottom-6 left-1/2 -translate-x-1/2 px-4 py-2 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center gap-1.5 shadow-xl active:scale-95 transition-all z-30"
      >
        <span>↩</span>
        <span>Aujourd’hui</span>
      </button>
    {/if}
  </div>

  <!-- Mini detail popup when tapping a course in the professor's week grid -->
  {#if inspectedEvent}
    {@const tMeta = TYPE_STYLES[inspectedEvent.type] || TYPE_STYLES.OTHER}
    <button
      type="button"
      onclick={() => (inspectedEvent = null)}
      aria-label="Fermer"
      class="fixed inset-0 bg-black/45 backdrop-blur-[2px] z-40"
    ></button>
    <div class="fixed left-4 right-4 bottom-6 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-sm z-50 bg-surface text-text border border-border rounded-[26px] p-4 shadow-2xl sheet-enter space-y-2.5">
      <div class="flex items-center justify-between">
        <span class="text-[11px] font-bold px-2.5 py-0.5 rounded-full bg-surface-elevated">
          {tMeta.label}
        </span>
        <button
          type="button"
          onclick={() => (inspectedEvent = null)}
          class="p-1 text-text-muted hover:text-text"
        >
          <X size={15} />
        </button>
      </div>
      <div class="text-base font-bold leading-snug">{inspectedEvent.title}</div>
      <div class="flex items-center gap-3 text-xs text-text-muted">
        <span class="inline-flex items-center gap-1">
          <Clock size={12} />
          {format(new Date(inspectedEvent.start), 'HH:mm')}–{format(new Date(inspectedEvent.end), 'HH:mm')}
        </span>
        <span class="inline-flex items-center gap-1 truncate">
          <MapPin size={12} />
          {inspectedEvent.location}
        </span>
      </div>
    </div>
  {/if}
</div>
