import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import test from 'node:test';
import lyon1 from '../api/lyon1.js';
import mail from '../api/mail.js';
import proxy from '../api/proxy.js';
import { buildAdeIcsUrl, extractCompactTomussHtml, sanitizeLyon1Cookies } from '../server/lyon1-core.js';
import { calendarUrl, isCalendar, isPublicAddress, isRss } from '../server/outbound.js';
import { webSession } from '../server/web-session.js';

function response() {
  return {
    headers: {},
    setHeader(name, value) { this.headers[name] = value; },
    status(code) { this.code = code; return this; },
    json(payload) { this.payload = payload; return this; }
  };
}

const sameOrigin = {
  host: 'douapp.example.com',
  origin: 'https://douapp.example.com',
  'sec-fetch-site': 'same-origin',
  'content-type': 'application/json',
  'x-douapp-request': '1'
};

test('ADE keeps literal commas in generated and supplied resource queries', () => {
  const generated = buildAdeIcsUrl('47168,12102');
  assert.match(generated, /resources=47168,12102&/);
  assert.equal(calendarUrl(generated, 'lyon1').href, generated);
  const historical = generated.replace('47168,12102', '47168%2C12102');
  assert.equal(calendarUrl(historical, 'lyon1').href, historical);
});

test('outbound URL and address policies distinguish supported public destinations', () => {
  assert.equal(calendarUrl('webcal://example.com/agenda.ics').protocol, 'https:');
  assert.throws(() => calendarUrl('http://example.com/agenda.ics'));
  assert.throws(() => calendarUrl('https://example.com:444/agenda.ics'));
  assert.throws(() => calendarUrl('https://localhost/agenda.ics'));
  assert.throws(() => calendarUrl('https://example.com/agenda.ics', 'lyon1'));
  assert.throws(() => calendarUrl('https://example.com/agenda.ics?token=fixture', 'public-calendar'));
  assert.equal(isPublicAddress('192.168.0.8'), false);
  assert.equal(isPublicAddress('fd00::1'), false);
  assert.equal(isPublicAddress('1.1.1.1'), true);
});

test('complete empty calendar and RSS snapshots are accepted, login HTML is rejected', () => {
  assert.equal(isCalendar('BEGIN:VCALENDAR\r\nVERSION:2.0\r\nEND:VCALENDAR\r\n'), true);
  assert.equal(isCalendar('BEGIN:VCALENDAR\nVERSION:2.0'), false);
  assert.equal(isRss('<?xml version="1.0"?><rss><channel/></rss>'), true);
  assert.equal(isRss('<html><title>Login</title></html>'), false);
});

test('Tomuss retains the notes payload without persisting the authenticated page', () => {
  const html = '<link href="/rss/fixture-secret"><script>display_update(["Grades"], "Top");</script>';
  assert.equal(extractCompactTomussHtml(html), '<script>display_update(["Grades"], "Top")</script>');
});

test('API guards reject unexpected origins, content and actions before connecting to services', async () => {
  const invalidOrigin = response();
  await lyon1({
    method: 'POST', headers: { ...sameOrigin, origin: 'https://elsewhere.example.com' }, body: {}
  }, invalidOrigin);
  assert.equal(invalidOrigin.code, 403);
  assert.equal(invalidOrigin.headers['Access-Control-Allow-Origin'], undefined);
  assert.match(invalidOrigin.headers['Cache-Control'], /no-store/);

  const wrongContent = response();
  await lyon1({ method: 'POST', headers: { ...sameOrigin, 'content-type': 'text/plain' }, body: {} }, wrongContent);
  assert.equal(wrongContent.code, 415);

  const missingCsrf = response();
  await lyon1({
    method: 'POST', headers: { ...sameOrigin, cookie: '__Host-douapp=fixture' }, body: { action: 'logout' }
  }, missingCsrf);
  assert.equal(missingCsrf.code, 403);

  const invalidAction = response();
  await mail({ method: 'POST', headers: sameOrigin, body: { action: 'unknown' } }, invalidAction);
  assert.equal(invalidAction.code, 400);

  const wrongMethod = response();
  await proxy({ method: 'POST', headers: sameOrigin }, wrongMethod);
  assert.equal(wrongMethod.code, 405);
});

test('CAS cookie import confines entries to Lyon 1 and discards expired values', () => {
  const result = sanitizeLyon1Cookies([
    { domain: 'cas.univ-lyon1.fr', path: '/cas', name: 'CAS', value: 'sample-valid', hostOnly: true },
    { domain: 'cas.univ-lyon1.fr', path: '/cas', name: 'OLD', value: 'sample-expired', expiresAt: 1 },
    { domain: 'elsewhere.example.com', path: '/', name: 'CAS', value: 'sample-foreign' }
  ]);
  assert.deepEqual(result.map(({ domain, name, path }) => ({ domain, name, path })),
    [{ domain: 'cas.univ-lyon1.fr', name: 'CAS', path: '/cas' }]);
});

test('server sessions encrypt credentials, use opaque cookies and revoke both sections', async (t) => {
  const env = {
    DOUAPP_SESSION_REDIS_URL: 'https://redis.example.com',
    DOUAPP_SESSION_REDIS_TOKEN: randomBytes(16).toString('hex'),
    DOUAPP_SESSION_KEY: randomBytes(32).toString('base64')
  };
  for (const [name, value] of Object.entries(env)) {
    const previous = process.env[name];
    process.env[name] = value;
    t.after(() => {
      if (previous === undefined) delete process.env[name];
      else process.env[name] = previous;
    });
  }
  const storage = new Map();
  t.mock.method(globalThis, 'fetch', async (_url, options) => {
    const [command, key, value, flag] = JSON.parse(options.body);
    if (command === 'SET' && (flag !== 'XX' || storage.has(key))) storage.set(key, value);
    if (command === 'DEL') {
      storage.delete(key);
      if (value) storage.delete(value);
    }
    return Response.json({ result: command === 'GETEX' ? storage.get(key) ?? null : 'OK' });
  });
  const created = response();
  const data = { username: 'student', password: 'a fake value used only in this test' };
  await webSession({ headers: {} }, created).write('mail', data);
  const browserCookies = created.headers['Set-Cookie'];
  assert.match(browserCookies[0], /Secure; SameSite=Strict; HttpOnly/);
  assert.ok(!JSON.stringify([...storage]).includes(data.password));
  assert.ok(!JSON.stringify(browserCookies).includes(data.username));
  const cookie = browserCookies.map((value) => value.split(';')[0]).join('; ');
  const reused = webSession({ headers: { cookie } }, response());
  assert.deepEqual(await reused.read('mail'), data);
  await reused.logout();
  await webSession({ headers: { cookie } }, response()).update('mail', data);
  assert.equal(storage.size, 0);
});
