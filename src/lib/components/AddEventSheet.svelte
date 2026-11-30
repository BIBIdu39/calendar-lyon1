<script lang="ts">
  import { calendarStore, TYPE_STYLES } from '#lib/store.svelte.ts';
  import type { CourseType } from '#lib/types.ts';
  import { format } from 'date-fns';

  let {
    initialDate,
    onClose
  }: {
    initialDate: Date;
    onClose: () => void;
  } = $props();

  let title = $state('');
  let dateStr = $state('');
  let startTime = $state('16:30');
  let endTime = $state('17:45');
  let type = $state<CourseType>('PERSO');
  let location = $state('');
  let notes = $state('');

  $effect(() => {
    dateStr = format(initialDate, 'yyyy-MM-dd');
  });

  const typeOptions: { key: CourseType; label: string }[] = [
    { key: 'PERSO', label: 'Perso' },
    { key: 'EXAM', label: 'DS' },
    { key: 'TD', label: 'TD' },
    { key: 'TP', label: 'TP' },
    { key: 'CM', label: 'CM' }
  ];

  function handleSubmit(e: Event) {
    e.preventDefault();
    if (!title.trim() || !dateStr) return;

    const start = new Date(`${dateStr}T${startTime}:00`);
    let end = new Date(`${dateStr}T${endTime}:00`);
    if (end.getTime() <= start.getTime()) {
      end = new Date(start.getTime() + 60 * 60 * 1000);
    }

    calendarStore.addCustomEvent({
      title: title.trim(),
      type,
      start: start.toISOString(),
      end: end.toISOString(),
      location: location.trim() || 'Personnel',
      notes: notes.trim(),
      color: TYPE_STYLES[type]?.accent || '#ec4899'
    });

    onClose();
  }
</script>

<!-- Backdrop -->
<button
  type="button"
  onclick={onClose}
  aria-label="Fermer"
  class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-40"
></button>

<!-- Bottom Sheet -->
<div class="fixed left-0 right-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-7 sheet-enter shadow-2xl">
  <div class="w-10 h-1 rounded-full mx-auto mb-4 bg-text/20"></div>
  <h2 class="text-base font-bold tracking-tight mb-3.5">Nouvel événement</h2>

  <form onsubmit={handleSubmit} class="space-y-3 text-xs">
    <input
      type="text"
      bind:value={title}
      required
      placeholder="Titre (ex: Révision SQL, Sport, RDV…)"
      class="w-full px-4 py-3 rounded-2xl bg-surface-elevated border border-border outline-none font-medium text-sm focus:border-text/40"
    />

    <!-- Type Pills -->
    <div class="flex items-center gap-1.5 overflow-x-auto no-scrollbar py-0.5">
      {#each typeOptions as opt}
        <button
          type="button"
          onclick={() => (type = opt.key)}
          class="px-3.5 py-1.5 rounded-full text-xs font-bold shrink-0 transition-all active:scale-95 {type === opt.key
            ? 'bg-primary text-primary-fg shadow-sm'
            : 'bg-surface-elevated text-text-muted border border-border'}"
        >
          {opt.label}
        </button>
      {/each}
    </div>

    <div class="grid grid-cols-3 gap-2">
      <div class="col-span-3 sm:col-span-1">
        <input
          type="date"
          bind:value={dateStr}
          required
          class="w-full px-3 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium tabular-nums"
        />
      </div>
      <input
        type="time"
        bind:value={startTime}
        required
        class="px-3 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-mono tabular-nums"
      />
      <input
        type="time"
        bind:value={endTime}
        required
        class="px-3 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-mono tabular-nums"
      />
    </div>

    <input
      type="text"
      bind:value={location}
      placeholder="Lieu ou salle (ex: BU Sciences)"
      class="w-full px-4 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium"
    />

    <textarea
      bind:value={notes}
      rows="2"
      placeholder="Note optionnelle…"
      class="w-full px-4 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium resize-none"
    ></textarea>

    <div class="pt-2 flex gap-2">
      <button
        type="submit"
        class="flex-1 py-3 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 transition-transform shadow-sm"
      >
        Ajouter à l’agenda
      </button>
      <button
        type="button"
        onclick={onClose}
        class="px-5 py-3 rounded-full bg-surface-elevated text-text-muted text-xs font-semibold active:scale-95 transition-transform"
      >
        Annuler
      </button>
    </div>
  </form>
</div>
