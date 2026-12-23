// Starts the ccsa server jar on a seeded, throw-away home for the Playwright suite.
//
// The corpus is every real-* fixture's Claude tree merged into one CLAUDE_CONFIG_DIR, so the
// grids have several projects and sessions to show. CCSA_HOME is wiped on each run, so the H2
// database starts empty and the suite never reads a developer's own ~/.ccsa or ~/.claude.
// Indexing is started by global-setup.ts once this server answers.
//
// CCSA_CAPTURE_DIR (optional) names a local capture folder whose projects/ tree is merged into
// the same CLAUDE_CONFIG_DIR on top of the fixtures, e.g. CCSA_CAPTURE_DIR=.ccsa/capture (relative
// paths resolve from the repository root). It is opt-in: unset, the suite uses fixtures only.
import { spawn } from 'node:child_process';
import { cpSync, existsSync, readdirSync, rmSync, mkdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const web = resolve(here, '..');
const work = join(here, '.work');
const corpus = resolve(web, '../ccsa-fixtures/src/test/resources/corpus');
const repo = resolve(web, '..');
const captureEnv = process.env.CCSA_CAPTURE_DIR;
const captureDir = captureEnv ? resolve(repo, captureEnv) : null;
const jar = resolve(web, '../ccsa-server/target/ccsa.jar');
const configDir = join(work, 'claude');
const home = join(work, 'ccsa-home');

if (!existsSync(jar)) {
  console.error(`Server jar missing: ${jar}. Build it first: ./mvnw -B -DskipTests package`);
  process.exit(1);
}

rmSync(work, { recursive: true, force: true });
mkdirSync(join(configDir, 'projects'), { recursive: true });
mkdirSync(home, { recursive: true });
for (const fixture of readdirSync(corpus).filter((name) => name.startsWith('real-'))) {
  const projects = join(corpus, fixture, 'claude', 'projects');
  if (existsSync(projects)) {
    cpSync(projects, join(configDir, 'projects'), { recursive: true });
  }
}
if (captureDir) {
  const projects = join(captureDir, 'projects');
  if (!existsSync(projects)) {
    console.error(`CCSA_CAPTURE_DIR has no projects/ folder: ${projects}`);
    process.exit(1);
  }
  cpSync(projects, join(configDir, 'projects'), { recursive: true });
}

const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, 'bin', 'java') : 'java';
const child = spawn(java, ['-jar', jar], {
  stdio: 'inherit',
  env: { ...process.env, CCSA_HOME: home, CLAUDE_CONFIG_DIR: configDir },
});
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.on(signal, () => child.kill(signal));
}
child.on('exit', (code) => process.exit(code ?? 0));
