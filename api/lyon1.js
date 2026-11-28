// @ts-nocheck
import {
  authenticateLyon1,
  fetchTeacherSchedule,
  fetchAuthenticatedIcs,
  fetchLyon1Feed
} from './lyon1-core.js';

export default async function handler(req, res) {
  res.setHeader('Cache-Control', 'no-store, no-cache, must-revalidate, private');
  res.setHeader('Pragma', 'no-cache');
  res.setHeader('X-Content-Type-Options', 'nosniff');
  res.setHeader('Access-Control-Allow-Methods', 'POST, OPTIONS');
  res.setHeader('Access-Control-Allow-Headers', 'Content-Type');

  const origin = req.headers?.origin;
  if (origin) {
    res.setHeader('Access-Control-Allow-Origin', origin);
    res.setHeader('Vary', 'Origin');
  }

  if (req.method === 'OPTIONS') {
    return res.status(200).end();
  }

  if (req.method !== 'POST') {
    return res.status(405).json({ ok: false, error: 'Méthode non autorisée' });
  }

  try {
    const body = typeof req.body === 'string' ? JSON.parse(req.body) : req.body || {};
    const { action } = body;

    if (action === 'login') {
      const username = String(body.username || '').trim();
      const password = String(body.password || '');
      if (username.length > 128 || password.length > 256) {
        return res.status(400).json({ ok: false, error: 'Identifiants trop longs.' });
      }
      const result = await authenticateLyon1(username, password);
      return res.status(result.status || 200).json(result);
    }

    if (action === 'teacher_schedule') {
      const result = await fetchTeacherSchedule(
        body.teacherName,
        body.session,
        body.projectId || '1',
        body.resourceId || null,
        body.username || null,
        body.password || null
      );
      return res.status(200).json(result);
    }

    if (action === 'fetch_ics') {
      const result = await fetchAuthenticatedIcs(body.url, body.session);
      return res.status(result.ok ? 200 : 502).json(result);
    }

    if (action === 'fetch_feed') {
      const result = await fetchLyon1Feed(body.url, body.session);
      return res.status(result.ok ? 200 : 502).json(result);
    }

    return res.status(400).json({ ok: false, error: 'Action inconnue' });
  } catch (err) {
    return res.status(500).json({
      ok: false,
      error: err?.message || 'Erreur interne lors de la communication avec Lyon 1'
    });
  }
}
