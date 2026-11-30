<script lang="ts">
  import type { Snippet } from 'svelte';
  import { Check, ArrowDown } from 'lucide-svelte';
  import { nativeBridge } from '#lib/native-bridge.ts';
  import { notesStore } from '#lib/notes/notesStore.svelte.ts';

  let {
    onRefresh,
    refreshing = false,
    disabled = false,
    class: className = '',
    children
  }: {
    onRefresh: () => Promise<void> | void;
    refreshing?: boolean;
    disabled?: boolean;
    class?: string;
    children: Snippet;
  } = $props();

  const THRESHOLD = 62;
  const MAX_PULL = 104;

  let scrollEl = $state<HTMLDivElement | null>(null);
  let pullY = $state(0);
  let isPulling = $state(false);
  let isLocalRefreshing = $state(false);
  let showDoneFlash = $state(false);

  let armed = false;
  let startX = 0;
  let startY = 0;
  let crossedThreshold = false;
  let doneTimer: ReturnType<typeof setTimeout> | null = null;

  let activeRefreshing = $derived(refreshing || isLocalRefreshing);
  let progress = $derived(Math.min(1, pullY / THRESHOLD));
  let isReadyToRelease = $derived(pullY >= THRESHOLD);

  let visibleOffset = $derived.by(() => {
    if (isPulling) return pullY;
    if (activeRefreshing) return 58;
    if (showDoneFlash) return 52;
    return 0;
  });

  function hapticTick() {
    if (!notesStore.hapticsEnabled) return;
    nativeBridge.haptic('selection');
  }

  $effect(() => {
    const el = scrollEl;
    if (!el) return;

    function onTouchStart(e: TouchEvent) {
      if (disabled || activeRefreshing || e.touches.length !== 1) {
        armed = false;
        return;
      }
      if ((el?.scrollTop ?? 0) <= 1) {
        armed = true;
        isPulling = false;
        crossedThreshold = false;
        startX = e.touches[0].clientX;
        startY = e.touches[0].clientY;
      } else {
        armed = false;
      }
    }

    function onTouchMove(e: TouchEvent) {
      if (!armed || disabled || activeRefreshing || e.touches.length !== 1) return;
      const dx = e.touches[0].clientX - startX;
      const dy = e.touches[0].clientY - startY;

      if (!isPulling) {
        // Horizontal gesture or upward scroll: yield immediately so tab/day swipes work cleanly
        if (Math.abs(dx) > 10 && Math.abs(dx) > Math.abs(dy)) {
          armed = false;
          return;
        }
        if (dy < -4) {
          armed = false;
          return;
        }
        if (dy > 8 && dy > Math.abs(dx) * 1.3 && (el?.scrollTop ?? 0) <= 1) {
          isPulling = true;
        } else {
          return;
        }
      }

      if (dy <= 0) {
        pullY = 0;
        isPulling = false;
        return;
      }

      if (e.cancelable) e.preventDefault();

      // Smooth rubber-band resistance
      const nextPull = Math.min(MAX_PULL, Math.pow(dy, 0.85) * 1.15);
      pullY = nextPull;

      if (nextPull >= THRESHOLD && !crossedThreshold) {
        crossedThreshold = true;
        hapticTick();
      } else if (nextPull < THRESHOLD && crossedThreshold) {
        crossedThreshold = false;
      }
    }

    async function onTouchEnd() {
      if (!armed && !isPulling) return;
      const shouldTrigger = isPulling && pullY >= THRESHOLD;
      armed = false;
      isPulling = false;

      if (shouldTrigger) {
        pullY = 0;
        isLocalRefreshing = true;
        showDoneFlash = false;
        if (doneTimer) clearTimeout(doneTimer);
        try {
          await onRefresh();
        } finally {
          isLocalRefreshing = false;
          showDoneFlash = true;
          if (notesStore.hapticsEnabled) nativeBridge.haptic('light');
          doneTimer = setTimeout(() => {
            showDoneFlash = false;
          }, 520);
        }
      } else {
        pullY = 0;
      }
    }

    el.addEventListener('touchstart', onTouchStart, { passive: true });
    el.addEventListener('touchmove', onTouchMove, { passive: false });
    el.addEventListener('touchend', onTouchEnd, { passive: true });
    el.addEventListener('touchcancel', onTouchEnd, { passive: true });

    return () => {
      el.removeEventListener('touchstart', onTouchStart);
      el.removeEventListener('touchmove', onTouchMove);
      el.removeEventListener('touchend', onTouchEnd);
      el.removeEventListener('touchcancel', onTouchEnd);
      if (doneTimer) clearTimeout(doneTimer);
    };
  });
</script>

<div class="relative flex-1 flex flex-col overflow-hidden">
  <!-- Stylish Floating Elastic Pull-to-Refresh Pill -->
  <div
    aria-hidden="true"
    class="pointer-events-none absolute top-0 left-1/2 z-30 flex items-center justify-center"
    style="
      transform: translate3d(-50%, {visibleOffset - 48}px, 0) scale({visibleOffset > 4 ? (isReadyToRelease || activeRefreshing ? 1.04 : 0.86 + progress * 0.14) : 0.7});
      opacity: {visibleOffset > 4 ? Math.min(1, visibleOffset / 34) : 0};
      transition: {isPulling ? 'opacity 80ms ease' : 'transform 340ms cubic-bezier(0.34, 1.56, 0.64, 1), opacity 220ms ease'};
    "
  >
    <div
      class="px-3.5 py-2 rounded-full bg-surface border shadow-xl backdrop-blur-md flex items-center gap-2 text-[11.5px] font-bold tracking-tight transition-colors duration-200 {showDoneFlash
        ? 'border-emerald-500/40 text-emerald-500'
        : isReadyToRelease || activeRefreshing
          ? 'border-primary/25 text-text'
          : 'border-border text-text-muted'}"
    >
      {#if showDoneFlash}
        <span class="w-5 h-5 rounded-full bg-emerald-500/15 text-emerald-500 flex items-center justify-center">
          <Check size={12} strokeWidth={3} />
        </span>
        <span>À jour</span>
      {:else if activeRefreshing}
        <span class="relative w-5 h-5 flex items-center justify-center">
          <svg class="w-5 h-5 animate-spin text-primary" viewBox="0 0 24 24" fill="none">
            <circle cx="12" cy="12" r="9" stroke="currentColor" stroke-opacity="0.18" stroke-width="2.6" />
            <path d="M21 12a9 9 0 0 0-9-9" stroke="currentColor" stroke-width="2.6" stroke-linecap="round" />
          </svg>
        </span>
        <span>Actualisation…</span>
      {:else}
        <span class="relative w-5 h-5 flex items-center justify-center">
          <svg class="w-5 h-5 -rotate-90" viewBox="0 0 24 24" fill="none">
            <circle cx="12" cy="12" r="9" stroke="currentColor" stroke-opacity="0.14" stroke-width="2.4" />
            <circle
              cx="12"
              cy="12"
              r="9"
              stroke="currentColor"
              stroke-width="2.4"
              stroke-linecap="round"
              stroke-dasharray="56.55"
              stroke-dashoffset={56.55 * (1 - progress)}
            />
          </svg>
          <span
            class="absolute inset-0 flex items-center justify-center transition-transform duration-150"
            style="transform: rotate({isReadyToRelease ? 180 : Math.round(progress * 150)}deg);"
          >
            <ArrowDown size={10} strokeWidth={2.8} />
          </span>
        </span>
        <span>{isReadyToRelease ? 'Relâcher' : 'Tirer pour actualiser'}</span>
      {/if}
    </div>
  </div>

  <!-- Scrollable Viewport with Elastic Pull Translation -->
  <div
    bind:this={scrollEl}
    class="flex-1 overflow-y-auto no-scrollbar touch-scroll {className}"
    style="
      transform: translate3d(0, {visibleOffset > 0 ? Math.round(visibleOffset * 0.62) : 0}px, 0);
      transition: {isPulling ? 'none' : 'transform 340ms cubic-bezier(0.34, 1.56, 0.64, 1)'};
    "
  >
    {@render children()}
  </div>
</div>
