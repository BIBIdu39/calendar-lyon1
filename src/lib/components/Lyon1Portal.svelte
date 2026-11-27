<script lang="ts">
  import { calendarStore } from '$lib/store.svelte';
  import {
    ShieldCheck,
    Lock,
    Eye,
    EyeOff,
    Loader2,
    CheckCircle2,
    AlertCircle,
    ArrowRight,
    Link2,
    Sparkles,
    X
  } from 'lucide-svelte';

  let {
    closable = false,
    onDone
  }: {
    closable?: boolean;
    onDone?: () => void;
  } = $props();

  let step = $state<'login' | 'detecting' | 'confirm'>('login');
  let username = $state(calendarStore.preferences.lyon1?.username || '');
  let password = $state('');
  let showPassword = $state(false);
  let errorMsg = $state<string | null>(null);
  let showManual = $state(false);
  let manualUrl = $state(calendarStore.preferences.url || '');
  let statusText = $state('Connexion sécurisée au portail CAS Lyon 1…');

  let selectedGroup = $state(calendarStore.preferences.lyon1?.group || '');

  async function handleCasSubmit(e: Event) {
    e.preventDefault();
    if (!username.trim() || !password) return;

    errorMsg = null;
    step = 'detecting';
    statusText = 'Authentification sur cas.univ-lyon1.fr…';

    const t1 = setTimeout(() => {
      statusText = 'Recherche de ta classe et de ton groupe…';
    }, 900);
    const t2 = setTimeout(() => {
      statusText = 'Déverrouillage de l’accès ADE & agendas enseignants…';
    }, 1900);

    const res = await calendarStore.loginWithLyon1(username.trim(), password);
    clearTimeout(t1);
    clearTimeout(t2);

    // Immediately wipe password from memory
    password = '';

    if (!res.ok) {
      step = 'login';
      errorMsg = res.error || 'Échec de connexion au portail Lyon 1.';
      return;
    }

    selectedGroup = res.user?.group || res.user?.detectedGroups?.[0] || '';
    step = 'confirm';
  }

  async function confirmProfile() {
    if (selectedGroup) {
      await calendarStore.setStudentGroup(selectedGroup);
    }
    onDone?.();
  }

  async function handleManualConnect(e: Event) {
    e.preventDefault();
    await calendarStore.connectManualOrDemo('manual', manualUrl.trim());
    onDone?.();
  }

  async function handleDemoMode() {
    await calendarStore.connectManualOrDemo('demo');
    onDone?.();
  }
</script>

<div class="fixed inset-0 z-50 bg-background text-text flex items-center justify-center p-5 overflow-y-auto">
  <div class="w-full max-w-sm space-y-5 relative my-auto">
    {#if closable}
      <button
        type="button"
        onclick={() => onDone?.()}
        class="absolute -top-2 right-0 w-9 h-9 rounded-full bg-surface border border-border flex items-center justify-center text-text-muted hover:text-text active:scale-95 transition-transform"
        aria-label="Fermer"
      >
        <X size={16} />
      </button>
    {/if}

    <!-- Brand Header -->
    <div class="text-center space-y-2.5 pt-2">
      <div class="w-14 h-14 rounded-[22px] bg-primary text-primary-fg mx-auto flex items-center justify-center shadow-lg">
        <ShieldCheck size={28} />
      </div>
      <div>
        <div class="inline-flex items-center gap-1.5 px-3 py-1 rounded-full bg-surface border border-border text-[11px] font-semibold text-text-muted mb-2">
          <Lock size={11} class="text-emerald-500" />
          <span>Portail sécurisé · cas.univ-lyon1.fr</span>
        </div>
        <h1 class="text-2xl font-bold tracking-tight">Université Lyon 1</h1>
        <p class="text-xs text-text-muted mt-1 leading-relaxed px-2">
          Connecte-toi une seule fois pour détecter ta classe, ton groupe et débloquer l’agenda des professeurs.
        </p>
      </div>
    </div>

    {#if step === 'login'}
      <!-- Secure CAS Form Bubble -->
      <div class="bg-surface border border-border rounded-[28px] p-5 shadow-sm space-y-4">
        {#if errorMsg}
          <div class="p-3 rounded-2xl bg-rose-500/10 border border-rose-500/25 text-rose-400 text-xs flex items-start gap-2">
            <AlertCircle size={15} class="shrink-0 mt-0.5" />
            <span>{errorMsg}</span>
          </div>
        {/if}

        <form onsubmit={handleCasSubmit} class="space-y-3">
          <div class="space-y-1.5">
            <label for="lyon1-user" class="text-[11px] font-bold uppercase tracking-wider text-text-muted pl-1">
              Identifiant SESAME
            </label>
            <input
              id="lyon1-user"
              type="text"
              bind:value={username}
              required
              autocomplete="username"
              autocapitalize="none"
              spellcheck="false"
              placeholder="ex: p2401234 ou prenom.nom"
              class="w-full px-4 py-3 rounded-2xl bg-surface-elevated border border-border text-sm font-medium outline-none focus:border-text/40 transition-colors"
            />
          </div>

          <div class="space-y-1.5">
            <label for="lyon1-pass" class="text-[11px] font-bold uppercase tracking-wider text-text-muted pl-1">
              Mot de passe
            </label>
            <div class="relative">
              <input
                id="lyon1-pass"
                type={showPassword ? 'text' : 'password'}
                bind:value={password}
                required
                autocomplete="current-password"
                placeholder="••••••••••••"
                class="w-full px-4 py-3 pr-11 rounded-2xl bg-surface-elevated border border-border text-sm font-medium outline-none focus:border-text/40 transition-colors"
              />
              <button
                type="button"
                onclick={() => (showPassword = !showPassword)}
                class="absolute right-3 top-1/2 -translate-y-1/2 p-1.5 text-text-muted hover:text-text"
                aria-label="Afficher le mot de passe"
              >
                {#if showPassword}
                  <EyeOff size={16} />
                {:else}
                  <Eye size={16} />
                {/if}
              </button>
            </div>
          </div>

          <button
            type="submit"
            class="w-full mt-2 py-3.5 rounded-full bg-primary text-primary-fg text-sm font-bold flex items-center justify-center gap-2 active:scale-[0.98] transition-transform shadow-md"
          >
            <span>Se connecter via Lyon 1</span>
            <ArrowRight size={16} />
          </button>
        </form>

        <p class="text-[11px] text-text-faint text-center leading-relaxed">
          Connexion directe HTTPS vers <span class="font-mono">cas.univ-lyon1.fr</span>. Ton mot de passe n’est jamais enregistré.
        </p>
      </div>

      <!-- Secondary Options (Manual ADE link or Demo) -->
      <div class="space-y-2.5">
        {#if !showManual}
          <div class="flex items-center justify-center gap-4 text-xs font-semibold text-text-muted">
            <button
              type="button"
              onclick={() => (showManual = true)}
              class="inline-flex items-center gap-1.5 hover:text-text transition-colors"
            >
              <Link2 size={13} />
              <span>Coller un lien ADE</span>
            </button>
            <span class="opacity-30">•</span>
            <button
              type="button"
              onclick={handleDemoMode}
              class="inline-flex items-center gap-1.5 hover:text-text transition-colors"
            >
              <Sparkles size={13} />
              <span>Continuer sans compte</span>
            </button>
          </div>
        {:else}
          <form onsubmit={handleManualConnect} class="bg-surface border border-border rounded-[24px] p-4 space-y-2.5">
            <div class="text-xs font-bold">Lien iCal ADE Lyon 1</div>
            <input
              type="url"
              bind:value={manualUrl}
              required
              placeholder="https://edt.univ-lyon1.fr/jsp/custom/..."
              class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border text-xs font-mono outline-none"
            />
            <div class="flex gap-2">
              <button
                type="submit"
                class="flex-1 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 transition-transform"
              >
                Importer
              </button>
              <button
                type="button"
                onclick={() => (showManual = false)}
                class="px-4 py-2.5 rounded-full bg-surface-elevated text-xs font-semibold text-text-muted"
              >
                Annuler
              </button>
            </div>
          </form>
        {/if}
      </div>
    {:else if step === 'detecting'}
      <!-- Loading & Auto-detection state -->
      <div class="bg-surface border border-border rounded-[28px] p-7 text-center space-y-4 shadow-sm">
        <div class="w-12 h-12 rounded-full bg-surface-elevated mx-auto flex items-center justify-center">
          <Loader2 size={24} class="animate-spin text-text" />
        </div>
        <div>
          <div class="text-sm font-bold">{statusText}</div>
          <p class="text-xs text-text-muted mt-1">Initialisation de ta session sécurisée…</p>
        </div>
      </div>
    {:else}
      <!-- Confirmation of detected Class & Group -->
      {@const profile = calendarStore.preferences.lyon1}
      <div class="bg-surface border border-border rounded-[28px] p-5 space-y-4 shadow-sm">
        <div class="flex items-center gap-3">
          <div class="w-10 h-10 rounded-full bg-emerald-500/15 text-emerald-500 flex items-center justify-center shrink-0">
            <CheckCircle2 size={22} />
          </div>
          <div class="min-w-0">
            <div class="text-sm font-bold truncate">Bienvenue, {profile.displayName}</div>
            <div class="text-xs text-text-muted truncate">{profile.formation}</div>
          </div>
        </div>

        <div class="p-3 rounded-2xl bg-surface-elevated border border-border text-xs space-y-1">
          <div class="flex items-center justify-between">
            <span class="text-text-muted">Accès ADE & Professeurs</span>
            <span class="font-bold text-emerald-500">Déverrouillé</span>
          </div>
          <div class="flex items-center justify-between">
            <span class="text-text-muted">Cours synchronisés</span>
            <span class="font-bold tabular-nums">{calendarStore.events.length} séances</span>
          </div>
        </div>

        {#if profile.detectedGroups && profile.detectedGroups.length > 0}
          <div class="space-y-2">
            <div class="text-[11px] font-bold uppercase tracking-wider text-text-muted">
              Classe / Groupe détecté
            </div>
            <div class="flex flex-wrap gap-1.5">
              {#each profile.detectedGroups as grp}
                <button
                  type="button"
                  onclick={() => (selectedGroup = grp)}
                  class="px-3 py-1.5 rounded-full text-xs font-bold transition-all active:scale-95 {selectedGroup === grp
                    ? 'bg-primary text-primary-fg shadow-sm'
                    : 'bg-surface-elevated text-text-muted border border-border'}"
                >
                  {grp}
                </button>
              {/each}
            </div>
          </div>
        {/if}

        <button
          type="button"
          onclick={confirmProfile}
          class="w-full py-3.5 rounded-full bg-primary text-primary-fg text-sm font-bold flex items-center justify-center gap-2 active:scale-[0.98] transition-transform shadow-md"
        >
          <span>Ouvrir mon emploi du temps</span>
          <ArrowRight size={16} />
        </button>
      </div>
    {/if}
  </div>
</div>
