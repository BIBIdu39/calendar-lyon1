<script lang="ts">
  import {
    calendarStore,
    TYPE_STYLES,
    getEventTheme,
    MODERN_PALETTES,
    TEACHER_GRADIENTS
  } from '#lib/store.svelte.ts';
  import { notesStore } from '#lib/notes/notesStore.svelte.ts';
  import { mailStore } from '#lib/mail/mailStore.svelte.ts';
  import { nativeBridge } from '#lib/native-bridge.ts';
  import { registerBackHandler, dispatchNativeBack } from '#lib/back-handler.ts';
  import type { CourseEvent, CourseType, HomeworkItem, TeacherGradientId } from '#lib/types.ts';
  import { checkGithubUpdate, type UpdateCheckResult } from '#lib/updater.ts';
  import OnboardingPortal from '#lib/components/OnboardingPortal.svelte';
  import NotesTab from '#lib/components/NotesTab.svelte';
  import MailTab from '#lib/components/MailTab.svelte';
  import AddHomeworkSheet from '#lib/components/AddHomeworkSheet.svelte';
  import EventBottomSheet from '#lib/components/EventBottomSheet.svelte';
  import TeacherWeekView from '#lib/components/TeacherWeekView.svelte';
  import PullToRefresh from '#lib/components/PullToRefresh.svelte';
  import {
    ChevronLeft,
    ChevronRight,
    ChevronDown,
    ChevronUp,
    Calendar,
    GraduationCap,
    Mail,
    Settings,
    Plus,
    MapPin,
    User,
    X,
    ShieldCheck,
    LogOut,
    Download,
    Check,
    AlertCircle,
    AlertTriangle,
    Sparkles,
    Info,
    ClipboardList,
    Trash2,
    Clock,
    CheckCircle2,
    Circle,
    Bell,
    Vibrate,
    Loader2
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

  const MAIN_TABS = ['agenda', 'notes', 'mail', 'settings'] as const;
  type MainTabKey = (typeof MAIN_TABS)[number];

  let currentDate = $state(getEffectiveToday());
  let initialSnapDone = false;
  let mainTab = $state<MainTabKey>('agenda');
  let activeTabIndex = $derived(MAIN_TABS.indexOf(mainTab));
  let agendaView = $state<'day' | 'week' | 'homework'>('day');
  let secondaryTabsMounted = $state(false);

  $effect(() => {
    if (
      !secondaryTabsMounted &&
      (calendarStore.secondaryHydrated || mainTab === 'notes' || mainTab === 'mail')
    ) {
      secondaryTabsMounted = true;
    }
  });

  // Bottom dock swipe & sliding pill states
  let dockEl = $state<HTMLElement | null>(null);
  let dockDragging = $state(false);
  let dockDragOffsetPx = $state(0);
  let dockTouchStartX = 0;
  let dockTouchStartY = 0;
  let dockDidDrag = false;
  let dockSlotWidth = $state(84);

  let pageDragOffsetPx = $derived.by(() => {
    if (!dockDragging || dockSlotWidth <= 0) return 0;
    const progress = dockDragOffsetPx / dockSlotWidth;
    const vw = typeof window !== 'undefined' ? window.innerWidth : 390;
    return -progress * vw * 0.42;
  });

  function selectMainTab(tab: MainTabKey) {
    if (mainTab !== tab) {
      triggerHaptic();
      mainTab = tab;
    }
  }

  function handleDockTouchStart(e: TouchEvent) {
    if (e.touches.length !== 1) return;
    dockTouchStartX = e.touches[0].clientX;
    dockTouchStartY = e.touches[0].clientY;
    dockDidDrag = false;
    dockDragging = false;
    dockDragOffsetPx = 0;
    if (dockEl) {
      dockSlotWidth = Math.max(48, (dockEl.clientWidth - 12) / 4);
    }
  }

  function handleDockTouchMove(e: TouchEvent) {
    if (e.touches.length !== 1) return;
    const dx = e.touches[0].clientX - dockTouchStartX;
    const dy = e.touches[0].clientY - dockTouchStartY;

    if (!dockDragging) {
      if (Math.abs(dx) > 8 && Math.abs(dx) > Math.abs(dy)) {
        dockDragging = true;
        dockDidDrag = true;
      } else {
        return;
      }
    }

    const slotW = dockSlotWidth;
    let clamped = Math.max(-slotW, Math.min(slotW, dx));
    // Soft rubber-band at edges
    if ((activeTabIndex === 0 && clamped < 0) || (activeTabIndex === MAIN_TABS.length - 1 && clamped > 0)) {
      clamped = clamped * 0.25;
    }
    dockDragOffsetPx = clamped;
  }

  function handleDockTouchEnd() {
    if (!dockDragging) return;
    const threshold = dockSlotWidth * 0.28;
    if (dockDragOffsetPx > threshold && activeTabIndex < MAIN_TABS.length - 1) {
      selectMainTab(MAIN_TABS[activeTabIndex + 1]);
    } else if (dockDragOffsetPx < -threshold && activeTabIndex > 0) {
      selectMainTab(MAIN_TABS[activeTabIndex - 1]);
    }
    dockDragging = false;
    dockDragOffsetPx = 0;
  }
  let selectedFilter = $state<CourseType | 'ALL'>('ALL');
  let showAddSheet = $state(false);
  let showLoginModal = $state(false);
  let openNotesSettingsSignal = $state(0);
  let confirmLogoutAll = $state(false);
  let activeTeacherView = $state<string | null>(null);
  let selectedSubjectForColor = $state<string | null>(null);
  let showSubjectColors = $state(false);
  let testNotifFeedback = $state<string | null>(null);
  let currentTime = $state(new Date());

  let isCheckingUpdate = $state(false);
  let updateResult = $state<UpdateCheckResult | null>(null);
  let isDownloadingUpdate = $state(false);
  let downloadProgress = $state(0);
  let updateInstallFeedback = $state<string | null>(null);

  let touchStartX = 0;
  let touchStartY = 0;
  let weekSwipeStartX = 0;
  let weekSwipeStartY = 0;

  function openTeacherWeekView(teacherName: string) {
    triggerHaptic('medium');
    calendarStore.selectedEvent = null;
    activeTeacherView = teacherName;
  }

  function closeTeacherWeekView() {
    if (!activeTeacherView) return;
    activeTeacherView = null;
  }

  onMount(() => {
    const interval = setInterval(() => {
      currentTime = new Date();
    }, 60000);

    // Check GitHub APK update on Android only (silently, throttled 24h)
    if (nativeBridge.isAndroid()) {
      checkGithubUpdate(calendarStore.appVersion, false).then((res) => {
        if (res.status === 'apk-available') {
          updateResult = res;
        }
      });
    }

    // Root back handler (lowest priority: only fires when no modal/sub-view consumed Back)
    const unregisterRootBack = registerBackHandler(10, () => {
      if (mainTab !== 'agenda') {
        mainTab = 'agenda';
        return true;
      }
      return false;
    });

    return () => {
      clearInterval(interval);
      unregisterRootBack();
    };
  });

  function triggerHaptic(kind: 'light' | 'medium' | 'selection' = 'light') {
    if (!notesStore.hapticsEnabled) return;
    nativeBridge.haptic(kind);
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

  let academicWeekNumber = $derived(getAcademicWeek(currentDate));

  let eventsByDayKey = $derived.by(() => {
    const map = new Map<string, CourseEvent[]>();
    for (const ev of calendarStore.events) {
      const key = format(new Date(ev.start), 'yyyy-MM-dd');
      let list = map.get(key);
      if (!list) {
        list = [];
        map.set(key, list);
      }
      list.push(ev);
    }
    for (const list of map.values()) {
      list.sort((a, b) => new Date(a.start).getTime() - new Date(b.start).getTime());
    }
    return map;
  });

  let examDayKeys = $derived.by(() => {
    const set = new Set<string>();
    for (const ev of calendarStore.events) {
      if (ev.type === 'EXAM') set.add(format(new Date(ev.start), 'yyyy-MM-dd'));
    }
    return set;
  });

  function isDayDisplayed(day: Date): boolean {
    const dow = day.getDay(); // 0 = Sunday, 6 = Saturday
    if (dow === 0) return false;
    if (dow === 6) {
      return (eventsByDayKey.get(format(day, 'yyyy-MM-dd'))?.length ?? 0) > 0;
    }
    return true;
  }

  function snapToDisplayedDay(date: Date, direction: 1 | -1 = 1): Date {
    let candidate = date;
    for (let i = 0; i < 7; i++) {
      if (isDayDisplayed(candidate)) return candidate;
      candidate = addDays(candidate, direction);
    }
    return date;
  }

  let weekDays = $derived.by(() => {
    const monday = startOfWeek(currentDate, { weekStartsOn: 1 });
    const sat = addDays(monday, 5);
    const hasSatEvents = (eventsByDayKey.get(format(sat, 'yyyy-MM-dd'))?.length ?? 0) > 0;
    const count = hasSatEvents ? 6 : 5;
    return Array.from({ length: count }).map((_, i) => addDays(monday, i));
  });

  let rouletteAnchorMonday = $state(startOfWeek(getEffectiveToday(), { weekStartsOn: 1 }));

  let rouletteDays = $derived.by(() => {
    const baseMonday = rouletteAnchorMonday;
    const days: { date: Date; key: string; isWeekStart: boolean; weekNum: number }[] = [];
    for (let w = -6; w <= 14; w++) {
      const mon = addDays(baseMonday, w * 7);
      const sat = addDays(mon, 5);
      const hasSat = (eventsByDayKey.get(format(sat, 'yyyy-MM-dd'))?.length ?? 0) > 0;
      const count = hasSat ? 6 : 5;
      const wNum = getAcademicWeek(mon);
      for (let d = 0; d < count; d++) {
        const dt = addDays(mon, d);
        days.push({
          date: dt,
          key: format(dt, 'yyyy-MM-dd'),
          isWeekStart: d === 0,
          weekNum: wNum
        });
      }
    }
    return days;
  });

  $effect(() => {
    if (calendarStore.hydrated && !initialSnapDone) {
      initialSnapDone = true;
      const snapped = snapToDisplayedDay(currentDate, 1);
      if (!isSameDay(snapped, currentDate)) {
        currentDate = snapped;
      }
      rouletteAnchorMonday = startOfWeek(snapped, { weekStartsOn: 1 });
    }
  });

  let rouletteContainer = $state<HTMLDivElement | null>(null);
  let rouletteIndicatorX = $state(0);
  let rouletteIndicatorLiftY = $state(0);
  let rouletteIndicatorScaleX = $state(1);
  let rouletteIndicatorScaleY = $state(1);
  let rouletteDetached = $state(false);
  let rouletteReady = $state(false);
  let rouletteVisualActiveKey = $state(format(getEffectiveToday(), 'yyyy-MM-dd'));

  let rouletteLockedX = 0;
  let rouletteIsUserScrolling = false;
  let rouletteProgrammaticScroll = false;
  let rouletteScrollSettleTimer: ReturnType<typeof setTimeout> | null = null;
  let rouletteProgrammaticTimer: ReturnType<typeof setTimeout> | null = null;
  let rouletteLastMounted = false;

  function findRoulettePill(dayKey: string): HTMLElement | null {
    if (!rouletteContainer) return null;
    return rouletteContainer.querySelector(`[data-day-key="${dayKey}"]`) as HTMLElement | null;
  }

  function centerRouletteOnKey(dayKey: string, animate: boolean) {
    if (!rouletteContainer) return;
    const el = findRoulettePill(dayKey);
    if (!el) return;

    const targetLeft = el.offsetLeft;
    const targetScrollLeft = Math.max(
      0,
      targetLeft + el.offsetWidth / 2 - rouletteContainer.clientWidth / 2
    );

    if (rouletteProgrammaticTimer) {
      clearTimeout(rouletteProgrammaticTimer);
      rouletteProgrammaticTimer = null;
    }

    if (!animate || !rouletteReady) {
      rouletteProgrammaticScroll = true;
      rouletteContainer.scrollLeft = targetScrollLeft;
      rouletteLockedX = targetLeft;
      rouletteIndicatorX = targetLeft;
      rouletteIndicatorLiftY = 0;
      rouletteIndicatorScaleX = 1;
      rouletteIndicatorScaleY = 1;
      rouletteDetached = false;
      rouletteVisualActiveKey = dayKey;
      rouletteReady = true;
      rouletteProgrammaticTimer = setTimeout(() => {
        rouletteProgrammaticScroll = false;
      }, 60);
      return;
    }

    // Detach animation: lift off the previous day, glide to the new day, then lock onto it
    rouletteProgrammaticScroll = true;
    rouletteDetached = true;
    rouletteIndicatorLiftY = -4;
    rouletteIndicatorScaleX = 1.09;
    rouletteIndicatorScaleY = 1.05;
    rouletteVisualActiveKey = dayKey;

    requestAnimationFrame(() => {
      rouletteIndicatorX = targetLeft;
      rouletteContainer?.scrollTo({ left: targetScrollLeft, behavior: 'smooth' });
    });

    rouletteProgrammaticTimer = setTimeout(() => {
      rouletteLockedX = targetLeft;
      rouletteIndicatorX = targetLeft;
      rouletteIndicatorLiftY = 0;
      rouletteIndicatorScaleX = 1;
      rouletteIndicatorScaleY = 1;
      rouletteDetached = false;
      rouletteProgrammaticScroll = false;
    }, 260);
  }

  function findNearestRoulettePill(): { el: HTMLElement; key: string; dist: number } | null {
    if (!rouletteContainer) return null;
    const centerInContent = rouletteContainer.scrollLeft + rouletteContainer.clientWidth / 2;
    const pills = rouletteContainer.querySelectorAll<HTMLElement>('[data-day-key]');
    let bestEl: HTMLElement | null = null;
    let bestKey = '';
    let bestDist = Infinity;

    for (const pill of pills) {
      const pillCenter = pill.offsetLeft + pill.offsetWidth / 2;
      const dist = Math.abs(pillCenter - centerInContent);
      if (dist < bestDist) {
        bestDist = dist;
        bestEl = pill;
        bestKey = pill.dataset.dayKey || '';
      }
    }
    return bestEl && bestKey ? { el: bestEl, key: bestKey, dist: bestDist } : null;
  }

  function handleRouletteTouchStart(e: TouchEvent) {
    e.stopPropagation();
    rouletteIsUserScrolling = true;
    rouletteProgrammaticScroll = false;
    if (rouletteProgrammaticTimer) {
      clearTimeout(rouletteProgrammaticTimer);
      rouletteProgrammaticTimer = null;
    }
  }

  function handleRouletteTouchEnd(e: TouchEvent) {
    e.stopPropagation();
    scheduleRouletteSettle(110);
  }

  function scheduleRouletteSettle(delayMs = 110) {
    if (rouletteScrollSettleTimer) clearTimeout(rouletteScrollSettleTimer);
    rouletteScrollSettleTimer = setTimeout(() => {
      rouletteIsUserScrolling = false;
      if (!rouletteContainer || rouletteProgrammaticScroll) return;
      const nearest = findNearestRoulettePill();
      if (!nearest) return;

      const matched = rouletteDays.find((d) => d.key === nearest.key);
      if (matched && !isSameDay(matched.date, currentDate)) {
        currentDate = matched.date;
      }

      const targetLeft = nearest.el.offsetLeft;
      const targetScrollLeft = Math.max(
        0,
        targetLeft + nearest.el.offsetWidth / 2 - rouletteContainer.clientWidth / 2
      );

      // Snap precisely into center and lock the black square onto the chosen day
      if (Math.abs(rouletteContainer.scrollLeft - targetScrollLeft) > 1.5) {
        rouletteProgrammaticScroll = true;
        rouletteContainer.scrollTo({ left: targetScrollLeft, behavior: 'smooth' });
        rouletteProgrammaticTimer = setTimeout(() => {
          rouletteProgrammaticScroll = false;
        }, 200);
      }

      rouletteLockedX = targetLeft;
      rouletteIndicatorX = targetLeft;
      rouletteIndicatorLiftY = 0;
      rouletteIndicatorScaleX = 1;
      rouletteIndicatorScaleY = 1;
      rouletteDetached = false;
      rouletteVisualActiveKey = nearest.key;

      // Quietly re-anchor window if near the edges after settling
      const idx = rouletteDays.findIndex((d) => d.key === nearest.key);
      if (idx !== -1 && (idx < 10 || idx > rouletteDays.length - 10)) {
        rouletteAnchorMonday = startOfWeek(currentDate, { weekStartsOn: 1 });
        requestAnimationFrame(() => centerRouletteOnKey(nearest.key, false));
      }
    }, delayMs);
  }

  function handleRouletteScroll() {
    if (!rouletteContainer || rouletteProgrammaticScroll) return;

    const centerSlotX = rouletteContainer.scrollLeft + rouletteContainer.clientWidth / 2 - 30;
    const distFromLocked = centerSlotX - rouletteLockedX;

    if (Math.abs(distFromLocked) < 24) {
      // Phase 1: magnetic pull as the black square begins to unhook from the previous day
      rouletteDetached = true;
      rouletteIndicatorX = rouletteLockedX + distFromLocked * 0.45;
      rouletteIndicatorLiftY = -1.5;
      rouletteIndicatorScaleX = 1.05;
      rouletteIndicatorScaleY = 0.96;
    } else {
      // Phase 2: detached and gliding smoothly in the center slot while days roll underneath
      rouletteDetached = true;
      rouletteIndicatorX = centerSlotX;
      rouletteIndicatorLiftY = -4;
      rouletteIndicatorScaleX = 1.08;
      rouletteIndicatorScaleY = 1.05;
    }

    const nearest = findNearestRoulettePill();
    if (nearest && nearest.key !== rouletteVisualActiveKey) {
      rouletteVisualActiveKey = nearest.key;
      triggerHaptic('selection');
      const matched = rouletteDays.find((d) => d.key === nearest.key);
      if (matched && !isSameDay(matched.date, currentDate)) {
        currentDate = matched.date;
      }
    }

    scheduleRouletteSettle(120);
  }

  function selectRouletteDay(day: Date) {
    triggerHaptic();
    const key = format(day, 'yyyy-MM-dd');
    currentDate = day;
    centerRouletteOnKey(key, true);
  }

  $effect(() => {
    const displayDate = isDayDisplayed(currentDate) ? currentDate : snapToDisplayedDay(currentDate, 1);
    const activeKey = format(displayDate, 'yyyy-MM-dd');
    const isVisible = mainTab === 'agenda' && agendaView === 'day' && Boolean(rouletteContainer);
    if (!isVisible) {
      rouletteLastMounted = false;
      return;
    }
    if (rouletteIsUserScrolling) return;

    // Ensure activeKey is inside the rouletteDays window
    const inWindow = rouletteDays.some((d) => d.key === activeKey);
    if (!inWindow) {
      const nextAnchor = startOfWeek(displayDate, { weekStartsOn: 1 });
      if (!isSameDay(nextAnchor, rouletteAnchorMonday)) {
        rouletteAnchorMonday = nextAnchor;
      }
      return;
    }

    const shouldAnimate = rouletteLastMounted && rouletteReady && rouletteVisualActiveKey !== activeKey;
    rouletteLastMounted = true;
    requestAnimationFrame(() => {
      if (!rouletteIsUserScrolling) {
        centerRouletteOnKey(activeKey, shouldAnimate);
      }
    });
  });

  let todayReal = $derived(startOfDay(currentTime));
  let effectiveToday = $derived(snapToDisplayedDay(getEffectiveToday(), 1));

  let isAtToday = $derived.by(() => {
    if (agendaView === 'week') {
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
    return examDayKeys.has(format(day, 'yyyy-MM-dd'));
  }

  function getFilteredEventsForDay(day: Date): CourseEvent[] {
    const list = eventsByDayKey.get(format(day, 'yyyy-MM-dd')) || [];
    if (selectedFilter === 'ALL') return list;
    return list.filter((event) => event.type === selectedFilter);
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

  function compareHomeworks(a: HomeworkItem, b: HomeworkItem): number {
    const dateCmp = a.dueDate.localeCompare(b.dueDate);
    if (dateCmp !== 0) return dateCmp;
    const timeCmp = (a.dueTime || '99:99').localeCompare(b.dueTime || '99:99');
    if (timeCmp !== 0) return timeCmp;
    return a.createdAt - b.createdAt;
  }

  let pendingHomeworks = $derived.by(() =>
    (calendarStore.preferences.homeworks || [])
      .filter((hw) => !hw.done)
      .sort(compareHomeworks)
  );

  let completedHomeworks = $derived.by(() =>
    (calendarStore.preferences.homeworks || [])
      .filter((hw) => hw.done)
      .sort((a, b) => compareHomeworks(b, a))
  );

  function formatHomeworkDue(dueDateStr: string, dueTime?: string): { label: string; tone: 'overdue' | 'today' | 'tomorrow' | 'upcoming' } {
    const parts = dueDateStr.split('-').map((n) => parseInt(n, 10));
    const due = parts.length === 3 ? new Date(parts[0], parts[1] - 1, parts[2]) : new Date(dueDateStr);
    const timeSuffix = dueTime ? ` · ${dueTime}` : '';
    if (isNaN(due.getTime())) return { label: `${dueDateStr}${timeSuffix}`, tone: 'upcoming' };
    const dueStart = startOfDay(due);
    if (isBefore(dueStart, todayReal)) {
      return {
        label: `En retard · ${format(due, 'd MMM', { locale: fr })}${timeSuffix}`,
        tone: 'overdue'
      };
    }
    if (isSameDay(dueStart, todayReal)) {
      return { label: `Aujourd’hui${timeSuffix}`, tone: 'today' };
    }
    if (isSameDay(dueStart, addDays(todayReal, 1))) {
      return { label: `Demain${timeSuffix}`, tone: 'tomorrow' };
    }
    return {
      label: `${format(due, 'EEE d MMM', { locale: fr }).replace('.', '')}${timeSuffix}`,
      tone: 'upcoming'
    };
  }

  let profile = $derived(calendarStore.preferences.lyon1);

  let uniqueSubjects = $derived.by(() => {
    const names = new Set<string>();
    for (const ev of calendarStore.events) {
      if (!ev.isCustom && ev.title) names.add(ev.title);
    }
    return [...names].sort((a, b) => a.localeCompare(b));
  });

  let hasHeavyOverlaps = $derived.by(() =>
    calendarStore.events.some((e) => !e.isCustom && (e.totalCols || 1) >= 3)
  );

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
    const insetPx = totalCols >= 2 ? 1 : 2;

    const customColor = calendarStore.preferences.colors[event.title] || event.color;
    const theme = getEventTheme(event.title, customColor, event.type);

    return {
      style: `top:${topPx}px; height:${heightPx}px; width:calc(${widthPct}% - ${insetPx * 2}px); left:calc(${leftPct}% + ${insetPx}px); background-color:${theme.bgSolid}; box-shadow:0 2px 8px ${theme.bg};`,
      theme,
      isDense: totalCols >= 2
    };
  }

  function shiftDay(delta: 1 | -1) {
    const activeKey = format(currentDate, 'yyyy-MM-dd');
    const currentIdx = rouletteDays.findIndex(
      (item) => format(item.date, 'yyyy-MM-dd') === activeKey
    );
    if (currentIdx !== -1) {
      const nextIdx = currentIdx + delta;
      if (nextIdx >= 0 && nextIdx < rouletteDays.length) {
        currentDate = rouletteDays[nextIdx].date;
        return;
      }
    }
    let candidate = addDays(currentDate, delta);
    for (let i = 0; i < 7; i++) {
      if (isDayDisplayed(candidate)) {
        currentDate = candidate;
        return;
      }
      candidate = addDays(candidate, delta);
    }
    currentDate = addDays(currentDate, delta);
  }

  function shiftWeek(delta: number) {
    triggerHaptic();
    currentDate = snapToDisplayedDay(addDays(currentDate, delta * 7), delta >= 0 ? 1 : -1);
  }

  function resetToday() {
    triggerHaptic();
    currentDate = snapToDisplayedDay(getEffectiveToday(), 1);
  }

  const AGENDA_VIEWS: Array<'day' | 'week' | 'homework'> = ['day', 'week', 'homework'];

  function shiftAgendaSubTab(delta: 1 | -1) {
    const idx = AGENDA_VIEWS.indexOf(agendaView);
    const nextIdx = idx + delta;
    if (nextIdx >= 0 && nextIdx < AGENDA_VIEWS.length) {
      triggerHaptic();
      agendaView = AGENDA_VIEWS[nextIdx];
    }
  }

  function handleSubTabTouchStart(e: TouchEvent) {
    touchStartX = e.changedTouches[0].clientX;
    touchStartY = e.changedTouches[0].clientY;
  }

  function handleSubTabTouchEnd(e: TouchEvent) {
    if (mainTab !== 'agenda') return;
    const dx = e.changedTouches[0].clientX - touchStartX;
    const dy = e.changedTouches[0].clientY - touchStartY;
    if (Math.abs(dx) > 55 && Math.abs(dx) > Math.abs(dy) * 1.4) {
      shiftAgendaSubTab(dx < 0 ? 1 : -1);
    }
  }

  function handleWeekHeaderTouchStart(e: TouchEvent) {
    e.stopPropagation();
    weekSwipeStartX = e.changedTouches[0].clientX;
    weekSwipeStartY = e.changedTouches[0].clientY;
  }

  function handleWeekHeaderTouchEnd(e: TouchEvent) {
    e.stopPropagation();
    if (mainTab !== 'agenda' || agendaView !== 'week') return;
    const dx = e.changedTouches[0].clientX - weekSwipeStartX;
    const dy = e.changedTouches[0].clientY - weekSwipeStartY;
    if (Math.abs(dx) > 40 && Math.abs(dx) > Math.abs(dy) * 1.3) {
      shiftWeek(dx < 0 ? 1 : -1);
    }
  }

  function handleKeydown(e: KeyboardEvent) {
    if (e.target instanceof HTMLInputElement || e.target instanceof HTMLTextAreaElement) return;
    if (mainTab === 'agenda') {
      if (e.key === 'ArrowLeft') {
        if (agendaView === 'day') shiftDay(-1);
        else if (agendaView === 'week') shiftWeek(-1);
      } else if (e.key === 'ArrowRight') {
        if (agendaView === 'day') shiftDay(1);
        else if (agendaView === 'week') shiftWeek(1);
      } else if (e.key.toLowerCase() === 't') {
        resetToday();
      }
    }
    if (e.key === 'Escape') {
      dispatchNativeBack();
    }
  }

  async function checkForUpdateManual() {
    triggerHaptic();
    isCheckingUpdate = true;
    updateInstallFeedback = null;
    updateResult = await checkGithubUpdate(calendarStore.appVersion, true);
    isCheckingUpdate = false;
  }

  async function installAvailableUpdate() {
    if (!updateResult?.downloadUrl || isDownloadingUpdate) return;
    triggerHaptic('medium');
    isDownloadingUpdate = true;
    downloadProgress = 0;
    updateInstallFeedback = null;
    try {
      const res = await nativeBridge.downloadAndInstallApk(updateResult.downloadUrl, (pct) => {
        downloadProgress = pct;
      });
      if (res.status === 'needs_permission' && res.message) {
        updateInstallFeedback = res.message;
      } else if (res.status === 'installing') {
        updateInstallFeedback = 'Programme d’installation Android ouvert.';
      } else if (!res.ok && res.error) {
        updateInstallFeedback = res.error;
      }
    } catch (e: any) {
      updateInstallFeedback = e?.message || 'Erreur lors du téléchargement de la mise à jour.';
    } finally {
      isDownloadingUpdate = false;
    }
  }

  function formatSyncForTab(tab: MainTabKey): string {
    const ms =
      tab === 'notes'
        ? notesStore.lastSyncMs
        : tab === 'mail'
          ? mailStore.lastSyncMs
          : calendarStore.lastSyncMs;
    if (!ms || ms <= 0) {
      return calendarStore.preferences.lastSync ? `Sync ${calendarStore.preferences.lastSync}` : 'Cache local';
    }
    const d = new Date(ms);
    return `Sync ${d.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' })}`;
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

{#if (calendarStore.hydrated && !calendarStore.preferences.lyon1?.connected) || showLoginModal}
  <OnboardingPortal
    closable={calendarStore.preferences.lyon1?.connected}
    onDone={() => (showLoginModal = false)}
  />
{/if}

<div
  role="region"
  aria-label="Douapp"
  class="flex flex-col h-full w-full max-w-4xl mx-auto bg-background text-text overflow-hidden relative"
>
  <!-- ================= SLIDING 4-TAB MAIN VIEWPORT ================= -->
  <div class="flex-1 overflow-hidden relative">
    <div
      class="flex h-full w-[400%] will-change-transform"
      style="
        transform: translate3d(calc(-{activeTabIndex * 25}% + {pageDragOffsetPx}px), 0, 0);
        transition: {dockDragging ? 'none' : 'transform 340ms cubic-bezier(0.25, 1, 0.5, 1)'};
      "
    >
      <!-- ========== PANE 0: AGENDA ========== -->
      <section class="w-1/4 h-full flex flex-col overflow-hidden relative" style="transform: translateZ(0);">
        <header class="px-5 pt-3.5 pb-2.5 flex items-center justify-between shrink-0 gap-3 z-20">
          <button
            type="button"
            onclick={resetToday}
            class="text-left min-w-0 active:opacity-75 transition-opacity"
          >
            <div class="flex items-center gap-2">
              <h1 class="text-lg font-bold tracking-tight capitalize truncate">
                {monthLabel}
              </h1>
              <span class="text-[11px] font-semibold px-2.5 py-0.5 rounded-full bg-surface-elevated border border-border text-text-muted tabular-nums shrink-0">
                S{academicWeekNumber}
              </span>
            </div>
            <div class="text-[11px] text-text-muted truncate mt-0.5 flex items-center gap-1.5">
              <span>Douapp</span>
              <span>· {calendarStore.preferences.lyon1?.group || weekRangeLabel}</span>
              {#if calendarStore.autoSyncing || calendarStore.loading}
                <span
                  class="inline-flex items-center gap-1 shrink-0"
                  aria-label="Actualisation du calendrier en cours"
                >
                  <span>·</span>
                  <Loader2 size={11} class="animate-spin text-text-muted" />
                </span>
              {:else}
                <span>· {formatSyncForTab('agenda')}</span>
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
              title="Ajouter un devoir"
              class="w-9 h-9 rounded-full bg-primary text-primary-fg flex items-center justify-center shadow-sm active:scale-95 transition-transform"
            >
              <Plus size={18} strokeWidth={2.5} />
            </button>
          </div>
        </header>

        <!-- ADE Feed Expired (401/404 semester transition) -->
        {#if calendarStore.adeExpired}
          <div class="mx-5 mb-2 p-3 rounded-2xl bg-amber-500/12 border border-amber-500/30 text-xs flex items-center justify-between gap-2 shrink-0">
            <div class="flex items-center gap-2 min-w-0">
              <AlertTriangle size={15} class="text-amber-500 shrink-0" />
              <span class="truncate">Lien ADE expiré (changement de semestre ?).</span>
            </div>
            <button
              type="button"
              onclick={() => (showLoginModal = true)}
              class="px-3 py-1.5 rounded-full bg-primary text-primary-fg text-[11px] font-bold shrink-0"
            >
              Rafraîchir en 1 clic
            </button>
          </div>
        {/if}

        <!-- Non-blocking Error Banner -->
        {#if calendarStore.error}
          <div class="mx-5 mb-2 px-3.5 py-2.5 rounded-2xl bg-rose-500/12 border border-rose-500/30 text-rose-500 text-xs flex items-center justify-between gap-2 shrink-0">
            <div class="flex items-center gap-2 min-w-0">
              <AlertCircle size={14} class="shrink-0" />
              <span class="truncate">{calendarStore.error}</span>
            </div>
            <button type="button" onclick={() => (calendarStore.error = null)} class="p-1 shrink-0">
              <X size={13} />
            </button>
          </div>
        {/if}

        <!-- Sub-view Switcher inside Agenda: Jour · Semaine · Devoirs -->
      <div class="px-5 pb-2.5 shrink-0">
        <div class="p-1 rounded-full bg-surface border border-border grid grid-cols-3 gap-1">
          <button
            type="button"
            onclick={() => {
              triggerHaptic();
              agendaView = 'day';
            }}
            class="py-1.5 rounded-full text-xs font-bold transition-all {agendaView === 'day'
              ? 'bg-primary text-primary-fg shadow-sm'
              : 'text-text-muted'}"
          >
            Jour
          </button>
          <button
            type="button"
            onclick={() => {
              triggerHaptic();
              agendaView = 'week';
            }}
            class="py-1.5 rounded-full text-xs font-bold transition-all {agendaView === 'week'
              ? 'bg-primary text-primary-fg shadow-sm'
              : 'text-text-muted'}"
          >
            Semaine
          </button>
          <button
            type="button"
            onclick={() => {
              triggerHaptic();
              agendaView = 'homework';
            }}
            class="py-1.5 rounded-full text-xs font-bold transition-all inline-flex items-center justify-center gap-1.5 {agendaView === 'homework'
              ? 'bg-primary text-primary-fg shadow-sm'
              : 'text-text-muted'}"
          >
            <span>Devoirs</span>
            {#if pendingHomeworks.length > 0}
              <span
                class="text-[10px] font-extrabold px-1.5 py-0.2 rounded-full tabular-nums {agendaView === 'homework'
                  ? 'bg-primary-fg/20 text-primary-fg'
                  : 'bg-surface-elevated text-text'}"
              >
                {pendingHomeworks.length}
              </span>
            {/if}
          </button>
        </div>
      </div>

      {#if hasHeavyOverlaps && calendarStore.adeCandidates.length > 1}
        <div class="mx-5 mb-2 px-3 py-1.5 rounded-2xl bg-surface-elevated border border-border text-[11px] flex items-center justify-between gap-2 shrink-0">
          <span class="text-text-muted truncate">Plusieurs cours en même temps ?</span>
          <button
            type="button"
            onclick={() => {
              triggerHaptic();
              mainTab = 'settings';
            }}
            class="font-bold text-primary shrink-0"
          >
            Choisir mon sous-groupe
          </button>
        </div>
      {/if}

      {#if agendaView === 'day'}
        <!-- Wheel / Roulette Day Picker (selected day always centered, detaching primary square) -->
        <div class="relative shrink-0 pb-2 select-none">
          <div
            class="pointer-events-none absolute inset-y-0 left-0 w-9 z-30"
            style="background: linear-gradient(to right, var(--background), transparent);"
          ></div>
          <div
            class="pointer-events-none absolute inset-y-0 right-0 w-9 z-30"
            style="background: linear-gradient(to left, var(--background), transparent);"
          ></div>

          <div
            role="region"
            aria-label="Sélecteur de jour"
            bind:this={rouletteContainer}
            onscroll={handleRouletteScroll}
            ontouchstart={handleRouletteTouchStart}
            ontouchend={handleRouletteTouchEnd}
            style="padding-left: calc(50% - 30px); padding-right: calc(50% - 30px);"
            class="relative flex items-center gap-2 overflow-x-auto no-scrollbar snap-x snap-mandatory py-1.5"
          >
            <!-- Animated detaching active indicator square -->
            {#if rouletteReady}
              <div
                aria-hidden="true"
                class="pointer-events-none absolute top-1.5 left-0 w-[60px] h-[68px] rounded-2xl bg-primary z-10 {rouletteDetached
                  ? 'roulette-indicator-detached shadow-xl'
                  : 'roulette-indicator shadow-md'}"
                style="transform: translate3d({rouletteIndicatorX}px, {rouletteIndicatorLiftY}px, 0) scale({rouletteIndicatorScaleX}, {rouletteIndicatorScaleY});"
              ></div>
            {/if}

            {#each rouletteDays as item, idx (item.key)}
              {@const day = item.date}
              {@const dayKey = item.key}
              {@const active = dayKey === rouletteVisualActiveKey}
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
                onclick={() => selectRouletteDay(day)}
                class="relative w-[60px] h-[68px] shrink-0 snap-center rounded-2xl flex flex-col items-center justify-center"
              >
                <span
                  aria-hidden="true"
                  class="absolute inset-0 rounded-2xl bg-surface border border-border z-0 transition-opacity duration-200 {active
                    ? 'opacity-0'
                    : 'opacity-100'}"
                ></span>
                <span
                  class="relative z-20 flex flex-col items-center justify-center transition-all duration-150 {active
                    ? 'text-primary-fg scale-[1.03]'
                    : 'text-text-muted opacity-80'}"
                >
                  <span class="text-[10px] font-semibold uppercase tracking-wide opacity-80">
                    {format(day, 'EEE', { locale: fr }).replace('.', '')}
                  </span>
                  <span class="text-sm font-bold tabular-nums mt-0.5">
                    {format(day, 'd')}
                  </span>
                  <span
                    class="w-1.5 h-1.5 rounded-full mt-1"
                    style="background-color: {showExamDot ? '#f43f5e' : 'transparent'};"
                  ></span>
                </span>
              </button>
            {/each}
          </div>
        </div>

        <!-- Area below days in Jour: horizontal swipe switches sub-tabs (Jour ↔ Semaine ↔ Devoirs) -->
        <div
          role="region"
          aria-label="Cours du jour"
          class="flex-1 flex flex-col overflow-hidden"
          ontouchstart={handleSubTabTouchStart}
          ontouchend={handleSubTabTouchEnd}
        >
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

        {#if daySummary}
          <div class="px-5 pb-2 flex items-center justify-between text-[11px] text-text-muted shrink-0">
            <span>{daySummary.count} cours · {daySummary.duration}</span>
            <span>Fin à <strong class="text-text">{daySummary.lastEnd}</strong></span>
          </div>
        {/if}

        <PullToRefresh
          refreshing={calendarStore.loading}
          onRefresh={() => calendarStore.syncEvents(true)}
          class="px-5 pt-1 pb-28 space-y-2.5"
        >
          {#if !calendarStore.hasAdeSource && calendarStore.events.length === 0}
            <div class="rounded-[24px] bg-surface border border-border p-7 text-center space-y-3 mt-4">
              <Calendar size={24} class="mx-auto text-text-faint" />
              <div class="text-sm font-bold">Emploi du temps ADE non configuré</div>
              <p class="text-xs text-text-muted leading-relaxed">
                Connecte ton compte CAS Lyon 1 ou colle ton lien iCal ADE pour afficher tes cours.
              </p>
              {#if !calendarStore.hasAdeSource && calendarStore.lastAdeDiagnostic}
                <p class="text-[10px] font-mono text-amber-500">
                  Diagnostic ADE : {calendarStore.lastAdeDiagnostic}
                </p>
              {/if}
              <button
                type="button"
                onclick={() => (showLoginModal = true)}
                class="px-4 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 transition-transform"
              >
                Configurer mon emploi du temps
              </button>
            </div>
          {:else if dayEvents.length === 0}
            <div class="rounded-[24px] bg-surface border border-border p-8 text-center space-y-2 mt-4">
              <Sparkles size={22} class="mx-auto text-text-faint" />
              <div class="text-sm font-bold">Aucun cours ce jour</div>
              <p class="text-xs text-text-muted">
                Profite de ta journée libre ou appuie sur <strong>+</strong> pour ajouter un devoir.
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
                    {#if ev.group}
                      <span class="text-[10px] font-semibold px-2 py-0.5 rounded-full bg-surface-elevated text-text-muted">
                        {ev.group}
                      </span>
                    {/if}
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
        </PullToRefresh>
        </div>

      {:else if agendaView === 'week'}
        <div class="flex-1 flex flex-col overflow-hidden pb-20">
          <!-- Week bar + displayed days header: horizontal swipe switches weeks -->
          <div
            role="region"
            aria-label="Sélecteur de semaine"
            class="shrink-0"
            ontouchstart={handleWeekHeaderTouchStart}
            ontouchend={handleWeekHeaderTouchEnd}
          >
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
                    agendaView = 'day';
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
          </div>

          <!-- Area below days in Semaine: horizontal swipe switches sub-tabs (Jour ↔ Semaine ↔ Devoirs) -->
          <div
            role="region"
            aria-label="Grille hebdomadaire"
            class="flex-1 flex flex-col overflow-hidden"
            ontouchstart={handleSubTabTouchStart}
            ontouchend={handleSubTabTouchEnd}
          >
          <PullToRefresh
            refreshing={calendarStore.loading}
            onRefresh={() => calendarStore.syncEvents(true)}
            class="pr-2 pb-8"
          >
            <div class="flex relative py-2">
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
                        class="absolute text-left rounded-xl overflow-hidden text-white active:scale-95 transition-transform {layout.isDense
                          ? 'p-1'
                          : 'p-1.5'}"
                      >
                        <div class="{layout.isDense ? 'text-[8.5px] leading-tight' : 'text-[9.5px] sm:text-[11px] leading-tight'} font-bold line-clamp-2 text-white">
                          {ev.title}
                        </div>
                        {#if !layout.isDense}
                          <div class="text-[8.5px] sm:text-[10px] font-medium truncate mt-0.5 text-white/85">
                            {ev.location}
                          </div>
                        {/if}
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
          </PullToRefresh>
          </div>
        </div>

      {:else}
        <!-- ================= DEVOIRS VIEW (swipe anywhere switches sub-tabs) ================= -->
        <div
          role="region"
          aria-label="Liste des devoirs"
          class="flex-1 flex flex-col overflow-hidden"
          ontouchstart={handleSubTabTouchStart}
          ontouchend={handleSubTabTouchEnd}
        >
        <PullToRefresh
          refreshing={calendarStore.loading}
          onRefresh={() => calendarStore.syncEvents(true)}
          class="px-5 pt-1 pb-28 space-y-4"
        >
          {#if pendingHomeworks.length === 0 && completedHomeworks.length === 0}
            <div class="rounded-[24px] bg-surface border border-border p-8 text-center space-y-3 mt-4">
              <ClipboardList size={26} class="mx-auto text-text-faint" />
              <div class="text-sm font-bold">Aucun devoir enregistré</div>
              <p class="text-xs text-text-muted leading-relaxed">
                Appuie sur <strong>+</strong> en haut ou ci-dessous pour noter tes devoirs, TP à rendre et révisions.
              </p>
              <button
                type="button"
                onclick={() => {
                  triggerHaptic();
                  showAddSheet = true;
                }}
                class="px-4 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold inline-flex items-center gap-1.5 active:scale-95 transition-transform shadow-sm"
              >
                <Plus size={14} strokeWidth={2.5} />
                <span>Ajouter un devoir</span>
              </button>
            </div>
          {:else}
            {#if pendingHomeworks.length > 0}
              <div class="space-y-2.5">
                <div class="flex items-center justify-between px-1">
                  <span class="text-xs font-bold uppercase tracking-wider text-text-muted">
                    À faire
                  </span>
                  <span class="text-[11px] font-semibold text-text-muted tabular-nums">
                    {pendingHomeworks.length} devoir{pendingHomeworks.length > 1 ? 's' : ''}
                  </span>
                </div>

                {#each pendingHomeworks as hw (hw.id)}
                  {@const dueInfo = formatHomeworkDue(hw.dueDate, hw.dueTime)}
                  {@const subjTheme = hw.subject
                    ? getEventTheme(hw.subject, calendarStore.preferences.colors[hw.subject])
                    : null}
                  <div class="rounded-[22px] bg-surface border border-border p-3.5 shadow-sm flex items-start gap-3">
                    <button
                      type="button"
                      onclick={() => {
                        triggerHaptic();
                        calendarStore.toggleHomework(hw.id);
                      }}
                      aria-label="Marquer comme terminé"
                      class="mt-0.5 text-text-muted hover:text-emerald-500 active:scale-90 transition-all shrink-0"
                    >
                      <Circle size={20} />
                    </button>

                    <div class="min-w-0 flex-1 space-y-1.5">
                      <div class="flex items-center flex-wrap gap-1.5">
                        <span
                          class="text-[10px] font-bold px-2 py-0.5 rounded-full inline-flex items-center gap-1 capitalize {dueInfo.tone === 'overdue'
                            ? 'bg-rose-500/15 text-rose-500'
                            : dueInfo.tone === 'today'
                              ? 'bg-amber-500/15 text-amber-500'
                              : dueInfo.tone === 'tomorrow'
                                ? 'bg-indigo-500/15 text-indigo-500 dark:text-indigo-400'
                                : 'bg-surface-elevated text-text-muted'}"
                        >
                          <Clock size={10} />
                          <span>{dueInfo.label}</span>
                        </span>
                        {#if hw.subject && subjTheme}
                          <span
                            class="text-[10px] font-bold px-2 py-0.5 rounded-full truncate max-w-[160px]"
                            style="background-color: {subjTheme.badgeBg}; color: {subjTheme.badgeText};"
                          >
                            {hw.subject}
                          </span>
                        {/if}
                      </div>

                      <div class="text-sm font-bold leading-snug break-words">{hw.title}</div>

                      {#if hw.notes}
                        <p class="text-xs text-text-muted leading-relaxed whitespace-pre-wrap break-words">
                          {hw.notes}
                        </p>
                      {/if}
                    </div>

                    <button
                      type="button"
                      onclick={() => {
                        triggerHaptic();
                        calendarStore.deleteHomework(hw.id);
                      }}
                      aria-label="Supprimer ce devoir"
                      class="p-1.5 rounded-full text-text-faint hover:text-rose-500 active:scale-90 transition-all shrink-0"
                    >
                      <Trash2 size={14} />
                    </button>
                  </div>
                {/each}
              </div>
            {:else}
              <div class="rounded-[22px] bg-surface border border-border p-5 text-center space-y-1.5">
                <Sparkles size={18} class="mx-auto text-emerald-500" />
                <div class="text-xs font-bold">Tous tes devoirs sont terminés !</div>
              </div>
            {/if}

            {#if completedHomeworks.length > 0}
              <div class="space-y-2 pt-1">
                <div class="flex items-center justify-between px-1">
                  <span class="text-xs font-bold uppercase tracking-wider text-text-muted">
                    Terminés ({completedHomeworks.length})
                  </span>
                  <button
                    type="button"
                    onclick={() => {
                      triggerHaptic();
                      calendarStore.clearCompletedHomeworks();
                    }}
                    class="text-[11px] font-semibold text-text-muted hover:text-rose-500 underline"
                  >
                    Effacer terminés
                  </button>
                </div>

                {#each completedHomeworks as hw (hw.id)}
                  <div class="rounded-2xl bg-surface border border-border p-3 flex items-center gap-3 opacity-60">
                    <button
                      type="button"
                      onclick={() => {
                        triggerHaptic();
                        calendarStore.toggleHomework(hw.id);
                      }}
                      aria-label="Marquer comme à faire"
                      class="text-emerald-500 active:scale-90 transition-all shrink-0"
                    >
                      <CheckCircle2 size={19} />
                    </button>

                    <div class="min-w-0 flex-1">
                      <div class="text-xs font-bold line-through truncate">{hw.title}</div>
                      {#if hw.subject}
                        <div class="text-[10px] text-text-muted truncate">{hw.subject}</div>
                      {/if}
                    </div>

                    <button
                      type="button"
                      onclick={() => {
                        triggerHaptic();
                        calendarStore.deleteHomework(hw.id);
                      }}
                      aria-label="Supprimer ce devoir"
                      class="p-1.5 rounded-full text-text-faint hover:text-rose-500 active:scale-90 transition-all shrink-0"
                    >
                      <Trash2 size={13} />
                    </button>
                  </div>
                {/each}
              </div>
            {/if}
          {/if}
        </PullToRefresh>
        </div>
      {/if}
      </section>

      <!-- ========== PANE 1: NOTES ========== -->
      <section class="w-1/4 h-full flex flex-col overflow-hidden relative" style="transform: translateZ(0);">
        <header class="px-5 pt-3.5 pb-2.5 flex items-center justify-between shrink-0 gap-3 z-20">
          <div class="text-left min-w-0">
            <h1 class="text-lg font-bold tracking-tight truncate">Notes</h1>
            <div class="text-[11px] text-text-muted truncate mt-0.5 flex items-center gap-1.5">
              <span>Douapp</span>
              <span>· {formatSyncForTab('notes')}</span>
            </div>
          </div>
        </header>
        {#if secondaryTabsMounted}
          <NotesTab
            onRequestReconfigure={() => (showLoginModal = true)}
            openSettingsSignal={openNotesSettingsSignal}
          />
        {/if}
      </section>

      <!-- ========== PANE 2: MAILS ========== -->
      <section class="w-1/4 h-full flex flex-col overflow-hidden relative" style="transform: translateZ(0);">
        {#if secondaryTabsMounted}
          <MailTab isActive={mainTab === 'mail'} />
        {/if}
      </section>

      <!-- ========== PANE 3: OPTIONS ========== -->
      <section class="w-1/4 h-full flex flex-col overflow-hidden relative" style="transform: translateZ(0);">
        <header class="px-5 pt-3.5 pb-2.5 flex items-center justify-between shrink-0 gap-3 z-20">
          <div class="text-left min-w-0">
            <h1 class="text-lg font-bold tracking-tight truncate">Options</h1>
            <div class="text-[11px] text-text-muted truncate mt-0.5 flex items-center gap-1.5">
              <span>Douapp</span>
              <span>· v{calendarStore.appVersion}</span>
            </div>
          </div>
        </header>
      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pt-1 pb-40 space-y-4">
        <!-- Flux ADE & Tomuss -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3 shadow-sm">
          <div class="flex items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <ShieldCheck size={16} class="text-emerald-500" />
              <span class="text-xs font-bold uppercase tracking-wider text-text-muted">Agenda & Notes</span>
            </div>
            <span class="text-[10px] font-bold px-2.5 py-0.5 rounded-full bg-surface-elevated text-text-muted">
              {profile?.authMode === 'cas_disposable'
                ? 'CAS jetable'
                : profile?.authMode === 'manual'
                  ? 'Liens manuels'
                  : 'Non configuré'}
            </span>
          </div>

          <div class="p-3 rounded-2xl bg-surface-elevated border border-border text-xs space-y-1">
            <div class="flex items-center justify-between">
              <span class="text-text-muted">Emploi du temps ADE</span>
              <span class="font-bold {calendarStore.hasAdeSource ? 'text-emerald-500' : 'text-amber-500'}">
                {calendarStore.hasAdeSource ? `Actif · ${calendarStore.events.length} cours` : 'Non configuré'}
              </span>
            </div>
            {#if (!calendarStore.hasAdeSource || calendarStore.events.length === 0) && calendarStore.lastAdeDiagnostic}
              <div class="flex items-center justify-between gap-2 text-[10px]">
                <span class="text-text-muted">Diagnostic ADE</span>
                <span class="font-mono text-amber-500">{calendarStore.lastAdeDiagnostic}</span>
              </div>
            {/if}
            <div class="flex items-center justify-between">
              <span class="text-text-muted">Notes Tomuss</span>
              <span class="font-bold {notesStore.hasTomussSource ? 'text-emerald-500' : 'text-text-faint'}">
                {notesStore.hasTomussSource ? 'Actif' : 'Non configuré'}
              </span>
            </div>
            <div class="flex items-center justify-between">
              <span class="text-text-muted">Stockage des jetons</span>
              <span class="font-bold">
                {nativeBridge.isAndroid() ? 'Android Keystore' : 'Stockage local (appareil)'}
              </span>
            </div>
          </div>

          <div class="flex gap-2">
            <button
              type="button"
              onclick={() => {
                triggerHaptic();
                showLoginModal = true;
              }}
              class="flex-1 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 transition-transform"
            >
              Reconfigurer ADE / Tomuss
            </button>
            <button
              type="button"
              onclick={() => {
                triggerHaptic();
                mainTab = 'notes';
                openNotesSettingsSignal += 1;
              }}
              class="px-3.5 py-2.5 rounded-full bg-surface-elevated border border-border text-xs font-bold active:scale-95 transition-transform"
            >
              Réglages Notes
            </button>
          </div>

          {#if calendarStore.adeCandidates.length > 0}
            <div class="space-y-1.5">
              <div class="text-[11px] font-semibold text-text-muted">Groupe ADE détecté</div>
              <div class="flex flex-wrap gap-1.5">
                {#each calendarStore.adeCandidates as cand}
                  {@const isSelected = cand.resourceId === calendarStore.adeSelectedResourceId}
                  <button
                    type="button"
                    disabled={calendarStore.loading}
                    onclick={() => calendarStore.selectAdeCandidate(cand)}
                    class="px-3 py-1 rounded-full text-xs font-bold inline-flex items-center gap-1.5 transition-all active:scale-95 disabled:opacity-60 {isSelected
                      ? 'bg-primary text-primary-fg'
                      : 'bg-surface-elevated text-text-muted border border-border'}"
                  >
                    <span>{cand.name}</span>
                    <span class="opacity-75 font-normal">· {cand.eventsCount} cours</span>
                    {#if cand.isAlternance}
                      <span class="px-1.5 py-0.2 rounded-full text-[9px] bg-amber-500/20 text-amber-500">
                        Alt.
                      </span>
                    {/if}
                  </button>
                {/each}
              </div>
            </div>
          {:else if profile?.detectedGroups && profile.detectedGroups.length > 0}
            <div class="space-y-1.5">
              <div class="text-[11px] font-semibold text-text-muted">Groupe détecté</div>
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
        </div>

        <!-- Messagerie indépendante -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3 shadow-sm">
          <div class="flex items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <Mail size={16} class="text-text-muted" />
              <span class="text-xs font-bold uppercase tracking-wider text-text-muted">Messagerie IMAP</span>
            </div>
            <span class="text-[10px] font-bold px-2.5 py-0.5 rounded-full {mailStore.configured
              ? 'bg-emerald-500/15 text-emerald-500'
              : 'bg-surface-elevated text-text-muted'}">
              {mailStore.configured ? 'Connectée' : 'Désactivée'}
            </span>
          </div>

          {#if mailStore.configured}
            <div class="text-xs text-text-muted">
              Compte <span class="font-mono text-text">{mailStore.username}</span> sur {mailStore.host}:{mailStore.port}.
            </div>
            <button
              type="button"
              onclick={() => mailStore.disconnect()}
              class="w-full py-2.5 rounded-full bg-rose-500/12 text-rose-500 text-xs font-bold active:scale-95"
            >
              Déconnecter la messagerie uniquement
            </button>
          {:else}
            <button
              type="button"
              onclick={() => (mainTab = 'mail')}
              class="w-full py-2.5 rounded-full bg-surface-elevated border border-border text-xs font-bold active:scale-95"
            >
              Configurer les mails dans l’onglet Mail
            </button>
          {/if}
        </div>

        <!-- Apparence -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3.5 shadow-sm">
          <span class="text-xs font-bold uppercase tracking-wider text-text-muted block">Apparence</span>
          <div class="grid grid-cols-2 gap-2">
            <button
              type="button"
              onclick={() => {
                triggerHaptic('selection');
                calendarStore.setTheme('light');
              }}
              class="py-2.5 rounded-2xl text-xs font-bold transition-all active:scale-95 {calendarStore.preferences.theme === 'light'
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'bg-surface-elevated text-text-muted'}"
            >
              Porcelain Light
            </button>
            <button
              type="button"
              onclick={() => {
                triggerHaptic('selection');
                calendarStore.setTheme('dark');
              }}
              class="py-2.5 rounded-2xl text-xs font-bold transition-all active:scale-95 {calendarStore.preferences.theme === 'dark'
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'bg-surface-elevated text-text-muted'}"
            >
              Obsidian Dark
            </button>
          </div>

          <div class="pt-2 border-t border-border space-y-2">
            <span class="text-[11px] font-semibold text-text-muted block">
              Dégradé vue enseignant
            </span>
            <div class="flex flex-wrap gap-2">
              {#each Object.entries(TEACHER_GRADIENTS) as [gid, preset]}
                {@const isSelected = calendarStore.preferences.teacherGradient === gid}
                <button
                  type="button"
                  onclick={() => {
                    triggerHaptic('selection');
                    calendarStore.setTeacherGradient(gid as TeacherGradientId);
                  }}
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

        <!-- Notifications & retours haptiques -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3.5 shadow-sm">
          <div class="flex items-center justify-between gap-2">
            <div class="flex items-center gap-2">
              <Bell size={16} class="text-text-muted" />
              <span class="text-xs font-bold uppercase tracking-wider text-text-muted">
                {nativeBridge.isAndroid() ? 'Notifications & Sync' : 'Notifications & Haptiques'}
              </span>
            </div>
            {#if calendarStore.notificationsGranted}
              <span class="text-[10px] font-bold px-2.5 py-0.5 rounded-full bg-emerald-500/15 text-emerald-500">
                Autorisées
              </span>
            {:else if nativeBridge.isAndroid()}
              <button
                type="button"
                onclick={() => {
                  triggerHaptic();
                  nativeBridge.requestNotificationPermission();
                }}
                class="text-[10px] font-bold px-2.5 py-1 rounded-full bg-amber-500/15 text-amber-600 dark:text-amber-400 active:scale-95"
              >
                Autoriser
              </button>
            {/if}
          </div>

          {#if nativeBridge.isAndroid()}
            <div class="space-y-1.5">
              <div class="text-[11px] font-semibold text-text-muted">
                Fréquence de synchronisation (Agenda, Notes & Mails)
              </div>
              <div class="grid grid-cols-4 gap-1.5">
                {#each [15, 30, 45, 60] as mins}
                  <button
                    type="button"
                    onclick={() => {
                      triggerHaptic('selection');
                      calendarStore.updateSyncSettings(mins, calendarStore.quietHoursEnabled);
                    }}
                    class="py-2 rounded-2xl text-xs font-bold transition-all active:scale-95 {calendarStore.syncIntervalMinutes === mins
                      ? 'bg-primary text-primary-fg shadow-sm'
                      : 'bg-surface-elevated text-text-muted border border-border'}"
                  >
                    {mins === 60 ? '1h' : `${mins} min`}
                  </button>
                {/each}
              </div>
            </div>

            <div class="flex items-center justify-between gap-3 pt-1 border-t border-border-subtle">
              <div class="min-w-0">
                <div class="text-xs font-semibold">Pause nuit (22h–07h)</div>
                <div class="text-[10.5px] text-text-muted">
                  Met en pause la sync en arrière-plan la nuit
                </div>
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={calendarStore.quietHoursEnabled}
                aria-label="Activer la pause nuit"
                onclick={() => {
                  triggerHaptic('selection');
                  calendarStore.updateSyncSettings(
                    calendarStore.syncIntervalMinutes,
                    !calendarStore.quietHoursEnabled
                  );
                }}
                class="w-11 h-6 rounded-full transition-colors relative shrink-0 {calendarStore.quietHoursEnabled
                  ? 'bg-primary'
                  : 'bg-surface-elevated border border-border'}"
              >
                <span
                  class="block w-4 h-4 rounded-full transition-transform absolute top-1 left-1 {calendarStore.quietHoursEnabled
                    ? 'translate-x-5 bg-primary-fg'
                    : 'translate-x-0 bg-text-muted'}"
                ></span>
              </button>
            </div>
          {/if}

          <div class="flex items-center justify-between gap-3 pt-1 border-t border-border-subtle">
            <div class="flex items-center gap-2 min-w-0">
              <Vibrate size={15} class="text-text-muted shrink-0" />
              <div class="min-w-0">
                <div class="text-xs font-semibold">Retours haptiques</div>
                <div class="text-[10.5px] text-text-muted">
                  Vibrations subtiles aux interactions
                </div>
              </div>
            </div>
            <button
              type="button"
              role="switch"
              aria-checked={notesStore.hapticsEnabled}
              aria-label="Activer les retours haptiques"
              onclick={() => {
                const next = !notesStore.hapticsEnabled;
                notesStore.setHapticsEnabled(next);
                if (next) nativeBridge.haptic('medium');
              }}
              class="w-11 h-6 rounded-full transition-colors relative shrink-0 {notesStore.hapticsEnabled
                ? 'bg-primary'
                : 'bg-surface-elevated border border-border'}"
            >
              <span
                class="block w-4 h-4 rounded-full transition-transform absolute top-1 left-1 {notesStore.hapticsEnabled
                  ? 'translate-x-5 bg-primary-fg'
                  : 'translate-x-0 bg-text-muted'}"
              ></span>
            </button>
          </div>

          <div class="pt-1 border-t border-border-subtle space-y-1.5">
            <button
              type="button"
              onclick={async () => {
                triggerHaptic();
                testNotifFeedback = null;
                const res = await calendarStore.sendTestNotification();
                testNotifFeedback = res.ok
                  ? 'Notification de test envoyée !'
                  : res.error || 'Permission notifications requise.';
              }}
              class="w-full py-2.5 rounded-full bg-surface-elevated border border-border text-xs font-bold active:scale-95 transition-transform"
            >
              Tester une notification
            </button>
            {#if testNotifFeedback}
              <div class="text-[11px] text-center font-medium text-text-muted">
                {testNotifFeedback}
              </div>
            {/if}
          </div>
        </div>

        <!-- Couleurs des matières (repliable) -->
        {#if uniqueSubjects.length > 0}
          <div class="rounded-[24px] bg-surface border border-border p-4 shadow-sm">
            <button
              type="button"
              onclick={() => {
                triggerHaptic('selection');
                showSubjectColors = !showSubjectColors;
              }}
              aria-expanded={showSubjectColors}
              class="w-full flex items-center justify-between gap-2 text-left"
            >
              <div class="flex items-center gap-2 min-w-0">
                <span class="text-xs font-bold uppercase tracking-wider text-text-muted">
                  Couleurs des matières
                </span>
                <span class="text-[10px] font-bold px-2 py-0.5 rounded-full bg-surface-elevated text-text-muted tabular-nums">
                  {uniqueSubjects.length}
                </span>
              </div>
              <span class="w-7 h-7 rounded-full bg-surface-elevated flex items-center justify-center text-text-muted shrink-0">
                {#if showSubjectColors}
                  <ChevronUp size={15} />
                {:else}
                  <ChevronDown size={15} />
                {/if}
              </span>
            </button>

            {#if showSubjectColors}
              <div class="space-y-2 mt-3 pt-2.5 border-t border-border-subtle">
                {#each uniqueSubjects as subject}
                  {@const theme = getEventTheme(subject, calendarStore.preferences.colors[subject])}
                  <div class="space-y-2">
                    <button
                      type="button"
                      onclick={() => {
                        triggerHaptic();
                        selectedSubjectForColor = selectedSubjectForColor === subject ? null : subject;
                      }}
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
                              triggerHaptic('selection');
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
            {/if}
          </div>
        {/if}

        <!-- Mises à jour GitHub Releases (Android) / Astuce installation iPhone PWA (Web) -->
        {#if nativeBridge.isAndroid()}
          <div class="rounded-[24px] bg-surface border border-border p-4 space-y-3 shadow-sm">
            <div class="flex items-center justify-between gap-2">
              <div class="min-w-0">
                <div class="flex items-center gap-2">
                  <span class="text-xs font-bold">Douapp v{calendarStore.appVersion}</span>
                  {#if updateResult?.status === 'up-to-date'}
                    <span class="text-[10px] font-bold px-2 py-0.5 rounded-full bg-emerald-500/15 text-emerald-500">
                      À jour
                    </span>
                  {:else if updateResult?.status === 'apk-available'}
                    <span class="text-[10px] font-bold px-2 py-0.5 rounded-full bg-emerald-500/15 text-emerald-500">
                      v{updateResult.latestVersion} disponible
                    </span>
                  {/if}
                </div>
                <div class="text-[11px] mt-0.5 leading-relaxed {updateResult?.status === 'error'
                  ? 'text-rose-500'
                  : 'text-text-muted'}">
                  {updateResult?.message || 'Vérification automatique des nouvelles versions.'}
                </div>
              </div>

              {#if updateResult?.status !== 'apk-available'}
                <button
                  type="button"
                  onclick={checkForUpdateManual}
                  disabled={isCheckingUpdate}
                  class="px-3.5 py-2 rounded-full bg-surface-elevated border border-border text-xs font-semibold active:scale-95 disabled:opacity-50 shrink-0"
                >
                  {isCheckingUpdate ? 'Recherche…' : 'Vérifier'}
                </button>
              {/if}
            </div>

            {#if updateResult?.status === 'apk-available' && updateResult.downloadUrl}
              <div class="space-y-2">
                <button
                  type="button"
                  onclick={installAvailableUpdate}
                  disabled={isDownloadingUpdate}
                  class="w-full py-3 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center justify-center gap-2 active:scale-[0.98] transition-transform shadow-sm disabled:opacity-75"
                >
                  <Download size={14} />
                  {#if isDownloadingUpdate}
                    <span>Téléchargement… {downloadProgress > 0 ? `${downloadProgress}%` : ''}</span>
                  {:else}
                    <span>Télécharger et installer v{updateResult.latestVersion}</span>
                  {/if}
                </button>

                {#if isDownloadingUpdate}
                  <div class="w-full h-1.5 rounded-full bg-surface-elevated overflow-hidden">
                    <div
                      class="h-full rounded-full bg-primary transition-all duration-150"
                      style="width: {Math.max(6, downloadProgress)}%;"
                    ></div>
                  </div>
                {/if}

                {#if updateInstallFeedback}
                  <div class="text-[11px] text-text-muted text-center leading-snug">
                    {updateInstallFeedback}
                  </div>
                {/if}
              </div>
            {/if}

            <div class="flex items-center justify-between gap-2 pt-1 border-t border-border-subtle">
              <button
                type="button"
                onclick={() => {
                  triggerHaptic();
                  nativeBridge.openExternalReleaseUrl(
                    updateResult?.releasesUrl || 'https://github.com/BIBIdu39/calendar-lyon1/releases'
                  );
                }}
                class="text-[11px] font-semibold text-text-muted underline hover:text-text"
              >
                Voir les versions sur GitHub
              </button>
              {#if updateResult?.status === 'apk-available'}
                <button
                  type="button"
                  onclick={checkForUpdateManual}
                  disabled={isCheckingUpdate || isDownloadingUpdate}
                  class="text-[11px] font-semibold text-text-muted underline disabled:opacity-50"
                >
                  Re-vérifier
                </button>
              {/if}
            </div>
          </div>
        {:else}
          <div class="rounded-[24px] bg-surface border border-border p-4 space-y-2 shadow-sm">
            <div class="flex items-center justify-between gap-2">
              <span class="text-xs font-bold">Douapp Web / iPhone v{calendarStore.appVersion}</span>
              <span class="text-[10px] font-bold px-2 py-0.5 rounded-full bg-emerald-500/15 text-emerald-500">
                Toujours à jour
              </span>
            </div>
            <p class="text-[11px] text-text-muted leading-relaxed">
              Sur iPhone (Safari), appuie sur le bouton <strong>Partager</strong> puis <strong>« Sur l’écran d’accueil »</strong> pour installer Douapp en plein écran comme une application native.
            </p>
          </div>
        {/if}

        <!-- À propos & Mentions légales -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-2 shadow-sm">
          <div class="flex items-center gap-2">
            <Info size={15} class="text-text-muted" />
            <span class="text-xs font-bold uppercase tracking-wider text-text-muted">À propos</span>
          </div>
          <div class="text-[11px] text-text-muted space-y-1 leading-relaxed">
            <p>Application étudiante non officielle, non affiliée à l’Université Lyon 1.</p>
            <p>Open-source et respectueuse de ta vie privée : aucun mot de passe n'est stocké sur un serveur tiers.</p>
            <p>Seul l’emploi du temps officiel sur ADE fait foi.</p>
            <p class="pt-1 font-mono text-[10px] text-text-faint">
              {#if nativeBridge.isAndroid()}
                Licence MIT · Sync fond toutes les {calendarStore.syncIntervalMinutes} min{calendarStore.quietHoursEnabled ? ' (pause 22h–07h)' : ''}
              {:else}
                Licence MIT · Compatible iPhone (Safari PWA) & Web
              {/if}
            </p>
          </div>
        </div>

        <!-- Bouton Déconnexion / Tout effacer -->
        <div class="rounded-[24px] bg-surface border border-border p-4 space-y-2.5 shadow-sm">
          {#if !confirmLogoutAll}
            <button
              type="button"
              onclick={() => {
                triggerHaptic('medium');
                confirmLogoutAll = true;
              }}
              class="w-full py-3 rounded-full bg-rose-500/12 text-rose-500 text-xs font-bold flex items-center justify-center gap-2 active:scale-95"
            >
              <LogOut size={14} />
              <span>Déconnexion / Tout effacer</span>
            </button>
          {:else}
            <div class="text-xs text-text-muted text-center">
              {nativeBridge.isAndroid()
                ? 'Purger immédiatement Android Keystore, cookies WebView et caches locaux ?'
                : 'Effacer immédiatement toutes tes données locales sur cet appareil ?'}
            </div>
            <div class="flex gap-2">
              <button
                type="button"
                onclick={async () => {
                  triggerHaptic('medium');
                  confirmLogoutAll = false;
                  await calendarStore.logoutAll();
                }}
                class="flex-1 py-2.5 rounded-full bg-rose-500 text-white text-xs font-bold active:scale-95"
              >
                Confirmer la purge
              </button>
              <button
                type="button"
                onclick={() => {
                  triggerHaptic('selection');
                  confirmLogoutAll = false;
                }}
                class="px-4 py-2.5 rounded-full bg-surface-elevated text-text-muted text-xs font-semibold"
              >
                Annuler
              </button>
            </div>
          {/if}
        </div>

        <!-- Safe bottom spacer so the floating dock never overlaps the last card -->
        <div class="h-12 shrink-0" aria-hidden="true"></div>
      </div>
      </section>
    </div>
  </div>

  <!-- ================= FLOATING "AUJOURD'HUI" PILL ================= -->
  {#if mainTab === 'agenda' && !isAtToday && (agendaView === 'day' || agendaView === 'week')}
    <button
      type="button"
      onclick={resetToday}
      style="bottom: calc(82px + env(safe-area-inset-bottom, 0px));"
      class="fixed left-1/2 -translate-x-1/2 px-4 py-1.5 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center gap-1.5 shadow-xl active:scale-95 transition-all z-30"
    >
      <span>↩</span>
      <span>Aujourd’hui</span>
    </button>
  {/if}

  <!-- ================= FLOATING PRO PILL DOCK (SWIPE 1-BY-1 + SLIDING PILL) ================= -->
  <nav
    bind:this={dockEl}
    aria-label="Navigation principale"
    ontouchstart={handleDockTouchStart}
    ontouchmove={handleDockTouchMove}
    ontouchend={handleDockTouchEnd}
    ontouchcancel={handleDockTouchEnd}
    style="background-color: var(--dock); touch-action: pan-y; bottom: calc(12px + env(safe-area-inset-bottom, 0px));"
    class="fixed left-4 right-4 sm:left-1/2 sm:-translate-x-1/2 sm:w-[380px] h-14 rounded-full p-1.5 grid grid-cols-4 items-center shadow-2xl backdrop-blur-xl border border-white/10 z-30 select-none"
  >
    <!-- Single Smooth Sliding Active White Pill -->
    <div
      aria-hidden="true"
      class="pointer-events-none absolute top-1.5 bottom-1.5 left-1.5 rounded-full bg-white shadow-sm will-change-transform"
      style="
        width: calc((100% - 12px) / 4);
        transform: translate3d(calc({activeTabIndex * 100}% + {dockDragOffsetPx}px), 0, 0);
        transition: {dockDragging ? 'none' : 'transform 340ms cubic-bezier(0.32, 0.72, 0, 1)'};
      "
    ></div>

    <button
      type="button"
      onclick={() => {
        if (dockDidDrag) {
          dockDidDrag = false;
          return;
        }
        selectMainTab('agenda');
      }}
      class="relative z-10 h-full rounded-full flex items-center justify-center gap-1.5 transition-colors duration-200 {mainTab === 'agenda'
        ? 'text-black font-bold'
        : 'text-zinc-400 hover:text-white'}"
    >
      <Calendar size={17} />
      <span class="text-[11px] leading-none {mainTab === 'agenda' ? 'inline' : 'hidden sm:inline'}">Agenda</span>
    </button>

    <button
      type="button"
      onclick={() => {
        if (dockDidDrag) {
          dockDidDrag = false;
          return;
        }
        selectMainTab('notes');
      }}
      class="relative z-10 h-full rounded-full flex items-center justify-center gap-1.5 transition-colors duration-200 {mainTab === 'notes'
        ? 'text-black font-bold'
        : 'text-zinc-400 hover:text-white'}"
    >
      <GraduationCap size={17} />
      <span class="text-[11px] leading-none {mainTab === 'notes' ? 'inline' : 'hidden sm:inline'}">Notes</span>
    </button>

    <button
      type="button"
      onclick={() => {
        if (dockDidDrag) {
          dockDidDrag = false;
          return;
        }
        selectMainTab('mail');
      }}
      class="relative z-10 h-full rounded-full flex items-center justify-center gap-1.5 transition-colors duration-200 {mainTab === 'mail'
        ? 'text-black font-bold'
        : 'text-zinc-400 hover:text-white'}"
    >
      <Mail size={17} />
      {#if mailStore.unreadCount > 0 && mainTab !== 'mail'}
        <span class="w-2 h-2 rounded-full bg-blue-500 absolute top-2 right-5"></span>
      {/if}
      <span class="text-[11px] leading-none {mainTab === 'mail' ? 'inline' : 'hidden sm:inline'}">Mails</span>
    </button>

    <button
      type="button"
      onclick={() => {
        if (dockDidDrag) {
          dockDidDrag = false;
          return;
        }
        selectMainTab('settings');
      }}
      class="relative z-10 h-full rounded-full flex items-center justify-center gap-1.5 transition-colors duration-200 {mainTab === 'settings'
        ? 'text-black font-bold'
        : 'text-zinc-400 hover:text-white'}"
    >
      <Settings size={17} />
      <span class="text-[11px] leading-none {mainTab === 'settings' ? 'inline' : 'hidden sm:inline'}">Options</span>
    </button>
  </nav>

  <!-- ================= BOTTOM SHEETS & TEACHER VIEW ================= -->
  {#if calendarStore.selectedEvent}
    <EventBottomSheet
      event={calendarStore.selectedEvent}
      onClose={() => (calendarStore.selectedEvent = null)}
      onOpenTeacherSchedule={openTeacherWeekView}
    />
  {/if}

  {#if showAddSheet}
    <AddHomeworkSheet
      initialDate={currentDate}
      subjects={uniqueSubjects}
      onClose={() => (showAddSheet = false)}
    />
  {/if}

  {#if activeTeacherView}
    <TeacherWeekView
      teacherName={activeTeacherView}
      initialDate={currentDate}
      onBack={closeTeacherWeekView}
    />
  {/if}
</div>
