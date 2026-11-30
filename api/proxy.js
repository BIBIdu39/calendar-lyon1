import { fetchWithRedirects } from '../server/lyon1-core.js';
import { calendarUrl, isCalendar } from '../server/outbound.js';
import { prepareRequest, publicError, RequestError } from '../server/api-request.js';
import { chargeRate } from '../server/web-session.js';

export default async function handler(req, res) {
  try {
    if (!prepareRequest(req, res, 'GET')) return;
    let url;
    try {
      url = calendarUrl(req.query?.url);
    } catch {
      throw new RequestError(400, 'URL de calendrier invalide.');
    }
    if (process.env.NODE_ENV === 'production') await chargeRate(req, 'public-calendar', null, 60);
    const result = await fetchWithRedirects(null, url.toString(), {
      policy: 'public-calendar',
      headers: { Accept: 'text/calendar, text/plain' }
    }, 5);
    if (!result.res.ok || !isCalendar(result.text)) {
      throw new RequestError(422, 'La réponse distante ne contient pas de calendrier iCalendar valide.');
    }
    res.setHeader('Content-Type', 'text/calendar; charset=utf-8');
    return res.status(200).send(result.text);
  } catch (error) {
    return publicError(res, error);
  }
}
