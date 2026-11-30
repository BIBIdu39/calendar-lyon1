<script lang="ts">
  import { calendarStore } from '#lib/store.svelte.ts';
  import { notesStore } from '#lib/notes/notesStore.svelte.ts';
  import { nativeBridge } from '#lib/native-bridge.ts';
  import { registerBackHandler } from '#lib/back-handler.ts';
  import { format } from 'date-fns';
  import { onMount } from 'svelte';

  let {
    initialDate,
    subjects = [],
    onClose
  }: {
    initialDate: Date;
    subjects?: string[];
    onClose: () => void;
  } = $props();

  let title = $state('');
  let subject = $state('');
  let dueDate = $state('');
  let dueTime = $state('');
  let notes = $state('');

  function haptic(kind: 'light' | 'medium' | 'selection' = 'light') {
    if (notesStore.hapticsEnabled) nativeBridge.haptic(kind);
  }

  onMount(() => {
    return registerBackHandler(80, () => {
      onClose();
      return true;
    });
  });

  $effect(() => {
    dueDate = format(initialDate, 'yyyy-MM-dd');
  });

  function handleSubmit(e: Event) {
    e.preventDefault();
    if (!title.trim() || !dueDate) return;

    haptic('medium');
    calendarStore.addHomework({
      title: title.trim(),
      subject: subject.trim() || undefined,
      dueDate,
      dueTime: dueTime.trim() || undefined,
      notes: notes.trim() || undefined
    });

    onClose();
  }
</script>

<!-- Backdrop -->
<button
  type="button"
  onclick={() => {
    haptic('selection');
    onClose();
  }}
  aria-label="Fermer"
  class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-40"
></button>

<!-- Bottom Sheet -->
<div class="fixed left-0 right-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl max-h-[88dvh] overflow-y-auto no-scrollbar">
  <div class="w-10 h-1 rounded-full mx-auto mb-4 bg-text/20"></div>
  <h2 class="text-base font-bold tracking-tight mb-3.5">Nouveau devoir</h2>

  <form onsubmit={handleSubmit} class="space-y-3 text-xs">
    <input
      type="text"
      bind:value={title}
      required
      placeholder="Devoir à faire (ex: Rendre TP3 SQL, Réviser DS…)"
      class="w-full px-4 py-3 rounded-2xl bg-surface-elevated border border-border outline-none font-medium text-sm focus:border-text/40"
    />

    {#if subjects.length > 0}
      <div class="space-y-1.5">
        <div class="text-[11px] font-semibold text-text-muted pl-1">Matière (optionnel)</div>
        <div class="flex items-center gap-1.5 overflow-x-auto no-scrollbar py-0.5">
          {#each subjects as subj}
            <button
              type="button"
              onclick={() => {
                haptic('selection');
                subject = subject === subj ? '' : subj;
              }}
              class="px-3 py-1.5 rounded-full text-[11px] font-bold shrink-0 max-w-[170px] truncate transition-all active:scale-95 {subject === subj
                ? 'bg-primary text-primary-fg shadow-sm'
                : 'bg-surface-elevated text-text-muted border border-border'}"
            >
              {subj}
            </button>
          {/each}
        </div>
      </div>
    {/if}

    <input
      type="text"
      bind:value={subject}
      placeholder="Ou saisir une matière…"
      class="w-full px-4 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium"
    />

    <div class="grid grid-cols-2 gap-2">
      <div class="space-y-1">
        <label for="hw-due-date" class="text-[10px] font-bold uppercase tracking-wider text-text-muted pl-1">
          Pour le
        </label>
        <input
          id="hw-due-date"
          type="date"
          bind:value={dueDate}
          required
          class="w-full px-3 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium tabular-nums"
        />
      </div>
      <div class="space-y-1">
        <label for="hw-due-time" class="text-[10px] font-bold uppercase tracking-wider text-text-muted pl-1">
          Heure (opt.)
        </label>
        <input
          id="hw-due-time"
          type="time"
          bind:value={dueTime}
          class="w-full px-3 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-mono tabular-nums"
        />
      </div>
    </div>

    <textarea
      bind:value={notes}
      rows="2"
      placeholder="Consignes, pages, lien de rendu…"
      class="w-full px-4 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium resize-none"
    ></textarea>

    <div class="pt-2 flex gap-2">
      <button
        type="submit"
        class="flex-1 py-3 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 transition-transform shadow-sm"
      >
        Ajouter le devoir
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
