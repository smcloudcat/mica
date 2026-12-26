const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.resolve(__dirname, '..');
const read = (rel) => fs.readFileSync(path.join(root, rel), 'utf8');

function slice(source, startMarker, endMarker) {
  const start = source.indexOf(startMarker);
  assert.notEqual(start, -1, `missing slice start: ${startMarker}`);
  const end = source.indexOf(endMarker, start + startMarker.length);
  assert.notEqual(end, -1, `missing slice end after ${startMarker}: ${endMarker}`);
  return source.slice(start, end);
}

function matches(pattern, text) {
  return [...text.matchAll(pattern)].map((m) => m[1]);
}

function listOfContainsStrings(text) {
  return [...text.matchAll(/List\.of\(([^)]*)\)\.contains\(action\)/g)]
    .flatMap((m) => matches(/"([^"]+)"/g, m[1]));
}

function codeBridgeActions() {
  const preloadSource = read('desktop/preload.cjs');
  const preloadBlock = slice(preloadSource, 'const actions = new Set([', ']);');
  const winPreload = new Set(matches(/'([^']+)'/g, preloadBlock));

  const mainSource = read('desktop/main.cjs');
  const dispatchBody = slice(mainSource, 'async function dispatch(', 'throw new Error("不支持的操作")');
  const arrayIncludes = [...dispatchBody.matchAll(/\[[^\]]*\]\.includes\(action\)/g)]
    .flatMap((m) => matches(/['"]([^'"]+)['"]/g, m[0]));
  const winDispatch = new Set([
    ...matches(/case ['"]([^'"]+)['"]/g, dispatchBody),
    ...arrayIncludes,
    ...matches(/action === ['"]([^'"]+)['"]/g, dispatchBody),
  ]);

  const java = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const postMessage = slice(java, '@JavascriptInterface public void postMessage(String raw)', 'private void reply(');
  const dispatch = slice(java, 'private Object dispatch(', 'default: throw new IllegalArgumentException("不支持的原生操作")');
  const asyncDispatch = slice(java, 'private Object asyncDispatch(', 'default: throw new IllegalArgumentException("不支持的异步操作")');
  const android = new Set([
    ...matches(/action\.equals\("([^"]+)"\)/g, postMessage),
    ...listOfContainsStrings(postMessage),
    ...matches(/case "([^"]+)"/g, dispatch),
    ...matches(/case "([^"]+)"/g, asyncDispatch),
  ]);
  return { winPreload, winDispatch, android };
}

function docBridgeRows() {
  const doc = read('docs/bridge-protocol.md');
  const rows = [...doc.matchAll(/^\|\s*`([^`]+)`\s*\|\s*(✓|—)\s*\|\s*(✓|—)\s*\|[^\n]*$/gm)]
    .map((m) => ({ action: m[1], windows: m[2] === '✓', android: m[3] === '✓' }));
  return rows;
}

const sorted = (set) => [...set].sort((a, b) => a.localeCompare(b));

test('bridge protocol doc action table matches preload, desktop dispatch and Android handlers exactly', () => {
  const { winPreload, winDispatch, android } = codeBridgeActions();
  // Preload allowlist and main-process dispatch switch must themselves stay in sync.
  assert.deepEqual(sorted(winDispatch), sorted(winPreload), 'desktop/preload.cjs actions and desktop/main.cjs dispatch switch differ');

  const rows = docBridgeRows();
  assert.equal(rows.length, 81, 'expected 81 action rows in docs/bridge-protocol.md');
  const names = new Set(rows.map((r) => r.action));
  assert.equal(names.size, rows.length, 'duplicate action rows in docs/bridge-protocol.md');

  const docWindows = new Set(rows.filter((r) => r.windows).map((r) => r.action));
  const docAndroid = new Set(rows.filter((r) => r.android).map((r) => r.action));
  assert.deepEqual(sorted(docWindows), sorted(winPreload), 'docs/bridge-protocol.md Windows column differs from desktop bridge');
  assert.deepEqual(sorted(docAndroid), sorted(android), 'docs/bridge-protocol.md Android column differs from MainActivity handlers');

  for (const row of rows) {
    assert.ok(row.action.length <= 40 && row.action.length > 0, `invalid action name length: ${row.action}`);
  }
});

test('relative Markdown links in README, CHANGELOG and docs/ resolve to existing files', () => {
  const docsDir = path.join(root, 'docs');
  const files = [
    path.join(root, 'README.md'),
    path.join(root, 'CHANGELOG.md'),
    ...fs.readdirSync(docsDir).filter((name) => name.endsWith('.md')).map((name) => path.join(docsDir, name)),
  ];
  assert.ok(files.length >= 6, 'expected README, CHANGELOG and four docs/*.md files');

  for (const file of files) {
    const text = fs.readFileSync(file, 'utf8');
    // Strip fenced code blocks so sample bash/code snippets are not parsed as links.
    const prose = text.replace(/```[\s\S]*?```/g, '');
    for (const m of prose.matchAll(/\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g)) {
      const target = m[1];
      if (/^(?:https?:|mailto:|#)/i.test(target)) continue;
      const filePart = decodeURIComponent(target.split('#')[0]);
      if (!filePart) continue;
      const resolved = path.resolve(path.dirname(file), filePart);
      assert.ok(fs.existsSync(resolved) && fs.statSync(resolved).isFile(),
        `${path.relative(root, file)} links to missing file: ${target}`);
    }
  }
});

test('version numbers stay consistent across package.json, Android gradle, preview bridges, README and docs', () => {
  const pkg = JSON.parse(read('package.json'));
  const version = pkg.version;
  const gradle = read('android/app/build.gradle');
  const versionName = /versionName\s+['"]([^'"]+)['"]/.exec(gradle)?.[1];
  const versionCode = Number(/versionCode\s+(\d+)/.exec(gradle)?.[1]);
  assert.equal(versionName, version, 'Android versionName differs from package.json');
  assert.ok(Number.isSafeInteger(versionCode) && versionCode >= 1);

  const bridgeVersion = /version:\s*['"]([^'"]+)['"]/.exec(read('src/bridge.ts'))?.[1];
  const appVersion = /version:\s*['"]([^'"]+)['"]/.exec(read('src/App.tsx'))?.[1];
  assert.equal(bridgeVersion, version, 'src/bridge.ts previewState version is stale');
  assert.equal(appVersion, version, 'src/App.tsx initial snapshot version is stale');

  const changelog = read('CHANGELOG.md');
  const firstEntry = /^## \[(\d+\.\d+\.\d+)\] - \d{4}-\d{2}-\d{2}/m.exec(changelog);
  assert.ok(firstEntry, 'CHANGELOG.md has no version entry heading');
  assert.equal(firstEntry[1], version, 'CHANGELOG.md top entry differs from package.json version');
  assert.ok(changelog.includes(`https://github.com/smcloudcat/mica/releases/tag/v${version}`), 'CHANGELOG link reference missing latest tag URL');

  const readme = read('README.md');
  assert.ok(readme.includes(`${version}-dev`), 'README Android section missing current -dev version');
  assert.ok(readme.includes(`\`${version}\` 对应 \`versionCode=${versionCode}\``), 'README versionCode note is stale');
  assert.ok(readme.includes('](docs/architecture.md)') && readme.includes('](CHANGELOG.md)'), 'README missing links to docs/ or CHANGELOG.md');

  const runbook = read('docs/release-runbook.md');
  assert.ok(runbook.includes(`| \`v${version}\` | ${versionCode} |`), 'docs/release-runbook.md version table missing current tag/versionCode row');
});

test('documented Android bridge wire format and snapshot invariants stay intact in code', () => {
  const java = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  // Messages must stay a JSON string argument (window.micaReceive("<json>")), not inline JS object literals.
  assert.ok(java.includes('"window.micaReceive&&window.micaReceive(" + SafeHttp.JSON.toJson(SafeHttp.JSON.toJson(message)) + ")"'),
    'MainActivity send() must serialize to a JSON string argument via double toJson');

  const sendBody = slice(java, 'private void send(Object message)', 'private Map<String,Object> buildSnapshot(');
  assert.ok(sendBody.includes('sender.execute('), 'snapshot serialization should stay on the sender executor');

  assert.ok(java.includes('case "snapshot": return buildSnapshot(true);'), 'invoke("snapshot") must force a full snapshot');
  assert.ok(java.includes('sentBookmarkRevision = sentHistoryRevision = sentSearchQueryRevision = -1;'),
    'onPageFinished must reset sent library revisions so the first push after UI load is full');

  const app = read('src/App.tsx');
  assert.ok(app.includes('function normalizeSnapshot(snapshot: Snapshot, previous?: Snapshot): Snapshot'),
    'normalizeSnapshot(snapshot, previous) signature changed; update docs/bridge-protocol.md section 4.3');
  for (const field of ['bookmarks', 'history', 'searchQueries']) {
    assert.ok(app.includes(`Array.isArray(snapshot.${field})`) && app.includes(`next.${field} = previous.${field}`),
      `normalizeSnapshot missing delta carry-over for ${field}`);
  }
});
