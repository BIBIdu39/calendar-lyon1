import { nativeBridge } from './native-bridge';

export interface UpdateCheckResult {
  status: 'up-to-date' | 'apk-available' | 'throttled' | 'error';
  message: string;
  latestVersion?: string;
  downloadUrl?: string;
}

const FALLBACK_RELEASE_URL =
  'https://github.com/BIBIdu39/calendar-lyon1/releases/latest';

export async function checkGithubUpdate(
  currentAppVersion: string,
  force = false
): Promise<UpdateCheckResult> {
  try {
    const res = await nativeBridge.checkGithubUpdate(force);
    if (res.status === 'throttled') {
      return {
        status: 'throttled',
        message: res.message || 'Vérification déjà effectuée aujourd’hui.'
      };
    }
    if (res.status === 'ok' && res.latestTag) {
      if (isNewerSemver(res.latestTag, currentAppVersion)) {
        return {
          status: 'apk-available',
          latestVersion: res.latestTag,
          downloadUrl: res.downloadUrl || FALLBACK_RELEASE_URL,
          message: `Nouvelle version v${res.latestTag} disponible sur GitHub Releases.`
        };
      }
      return {
        status: 'up-to-date',
        message: 'LaDouapp est déjà à jour.'
      };
    }
    return {
      status: 'error',
      message: 'Impossible de vérifier les mises à jour pour le moment.'
    };
  } catch {
    return {
      status: 'error',
      message: 'Impossible de contacter GitHub Releases.'
    };
  }
}

export function isNewerSemver(latest: string, current: string): boolean {
  const l = latest.split('.').map((n) => parseInt(n, 10) || 0);
  const c = current.split('.').map((n) => parseInt(n, 10) || 0);
  for (let i = 0; i < Math.max(l.length, c.length); i++) {
    if ((l[i] || 0) > (c[i] || 0)) return true;
    if ((l[i] || 0) < (c[i] || 0)) return false;
  }
  return false;
}
