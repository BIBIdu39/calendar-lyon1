<script lang="ts">
  import '../app.css';
  import { calendarStore } from '#lib/store.svelte.ts';
  import { onMount } from 'svelte';

  let { children } = $props();
  let isMobile = $state(true);

  function checkMobile() {
    if (typeof window !== 'undefined') {
      const ua = navigator.userAgent.toLowerCase();
      const isMobileUA = /android|webos|iphone|ipad|ipod|blackberry|iemobile|opera mini/i.test(ua);
      const isSmallScreen = window.innerWidth < 768;
      isMobile = isMobileUA || isSmallScreen;
    }
  }

  function applyTheme(theme: string) {
    if (typeof document !== 'undefined') {
      const normalized = theme === 'dark' ? 'dark' : 'light';
      document.documentElement.setAttribute('data-theme', normalized);
      const meta = document.getElementById('meta-theme-color');
      if (meta) {
        meta.setAttribute('content', normalized === 'dark' ? '#09090b' : '#f6f7f9');
      }
    }
  }

  onMount(() => {
    checkMobile();
    window.addEventListener('resize', checkMobile);
    const refreshNativeCache = () => { void calendarStore.loadPreferences().catch(() => {}); };
    window.addEventListener('douapp-native-resume', refreshNativeCache);

    calendarStore.loadPreferences().then(() => {
      if (calendarStore.preferences.lyon1?.connected) {
        calendarStore.syncEvents(false);
      }
    });

    applyTheme(calendarStore.preferences.theme);

    return () => {
      window.removeEventListener('resize', checkMobile);
      window.removeEventListener('douapp-native-resume', refreshNativeCache);
    };
  });

  $effect(() => {
    applyTheme(calendarStore.preferences.theme);
  });
</script>

<div class="h-dvh w-screen flex flex-col select-none overflow-hidden bg-background text-text">
  <main class="flex-1 overflow-hidden relative flex flex-col {isMobile ? 'pt-safe' : ''}">
    {@render children()}
  </main>
</div>
