import { readFile } from 'node:fs/promises';

const report = await readFile(process.argv[2], 'utf8');
const queries = [...report.matchAll(/^DOUAPP-MAVEN ([^:\r\n]+:[^:\r\n]+):([^\r\n]+)$/gm)]
  .map(([, name, version]) => ({ package: { ecosystem: 'Maven', name }, version }));
if (!queries.length) throw new Error('Empty Android dependency graph');

const response = await fetch('https://api.osv.dev/v1/querybatch', {
  method: 'POST',
  headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ queries }),
  signal: AbortSignal.timeout(30_000)
});
if (!response.ok) throw new Error(`OSV returned HTTP ${response.status}`);
const { results } = await response.json();
if (!Array.isArray(results) || results.length !== queries.length) {
  throw new Error('Incomplete OSV response');
}
let findings = 0;
results.forEach((result, index) => {
  for (const { id } of result.vulns || []) {
    const { package: { name }, version } = queries[index];
    console.error(`${name}:${version} ${id}`);
    findings++;
  }
});
console.info(`${queries.length} Maven coordinates checked, ${findings} findings.`);
if (findings) process.exitCode = 1;
