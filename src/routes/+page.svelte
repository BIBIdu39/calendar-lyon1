<script lang="ts">
  import {
    calendarStore,
    TYPE_STYLES,
    getEventTheme,
    MODERN_PALETTES,
    TEACHER_GRADIENTS
  } from '$lib/store.svelte';
  import type { CourseEvent, CourseType, TeacherGradientId } from '$lib/types';
  import { checkAndApplyOnlineUpdate, type OnlineUpdateResult } from '$lib/updater';
  import Lyon1Portal from '$lib/components/Lyon1Portal.svelte';
  import AddEventSheet from '$lib/components/AddEventSheet.svelte';
  import EventBottomSheet from '$lib/components/EventBottomSheet.svelte';
  import TeacherWeekView from '$lib/components/TeacherWeekView.svelte';
  import {
    ChevronLeft,
    ChevronRight,
    Calendar,
    Columns3,
    List,
    Settings,
    Plus,
    RefreshCw,
    MapPin,
    User,
    Search,
    X,
    ShieldCheck,
    LogOut,
    Download,
    Check,
    AlertCircle,
    Sparkles
  } from 'lucide-svelte';
  import {
    format,
    startOfWeek,
    addDays,
    isSameDay,
    startOfDay,
    isBefore,
    differenceInMinutes
  } from 'date-fns';
  import { fr } from 'date-fns/locale';
  import { onMount } from 'svelte';

  function isAfter18h30(date: Date = new Date()): boolean {
    return date.getHours() > 18 || (date.getHours() === 18 && date.getMinutes() >= 30);
  }

  function getEffectiveToday(): Date {
    const now = new Date();
    return isAfter18h30(now) ? addDays(now, 1) : now;
  }

  let currentDate = $state(getEffectiveToday());
  let view = $state<'day' | 'week' | 'agenda' | 'settings'>('day');
  let selectedFilter = $state<CourseType | 'ALL'>('ALL');
  let showAddSheet = $state(false);
  let showLoginModal = $state(false);
  let activeTeacherView = $state<string | null>(null);
  let selectedSubjectForColor = $state<string | null>(null);
  let currentTime = $state(new Date());

  // App Online Updater State (manual trigger only — never runs automatically on launch)
  const APP_VERSION = '2.0.0';
  let isCheckingUpdate = $state(false);
  let updateResult = $state<OnlineUpdateResult | null>(null);

  // Touch swipe tracking (Jour view)
  let touchStartX = 0;
  let touchStartY = 0;

  function openTeacherWeekView(teacherName: string) {
    triggerHaptic();
    calendarStore.selectedEvent = null;
    activeTeacherView = teacherName;
    if (typeof window !== 'undefined') {
      window.history.pushState({ teacherView: teacherName }, '');
    }
  }

  function closeTeacherWeekView(fromPopState = false) {
    if (!activeTeacherView) return;
    activeTeacherView = null;
    if (!fromPopState && typeof window !== 'undefined' && window.history.state?.teacherView) {
      window.history.back();
    }
  }

  onMount(() => {
    const interval = setInterval(() => {
      currentTime = new Date();
    }, 60000);

    // Handle smartphone hardware / gesture Back button cleanly
    const handlePopState = () => {
      if (activeTeacherView) {
        closeTeacherWeekView(true);
      } else if (calendarStore.selectedEvent) {
        calendarStore.selectedEvent = null;
      } else if (showAddSheet) {
        showAddSheet = false;
      }
    };
    window.addEventListener('popstate', handlePopState);

    return () => {
      clearInterval(interval);
      window.removeEventListener('popstate', handlePopState);
    };
  });

  function triggerHaptic() {
    if (typeof navigator !== 'undefined' && 'vibrate' in navigator) {
      try {
        navigator.vibrate(8);
      } catch {}
    }
  }

  // Academic week calculation (Semaine 1 starts Monday Sept 7, 2026)
  const SEMESTER_START_MONDAY = new Date('2026-09-07T00:00:00');
  function getAcademicWeek(date: Date): number {
    const monday = startOfWeek(date, { weekStartsOn: 1 });
    const diffWeeks = Math.floor((monday.getTime() - SEMESTER_START_MONDAY.getTime()) / (7 * 24 * 3600 * 1000));
    return Math.max(1, diffWeeks + 1);
  }

  let academicWeekNumber = $derived(getAcademicWeek(currentDate));

  // Mon–Fri (or Mon–Sat if there are Saturday events in this week) — used by Semaine tab
  let weekDays = $derived.by(() => {
    const monday = startOfWeek(currentDate, { weekStartsOn: 1 });
    const sat = addDays(monday, 5);
    const hasSatEvents = calendarStore.events.some((e) => isSameDay(new Date(e.start), sat));
    const count = hasSatEvents ? 6 : 5;
    return Array.from({ length: count }).map((_, i) => addDays(monday, i));
  });

  // Scrollable day roulette for Jour tab (-2 weeks to +6 weeks around currentDate's week)
  // Automatically enables Saturday ONLY for weeks that have courses on Saturday
  let rouletteDays = $derived.by(() => {
    const baseMonday = startOfWeek(currentDate, { weekStartsOn: 1 });
    const days: { date: Date; isWeekStart: boolean; weekNum: number }[] = [];
    for (let w = -2; w <= 6; w++) {
      const mon = addDays(baseMonday, w * 7);
      const sat = addDays(mon, 5);
      const hasSat = calendarStore.events.some((e) => isSameDay(new Date(e.start), sat));
      const count = hasSat ? 6 : 5;
      const wNum = getAcademicWeek(mon);
      for (let d = 0; d < count; d++) {
        days.push({
          date: addDays(mon, d),
          isWeekStart: d === 0,
          weekNum: wNum
        });
      }
    }
    return days;
  });

  let rouletteContainer = $state<HTMLDivElement | null>(null);

  $effect(() => {
    // Re-center active day pill in the scrollable roulette whenever currentDate or view changes
    const activeKey = format(currentDate, 'yyyy-MM-dd');
    if (view !== 'day' || !rouletteContainer) return;
    requestAnimationFrame(() => {
      const el = rouletteContainer?.querySelector(`[data-day-key="${activeKey}"]`) as HTMLElement | null;
      if (el) {
        el.scrollIntoView({ behavior: 'smooth', inline: 'center', block: 'nearest' });
      }
    });
  });

  let todayReal = $derived(startOfDay(currentTime));
  let effectiveToday = $derived(getEffectiveToday());

  let isAtToday = $derived.by(() => {
    if (view === 'week') {
      return isSameDay(
        startOfWeek(currentDate, { weekStartsOn: 1 }),
        startOfWeek(effectiveToday, { weekStartsOn: 1 })
      );
    }
    return isSameDay(currentDate, effectiveToday);
  });

  let monthLabel = $derived(format(weekDays[0] || currentDate, 'MMMM', { locale: fr }));
  let weekRangeLabel = $derived.by(() => {
    const first = weekDays[0];
    const last = weekDays[weekDays.length - 1];
    if (!first || !last) return '';
    if (first.getMonth() === last.getMonth()) {
      return `${format(first, 'd', { locale: fr })}–${format(last, 'd MMM', { locale: fr })}`;
    }
    return `${format(first, 'd MMM', { locale: fr })}–${format(last, 'd MMM', { locale: fr })}`;
  });

  function dayHasExam(day: Date): boolean {
    return calendarStore.events.some(
      (e) => e.type === 'EXAM' && isSameDay(new Date(e.start), day)
    );
  }

  function getFilteredEventsForDay(day: Date): CourseEvent[] {
    return calendarStore.events
      .filter((event) => {
        if (!isSameDay(new Date(event.start), day)) return false;
        if (selectedFilter !== 'ALL' && event.type !== selectedFilter) return false;
        if (calendarStore.searchQuery.trim()) {
          const q = calendarStore.searchQuery.toLowerCase();
          return (
            event.title.toLowerCase().includes(q) ||
            event.location.toLowerCase().includes(q) ||
            event.teacher.toLowerCase().includes(q) ||
            (event.code?.toLowerCase().includes(q) ?? false)
          );
        }
        return true;
      })
      .sort((a, b) => new Date(a.start).getTime() - new Date(b.start).getTime());
  }

  let dayEvents = $derived(getFilteredEventsForDay(currentDate));

  let daySummary = $derived.by(() => {
    if (dayEvents.length === 0) return null;
    const totalMins = dayEvents.reduce(
      (acc, e) => acc + Math.max(0, differenceInMinutes(new Date(e.end), new Date(e.start))),
      0
    );
    const hrs = Math.floor(totalMins / 60);
    const mins = totalMins % 60;
    const dur = mins > 0 ? `${hrs}h${String(mins).padStart(2, '0')}` : `${hrs}h`;
    const lastEnd = format(new Date(dayEvents[dayEvents.length - 1].end), 'HH:mm');
    return { count: dayEvents.length, duration: dur, lastEnd };
  });

  let agendaDays = $derived.by(() => {
    return Array.from({ length: 14 })
      .map((_, i) => addDays(currentDate, i))
      .map((day) => ({
        date: day,
        isToday: isSameDay(day, currentTime),
        events: getFilteredEventsForDay(day)
      }))
      .filter((d) => d.events.length > 0);
  });

  let uniqueSubjects = $derived.by(() => {
    const names = new Set<string>();
    for (const ev of calendarStore.events) {
      if (!ev.isCustom && ev.title) names.add(ev.title);
    }
    return [...names].sort((a, b) => a.localeCompare(b));
  });

  function isEventLive(ev: CourseEvent): boolean {
    const nowMs = currentTime.getTime();
    return nowMs >= new Date(ev.start).getTime() && nowMs <= new Date(ev.end).getTime();
  }

  function isEventPast(ev: CourseEvent): boolean {
    return currentTime.getTime() > new Date(ev.end).getTime();
  }

  function getGapMinutes(prev: CourseEvent, curr: CourseEvent): number {
    return differenceInMinutes(new Date(curr.start), new Date(prev.end));
  }

  function formatMinutes(mins: number): string {
    const h = Math.floor(mins / 60);
    const m = mins % 60;
    return m > 0 ? `${h}h${String(m).padStart(2, '0')}` : `${h}h`;
  }

  // Week grid layout constants
  const HOUR_HEIGHT = 54;
  const startHour = 8;
  const endHour = 19;
  const totalHours = endHour - startHour;
  const totalGridHeight = totalHours * HOUR_HEIGHT;
  const hours = Array.from({ length: totalHours + 1 }).map((_, i) => i + startHour);

  let currentTimePositionPx = $derived.by(() => {
    const mins = (currentTime.getHours() - startHour) * 60 + currentTime.getMinutes();
    return Math.round((mins / 60) * HOUR_HEIGHT);
  });

  function calculateWeekCardStyle(event: CourseEvent) {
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

    return {
      style: `top:${topPx}px; height:${heightPx}px; width:calc(${widthPct}% - 4px); left:calc(${leftPct}% + 2px); background-color:${theme.bgSolid}; box-shadow:0 2px 8px ${theme.bg};`,
      theme
    };
  }

  function shiftWeek(delta: number) {
    triggerHaptic();
    currentDate = addDays(currentDate, delta * 7);
  }

  function resetToday() {
    triggerHaptic();
    currentDate = getEffectiveToday();
  }

  function handleTouchStart(e: TouchEvent) {
    touchStartX = e.changedTouches[0].clientX;
    touchStartY = e.changedTouches[0].clientY;
  }

  function handleTouchEnd(e: TouchEvent) {
    if (view !== 'day') return;
    const dx = e.changedTouches[0].clientX - touchStartX;
    const dy = e.changedTouches[0].clientY - touchStartY;
    if (Math.abs(dx) > 65 && Math.abs(dx) > Math.abs(dy) * 1.6) {
      triggerHaptic();
      currentDate = addDays(currentDate, dx < 0 ? 1 : -1);
    }
  }

  function handleKeydown(e: KeyboardEvent) {
    if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
    if (e.key === 'ArrowLeft') {
      currentDate = addDays(currentDate, view === 'day' ? -1 : -7);
    } else if (e.key === 'ArrowRight') {
      currentDate = addDays(currentDate, view === 'day' ? 1 : 7);
    } else if (e.key.toLowerCase() === 't') {
      resetToday();
    } else if (e.key === 'Escape') {
      if (activeTeacherView) {
        closeTeacherWeekView();
      } else {
        calendarStore.selectedEvent = null;
        showAddSheet = false;
      }
    }
  }

  async function checkForUpdate() {
    triggerHaptic();
    isCheckingUpdate = true;
    updateResult = null;
    updateResult = await checkAndApplyOnlineUpdate(APP_VERSION, async () => {
      await calendarStore.savePreferences();
    });
    isCheckingUpdate = false;
  }

  const filterChips: { key: CourseType | 'ALL'; label: string }[] = [
    { key: 'ALL', label: 'Tous' },
    { key: 'CM', label: 'CM' },
    { key: 'TD', label: 'TD' },
    { key: 'TP', label: 'TP' },
    { key: 'EXAM', label: 'DS' },
    { key: 'PERSO', label: 'Perso' }
  ];
</script>

<svelte:window onkeydown={handleKeydown} />

<!-- First-launch Secure Lyon 1 Portal (waits for IndexedDB vault hydration so connected users never see a login flash) -->
{#if (calendarStore.hydrated && !calendarStore.preferences.lyon1?.connected) || showLoginModal}
  <Lyon1Portal
    closable={calendarStore.preferences.lyon1?.connected}
    onDone={() => (showLoginModal = false)}
  />
{/if}

<div
  role="region"
  aria-label="Emploi du temps Édition Pro"
  class="flex flex-col h-full w-full max-w-4xl mx-auto bg-background text-text overflow-hidden relative"
  ontouchstart={handleTouchStart}
  ontouchend={handleTouchEnd}
>
  <!-- ================= TOP HEADER ================= -->
  <header class="px-5 pt-3.5 pb-2.5 flex items-center justify-between shrink-0 gap-3 z-20">
    <button type="button" onclick={resetToday} class="text-left min-w-0 active:opacity-75 transition-opacity">
      <div class="flex items-center gap-2">
        <h1 class="text-lg font-bold tracking-tight capitalize truncate">
          {view === 'settings' ? 'Paramètres' : monthLabel}
        </h1>
        {#if view !== 'settings'}
          <span class="text-[11px] font-semibold px-2.5 py-0.5 rounded-full bg-surface-elevated border border-border text-text-muted tabular-nums shrink-0">
            S{academicWeekNumber}
          </span>
        {/if}
      </div>
      <div class="text-xs text-text-muted truncate mt-0.5">
        {#if calendarStore.preferences.lyon1?.group}
          Lyon 1 · {calendarStore.preferences.lyon1.group} · {weekRangeLabel}
        {:else}
          Lyon 1 · {weekRangeLabel}
        {/if}
      </div>
    </button>

    <div class="flex items-center gap-2 shrink-0">
      <button
        type="button"
        onclick={() => {
          triggerHaptic();
          showAddSheet = true;
        }}
        title="Ajouter un événement"
        class="w-9 h-9 rounded-full bg-primary text-primary-fg flex items-center justify-center shadow-sm active:scale-95 transition-transform"
      >
        <Plus size={18} strokeWidth={2.5} />
      </button>
      <button
        type="button"
        onclick={() => {
          triggerHaptic();
          calendarStore.syncEvents();
        }}
        disabled={calendarStore.loading}
        title="Synchroniser l’emploi du temps"
        class="w-9 h-9 rounded-full bg-surface border border-border flex items-center justify-center shadow-sm active:scale-95 transition-transform disabled:opacity-60"
      >
        <RefreshCw size={15} class={calendarStore.loading ? 'animate-spin' : ''} />
      </button>
    </div>
  </header>

  <!-- Non-blocking Error Banner -->
  {#if calendarStore.error}
    <div class="mx-5 mb-2 px-3.5 py-2.5 rounded-2xl bg-rose-500/12 border border-rose-500/30 text-rose-400 text-xs flex items-center justify-between gap-2 shrink-0">
      <div class="flex items-center gap-2 min-w-0">
        <AlertCircle size={14} class="shrink-0" />
        <span class="truncate">{calendarStore.error}</span>
      </div>
      <button type="button" onclick={() => (calendarStore.error = null)} class="p-1 shrink-0">
        <X size={13} />
      </button>
    </div>
  {/if}

  <!-- ================= MAIN VIEWPORT ================= -->
  <div class="flex-1 flex flex-col overflow-hidden relative">
    <!-- ========== 1. JOUR VIEW ========== -->
    {#if view === 'day'}
      <!-- Scrollable Day Roulette (smart Saturday only when courses exist; red dot ONLY on today & future DS/Exam) -->
      <div
        bind:this={rouletteContainer}
        class="px-5 pb-2.5 flex items-center gap-2 overflow-x-auto no-scrollbar snap-x snap-mandatory shrink-0"
      >
        {#each rouletteDays as item, idx}
          {@const day = item.date}
          {@const dayKey = format(day, 'yyyy-MM-dd')}
          {@const active = isSameDay(day, currentDate)}
          {@const isPastDay = isBefore(startOfDay(day), todayReal)}
          {@const showExamDot = dayHasExam(day) && !isPastDay}
          {#if item.isWeekStart && idx > 0}
            <div class="flex flex-col items-center justify-center shrink-0 px-0.5 select-none">
              <span class="text-[9px] font-bold uppercase tracking-wider text-text-muted/70">S{item.weekNum}</span>
              <span class="w-px h-6 bg-border mt-1"></span>
            </div>
          {/if}
          <button
            type="button"
            data-day-key={dayKey}
            onclick={() => {
              triggerHaptic();
              currentDate = day;
            }}
            class="w-[60px] shrink-0 snap-center py-2.5 rounded-2xl flex flex-col items-center justify-center transition-all active:scale-95 {active
              ? 'bg-primary text-primary-fg shadow-md scale-[1.03]'
              : 'bg-surface text-text-muted border border-border'}"
          >
            <span class="text-[10px] font-semibold uppercase tracking-wide opacity-75">
              {format(day, 'EEE', { locale: fr }).replace('.', '')}
            </span>
            <span class="text-sm font-bold tabular-nums mt-0.5">
              {format(day, 'd')}
            </span>
            <span
              class="w-1.5 h-1.5 rounded-full mt-1"
              style="background-color: {showExamDot ? '#f43f5e' : 'transparent'};"
            ></span>
          </button>
        {/each}
      </div>

      <!-- Quick Filter Pills -->
      <div class="px-5 pb-2.5 flex items-center gap-1.5 overflow-x-auto no-scrollbar shrink-0">
        {#each filterChips as chip}
          <button
            type="button"
            onclick={() => {
              triggerHaptic();
              selectedFilter = chip.key;
            }}
            class="px-3 py-1 rounded-full text-[11px] font-semibold shrink-0 transition-all active:scale-95 {selectedFilter === chip.key
              ? 'bg-primary text-primary-fg'
              : 'bg-surface-elevated text-text-muted'}"
          >
            {chip.label}
          </button>
        {/each}
      </div>

      <!-- Daily Summary -->
      {#if daySummary}
        <div class="px-5 pb-2 flex items-center justify-between text-[11px] text-text-muted shrink-0">
          <span>{daySummary.count} cours · {daySummary.duration}</span>
          <span>Fin à <strong class="text-text">{daySummary.lastEnd}</strong></span>
        </div>
      {/if}

      <!-- Day Course Bubbles (No left side bars) -->
      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pt-1 pb-28 space-y-2.5">
        {#if dayEvents.length === 0}
          <div class="rounded-[24px] bg-surface border border-border p-8 text-center space-y-2 mt-4">
            <Sparkles size={22} class="mx-auto text-text-faint" />
            <div class="text-sm font-bold">Aucun cours ce jour</div>
            <p class="text-xs text-text-muted">
              Profite de ta journée libre ou appuie sur <strong>+</strong> pour ajouter un événement.
            </p>
          </div>
        {:else}
          {#each dayEvents as ev, idx (ev.id)}
            {#if idx > 0}
              {@const gapMins = getGapMinutes(dayEvents[idx - 1], ev)}
              {#if gapMins >= 60}
                <div class="flex items-center gap-2 py-0.5 px-2">
                  <div class="flex-1 h-px bg-border"></div>
                  <span class="text-[10px] font-medium px-2.5 py-0.5 rounded-full bg-surface-elevated text-text-muted">
                    Pause · {formatMinutes(gapMins)}
                  </span>
                  <div class="flex-1 h-px bg-border"></div>
                </div>
              {/if}
            {/if}

            {@const theme = getEventTheme(ev.title, calendarStore.preferences.colors[ev.title] || ev.color, ev.type)}
            {@const live = isEventLive(ev)}
            {@const past = isEventPast(ev)}
            {@const typeShort = TYPE_STYLES[ev.type]?.short || 'Cours'}

            <button
              type="button"
              onclick={() => {
                triggerHaptic();
                calendarStore.selectedEvent = ev;
              }}
              style="border-color: {live ? theme.border : 'var(--border)'};"
              class="w-full text-left rounded-[22px] bg-surface border p-4 shadow-sm active:scale-[0.98] transition-all {past ? 'opacity-50' : ''}"
            >
              <div class="flex items-center justify-between gap-2">
                <span class="text-xs font-mono font-semibold tabular-nums text-text-muted">
                  {format(new Date(ev.start), 'HH:mm')} – {format(new Date(ev.end), 'HH:mm')}
                </span>
                <div class="flex items-center gap-1.5">
                  {#if live}
                    <span class="text-[10px] font-bold px-2 py-0.5 rounded-full bg-emerald-500/15 text-emerald-500 inline-flex items-center gap-1">
                      <span class="w-1.5 h-1.5 rounded-full bg-emerald-500 animate-pulse"></span>
                      EN COURS
                    </span>
                  {/if}
                  <span
                    class="text-[11px] font-bold px-2.5 py-0.5 rounded-full"
                    style="background-color: {theme.badgeBg}; color: {theme.badgeText};"
                  >
                    {typeShort}
                  </span>
                </div>
              </div>

              <div class="text-[15px] font-bold tracking-tight mt-1.5 leading-snug">{ev.title}</div>

              <div class="mt-3 flex items-center justify-between gap-2 text-xs text-text-muted">
                <span class="inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full bg-surface-elevated text-text font-medium truncate">
                  <MapPin size={12} class="shrink-0 opacity-75" />
                  <span class="truncate">{ev.location}</span>
                </span>
                <span class="inline-flex items-center gap-1 truncate">
                  <User size={12} class="shrink-0 opacity-75" />
                  <span class="truncate">{ev.teacher}</span>
                </span>
              </div>
            </button>
          {/each}
        {/if}
      </div>

    <!-- ========== 2. SEMAINE VIEW ========== -->
    {:else if view === 'week'}
      <div class="flex-1 flex flex-col overflow-hidden pb-20">
        <!-- Week Switcher -->
        <div class="px-5 pb-2 flex items-center justify-between gap-2 shrink-0">
          <button
            type="button"
            onclick={() => shiftWeek(-1)}
            aria-label="Semaine précédente"
            class="w-8 h-8 rounded-full bg-surface border border-border flex items-center justify-center active:scale-95 transition-transform"
          >
            <ChevronLeft size={16} />
          </button>
          <span class="text-xs font-bold tabular-nums capitalize">
            Semaine {academicWeekNumber} · {weekRangeLabel}
          </span>
          <button
            type="button"
            onclick={() => shiftWeek(1)}
            aria-label="Semaine suivante"
            class="w-8 h-8 rounded-full bg-surface border border-border flex items-center justify-center active:scale-95 transition-transform"
          >
            <ChevronRight size={16} />
          </button>
        </div>

        <!-- Floating Day Pills Header (Matching Édition Pro bubble style) -->
        <div class="flex shrink-0 pr-2 pb-2">
          <div class="w-10 shrink-0"></div>
          <div class="flex-1 grid gap-1" style="grid-template-columns: repeat({weekDays.length}, minmax(0, 1fr));">
            {#each weekDays as day}
              {@const isTodayCol = isSameDay(day, currentTime)}
              <button
                type="button"
                onclick={() => {
                  triggerHaptic();
                  currentDate = day;
                  view = 'day';
                }}
                class="flex flex-col items-center justify-center py-1.5 rounded-2xl transition-all active:scale-95 {isTodayCol
                  ? 'bg-primary text-primary-fg shadow-sm'
                  : 'bg-surface text-text-muted border border-border'}"
              >
                <span class="text-[9px] font-bold uppercase tracking-wide opacity-80">
                  {format(day, 'EEE', { locale: fr }).replace('.', '')}
                </span>
                <span class="text-xs font-extrabold tabular-nums leading-tight mt-0.5">
                  {format(day, 'd')}
                </span>
              </button>
            {/each}
          </div>
        </div>

        <!-- Scrollable Time Grid with Solid High-Contrast Course Bubbles (No left side bars) -->
        <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll pr-2 pb-8">
          <div class="flex relative py-2">
            <!-- Hours Column -->
            <div class="w-10 shrink-0 relative" style="height: {totalGridHeight}px;">
              {#each hours as h, i}
                <div
                  class="absolute right-1.5 text-[10px] font-mono tabular-nums text-text-faint"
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
                {@const colEvents = getFilteredEventsForDay(day)}
                <div
                  class="relative flex-1 border-l border-border-subtle"
                  style="height: {totalGridHeight}px;"
                >
                  {#each hours.slice(0, -1) as _, i}
                    <div
                      class="absolute left-0 right-0 border-t border-border-subtle pointer-events-none"
                      style="top: {i * HOUR_HEIGHT}px;"
                    ></div>
                  {/each}

                  {#each colEvents as ev (ev.id)}
                    {@const layout = calculateWeekCardStyle(ev)}
                    <button
                      type="button"
                      onclick={() => {
                        triggerHaptic();
                        calendarStore.selectedEvent = ev;
                      }}
                      style={layout.style}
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
      </div>

    <!-- ========== 3. AGENDA VIEW ========== -->
    {:else if view === 'agenda'}
      <div class="px-5 pb-3 shrink-0">
        <div class="relative">
          <Search size={14} class="absolute left-3.5 top-1/2 -translate-y-1/2 text-text-faint pointer-events-none" />
          <input
            type="text"
            bind:value={calendarStore.searchQuery}
            placeholder="Rechercher matière, salle, prof…"
            class="w-full h-10 pl-10 pr-9 rounded-full bg-surface border border-border text-xs outline-none focus:border-text/40"
          />
          {#if calendarStore.searchQuery}
            <button
              type="button"
              onclick={() => (calendarStore.searchQuery = '')}
              class="absolute right-3 top-1/2 -translate-y-1/2 text-text-faint hover:text-text"
            >
              <X size={14} />
            </button>
          {/if}
        </div>
      </div>

      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pb-28 space-y-5">
        {#if agendaDays.length === 0}
          <div class="rounded-[24px] bg-surface border border-border p-8 text-center text-xs text-text-muted">
            Aucun cours à venir sur les 14 prochains jours.
          </div>
        {:else}
          {#each agendaDays as group}
            <div class="space-y-2">
              <div class="flex items-center justify-between px-1">
                <span class="text-xs font-bold uppercase tracking-wider capitalize {group.isToday ? 'text-text' : 'text-text-muted'}">
                  {format(group.date, 'EEEE d MMM', { locale: fr })}
                  {#if group.isToday}· Aujourd’hui{/if}
                </span>
                <span class="text-[11px] text-text-muted">{group.events.length} cours</span>
              </div>

              {#each group.events as ev (ev.id)}
                {@const theme = getEventTheme(ev.title, calendarStore.preferences.colors[ev.title] || ev.color, ev.type)}
                {@const typeShort = TYPE_STYLES[ev.type]?.short || 'Cours'}
                <button
                  type="button"
                  onclick={() => {
                    triggerHaptic();
                    calendarStore.selectedEvent = ev;
                  }}
                  class="w-full text-left rounded-2xl bg-surface border border-border p-3.5 flex items-center justify-between gap-3 active:scale-[0.98] transition-all"
                >
                  <div class="min-w-0 flex-1">
                    <div class="flex items-center gap-2">
                      <span
                        class="text-[10px] font-bold px-2 py-0.5 rounded-full shrink-0"
                        style="background-color: {theme.badgeBg}; color: {theme.badgeText};"
                      >
                        {typeShort}
                      </span>
                      <span class="text-xs font-bold truncate">{ev.title}</span>
                    </div>
                    <div class="text-[11px] text-text-muted truncate mt-1">
                      {ev.location} · {ev.teacher}
                    </div>
                  </div>
                  <div class="text-right shrink-0 font-mono text-[11px] tabular-nums text-text-muted">
                    <div class="font-semibold text-text">{format(new Date(ev.start), 'HH:mm')}</div>
                    <div>{format(new Date(ev.end), 'HH:mm')}</div>
                  </div>
                </button>
              {/each}
            </div>
          {/each}
        {/if}
      </div>

    <!-- ========== 4. PARAMÈTRES (OPTIONS) VIEW ========== -->
    {:else}
      {@const profile = calendarStore.preferences.lyon1}
      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pt-1 pb-28 space-y-4">
        <!-- Compte Lyon 1 CAS -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3 shadow-sm">
          <div class="flex items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <ShieldCheck size={16} class="text-emerald-500" />
              <span class="text-xs font-bold uppercase tracking-wider text-text-muted">Portail Lyon 1</span>
            </div>
            <span class="text-[10px] font-bold px-2.5 py-0.5 rounded-full {profile?.authMode === 'cas'
              ? 'bg-emerald-500/15 text-emerald-500'
              : 'bg-surface-elevated text-text-muted'}">
              {profile?.authMode === 'cas' ? 'Session CAS active' : profile?.authMode === 'manual' ? 'Lien ADE' : 'Mode démo'}
            </span>
          </div>

          <div class="p-3 rounded-2xl bg-surface-elevated border border-border space-y-1">
            <div class="text-sm font-bold">{profile?.displayName || 'Étudiant Lyon 1'}</div>
            <div class="text-xs text-text-muted">{profile?.formation || 'Université Claude Bernard Lyon 1'}</div>
            {#if profile?.username}
              <div class="text-[11px] font-mono text-text-faint">{profile.username}</div>
            {/if}
          </div>

          {#if profile?.detectedGroups && profile.detectedGroups.length > 0}
            <div class="space-y-1.5">
              <div class="text-[11px] font-semibold text-text-muted">Groupe actif</div>
              <div class="flex flex-wrap gap-1.5">
                {#each profile.detectedGroups as grp}
                  <button
                    type="button"
                    onclick={() => calendarStore.setStudentGroup(grp)}
                    class="px-3 py-1 rounded-full text-xs font-bold transition-all active:scale-95 {profile.group === grp
                      ? 'bg-primary text-primary-fg'
                      : 'bg-surface-elevated text-text-muted border border-border'}"
                  >
                    {grp}
                  </button>
                {/each}
              </div>
            </div>
          {/if}

          <div class="flex gap-2">
            <button
              type="button"
              onclick={() => (showLoginModal = true)}
              class="flex-1 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 transition-transform"
            >
              {profile?.authMode === 'cas' ? 'Changer de compte' : 'Connexion CAS Lyon 1'}
            </button>
            <button
              type="button"
              onclick={() => calendarStore.logoutLyon1()}
              title="Déconnexion"
              class="px-3.5 py-2.5 rounded-full bg-rose-500/12 text-rose-400 text-xs font-semibold flex items-center justify-center gap-1 active:scale-95"
            >
              <LogOut size={14} />
            </button>
          </div>
        </div>

        <!-- Apparence & Dégradé Agenda Professeur -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3.5 shadow-sm">
          <span class="text-xs font-bold uppercase tracking-wider text-text-muted block">Apparence</span>
          <div class="grid grid-cols-2 gap-2">
            <button
              type="button"
              onclick={() => calendarStore.setTheme('light')}
              class="py-2.5 rounded-2xl text-xs font-bold transition-all active:scale-95 {calendarStore.preferences.theme === 'light'
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'bg-surface-elevated text-text-muted'}"
            >
              Porcelain Light
            </button>
            <button
              type="button"
              onclick={() => calendarStore.setTheme('dark')}
              class="py-2.5 rounded-2xl text-xs font-bold transition-all active:scale-95 {calendarStore.preferences.theme === 'dark'
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'bg-surface-elevated text-text-muted'}"
            >
              Obsidian Dark
            </button>
          </div>

          <div class="pt-2 border-t border-border space-y-2">
            <span class="text-[11px] font-semibold text-text-muted block">
              Dégradé de l’agenda professeur
            </span>
            <div class="flex flex-wrap gap-2">
              {#each Object.entries(TEACHER_GRADIENTS) as [gid, preset]}
                {@const isSelected = calendarStore.preferences.teacherGradient === gid}
                <button
                  type="button"
                  onclick={() => calendarStore.setTeacherGradient(gid as TeacherGradientId)}
                  class="px-3 py-1.5 rounded-full text-[11px] font-bold inline-flex items-center gap-1.5 transition-all active:scale-95 {isSelected
                    ? 'bg-primary text-primary-fg shadow-sm'
                    : 'bg-surface-elevated text-text-muted border border-border'}"
                >
                  <span
                    class="w-3.5 h-3.5 rounded-full shrink-0 border border-white/40"
                    style="background: {preset.preview};"
                  ></span>
                  <span>{preset.name}</span>
                </button>
              {/each}
            </div>
          </div>
        </div>

        <!-- Couleurs des matières -->
        {#if uniqueSubjects.length > 0}
          <div class="rounded-[24px] bg-surface border border-border p-4 space-y-2.5 shadow-sm">
            <span class="text-xs font-bold uppercase tracking-wider text-text-muted block">Couleurs des matières</span>
            <div class="space-y-2">
              {#each uniqueSubjects as subject}
                {@const theme = getEventTheme(subject, calendarStore.preferences.colors[subject])}
                <div class="space-y-2">
                  <button
                    type="button"
                    onclick={() => (selectedSubjectForColor = selectedSubjectForColor === subject ? null : subject)}
                    class="w-full flex items-center justify-between py-1 text-left"
                  >
                    <span class="text-xs font-semibold truncate pr-3">{subject}</span>
                    <span
                      class="w-6 h-6 rounded-full shrink-0 border-2 border-white/20 shadow-sm"
                      style="background-color: {theme.accent};"
                    ></span>
                  </button>
                  {#if selectedSubjectForColor === subject}
                    <div class="flex flex-wrap gap-2 pb-1">
                      {#each MODERN_PALETTES as hex}
                        <button
                          type="button"
                          onclick={() => {
                            calendarStore.setSubjectColor(subject, hex);
                            selectedSubjectForColor = null;
                          }}
                          class="w-6 h-6 rounded-full flex items-center justify-center active:scale-90 transition-transform"
                          style="background-color: {hex};"
                          aria-label="Choisir couleur {hex}"
                        >
                          {#if theme.accent.toLowerCase() === hex.toLowerCase()}
                            <Check size={12} class="text-white" />
                          {/if}
                        </button>
                      {/each}
                    </div>
                  {/if}
                </div>
              {/each}
            </div>
          </div>
        {/if}

        <!-- Mise à jour en ligne (déclenchée uniquement sur demande, sans perte de session) -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-2.5 shadow-sm">
          <div class="flex items-center justify-between gap-2">
            <div class="min-w-0">
              <div class="text-xs font-bold">Version {APP_VERSION} · Édition Pro</div>
              <div class="text-[11px] text-text-muted mt-0.5 leading-relaxed">
                {#if updateResult}
                  {updateResult.message}
                {:else}
                  Mise à jour automatique en ligne (session Lyon 1 conservée)
                {/if}
              </div>
            </div>
            {#if updateResult?.status === 'apk-available' && updateResult.downloadUrl}
              <a
                href={updateResult.downloadUrl}
                target="_blank"
                rel="noreferrer"
                class="px-3.5 py-2 rounded-full bg-primary text-primary-fg text-xs font-bold inline-flex items-center gap-1.5 shrink-0"
              >
                <Download size={13} />
                <span>Installer</span>
              </a>
            {:else}
              <button
                type="button"
                onclick={checkForUpdate}
                disabled={isCheckingUpdate}
                class="px-3.5 py-2 rounded-full bg-surface-elevated border border-border text-xs font-semibold active:scale-95 disabled:opacity-50 shrink-0"
              >
                {isCheckingUpdate ? 'Recherche…' : 'Rechercher une mise à jour'}
              </button>
            {/if}
          </div>
        </div>
      </div>
    {/if}
  </div>

  <!-- ================= FLOATING "AUJOURD'HUI" PILL (THUMB ZONE) ================= -->
  {#if !isAtToday && (view === 'day' || view === 'week')}
    <button
      type="button"
      onclick={resetToday}
      class="fixed bottom-[82px] left-1/2 -translate-x-1/2 px-4 py-1.5 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center gap-1.5 shadow-xl active:scale-95 transition-all z-30"
    >
      <span>↩</span>
      <span>Aujourd’hui</span>
    </button>
  {/if}

  <!-- ================= FLOATING PRO PILL DOCK ================= -->
  <nav
    aria-label="Navigation principale"
    style="background-color: var(--dock);"
    class="fixed bottom-3 left-4 right-4 sm:left-1/2 sm:-translate-x-1/2 sm:w-[360px] h-14 rounded-full px-2.5 flex items-center justify-between shadow-2xl backdrop-blur-xl border border-white/10 z-30 pb-safe"
  >
    <button
      type="button"
      onclick={() => {
        triggerHaptic();
        view = 'day';
      }}
      class="flex items-center gap-1.5 px-3.5 py-2 rounded-full transition-all active:scale-95 {view === 'day'
        ? 'bg-white text-black font-bold shadow-sm'
        : 'text-zinc-400 hover:text-white'}"
    >
      <Calendar size={17} />
      {#if view === 'day'}<span class="text-xs">Jour</span>{/if}
    </button>

    <button
      type="button"
      onclick={() => {
        triggerHaptic();
        view = 'week';
      }}
      class="flex items-center gap-1.5 px-3.5 py-2 rounded-full transition-all active:scale-95 {view === 'week'
        ? 'bg-white text-black font-bold shadow-sm'
        : 'text-zinc-400 hover:text-white'}"
    >
      <Columns3 size={17} />
      {#if view === 'week'}<span class="text-xs">Semaine</span>{/if}
    </button>

    <button
      type="button"
      onclick={() => {
        triggerHaptic();
        view = 'agenda';
      }}
      class="flex items-center gap-1.5 px-3.5 py-2 rounded-full transition-all active:scale-95 {view === 'agenda'
        ? 'bg-white text-black font-bold shadow-sm'
        : 'text-zinc-400 hover:text-white'}"
    >
      <List size={17} />
      {#if view === 'agenda'}<span class="text-xs">Agenda</span>{/if}
    </button>

    <button
      type="button"
      onclick={() => {
        triggerHaptic();
        view = 'settings';
      }}
      class="flex items-center gap-1.5 px-3.5 py-2 rounded-full transition-all active:scale-95 {view === 'settings'
        ? 'bg-white text-black font-bold shadow-sm'
        : 'text-zinc-400 hover:text-white'}"
    >
      <Settings size={17} />
      {#if view === 'settings'}<span class="text-xs">Options</span>{/if}
    </button>
  </nav>

  <!-- ================= BOTTOM SHEETS & FULL-SCREEN TEACHER WEEK VIEW ================= -->
  {#if calendarStore.selectedEvent}
    <EventBottomSheet
      event={calendarStore.selectedEvent}
      onClose={() => (calendarStore.selectedEvent = null)}
      onOpenTeacherSchedule={openTeacherWeekView}
    />
  {/if}

  {#if showAddSheet}
    <AddEventSheet
      initialDate={currentDate}
      onClose={() => (showAddSheet = false)}
    />
  {/if}

  {#if activeTeacherView}
    <TeacherWeekView
      teacherName={activeTeacherView}
      initialDate={currentDate}
      onBack={() => closeTeacherWeekView(false)}
      onRequestLogin={() => {
        closeTeacherWeekView(false);
        showLoginModal = true;
      }}
    />
  {/if}
</div>
