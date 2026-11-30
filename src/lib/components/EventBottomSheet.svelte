<script lang="ts">
  import { calendarStore, getEventTheme, TYPE_STYLES } from '#lib/store.svelte.ts';
  import { notesStore } from '#lib/notes/notesStore.svelte.ts';
  import { nativeBridge } from '#lib/native-bridge.ts';
  import { registerBackHandler } from '#lib/back-handler.ts';
  import type { CourseEvent } from '#lib/types.ts';
  import { format } from 'date-fns';
  import { fr } from 'date-fns/locale';
  import { onMount } from 'svelte';
  import { MapPin, User, Calendar, Trash2 } from 'lucide-svelte';

  let {
    event,
    onClose,
    onOpenTeacherSchedule
  }: {
    event: CourseEvent;
    onClose: () => void;
    onOpenTeacherSchedule: (teacherName: string) => void;
  } = $props();

  let noteInput = $state('');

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
    noteInput = calendarStore.preferences.notes[event.id] ?? event.notes ?? '';
  });

  let theme = $derived(
    getEventTheme(event.title, calendarStore.preferences.colors[event.title] || event.color, event.type)
  );
  let typeMeta = $derived(TYPE_STYLES[event.type] || TYPE_STYLES.OTHER);

  function saveNote() {
    calendarStore.setEventNote(event.id, noteInput);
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
<div class="fixed left-0 right-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl max-h-[85dvh] flex flex-col">
  <div class="w-10 h-1 rounded-full mx-auto mb-4 bg-text/20 shrink-0"></div>

  <div class="overflow-y-auto no-scrollbar space-y-4">
    <div class="flex items-center justify-between gap-2">
      <span
        class="text-xs font-bold px-3 py-1 rounded-full"
        style="background-color: {theme.badgeBg}; color: {theme.badgeText};"
      >
        {typeMeta.label}
      </span>
      <span class="text-xs font-mono tabular-nums text-text-muted">
        {format(new Date(event.start), 'HH:mm')} – {format(new Date(event.end), 'HH:mm')}
      </span>
    </div>

    <div>
      <h2 class="text-lg font-bold tracking-tight leading-snug">{event.title}</h2>
      <p class="text-xs text-text-muted capitalize mt-0.5">
        {format(new Date(event.start), 'EEEE d MMMM yyyy', { locale: fr })}
        {#if event.code}· {event.code}{/if}
      </p>
    </div>

    <div class="space-y-2 text-xs">
      <div class="flex items-center gap-2.5 p-3 rounded-2xl bg-surface-elevated border border-border">
        <MapPin size={15} class="text-text-muted shrink-0" />
        <div class="min-w-0">
          <div class="text-[10px] uppercase font-bold text-text-faint">Salle</div>
          <div class="font-semibold truncate">{event.location}</div>
        </div>
      </div>

      <div class="flex items-center gap-2.5 p-3 rounded-2xl bg-surface-elevated border border-border">
        <User size={15} class="text-text-muted shrink-0" />
        <div class="min-w-0">
          <div class="text-[10px] uppercase font-bold text-text-faint">Enseignant</div>
          <div class="font-semibold truncate">{event.teacher}</div>
        </div>
      </div>
    </div>

    <!-- Editable personal note -->
    <div class="space-y-1.5">
      <label for="event-note-box" class="text-[11px] font-bold uppercase tracking-wider text-text-muted pl-1">
        Note personnelle
      </label>
      <textarea
        id="event-note-box"
        bind:value={noteInput}
        onblur={saveNote}
        rows="2"
        placeholder="Ajouter un rappel, devoir, salle précise…"
        class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border text-xs outline-none focus:border-text/40 resize-none"
      ></textarea>
    </div>
  </div>

  <!-- Bottom Action Buttons -->
  <div class="mt-5 flex gap-2 shrink-0">
    {#if !event.isCustom && event.teacher && event.teacher !== 'Non spécifié'}
      <button
        type="button"
        onclick={() => {
          haptic('medium');
          onOpenTeacherSchedule(event.teacher);
        }}
        class="flex-1 py-3 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center justify-center gap-1.5 active:scale-95 transition-transform shadow-sm"
      >
        <Calendar size={14} />
        <span>Agenda du professeur</span>
      </button>
    {/if}

    {#if event.isCustom}
      <button
        type="button"
        onclick={() => {
          haptic('medium');
          calendarStore.deleteCustomEvent(event.id);
          onClose();
        }}
        class="flex-1 py-3 rounded-full bg-rose-500/15 text-rose-400 text-xs font-bold flex items-center justify-center gap-1.5 active:scale-95 transition-transform"
      >
        <Trash2 size={14} />
        <span>Supprimer</span>
      </button>
    {/if}

    <button
      type="button"
      onclick={() => {
        haptic('selection');
        onClose();
      }}
      class="px-5 py-3 rounded-full bg-surface-elevated text-text-muted text-xs font-semibold active:scale-95 transition-transform"
    >
      Fermer
    </button>
  </div>
</div>
