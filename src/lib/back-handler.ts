import { nativeBridge } from '#lib/native-bridge.ts';
import { notesStore } from '#lib/notes/notesStore.svelte.ts';

export type BackHandlerFn = () => boolean;

let nextHandlerId = 1;
const registry = new Map<number, { priority: number; fn: BackHandlerFn }>();

export function registerBackHandler(priority: number, fn: BackHandlerFn): () => void {
  const id = nextHandlerId++;
  registry.set(id, { priority, fn });
  return () => {
    registry.delete(id);
  };
}

export function dispatchNativeBack(): boolean {
  const ordered = [...registry.values()].sort((a, b) => b.priority - a.priority);
  for (const entry of ordered) {
    try {
      if (entry.fn()) {
        if (notesStore.hapticsEnabled) {
          nativeBridge.haptic('selection');
        }
        return true;
      }
    } catch {
      // Keep trying lower-priority handlers
    }
  }
  return false;
}

declare global {
  interface Window {
    __douappHandleBack?: () => boolean;
  }
}

if (typeof window !== 'undefined') {
  window.__douappHandleBack = dispatchNativeBack;

  // In mobile browser / PWA mode, intercept hardware/gesture Back via History API
  // so closing a mail, modal, filter or switching tabs does not immediately exit the app.
  if (!nativeBridge.isAndroid() && typeof window.history?.pushState === 'function') {
    const SENTINEL = { __douappBackSentinel: true };
    const ensureSentinel = () => {
      try {
        if (!window.history.state?.__douappBackSentinel) {
          window.history.pushState(SENTINEL, '');
        }
      } catch {
        // Ignore history restrictions
      }
    };

    ensureSentinel();

    window.addEventListener('popstate', () => {
      if (dispatchNativeBack()) {
        ensureSentinel();
      }
    });
  }
}
