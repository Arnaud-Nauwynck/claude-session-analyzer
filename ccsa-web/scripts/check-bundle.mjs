/**
 * Fails when a viewer library is part of an initial bundle. Runs after `npm run build`:
 *
 *  1. the real app's scripts loaded by index.html (and their static imports) must not contain them;
 *  2. a second build of `src/bundle-check/main.ts`, which shows the lazy viewer, must have them in
 *     lazy chunks only. This one reads esbuild's metafile.
 */
import { execFileSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';

const FORBIDDEN = /node_modules\/(@codemirror|@lezer|codemirror|marked|highlight\.js|yaml|dompurify)\//;
const OUT = 'dist/bundle-check';

execFileSync(
  process.execPath,
  [
    'node_modules/@angular/cli/bin/ng.js',
    'build',
    '--browser=src/bundle-check/main.ts',
    `--output-path=${OUT}`,
    '--stats-json',
  ],
  { stdio: ['ignore', 'ignore', 'inherit'] },
);

/** Output files loaded up front: the entry scripts and everything they import statically. */
function initialOutputs(stats, entries) {
  const seen = new Set();
  const queue = [...entries];
  while (queue.length) {
    const name = queue.pop();
    if (seen.has(name) || !stats.outputs[name]) continue;
    seen.add(name);
    for (const i of stats.outputs[name].imports) {
      if (i.kind !== 'dynamic-import') queue.push(i.path);
    }
  }
  return seen;
}

const inputsOf = (stats, outputs) => outputs.flatMap((o) => Object.keys(stats.outputs[o].inputs));

const stats = JSON.parse(readFileSync(join(OUT, 'stats.json'), 'utf8'));
const scripts = (dir) =>
  [...readFileSync(join(dir, 'index.html'), 'utf8').matchAll(/<script src="([^"]+\.js)"/g)].map(
    (m) => m[1],
  );
const initial = initialOutputs(stats, scripts(join(OUT, 'browser')));
if (!initial.size) throw new Error('No initial script found in the bundle-check build');

const leaked = inputsOf(stats, [...initial]).filter((i) => FORBIDDEN.test(i));
if (leaked.length) {
  throw new Error(`Viewer libraries in the initial bundle:\n${leaked.slice(0, 10).join('\n')}`);
}
const lazy = inputsOf(
  stats,
  Object.keys(stats.outputs).filter((o) => !initial.has(o)),
);
for (const library of ['@codemirror', 'marked', 'highlight.js', 'yaml', 'dompurify']) {
  if (!lazy.some((i) => i.includes(`node_modules/${library}/`))) {
    throw new Error(`${library} is in no lazy chunk: the check no longer covers it`);
  }
}

// The real app has no stats file (the build does not ask for one): look for marker strings that
// survive minification in its initial scripts.
const MARKERS = { CodeMirror: 'cm-gutters', marked: 'marked()', 'highlight.js': 'highlightAuto' };
const lazyCode = Object.keys(stats.outputs)
  .filter((o) => o.endsWith('.js') && !initial.has(o))
  .map((o) => readFileSync(join(OUT, 'browser', o), 'utf8'))
  .join('\n');
for (const [library, marker] of Object.entries(MARKERS)) {
  if (!lazyCode.includes(marker)) throw new Error(`Marker of ${library} is outdated: ${marker}`);
}
const app = 'dist/ccsa-app/browser';
const html = readFileSync(join(app, 'index.html'), 'utf8');
const files = new Set([...html.matchAll(/(?:src|href)="([^"]+\.js)"/g)].map((m) => m[1]));
for (const file of files) {
  const code = readFileSync(join(app, file), 'utf8');
  for (const m of code.matchAll(/(?:\bfrom|\bimport)\s*"\.\/([^"]+\.js)"/g)) files.add(m[1]);
  for (const [library, marker] of Object.entries(MARKERS)) {
    if (code.includes(marker)) throw new Error(`${library} is in the initial bundle: ${file}`);
  }
}
console.log('Bundle check passed: viewer libraries are only in lazy chunks.');
