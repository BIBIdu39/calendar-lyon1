<script lang="ts">
  import {
    calendarStore,
    TEACHER_GRADIENTS,
    getEventTheme,
    TYPE_STYLES
  } from '#lib/store.svelte.ts';
  import { notesStore } from '#lib/notes/notesStore.svelte.ts';
  import { nativeBridge } from '#lib/native-bridge.ts';
  import { registerBackHandler } from '#lib/back-handler.ts';
  import type { CourseEvent, TeacherScheduleResult } from '#lib/types.ts';
  import {
    ArrowLeft,
    ChevronLeft,
    ChevronRight,
    Loader2,
    MapPin,
    Clock,
    Link2,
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
    onBack
  }: {
    teacherName: string;
    initialDate: Date;
    onBack: () => void;
  } = $props();

  let currentDate = $state(new Date());
  let loading = $state(true);
  let result = $state<TeacherScheduleResult | null>(null);
  let inspectedEvent = $state<CourseEvent | null>(null);
  let currentTime = $state(new Date());
  let showManualIdInput = $state(false);
  let manualIdInput = $state('');
  let swipeStartX = 0;
  let swipeStartY = 0;

  const HOUR_HEIGHT = 54;
  const startHour = 8;
  const endHour = 19;
  const totalHours = endHour - startHour;
  const totalGridHeight = totalHours * HOUR_HEIGHT;
  const hours = Array.from({ length: totalHours + 1 }).map((_, i) => i + startHour);

  function haptic(kind: 'light' | 'medium' | 'selection' = 'light') {
    if (notesStore.hapticsEnabled) {
      nativeBridge.haptic(kind);
    }
  }

  function getAcademicWeek(date: Date): number {
    const monday = startOfWeek(date, { weekStartsOn: 1 });
    const acadYear = date.getMonth() >= 8 ? date.getFullYear() : date.getFullYear() - 1;
    const sept1 = new Date(acadYear, 8, 1);
    const diffToMonday = (8 - sept1.getDay()) % 7;
    const semesterStartMonday = startOfWeek(addDays(sept1, diffToMonday), { weekStartsOn: 1 });
    const diffWeeks = Math.floor(
      (monday.getTime() - semesterStartMonday.getTime()) / (7 * 24 * 3600 * 1000)
    );
    return Math.max(1, diffWeeks + 1);
  }

  async function loadSchedule(explicitResourceId?: string) {
    loading = true;
    result = await calendarStore.getTeacherSchedule(teacherName, explicitResourceId);
    if (result.source === 'ade') {
      showManualIdInput = false;
    }
    loading = false;
  }

  function handleWeekSwipeStart(e: TouchEvent) {
    if (e.touches.length !== 1) return;
    swipeStartX = e.touches[0].clientX;
    swipeStartY = e.touches[0].clientY;
  }

  function handleWeekSwipeEnd(e: TouchEvent) {
    if (e.changedTouches.length !== 1) return;
    const dx = e.changedTouches[0].clientX - swipeStartX;
    const dy = e.changedTouches[0].clientY - swipeStartY;
    if (Math.abs(dx) > 48 && Math.abs(dx) > Math.abs(dy) * 1.35) {
      haptic('selection');
      currentDate = addDays(currentDate, dx < 0 ? 7 : -7);
    }
  }

  async function submitManualId(e: Event) {
    e.preventDefault();
    const cleaned = manualIdInput.replace(/\D+/g, '').trim();
    if (!cleaned) return;
    haptic('medium');
    await loadSchedule(cleaned);
  }

  onMount(() => {
    currentDate = new Date(initialDate);
    loadSchedule();

    const unregisterBack = registerBackHandler(100, () => {
      if (inspectedEvent) {
        inspectedEvent = null;
        return true;
      }
      if (showManualIdInput) {
        showManualIdInput = false;
        return true;
      }
      onBack();
      return true;
    });

    const interval = setInterval(() => {
      currentTime = new Date();
    }, 60000);
    return () => {
      unregisterBack();
      clearInterval(interval);
    };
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
</script>

<div
  class="fixed inset-0 z-40 flex flex-col text-text overflow-hidden pt-safe"
  style="background: {gradientBg};"
>
  <div class="flex flex-col h-full w-full max-w-4xl mx-auto overflow-hidden relative">
    <header class="px-4 pt-3.5 pb-2.5 flex items-center justify-between gap-2 shrink-0">
      <div class="flex items-center gap-2.5 min-w-0">
        <button
          type="button"
          onclick={() => {
            haptic();
            onBack();
          }}
          aria-label="Retour à mon emploi du temps"
          class="w-10 h-10 rounded-full bg-surface/90 backdrop-blur-md border border-border flex items-center justify-center shadow-sm active:scale-95 transition-transform shrink-0"
        >
          <ArrowLeft size={18} />
        </button>
        <div class="min-w-0">
          <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted">
            {result?.source === 'ade' ? 'Emploi du temps enseignant' : 'Séances avec cet enseignant'}
          </div>
          <h1 class="text-base font-bold tracking-tight truncate">{teacherName}</h1>
        </div>
      </div>

      {#if !loading && result}
        <div class="flex items-center gap-1.5 shrink-0">
          {#if result.source === 'ade'}
            <span class="px-2.5 py-1 rounded-full bg-emerald-500/15 text-emerald-600 dark:text-emerald-400 border border-emerald-500/25 text-[10px] font-bold">
              ADE Lyon 1
            </span>
          {:else}
            <button
              type="button"
              onclick={() => {
                haptic();
                showManualIdInput = !showManualIdInput;
              }}
              class="px-2.5 py-1 rounded-full bg-surface/90 backdrop-blur-md border border-border text-[10px] font-bold text-text inline-flex items-center gap-1 active:scale-95 shadow-sm"
            >
              <Link2 size={11} />
              <span>ID ADE</span>
            </button>
          {/if}
        </div>
      {/if}
    </header>

    {#if showManualIdInput}
      <form
        onsubmit={submitManualId}
        class="mx-4 mb-2 p-2.5 rounded-2xl bg-surface/92 backdrop-blur-md border border-border flex items-center gap-2 shrink-0"
      >
        <input
          type="text"
          inputmode="numeric"
          bind:value={manualIdInput}
          placeholder="ID ressource ADE (ex: 12345)"
          class="flex-1 min-w-0 px-3 py-1.5 rounded-xl bg-surface-elevated border border-border text-xs font-mono outline-none"
        />
        <button
          type="submit"
          class="px-3 py-1.5 rounded-xl bg-primary text-primary-fg text-xs font-bold active:scale-95 shrink-0"
        >
          Charger
        </button>
      </form>
    {/if}

    {#if !loading && result?.hint}
      <div class="mx-4 mb-2 px-3.5 py-2 rounded-2xl bg-surface/85 backdrop-blur-md border border-border text-[11px] text-text-muted shrink-0">
        {result.hint}
      </div>
    {/if}

    <div
      role="region"
      aria-label="Semaine enseignant"
      class="shrink-0"
      ontouchstart={handleWeekSwipeStart}
      ontouchend={handleWeekSwipeEnd}
    >
    <div class="px-5 pb-2 flex items-center justify-between gap-2 shrink-0">
      <button
        type="button"
        onclick={() => {
          haptic('selection');
          currentDate = addDays(currentDate, -7);
        }}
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
        onclick={() => {
          haptic('selection');
          currentDate = addDays(currentDate, 7);
        }}
        aria-label="Semaine suivante"
        class="w-8 h-8 rounded-full bg-surface/85 backdrop-blur-md border border-border flex items-center justify-center active:scale-95 transition-transform shadow-sm"
      >
        <ChevronRight size={16} />
      </button>
    </div>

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
    </div>

    {#if loading}
      <div class="flex-1 flex flex-col items-center justify-center gap-2.5 text-xs text-text-muted">
        <Loader2 size={24} class="animate-spin text-text" />
        <span>Recherche ADE Lyon 1…</span>
      </div>
    {:else}
      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll pr-2 pb-16">
        <div class="flex relative py-2">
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
                    onclick={() => {
                      haptic();
                      inspectedEvent = ev;
                    }}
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

    {#if !isCurrentWeek}
      <button
        type="button"
        onclick={() => {
          haptic();
          currentDate = new Date();
        }}
        class="fixed bottom-6 left-1/2 -translate-x-1/2 px-4 py-2 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center gap-1.5 shadow-xl active:scale-95 transition-all z-30"
      >
        <span>↩</span>
        <span>Aujourd’hui</span>
      </button>
    {/if}
  </div>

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
