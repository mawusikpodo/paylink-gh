// Builds the developer portal (#32) into the folder given as the first argument (default: site).
//   npm ci --prefix docs/portal && node docs/portal/build.mjs site
// One Redoc page per public API, bundled from docs/api through the gateway's eyes (redocly.yaml),
// and index.html with the error-code table generated from ErrorCode.java, so it never drifts.
import { execFileSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// @redocly/cli's version lives in package.json and package-lock.json (#82): run `npm ci` in docs/portal first.
const here = dirname(fileURLToPath(import.meta.url));
const redocly = join(here, 'node_modules', '.bin', 'redocly');
const repo = resolve(here, '../..');
const out = resolve(process.argv[2] ?? 'site');
const apis = {
  accounts: 'PayLink Accounts API',
  transfers: 'PayLink Transfers API',
  onboarding: 'PayLink Onboarding API',
};

if (!existsSync(redocly)) throw new Error('Run `npm ci` in docs/portal first: @redocly/cli is not installed');
mkdirSync(join(out, 'specs'), { recursive: true });
for (const [api, title] of Object.entries(apis)) {
  const spec = join(out, 'specs', `${api}.yaml`);
  execFileSync(redocly, ['bundle', api, '-o', spec], { cwd: here, stdio: 'inherit' });
  execFileSync(redocly, ['build-docs', spec, '-o', join(out, `${api}.html`), '--title', title],
    { cwd: here, stdio: 'inherit' });
}

// "    NAME(409, "Title")," lines of the enum, in their order.
const source = readFileSync(join(repo, 'libs/common/src/main/java/gh/paylink/common/ErrorCode.java'), 'utf8');
const codes = [...source.matchAll(/^\s+([A-Z_]+)\((\d{3}), "([^"]+)"\)/gm)];
if (codes.length === 0) throw new Error('No error codes found in ErrorCode.java');
const escape = (text) => text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const rows = codes
  .map(([, name, status, title]) => `          <tr><td><code>${name}</code></td><td>${status}</td><td>${escape(title)}</td></tr>`)
  .join('\n');
const index = readFileSync(join(here, 'index.html'), 'utf8');
if (!index.includes('<!-- ERROR_CODES -->')) throw new Error('index.html lost its ERROR_CODES marker');
writeFileSync(join(out, 'index.html'), index.replace('<!-- ERROR_CODES -->', rows));
copyFileSync(join(here, 'portal.css'), join(out, 'portal.css'));
console.log(`Portal built in ${out}: ${Object.keys(apis).length} APIs, ${codes.length} error codes`);
