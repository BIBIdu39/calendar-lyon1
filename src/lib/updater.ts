import { nativeBridge } from './native-bridge.ts';

export interface UpdateCheckResult {
  status: 'up-to-date' | 'apk-available' | 'throttled' | 'error';
  message: string;
  latestVersion?: string;
  downloadUrl?: string;
  htmlUrl?: string;
  releaseNotes?: string;
  releasesUrl?: string;
}

export const GITHUB_RELEASES_PAGE =
  'https://github.com/BIBIdu39/calendar-lyon1/releases';

export async function checkGithubUpdate(
  currentAppVersion: string,
  force = false
): Promise<UpdateCheckResult> {
  try {
    const res = await nativeBridge.checkGithubUpdate(force);
    if (res.status === 'throttled') {
      return {
        status: 'throttled',
        message: res.message || 'Vérification déjà effectuée aujourd’hui.',
        releasesUrl: res.releasesUrl || GITHUB_RELEASES_PAGE
      };
    }
    if (res.status === 'up-to-date') {
      return {
        status: 'up-to-date',
        message: res.message || `LaDouapp v${currentAppVersion} est déjà à jour.`,
        releasesUrl: res.releasesUrl || GITHUB_RELEASES_PAGE
      };
    }
    if (res.status === 'ok' && res.latestTag) {
      if (isNewerSemver(res.latestTag, currentAppVersion)) {
        return {
          status: 'apk-available',
          latestVersion: res.latestTag,
          downloadUrl: res.downloadUrl || res.htmlUrl || `${GITHUB_RELEASES_PAGE}/latest`,
          htmlUrl: res.htmlUrl || `${GITHUB_RELEASES_PAGE}/latest`,
          releaseNotes: res.releaseNotes,
          releasesUrl: GITHUB_RELEASES_PAGE,
          message: `Nouvelle version v${res.latestTag} disponible sur GitHub Releases.`
        };
      }
      return {
        status: 'up-to-date',
        message: `LaDouapp v${currentAppVersion} est déjà à jour.`,
        releasesUrl: GITHUB_RELEASES_PAGE
      };
    }
    return {
      status: 'error',
      message: res.message || 'Impossible de vérifier les mises à jour pour le moment.',
      releasesUrl: res.releasesUrl || GITHUB_RELEASES_PAGE
    };
  } catch {
    return {
      status: 'error',
      message: 'Impossible de contacter GitHub Releases.',
      releasesUrl: GITHUB_RELEASES_PAGE
    };
  }
}

export function isNewerSemver(latest: string, current: string): boolean {
  const l = latest.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  const c = current.replace(/^v/i, '').split('.').map((n) => parseInt(n, 10) || 0);
  for (let i = 0; i < Math.max(l.length, c.length); i++) {
    if ((l[i] || 0) > (c[i] || 0)) return true;
    if ((l[i] || 0) < (c[i] || 0)) return false;
  }
  return false;
}
