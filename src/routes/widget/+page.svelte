<script lang="ts">
  import { calendarStore, getEventTheme, TYPE_STYLES } from '$lib/store.svelte';
  import { format, isSameDay, differenceInMinutes, addDays } from 'date-fns';
  import { fr } from 'date-fns/locale';
  import { Clock, MapPin, User, ArrowUpRight, RefreshCw } from 'lucide-svelte';
  import { onMount } from 'svelte';

  let now = $state(new Date());

  onMount(() => {
    const id = setInterval(() => {
      now = new Date();
    }, 30000);
    return () => clearInterval(id);
  });

  let todayEvents = $derived.by(() =>
    calendarStore.events
      .filter((e) => isSameDay(new Date(e.start), now))
      .sort((a, b) => new Date(a.start).getTime() - new Date(b.start).getTime())
  );

  let currentEvent = $derived.by(() =>
    todayEvents.find((e) => {
      const t = now.getTime();
      return t >= new Date(e.start).getTime() && t <= new Date(e.end).getTime();
    }) || null
  );

  let upcomingToday = $derived.by(() =>
    todayEvents.filter((e) => new Date(e.start).getTime() > now.getTime())
  );

  let tomorrowEvents = $derived.by(() => {
    const tomorrow = addDays(now, 1);
    return calendarStore.events
      .filter((e) => isSameDay(new Date(e.start), tomorrow))
      .sort((a, b) => new Date(a.start).getTime() - new Date(b.start).getTime());
  });

  let spotlightEvent = $derived(currentEvent || upcomingToday[0] || tomorrowEvents[0] || null);
  let spotlightIsTomorrow = $derived(!currentEvent && upcomingToday.length === 0 && tomorrowEvents.length > 0);

  let statusBadge = $derived.by(() => {
    if (currentEvent) {
      const rem = Math.max(1, differenceInMinutes(new Date(currentEvent.end), now));
      return `En cours · fin dans ${rem} min`;
    }
    if (upcomingToday[0]) {
      const mins = Math.max(1, differenceInMinutes(new Date(upcomingToday[0].start), now));
      if (mins < 60) return `Dans ${mins} min`;
      const h = Math.floor(mins / 60);
      const m = mins % 60;
      return `Dans ${h}h${m > 0 ? String(m).padStart(2, '0') : ''}`;
    }
    if (tomorrowEvents[0]) return 'Demain';
    return 'Aucun cours prévu';
  });
</script>

<svelte:head>
  <title>Widget · Calendar Lyon 1</title>
</svelte:head>

<div class="min-h-screen bg-bg text-text p-4 flex items-center justify-center">
  <div class="w-full max-w-sm rounded-[28px] bg-surface border border-border shadow-xl p-4 space-y-3.5">
    <!-- Top Bar -->
    <div class="flex items-center justify-between gap-2">
      <div>
        <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted">
          {format(now, 'EEEE d MMMM', { locale: fr })}
        </div>
        <div class="text-xs font-extrabold text-text mt-0.5 flex items-center gap-1.5">
          <span class="w-2 h-2 rounded-full {currentEvent ? 'bg-emerald-500' : 'bg-blue-500'}"></span>
          <span>{statusBadge}</span>
        </div>
      </div>

      <div class="flex items-center gap-1.5">
        <button
          type="button"
          onclick={() => calendarStore.syncEvents()}
          title="Actualiser"
          class="w-8 h-8 rounded-full bg-surface-elevated border border-border flex items-center justify-center active:scale-95 transition-transform"
        >
          <RefreshCw size={13} class={calendarStore.loading ? 'animate-spin' : ''} />
        </button>
        <a
          href="/"
          title="Ouvrir Calendar"
          class="h-8 px-3 rounded-full bg-primary text-primary-fg text-[11px] font-bold inline-flex items-center gap-1 active:scale-95 transition-transform"
        >
          <span>Ouvrir</span>
          <ArrowUpRight size={13} />
        </a>
      </div>
    </div>

    <!-- Spotlight Next / Current Course Bubble -->
    {#if spotlightEvent}
      {@const customColor = calendarStore.preferences.colors[spotlightEvent.title] || spotlightEvent.color}
      {@const theme = getEventTheme(spotlightEvent.title, customColor, spotlightEvent.type)}
      {@const tMeta = TYPE_STYLES[spotlightEvent.type] || TYPE_STYLES.OTHER}
      <a
        href="/"
        class="block rounded-2xl p-3.5 text-white shadow-md active:scale-[0.98] transition-transform"
        style="background-color: {theme.bgSolid};"
      >
        <div class="flex items-center justify-between gap-2 text-[10px] font-bold uppercase tracking-wider opacity-90">
          <span>{spotlightIsTomorrow ? 'Demain · ' : ''}{tMeta.short}</span>
          <span class="tabular-nums inline-flex items-center gap-1">
            <Clock size={11} />
            {format(new Date(spotlightEvent.start), 'HH:mm')}–{format(new Date(spotlightEvent.end), 'HH:mm')}
          </span>
        </div>
        <div class="text-base font-extrabold leading-snug mt-1 line-clamp-2">
          {spotlightEvent.title}
        </div>
        <div class="flex items-center gap-3 text-[11px] font-medium opacity-90 mt-2">
          {#if spotlightEvent.location}
            <span class="inline-flex items-center gap-1 truncate">
              <MapPin size={12} />
              {spotlightEvent.location}
            </span>
          {/if}
          {#if spotlightEvent.teacher}
            <span class="inline-flex items-center gap-1 truncate">
              <User size={12} />
              {spotlightEvent.teacher}
            </span>
          {/if}
        </div>
      </a>
    {:else}
      <div class="rounded-2xl bg-surface-elevated border border-border p-4 text-center text-xs text-text-muted">
        Aucun cours à venir aujourd’hui ni demain.
      </div>
    {/if}

    <!-- Next courses list -->
    {#if upcomingToday.length > (currentEvent ? 0 : 1)}
      {@const rest = currentEvent ? upcomingToday.slice(0, 3) : upcomingToday.slice(1, 4)}
      <div class="space-y-1.5 pt-0.5">
        <div class="text-[10px] font-bold uppercase tracking-wider text-text-muted px-1">
          Suite de la journée
        </div>
        {#each rest as ev (ev.id)}
          {@const customColor = calendarStore.preferences.colors[ev.title] || ev.color}
          {@const theme = getEventTheme(ev.title, customColor, ev.type)}
          <div class="flex items-center gap-2.5 px-3 py-2 rounded-2xl bg-surface-elevated border border-border">
            <span class="w-2.5 h-2.5 rounded-full shrink-0" style="background-color: {theme.bgSolid};"></span>
            <div class="min-w-0 flex-1">
              <div class="text-xs font-bold truncate">{ev.title}</div>
              <div class="text-[10px] text-text-muted truncate">{ev.location || 'Salle à confirmer'}</div>
            </div>
            <div class="text-[11px] font-bold tabular-nums text-text-muted shrink-0">
              {format(new Date(ev.start), 'HH:mm')}
            </div>
          </div>
        {/each}
      </div>
    {/if}
  </div>
</div>
