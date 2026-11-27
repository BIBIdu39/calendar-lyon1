<script lang="ts">
  import { mailStore } from '$lib/mail/mailStore.svelte';
  import {
    Mail,
    Lock,
    Eye,
    EyeOff,
    Loader2,
    RefreshCw,
    Search,
    X,
    LogOut,
    ChevronRight,
    AlertCircle,
    ArrowLeft
  } from 'lucide-svelte';

  let hostInput = $state(mailStore.host || 'accesbv.univ-lyon1.fr');
  let portInput = $state(String(mailStore.port || 993));
  let usernameInput = $state(mailStore.username || '');
  let passwordInput = $state('');
  let showPassword = $state(false);
  let showAdvanced = $state(false);

  let filteredMessages = $derived.by(() => {
    const q = mailStore.searchQuery.trim().toLowerCase();
    if (!q) return mailStore.messages;
    return mailStore.messages.filter(
      (m) =>
        m.subject.toLowerCase().includes(q) ||
        m.from.toLowerCase().includes(q) ||
        m.snippet.toLowerCase().includes(q)
    );
  });

  async function handleConnect(e: Event) {
    e.preventDefault();
    const res = await mailStore.configure(
      hostInput.trim(),
      parseInt(portInput, 10) || 993,
      usernameInput.trim(),
      passwordInput
    );
    passwordInput = '';
    if (res.ok) {
      showAdvanced = false;
    }
  }

  function formatMailDate(iso: string): string {
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return '';
      return d.toLocaleDateString('fr-FR', { day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit' });
    } catch {
      return '';
    }
  }
</script>

<div class="flex-1 flex flex-col overflow-hidden">
  {#if !mailStore.configured}
    <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pb-28 flex items-center justify-center">
      <div class="w-full max-w-sm rounded-[28px] bg-surface border border-border p-5 shadow-sm space-y-4 my-auto">
        <div class="flex items-center gap-3">
          <div class="w-11 h-11 rounded-2xl bg-primary text-primary-fg flex items-center justify-center shrink-0">
            <Mail size={20} />
          </div>
          <div>
            <h2 class="text-sm font-bold">Messagerie Lyon 1 (Optionnelle)</h2>
            <p class="text-[11px] text-text-muted">
              Connexion directe IMAP/TLS chiffrée. Tu peux utiliser Agenda + Notes sans activer les mails.
            </p>
          </div>
        </div>

        {#if mailStore.error}
          <div class="p-3 rounded-2xl bg-rose-500/10 border border-rose-500/25 text-rose-500 text-xs flex items-start gap-2">
            <AlertCircle size={14} class="shrink-0 mt-0.5" />
            <span>{mailStore.error}</span>
          </div>
        {/if}

        <form onsubmit={handleConnect} class="space-y-3">
          <div class="space-y-1">
            <label for="mail-user" class="text-[11px] font-bold uppercase tracking-wider text-text-muted pl-1">
              Identifiant étudiant
            </label>
            <input
              id="mail-user"
              type="text"
              bind:value={usernameInput}
              required
              autocapitalize="none"
              spellcheck="false"
              placeholder="ex: p2401234"
              class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border text-xs font-medium outline-none focus:border-text/40"
            />
          </div>

          <div class="space-y-1">
            <label for="mail-pass" class="text-[11px] font-bold uppercase tracking-wider text-text-muted pl-1">
              Mot de passe messagerie
            </label>
            <div class="relative">
              <input
                id="mail-pass"
                type={showPassword ? 'text' : 'password'}
                bind:value={passwordInput}
                required
                placeholder="••••••••••••"
                class="w-full px-3.5 py-2.5 pr-10 rounded-2xl bg-surface-elevated border border-border text-xs font-medium outline-none focus:border-text/40"
              />
              <button
                type="button"
                onclick={() => (showPassword = !showPassword)}
                class="absolute right-2.5 top-1/2 -translate-y-1/2 p-1 text-text-muted"
                aria-label="Afficher le mot de passe"
              >
                {#if showPassword}
                  <EyeOff size={15} />
                {:else}
                  <Eye size={15} />
                {/if}
              </button>
            </div>
          </div>

          <button
            type="button"
            onclick={() => (showAdvanced = !showAdvanced)}
            class="text-[11px] font-semibold text-text-muted hover:text-text"
          >
            {showAdvanced ? 'Masquer serveur IMAP' : 'Paramètres serveur IMAP (accesbv.univ-lyon1.fr:993)'}
          </button>

          {#if showAdvanced}
            <div class="grid grid-cols-3 gap-2">
              <input
                type="text"
                bind:value={hostInput}
                placeholder="accesbv.univ-lyon1.fr"
                class="col-span-2 px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-mono"
              />
              <input
                type="number"
                bind:value={portInput}
                placeholder="993"
                class="px-3 py-2 rounded-xl bg-surface-elevated border border-border text-xs font-mono text-center"
              />
            </div>
          {/if}

          <button
            type="submit"
            disabled={mailStore.loading}
            class="w-full py-3 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center justify-center gap-2 active:scale-[0.98] disabled:opacity-50 shadow-md"
          >
            {#if mailStore.loading}
              <Loader2 size={15} class="animate-spin" />
              <span>Connexion IMAP/TLS…</span>
            {:else}
              <span>Connecter ma boîte mail</span>
            {/if}
          </button>
        </form>

        <div class="flex items-center justify-center gap-1.5 text-[10px] text-text-faint text-center">
          <Lock size={11} class="text-emerald-500 shrink-0" />
          <span>Identifiants stockés uniquement dans Android Keystore (AES-256).</span>
        </div>
      </div>
    </div>

  {:else if mailStore.selectedMessage}
    <!-- Message Reader View -->
    {@const msg = mailStore.selectedMessage}
    <div class="flex-1 flex flex-col overflow-hidden px-5 pb-24">
      <div class="flex items-center justify-between gap-2 pb-3 shrink-0">
        <button
          type="button"
          onclick={() => (mailStore.selectedMessage = null)}
          class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface border border-border text-xs font-bold active:scale-95"
        >
          <ArrowLeft size={14} />
          <span>Boîte de réception</span>
        </button>
        <span class="text-[11px] text-text-muted tabular-nums">{formatMailDate(msg.dateIso)}</span>
      </div>

      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll rounded-[24px] bg-surface border border-border p-4 space-y-3 shadow-sm">
        <div>
          <h2 class="text-base font-bold leading-snug">{msg.subject}</h2>
          <div class="text-xs text-text-muted mt-1">{msg.from}</div>
        </div>
        <div class="pt-3 border-t border-border-subtle text-xs leading-relaxed whitespace-pre-wrap break-words select-text">
          {msg.body || msg.snippet || '(Message vide)'}
        </div>
      </div>
    </div>

  {:else}
    <!-- Inbox List -->
    <div class="px-5 pb-2.5 flex items-center gap-2 shrink-0">
      <div class="relative flex-1">
        <Search size={14} class="absolute left-3.5 top-1/2 -translate-y-1/2 text-text-faint pointer-events-none" />
        <input
          type="text"
          bind:value={mailStore.searchQuery}
          placeholder="Rechercher un mail…"
          class="w-full h-9 pl-9 pr-8 rounded-full bg-surface border border-border text-xs outline-none focus:border-text/40"
        />
        {#if mailStore.searchQuery}
          <button
            type="button"
            onclick={() => (mailStore.searchQuery = '')}
            class="absolute right-3 top-1/2 -translate-y-1/2 text-text-faint"
          >
            <X size={13} />
          </button>
        {/if}
      </div>

      <button
        type="button"
        onclick={() => mailStore.syncMail()}
        disabled={mailStore.loading}
        title="Actualiser les mails"
        class="w-9 h-9 rounded-full bg-surface border border-border flex items-center justify-center shrink-0 active:scale-95 disabled:opacity-50"
      >
        <RefreshCw size={15} class={mailStore.loading ? 'animate-spin' : ''} />
      </button>

      <button
        type="button"
        onclick={() => mailStore.disconnect()}
        title="Déconnecter les mails"
        class="w-9 h-9 rounded-full bg-rose-500/12 text-rose-500 flex items-center justify-center shrink-0 active:scale-95"
      >
        <LogOut size={15} />
      </button>
    </div>

    {#if mailStore.error}
      <div class="mx-5 mb-2 px-3 py-2 rounded-2xl bg-rose-500/10 border border-rose-500/25 text-rose-500 text-xs flex items-center justify-between gap-2 shrink-0">
        <span class="truncate">{mailStore.error}</span>
        <button type="button" onclick={() => (mailStore.error = null)}>
          <X size={13} />
        </button>
      </div>
    {/if}

    <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 pb-28 space-y-2">
      {#if filteredMessages.length === 0}
        <div class="rounded-[24px] bg-surface border border-border p-7 text-center text-xs text-text-muted">
          Aucun message en cache local.
        </div>
      {:else}
        {#each filteredMessages as msg (msg.uid)}
          {@const isRead = mailStore.isMessageRead(msg)}
          <button
            type="button"
            onclick={() => mailStore.openMessage(msg)}
            class="w-full text-left rounded-[20px] bg-surface border border-border p-3.5 shadow-sm flex items-center justify-between gap-3 active:scale-[0.98] transition-transform"
          >
            <div class="min-w-0 flex-1 space-y-1">
              <div class="flex items-center justify-between gap-2">
                <div class="flex items-center gap-2 min-w-0">
                  {#if !isRead}
                    <span class="w-2 h-2 rounded-full bg-blue-500 shrink-0"></span>
                  {/if}
                  <span class="text-xs truncate {isRead ? 'font-medium text-text-muted' : 'font-bold text-text'}">
                    {msg.from}
                  </span>
                </div>
                <span class="text-[10px] text-text-faint shrink-0 tabular-nums">
                  {formatMailDate(msg.dateIso)}
                </span>
              </div>
              <div class="text-xs truncate {isRead ? 'font-semibold' : 'font-extrabold'}">
                {msg.subject}
              </div>
              {#if msg.snippet}
                <div class="text-[11px] text-text-muted truncate">{msg.snippet}</div>
              {/if}
            </div>
            <ChevronRight size={15} class="text-text-faint shrink-0" />
          </button>
        {/each}
      {/if}
    </div>
  {/if}
</div>
