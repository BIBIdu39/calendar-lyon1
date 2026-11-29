<script lang="ts">
  import { mailStore } from '$lib/mail/mailStore.svelte';
  import { notesStore } from '$lib/notes/notesStore.svelte';
  import { nativeBridge } from '$lib/native-bridge';
  import { registerBackHandler } from '$lib/back-handler';
  import { sanitizePlainText, tokenizeTextWithSafeLinks } from '$lib/security/sanitize';
  import type { MailMessage } from '$lib/mail/types';
  import { onMount } from 'svelte';
  import PullToRefresh from '$lib/components/PullToRefresh.svelte';
  import {
    Mail,
    Lock,
    Eye,
    EyeOff,
    Loader2,
    Search,
    X,
    LogOut,
    AlertCircle,
    ArrowLeft,
    MoreVertical,
    CheckCheck,
    PenLine,
    Send,
    SendHorizontal,
    Inbox,
    Reply,
    Check
  } from 'lucide-svelte';

  function haptic(kind: 'light' | 'medium' | 'selection' = 'light') {
    if (notesStore.hapticsEnabled) {
      nativeBridge.haptic(kind);
    }
  }

  onMount(() => {
    return registerBackHandler(60, () => {
      if (showCompose) {
        showCompose = false;
        return true;
      }
      if (showOverflowMenu) {
        showOverflowMenu = false;
        return true;
      }
      if (mailStore.selectedMessage) {
        mailStore.selectedMessage = null;
        return true;
      }
      if (mailStore.activeFolder === 'sent') {
        mailStore.activeFolder = 'inbox';
        return true;
      }
      return false;
    });
  });

  type MailCategory = 'cours' | 'campus' | 'admin' | null;
  type MailFilter = 'all' | 'unread' | 'cours' | 'campus' | 'admin';

  let hostInput = $state(mailStore.host || 'accesbv.univ-lyon1.fr');
  let portInput = $state(String(mailStore.port || 993));
  let usernameInput = $state(mailStore.username || '');
  let passwordInput = $state('');
  let showPassword = $state(false);
  let showAdvanced = $state(false);

  let activeFilter = $state<MailFilter>('all');
  let showOverflowMenu = $state(false);

  // Compose & Reply states
  let showCompose = $state(false);
  let composeTo = $state('');
  let composeSubject = $state('');
  let composeBody = $state('');
  let composeFrom = $state('');
  let showFromEditor = $state(false);
  let composeError = $state<string | null>(null);
  let sentSuccessToast = $state(false);
  let toastTimer: ReturnType<typeof setTimeout> | null = null;

  const filterChips: { key: MailFilter; label: string }[] = [
    { key: 'all', label: 'Tous' },
    { key: 'unread', label: 'Non lus' },
    { key: 'cours', label: 'Cours / Profs' },
    { key: 'campus', label: 'Campus' },
    { key: 'admin', label: 'Administration' }
  ];

  const AVATAR_PALETTES = [
    'bg-purple-200/85 text-purple-800 dark:bg-purple-500/25 dark:text-purple-200',
    'bg-emerald-200/80 text-emerald-800 dark:bg-emerald-500/25 dark:text-emerald-200',
    'bg-sky-200/85 text-sky-800 dark:bg-sky-500/25 dark:text-sky-200',
    'bg-amber-200/85 text-amber-800 dark:bg-amber-500/25 dark:text-amber-200',
    'bg-rose-200/85 text-rose-800 dark:bg-rose-500/25 dark:text-rose-200',
    'bg-indigo-200/85 text-indigo-800 dark:bg-indigo-500/25 dark:text-indigo-200'
  ];

  function categorizeMail(msg: MailMessage): MailCategory {
    const haystack = `${msg.from} ${msg.subject} ${msg.snippet}`.toLowerCase();
    if (
      /\b(situation\.campus|campus|\[etudiants\]|\[étudiants\]|\[pr[eé]sident\]|crous|suaps|bde|association|conf[eé]rence|enqu[eê]te|biblioth[eè]que|bu\s+sciences|[eé]v[eé]nement)\b/i.test(
        haystack
      )
    ) {
      return 'campus';
    }
    if (
      /\b(scolarit[eé]|inscription|bourse|attestation|certificat|convention|stage|secr[eé]tariat|administrat|izly|carte\s+[eé]tudiant|paiement|relev[eé]\s+de\s+notes|dipl[oô]me)\b/i.test(
        haystack
      )
    ) {
      return 'admin';
    }
    if (
      /\b(moodle|tomuss|ade|emploi\s+du\s+temps|cours|tp\b|td\b|cm\b|ds\b|sa[eé]|examen|partiel|note|rendu|devoir|enseignant|professeur|iut|d[eé]partement|univ-lyon1\.fr)\b/i.test(
        haystack
      )
    ) {
      return 'cours';
    }
    return null;
  }

  function categoryBadgeLabel(cat: MailCategory): string {
    if (cat === 'campus') return 'Campus';
    if (cat === 'cours') return 'Cours';
    if (cat === 'admin') return 'Admin';
    return '';
  }

  function isMoodleOrSystemAvatar(msg: MailMessage): boolean {
    const text = `${msg.from} ${msg.subject}`.toLowerCase();
    return (
      text.includes('moodle') ||
      text.includes('mail delivery') ||
      text.includes('mailer-daemon') ||
      text.includes('undelivered mail')
    );
  }

  function getInitials(from: string): string {
    const clean = (from || '')
      .replace(/<[^>]+>/g, '')
      .replace(/["'()]/g, '')
      .trim();
    if (!clean) return '?';
    const localPart = clean.includes('@') ? clean.split('@')[0] : clean;
    const words = localPart.split(/[\s._-]+/).filter((w) => w.length > 0);
    if (words.length >= 2) {
      return `${words[0][0]}${words[1][0]}`.toUpperCase();
    }
    return localPart.slice(0, 2).toUpperCase();
  }

  function getAvatarPalette(from: string): string {
    let hash = 0;
    for (let i = 0; i < from.length; i++) {
      hash = from.charCodeAt(i) + ((hash << 5) - hash);
    }
    return AVATAR_PALETTES[Math.abs(hash) % AVATAR_PALETTES.length];
  }

  function formatLastUpdateSubtitle(): string {
    if (mailStore.activeFolder === 'sent') {
      if (mailStore.loadingSent) return 'Chargement des envoyés…';
      const count = mailStore.sentMessages.length;
      return count === 0
        ? 'Aucun message envoyé en cache'
        : `${count} message${count > 1 ? 's' : ''} envoyé${count > 1 ? 's' : ''}`;
    }
    if (mailStore.loading) return 'Mise à jour en cours…';
    if (!mailStore.lastSyncMs || mailStore.lastSyncMs <= 0) return 'Messagerie Lyon 1';
    const d = new Date(mailStore.lastSyncMs);
    return `Mis à jour à ${d.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' })}`;
  }

  function switchFolder(folder: 'inbox' | 'sent') {
    haptic();
    mailStore.activeFolder = folder;
    mailStore.selectedMessage = null;
    if (folder === 'sent') {
      mailStore.syncSentMails();
    }
  }

  function isSameCalendarDay(a: Date, b: Date): boolean {
    return (
      a.getFullYear() === b.getFullYear() &&
      a.getMonth() === b.getMonth() &&
      a.getDate() === b.getDate()
    );
  }

  function formatRowDate(iso: string): string {
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return '';
      const now = new Date();
      const yesterday = new Date(now);
      yesterday.setDate(now.getDate() - 1);
      const timeStr = d.toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' });
      if (isSameCalendarDay(d, yesterday)) {
        return `Hier, ${timeStr}`;
      }
      const dateStr = d.toLocaleDateString('fr-FR', { day: 'numeric', month: 'short' });
      return `${dateStr}, ${timeStr}`;
    } catch {
      return '';
    }
  }

  function getDateSectionLabel(iso: string): string {
    try {
      const d = new Date(iso);
      if (isNaN(d.getTime())) return 'Autres';
      const now = new Date();
      if (isSameCalendarDay(d, now)) return 'Aujourd’hui';
      const yesterday = new Date(now);
      yesterday.setDate(now.getDate() - 1);
      if (isSameCalendarDay(d, yesterday)) return 'Hier';
      const diffDays = Math.floor((now.getTime() - d.getTime()) / 86_400_000);
      if (diffDays < 7 && diffDays >= 0) return 'Cette semaine';
      const monthLabel = d.toLocaleDateString('fr-FR', { month: 'long', year: 'numeric' });
      return monthLabel.charAt(0).toUpperCase() + monthLabel.slice(1);
    } catch {
      return 'Autres';
    }
  }

  function extractEmailFromText(raw: string): string {
    const m = raw.match(/[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,}/i);
    return m ? m[0] : '';
  }

  function openNewCompose() {
    composeTo = '';
    composeSubject = '';
    composeBody = '';
    composeFrom = mailStore.fromAddress || (mailStore.username ? `${mailStore.username}@etu.univ-lyon1.fr` : '');
    composeError = null;
    showFromEditor = false;
    showCompose = true;
  }

  function openReplyCompose(msg: MailMessage) {
    haptic();
    const isSent = mailStore.activeFolder === 'sent';
    const replyEmail = isSent
      ? extractEmailFromText(msg.to || '')
      : msg.fromEmail || extractEmailFromText(msg.from);
    composeTo = replyEmail;
    composeSubject = /^re\s*:/i.test(msg.subject) ? msg.subject : `Re: ${msg.subject}`;
    composeBody = '';
    composeFrom = mailStore.fromAddress || (mailStore.username ? `${mailStore.username}@etu.univ-lyon1.fr` : '');
    composeError = null;
    showFromEditor = false;
    showCompose = true;
  }

  async function handleSendMail(e: Event) {
    e.preventDefault();
    composeError = null;
    if (!composeTo.trim()) {
      composeError = 'Indique une adresse e-mail de destinataire.';
      return;
    }
    const res = await mailStore.sendMail(
      composeTo.trim(),
      composeSubject.trim(),
      composeBody,
      composeFrom.trim()
    );
    if (!res.ok) {
      composeError = res.error || "Impossible d'envoyer le message.";
      return;
    }
    haptic('medium');
    showCompose = false;
    composeTo = '';
    composeSubject = '';
    composeBody = '';
    sentSuccessToast = true;
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      sentSuccessToast = false;
    }, 3000);
  }

  let filteredMessages = $derived.by(() => {
    const q = mailStore.searchQuery.trim().toLowerCase();
    const isSent = mailStore.activeFolder === 'sent';
    const sourceList = isSent ? mailStore.sentMessages : mailStore.messages;
    return sourceList.filter((m) => {
      if (!isSent) {
        if (activeFilter === 'unread' && mailStore.isMessageRead(m)) return false;
        if (activeFilter === 'cours' || activeFilter === 'campus' || activeFilter === 'admin') {
          if (categorizeMail(m) !== activeFilter) return false;
        }
      }
      if (q) {
        return (
          m.subject.toLowerCase().includes(q) ||
          m.from.toLowerCase().includes(q) ||
          (m.to || '').toLowerCase().includes(q) ||
          m.snippet.toLowerCase().includes(q)
        );
      }
      return true;
    });
  });

  let groupedMessages = $derived.by(() => {
    const groups: { label: string; items: MailMessage[] }[] = [];
    for (const msg of filteredMessages) {
      const label = getDateSectionLabel(msg.dateIso);
      const last = groups[groups.length - 1];
      if (last && last.label === label) {
        last.items.push(msg);
      } else {
        groups.push({ label, items: [msg] });
      }
    }
    return groups;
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
</script>

<div class="flex-1 flex flex-col overflow-hidden bg-background relative">
  {#if sentSuccessToast}
    <div class="absolute top-3 left-1/2 -translate-x-1/2 z-50 px-4 py-2 rounded-full bg-emerald-600 text-white text-xs font-bold shadow-xl flex items-center gap-1.5">
      <Check size={14} strokeWidth={2.8} />
      <span>Message envoyé !</span>
    </div>
  {/if}

  {#if !mailStore.configured}
    <header class="px-5 pt-4 pb-2 flex items-center justify-between shrink-0">
      <div>
        <h1 class="text-[26px] font-bold tracking-tight leading-tight">Mails</h1>
        <div class="text-xs text-text-muted mt-0.5">Messagerie Lyon 1</div>
      </div>
    </header>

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
    <!-- ================= MESSAGE READER VIEW ================= -->
    {@const msg = mailStore.selectedMessage}
    {@const isSent = mailStore.activeFolder === 'sent'}
    {@const peerLabel = isSent ? (msg.to || 'Destinataire') : msg.from}
    {@const cat = isSent ? null : categorizeMail(msg)}
    {@const isMoodle = !isSent && isMoodleOrSystemAvatar(msg)}
    {@const safeBodyTokens = tokenizeTextWithSafeLinks(
      sanitizePlainText(msg.body || msg.snippet || '(Message vide)') || '(Message vide)'
    )}
    <div class="flex-1 flex flex-col overflow-hidden bg-surface">
      <div class="px-5 pt-4 pb-3 flex items-center justify-between gap-2 border-b border-border-subtle shrink-0">
        <button
          type="button"
          onclick={() => {
            haptic();
            mailStore.selectedMessage = null;
          }}
          class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface-elevated border border-border text-xs font-bold active:scale-95"
        >
          <ArrowLeft size={14} />
          <span>{isSent ? 'Envoyés' : 'Mails'}</span>
        </button>
        <button
          type="button"
          onclick={() => openReplyCompose(msg)}
          class="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 shadow-sm"
        >
          <Reply size={14} />
          <span>{isSent ? 'Relancer' : 'Répondre'}</span>
        </button>
      </div>

      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll px-5 py-4 pb-32 space-y-4">
        <div class="flex items-start gap-3">
          {#if isMoodle}
            <div class="w-11 h-11 rounded-full bg-surface-elevated border border-border-subtle flex items-center justify-center shrink-0">
              <svg viewBox="0 0 32 32" class="w-6 h-6" aria-hidden="true">
                <path d="M5 23V14.5c0-2.1 1.4-3.5 3.4-3.5 1.5 0 2.6.7 3.2 1.8.8-1.1 2-1.8 3.5-1.8 2.4 0 3.9 1.5 3.9 4V23h-3.1v-7.2c0-1.3-.6-2.1-1.7-2.1-1.1 0-1.8.8-1.8 2.1V23H9.3v-7.2c0-1.3-.6-2.1-1.7-2.1-1.1 0-1.7.8-1.7 2.1V23H5z" fill="#ea7b15" />
                <path d="M3.5 11.2 11.2 8l6.8 2.9-6.8 2.8-7.7-2.5z" fill="#27272a" />
                <path d="M5.2 12v3.2" stroke="#27272a" stroke-width="1.3" stroke-linecap="round" />
              </svg>
            </div>
          {:else}
            <div class="w-11 h-11 rounded-full flex items-center justify-center text-sm font-semibold shrink-0 {getAvatarPalette(peerLabel)}">
              {getInitials(peerLabel)}
            </div>
          {/if}

          <div class="min-w-0 flex-1">
            <div class="flex items-center gap-2 flex-wrap">
              <span class="text-sm font-bold truncate">
                {isSent ? `À : ${peerLabel}` : peerLabel}
              </span>
              {#if cat}
                <span class="px-1.5 py-0.5 rounded-md bg-blue-500/15 text-blue-600 dark:text-blue-400 text-[10px] font-semibold">
                  {categoryBadgeLabel(cat)}
                </span>
              {/if}
            </div>
            <div class="text-[11px] text-text-muted mt-0.5 tabular-nums">
              {formatRowDate(msg.dateIso)}
              {#if !isSent && msg.fromEmail && msg.fromEmail !== msg.from}
                · {msg.fromEmail}
              {/if}
            </div>
            <h2 class="text-base font-bold leading-snug mt-1.5">{msg.subject}</h2>
          </div>
        </div>

        <div class="pt-3 border-t border-border-subtle text-[13.5px] leading-relaxed whitespace-pre-wrap break-words select-text text-text/90">
          {#each safeBodyTokens as token}
            {#if token.type === 'link'}
              <button
                type="button"
                onclick={() => nativeBridge.openExternalUrl(token.href)}
                class="inline text-left text-blue-600 dark:text-blue-400 underline break-all hover:opacity-80"
              >
                {token.label}
              </button>
            {:else}
              {token.value}
            {/if}
          {/each}
        </div>
      </div>
    </div>

  {:else}
    <!-- ================= MAILS INBOX / SENT HEADER ================= -->
    {@const isSentFolder = mailStore.activeFolder === 'sent'}
    <header class="px-5 pt-4 pb-2.5 flex items-start justify-between gap-3 shrink-0 relative z-20">
      <div class="min-w-0">
        <div class="flex items-center gap-2">
          <h1 class="text-[26px] font-bold tracking-tight leading-tight">
            {isSentFolder ? 'Envoyés' : 'Mails'}
          </h1>
          {#if isSentFolder}
            <button
              type="button"
              onclick={() => switchFolder('inbox')}
              class="px-2.5 py-1 rounded-full bg-surface-elevated border border-border text-[11px] font-semibold text-text-muted hover:text-text inline-flex items-center gap-1 active:scale-95"
            >
              <ArrowLeft size={12} />
              <span>Réception</span>
            </button>
          {/if}
        </div>
        <div class="text-xs text-text-muted mt-0.5 flex items-center gap-1.5">
          {#if isSentFolder ? mailStore.loadingSent : mailStore.loading}
            <Loader2 size={11} class="animate-spin shrink-0" />
          {/if}
          <span>{formatLastUpdateSubtitle()}</span>
        </div>
      </div>

      <div class="flex items-center gap-1 pt-1 shrink-0">
        <div class="relative">
          <button
            type="button"
            onclick={() => {
              haptic();
              showOverflowMenu = !showOverflowMenu;
            }}
            title="Plus d'options"
            aria-label="Plus d'options"
            class="w-9 h-9 rounded-full flex items-center justify-center text-text hover:bg-surface-elevated active:scale-95 transition-all"
          >
            <MoreVertical size={20} strokeWidth={2} />
          </button>

          {#if showOverflowMenu}
            <button
              type="button"
              aria-label="Fermer le menu"
              onclick={() => (showOverflowMenu = false)}
              class="fixed inset-0 z-30"
            ></button>
            <div class="absolute right-0 top-10 w-56 rounded-2xl bg-surface border border-border shadow-xl py-1.5 z-40 text-xs">
              <button
                type="button"
                onclick={() => {
                  showOverflowMenu = false;
                  haptic();
                  openNewCompose();
                }}
                class="w-full px-3.5 py-2.5 text-left flex items-center gap-2.5 hover:bg-surface-elevated font-semibold"
              >
                <PenLine size={14} />
                <span>Nouveau message</span>
              </button>
              <button
                type="button"
                onclick={() => {
                  showOverflowMenu = false;
                  switchFolder(isSentFolder ? 'inbox' : 'sent');
                }}
                class="w-full px-3.5 py-2.5 text-left flex items-center gap-2.5 hover:bg-surface-elevated font-semibold"
              >
                {#if isSentFolder}
                  <Inbox size={14} />
                  <span>Boîte de réception</span>
                {:else}
                  <SendHorizontal size={14} />
                  <span>Messages envoyés</span>
                {/if}
              </button>
              {#if !isSentFolder}
                <button
                  type="button"
                  onclick={() => {
                    showOverflowMenu = false;
                    haptic();
                    mailStore.markAllAsRead();
                  }}
                  class="w-full px-3.5 py-2.5 text-left flex items-center gap-2.5 hover:bg-surface-elevated font-semibold"
                >
                  <CheckCheck size={14} />
                  <span>Tout marquer comme lu</span>
                </button>
              {/if}
              <div class="my-1 border-t border-border-subtle"></div>
              <button
                type="button"
                onclick={() => {
                  showOverflowMenu = false;
                  haptic('medium');
                  mailStore.disconnect();
                }}
                class="w-full px-3.5 py-2.5 text-left flex items-center gap-2.5 hover:bg-rose-500/10 text-rose-500 font-semibold"
              >
                <LogOut size={14} />
                <span>Déconnecter la boîte mail</span>
              </button>
            </div>
          {/if}
        </div>
      </div>
    </header>

    <!-- ================= SEARCH BAR ================= -->
    <div class="px-5 pb-3 shrink-0">
      <div class="relative">
        <Search size={16} class="absolute left-3.5 top-1/2 -translate-y-1/2 text-text-muted pointer-events-none" />
        <input
          type="text"
          bind:value={mailStore.searchQuery}
          placeholder={isSentFolder ? 'Rechercher un message envoyé...' : 'Rechercher un mail...'}
          class="w-full h-10 pl-10 pr-9 rounded-full bg-surface-elevated/80 border border-border text-[13.5px] placeholder:text-text-muted outline-none focus:border-text/30 transition-colors"
        />
        {#if mailStore.searchQuery}
          <button
            type="button"
            onclick={() => (mailStore.searchQuery = '')}
            aria-label="Effacer la recherche"
            class="absolute right-3 top-1/2 -translate-y-1/2 text-text-muted hover:text-text"
          >
            <X size={15} />
          </button>
        {/if}
      </div>
    </div>

    <!-- ================= CATEGORY FILTER CHIPS (Inbox only) ================= -->
    {#if !isSentFolder}
      <div class="px-5 pb-3 flex items-center gap-2 overflow-x-auto no-scrollbar shrink-0">
        {#each filterChips as chip}
          {@const isSelected = activeFilter === chip.key}
          <button
            type="button"
            onclick={() => {
              haptic('selection');
              activeFilter = chip.key;
            }}
            class="px-3.5 py-1.5 rounded-full text-[12.5px] shrink-0 transition-all active:scale-95 {isSelected
              ? chip.key === 'all'
                ? 'bg-text/12 text-text font-semibold border border-transparent'
                : 'bg-blue-500/18 text-blue-600 dark:text-blue-400 font-semibold border border-transparent'
              : 'bg-transparent text-text/85 font-medium border border-border'}"
          >
            {chip.label}
          </button>
        {/each}
      </div>
    {/if}

    {#if mailStore.error}
      <div class="mx-5 mb-2.5 px-3 py-2 rounded-2xl bg-rose-500/10 border border-rose-500/25 text-rose-500 text-xs flex items-center justify-between gap-2 shrink-0">
        <span class="truncate">{mailStore.error}</span>
        <button type="button" onclick={() => (mailStore.error = null)} aria-label="Fermer l'erreur">
          <X size={13} />
        </button>
      </div>
    {/if}

    <!-- ================= GROUPED INBOX / SENT LIST WITH PULL-TO-REFRESH ================= -->
    <PullToRefresh
      refreshing={isSentFolder ? mailStore.loadingSent : mailStore.loading}
      onRefresh={() => (isSentFolder ? mailStore.syncSentMails() : mailStore.syncMail())}
      class="pb-32"
    >
      {#if groupedMessages.length === 0}
        <div class="mx-5 mt-4 rounded-[24px] bg-surface border border-border p-8 text-center space-y-2">
          {#if isSentFolder}
            <SendHorizontal size={24} class="mx-auto text-text-faint" />
          {:else}
            <Mail size={24} class="mx-auto text-text-faint" />
          {/if}
          <div class="text-sm font-bold">
            {#if mailStore.searchQuery || (!isSentFolder && activeFilter !== 'all')}
              Aucun mail correspondant
            {:else if isSentFolder}
              Aucun message envoyé
            {:else}
              Aucun message en cache local
            {/if}
          </div>
          <p class="text-xs text-text-muted">
            {#if mailStore.searchQuery || (!isSentFolder && activeFilter !== 'all')}
              Essaie un autre filtre ou mot-clé.
            {:else if isSentFolder}
              Glisse vers le bas pour synchroniser tes messages envoyés.
            {:else}
              Glisse vers le bas pour actualiser ta boîte de réception.
            {/if}
          </p>
        </div>
      {:else}
        {#each groupedMessages as group (group.label)}
          <div class="px-5 py-1.5 text-xs font-medium text-text-muted bg-surface-elevated/75 border-y border-border-subtle">
            {group.label}
          </div>

          <div class="bg-surface divide-y divide-border-subtle">
            {#each group.items as msg (msg.uid)}
              {@const isRead = isSentFolder ? true : mailStore.isMessageRead(msg)}
              {@const peerLabel = isSentFolder ? (msg.to || 'Destinataire') : msg.from}
              {@const cat = isSentFolder ? null : categorizeMail(msg)}
              {@const isMoodle = !isSentFolder && isMoodleOrSystemAvatar(msg)}

              <button
                type="button"
                onclick={() => {
                  haptic();
                  mailStore.openMessage(msg);
                }}
                class="w-full text-left px-5 py-3.5 flex items-start gap-3.5 active:bg-surface-elevated/80 transition-colors"
              >
                {#if isMoodle}
                  <div class="w-11 h-11 rounded-full bg-surface-elevated border border-border-subtle flex items-center justify-center shrink-0 mt-0.5">
                    <svg viewBox="0 0 32 32" class="w-6 h-6" aria-hidden="true">
                      <path d="M5 23V14.5c0-2.1 1.4-3.5 3.4-3.5 1.5 0 2.6.7 3.2 1.8.8-1.1 2-1.8 3.5-1.8 2.4 0 3.9 1.5 3.9 4V23h-3.1v-7.2c0-1.3-.6-2.1-1.7-2.1-1.1 0-1.8.8-1.8 2.1V23H9.3v-7.2c0-1.3-.6-2.1-1.7-2.1-1.1 0-1.7.8-1.7 2.1V23H5z" fill="#ea7b15" />
                      <path d="M3.5 11.2 11.2 8l6.8 2.9-6.8 2.8-7.7-2.5z" fill="#27272a" />
                      <path d="M5.2 12v3.2" stroke="#27272a" stroke-width="1.3" stroke-linecap="round" />
                    </svg>
                  </div>
                {:else}
                  <div class="w-11 h-11 rounded-full flex items-center justify-center text-sm font-semibold shrink-0 mt-0.5 {getAvatarPalette(peerLabel)}">
                    {getInitials(peerLabel)}
                  </div>
                {/if}

                <div class="min-w-0 flex-1 space-y-0.5">
                  <div class="flex items-center justify-between gap-2">
                    <div class="flex items-center gap-1.5 min-w-0 flex-1">
                      {#if !isRead}
                        <span class="w-2 h-2 rounded-full bg-blue-500 shrink-0"></span>
                      {/if}
                      <span class="text-[14px] truncate {isRead ? 'font-normal text-text/90' : 'font-semibold text-text'}">
                        {isSentFolder ? `À : ${peerLabel}` : peerLabel}
                      </span>
                      {#if cat && (activeFilter === 'all' || activeFilter === 'unread')}
                        <span class="px-1.5 py-0.5 rounded-md bg-blue-500/15 text-blue-600 dark:text-blue-400 text-[10px] font-semibold shrink-0 leading-none">
                          {categoryBadgeLabel(cat)}
                        </span>
                      {/if}
                    </div>
                    <span class="text-[11.5px] text-text-muted shrink-0 tabular-nums">
                      {formatRowDate(msg.dateIso)}
                    </span>
                  </div>

                  <div class="text-[13.5px] leading-snug truncate {isRead ? 'font-semibold text-text/90' : 'font-bold text-text'}">
                    {msg.subject}
                  </div>

                  {#if msg.snippet}
                    <div class="text-[12.5px] text-text-muted truncate">
                      {msg.snippet}
                    </div>
                  {/if}
                </div>
              </button>
            {/each}
          </div>
        {/each}
        {#if !isSentFolder && mailStore.hasMoreOlder && mailStore.messages.length > 0}
          <div class="px-5 pt-4 pb-2 flex justify-center">
            <button
              type="button"
              disabled={mailStore.loadingOlder}
              onclick={() => {
                haptic();
                mailStore.loadOlderMails();
              }}
              class="px-5 py-2.5 rounded-full bg-surface border border-border text-xs font-bold text-text inline-flex items-center gap-2 shadow-sm active:scale-95 transition-transform disabled:opacity-60"
            >
              {#if mailStore.loadingOlder}
                <Loader2 size={14} class="animate-spin" />
                <span>Chargement des anciens mails…</span>
              {:else}
                <span>Charger les mails plus anciens</span>
              {/if}
            </button>
          </div>
        {/if}
      {/if}
    </PullToRefresh>

    <!-- Floating Compose Button -->
    <button
      type="button"
      onclick={() => {
        haptic();
        openNewCompose();
      }}
      aria-label="Nouveau message"
      title="Nouveau message"
      class="absolute bottom-[82px] right-5 z-20 h-12 px-4 rounded-full bg-primary text-primary-fg shadow-xl flex items-center gap-2 text-xs font-bold active:scale-95 transition-transform"
    >
      <PenLine size={16} strokeWidth={2.3} />
      <span>Nouveau</span>
    </button>
  {/if}

  <!-- ================= COMPOSE EMAIL MODAL ================= -->
  {#if showCompose}
    <button
      type="button"
      onclick={() => (showCompose = false)}
      aria-label="Fermer"
      class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-40"
    ></button>
    <div class="fixed inset-x-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl max-h-[92dvh] flex flex-col">
      <div class="w-10 h-1 rounded-full mx-auto mb-3.5 bg-text/20 shrink-0"></div>
      <div class="flex items-center justify-between gap-2 mb-3 shrink-0">
        <h2 class="text-base font-bold tracking-tight">Nouveau message</h2>
        <button
          type="button"
          onclick={() => (showCompose = false)}
          aria-label="Fermer"
          class="p-1.5 rounded-full bg-surface-elevated text-text-muted"
        >
          <X size={16} />
        </button>
      </div>

      {#if composeError}
        <div class="mb-3 p-3 rounded-2xl bg-rose-500/10 border border-rose-500/25 text-rose-500 text-xs flex items-start gap-2 shrink-0">
          <AlertCircle size={14} class="shrink-0 mt-0.5" />
          <span>{composeError}</span>
        </div>
      {/if}

      <form onsubmit={handleSendMail} class="space-y-2.5 text-xs overflow-y-auto no-scrollbar">
        <div class="flex items-center justify-between px-1">
          <span class="text-[11px] text-text-muted truncate">
            De : <strong class="text-text">{composeFrom || 'Adresse Lyon 1'}</strong>
          </span>
          <button
            type="button"
            onclick={() => (showFromEditor = !showFromEditor)}
            class="text-[11px] font-semibold text-blue-600 dark:text-blue-400 shrink-0 ml-2"
          >
            {showFromEditor ? 'Masquer' : 'Modifier'}
          </button>
        </div>

        {#if showFromEditor}
          <input
            type="email"
            bind:value={composeFrom}
            placeholder="prenom.nom@etu.univ-lyon1.fr"
            class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium"
          />
        {/if}

        <input
          type="email"
          multiple
          bind:value={composeTo}
          required
          autocapitalize="none"
          spellcheck="false"
          placeholder="À (ex: nom@univ-lyon1.fr)"
          class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium text-sm focus:border-text/40"
        />

        <input
          type="text"
          bind:value={composeSubject}
          required
          placeholder="Objet"
          class="w-full px-3.5 py-2.5 rounded-2xl bg-surface-elevated border border-border outline-none font-medium text-sm focus:border-text/40"
        />

        <textarea
          bind:value={composeBody}
          required
          rows="6"
          placeholder="Écris ton message…"
          class="w-full px-3.5 py-3 rounded-2xl bg-surface-elevated border border-border outline-none font-medium text-sm leading-relaxed resize-none focus:border-text/40"
        ></textarea>

        <div class="pt-1 flex gap-2">
          <button
            type="submit"
            disabled={mailStore.sending}
            class="flex-1 py-3 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center justify-center gap-2 active:scale-95 transition-transform shadow-sm disabled:opacity-50"
          >
            {#if mailStore.sending}
              <Loader2 size={14} class="animate-spin" />
              <span>Envoi en cours…</span>
            {:else}
              <Send size={14} />
              <span>Envoyer</span>
            {/if}
          </button>
          <button
            type="button"
            onclick={() => (showCompose = false)}
            class="px-5 py-3 rounded-full bg-surface-elevated text-text-muted text-xs font-semibold active:scale-95 transition-transform"
          >
            Annuler
          </button>
        </div>
      </form>
    </div>
  {/if}
</div>
