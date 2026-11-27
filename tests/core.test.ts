import test from 'node:test';
import assert from 'node:assert/strict';

import { parseICS } from '../src/lib/parser.ts';
import {
  parseTomussHtml,
  parseTomussRss,
  mergeRssIntoSemesters,
  findNewGrades
} from '../src/lib/notes/tomussParser.ts';
import { calculateSemester, calculateCompetencies } from '../src/lib/notes/gradeCalculator.ts';
import { IUT_DEPARTMENTS } from '../src/lib/notes/iutDepartments.ts';
import { validateLyon1FeedUrl, isLyon1Host, normalizeCalendarUrl } from '../src/lib/domain-policy.ts';
import { encodeProfileToQR, decodeQRToProfile } from '../src/lib/notes/qrShareService.ts';
import { DEFAULT_NOTES_SETTINGS } from '../src/lib/notes/types.ts';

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
  assert.equal(DEFAULT_NOTES_SETTINGS.showAveragesTab, false);
  assert.equal(DEFAULT_NOTES_SETTINGS.hidePendingInAverages, true);
  assert.equal(DEFAULT_NOTES_SETTINGS.subjectSortOption, 'default');
  assert.equal(DEFAULT_NOTES_SETTINGS.notifAlertMode, 'high');
  assert.equal(DEFAULT_NOTES_SETTINGS.notifDetailMode, 'detailed');
  assert.equal(DEFAULT_NOTES_SETTINGS.hapticsEnabled, true);
  assert.equal(DEFAULT_NOTES_SETTINGS.coefOnboardingDone, false);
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
      ues: [{ id: 'R1.01', code: 'R1.01', name: 'Dev', teachers: [], grades: [] }]
    }
  ];
  const merged = mergeRssIntoSemesters(baseSems, rssSem);
  const diff = findNewGrades(baseSems, merged);
  assert.equal(diff.length, 1);
  assert.equal(diff[0].grade.numerator, 16.5);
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
