import test from 'node:test';
import assert from 'node:assert/strict';

import { parseICS } from '../src/lib/parser.ts';
import {
  parseTomussHtml,
  parseTomussRss,
  mergeRssIntoSemesters,
  findNewGrades,
  isTomussPlaceholderUe,
  isAbsenceOrAttendanceUe,
  cleanGradeTitle,
  sanitizeAndDeduplicateSemesters
} from '../src/lib/notes/tomussParser.ts';
import {
  calculateSemester,
  calculateCompetencies,
  computeUEAverage,
  findExplicitAverageGrade,
  isExplicitAverageGrade
} from '../src/lib/notes/gradeCalculator.ts';
import { IUT_DEPARTMENTS } from '../src/lib/notes/iutDepartments.ts';
import { validateLyon1FeedUrl, isLyon1Host, normalizeCalendarUrl } from '../src/lib/domain-policy.ts';
import { encodeProfileToQR, decodeQRToProfile } from '../src/lib/notes/qrShareService.ts';
import { DEFAULT_NOTES_SETTINGS } from '../src/lib/notes/types.ts';
import { isNewerSemver } from '../src/lib/updater.ts';

test('Domain policy allows only HTTPS *.univ-lyon1.fr hosts and upgrades http Lyon 1 URLs safely', () => {
  assert.equal(isLyon1Host('edt.univ-lyon1.fr'), true);
  assert.equal(isLyon1Host('tomuss.univ-lyon1.fr'), true);
  assert.equal(isLyon1Host('evil-univ-lyon1.fr'), false);
  assert.equal(isLyon1Host('localhost'), false);

  const valid = validateLyon1FeedUrl('webcal://edt.univ-lyon1.fr/jsp/custom/modules/plannings/anonymous_cal.jsp?resources=1');
  assert.equal(valid.ok, true);
  if (valid.ok) {
    assert.equal(valid.url.startsWith('https://edt.univ-lyon1.fr/'), true);
  }

  const httpUpgraded = validateLyon1FeedUrl('http://edt.univ-lyon1.fr/test.ics?a=1&amp;b=2');
  assert.equal(httpUpgraded.ok, true);
  if (httpUpgraded.ok) {
    assert.equal(httpUpgraded.url, 'https://edt.univ-lyon1.fr/test.ics?a=1&b=2');
  }

  assert.equal(normalizeCalendarUrl('http://evil.com/test.ics'), 'http://evil.com/test.ics');
  const externalHttpRejected = validateLyon1FeedUrl('http://evil.com/test.ics');
  assert.equal(externalHttpRejected.ok, false);

  const externalRejected = validateLyon1FeedUrl('https://evil.com/test.ics');
  assert.equal(externalRejected.ok, false);
});

test('DEFAULT_NOTES_SETTINGS matches App_Notes_V6 initial defaults', () => {
  assert.equal(DEFAULT_NOTES_SETTINGS.showSearchBar, false);
  assert.equal(DEFAULT_NOTES_SETTINGS.showAllFilter, false);
  assert.equal(DEFAULT_NOTES_SETTINGS.showWaitingFilter, false);
  assert.equal(DEFAULT_NOTES_SETTINGS.showEmptyFilter, false);
  assert.equal(DEFAULT_NOTES_SETTINGS.showAbsenceSections, false);
  assert.equal(DEFAULT_NOTES_SETTINGS.showAveragesTab, false);
  assert.equal(DEFAULT_NOTES_SETTINGS.hidePendingInAverages, true);
  assert.equal(DEFAULT_NOTES_SETTINGS.subjectSortOption, 'default');
  assert.equal(DEFAULT_NOTES_SETTINGS.notifAlertMode, 'high');
  assert.equal(DEFAULT_NOTES_SETTINGS.notifDetailMode, 'detailed');
  assert.equal(DEFAULT_NOTES_SETTINGS.hapticsEnabled, true);
  assert.equal(DEFAULT_NOTES_SETTINGS.coefOnboardingDone, false);
});

test('Tomuss placeholder section is never created and Handball/absence sections are flagged properly', () => {
  const unprefixedRss = `<?xml version="1.0" encoding="UTF-8"?>
  <rss version="2.0"><channel>
    <item>
      <title>Nouvelle note : DS1 : 15/20</title>
      <guid>rss-generic-1</guid>
      <description><![CDATA[Note saisie]]></description>
    </item>
  </channel></rss>`;

  const rssParsed = parseTomussRss(unprefixedRss);
  const mergedEmpty = mergeRssIntoSemesters([], rssParsed);
  assert.equal(mergedEmpty.length, 0);

  const payload = [
    ['Semesters', { 'Semestre 1': '/' }],
    [
      'Grades',
      [
        [
          {
            ue: 'R1.01-1',
            table_title: 'Initiation au développement',
            masters: [['Alice', 'Martin']],
            columns: [
              { the_id: 'c1', title: 'DS 1', type: 'note', minmax: '[0;20]' },
              { the_id: 'c2', title: 'Présence', type: 'presence' }
            ],
            line: [[14], [1]],
            stats: { c1: { average: 11.5, rank: 8, nr: 60 } }
          },
          {
            ue: 'SUAPS-HANDBALL',
            table_title: 'Handball',
            masters: [],
            columns: [
              { the_id: 'abs', title: 'Absences', type: 'note', minmax: '[0;10]' }
            ],
            line: [[2]],
            stats: {}
          }
        ]
      ]
    ]
  ];
  const html = `<script>display_update(${JSON.stringify(payload)}, "Top");</script>`;
  const sems = parseTomussHtml(html);
  assert.equal(sems[0].ues.length, 2);
  const devUe = sems[0].ues.find((u) => u.code === 'R1.01-1')!;
  const handballUe = sems[0].ues.find((u) => u.name === 'Handball')!;
  assert.equal(isAbsenceOrAttendanceUe(devUe), false);
  assert.equal(isAbsenceOrAttendanceUe(handballUe), true);
  assert.equal(isTomussPlaceholderUe({ id: 'Tomuss', code: 'Tomuss', name: 'Tomuss' }), true);
  assert.equal(isNewerSemver('v2.1.0', '2.0.0'), true);
  assert.equal(isNewerSemver('2.0.0', '2.0.0'), false);
});

test('Defensive parseICS parses valid courses and ignores malformed entries', () => {
  const ics = [
    'BEGIN:VCALENDAR',
    'VERSION:2.0',
    'BEGIN:VEVENT',
    'UID:course-1',
    'SUMMARY:R1.01 Initiation dev - CM',
    'DTSTART:20261012T080000Z',
    'DTEND:20261012T100000Z',
    'LOCATION:Amphi1',
    'DESCRIPTION:Enseignant : DUPONT Jean',
    'END:VEVENT',
    'BEGIN:VEVENT',
    'UID:broken-no-date',
    'SUMMARY:Broken course',
    'END:VEVENT',
    'END:VCALENDAR'
  ].join('\r\n');

  const events = parseICS(ics);
  assert.equal(events.length, 1);
  assert.equal(events[0].id, 'course-1');
  assert.equal(events[0].type, 'CM');
  assert.equal(events[0].location, 'Amphi 1');
  assert.equal(events[0].teacher, 'DUPONT Jean');
});

test('parseTomussHtml decodes display_update payload and filters admin columns', () => {
  const payload = [
    ['Semesters', { 'Semestre 1': '/' }],
    [
      'Grades',
      [
        [
          {
            ue: 'R1.01-1',
            table_title: 'Initiation au développement',
            masters: [['Alice', 'Martin']],
            columns: [
              { the_id: '0_0', title: 'Nom', type: 'str' },
              { the_id: 'c1', title: 'DS 1', type: 'note', minmax: '[0;20]' },
              { the_id: 'c2', title: 'TP Présence', type: 'presence' }
            ],
            line: [['Dupont'], [15.5], [1]],
            stats: { c1: { average: 12.2, rank: 5, nr: 60 } }
          }
        ]
      ]
    ]
  ];
  const html = `<script>display_update(${JSON.stringify(payload)}, "Top");</script>`;
  const sems = parseTomussHtml(html);

  assert.equal(sems.length, 1);
  assert.equal(sems[0].ues.length, 1);
  assert.equal(sems[0].ues[0].grades.length, 1);
  assert.equal(sems[0].ues[0].grades[0].numerator, 15.5);
  assert.equal(sems[0].ues[0].grades[0].rank, 5);
});

test('parseTomussRss + mergeRssIntoSemesters + findNewGrades work defensively', () => {
  const xml = `<?xml version="1.0" encoding="UTF-8"?>
  <rss version="2.0"><channel>
    <item>
      <title>[R1.02] TP Web : 16.5/20</title>
      <guid>grade-r102-1</guid>
      <description><![CDATA[Note : 16.5/20]]></description>
    </item>
    <item>
      <title>Entrée sans note</title>
      <guid>ignored</guid>
    </item>
  </channel></rss>`;

  const rssSem = parseTomussRss(xml);
  assert.equal(rssSem.length, 1);
  assert.equal(rssSem[0].ues[0].code, 'R1.02');
  assert.equal(rssSem[0].ues[0].grades[0].numerator, 16.5);

  const oldSems = parseTomussRss('<rss><channel></channel></rss>');
  assert.equal(oldSems.length, 0);

  const baseSems = [
    {
      id: 'current',
      name: 'S1',
      ues: [{ id: 'R1.02', code: 'R1.02', name: 'Web', teachers: [], grades: [] }]
    }
  ];
  const merged = mergeRssIntoSemesters(baseSems, rssSem);
  const diff = findNewGrades(baseSems, merged);
  assert.equal(diff.length, 1);
  assert.equal(diff[0].grade.numerator, 16.5);
});

test('parseTomussRss ignores dates/academic years and mergeRssIntoSemesters avoids duplicate module cards', () => {
  const xml = `<?xml version="1.0" encoding="UTF-8"?>
  <rss version="2.0"><channel>
    <item>
      <title>[R1.01] Annonce séance du 14/11 - Année 2026/2027</title>
      <guid>date-only</guid>
      <description><![CDATA[Cours déplacé au 14/11/2026 pour 2026/2027. Modules : 2/3]]></description>
    </item>
    <item>
      <title>[R1.01] DS1 Algorithmique : 15.5/20</title>
      <guid>rss-r101-ds1</guid>
      <description><![CDATA[Note : 15.5/20 (14/11)]]></description>
    </item>
    <item>
      <title>[R9.99] Module inconnu : 18/20</title>
      <guid>rss-unknown-mod</guid>
      <description><![CDATA[Note : 18/20]]></description>
    </item>
  </channel></rss>`;

  const rssSem = parseTomussRss(xml);
  assert.equal(rssSem.length, 1);
  // Date-only announcement "14/11" and "2026/2027" rejected; only real scores kept in RSS
  assert.equal(rssSem[0].ues.length, 2);
  const r101Rss = rssSem[0].ues.find((u) => u.code === 'R1.01');
  assert.ok(r101Rss);
  assert.equal(r101Rss.grades.length, 1);
  assert.equal(r101Rss.grades[0].numerator, 15.5);

  const htmlSems = [
    {
      id: 'current',
      name: 'Semestre Actuel',
      ues: [
        {
          id: 'UE-INF1001L',
          code: 'UE-INF1001L',
          name: 'R1.01 Initiation au développement',
          teachers: [],
          grades: [
            {
              id: 'html-ds1',
              title: 'DS1 Algorithmique',
              value: '15.5',
              numerator: 15.5,
              denominator: 20,
              average: 12,
              rank: 8,
              totalStudents: 90
            }
          ]
        }
      ]
    }
  ];

  const merged = mergeRssIntoSemesters(htmlSems, rssSem);
  // Never creates duplicate UE cards for [R1.01] or extra module card for [R9.99], and deduplicates DS1
  assert.equal(merged[0].ues.length, 1);
  assert.equal(merged[0].ues[0].code, 'UE-INF1001L');
  assert.equal(merged[0].ues[0].grades.length, 1);
});

test('gradeCalculator computes BUT semester & APC competencies accurately', () => {
  const ues = [
    {
      id: 'S1.01',
      code: 'S1.01',
      name: 'SAÉ Implémentation',
      teachers: [],
      grades: [{ id: 'g1', title: 'Rendu', value: '14', numerator: 14, denominator: 20, average: 12, rank: 10, totalStudents: 80 }]
    },
    {
      id: 'R1.01-1',
      code: 'R1.01-1',
      name: 'Init dev Partie 1',
      teachers: [],
      grades: [{ id: 'g2', title: 'DS', value: '12', numerator: 12, denominator: 20, average: 10, rank: 20, totalStudents: 80 }]
    },
    {
      id: 'R1.02',
      code: 'R1.02',
      name: 'Interfaces Web',
      teachers: [],
      grades: [{ id: 'g3', title: 'TP', value: '7', numerator: 7, denominator: 20, average: 11, rank: 70, totalStudents: 80 }]
    }
  ];

  const semRes = calculateSemester(ues, IUT_DEPARTMENTS[0], {}, {}, 'S1');
  assert.equal(semRes.hasEliminatoryMark, true);
  assert.equal(semRes.validationStatus, 'FAILING');

  const compRes = calculateCompetencies(ues, 'S1', 'A', {}, {
    'R1.02': [{ title: 'Rat', score: 15, denominator: 20 }]
  });
  const c1 = compRes.competencies.find((c) => c.competencyId === 'c1');
  assert.ok(c1 && c1.average !== null && c1.average > 12);
});

test('qrShareService round-trips coefficient profile and rejects invalid payloads', () => {
  const encoded = encodeProfileToQR({
    id: 'prof_1',
    name: 'Mon Groupe TD Élite',
    departmentId: 'info',
    semesterId: 'S2',
    parcours: 'A',
    customOverrides: { 'R2.01': 5.5, 'c1:S2.01': 42 },
    createdAt: 1,
    updatedAt: 1
  });
  assert.ok(encoded.startsWith('TOMUSS_COEFS:1:'));

  const decoded = decodeQRToProfile(encoded);
  assert.ok(decoded !== null);
  assert.equal(decoded.name, 'Mon Groupe TD Élite');
  assert.equal(decoded.departmentId, 'info');
  assert.equal(decoded.semesterId, 'S2');
  assert.equal(decoded.parcours, 'A');
  assert.equal(decoded.customOverrides?.['R2.01'], 5.5);

  assert.equal(decodeQRToProfile('not-valid-base64!!!'), null);
});

test('parseICS deduplicates identical VEVENTs, assigns unique IDs on colliding UIDs, and expands RRULEs', () => {
  const ics = [
    'BEGIN:VCALENDAR',
    'VERSION:2.0',
    'BEGIN:VEVENT',
    'UID:dup-uid',
    'SUMMARY:R3.01 Dev Web - TD',
    'DTSTART:20260914T080000Z',
    'DTEND:20260914T100000Z',
    'LOCATION:S01',
    'END:VEVENT',
    'BEGIN:VEVENT',
    'UID:dup-uid',
    'SUMMARY:R3.01 Dev Web - TD',
    'DTSTART:20260914T080000Z',
    'DTEND:20260914T100000Z',
    'LOCATION:S01',
    'END:VEVENT',
    'BEGIN:VEVENT',
    'UID:dup-uid',
    'SUMMARY:R3.02 Reseaux - TP',
    'DTSTART:20260915T100000Z',
    'DTEND:20260915T120000Z',
    'LOCATION:S02',
    'END:VEVENT',
    'BEGIN:VEVENT',
    'UID:recur-weekly',
    'SUMMARY:R3.03 Maths - CM',
    'DTSTART:20260921T090000Z',
    'DTEND:20260921T110000Z',
    'RRULE:FREQ=WEEKLY;COUNT=3',
    'LOCATION:Amphi1',
    'END:VEVENT',
    'END:VCALENDAR'
  ].join('\r\n');

  const events = parseICS(ics);
  // 1st dup kept, 2nd exact dup dropped, colliding UID gets unique id, 3 weekly occurrences expanded = 5 events
  assert.equal(events.length, 5);
  const uniqueIds = new Set(events.map((e) => e.id));
  assert.equal(uniqueIds.size, 5);
  assert.equal(events[0].id, 'dup-uid');
  assert.ok(events.some((e) => e.id.startsWith('dup-uid__')));
  const mathEvents = events.filter((e) => e.rawTitle.includes('R3.03'));
  assert.equal(mathEvents.length, 3);
  assert.equal(mathEvents[1].start.getTime() - mathEvents[0].start.getTime(), 7 * 86_400_000);
});

test('parseICS extracts BUT2 group tags and deduplicates near-identical events', () => {
  const ics = [
    'BEGIN:VCALENDAR',
    'VERSION:2.0',
    'BEGIN:VEVENT',
    'UID:ev-a',
    'SUMMARY:11 R3.01 Dev Web - TD',
    'DTSTART:20260916T080000Z',
    'DTEND:20260916T100000Z',
    'LOCATION:S12',
    'DESCRIPTION:\\nG2S3A\\nMARTIN Alice\\n',
    'END:VEVENT',
    'BEGIN:VEVENT',
    'UID:ev-b',
    'SUMMARY:R3.01 Dev Web - TD',
    'DTSTART:20260916T080000Z',
    'DTEND:20260916T100000Z',
    'LOCATION:S12',
    'DESCRIPTION:\\nRA1\\nMARTIN Alice\\n',
    'END:VEVENT',
    'BEGIN:VEVENT',
    'UID:ev-c',
    'SUMMARY:R3.04 Qualite - TP',
    'DTSTART:20260916T100000Z',
    'DTEND:20260916T120000Z',
    'LOCATION:S14',
    'DESCRIPTION:\\nRA1\\nDUPONT Jean\\n',
    'END:VEVENT',
    'END:VCALENDAR'
  ].join('\r\n');

  const events = parseICS(ics);
  assert.equal(events.length, 2);
  assert.equal(events[0].group, 'G2S3A');
  assert.equal(events[1].group, 'RA1');
});

test('cleanGradeTitle strips UE-... prefixes and deduplicates grades across HTML & RSS', () => {
  assert.equal(cleanGradeTitle('UE-INF1001L - DS1'), 'DS1');
  assert.equal(cleanGradeTitle('UE-IUTINFO-R2.01-2025-2026 : TP 2 : 16/20'), 'TP 2');
  assert.equal(cleanGradeTitle('[UE-INF2041L] Moyenne'), 'Moyenne');
  assert.equal(cleanGradeTitle('UE-INF1001L DS 1'), 'DS 1');
  assert.equal(cleanGradeTitle('UE-INF1001L:Contrôle Continu'), 'Contrôle Continu');

  const htmlPayload = [
    ['Semesters', { 'Semestre 2': '/' }],
    [
      'Grades',
      [
        [
          {
            ue: 'UE-INF2001L',
            table_title: 'R2.01 Développement orienté objet',
            masters: [],
            columns: [
              { the_id: 'c1', title: 'DS 1', type: 'note', minmax: '[0;20]' },
              { the_id: 'c2', title: 'UE-INF2001L - DS1', type: 'note', minmax: '[0;20]' },
              { the_id: 'c3', title: 'UE-INF2001L : TP1', type: 'note', minmax: '[0;20]' }
            ],
            line: [[14], [14], [16]],
            stats: { c1: { average: 11.2, rank: 10, nr: 80 } }
          }
        ]
      ]
    ]
  ];
  const htmlSems = parseTomussHtml(`<script>display_update(${JSON.stringify(htmlPayload)}, "Top");</script>`);
  assert.equal(htmlSems[0].ues[0].grades.length, 2);
  assert.equal(htmlSems[0].ues[0].grades[0].title, 'DS 1');
  assert.equal(htmlSems[0].ues[0].grades[0].average, 11.2);
  assert.equal(htmlSems[0].ues[0].grades[1].title, 'TP1');

  const rssXml = `<?xml version="1.0" encoding="UTF-8"?>
  <rss version="2.0"><channel>
    <item>
      <title>UE-INF2001L-2025-S2 - DS1 : 14.5/20</title>
      <guid>rss-new-ds1</guid>
      <pubDate>Tue, 10 Nov 2026 12:00:00 +0000</pubDate>
      <description><![CDATA[UE: UE-INF2001L | Note : 14.5/20]]></description>
    </item>
    <item>
      <title>UE-INF2001L-2025-S2 - DS1 : 14/20</title>
      <guid>rss-old-ds1</guid>
      <pubDate>Mon, 09 Nov 2026 12:00:00 +0000</pubDate>
      <description><![CDATA[UE: UE-INF2001L | Note : 14/20]]></description>
    </item>
    <item>
      <title>UE-INF2001L : TP 1 : 16/20</title>
      <guid>rss-tp1</guid>
      <description><![CDATA[Note : 16/20]]></description>
    </item>
  </channel></rss>`;

  const rssSems = parseTomussRss(rssXml);
  assert.equal(rssSems[0].ues[0].grades.length, 2);
  assert.equal(rssSems[0].ues[0].grades[0].title, 'DS1');
  assert.equal(rssSems[0].ues[0].grades[0].numerator, 14.5);

  const merged = mergeRssIntoSemesters(htmlSems, rssSems);
  assert.equal(merged[0].ues[0].grades.length, 2);
  assert.equal(merged[0].ues[0].grades[0].title, 'DS 1');
  assert.equal(merged[0].ues[0].grades[0].numerator, 14.5);
  assert.equal(merged[0].ues[0].grades[0].average, 11.2);
  assert.equal(merged[0].ues[0].grades[1].title, 'TP1');

  // Sanitizing cached semesters cleans previously saved duplicates and UE- prefixes
  const sanitized = sanitizeAndDeduplicateSemesters([
    {
      id: 'current',
      name: 'S2',
      ues: [
        {
          id: 'UE-INF2001L',
          code: 'UE-INF2001L',
          name: 'POO',
          teachers: [],
          grades: [
            { id: '1', title: 'DS1', value: '15', numerator: 15, denominator: 20, average: 12, rank: 5, totalStudents: 50 },
            { id: '2', title: 'UE-INF2001L - DS 1', value: '15', numerator: 15, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
          ]
        }
      ]
    }
  ]);
  assert.equal(sanitized[0].ues[0].grades.length, 1);
  assert.equal(sanitized[0].ues[0].grades[0].title, 'DS1');
});

test('computeUEAverage uses explicit Moyenne grade when present and ignores Moyenne TP', () => {
  const ueWithMoyenne = {
    id: 'R2.01',
    code: 'R2.01',
    name: 'Dev Objet',
    teachers: [],
    grades: [
      { id: 'g1', title: 'DS1', value: '10', numerator: 10, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
      { id: 'g2', title: 'TP1', value: '18', numerator: 18, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
      { id: 'g3', title: 'Moyenne', value: '12.4', numerator: 12.4, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
    ]
  };
  assert.equal(computeUEAverage(ueWithMoyenne), 12.4);

  const ueWithPendingMoyenne = {
    ...ueWithMoyenne,
    grades: [
      ueWithMoyenne.grades[0],
      ueWithMoyenne.grades[1],
      { id: 'g3', title: 'Moyenne', value: 'En attente', numerator: 0, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
    ]
  };
  assert.equal(computeUEAverage(ueWithPendingMoyenne), 14);

  const ueWithMoyenneTp = {
    ...ueWithMoyenne,
    grades: [
      { id: 'g1', title: 'DS', value: '10', numerator: 10, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
      { id: 'g2', title: 'Moyenne TP', value: '16', numerator: 16, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
    ]
  };
  assert.equal(computeUEAverage(ueWithMoyenneTp), 13);
});

test('sanitizeAndDeduplicateSemesters merges duplicate subjects with fewer grades while preserving R1.01-1 vs R1.01-2', () => {
  const sanitized = sanitizeAndDeduplicateSemesters([
    {
      id: 'current',
      name: 'S2',
      ues: [
        {
          id: 'UE-INF2001L',
          code: 'UE-INF2001L',
          name: 'R2.01 Développement orienté objet',
          teachers: ['Prof A'],
          grades: [
            { id: 'g1', title: 'DS1', value: '14', numerator: 14, denominator: 20, average: 11, rank: 8, totalStudents: 60 },
            { id: 'g2', title: 'TP1', value: '16', numerator: 16, denominator: 20, average: 13, rank: 5, totalStudents: 60 },
            { id: 'g3', title: 'Moyenne', value: '15', numerator: 15, denominator: 20, average: 12, rank: 6, totalStudents: 60 }
          ]
        },
        {
          id: 'UE-INF2001L-ALT',
          code: 'R2.01',
          name: 'R2.01',
          teachers: [],
          grades: [
            { id: 'g1b', title: 'DS1', value: '14', numerator: 14, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
            { id: 'g2b', title: 'TP1', value: '16', numerator: 16, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
          ]
        },
        {
          id: 'UE-MATH-1',
          code: 'UE-MATH-A',
          name: 'Mathématiques discrètes',
          teachers: [],
          grades: [
            { id: 'm1', title: 'CC1', value: '12', numerator: 12, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
            { id: 'm2', title: 'CC2', value: '15', numerator: 15, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
          ]
        },
        {
          id: 'UE-MATH-2',
          code: 'UE-MATH-B',
          name: 'Mathématiques discrètes (G1)',
          teachers: [],
          grades: [
            { id: 'm1b', title: 'CC1', value: '12', numerator: 12, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
          ]
        },
        {
          id: 'R1.01-1',
          code: 'R1.01-1',
          name: 'Initiation au développement Partie 1',
          teachers: [],
          grades: [{ id: 'p1', title: 'DS1', value: '13', numerator: 13, denominator: 20, average: 0, rank: -1, totalStudents: -1 }]
        },
        {
          id: 'R1.01-2',
          code: 'R1.01-2',
          name: 'Initiation au développement Partie 2',
          teachers: [],
          grades: [{ id: 'p2', title: 'DS1', value: '17', numerator: 17, denominator: 20, average: 0, rank: -1, totalStudents: -1 }]
        }
      ]
    }
  ]);

  const ues = sanitized[0].ues;
  assert.equal(ues.length, 4);
  const dev = ues.find((u) => u.name.includes('Développement orienté objet'))!;
  assert.ok(dev);
  assert.equal(dev.grades.length, 3);
  const math = ues.find((u) => u.name.includes('Mathématiques discrètes'))!;
  assert.ok(math);
  assert.equal(math.grades.length, 2);
  assert.ok(ues.some((u) => u.code === 'R1.01-1'));
  assert.ok(ues.some((u) => u.code === 'R1.01-2'));
});

test('parseTomussRss preserves decimal and small-scale scores like 5.5/9 without confusing dd/mm/yyyy dates (e.g. 04/12/2026 -> 4/12)', () => {
  const xml = `<?xml version="1.0" encoding="UTF-8"?>
  <rss version="2.0"><channel>
    <item>
      <title>[R1.01] TP Noté : 5.5/9</title>
      <guid>rss-55-9</guid>
      <pubDate>Fri, 04 Dec 2026 12:00:00 +0000</pubDate>
      <description><![CDATA[Saisie le 04/12/2026 : 5.5/9]]></description>
    </item>
    <item>
      <title>[R1.01] Quiz virgule : 5,5/9</title>
      <guid>rss-55-9-comma</guid>
      <description><![CDATA[Publié le 4/12/2026]]></description>
    </item>
    <item>
      <title>[R1.01] QCM : 8/10</title>
      <guid>rss-8-10</guid>
      <description><![CDATA[Note : 8/10 (04/12)]]></description>
    </item>
    <item>
      <title>[R1.01] Annonce du 04/12/2026</title>
      <guid>rss-date-only-full</guid>
      <description><![CDATA[Séance reportée au 04/12/2026]]></description>
    </item>
  </channel></rss>`;

  const rssSem = parseTomussRss(xml);
  assert.equal(rssSem.length, 1);
  assert.equal(rssSem[0].ues.length, 1);
  const grades = rssSem[0].ues[0].grades;
  assert.equal(grades.length, 3);

  const g55 = grades.find((g) => g.id === 'rss-55-9')!;
  assert.equal(g55.numerator, 5.5);
  assert.equal(g55.denominator, 9);
  assert.equal(g55.value, '5.5');

  const gComma = grades.find((g) => g.id === 'rss-55-9-comma')!;
  assert.equal(gComma.numerator, 5.5);
  assert.equal(gComma.denominator, 9);

  const g810 = grades.find((g) => g.id === 'rss-8-10')!;
  assert.equal(g810.numerator, 8);
  assert.equal(g810.denominator, 10);

  // Cached bad 4/12 grade self-heals when merged with the fixed RSS parse
  const cachedBad = [
    {
      id: 'current',
      name: 'Semestre Actuel',
      ues: [
        {
          id: 'R1.01',
          code: 'R1.01',
          name: 'R1.01',
          teachers: [],
          grades: [
            {
              id: 'rss-55-9',
              title: 'TP Noté',
              value: '4',
              numerator: 4,
              denominator: 12,
              average: 0,
              rank: -1,
              totalStudents: -1,
              dateIso: 'Fri, 04 Dec 2026 12:00:00 +0000'
            }
          ]
        }
      ]
    }
  ];
  const healed = mergeRssIntoSemesters(cachedBad, rssSem);
  const healedGrade = healed[0].ues[0].grades.find((g) => g.id === 'rss-55-9')!;
  assert.equal(healedGrade.numerator, 5.5);
  assert.equal(healedGrade.denominator, 9);
  assert.equal(healedGrade.value, '5.5');
});

test('computeUEAverage weights sub-20 grades proportionally to their denominator', () => {
  // 14/20 + 5.5/9 => (14 + 5.5) / (20 + 9) * 20 = 13.45/20 (not (14 + 12.22)/2 = 13.11)
  const uePartial = {
    id: 'R1.01',
    code: 'R1.01',
    name: 'Test',
    teachers: [],
    grades: [
      { id: 'g1', title: 'DS1', value: '14', numerator: 14, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
      { id: 'g2', title: 'Partie 1', value: '5.5', numerator: 5.5, denominator: 9, average: 0, rank: -1, totalStudents: -1 }
    ]
  };
  assert.equal(computeUEAverage(uePartial), 13.45);

  // 14/20 + subset of 3 sub-grades (5.5/9 + 4/6 + 3.5/5 = 13/20) => (14 + 13) / 40 * 20 = 13.5/20
  const ueSubset = {
    ...uePartial,
    grades: [
      ...uePartial.grades,
      { id: 'g3', title: 'Partie 2', value: '4', numerator: 4, denominator: 6, average: 0, rank: -1, totalStudents: -1 },
      { id: 'g4', title: 'Partie 3', value: '3.5', numerator: 3.5, denominator: 5, average: 0, rank: -1, totalStudents: -1 }
    ]
  };
  assert.equal(computeUEAverage(ueSubset), 13.5);
});

test('parseTomussRss extracts rank, totalStudents and promo average and merge updates stale stats', () => {
  const xml = `<?xml version="1.0" encoding="UTF-8"?>
  <rss version="2.0"><channel>
    <item>
      <title>[R2.01] DS2 : 17/20</title>
      <guid>rss-r201-ds2</guid>
      <pubDate>Tue, 15 Dec 2026 10:00:00 +0000</pubDate>
      <description><![CDATA[Note : 17/20 | Moyenne promo : 12.4/20 | Rang : 4/72]]></description>
    </item>
    <item>
      <title>[R2.01] TP3 : 8/10</title>
      <guid>rss-r201-tp3</guid>
      <pubDate>Tue, 15 Dec 2026 11:00:00 +0000</pubDate>
      <description><![CDATA[Note : 8/10 - Moyenne classe : 6/10 - 9ème sur 68]]></description>
    </item>
  </channel></rss>`;

  const rssSem = parseTomussRss(xml);
  assert.equal(rssSem.length, 1);
  const ds2 = rssSem[0].ues[0].grades.find((g) => g.id === 'rss-r201-ds2')!;
  assert.equal(ds2.rank, 4);
  assert.equal(ds2.totalStudents, 72);
  assert.equal(ds2.average, 12.4);

  const tp3 = rssSem[0].ues[0].grades.find((g) => g.id === 'rss-r201-tp3')!;
  assert.equal(tp3.rank, 9);
  assert.equal(tp3.totalStudents, 68);
  assert.equal(tp3.average, 12);

  // Merging RSS with richer/newer rank updates an existing grade that previously had rank -1
  const existing = [
    {
      id: 'current',
      name: 'S2',
      ues: [
        {
          id: 'R2.01',
          code: 'R2.01',
          name: 'Dev Objet',
          teachers: [],
          grades: [
            {
              id: 'html-ds2',
              title: 'DS2',
              value: '17',
              numerator: 17,
              denominator: 20,
              average: 0,
              rank: -1,
              totalStudents: -1
            }
          ]
        }
      ]
    }
  ];
  const merged = mergeRssIntoSemesters(existing, rssSem);
  const mergedDs2 = merged[0].ues[0].grades.find((g) => g.title === 'DS2')!;
  assert.equal(mergedDs2.rank, 4);
  assert.equal(mergedDs2.totalStudents, 72);
  assert.equal(mergedDs2.average, 12.4);
});

test('isExplicitAverageGrade & findExplicitAverageGrade detect hidden Moyenne grades while excluding sub-averages', () => {
  const grades = [
    { id: '1', title: 'DS1', value: '12', numerator: 12, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
    { id: '2', title: 'Moyenne TP', value: '16', numerator: 16, denominator: 20, average: 0, rank: -1, totalStudents: -1 },
    { id: '3', title: 'Moyenne', value: '13.5', numerator: 13.5, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
  ];

  assert.equal(isExplicitAverageGrade(grades[0], 'R2.01'), false);
  assert.equal(isExplicitAverageGrade(grades[1], 'R2.01'), false);
  assert.equal(isExplicitAverageGrade(grades[2], 'R2.01'), true);
  assert.equal(findExplicitAverageGrade(grades, 'R2.01')?.id, '3');

  const pendingMoy = [
    grades[0],
    { id: '4', title: 'Moyenne', value: 'En attente', numerator: 0, denominator: 20, average: 0, rank: -1, totalStudents: -1 }
  ];
  assert.equal(isExplicitAverageGrade(pendingMoy[1], 'R2.01'), true);
  assert.equal(findExplicitAverageGrade(pendingMoy, 'R2.01'), undefined);

  const semRes = calculateSemester(
    [{ id: 'R2.01', code: 'R2.01', name: 'Dev', teachers: [], grades }],
    IUT_DEPARTMENTS[0],
    {},
    {},
    'S2'
  );
  assert.equal(semRes.subjects[0].currentAverage, 13.5);
  assert.equal(semRes.subjects[0].gradedCount, 2);
});
