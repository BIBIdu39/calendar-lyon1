<script lang="ts">
  import { calendarStore } from '$lib/store.svelte';
  import { validateLyon1FeedUrl } from '$lib/domain-policy';
  import {
    ShieldCheck,
    Lock,
    Eye,
    EyeOff,
    Loader2,
    CheckCircle2,
    AlertCircle,
    ArrowRight,
    ArrowLeft,
    Link2,
    Sparkles,
    X,
    FileUp,
    Mail
  } from 'lucide-svelte';

  let {
    closable = false,
    onDone
  }: {
    closable?: boolean;
    onDone?: () => void;
  } = $props();

  let mode = $state<'choose' | 'cas_loading' | 'manual' | 'success'>('choose');
  let username = $state('');
  let password = $state('');
  let showPassword = $state(false);
  let statusText = $state('Connexion sécurisée à cas.univ-lyon1.fr…');
  let enableMailInCas = $state(true);
  let manualStep = $state<1 | 2 | 3>(1);
  let adeUrlInput = $state('');
  let tomussRssInput = $state('');
  let errorMsg = $state<string | null>(null);
  let statusSummary = $state<{
    hasAde: boolean;
    adeEventsCount: number;
    adeDiagnostic?: string;
    detectedGroup?: string;
    detectedFormation?: string;
    hasTomuss: boolean;
    mailConnected: boolean;
    mailError?: string;
    message: string;
  } | null>(null);

  async function submitDirectCasLogin(e: Event) {
    e.preventDefault();
    if (!username.trim() || !password) return;
    errorMsg = null;
    mode = 'cas_loading';
    statusText = 'Authentification directe sur cas.univ-lyon1.fr…';

    const t1 = setTimeout(() => {
      statusText = 'Récupération de tes notes Tomuss et de ton groupe…';
    }, 1000);
    const t2 = setTimeout(() => {
      statusText = 'Synchronisation de ton emploi du temps ADE…';
    }, 2400);

    const userCopy = username.trim();
    const passCopy = password;
    const res = await calendarStore.loginDirectCas(userCopy, passCopy, enableMailInCas);
    clearTimeout(t1);
    clearTimeout(t2);
    password = '';

    if (!res.ok) {
      mode = 'choose';
      errorMsg = res.error || 'Échec de connexion au portail CAS Lyon 1.';
      return;
    }

    statusSummary = {
      hasAde: Boolean(res.hasAde),
      adeEventsCount: res.adeEventsCount || 0,
      adeDiagnostic: res.adeDiagnostic,
      detectedGroup: res.detectedGroup || calendarStore.preferences.lyon1?.group,
      detectedFormation: res.detectedFormation || calendarStore.preferences.lyon1?.formation,
      hasTomuss: Boolean(res.hasTomussRss || res.hasTomussSnapshot),
      mailConnected: Boolean(res.mailConnected),
      mailError: res.mailError,
      message: 'Connexion directe HTTPS Lyon 1 réussie (100 % local).'
    };
    mode = 'success';
  }

  async function launchOneClickCas() {
    errorMsg = null;
    mode = 'cas_loading';
    statusText = 'Ouverture du portail CAS Lyon 1…';
    const res = await calendarStore.setupViaDisposableCas(enableMailInCas);
    if (!res.ok) {
      mode = 'choose';
      errorMsg = res.error || 'Configuration annulée ou incomplète.';
      return;
    }

    statusSummary = {
      hasAde: Boolean(res.hasAde),
      adeEventsCount: res.adeEventsCount || 0,
      adeDiagnostic: res.adeDiagnostic,
      detectedGroup: res.detectedGroup || calendarStore.preferences.lyon1?.group,
      detectedFormation: res.detectedFormation || calendarStore.preferences.lyon1?.formation,
      hasTomuss: Boolean(res.hasTomussRss || res.hasTomussSnapshot),
      mailConnected: Boolean(res.mailConnected),
      mailError: res.mailError,
      message: 'Cookies CAS supprimés immédiatement après récupération.'
    };
    mode = 'success';
  }

  function validateStep1AndNext() {
    errorMsg = null;
    const trimmed = adeUrlInput.trim();
    if (trimmed) {
      const check = validateLyon1FeedUrl(trimmed);
      if (!check.ok) {
        errorMsg = `Lien ADE invalide : ${check.error}`;
        return;
      }
      adeUrlInput = check.url;
    }
    manualStep = 2;
  }

  function validateStep2AndNext() {
    errorMsg = null;
    const trimmed = tomussRssInput.trim();
    if (trimmed) {
      const check = validateLyon1FeedUrl(trimmed);
      if (!check.ok) {
        errorMsg = `Lien Tomuss invalide : ${check.error}`;
        return;
      }
      tomussRssInput = check.url;
    }
    if (!adeUrlInput.trim() && !tomussRssInput.trim()) {
      errorMsg = 'Renseigne au moins un lien ADE ou un lien RSS Tomuss.';
      return;
    }
    manualStep = 3;
  }

  async function submitManualConfig() {
    errorMsg = null;
    mode = 'cas_loading';
    const res = await calendarStore.setupManualLinks(adeUrlInput.trim(), tomussRssInput.trim());
    if (!res.ok) {
      mode = 'manual';
      manualStep = 3;
      errorMsg = res.error || 'Erreur lors de la synchronisation initiale.';
      return;
    }
    statusSummary = {
      hasAde: Boolean(adeUrlInput.trim()),
      adeEventsCount: calendarStore.events.length,
      hasTomuss: Boolean(tomussRssInput.trim()),
      mailConnected: false,
      message: 'Liens enregistrés dans le coffre-fort chiffré Android Keystore.'
    };
    mode = 'success';
  }

  function handleIcsFileUpload(e: Event) {
    const input = e.target as HTMLInputElement;
    const file = input.files?.[0];
    if (!file) return;
    const reader = new FileReader();
    reader.onload = () => {
      const content = String(reader.result || '');
      if (calendarStore.importICSContent(content)) {
        statusSummary = {
          hasAde: true,
          adeEventsCount: calendarStore.events.length,
          hasTomuss: false,
          mailConnected: false,
          message: 'Fichier .ics importé localement.'
        };
        mode = 'success';
      } else {
        errorMsg = calendarStore.error || 'Fichier .ics invalide.';
      }
    };
    reader.readAsText(file);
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

    <div class="text-center space-y-2.5 pt-2">
      <div class="w-14 h-14 rounded-[22px] bg-primary text-primary-fg mx-auto flex items-center justify-center shadow-lg">
        <Sparkles size={26} />
      </div>
      <div>
        <div class="inline-flex items-center gap-1.5 px-3 py-1 rounded-full bg-surface border border-border text-[11px] font-semibold text-text-muted mb-2">
          <Lock size={11} class="text-emerald-500" />
          <span>100 % local · Zéro serveur tiers</span>
        </div>
        <h1 class="text-2xl font-bold tracking-tight">LaDouapp</h1>
        <p class="text-xs text-text-muted mt-1 leading-relaxed px-2">
          Agenda ADE, notes Tomuss et messagerie universitaire réunis hors-ligne sur ton téléphone.
        </p>
      </div>
    </div>

    {#if errorMsg}
      <div class="p-3 rounded-2xl bg-rose-500/10 border border-rose-500/25 text-rose-500 text-xs flex items-start gap-2">
        <AlertCircle size={15} class="shrink-0 mt-0.5" />
        <span>{errorMsg}</span>
      </div>
    {/if}

    {#if mode === 'choose'}
      <div class="space-y-3">
        <!-- Option 1: Direct Lyon 1 CAS Login (exact method of the previous Calendar app) -->
        <div class="bg-surface border border-border rounded-[28px] p-5 shadow-sm space-y-3.5">
          <div class="flex items-center justify-between gap-2">
            <span class="text-[11px] font-bold uppercase tracking-wider text-emerald-600 dark:text-emerald-400">
              Connexion directe · Lyon 1
            </span>
            <ShieldCheck size={16} class="text-emerald-500" />
          </div>

          <form onsubmit={submitDirectCasLogin} class="space-y-3">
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

            <label class="flex items-start gap-2.5 p-3 rounded-2xl bg-surface-elevated border border-border cursor-pointer">
              <input
                type="checkbox"
                bind:checked={enableMailInCas}
                class="mt-0.5 accent-black dark:accent-white"
              />
              <div class="min-w-0">
                <div class="text-xs font-bold flex items-center gap-1.5">
                  <Mail size={12} class="text-text-muted shrink-0" />
                  <span>Connecter aussi la messagerie Lyon 1</span>
                </div>
                <p class="text-[10px] text-text-muted mt-0.5 leading-snug">
                  Utilise tes mêmes identifiants SESAME sur <span class="font-mono">accesbv.univ-lyon1.fr</span> (chiffrés dans Android Keystore).
                </p>
              </div>
            </label>

            <button
              type="submit"
              class="w-full py-3.5 rounded-full bg-primary text-primary-fg text-sm font-bold flex items-center justify-center gap-2 active:scale-[0.98] transition-transform shadow-md"
            >
              <span>Se connecter via Lyon 1</span>
              <ArrowRight size={16} />
            </button>
          </form>

          <p class="text-[10px] text-text-faint text-center leading-relaxed">
            Connexion directe HTTPS vers <span class="font-mono">cas.univ-lyon1.fr</span> depuis ton téléphone. Zéro serveur tiers.
          </p>
        </div>

        <!-- Secondary Options: Manual Links or WebView CAS -->
        <div class="bg-surface border border-border rounded-[24px] p-3.5 shadow-sm flex items-center justify-between gap-2">
          <button
            type="button"
            onclick={() => {
              errorMsg = null;
              manualStep = 1;
              mode = 'manual';
            }}
            class="flex-1 py-2 px-3 rounded-full bg-surface-elevated border border-border text-xs font-bold active:scale-95 transition-transform inline-flex items-center justify-center gap-1.5"
          >
            <Link2 size={13} />
            <span>Coller un lien ADE</span>
          </button>
          <button
            type="button"
            onclick={launchOneClickCas}
            class="py-2 px-3 rounded-full bg-surface-elevated border border-border text-xs font-semibold text-text-muted active:scale-95 transition-transform"
          >
            Portail Web
          </button>
        </div>
      </div>

    {:else if mode === 'cas_loading'}
      <div class="bg-surface border border-border rounded-[28px] p-7 text-center space-y-4 shadow-sm">
        <div class="w-12 h-12 rounded-full bg-surface-elevated mx-auto flex items-center justify-center">
          <Loader2 size={24} class="animate-spin text-text" />
        </div>
        <div>
          <div class="text-sm font-bold">{statusText}</div>
          <p class="text-xs text-text-muted mt-1">
            Chiffrement Android Keystore et synchronisation initiale.
          </p>
        </div>
      </div>

    {:else if mode === 'manual'}
      <div class="bg-surface border border-border rounded-[28px] p-5 shadow-sm space-y-4">
        <div class="flex items-center justify-between">
          <button
            type="button"
            onclick={() => {
              errorMsg = null;
              if (manualStep > 1) manualStep = (manualStep - 1) as 1 | 2;
              else mode = 'choose';
            }}
            class="inline-flex items-center gap-1 text-xs font-semibold text-text-muted hover:text-text"
          >
            <ArrowLeft size={14} />
            <span>Retour</span>
          </button>
          <span class="text-[11px] font-bold px-2.5 py-0.5 rounded-full bg-surface-elevated text-text-muted">
            Étape {manualStep} / 3
          </span>
        </div>

        {#if manualStep === 1}
          <div class="space-y-3">
            <h2 class="text-sm font-bold">1. Lien iCal ADE (Emploi du temps)</h2>
            <p class="text-xs text-text-muted leading-relaxed">
              Sur <strong>ADE Lyon 1</strong>, clique sur l’icône <em>Exporter / URL iCal</em> de ton groupe et colle l’adresse <span class="font-mono">https://edt.univ-lyon1.fr/...</span> ci-dessous (facultatif).
            </p>
            <input
              type="url"
              bind:value={adeUrlInput}
              placeholder="https://edt.univ-lyon1.fr/jsp/custom/modules/plannings/anonymous_cal.jsp?..."
              class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border text-xs font-mono outline-none focus:border-text/40"
            />
            <div class="flex items-center justify-between gap-2 pt-1">
              <label class="inline-flex items-center gap-1.5 text-[11px] font-semibold text-text-muted cursor-pointer hover:text-text">
                <FileUp size={13} />
                <span>Ou importer un .ics</span>
                <input type="file" accept=".ics,text/calendar" onchange={handleIcsFileUpload} class="hidden" />
              </label>
              <button
                type="button"
                onclick={validateStep1AndNext}
                class="px-5 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold inline-flex items-center gap-1.5 active:scale-95"
              >
                <span>Suivant</span>
                <ArrowRight size={14} />
              </button>
            </div>
          </div>

        {:else if manualStep === 2}
          <div class="space-y-3">
            <h2 class="text-sm font-bold">2. Lien RSS Tomuss (Notes)</h2>
            <p class="text-xs text-text-muted leading-relaxed">
              Sur <strong>tomuss.univ-lyon1.fr</strong>, copie ton lien <em>Flux RSS</em> personnel et colle-le ci-dessous (facultatif).
            </p>
            <input
              type="url"
              bind:value={tomussRssInput}
              placeholder="https://tomuss.univ-lyon1.fr/.../rss..."
              class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border text-xs font-mono outline-none focus:border-text/40"
            />
            <div class="flex justify-end pt-1">
              <button
                type="button"
                onclick={validateStep2AndNext}
                class="px-5 py-2.5 rounded-full bg-primary text-primary-fg text-xs font-bold inline-flex items-center gap-1.5 active:scale-95"
              >
                <span>Vérifier</span>
                <ArrowRight size={14} />
              </button>
            </div>
          </div>

        {:else}
          <div class="space-y-3">
            <h2 class="text-sm font-bold">3. Prêt pour la synchronisation</h2>
            <div class="p-3 rounded-2xl bg-surface-elevated border border-border text-xs space-y-1.5">
              <div class="flex items-center justify-between">
                <span class="text-text-muted">Agenda ADE</span>
                <span class="font-bold {adeUrlInput.trim() ? 'text-emerald-500' : 'text-text-faint'}">
                  {adeUrlInput.trim() ? 'Configuré' : 'Non renseigné'}
                </span>
              </div>
              <div class="flex items-center justify-between">
                <span class="text-text-muted">Notes Tomuss (RSS)</span>
                <span class="font-bold {tomussRssInput.trim() ? 'text-emerald-500' : 'text-text-faint'}">
                  {tomussRssInput.trim() ? 'Configuré' : 'Non renseigné'}
                </span>
              </div>
            </div>
            <button
              type="button"
              onclick={submitManualConfig}
              class="w-full py-3 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center justify-center gap-2 active:scale-95 shadow-md"
            >
              <span>Enregistrer et synchroniser</span>
              <ArrowRight size={15} />
            </button>
          </div>
        {/if}
      </div>

    {:else if statusSummary}
      <div class="bg-surface border border-border rounded-[28px] p-5 space-y-4 shadow-sm">
        <div class="flex items-center gap-3">
          <div class="w-10 h-10 rounded-full bg-emerald-500/15 text-emerald-500 flex items-center justify-center shrink-0">
            <CheckCircle2 size={22} />
          </div>
          <div class="min-w-0">
            <div class="text-sm font-bold">LaDouapp est prête !</div>
            <div class="text-xs text-text-muted">{statusSummary.message}</div>
          </div>
        </div>

        <div class="p-3 rounded-2xl bg-surface-elevated border border-border text-xs space-y-1.5">
          {#if statusSummary.detectedFormation || statusSummary.detectedGroup}
            <div class="flex items-center justify-between gap-2">
              <span class="text-text-muted shrink-0">Classe / Groupe</span>
              <span class="font-bold text-right truncate">
                {[statusSummary.detectedFormation, statusSummary.detectedGroup].filter(Boolean).join(' · ')}
              </span>
            </div>
          {/if}
          <div class="flex items-center justify-between">
            <span class="text-text-muted">Agenda ADE</span>
            <span class="font-bold {statusSummary.hasAde ? 'text-emerald-500' : 'text-amber-500'}">
              {statusSummary.hasAde ? `${statusSummary.adeEventsCount} cours` : 'Non détecté (compléter en manuel)'}
            </span>
          </div>
          {#if !statusSummary.hasAde && statusSummary.adeDiagnostic}
            <p class="text-[10px] text-text-muted">
              Diagnostic ADE : {statusSummary.adeDiagnostic}
            </p>
          {/if}
          <div class="flex items-center justify-between">
            <span class="text-text-muted">Notes Tomuss</span>
            <span class="font-bold {statusSummary.hasTomuss ? 'text-emerald-500' : 'text-text-faint'}">
              {statusSummary.hasTomuss ? 'Synchronisé' : 'Non détecté'}
            </span>
          </div>
          <div class="flex items-center justify-between">
            <span class="text-text-muted">Messagerie Lyon 1</span>
            <span class="font-bold {statusSummary.mailConnected ? 'text-emerald-500' : 'text-text-muted'}">
              {statusSummary.mailConnected ? 'Connectée (IMAP/TLS)' : 'Optionnelle'}
            </span>
          </div>
          {#if statusSummary.mailError}
            <p class="text-[10px] text-amber-500 pt-1">{statusSummary.mailError}</p>
          {/if}
        </div>

        <button
          type="button"
          onclick={() => onDone?.()}
          class="w-full py-3.5 rounded-full bg-primary text-primary-fg text-sm font-bold flex items-center justify-center gap-2 active:scale-[0.98] transition-transform shadow-md"
        >
          <span>Ouvrir LaDouapp</span>
          <ArrowRight size={16} />
        </button>

        {#if !statusSummary.hasAde}
          <button
            type="button"
            onclick={() => {
              errorMsg = null;
              manualStep = 1;
              mode = 'manual';
            }}
            class="w-full py-2.5 rounded-full bg-surface-elevated border border-border text-xs font-bold flex items-center justify-center gap-1.5 active:scale-95 transition-transform"
          >
            <Link2 size={13} />
            <span>Coller mon lien ADE manuellement</span>
          </button>
        {/if}
      </div>
    {/if}

    <div class="px-2 space-y-1 text-center text-[10px] text-text-faint leading-relaxed">
      <p>Application étudiante non officielle, non affiliée à l’Université Lyon 1.</p>
      <p>100 % locale et open-source : vos données ne quittent jamais votre téléphone.</p>
      <p>Seul l’emploi du temps officiel sur ADE fait foi.</p>
    </div>
  </div>
</div>
