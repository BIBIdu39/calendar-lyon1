import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import test from 'node:test';
import lyon1 from '../api/lyon1.js';
import mail from '../api/mail.js';
import proxy from '../api/proxy.js';
import { buildAdeIcsUrl, extractCompactTomussHtml, sanitizeLyon1Cookies } from '../server/lyon1-core.js';
import { calendarUrl, isCalendar, isPublicAddress, isRss } from '../server/outbound.js';
import { clientIp, webSession } from '../server/web-session.js';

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

function mockSessionStorage(t) {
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
  return storage;
}

function requestWithSession(res) {
  return {
    headers: {
      cookie: res.headers['Set-Cookie'].map((value) => value.split(';')[0]).join('; ')
    }
  };
}

test('server sessions encrypt credentials, use opaque cookies and revoke both sections', async (t) => {
  const storage = mockSessionStorage(t);
  const created = response();
  const data = { username: 'student', password: 'a fake value used only in this test' };
  await webSession({ headers: {} }, created).write('mail', data);
  const browserCookies = created.headers['Set-Cookie'];
  assert.match(browserCookies[0], /Secure; SameSite=Strict; HttpOnly/);
  assert.ok(!JSON.stringify([...storage]).includes(data.password));
  assert.ok(!JSON.stringify(browserCookies).includes(data.username));
  const req = requestWithSession(created);
  const reused = webSession(req, response());
  assert.deepEqual(await reused.read('mail'), data);
  await reused.logout();
  await webSession(req, response()).update('mail', data);
  assert.equal(storage.size, 0);
});


test('a sync finishing after logout cannot restore the first account or change the second account', async (t) => {
  mockSessionStorage(t);
  const firstResponse = response();
  const first = webSession({ headers: {} }, firstResponse);
  const firstGrades = { profile: 'first-fixture', cookies: [] };
  const firstMail = { username: 'first-fixture', password: 'fake-first-password' };
  await first.write('lyon1', firstGrades);
  await first.write('mail', firstMail);
  const firstRequest = requestWithSession(firstResponse);

  const refresh = webSession(firstRequest, response());
  const pendingGrades = await refresh.read('lyon1');
  const pendingMail = await refresh.read('mail');
  assert.deepEqual(pendingGrades, firstGrades);
  assert.deepEqual(pendingMail, firstMail);

  await webSession(firstRequest, response()).logout();

  const secondResponse = response();
  const second = webSession({ headers: {} }, secondResponse);
  const secondGrades = { profile: 'second-fixture', cookies: [] };
  const secondMail = { username: 'second-fixture', password: 'fake-second-password' };
  await second.write('lyon1', secondGrades);
  await second.write('mail', secondMail);

  await refresh.update('lyon1', pendingGrades);
  await refresh.update('mail', pendingMail);

  const closed = webSession(firstRequest, response());
  assert.equal(await closed.read('lyon1'), null);
  assert.equal(await closed.read('mail'), null);
  const active = webSession(requestWithSession(secondResponse), response());
  assert.deepEqual(await active.read('lyon1'), secondGrades);
  assert.deepEqual(await active.read('mail'), secondMail);
});

test('web discards delayed account data after logout or mailbox replacement', { timeout: 5000 }, async (t) => {
  const { nativeBridge } = await import('../src/lib/native-bridge.ts');
  const storage = new Map([
    ['ladouapp_dev_setup', JSON.stringify({ hasAdeUrl: true })],
    ['douapp_web_mail_cfg', JSON.stringify({ enabled: true, username: 'first', host: 'mail.test', port: 993 })],
    ['douapp_mail_starred_uids', JSON.stringify([42])],
    ['douapp_mail_trash_uids', JSON.stringify([99])],
    ['douapp_mail_drafts', JSON.stringify([{ id: 'draft-1', to: 'prof@univ-lyon1.fr', subject: 'Test', body: 'Secret', mode: 'new', updatedAtIso: '2026-12-04T20:00:00Z' }])]
  ]);
  t.mock.method(globalThis, 'fetch', async (_path, request) => {
    const { action } = JSON.parse(request.body);
    const pending = delayed.get(action);
    if (pending) {
      delayed.delete(action);
      pending.started();
      return new Response(JSON.stringify(await pending.result));
    }
    return new Response(JSON.stringify({ ok: true, messages: [{ uid: 2, subject: 'Active' }] }));
  });
  const originalStorage = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  Object.defineProperty(globalThis, 'localStorage', {
    configurable: true,
    value: {
      getItem: (key) => storage.get(key) ?? null,
      setItem: (key, value) => storage.set(key, value),
      removeItem: (key) => storage.delete(key)
    }
  });
  t.after(() => {
    if (originalStorage) Object.defineProperty(globalThis, 'localStorage', originalStorage);
    else delete globalThis.localStorage;
  });

  const delayed = new Map();
  function delay(action) {
    const started = Promise.withResolvers();
    const result = Promise.withResolvers();
    delayed.set(action, { started: started.resolve, result: result.promise });
    return { started: started.promise, respond: result.resolve };
  }

  const calendar = delay('fetch_feed');
  const oldInbox = delay('older');
  const syncing = nativeBridge.syncService('ade');
  const loadingInbox = nativeBridge.fetchOlderMails(100);
  await Promise.all([calendar.started, oldInbox.started]);
  assert.equal((await nativeBridge.logoutAll()).ok, true);
  assert.equal(storage.has('douapp_mail_starred_uids'), false);
  assert.equal(storage.has('douapp_mail_trash_uids'), false);
  assert.equal(storage.has('douapp_mail_drafts'), false);
  await nativeBridge.configureMail('mail.test', 993, 'second', 'fake-password');
  calendar.respond({ ok: true, content: 'BEGIN:VCALENDAR\nEND:VCALENDAR' });
  oldInbox.respond({ ok: true, messages: [{ uid: 1, subject: 'Previous account' }] });
  assert.deepEqual(await syncing, { ok: false });
  assert.deepEqual(await loadingInbox, { ok: false });
  assert.equal(storage.has('ladouapp_dev_ade_ics'), false);
  assert.deepEqual(JSON.parse(storage.get('douapp_web_mails_json')), [{ uid: 2, subject: 'Active' }]);

  const sent = delay('sent');
  const loadingSent = nativeBridge.fetchSentMails();
  await sent.started;
  await nativeBridge.configureMail('mail.test', 993, 'third', 'fake-password');
  sent.respond({ ok: true, messages: [{ uid: 3, subject: 'Previous mailbox' }] });
  assert.deepEqual(await loadingSent, { ok: false });
  assert.equal(storage.has('douapp_web_sent_mails_json'), false);
  assert.equal((await nativeBridge.fetchSentMails()).ok, true);
  assert.deepEqual(JSON.parse(storage.get('douapp_web_sent_mails_json')), [{ uid: 2, subject: 'Active' }]);

  const older = delay('older');
  const loadingBeforeDisconnect = nativeBridge.fetchOlderMails(100);
  await older.started;
  assert.equal((await nativeBridge.disconnectMail()).ok, true);
  older.respond({ ok: true, messages: [{ uid: 4, subject: 'Disconnected mailbox' }] });
  assert.deepEqual(await loadingBeforeDisconnect, { ok: false });
  assert.equal(storage.has('douapp_web_mails_json'), false);
});

test('clientIp ignores spoofed x-vercel-forwarded-for outside Vercel runtime', (t) => {
  const prevVercel = process.env.VERCEL;
  const prevVercelEnv = process.env.VERCEL_ENV;
  delete process.env.VERCEL;
  delete process.env.VERCEL_ENV;
  t.after(() => {
    if (prevVercel !== undefined) process.env.VERCEL = prevVercel;
    else delete process.env.VERCEL;
    if (prevVercelEnv !== undefined) process.env.VERCEL_ENV = prevVercelEnv;
    else delete process.env.VERCEL_ENV;
  });

  const spoofedReq = {
    headers: { 'x-vercel-forwarded-for': '203.0.113.50' },
    socket: { remoteAddress: '::ffff:198.51.100.10' }
  };
  assert.equal(clientIp(spoofedReq), '198.51.100.10');

  process.env.VERCEL = '1';
  assert.equal(clientIp({
    headers: { 'x-vercel-forwarded-for': '203.0.113.50, 198.51.100.1' },
    socket: { remoteAddress: '10.0.0.2' }
  }), '203.0.113.50');
});

test('lyon1 import and fetch_ics enforce rate limits before outbound or session writes', async (t) => {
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

  let evalCalls = 0;
  t.mock.method(globalThis, 'fetch', async (_url, options) => {
    const [command] = JSON.parse(options.body);
    if (command === 'EVAL') {
      evalCalls += 1;
      return Response.json({ result: 999 });
    }
    return Response.json({ result: null });
  });

  const importRes = response();
  await lyon1({
    method: 'POST',
    headers: sameOrigin,
    socket: { remoteAddress: '198.51.100.25' },
    body: { action: 'import', ade: '', tomuss: '', session: [] }
  }, importRes);
  assert.equal(importRes.code, 429);

  const icsRes = response();
  await lyon1({
    method: 'POST',
    headers: sameOrigin,
    socket: { remoteAddress: '198.51.100.25' },
    body: { action: 'fetch_ics', url: 'https://edt.univ-lyon1.fr/jsp/custom/modules/plannings/anonymous_cal.jsp' }
  }, icsRes);
  assert.equal(icsRes.code, 429);
  assert.equal(evalCalls, 2);
});

test('validateExternalMailUrl and sanitizeMailAddress reject phishing, non-HTTPS, private and injection vectors', async () => {
  const { validateExternalMailUrl, sanitizeMailAddress } = await import('../src/lib/domain-policy.ts');

  const lyon1 = validateExternalMailUrl('http://tomuss.univ-lyon1.fr/S/2026');
  assert.ok(lyon1);
  assert.equal(lyon1.href, 'https://tomuss.univ-lyon1.fr/S/2026');
  assert.equal(lyon1.isLyon1, true);
  assert.equal(lyon1.isPunycode, false);

  const external = validateExternalMailUrl('https://moodle.example.org/course/view.php?id=12');
  assert.ok(external);
  assert.equal(external.isLyon1, false);
  assert.equal(external.hostname, 'moodle.example.org');

  const punycode = validateExternalMailUrl('https://xn--unv-lyon1-9db.fr/cas');
  assert.ok(punycode);
  assert.equal(punycode.isLyon1, false);
  assert.equal(punycode.isPunycode, true);

  // Blocked schemes, userinfo phishing, non-standard ports, private hosts & raw IP literals
  assert.equal(validateExternalMailUrl('http://evil.example.org/login'), null);
  assert.equal(validateExternalMailUrl('javascript:alert(1)'), null);
  assert.equal(validateExternalMailUrl('intent://scan/#Intent;scheme=zxing;end'), null);
  assert.equal(validateExternalMailUrl('https://cas.univ-lyon1.fr@evil.example.org/cas'), null);
  assert.equal(validateExternalMailUrl('https://user:secret@univ-lyon1.fr/'), null);
  assert.equal(validateExternalMailUrl('https://example.org:8443/path'), null);
  assert.equal(validateExternalMailUrl('https://localhost/admin'), null);
  assert.equal(validateExternalMailUrl('https://192.168.1.10/router'), null);
  assert.equal(validateExternalMailUrl('https://93.184.216.34/phish'), null);
  assert.equal(validateExternalMailUrl('https://intranet.local/doc'), null);

  assert.equal(sanitizeMailAddress('prof.dupont@univ-lyon1.fr'), 'prof.dupont@univ-lyon1.fr');
  assert.equal(sanitizeMailAddress('victim@univ-lyon1.fr\r\nBcc:evil@attacker.org'), null);
  assert.equal(sanitizeMailAddress('a@b.fr,c@d.fr'), null);
});

test('mail HTML stripping removes Outlook XML comments and decodes French UTF-8 entities and QP', async () => {
  const { stripHtml, decodeQuotedPrintable } = await import('../api/mail.js');
  const outlookHtml = `
    <html><head>
      <title>Mail</title>
      <!--[if gte mso 9]><xml>
        <o:OfficeDocumentSettings><o:PixelsPerInch>90</o:PixelsPerInch></o:OfficeDocumentSettings>
        <w:WordDocument><w:View>Clean</w:View><w:HyphenationZone>21</w:HyphenationZone>
        <w:SaveIfXMLInvalid>false</w:SaveIfXMLInvalid><w:IgnoreMixedContent>false</w:IgnoreMixedContent>
        <w:AlwaysShowPlaceholderText>false</w:AlwaysShowPlaceholderText>
        <w:LidThemeOther>FR</w:LidThemeOther><w:LidThemeAsian>X-NONE</w:LidThemeAsian>
        <w:LidThemeComplexScript>X-NONE</w:LidThemeComplexScript></w:WordDocument>
      </xml><![endif]-->
      <style>p { color: red; }</style>
    </head>
    <body><p>Bonjour &agrave; tous,</p><p>L&rsquo;examen d&#8217;&eacute;t&eacute; est report&eacute;.</p></body></html>
  `;
  const text = stripHtml(outlookHtml);
  assert.equal(text.includes('X-NONE'), false);
  assert.equal(text.includes('Clean'), false);
  assert.equal(text, 'Bonjour à tous,\nL’examen d’été est reporté.');
  assert.equal(decodeQuotedPrintable('R=C3=A9sultats d=E2=80=99examen'), 'Résultats d’examen');

  const sigHtml = '<div><p>Salut,</p></div>\r\n\r\n\r\n<div><p>À demain.</p></div><table><tr><td><img src="cid:logo.png"></td><td><span>Jean\nDupont</span></td><td>IUT\r\nLyon 1</td></tr></table>';
  const sigText = stripHtml(sigHtml);
  assert.equal(sigText.includes('\n\n\n'), false);
  assert.equal(sigText, 'Salut,\nÀ demain.\nJean Dupont · IUT Lyon 1');
});
