<script lang="ts">
  import { mailStore } from '#lib/mail/mailStore.svelte.ts';
  import { notesStore } from '#lib/notes/notesStore.svelte.ts';
  import { nativeBridge } from '#lib/native-bridge.ts';
  import { registerBackHandler } from '#lib/back-handler.ts';
  import {
    validateExternalMailUrl,
    sanitizeMailAddress,
    type ValidatedExternalUrl
  } from '#lib/domain-policy.ts';
  import type { MailDraft, MailFolder, MailMessage } from '#lib/mail/types.ts';
  import { onMount } from 'svelte';
  import PullToRefresh from '#lib/components/PullToRefresh.svelte';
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
    Menu,
    CheckCheck,
    PenLine,
    Send,
    SendHorizontal,
    Inbox,
    Reply,
    Forward,
    Star,
    Copy,
    Quote,
    ExternalLink,
    ShieldCheck,
    ShieldAlert,
    Trash2,
    FileText,
    RotateCcw,
    Check
  } from 'lucide-svelte';

  let { isActive = true }: { isActive?: boolean } = $props();

  function haptic(kind: 'light' | 'medium' | 'selection' = 'light') {
    if (notesStore.hapticsEnabled) {
      nativeBridge.haptic(kind);
    }
  }

  onMount(() => {
    return registerBackHandler(60, () => {
      if (!isActive) return false;
      if (pendingExternalLink) {
        pendingExternalLink = null;
        return true;
      }
      if (showCompose) {
        closeComposeWithAutoDraft();
        return true;
      }
      if (showFolderDrawer) {
        showFolderDrawer = false;
        return true;
      }
      if (mailStore.selectedMessage) {
        mailStore.selectedMessage = null;
        return true;
      }
      if (mailStore.searchQuery.trim()) {
        mailStore.searchQuery = '';
        return true;
      }
      if (activeFilter !== 'all') {
        activeFilter = 'all';
        return true;
      }
      if (mailStore.activeFolder !== 'inbox') {
        mailStore.activeFolder = 'inbox';
        return true;
      }
      return false;
    });
  });

  type MailCategory = 'cours' | 'campus' | 'admin' | null;
  type MailFilter = 'all' | 'unread' | 'starred' | 'cours' | 'campus' | 'admin';

  let hostInput = $state(mailStore.host || 'accesbv.univ-lyon1.fr');
  let portInput = $state(String(mailStore.port || 993));
  let usernameInput = $state(mailStore.username || '');
  let passwordInput = $state('');
  let showPassword = $state(false);
  let showAdvanced = $state(false);

  let activeFilter = $state<MailFilter>('all');
  let showFolderDrawer = $state(false);

  // Compose & Reply states
  let showCompose = $state(false);
  let composeMode = $state<'new' | 'reply' | 'forward'>('new');
  let editingDraftId = $state<string | null>(null);
  let composeTo = $state('');
  let composeSubject = $state('');
  let composeBody = $state('');
  let composeFrom = $state('');
  let replyQuotedText = $state('');
  let quoteInserted = $state(false);
  let showFromEditor = $state(false);
  let composeError = $state<string | null>(null);
  let toastMessage = $state<string | null>(null);
  let toastTimer: ReturnType<typeof setTimeout> | null = null;

  function showToast(message: string) {
    toastMessage = message;
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(() => {
      toastMessage = null;
    }, 2800);
  }
  let copiedSender = $state(false);
  let copyTimer: ReturnType<typeof setTimeout> | null = null;
  let pendingExternalLink = $state<ValidatedExternalUrl | null>(null);
  let copiedLink = $state(false);
  let copyLinkTimer: ReturnType<typeof setTimeout> | null = null;

  const filterChips: { key: MailFilter; label: string }[] = [
    { key: 'all', label: 'Tous' },
    { key: 'unread', label: 'Non lus' },
    { key: 'starred', label: 'Favoris' },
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

  function getFolderTitle(folder: MailFolder): string {
    switch (folder) {
      case 'starred':
        return 'Favoris';
      case 'drafts':
        return 'Brouillons';
      case 'sent':
        return 'Envoyés';
      case 'trash':
        return 'Corbeille';
      default:
        return 'Mails';
    }
  }

  function formatLastUpdateSubtitle(): string {
    if (mailStore.activeFolder === 'starred') {
      const count = mailStore.starredCount;
      return count === 0
        ? 'Aucun mail en favoris'
        : `${count} mail${count > 1 ? 's' : ''} important${count > 1 ? 's' : ''}`;
    }
    if (mailStore.activeFolder === 'drafts') {
      const count = mailStore.draftsCount;
      return count === 0
        ? 'Aucun brouillon enregistré'
        : `${count} brouillon${count > 1 ? 's' : ''} local${count > 1 ? 'ux' : ''}`;
    }
    if (mailStore.activeFolder === 'trash') {
      const count = mailStore.trashCount;
      return count === 0
        ? 'La corbeille est vide'
        : `${count} message${count > 1 ? 's' : ''} dans la corbeille`;
    }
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

  function switchFolder(folder: MailFolder) {
    haptic();
    showFolderDrawer = false;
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

  type BodyToken =
    | { type: 'text'; value: string }
    | { type: 'url'; value: string; link: ValidatedExternalUrl }
    | { type: 'email'; value: string };

  function tokenizeMailBody(raw: string): BodyToken[] {
    if (!raw) return [];
    const tokens: BodyToken[] = [];
    const regex = /(https?:\/\/[^\s<>()]+|[A-Z0-9._%+-]+@[A-Z0-9.-]+\.[A-Z]{2,})/gi;
    let lastIndex = 0;
    let match: RegExpExecArray | null;
    while ((match = regex.exec(raw)) !== null) {
      if (match.index > lastIndex) {
        tokens.push({ type: 'text', value: raw.slice(lastIndex, match.index) });
      }
      const matched = match[0];
      if (/^https?:\/\//i.test(matched)) {
        const cleaned = matched.replace(/[.,;:!?)\]]+$/, '');
        const trailing = matched.slice(cleaned.length);
        const validated = validateExternalMailUrl(cleaned);
        if (validated) {
          tokens.push({ type: 'url', value: cleaned, link: validated });
          if (trailing) tokens.push({ type: 'text', value: trailing });
        } else {
          tokens.push({ type: 'text', value: matched });
        }
      } else {
        const safeEmail = sanitizeMailAddress(matched);
        if (safeEmail) {
          tokens.push({ type: 'email', value: safeEmail });
        } else {
          tokens.push({ type: 'text', value: matched });
        }
      }
      lastIndex = regex.lastIndex;
    }
    if (lastIndex < raw.length) {
      tokens.push({ type: 'text', value: raw.slice(lastIndex) });
    }
    return tokens;
  }

  function splitMailBodyAndSignature(raw: string): {
    paragraphs: BodyToken[][][];
    signatureLines: BodyToken[][];
  } {
    const normalized = (raw || '(Message vide)')
      .replace(/\r\n/g, '\n')
      .replace(/\r/g, '\n')
      .replace(/[ \t]+\n/g, '\n')
      .replace(/\n{3,}/g, '\n\n')
      .trim();

    const sigMatch = normalized.match(/\n(?:-- ?|[_—–-]{6,})\n([\s\S]+)$/);
    const mainText = sigMatch ? normalized.slice(0, sigMatch.index).trim() : normalized;
    const sigText = sigMatch ? sigMatch[1].trim() : '';

    const paragraphs = mainText
      .split(/\n{2,}/)
      .map((p) => p.trim())
      .filter(Boolean)
      .map((p) => p.split('\n').map((line) => tokenizeMailBody(line.trim())));

    const signatureLines = sigText
      ? sigText
          .split('\n')
          .map((line) => line.trim())
          .filter(Boolean)
          .map((line) => tokenizeMailBody(line))
      : [];

    return { paragraphs, signatureLines };
  }
  async function copyExternalLink(href: string) {
    haptic('selection');
    try {
      await navigator.clipboard?.writeText(href);
      copiedLink = true;
      if (copyLinkTimer) clearTimeout(copyLinkTimer);
      copyLinkTimer = setTimeout(() => {
        copiedLink = false;
      }, 2000);
    } catch {
      // Ignore clipboard permission errors
    }
  }

  async function copySenderAddress(email: string) {
    if (!email) return;
    haptic('selection');
    try {
      await navigator.clipboard?.writeText(email);
      copiedSender = true;
      if (copyTimer) clearTimeout(copyTimer);
      copyTimer = setTimeout(() => {
        copiedSender = false;
      }, 2000);
    } catch {
      // Ignore clipboard permission errors
    }
  }

  function buildQuotedBlock(msg: MailMessage): string {
    const header = `Le ${formatRowDate(msg.dateIso)}, ${msg.from} a écrit :`;
    const bodyText = (msg.body || msg.snippet || '').trim();
    const quoted = bodyText
      .split('\n')
      .map((line) => `> ${line}`)
      .join('\n');
    return `\n\n${header}\n${quoted}`;
  }

  function openNewCompose(prefillTo = '') {
    composeMode = 'new';
    editingDraftId = null;
    composeTo = prefillTo;
    composeSubject = '';
    composeBody = '';
    replyQuotedText = '';
    quoteInserted = false;
    composeFrom = mailStore.fromAddress || (mailStore.username ? `${mailStore.username}@etu.univ-lyon1.fr` : '');
    composeError = null;
    showFromEditor = false;
    showCompose = true;
  }

  function openDraftCompose(draft: MailDraft) {
    haptic();
    composeMode = draft.mode;
    editingDraftId = draft.id;
    composeTo = draft.to;
    composeSubject = draft.subject;
    composeBody = draft.body;
    replyQuotedText = '';
    quoteInserted = false;
    composeFrom =
      draft.fromAddress ||
      mailStore.fromAddress ||
      (mailStore.username ? `${mailStore.username}@etu.univ-lyon1.fr` : '');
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
    composeMode = 'reply';
    editingDraftId = null;
    composeTo = replyEmail;
    composeSubject = /^re\s*:/i.test(msg.subject) ? msg.subject : `Re: ${msg.subject}`;
    composeBody = '';
    replyQuotedText = buildQuotedBlock(msg);
    quoteInserted = false;
    composeFrom = mailStore.fromAddress || (mailStore.username ? `${mailStore.username}@etu.univ-lyon1.fr` : '');
    composeError = null;
    showFromEditor = false;
    showCompose = true;
  }

  function openForwardCompose(msg: MailMessage) {
    haptic();
    composeMode = 'forward';
    editingDraftId = null;
    composeTo = '';
    composeSubject = /^(fwd|tr)\s*:/i.test(msg.subject) ? msg.subject : `Fwd: ${msg.subject}`;
    const fwdHeader = `---------- Message transféré ----------\nDe : ${msg.from}\nDate : ${formatRowDate(msg.dateIso)}\nObjet : ${msg.subject}\n\n`;
    composeBody = `\n\n${fwdHeader}${(msg.body || msg.snippet || '').trim()}`;
    replyQuotedText = '';
    quoteInserted = false;
    composeFrom = mailStore.fromAddress || (mailStore.username ? `${mailStore.username}@etu.univ-lyon1.fr` : '');
    composeError = null;
    showFromEditor = false;
    showCompose = true;
  }

  function closeComposeWithAutoDraft() {
    const hasContent = Boolean(composeTo.trim() || composeSubject.trim() || composeBody.trim());
    if (hasContent) {
      mailStore.saveDraft({
        id: editingDraftId,
        to: composeTo.trim(),
        subject: composeSubject.trim(),
        body: composeBody,
        fromAddress: composeFrom.trim(),
        mode: composeMode
      });
      showToast('Brouillon enregistré');
    }
    showCompose = false;
    editingDraftId = null;
  }

  function discardCurrentDraft() {
    haptic('medium');
    if (editingDraftId) {
      mailStore.deleteDraft(editingDraftId);
    }
    showCompose = false;
    editingDraftId = null;
    composeTo = '';
    composeSubject = '';
    composeBody = '';
    showToast('Brouillon supprimé');
  }

  function insertReplyQuote() {
    if (!replyQuotedText || quoteInserted) return;
    haptic('selection');
    composeBody = `${composeBody.trimEnd()}${replyQuotedText}`;
    quoteInserted = true;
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
    if (editingDraftId) {
      mailStore.deleteDraft(editingDraftId);
      editingDraftId = null;
    }
    showCompose = false;
    composeTo = '';
    composeSubject = '';
    composeBody = '';
    showToast('Message envoyé !');
  }

  let filteredDrafts = $derived.by(() => {
    const q = mailStore.searchQuery.trim().toLowerCase();
    if (!q) return mailStore.drafts;
    return mailStore.drafts.filter(
      (d) =>
        d.subject.toLowerCase().includes(q) ||
        d.to.toLowerCase().includes(q) ||
        d.body.toLowerCase().includes(q)
    );
  });

  let filteredMessages = $derived.by(() => {
    const q = mailStore.searchQuery.trim().toLowerCase();
    const folder = mailStore.activeFolder;
    const sourceList =
      folder === 'sent'
        ? mailStore.sentMessages
        : folder === 'starred'
          ? mailStore.starredMessages
          : folder === 'trash'
            ? mailStore.trashMessages
            : folder === 'drafts'
              ? []
              : mailStore.messages;
    return sourceList.filter((m) => {
      if (folder === 'inbox') {
        if (activeFilter === 'unread' && mailStore.isMessageRead(m)) return false;
        if (activeFilter === 'starred' && !mailStore.isStarred(m)) return false;
        if (activeFilter === 'cours' || activeFilter === 'campus' || activeFilter === 'admin') {
          if (categorizeMail(m) !== activeFilter) return false;
        }
      }
      if (q) {
        return (
          m.subject.toLowerCase().includes(q) ||
          m.from.toLowerCase().includes(q) ||
          (m.to || '').toLowerCase().includes(q) ||
          m.snippet.toLowerCase().includes(q) ||
          (m.body || '').toLowerCase().includes(q)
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
  {#if toastMessage}
    <div class="absolute top-3 left-1/2 -translate-x-1/2 z-50 px-4 py-2 rounded-full bg-emerald-600 text-white text-xs font-bold shadow-xl flex items-center gap-1.5 whitespace-nowrap">
      <Check size={14} strokeWidth={2.8} />
      <span>{toastMessage}</span>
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
    {@const isTrash = mailStore.activeFolder === 'trash'}
    {@const peerLabel = isSent ? (msg.to || 'Destinataire') : msg.from}
    {@const peerEmail = isSent ? extractEmailFromText(msg.to || '') : (msg.fromEmail || extractEmailFromText(msg.from))}
    {@const cat = isSent ? null : categorizeMail(msg)}
    {@const isMoodle = !isSent && isMoodleOrSystemAvatar(msg)}
    {@const starred = !isSent && !isTrash && mailStore.isStarred(msg)}
    {@const formattedBody = splitMailBodyAndSignature(msg.body || msg.snippet || '(Message vide)')}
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
          <span>{getFolderTitle(mailStore.activeFolder)}</span>
        </button>
        <div class="flex items-center gap-1.5">
          {#if isTrash}
            <button
              type="button"
              onclick={() => {
                haptic('medium');
                mailStore.restoreFromTrash(msg);
                showToast('Message restauré');
              }}
              class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface-elevated border border-border text-xs font-semibold text-text active:scale-95"
            >
              <RotateCcw size={13} />
              <span>Restaurer</span>
            </button>
            <button
              type="button"
              onclick={() => {
                haptic('medium');
                mailStore.deletePermanently(msg);
                showToast('Supprimé définitivement');
              }}
              aria-label="Supprimer définitivement"
              title="Supprimer définitivement"
              class="w-8 h-8 rounded-full bg-rose-500/12 border border-rose-500/25 text-rose-500 flex items-center justify-center active:scale-95"
            >
              <Trash2 size={14} />
            </button>
          {:else}
            {#if !isSent}
              <button
                type="button"
                onclick={() => {
                  haptic('selection');
                  mailStore.toggleStar(msg);
                }}
                aria-label={starred ? 'Retirer des favoris' : 'Ajouter aux favoris'}
                title={starred ? 'Retirer des favoris' : 'Ajouter aux favoris'}
                class="w-8 h-8 rounded-full border flex items-center justify-center active:scale-95 transition-colors {starred
                  ? 'bg-amber-500/15 border-amber-500/35 text-amber-500'
                  : 'bg-surface-elevated border-border text-text-muted'}"
              >
                <Star size={14} class={starred ? 'fill-amber-500' : ''} />
              </button>
              <button
                type="button"
                onclick={() => {
                  haptic('medium');
                  mailStore.moveToTrash(msg);
                  showToast('Déplacé dans la corbeille');
                }}
                aria-label="Mettre à la corbeille"
                title="Mettre à la corbeille"
                class="w-8 h-8 rounded-full bg-surface-elevated border border-border text-text-muted hover:text-rose-500 flex items-center justify-center active:scale-95 transition-colors"
              >
                <Trash2 size={14} />
              </button>
            {/if}
            <button
              type="button"
              onclick={() => openForwardCompose(msg)}
              aria-label="Transférer"
              title="Transférer"
              class="inline-flex items-center gap-1 px-2.5 py-1.5 rounded-full bg-surface-elevated border border-border text-xs font-semibold text-text active:scale-95"
            >
              <Forward size={13} />
              <span class="hidden sm:inline">Transférer</span>
            </button>
            <button
              type="button"
              onclick={() => openReplyCompose(msg)}
              class="inline-flex items-center gap-1.5 px-3.5 py-1.5 rounded-full bg-primary text-primary-fg text-xs font-bold active:scale-95 shadow-sm"
            >
              <Reply size={14} />
              <span>{isSent ? 'Relancer' : 'Répondre'}</span>
            </button>
          {/if}
        </div>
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
            <div class="text-[11px] text-text-muted mt-0.5 tabular-nums flex items-center gap-1.5 flex-wrap">
              <span>{formatRowDate(msg.dateIso)}</span>
              {#if peerEmail}
                <span>·</span>
                <button
                  type="button"
                  onclick={() => copySenderAddress(peerEmail)}
                  title="Copier l'adresse e-mail"
                  class="inline-flex items-center gap-1 text-text-muted hover:text-text active:scale-95 transition-colors max-w-full"
                >
                  <span class="truncate max-w-[200px]">{peerEmail}</span>
                  {#if copiedSender}
                    <Check size={11} class="text-emerald-500 shrink-0" />
                  {:else}
                    <Copy size={10} class="shrink-0 opacity-70" />
                  {/if}
                </button>
              {/if}
            </div>
            <h2 class="text-base font-bold leading-snug mt-1.5">{msg.subject}</h2>
          </div>
        </div>

        <div class="pt-3 border-t border-border-subtle text-[13.5px] leading-relaxed break-words select-text text-text/90 space-y-2.5">
          {#each formattedBody.paragraphs as lines}
            <p class="m-0">
              {#each lines as lineTokens, lineIdx}
                {#if lineIdx > 0}<br />{/if}{#each lineTokens as token}{#if token.type === 'url'}<button
                      type="button"
                      onclick={() => {
                        haptic();
                        copiedLink = false;
                        pendingExternalLink = token.link;
                      }}
                      class="text-blue-600 dark:text-blue-400 underline underline-offset-2 break-all inline p-0 font-inherit text-left"
                    >{token.value}</button>{:else if token.type === 'email'}<button
                      type="button"
                      onclick={() => {
                        haptic();
                        openNewCompose(token.value);
                      }}
                      class="text-blue-600 dark:text-blue-400 underline underline-offset-2 break-all inline p-0 font-inherit"
                    >{token.value}</button>{:else}{token.value}{/if}{/each}
              {/each}
            </p>
          {/each}

          {#if formattedBody.signatureLines.length > 0}
            <div class="pt-3 mt-3 border-t border-dashed border-border text-[12px] leading-snug text-text-muted space-y-0.5">
              {#each formattedBody.signatureLines as lineTokens}
                <div>
                  {#each lineTokens as token}{#if token.type === 'url'}<button
                        type="button"
                        onclick={() => {
                          haptic();
                          copiedLink = false;
                          pendingExternalLink = token.link;
                        }}
                        class="text-blue-600/90 dark:text-blue-400/90 underline underline-offset-2 break-all inline p-0 font-inherit text-left"
                      >{token.value}</button>{:else if token.type === 'email'}<button
                        type="button"
                        onclick={() => {
                          haptic();
                          openNewCompose(token.value);
                        }}
                        class="text-blue-600/90 dark:text-blue-400/90 underline underline-offset-2 break-all inline p-0 font-inherit"
                      >{token.value}</button>{:else}{token.value}{/if}{/each}
                </div>
              {/each}
            </div>
          {/if}
        </div>
      </div>
    </div>

  {:else}
    <!-- ================= MAILS FOLDER HEADER ================= -->
    {@const activeFolder = mailStore.activeFolder}
    {@const isInboxFolder = activeFolder === 'inbox'}
    {@const isSentFolder = activeFolder === 'sent'}
    {@const isDraftsFolder = activeFolder === 'drafts'}
    {@const isTrashFolder = activeFolder === 'trash'}
    <header class="px-5 pt-4 pb-2.5 flex items-start justify-between gap-3 shrink-0 relative z-20">
      <div class="min-w-0">
        <div class="flex items-center gap-2.5 flex-wrap">
          <h1 class="text-[26px] font-bold tracking-tight leading-tight">
            {getFolderTitle(activeFolder)}
          </h1>
          {#if !isInboxFolder}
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
          {#if isSentFolder ? mailStore.loadingSent : isInboxFolder && mailStore.loading}
            <Loader2 size={11} class="animate-spin shrink-0" />
          {/if}
          <span>{formatLastUpdateSubtitle()}</span>
        </div>
      </div>

      <div class="flex items-center gap-1 pt-1 shrink-0">
        <button
          type="button"
          onclick={() => {
            haptic();
            showFolderDrawer = true;
          }}
          title="Dossiers et options"
          aria-label="Ouvrir le menu des dossiers"
          class="w-10 h-10 rounded-full bg-surface-elevated/80 border border-border flex items-center justify-center text-text active:scale-95 transition-all"
        >
          <Menu size={20} strokeWidth={2.1} />
        </button>
      </div>
    </header>

    <!-- ================= SEARCH BAR ================= -->
    <div class="px-5 pb-3 shrink-0">
      <div class="relative">
        <Search size={16} class="absolute left-3.5 top-1/2 -translate-y-1/2 text-text-muted pointer-events-none" />
        <input
          type="text"
          bind:value={mailStore.searchQuery}
          placeholder={isDraftsFolder
            ? 'Rechercher un brouillon...'
            : isSentFolder
              ? 'Rechercher un message envoyé...'
              : isTrashFolder
                ? 'Rechercher dans la corbeille...'
                : 'Rechercher un mail...'}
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
    {#if isInboxFolder}
      <div class="px-5 pb-3 flex items-center gap-2 overflow-x-auto no-scrollbar shrink-0">
        {#each filterChips as chip}
          {@const isSelected = activeFilter === chip.key}
          {@const badgeCount =
            chip.key === 'unread'
              ? mailStore.unreadCount
              : chip.key === 'starred'
                ? mailStore.starredCount
                : 0}
          <button
            type="button"
            onclick={() => {
              haptic('selection');
              activeFilter = chip.key;
            }}
            class="px-3.5 py-1.5 rounded-full text-[12.5px] shrink-0 transition-all active:scale-95 inline-flex items-center gap-1.5 {isSelected
              ? chip.key === 'all'
                ? 'bg-text/12 text-text font-semibold border border-transparent'
                : chip.key === 'starred'
                  ? 'bg-amber-500/18 text-amber-600 dark:text-amber-400 font-semibold border border-transparent'
                  : 'bg-blue-500/18 text-blue-600 dark:text-blue-400 font-semibold border border-transparent'
              : 'bg-transparent text-text/85 font-medium border border-border'}"
          >
            {#if chip.key === 'starred'}
              <Star size={12} class={isSelected ? 'fill-current' : ''} />
            {/if}
            <span>{chip.label}</span>
            {#if badgeCount > 0}
              <span class="text-[10.5px] font-bold tabular-nums opacity-85">{badgeCount}</span>
            {/if}
          </button>
        {/each}
      </div>
    {/if}

    {#if isTrashFolder && mailStore.trashCount > 0}
      <div class="mx-5 mb-2.5 px-3.5 py-2 rounded-2xl bg-surface-elevated border border-border text-xs flex items-center justify-between gap-2 shrink-0">
        <span class="text-text-muted">Les mails supprimés sont stockés ici.</span>
        <button
          type="button"
          onclick={() => {
            haptic('medium');
            mailStore.emptyTrash();
            showToast('Corbeille vidée');
          }}
          class="font-bold text-rose-500 shrink-0 active:scale-95"
        >
          Vider
        </button>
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

    <!-- ================= FOLDER LIST (DRAFTS / INBOX / STARRED / SENT / TRASH) ================= -->
    {#if isDraftsFolder}
      <div class="flex-1 overflow-y-auto no-scrollbar touch-scroll pb-32">
        {#if filteredDrafts.length === 0}
          <div class="mx-5 mt-4 rounded-[24px] bg-surface border border-border p-8 text-center space-y-2">
            <FileText size={24} class="mx-auto text-text-faint" />
            <div class="text-sm font-bold">
              {mailStore.searchQuery ? 'Aucun brouillon correspondant' : 'Aucun brouillon'}
            </div>
            <p class="text-xs text-text-muted">
              {mailStore.searchQuery
                ? 'Essaie un autre mot-clé.'
                : 'Les messages commencés puis fermés sont sauvegardés ici automatiquement.'}
            </p>
          </div>
        {:else}
          <div class="bg-surface divide-y divide-border-subtle border-y border-border-subtle">
            {#each filteredDrafts as draft (draft.id)}
              <div class="w-full flex items-stretch active:bg-surface-elevated/80 transition-colors">
                <button
                  type="button"
                  onclick={() => openDraftCompose(draft)}
                  class="flex-1 min-w-0 text-left pl-5 pr-2 py-3.5 flex items-start gap-3.5"
                >
                  <div class="w-11 h-11 rounded-full bg-surface-elevated border border-border-subtle flex items-center justify-center text-text-muted shrink-0 mt-0.5">
                    <FileText size={18} />
                  </div>
                  <div class="min-w-0 flex-1 space-y-0.5">
                    <div class="flex items-center justify-between gap-2">
                      <span class="text-[13.5px] font-semibold truncate text-text">
                        {draft.to ? `À : ${draft.to}` : '(Sans destinataire)'}
                      </span>
                      <span class="text-[11.5px] text-text-muted shrink-0 tabular-nums">
                        {formatRowDate(draft.updatedAtIso)}
                      </span>
                    </div>
                    <div class="text-[13.5px] font-bold leading-snug truncate text-text/90">
                      {draft.subject || '(Sans objet)'}
                    </div>
                    {#if draft.body.trim()}
                      <div class="text-[12.5px] text-text-muted truncate">
                        {draft.body.trim()}
                      </div>
                    {/if}
                  </div>
                </button>
                <button
                  type="button"
                  onclick={(e) => {
                    e.stopPropagation();
                    haptic('medium');
                    mailStore.deleteDraft(draft.id);
                    showToast('Brouillon supprimé');
                  }}
                  aria-label="Supprimer le brouillon"
                  class="pr-4 pl-2 flex items-center justify-center shrink-0 text-text-faint hover:text-rose-500 active:scale-90 transition-all"
                >
                  <Trash2 size={16} />
                </button>
              </div>
            {/each}
          </div>
        {/if}
      </div>
    {:else}
      <PullToRefresh
        refreshing={isSentFolder ? mailStore.loadingSent : mailStore.loading}
        disabled={isTrashFolder}
        onRefresh={() => (isSentFolder ? mailStore.syncSentMails() : mailStore.syncMail())}
        class="pb-32"
      >
        {#if groupedMessages.length === 0}
          <div class="mx-5 mt-4 rounded-[24px] bg-surface border border-border p-8 text-center space-y-2">
            {#if isSentFolder}
              <SendHorizontal size={24} class="mx-auto text-text-faint" />
            {:else if activeFolder === 'starred'}
              <Star size={24} class="mx-auto text-text-faint" />
            {:else if isTrashFolder}
              <Trash2 size={24} class="mx-auto text-text-faint" />
            {:else}
              <Mail size={24} class="mx-auto text-text-faint" />
            {/if}
            <div class="text-sm font-bold">
              {#if mailStore.searchQuery || (isInboxFolder && activeFilter !== 'all')}
                Aucun mail correspondant
              {:else if activeFolder === 'starred'}
                Aucun mail favori
              {:else if isTrashFolder}
                Corbeille vide
              {:else if isSentFolder}
                Aucun message envoyé
              {:else}
                Aucun message en cache local
              {/if}
            </div>
            <p class="text-xs text-text-muted">
              {#if mailStore.searchQuery || (isInboxFolder && activeFilter !== 'all')}
                Essaie un autre filtre ou mot-clé.
              {:else if activeFolder === 'starred'}
                Appuie sur l'étoile d'un mail pour le retrouver ici rapidement.
              {:else if isTrashFolder}
                Les mails supprimés apparaîtront ici avant d'être effacés définitivement.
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
                {@const isRead = isSentFolder || isTrashFolder ? true : mailStore.isMessageRead(msg)}
                {@const peerLabel = isSentFolder ? (msg.to || 'Destinataire') : msg.from}
                {@const cat = isSentFolder || isTrashFolder ? null : categorizeMail(msg)}
                {@const isMoodle = !isSentFolder && isMoodleOrSystemAvatar(msg)}
                {@const starred = !isSentFolder && !isTrashFolder && mailStore.isStarred(msg)}

                <div class="w-full flex items-stretch active:bg-surface-elevated/80 transition-colors">
                  <button
                    type="button"
                    onclick={() => {
                      haptic();
                      mailStore.openMessage(msg);
                    }}
                    class="flex-1 min-w-0 text-left pl-5 {isSentFolder ? 'pr-5' : 'pr-2'} py-3.5 flex items-start gap-3.5"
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
                          {#if cat && (activeFilter === 'all' || activeFilter === 'unread' || activeFilter === 'starred' || activeFolder === 'starred')}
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

                  {#if isTrashFolder}
                    <div class="pr-3 pl-1 flex items-center gap-1 shrink-0">
                      <button
                        type="button"
                        onclick={(e) => {
                          e.stopPropagation();
                          haptic();
                          mailStore.restoreFromTrash(msg);
                          showToast('Message restauré');
                        }}
                        aria-label="Restaurer"
                        title="Restaurer"
                        class="p-2 rounded-full text-text-muted hover:text-text active:scale-90 transition-all"
                      >
                        <RotateCcw size={15} />
                      </button>
                      <button
                        type="button"
                        onclick={(e) => {
                          e.stopPropagation();
                          haptic('medium');
                          mailStore.deletePermanently(msg);
                          showToast('Supprimé définitivement');
                        }}
                        aria-label="Supprimer définitivement"
                        title="Supprimer définitivement"
                        class="p-2 rounded-full text-text-faint hover:text-rose-500 active:scale-90 transition-all"
                      >
                        <Trash2 size={15} />
                      </button>
                    </div>
                  {:else if !isSentFolder}
                    <button
                      type="button"
                      onclick={(e) => {
                        e.stopPropagation();
                        haptic('selection');
                        mailStore.toggleStar(msg);
                      }}
                      aria-label={starred ? 'Retirer des favoris' : 'Ajouter aux favoris'}
                      class="pr-4 pl-1.5 flex items-center justify-center shrink-0 active:scale-90 transition-transform {starred
                        ? 'text-amber-500'
                        : 'text-text-faint hover:text-text-muted'}"
                    >
                      <Star size={16} class={starred ? 'fill-amber-500' : ''} />
                    </button>
                  {/if}
                </div>
              {/each}
            </div>
          {/each}
          {#if isInboxFolder && mailStore.hasMoreOlder && mailStore.messages.length > 0}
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
    {/if}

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

  <!-- ================= FOLDER DRAWER MENU (3 LINES BUTTON) ================= -->
  {#if showFolderDrawer}
    <button
      type="button"
      onclick={() => (showFolderDrawer = false)}
      aria-label="Fermer le menu des dossiers"
      class="fixed inset-0 bg-black/45 backdrop-blur-[2px] z-40"
    ></button>
    <aside
      aria-label="Dossiers de messagerie"
      class="fixed top-0 right-0 bottom-0 w-[275px] max-w-[82vw] z-50 bg-surface text-text border-l border-border shadow-2xl flex flex-col pt-safe pb-24"
    >
      <div class="px-5 pt-5 pb-4 flex items-center justify-between border-b border-border-subtle">
        <div class="min-w-0">
          <div class="text-base font-bold tracking-tight">Messagerie</div>
          <div class="text-[11px] text-text-muted truncate">
            {mailStore.fromAddress || mailStore.username || 'Lyon 1'}
          </div>
        </div>
        <button
          type="button"
          onclick={() => (showFolderDrawer = false)}
          aria-label="Fermer"
          class="p-1.5 rounded-full bg-surface-elevated text-text-muted active:scale-95"
        >
          <X size={16} />
        </button>
      </div>

      <nav class="flex-1 overflow-y-auto no-scrollbar px-3 py-3 space-y-1 text-[13px]">
        <button
          type="button"
          onclick={() => switchFolder('inbox')}
          class="w-full px-3.5 py-2.5 rounded-2xl flex items-center justify-between gap-2 font-semibold transition-colors {mailStore.activeFolder === 'inbox'
            ? 'bg-primary text-primary-fg'
            : 'text-text hover:bg-surface-elevated'}"
        >
          <span class="flex items-center gap-3">
            <Inbox size={16} />
            <span>Boîte de réception</span>
          </span>
          {#if mailStore.unreadCount > 0}
            <span class="px-2 py-0.5 rounded-full text-[11px] font-bold tabular-nums {mailStore.activeFolder === 'inbox'
              ? 'bg-primary-fg/20 text-primary-fg'
              : 'bg-blue-500/15 text-blue-600 dark:text-blue-400'}">
              {mailStore.unreadCount}
            </span>
          {/if}
        </button>

        <button
          type="button"
          onclick={() => switchFolder('starred')}
          class="w-full px-3.5 py-2.5 rounded-2xl flex items-center justify-between gap-2 font-semibold transition-colors {mailStore.activeFolder === 'starred'
            ? 'bg-primary text-primary-fg'
            : 'text-text hover:bg-surface-elevated'}"
        >
          <span class="flex items-center gap-3">
            <Star size={16} class={mailStore.activeFolder === 'starred' ? 'fill-current' : ''} />
            <span>Favoris</span>
          </span>
          {#if mailStore.starredCount > 0}
            <span class="text-[11px] font-bold tabular-nums opacity-80">{mailStore.starredCount}</span>
          {/if}
        </button>

        <button
          type="button"
          onclick={() => switchFolder('drafts')}
          class="w-full px-3.5 py-2.5 rounded-2xl flex items-center justify-between gap-2 font-semibold transition-colors {mailStore.activeFolder === 'drafts'
            ? 'bg-primary text-primary-fg'
            : 'text-text hover:bg-surface-elevated'}"
        >
          <span class="flex items-center gap-3">
            <FileText size={16} />
            <span>Brouillons</span>
          </span>
          {#if mailStore.draftsCount > 0}
            <span class="text-[11px] font-bold tabular-nums opacity-80">{mailStore.draftsCount}</span>
          {/if}
        </button>

        <button
          type="button"
          onclick={() => switchFolder('sent')}
          class="w-full px-3.5 py-2.5 rounded-2xl flex items-center justify-between gap-2 font-semibold transition-colors {mailStore.activeFolder === 'sent'
            ? 'bg-primary text-primary-fg'
            : 'text-text hover:bg-surface-elevated'}"
        >
          <span class="flex items-center gap-3">
            <SendHorizontal size={16} />
            <span>Envoyés</span>
          </span>
          {#if mailStore.sentMessages.length > 0}
            <span class="text-[11px] font-bold tabular-nums opacity-80">{mailStore.sentMessages.length}</span>
          {/if}
        </button>

        <button
          type="button"
          onclick={() => switchFolder('trash')}
          class="w-full px-3.5 py-2.5 rounded-2xl flex items-center justify-between gap-2 font-semibold transition-colors {mailStore.activeFolder === 'trash'
            ? 'bg-primary text-primary-fg'
            : 'text-text hover:bg-surface-elevated'}"
        >
          <span class="flex items-center gap-3">
            <Trash2 size={16} />
            <span>Corbeille</span>
          </span>
          {#if mailStore.trashCount > 0}
            <span class="text-[11px] font-bold tabular-nums opacity-80">{mailStore.trashCount}</span>
          {/if}
        </button>

        <div class="my-3 border-t border-border-subtle"></div>

        <button
          type="button"
          onclick={() => {
            showFolderDrawer = false;
            haptic();
            openNewCompose();
          }}
          class="w-full px-3.5 py-2.5 rounded-2xl text-left flex items-center gap-3 hover:bg-surface-elevated font-semibold text-text"
        >
          <PenLine size={15} />
          <span>Nouveau message</span>
        </button>

        {#if mailStore.activeFolder === 'inbox'}
          <button
            type="button"
            onclick={() => {
              showFolderDrawer = false;
              haptic();
              mailStore.markAllAsRead();
              showToast('Tous les mails marqués comme lus');
            }}
            class="w-full px-3.5 py-2.5 rounded-2xl text-left flex items-center gap-3 hover:bg-surface-elevated font-semibold text-text"
          >
            <CheckCheck size={15} />
            <span>Tout marquer comme lu</span>
          </button>
        {/if}

        {#if mailStore.trashCount > 0}
          <button
            type="button"
            onclick={() => {
              showFolderDrawer = false;
              haptic('medium');
              mailStore.emptyTrash();
              showToast('Corbeille vidée');
            }}
            class="w-full px-3.5 py-2.5 rounded-2xl text-left flex items-center gap-3 hover:bg-rose-500/10 text-rose-500 font-semibold"
          >
            <Trash2 size={15} />
            <span>Vider la corbeille</span>
          </button>
        {/if}
      </nav>

      <div class="px-3 pt-2 border-t border-border-subtle">
        <button
          type="button"
          onclick={() => {
            showFolderDrawer = false;
            haptic('medium');
            mailStore.disconnect();
          }}
          class="w-full px-3.5 py-2.5 rounded-2xl text-left flex items-center gap-3 hover:bg-rose-500/10 text-rose-500 font-semibold text-[13px]"
        >
          <LogOut size={15} />
          <span>Déconnecter la boîte mail</span>
        </button>
      </div>
    </aside>
  {/if}

  <!-- ================= COMPOSE EMAIL MODAL ================= -->
  {#if showCompose}
    <button
      type="button"
      onclick={closeComposeWithAutoDraft}
      aria-label="Fermer"
      class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-40"
    ></button>
    <div class="fixed inset-x-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl max-h-[92dvh] flex flex-col">
      <div class="w-10 h-1 rounded-full mx-auto mb-3.5 bg-text/20 shrink-0"></div>
      <div class="flex items-center justify-between gap-2 mb-3 shrink-0">
        <h2 class="text-base font-bold tracking-tight">
          {composeMode === 'reply' ? 'Répondre' : composeMode === 'forward' ? 'Transférer' : editingDraftId ? 'Brouillon' : 'Nouveau message'}
        </h2>
        <div class="flex items-center gap-1.5">
          {#if editingDraftId || composeTo.trim() || composeSubject.trim() || composeBody.trim()}
            <button
              type="button"
              onclick={discardCurrentDraft}
              aria-label="Supprimer le brouillon"
              title="Supprimer le brouillon"
              class="p-1.5 rounded-full bg-surface-elevated text-text-muted hover:text-rose-500 active:scale-95"
            >
              <Trash2 size={15} />
            </button>
          {/if}
          <button
            type="button"
            onclick={closeComposeWithAutoDraft}
            aria-label="Fermer et enregistrer en brouillon"
            class="p-1.5 rounded-full bg-surface-elevated text-text-muted active:scale-95"
          >
            <X size={16} />
          </button>
        </div>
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

        {#if composeMode === 'reply' && replyQuotedText && !quoteInserted}
          <button
            type="button"
            onclick={insertReplyQuote}
            class="inline-flex items-center gap-1.5 px-3 py-1.5 rounded-full bg-surface-elevated border border-border text-[11px] font-semibold text-text-muted hover:text-text active:scale-95 transition-all"
          >
            <Quote size={12} />
            <span>Inclure le message original</span>
          </button>
        {/if}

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
            onclick={closeComposeWithAutoDraft}
            class="px-5 py-3 rounded-full bg-surface-elevated text-text-muted text-xs font-semibold active:scale-95 transition-transform"
          >
            Brouillon
          </button>
        </div>
      </form>
    </div>
  {/if}

  <!-- ================= EXTERNAL LINK ANTI-PHISHING CONFIRMATION SHEET ================= -->
  {#if pendingExternalLink}
    {@const link = pendingExternalLink}
    <button
      type="button"
      onclick={() => (pendingExternalLink = null)}
      aria-label="Fermer"
      class="fixed inset-0 bg-black/55 backdrop-blur-[3px] z-40"
    ></button>
    <div class="fixed inset-x-0 bottom-0 sm:left-1/2 sm:-translate-x-1/2 sm:max-w-md z-50 bg-surface text-text border-t sm:border border-border rounded-t-[30px] sm:rounded-[30px] sm:bottom-6 p-5 pb-24 sm:pb-7 sheet-enter shadow-2xl space-y-3.5">
      <div class="w-10 h-1 rounded-full mx-auto bg-text/20"></div>
      <div class="flex items-center justify-between gap-2">
        <h2 class="text-base font-bold tracking-tight">Ouvrir ce lien externe ?</h2>
        <button
          type="button"
          onclick={() => (pendingExternalLink = null)}
          aria-label="Fermer"
          class="p-1.5 rounded-full bg-surface-elevated text-text-muted"
        >
          <X size={16} />
        </button>
      </div>

      {#if link.isPunycode}
        <div class="p-3 rounded-2xl bg-rose-500/12 border border-rose-500/30 text-rose-500 text-xs flex items-start gap-2">
          <ShieldAlert size={15} class="shrink-0 mt-0.5" />
          <span><strong>Domaine internationalisé (Punycode) détecté.</strong> Vérifie attentivement l'adresse avant de saisir des identifiants.</span>
        </div>
      {:else if link.isLyon1}
        <div class="p-3 rounded-2xl bg-emerald-500/12 border border-emerald-500/30 text-emerald-600 dark:text-emerald-400 text-xs flex items-start gap-2">
          <ShieldCheck size={15} class="shrink-0 mt-0.5" />
          <span>Domaine officiel <strong>Université Lyon 1</strong> vérifié (HTTPS). S'ouvre dans ton navigateur externe, jamais dans Douapp.</span>
        </div>
      {:else}
        <div class="p-3 rounded-2xl bg-amber-500/12 border border-amber-500/30 text-amber-600 dark:text-amber-400 text-xs flex items-start gap-2">
          <ShieldAlert size={15} class="shrink-0 mt-0.5" />
          <span><strong>Site externe à Lyon 1.</strong> Ne saisis jamais ton mot de passe CAS sur un domaine autre que <strong>cas.univ-lyon1.fr</strong>.</span>
        </div>
      {/if}

      <div class="p-3 rounded-2xl bg-surface-elevated border border-border space-y-1">
        <div class="text-[11px] text-text-muted">Domaine de destination</div>
        <div class="text-sm font-bold font-mono break-all text-text">{link.hostname}</div>
        <div class="text-[11px] text-text-muted break-all line-clamp-3 pt-0.5">{link.href}</div>
      </div>

      <div class="flex gap-2 pt-1">
        <a
          href={link.href}
          target="_blank"
          rel="noopener noreferrer"
          referrerpolicy="no-referrer"
          onclick={() => {
            haptic('medium');
            setTimeout(() => {
              pendingExternalLink = null;
            }, 80);
          }}
          class="flex-1 py-3 rounded-full bg-primary text-primary-fg text-xs font-bold flex items-center justify-center gap-2 active:scale-95 transition-transform shadow-sm"
        >
          <ExternalLink size={14} />
          <span>Ouvrir dans le navigateur</span>
        </a>
        <button
          type="button"
          onclick={() => copyExternalLink(link.href)}
          class="px-4 py-3 rounded-full bg-surface-elevated border border-border text-xs font-semibold text-text inline-flex items-center gap-1.5 active:scale-95 transition-transform"
        >
          {#if copiedLink}
            <Check size={13} class="text-emerald-500" />
            <span>Copié</span>
          {:else}
            <Copy size={13} />
            <span>Copier</span>
          {/if}
        </button>
      </div>
    </div>
  {/if}
</div>
