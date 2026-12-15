import {
  authenticateLyon1, fetchTeacherSchedule, fetchAuthenticatedIcs, fetchLyon1Feed,
  fetchTomussSnapshot, sanitizeLyon1Cookies, validateExternalCalendarUrl
} from '../server/lyon1-core.js';
import { boundedText, prepareRequest, publicError, readJson, RequestError } from '../server/api-request.js';
import { chargeRate, webSession } from '../server/web-session.js';

function feedUrl(value) {
  const url = boundedText(value, 4096).trim();
  if (!url) return '';
  try {
    return validateExternalCalendarUrl(url, true);
  } catch {
    throw new RequestError(400, 'Lien Lyon 1 invalide.');
  }
}

function publicLogin(result, stored) {
  const { session, calendarUrl, tomussRssUrl, adeDiagnostic, ...response } = result;
  return { ...response, hasAdeUrl: Boolean(stored.ade), hasTomussRssUrl: Boolean(stored.tomuss) };
}

export default async function handler(req, res) {
  try {
    if (!prepareRequest(req, res)) return;
    const body = readJson(req);
    const session = webSession(req, res);
    if (body.action === 'logout') {
      await session.logout();
      return res.status(200).json({ ok: true });
    }

    if (body.action === 'login') {
      const username = boundedText(body.username, 128).trim();
      const password = boundedText(body.password, 256);
      if (!username || !password) throw new RequestError(400, 'Identifiant et mot de passe requis.');
      await chargeRate(req, 'cas-login', username, 12);
      const result = await authenticateLyon1(username, password);
      if (!result.ok) return res.status(result.status || 401).json({ ok: false, error: result.error });
      const stored = {
        ade: feedUrl(result.calendarUrl), tomuss: feedUrl(result.tomussRssUrl),
        cookies: sanitizeLyon1Cookies(result.session)
      };
      await session.write('lyon1', stored);
      return res.status(200).json(publicLogin(result, stored));
    }

    const stored = await session.read('lyon1');
    const jar = stored?.cookies || [];
    if (body.action === 'import') {
      if (!stored) {
        await chargeRate(req, 'lyon1-import', null, 12);
        await session.write('lyon1', {
          ade: feedUrl(body.ade), tomuss: feedUrl(body.tomuss),
          cookies: sanitizeLyon1Cookies(body.session)
        });
      }
      return res.status(200).json({ ok: true });
    }

    if (body.action === 'configure') {
      await chargeRate(req, 'ade-configure', null, 30);
      const ade = feedUrl(body.ade);
      const tomuss = feedUrl(body.tomuss);
      const download = (url) => url ? fetchLyon1Feed(url, jar).catch(() => ({
        ok: false, error: 'Le flux Lyon 1 est momentanément indisponible.'
      })) : null;
      const [adeResult, tomussResult] = await Promise.all([download(ade), download(tomuss)]);
      await session.write('lyon1', { ade, tomuss, cookies: jar });
      return res.status(200).json({ ok: true, adeResult, tomussResult });
    }

    if (body.action === 'teacher_schedule') {
      const teacher = boundedText(body.teacherName, 200);
      const projectId = boundedText(body.projectId, 20, '1');
      const resourceId = boundedText(body.resourceId, 120);
      if (!/^\d+$/.test(projectId) || (resourceId && !/^\d+(?:,\d+)*$/.test(resourceId))) {
        throw new RequestError(400, 'Projet ou ressource ADE invalide.');
      }
      const mail = await session.read('mail');
      await chargeRate(req, 'ade-teacher', mail?.username, 30);
      const result = await fetchTeacherSchedule(
        teacher, jar, projectId, resourceId || null, mail?.username, mail?.password
      );
      const { session: updated, ...response } = result;
      if (updated && stored) {
        await session.update('lyon1', { ...stored, cookies: sanitizeLyon1Cookies(updated) });
      }
      return res.status(200).json(response);
    }

    if (body.action === 'fetch_ics') {
      const url = boundedText(body.url, 4096);
      await chargeRate(req, 'lyon1-ics', null, 60);
      const result = await fetchAuthenticatedIcs(url, jar);
      return res.status(result.ok ? 200 : 502).json(result);
    }

    if (body.action === 'fetch_feed' && ['ade', 'tomuss'].includes(body.service)) {
      if (!stored) throw new RequestError(401, 'Reconnecte-toi pour réactiver ce flux.');
      const url = stored[body.service];
      if (body.service === 'ade') {
        if (!url) return res.status(200).json({ ok: true, content: '' });
        await chargeRate(req, 'lyon1-feed', null, 120);
        const result = await fetchLyon1Feed(url, jar);
        return res.status(result.ok ? 200 : result.expired ? 401 : 502).json(result);
      }
      await chargeRate(req, 'lyon1-feed', null, 120);
      const mail = await session.read('mail');
      const [rssResult, snapResult] = await Promise.all([
        url ? fetchLyon1Feed(url, jar) : Promise.resolve({ ok: true, content: '' }),
        fetchTomussSnapshot(jar, mail?.username, mail?.password).catch(() => ({
          ok: false,
          tomussHtml: null
        }))
      ]);
      if (snapResult?.session?.length) {
        await session.update('lyon1', { ...stored, cookies: sanitizeLyon1Cookies(snapResult.session) });
      }
      const tomussHtml = snapResult?.tomussHtml || '';
      if (rssResult.ok || tomussHtml) {
        return res.status(200).json({
          ok: true,
          content: rssResult.ok ? rssResult.content : '',
          tomussHtml
        });
      }
      return res.status(rssResult.expired ? 401 : 502).json(rssResult);
    }

    throw new RequestError(400, 'Action inconnue.');
  } catch (error) {
    return publicError(res, error);
  }
}
