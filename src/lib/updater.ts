// Manual-only online auto-updater (PWA Service Worker + live version check + GitHub fallback).
// Never wipes IndexedDB or localStorage so the user's connected Lyon 1 session is 100% preserved.

export interface OnlineUpdateResult {
  status: 'up-to-date' | 'updated-online' | 'apk-available' | 'error';
  message: string;
  latestVersion?: string;
  downloadUrl?: string;
}

export async function checkAndApplyOnlineUpdate(
  currentAppVersion: string,
  beforeReload?: () => Promise<void>
): Promise<OnlineUpdateResult> {
  try {
    // 1. Check Service Worker / Online Web App bundle update first
    if (typeof navigator !== 'undefined' && 'serviceWorker' in navigator) {
      const reg = await navigator.serviceWorker.getRegistration();
      if (reg) {
        await reg.update();

        // Wait briefly if a new worker is currently installing
        if (reg.installing) {
          await new Promise<void>((resolve) => {
            const installing = reg.installing!;
            const timeout = setTimeout(resolve, 6000);
            installing.addEventListener('statechange', () => {
              if (installing.state === 'installed' || installing.state === 'redundant') {
                clearTimeout(timeout);
                resolve();
              }
            });
          });
        }

        if (reg.waiting) {
          // Ensure state is flushed to IndexedDB before seamless reload
          if (beforeReload) await beforeReload();

          const reloadPromise = new Promise<void>((resolve) => {
            navigator.serviceWorker.addEventListener(
              'controllerchange',
              () => {
                resolve();
                window.location.reload();
              },
              { once: true }
            );
            // Safety fallback reload
            setTimeout(() => {
              resolve();
              window.location.reload();
            }, 1500);
          });

          reg.waiting.postMessage({ type: 'SKIP_WAITING' });
          await reloadPromise;
          return {
            status: 'updated-online',
            message: 'Mise à jour en ligne appliquée ! Rechargement sans déconnexion…'
          };
        }
      }
    }

    // 2. Check SvelteKit live build version.json (detects fresh Vercel deployment even without SW)
    try {
      const res = await fetch('/_app/version.json', { cache: 'no-store' });
      if (res.ok) {
        const data = await res.json();
        const remoteBuild = data?.version;
        const localBuild =
          typeof localStorage !== 'undefined' ? localStorage.getItem('app_online_build_id') : null;

        if (remoteBuild) {
          if (localBuild && localBuild !== remoteBuild) {
            if (typeof localStorage !== 'undefined') {
              localStorage.setItem('app_online_build_id', remoteBuild);
            }
            if (beforeReload) await beforeReload();
            setTimeout(() => window.location.reload(), 600);
            return {
              status: 'updated-online',
              message: 'Nouvelle version en ligne installée automatiquement !'
            };
          }
          if (typeof localStorage !== 'undefined') {
            localStorage.setItem('app_online_build_id', remoteBuild);
          }
        }
      }
    } catch {
      // Dev mode or offline: skip version.json check
    }

    // 3. Check GitHub releases for Android APK updates if applicable
    try {
      const gh = await fetch('https://api.github.com/repos/BIBIdu39/calendar/releases/latest', {
        headers: { Accept: 'application/vnd.github.v3+json' },
        cache: 'no-store'
      });
      if (gh.ok) {
        const release = await gh.json();
        const latestTag = String(release.tag_name || '').replace(/^v/, '');
        if (latestTag && isNewerSemver(latestTag, currentAppVersion)) {
          const apk = release.assets?.find((a: any) => a.name?.toLowerCase().endsWith('.apk'));
          return {
            status: 'apk-available',
            latestVersion: latestTag,
            downloadUrl:
              apk?.browser_download_url ||
              'https://github.com/BIBIdu39/calendar/releases/latest/download/Calendar-Android.apk',
            message: `Nouvelle version native v${latestTag} disponible (tes données et ta connexion restent conservées).`
          };
        }
      }
    } catch {
      // Non-blocking
    }

    return {
      status: 'up-to-date',
      message: 'Ton application est déjà à la toute dernière version en ligne.'
    };
  } catch (err: any) {
    return {
      status: 'error',
      message: err?.message || 'Impossible de vérifier les mises à jour (vérifie ta connexion internet).'
    };
  }
}

function isNewerSemver(latest: string, current: string): boolean {
  const l = latest.split('.').map((n) => parseInt(n, 10) || 0);
  const c = current.split('.').map((n) => parseInt(n, 10) || 0);
  for (let i = 0; i < Math.max(l.length, c.length); i++) {
    if ((l[i] || 0) > (c[i] || 0)) return true;
    if ((l[i] || 0) < (c[i] || 0)) return false;
  }
  return false;
}
