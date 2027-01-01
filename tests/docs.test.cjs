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

function markdownProse(text) {
  return text.replace(/```[\s\S]*?```/g, '').replace(/~~~[\s\S]*?~~~/g, '');
}

function markdownHeadingText(raw) {
  return raw
    .replace(/!\[([^\]]*)\]\([^)]*\)/g, '$1')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/<[^>]+>/g, '')
    .replace(/`([^`]*)`/g, '$1')
    .trim();
}

function githubHeadingSlug(raw) {
  return markdownHeadingText(raw)
    .toLowerCase()
    .replace(/[^\p{L}\p{N}\p{M}\s_-]/gu, '')
    .replace(/\s+/g, '-');
}

function markdownAnchors(text) {
  const anchors = new Set();
  const seen = new Map();
  for (const line of markdownProse(text).split(/\r?\n/)) {
    const heading = /^#{1,6}\s+(.+?)\s*#*\s*$/.exec(line);
    if (heading) {
      const base = githubHeadingSlug(heading[1]);
      if (base) {
        const count = seen.get(base) || 0;
        seen.set(base, count + 1);
        anchors.add(count ? `${base}-${count}` : base);
      }
    }
    for (const m of line.matchAll(/<a\b[^>]*\b(?:id|name)\s*=\s*["']([^"']+)["'][^>]*>/gi)) {
      anchors.add(m[1].toLowerCase());
    }
  }
  return anchors;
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
  assert.equal(rows.length, 89, 'expected 89 action rows in docs/bridge-protocol.md');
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

test('relative Markdown links and fragments in README, CHANGELOG and docs/ resolve', () => {
  const docsDir = path.join(root, 'docs');
  const files = [
    path.join(root, 'README.md'),
    path.join(root, 'CHANGELOG.md'),
    ...fs.readdirSync(docsDir).filter((name) => name.endsWith('.md')).map((name) => path.join(docsDir, name)),
  ];
  assert.ok(files.length >= 6, 'expected README, CHANGELOG and four docs/*.md files');

  const anchorsByFile = new Map();
  for (const file of files) {
    const text = fs.readFileSync(file, 'utf8');
    // Strip fenced code blocks so sample bash/code snippets are not parsed as links.
    const prose = markdownProse(text);
    for (const m of prose.matchAll(/\[[^\]]*\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g)) {
      const target = m[1];
      if (/^(?:https?:|mailto:)/i.test(target)) continue;
      const hash = target.indexOf('#');
      const rawFile = hash === -1 ? target : target.slice(0, hash);
      const rawFragment = hash === -1 ? '' : target.slice(hash + 1);
      const filePart = decodeURIComponent(rawFile.split('?')[0]);
      const fragment = decodeURIComponent(rawFragment);
      const resolved = filePart ? path.resolve(path.dirname(file), filePart) : file;
      assert.ok(fs.existsSync(resolved) && fs.statSync(resolved).isFile(),
        `${path.relative(root, file)} links to missing file: ${target}`);
      if (!fragment) continue;
      assert.ok(/\.md$/i.test(resolved),
        `${path.relative(root, file)} links to a fragment on a non-Markdown file: ${target}`);
      if (!anchorsByFile.has(resolved)) anchorsByFile.set(resolved, markdownAnchors(fs.readFileSync(resolved, 'utf8')));
      assert.ok(anchorsByFile.get(resolved).has(fragment.toLowerCase()),
        `${path.relative(root, file)} links to missing Markdown anchor: ${target}`);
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
  assert.ok(java.includes('sentBookmarkRevision = sentHistoryRevision = sentSearchQueryRevision = sentCredentialRevision = -1;'),
    'onPageFinished must reset sent library revisions so the first push after UI load is full');

  const app = read('src/App.tsx');
  assert.ok(app.includes('function normalizeSnapshot(snapshot: Snapshot, previous?: Snapshot): Snapshot'),
    'normalizeSnapshot(snapshot, previous) signature changed; update docs/bridge-protocol.md section 4.3');
  for (const field of ['bookmarks', 'history', 'searchQueries', 'credentials']) {
    assert.ok(app.includes(`Array.isArray(snapshot.${field})`) && app.includes(`next.${field} = previous.${field}`),
      `normalizeSnapshot missing delta carry-over for ${field}`);
  }
});

test('Windows snapshot deltas preserve full-query and chrome reload boundaries', () => {
  const desktop = read('desktop/main.cjs'), bridge = read('docs/bridge-protocol.md');
  const body = slice(desktop, 'function snapshot(full = true)', 'function emitSnapshot()');
  assert.ok(body.includes('...metadata,') && !body.includes('...state,'));
  for (const [key, revision] of [['bookmarks', 'Bookmark'], ['history', 'History'], ['searchQueries', 'SearchQuery']])
    assert.ok(body.includes(`if (full || sent${revision}Revision !== state.`) && body.includes(`result.${key} =`), key);
  assert.ok(body.includes('if (!full) {'), 'Full snapshots must not advance the push baseline');
  const query = slice(desktop, 'case "snapshot":', 'case "newTab":');
  assert.ok(query.includes('resetSnapshotDeltas();') && query.includes('return snapshot();'));
  assert.ok(desktop.includes("owner.webContents.on('did-finish-load', () => {") &&
    desktop.includes("if (mainWindow !== owner || owner.isDestroyed() || shutdownPhase !== 'running') return;"));
  assert.ok(bridge.includes('Windows 增量推送') && bridge.includes('主动查询不推进推送基线') &&
    bridge.includes('`did-finish-load`') && bridge.includes('查询重置下一次推送'));
});

test('snapshot fallback, platform fields and Android message bounds match docs and source', () => {
  const app = read('src/App.tsx');
  const bridgeClient = read('src/bridge.ts');
  const bridge = read('docs/bridge-protocol.md');
  const architecture = read('docs/architecture.md');
  const desktop = read('desktop/main.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');

  const normalize = slice(app, 'function normalizeSnapshot(', 'const bytes =');
  for (const expression of [
    'adBlock: snapshot.adBlock ?? initial.adBlock',
    'privateAvailable: snapshot.privateAvailable === true',
    'searchQueryRevision: snapshot.searchQueryRevision ?? 0',
    'credentials: snapshot.credentialsLocked ? [] : Array.isArray(snapshot.credentials) ? snapshot.credentials :',
    'credentialRevision: snapshot.credentialRevision ?? 0',
    'credentialsLocked: snapshot.credentialsLocked === true',
    'scripts: Array.isArray(snapshot.scripts) ? snapshot.scripts : []',
    'settings: { ...initial.settings, ...snapshot.settings }',
  ]) {
    assert.ok(normalize.includes(expression), `normalizeSnapshot fallback changed: ${expression}`);
  }
  assert.ok(bridge.includes('`adBlock` 缺省回退 `initial.adBlock`') &&
    bridge.includes('`privateAvailable` / `credentialsLocked` 仅显式 `true` 时为 `true`') &&
    bridge.includes('`searchQueryRevision` / `credentialRevision` 缺省为 `0`') &&
    bridge.includes('复用 `previous.credentials`') && bridge.includes('锁定立即清空') && bridge.includes('`scripts` 缺省回退空数组') &&
    bridge.includes('`settings` 与 `initial.settings` 合并'),
  'docs/bridge-protocol.md must describe exact normalizeSnapshot fallbacks');

  const desktopSnapshot = slice(desktop, 'function snapshot(full = true)', 'function emitSnapshot()');
  const androidSnapshot = slice(android, 'private Map<String,Object> buildSnapshot(boolean full)', 'private final class AndroidBridge');
  assert.ok(desktopSnapshot.includes('privateAvailable: true') &&
    desktopSnapshot.includes('siteClearAvailable: true') &&
    !desktopSnapshot.includes('privateExitPending') &&
    androidSnapshot.includes('result.put("privateAvailable", privateSession.available())') &&
    androidSnapshot.includes('result.put("siteClearAvailable",siteClearAvailable())') &&
    androidSnapshot.includes('result.put("privateExitPending", viewportState.protectedWindow && !hasPrivateTabs())'),
  'snapshot platform fields changed; update docs/bridge-protocol.md section 4.1');
  assert.ok(bridge.includes('双端每次携带（Windows 的 `privateAvailable` 与 `siteClearAvailable` 恒为 `true`；Android 按能力与当前状态计算）') &&
    bridge.includes('仅 Android 每次携带；Windows 不携带'),
  'docs/bridge-protocol.md must distinguish Windows and Android snapshot fields');

  assert.ok(android.includes('if (raw == null || raw.length() > 3 * 1024 * 1024 || destroyed) return;'),
    'Android bridge raw size guard changed');
  assert.ok(bridgeClient.includes("['pickBookmarkFile','exportBookmarks','pickWallpaper','savePage','pickBackupFile','exportBackup','importCredentialCsv'].includes(action) ? 300000 : 90000"),
    'Android bridge client timeout list changed; update docs/bridge-protocol.md');
  assert.ok(bridge.includes('`raw == null || raw.length() > 3 * 1024 * 1024 || destroyed`') &&
    bridge.includes('Java UTF-16 码元') &&
    bridge.includes('90 s 或 300 s 超时'),
  'docs/bridge-protocol.md must document Android raw UTF-16 limit and timeout behavior');
  assert.ok(architecture.includes('`raw == null || raw.length() > 3 * 1024 * 1024 || destroyed`') &&
    architecture.includes('Java UTF-16 码元') &&
    architecture.includes('`raw.length() <= 3 * 1024 * 1024`（UTF-16 码元）'),
  'docs/architecture.md must document Android bridge message bounds');
});

test('download, translation, reader and bookmark export bounds match source docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktopDownloads = read('desktop/downloads.cjs');
  const androidDownloads = read('android/app/src/main/java/cn/czzu/mica/MicaDownloads.java');
  const comfort = read('desktop/comfort.cjs');
  const reader = read('shared/reader.js');
  const androidTools = read('android/app/src/main/java/cn/czzu/mica/PageTools.java');
  const reading = read('src/Translation.tsx');
  const translation = read('desktop/translation.cjs');
  const androidTranslation = read('android/app/src/main/java/cn/czzu/mica/Translation.java');
  const desktopLibrary = read('desktop/library.cjs');
  const androidLibrary = read('android/app/src/main/java/cn/czzu/mica/BrowserLibrary.java');

  const downloadRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `download` |'));
  assert.ok(desktopDownloads.includes('url = httpUrl(url);') &&
    !desktopDownloads.includes('publicHostname') &&
    androidDownloads.includes('SafeHttp.publicHost(url);') &&
    androidDownloads.includes('url.isHttps() && !next.isHttps()'),
  'download URL policy changed; update docs/bridge-protocol.md');
  assert.ok(downloadRow &&
    downloadRow.includes('Android 在入口及每次重定向都校验公网主机并禁止 HTTPS→HTTP 降级') &&
    downloadRow.includes('Windows 只做 HTTP(S) 语法校验并交给浏览器分区网络栈'),
  'bridge download row must distinguish Windows and Android URL policies');

  const exportRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `exportBookmarks` |'));
  assert.ok(desktopLibrary.includes('const FILE_LIMIT = 2 * 1024 * 1024;') &&
    desktopLibrary.includes('收藏备份超过 2 MiB') &&
    androidLibrary.includes('static final int FILE_LIMIT = 2 * 1024 * 1024;') &&
    androidLibrary.includes('收藏备份超过 2 MiB'),
  'bookmark export size limit changed; update docs/bridge-protocol.md');
  assert.ok(exportRow && exportRow.includes('输出文件 ≤2 MiB') &&
    exportRow.includes('要求收藏修订号匹配并绑定发起时的普通标签'),
  'bridge exportBookmarks row must document 2 MiB and revision/tab binding');

  const readerRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `readArticle` |'));
  assert.ok(reader.includes('visited > 30000') && reader.includes('depth > 80') &&
    reader.includes('paragraphs.length >= 800') && reader.includes('let remaining = 100000') &&
    comfort.includes('paragraphs.length > 800') &&
    comfort.includes('paragraphs.reduce((n,s) => n + s.length, 0) > 100000') &&
    androidTools.includes('raw.length() > 620000'),
  'readArticle limits changed; update docs/bridge-protocol.md');
  assert.ok(readerRow && readerRow.includes('最多遍历 30000 个节点、深度 80') &&
    readerRow.includes('最多 800 段、10 万字符') &&
    readerRow.includes('Android 原始提取结果另限 620000 字符'),
  'bridge readArticle row must document traversal and Android raw limits');

  const translateRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `translatePage` |'));
  assert.ok(translation.includes('payload.confirmed !== true') &&
    translation.includes('segments: 160, characters: 40000, segment: 1200') &&
    androidTranslation.includes('SEGMENTS = 160, CHARACTERS = 40000, SEGMENT = 1200') &&
    androidTranslation.includes('!consent.getAsJsonPrimitive().isBoolean()') &&
    reading.includes('同意发送本次文本'),
  'translatePage validation/confirmation changed; update docs/bridge-protocol.md');
  assert.ok(translateRow && translateRow.includes('最多 160 段、40000 字符') &&
    translateRow.includes('11 种目标语言') &&
    translateRow.includes('确认前不读取正文或联网') && translateRow.includes('不发送 URL、Cookie、表单值'),
  'bridge translatePage row must describe consent, native translation and bounded text');
});

test('page tool, download, subscription and user-script action bounds match docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktopPageTools = read('desktop/page-tools.cjs');
  const androidPageFind = read('android/app/src/main/java/cn/czzu/mica/PageFind.java');
  const androidPageTools = read('android/app/src/main/java/cn/czzu/mica/PageTools.java');
  const selection = read('shared/selection.cjs');
  const androidHttp = read('android/app/src/main/java/cn/czzu/mica/SafeHttp.java');
  const adBlock = read('shared/adblock.cjs');
  const androidAdBlock = read('android/app/src/main/java/cn/czzu/mica/AdBlock.java');
  const desktopDownloads = read('desktop/downloads.cjs');
  const desktopRate = read('desktop/rate.cjs');
  const androidDownloads = read('android/app/src/main/java/cn/czzu/mica/MicaDownloads.java');
  const androidDownloadGate = read('android/app/src/main/java/cn/czzu/mica/DownloadGate.java');
  const core = read('shared/core.cjs');
  const androidProxy = read('android/app/src/main/java/cn/czzu/mica/MicaProxy.java');
  const desktopMain = read('desktop/main.cjs');
  const androidMain = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidScripts = read('android/app/src/main/java/cn/czzu/mica/UserScripts.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  const findRow = row('findInPage');
  assert.ok(desktopPageTools.includes('query.length > 200') &&
    desktopPageTools.includes('/^[a-zA-Z0-9-]{1,64}$/') &&
    desktopPageTools.includes("['start', 'next', 'previous'].includes(direction)") &&
    androidPageFind.includes('Pattern.compile("[A-Za-z0-9-]{1,64}")') &&
    androidPageFind.includes('value.length() > 200') &&
    androidPageFind.includes('("next".equals(direction) || "previous".equals(direction))'),
  'findInPage limits changed; update docs/bridge-protocol.md');
  assert.ok(findRow && findRow.includes('`query` 1–200 字符') &&
    findRow.includes('`token` 1–64 位字母数字/连字符') &&
    findRow.includes('`direction` 为 `start`/`next`/`previous`'),
  'bridge findInPage row must document payload bounds');

  const stopFindRow = row('stopFind');
  assert.ok(stopFindRow && stopFindRow.includes('当前 `tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`') &&
    stopFindRow.includes('迟到清理为无操作并返回 `null`'),
  'bridge stopFind row must document full stale-cleanup binding');

  const zoomRow = row('setSiteZoom');
  assert.ok(desktopPageTools.includes('n % 10 === 0') &&
    androidPageTools.includes('zoom.getAsString().matches("[5-9]0|1[0-9]0|200")'),
  'setSiteZoom validation changed; update docs/bridge-protocol.md');
  assert.ok(zoomRow && zoomRow.includes('50%–200% 的整十数'),
    'bridge setSiteZoom row must document whole-ten values');

  const selectionRow = row('searchSelection');
  assert.ok(selection.includes('const MAX_SELECTION = 200;') &&
    androidHttp.includes('if (text.length() > 200)'),
  'selectionQuery limit changed; update docs/bridge-protocol.md');
  assert.ok(selectionRow && selectionRow.includes('清洗控制字符并压缩空白后最多 200 字符'),
    'bridge searchSelection row must document the 200-character limit');

  const adBlockRow = row('setAdBlock');
  assert.ok(adBlock.includes("typeof value?.enabled !== 'boolean'") &&
    adBlock.includes('const custom = list(value.custom') &&
    adBlock.includes('const allow = list(value.allow') &&
    androidAdBlock.includes('data.get("enabled")') &&
    androidAdBlock.includes('list(data.get("custom")') &&
    androidAdBlock.includes('list(data.get("allow")'),
  'setAdBlock payload validation changed; update docs/bridge-protocol.md');
  assert.ok(adBlockRow && adBlockRow.includes('`enabled` 为布尔值，`custom`/`allow` 为数组'),
    'bridge setAdBlock row must document the required payload shape');

  const downloadActionRow = row('downloadAction');
  assert.ok(desktopDownloads.includes('if (command === "pause" || command === "remove")') &&
    desktopDownloads.includes('(command === "resume" || command === "retry")') &&
    desktopDownloads.includes('["paused", "failed"].includes(item.status)') &&
    androidDownloads.includes('command.equals("pause")') &&
    androidDownloads.includes('command.equals("remove") || command.equals("cancel")') &&
    androidDownloads.includes('command.equals("resume") || command.equals("retry")') &&
    androidMain.includes('string(payload,"command",string(payload,"action",""))'),
  'downloadAction command semantics changed; update docs/bridge-protocol.md');
  assert.ok(downloadActionRow &&
    downloadActionRow.includes('Windows 的 `resume` 可继续 `paused`/`failed`、`retry` 只重试 `failed`') &&
    downloadActionRow.includes('Android 的 `resume`/`retry` 都会重新排队未完成且未运行的任务') &&
    downloadActionRow.includes('Android 还兼容 `action` 字段与 `cancel` 别名'),
  'bridge downloadAction row must distinguish Windows and Android retry semantics');

  const downloadBatchRow = row('downloadBatch');
  assert.ok(desktopRate.includes("['pause',['queued','downloading']]") &&
    desktopRate.includes("['resume',['paused']]") &&
    desktopRate.includes("['retry',['failed']]") &&
    desktopRate.includes("['removeCompleted',['completed']]") &&
    androidDownloadGate.includes('List.of("pause","resume","retry","removeCompleted")') &&
    androidDownloadGate.includes('case "pause" -> "queued".equals(status)||"downloading".equals(status);') &&
    androidDownloadGate.includes('case "resume" -> "paused".equals(status);') &&
    androidDownloadGate.includes('case "retry" -> "failed".equals(status);') &&
    androidDownloadGate.includes('case "removeCompleted" -> "completed".equals(status);'),
  'downloadBatch status filters changed; update docs/bridge-protocol.md');
  assert.ok(downloadBatchRow && downloadBatchRow.includes('分别只匹配 `queued`/`downloading`、`paused`、`failed`、`completed`') &&
    downloadBatchRow.includes('返回 `{ changed, skipped }`'),
  'bridge downloadBatch row must document command status filters and result shape');

  const importProfileRow = row('importProfile');
  assert.ok(core.includes('config.proxies.length > 3000') &&
    core.includes('暂不支持仅含 proxy-providers 的订阅') &&
    desktopMain.includes('decodeSubscription(body, payload.format, payload.password') &&
    androidMain.includes('SubscriptionDecoder.decode(decoder, body') &&
    androidProxy.includes('((List<?>) proxies).size() > 3000') &&
    androidProxy.includes('不支持仅含外部 provider 的订阅'),
  'profile import bounds changed; update docs/bridge-protocol.md');
  assert.ok(importProfileRow && importProfileRow.includes('1–3000 个 `proxies`') &&
    ['Base64', 'AES-128-CBC', 'AGE', '`password`', '拒绝仅 `proxy-providers`'].every(term => importProfileRow.includes(term)),
  'bridge importProfile row must document node count and rejected formats');

  const previewUserScriptRow = row('previewUserScript');
  assert.ok(desktopMain.includes('version: script.version') &&
    desktopMain.includes('description: script.description') &&
    androidScripts.includes('value.put("version",version); value.put("description",description);'),
  'previewUserScript result fields changed; update docs/bridge-protocol.md');
  assert.ok(previewUserScriptRow && previewUserScriptRow.includes('版本、说明'),
    'bridge previewUserScript row must document version and description fields');

  const commandRow = row('runUserScriptCommand');
  assert.ok(desktopMain.includes(':(c[0-9]{1,3})$') &&
    androidMain.includes(':(c[0-9]{1,3})$') &&
    desktopMain.includes('if (!script || !nonce) return false;') &&
    androidMain.includes('reply(request,false,null)'),
  'runUserScriptCommand binding changed; update docs/bridge-protocol.md');
  assert.ok(commandRow && commandRow.includes('`commandId` 为脚本 UUID 加 `:cN`') &&
    commandRow.includes('返回 `true`，否则返回 `false`'),
  'bridge runUserScriptCommand row must document commandId and boolean result');
});

test('Android device test stages, network boundaries and release workflow docs match code', () => {
  const testing = read('docs/testing.md');
  const java = read('android/app/src/androidTest/java/cn/czzu/mica/MicaInstrumentation.java');
  assert.ok(!testing.includes('所有离线自动化测试都不应访问外网'),
    'docs/testing.md must not claim every automation mode is offline');
  assert.ok(testing.includes('除下文明确标注为联网的模式外'),
    'docs/testing.md must scope its offline claim to explicitly offline modes');

  const jvmDirectory = path.join(root, 'android/app/src/test/java/cn/czzu/mica');
  const jvmFiles = fs.readdirSync(jvmDirectory).filter((name) => /Test\.java$/.test(name));
  const jvmTests = jvmFiles.reduce((count, name) =>
    count + [...read(path.join('android/app/src/test/java/cn/czzu/mica', name)).matchAll(/@Test\b/g)].length, 0);
  assert.equal(jvmFiles.length, 33, 'Android JVM test class count changed; update docs/testing.md');
  assert.equal(jvmTests, 232, 'Android JVM test count changed; update docs/testing.md');
  assert.ok(testing.includes(`当前 Debug 与 Release JVM 各 **${jvmTests}/${jvmTests}** 通过（${jvmFiles.length} 个测试类）`),
    'docs/testing.md must report the current Android JVM class and test counts');
  assert.ok(testing.includes('cn.czzu.mica.dev.test/cn.czzu.mica.MicaInstrumentation'),
    'docs/testing.md must document the actual Android instrumentation component');
  assert.ok(!testing.includes('测试入口：`cn.czzu.mica.test`'),
    'docs/testing.md still documents the nonexistent cn.czzu.mica.test runner package');

  const defaultUpgradeVersion = /expectedUpgradeVersion = arguments\.getString\("expectedVersion","([^"]+)"\)/.exec(java)?.[1];
  const defaultUpgradeCode = /expectedUpgradeVersionCode = arguments\.getString\("expectedVersionCode","(\d+)"\)/.exec(java)?.[1];
  assert.ok(defaultUpgradeVersion && defaultUpgradeCode, 'could not read upgradeStage defaults');
  assert.ok(testing.includes(`默认期望新版 \`${defaultUpgradeVersion}\` / \`versionCode ${defaultUpgradeCode}\``),
    'docs/testing.md must document the default upgrade verify target');

  const upgradePrepare = slice(java, 'private void upgradePrepare(', 'private void upgradeCleanup(');
  const prepareIdentity = /require\("([^"]+)"\.equals\(installed\.versionName\) && installed\.getLongVersionCode\(\) == (\d+)/.exec(upgradePrepare);
  assert.ok(prepareIdentity, 'could not read upgradeStage prepare identity');
  assert.ok(testing.includes(`旧版 \`${prepareIdentity[1]}\` / \`versionCode ${prepareIdentity[2]}\``),
    'docs/testing.md must document the upgrade prepare precondition');

  const session = slice(java, 'private void runSessionRestart(', 'private JsonArray sessionProjection');
  const sessionIdentity = /require\("([^"]+)"\.equals\(identity\.versionName\) && identity\.getLongVersionCode\(\) == (\d+),"current release identity"\)/.exec(session);
  assert.ok(sessionIdentity, 'could not read sessionStage release identity');
  assert.ok(testing.includes(`要求正式包 \`cn.czzu.mica\` 的身份为 \`${sessionIdentity[1]}\` / \`versionCode ${sessionIdentity[2]}\``),
    'docs/testing.md must document the sessionStage release identity precondition');

  const migration = slice(java, 'private void runMigration(', 'private void runStopLoadingCheck');
  assert.match(migration, /require\(List\.of\("prepare","verify"\)\.contains\(migrationStage\)/,
    'migrationStage accepted values changed; update docs/testing.md');
  assert.ok(testing.includes('只有 `prepare` 与 `verify` 两个阶段，没有 `cleanup` 阶段'),
    'docs/testing.md must not claim a migration cleanup stage');

  const runSmoke = slice(java, 'private void runSmoke()', 'private void runPrivacy(');
  for (const [mode, marker] of [['credentialTouch', 'MICA_ANDROID_CREDENTIAL_TOUCH_OK'], ['credentialIme', 'MICA_ANDROID_CREDENTIAL_IME_OK']]) {
    assert.ok(java.includes(`arguments.getString("${mode}")`) && runSmoke.includes(marker), `${mode} runtime marker changed`);
    assert.ok(testing.includes(`-e ${mode} true`) && testing.includes(`${marker} cleanup=true`), `missing ${mode} acceptance instructions`);
  }
  for (const field of ['promptGapPx', 'fieldGapPx']) {
    assert.ok(java.includes(`${field}=`) && testing.includes(`\`${field}\``), `undocumented IME metric: ${field}`);
  }
  let modeCursor = -1;
  for (const branch of ['if (summaryOnly)', 'if (cleanTestHosts)', 'if (auditOnly)', 'if (stopOnly)', 'if (dnsWebOnly)']) {
    const position = runSmoke.indexOf(branch, modeCursor + 1);
    assert.ok(position > modeCursor, `auxiliary instrumentation branch order changed at ${branch}`);
    modeCursor = position;
  }
  assert.ok(!testing.includes('均为独立互斥模式') &&
    testing.includes('按 `summaryOnly` → `cleanTestHosts` → `auditOnly` → `stopOnly` → `dnsWebOnly` 的代码顺序先命中先返回'),
  'docs/testing.md must describe auxiliary mode precedence instead of claiming pairwise exclusion');
  assert.ok(!testing.includes('各特殊分支**互斥**') &&
    testing.includes('主要测试模式受代码中的组合约束') &&
    testing.includes('辅助参数并非完整两两互斥'),
  'docs/testing.md must not overstate Android mode mutual exclusion');
  assert.ok(runSmoke.includes('onMainVisible(page)') &&
    runSmoke.includes('MIHOMO_PROCESS_AND_WEBVIEW_PROXY_OK') &&
    runSmoke.includes('DOWNLOAD_OK') &&
    runSmoke.includes('UPDATE_CURRENT_STABLE_OK') &&
    testing.includes('视口显隐') &&
    testing.includes('代理内核与 WebView 代理启停') &&
    !testing.includes('后台/进程与更新检查'),
  'docs/testing.md must describe the Android default smoke scope accurately');

  assert.ok(upgradePrepare.includes('require(state.getAsJsonObject("settings").get("restoreSession").getAsBoolean(),"session restore must already be enabled");') &&
    upgradePrepare.includes('require(!state.getAsJsonObject("settings").get("webDebugging").getAsBoolean(),"temporary remote inspection must already be off");') &&
    upgradePrepare.includes('List.of("queued","downloading")'),
  'upgradeStage prepare preconditions changed; update docs/testing.md');
  assert.ok(testing.includes('`prepare` 还要求开启会话恢复、关闭网页调试、标签/收藏/历史/脚本未满且有足够空位、无排队或下载中任务'),
    'docs/testing.md must list upgradeStage prepare preconditions');
  assert.ok(session.includes('initial.getAsJsonArray("tabs").size() <= 34') &&
    session.includes('require(initial.getAsJsonObject("settings").get("restoreSession").getAsBoolean(),"restore session enabled");') &&
    session.includes('require(!file.exists(),"prior session fixture must be cleaned");'),
  'sessionStage prepare preconditions changed; update docs/testing.md');
  assert.ok(testing.includes('`prepare` 要求开启恢复会话、已有记录文件已清理且现有标签不超过 34 个'),
    'docs/testing.md must list sessionStage prepare preconditions');

  const live = slice(java, 'private void runLiveProxy(', 'private static final class LiveBridgeFailure');
  assert.ok(live.includes('require(!initial.getAsJsonObject("proxy").get("enabled").getAsBoolean(), "live test needs a disconnected application proxy");') &&
    live.includes('Math.min(3, count)') &&
    live.includes('require(page.ip.equals(downloadIp), "live file download and native WebView have the same outbound IP");'),
  'Android liveSubscription preconditions or checks changed; update docs/testing.md');
  assert.ok(testing.includes('要求应用代理预先断开且内核可用；最多尝试前 3 个节点') &&
    testing.includes('WebView 页面与下载文件出口 IP 一致'),
  'docs/testing.md must describe Android liveSubscription node count and outbound-IP check');
  assert.ok(testing.includes('`dns.alidns.com`') && testing.includes('`@google`'),
    'docs/testing.md must disclose featureTest live DNS and search traffic');

  const gradle = read('android/app/build.gradle');
  assert.match(gradle, /testInstrumentationRunner\s+'cn\.czzu\.mica\.MicaInstrumentation'/,
    'Android instrumentation runner changed; update docs/testing.md');
  assert.match(gradle, /applicationIdSuffix\s+'\.dev'/, 'Android debug package must remain .dev');

  const runbook = read('docs/release-runbook.md');
  const checklist = slice(runbook, '## 2. 切版本检查清单', '## 3. CI 工作流行为');
  assert.ok(checklist.includes('`CHANGELOG.md`') && checklist.includes('releases/tag/vX.Y.Z'),
    'release checklist must include CHANGELOG version heading and tag link updates');
  assert.ok(runbook.includes('| `publish`（Create draft preview release）'),
    'docs/release-runbook.md must use the actual publish job id');
  assert.ok(!runbook.includes('| `draft`（Create draft preview release）'),
    'docs/release-runbook.md still uses the stale draft job id');
  assert.ok(runbook.includes('不上传 `win-unpacked/` 或免安装 zip') && !runbook.includes('win-unpacked zip/目录'),
    'docs/release-runbook.md must match the Windows CI artifact contents');
  assert.ok(runbook.includes('Gradle debug 构建使用 runner 上的临时 debug keystore'),
    'docs/release-runbook.md must describe the runner-created debug keystore accurately');

  const workflow = read('.github/workflows/release.yml');
  assert.match(workflow, /^  publish:\r?$/m, 'release workflow must keep the publish job id');
  assert.ok(workflow.includes('name: Create draft preview release'),
    'release workflow draft job display name changed');
  assert.ok(workflow.includes('./gradlew testDebugUnitTest assembleDebug compileDebugAndroidTestJavaWithJavac --no-daemon'),
    'release workflow Android command changed; update docs/testing.md and release-runbook.md');
  const windowsUpload = slice(workflow,
    '      - uses: actions/upload-artifact@v4',
    '      - name: Keep packaged smoke diagnostics');
  assert.ok(!windowsUpload.includes('win-unpacked'),
    'Windows CI artifact must not claim to upload win-unpacked');
});

test('performance test order, preconditions and release CI steps stay documented', () => {
  const java = read('android/app/src/androidTest/java/cn/czzu/mica/MicaInstrumentation.java');
  const perf = slice(java, 'private void runPerf()', '/** 0.8.0 B3 Android shell:');
  assert.ok(perf.includes('start.getAsJsonArray("bookmarks").size() == 0 && start.getAsJsonArray("history").size() == 0'),
    'perfTest must keep its empty-library precondition');
  assert.ok(perf.includes('&& start.getAsJsonArray("tabs").size() == 1,'),
    'perfTest must keep its single-tab precondition');
  assert.ok(perf.includes('for (int i = initialTabs; i < SessionState.TAB_LIMIT; i++) invoke("newTab", "{}");'),
    'perfTest must open from the initial tab to the 40-tab limit');
  assert.ok(perf.includes('require(fullPushes == 0 && deltaPushes > 0,'),
    'perfTest must keep the incremental snapshot assertion');

  const markers = [
    'PERF_BACKUP_IMPORT_OK',
    'PERF_TYPING_OK',
    'PERF_SNAPSHOT_OK',
    'PERF_DEVICE_CPU',
    'PERF_EXPORT_OK',
    'PERF_PICK_PREVIEW_OK',
    'PERF_REIMPORT_OK',
    'PERF_TABS_OPEN_OK',
    'PERF_TABS_CLOSE_OK',
    'PERF_CLEANUP_OK',
  ];
  const assertOrder = (text, label) => {
    let cursor = -1;
    for (const marker of markers) {
      const position = text.indexOf(marker, cursor + 1);
      assert.ok(position > cursor, `${label} is missing or misorders ${marker}`);
      cursor = position;
    }
  };
  assertOrder(perf, 'MicaInstrumentation runPerf()');

  const testing = read('docs/testing.md');
  const perfSection = slice(testing, '### 5.1 `perfTest` 测量内容', '### 5.2 实测参考');
  assertOrder(perfSection, 'docs/testing.md §5.1');
  assert.ok(perfSection.includes('资料库为空且只有 1 个标签'),
    'docs/testing.md must state the clean one-tab perfTest precondition');
  assert.ok(perfSection.includes('从 1 个标签新建到 40 个上限') &&
    perfSection.includes('验证第 41 个标签被拒') &&
    perfSection.includes('`fullPushes == 0 && deltaPushes > 0`'),
  'docs/testing.md must describe the 1-to-40 tab growth and incremental push assertion');

  const runbook = read('docs/release-runbook.md');
  assert.ok(runbook.includes('`ubuntu-latest` + Node 22') && !runbook.includes('Ubuntu 22 + Node 22'),
    'docs/release-runbook.md must use the actual source-check runner');
  const checkWorkflow = read('.github/workflows/check.yml');
  assert.match(checkWorkflow, /runs-on:\s*ubuntu-latest/, 'source-check runner changed');
  for (const command of ['npm ci --ignore-scripts', 'npm audit --omit=dev --registry=https://registry.npmjs.org']) {
    assert.ok(checkWorkflow.includes(command), `source-check workflow missing ${command}`);
    assert.ok(runbook.includes(`\`${command}\``), `docs/release-runbook.md missing ${command}`);
  }

  const releaseWorkflow = read('.github/workflows/release.yml');
  assert.ok(releaseWorkflow.includes('node node_modules/electron/install.js'),
    'Windows release workflow Electron runtime setup changed');
  assert.ok(runbook.includes('`node node_modules/electron/install.js`'),
    'docs/release-runbook.md must document the explicit Electron runtime setup');
  assert.ok(runbook.includes('含合并后的 12 项文件'),
    'docs/release-runbook.md must describe the exact merged draft payload count');
  const androidRow = slice(runbook,
    '| `android`（Android arm64 development preview）',
    '| `android-signed`（Android arm64 signed release preview）');
  assert.ok(androidRow.includes('mihomo 源码/校验和') && androidRow.includes('Mica/mihomo 许可'),
    'docs/release-runbook.md must list the Android development artifact payload');

  const androidScript = read('scripts/android-release.ps1');
  for (const parameter of ['Initialize', 'Build', 'WithInstrumentation', 'InstrumentationOnly', 'FeatureTest', 'DeviceSerial', 'SigningDirectory']) {
    assert.ok(androidScript.includes(`$${parameter}`) || androidScript.includes(`$${parameter} `),
      `scripts/android-release.ps1 changed parameter ${parameter}`);
    assert.ok(runbook.includes(`\`-${parameter}\``),
      `docs/release-runbook.md must document android-release.ps1 -${parameter}`);
  }
  assert.ok(runbook.includes('cn.czzu.mica.test/cn.czzu.mica.MicaInstrumentation'),
    'docs/release-runbook.md must distinguish the signed release instrumentation component');
});

test('trusted UI storage quotas, sleep guard and save timeouts match source', () => {
  const architecture = read('docs/architecture.md');
  const readme = read('README.md');
  const bridge = read('docs/bridge-protocol.md');

  const icons = read('src/icons.ts');
  const watch = read('src/WatchPanel.tsx');
  const start = read('src/start-settings.ts');
  const reading = read('src/Reading.tsx');
  const appearance = read('src/Appearance.tsx');
  const iconLimit = Number(/const LIMIT = (\d+);/.exec(icons)?.[1]);
  const iconChars = Number(/icon\.length <= (\d+)/.exec(icons)?.[1]);
  const iconRaw = Number(/raw\.length > (\d+)/.exec(icons)?.[1]);
  const watchLimit = Number(/input\.slice\(0,(\d+)\)/.exec(watch)?.[1]);
  const watchRaw = Number(/data\.length>(\d+)/.exec(watch)?.[1]);
  const startLinks = Number(/MAX_LINKS = (\d+);/.exec(start)?.[1]);
  const wallpaperChars = Number(/value\.length > (\d+)/.exec(start)?.[1]);
  const startRaw = Number(/raw\.length <= (\d+)/.exec(start)?.[1]);
  const readerMin = Number(/raw\.size >= (\d+)/.exec(reading)?.[1]);
  const readerMax = Number(/raw\.size <= (\d+)/.exec(reading)?.[1]);
  const sidebarLimits = [...(appearance.match(/Math\.min\((\d+), Math\.max\((\d+)/) || [])].slice(1).map(Number).sort((a, b) => a - b);

  assert.deepEqual({ iconLimit, iconChars, iconRaw, watchLimit, watchRaw, startLinks, wallpaperChars, startRaw, readerMin, readerMax, sidebarLimits },
    { iconLimit: 64, iconChars: 12000, iconRaw: 900000, watchLimit: 80, watchRaw: 750000, startLinks: 12, wallpaperChars: 700000, startRaw: 820000, readerMin: 14, readerMax: 32, sidebarLimits: [214, 368] },
    'trusted UI storage constants changed; update docs/architecture.md');
  for (const key of ['mica.start.v1', 'mica.site-icons.v1', 'mica.watch.v1', 'mica.rememberVideo', 'mica.reader-style.v1', 'mica.sidebar.v1']) {
    assert.ok(architecture.includes(`\`${key}\``), `docs/architecture.md missing trusted UI storage key ${key}`);
  }
  assert.ok(architecture.includes('其中 `mica.start.v1` 可在备份界面主动勾选后作为 `startSettings` 导出/恢复，其余键不随资料备份导出'),
    'docs/architecture.md must distinguish backupable start settings from other UI-local keys');
  assert.ok(architecture.includes(`最多 ${startLinks} 个快捷网站`) &&
    architecture.includes(`读取原值上限 ${startRaw} 字符`) &&
    architecture.includes(`不超过 ${wallpaperChars} 字符`),
  'docs/architecture.md must document start page storage quotas');
  assert.ok(architecture.includes(`最多 ${iconLimit} 个、单个图标不超过 ${iconChars} 字符、原值不超过 ${iconRaw} 字符`),
    'docs/architecture.md must document site icon storage quotas');
  assert.ok(architecture.includes(`最多 ${watchLimit} 条、原值不超过 ${watchRaw} 字符`),
    'docs/architecture.md must document continue-watching storage quotas');
  assert.ok(architecture.includes(`字号 ${readerMin}–${readerMax} px`) &&
    architecture.includes(`侧栏宽度 ${sidebarLimits[0]}–${sidebarLimits[1]} px`),
  'docs/architecture.md must document reader and sidebar storage ranges');

  const desktopPlayback = read('desktop/playback.cjs');
  const androidMain = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  assert.ok(desktopPlayback.includes('input:not([type="hidden"]), textarea, select, [contenteditable], iframe, object, embed') &&
    androidMain.includes('input:not([type=hidden]), textarea, select, [contenteditable], iframe, object, embed'),
  'sleep guard selectors changed; update README and bridge protocol');
  assert.ok(desktopPlayback.includes('pictureInPictureElement') && desktopPlayback.includes('fullscreenElement') &&
    androidMain.includes('pictureInPictureElement') && androidMain.includes('fullscreenElement'),
  'sleep guard fullscreen/PiP checks changed');
  assert.ok(readme.includes('无输入控件（`type="hidden"` 除外）') &&
    bridge.includes('无输入控件（`type="hidden"` 除外）'),
  'README and bridge protocol must describe the actual sleep guard input rule');
  assert.ok(!readme.includes('无可见输入控件') && !readme.includes('含表单/输入框/iframe'),
    'README must not overstate visible-input or form-element sleep checks');

  const desktopSave = read('desktop/page-save.cjs');
  const androidSave = read('android/app/src/main/java/cn/czzu/mica/PageSave.java');
  const androidBridge = read('src/bridge.ts');
  assert.ok(desktopSave.includes('20000') && androidSave.includes('270000L') && androidBridge.includes('300000'),
    'page-save timeouts changed; update README and bridge protocol');
  assert.ok(readme.includes('采集超时 20 秒') && readme.includes('270 秒内返回') && readme.includes('300 秒'),
    'README must distinguish Windows capture and Android picker timeouts');
  assert.ok(bridge.includes('Android 桥请求超时 300 s、选择结果 270 s 过期，Windows 截图采集超时 20 s'),
    'docs/bridge-protocol.md must distinguish platform savePage timeouts');

  const desktopZoom = Number(/const MAX_SITES = (\d+);/.exec(read('desktop/page-tools.cjs'))?.[1]);
  const androidZoom = Number(/static final int LIMIT = (\d+);/.exec(read('android/app/src/main/java/cn/czzu/mica/PageTools.java'))?.[1]);
  const desktopSleepAllow = Number(/const MAX_ALLOW = (\d+);/.exec(read('shared/auto-sleep.cjs'))?.[1]);
  const androidSleepAllow = Number(/static final int MAX_ALLOW = (\d+);/.exec(read('android/app/src/main/java/cn/czzu/mica/AutoSleep.java'))?.[1]);
  assert.deepEqual([desktopZoom, androidZoom, desktopSleepAllow, androidSleepAllow], [200, 200, 256, 256],
    'site zoom or auto-sleep allow-list limit changed');
  assert.ok(readme.includes('最近 200 个') && bridge.includes('最近 200 个'),
    'README and bridge protocol must document the 200-host site zoom cache');
  assert.ok(readme.includes('最多 256 个不休眠域名'),
    'README must document the 256-host auto-sleep allow-list limit');
});

test('architecture and bridge docs match storage layout, backup limits and token lifecycle', () => {
  const backup = require('../shared/backup.cjs');
  const plainMiB = backup.MAX_PLAIN_BYTES / (1024 * 1024);
  const containerMiB = backup.MAX_BACKUP_BYTES / (1024 * 1024);
  assert.equal(plainMiB, 6, 'plain backup payload limit changed');
  assert.equal(containerMiB, 8, 'encrypted backup container limit changed');

  const readme = read('README.md');
  assert.ok(readme.includes(`普通备份内容上限 ${plainMiB} MiB`) &&
    readme.includes(`加密容器上限 ${containerMiB} MiB`),
  'README.md must distinguish the 6 MiB plain backup and 8 MiB encrypted container limits');
  assert.ok(!readme.includes('备份文件上限 8 MiB'),
    'README.md must not describe the encrypted container limit as the generic backup file limit');

  const architecture = read('docs/architecture.md');
  const bridge = read('docs/bridge-protocol.md');
  assert.ok(architecture.includes(`普通备份 payload 上限 **${plainMiB} MiB**`),
    'docs/architecture.md must document the 6 MiB plain backup payload limit');
  assert.ok(architecture.includes(`加密容器上限 **${containerMiB} MiB**`),
    'docs/architecture.md must document the 8 MiB encrypted container limit');
  assert.ok(bridge.includes(`普通备份不含密码本且 payload ≤${plainMiB} MiB`),
    'docs/bridge-protocol.md must document the plain backup payload limit');
  assert.ok(bridge.includes(`加密容器 ≤${containerMiB} MiB`),
    'docs/bridge-protocol.md must document the encrypted container limit');

  const historySource = read('shared/history.cjs');
  const historyMax = Number(/const MAX_HISTORY = (\d+);/.exec(historySource)?.[1]);
  const searchMax = Number(/const MAX_SEARCH_QUERIES = (\d+);/.exec(historySource)?.[1]);
  const visitsMax = Number(/const MAX_VISITS = (\d+);/.exec(historySource)?.[1]);
  assert.deepEqual([historyMax, searchMax, visitsMax], [5000, 500, 100000],
    'shared history limits changed; update architecture and bridge protocol docs');
  assert.ok(architecture.includes(`访问记录（上限 ${historyMax}、单条累计访问次数上限 ${visitsMax}）`),
    'docs/architecture.md must document shared history and visit-count limits');
  assert.ok(architecture.includes(`访问历史（上限 ${historyMax}、单条累计访问次数上限 ${visitsMax}）`),
    'docs/architecture.md must document Android history and visit-count limits');
  assert.ok(bridge.includes(`上限分别 2000 / ${historyMax} / ${searchMax}`),
    'docs/bridge-protocol.md must document bookmark, history and search-query limits');
  assert.ok(architecture.includes('各自动化测试入口') &&
    architecture.includes('联网边界以 [testing.md](testing.md) 为准') &&
    !architecture.includes('各离线测试入口'),
  'docs/architecture.md must not classify all automation entry points as offline');
  assert.ok(architecture.includes('自动化测试依赖此机制隔离真实资料') &&
    !architecture.includes('离线测试依赖此机制隔离真实资料'),
  'docs/architecture.md must describe isolated test profiles without claiming all tests are offline');

  assert.ok(architecture.includes('app.getPath("downloads")') &&
    architecture.includes('`--media-test` 和 `--live-proxy-test` 重定向到临时配置的 `userData/downloads`'),
  'docs/architecture.md must describe normal system Downloads and isolated test downloads');
  assert.ok(!architecture.includes('下载文件默认写入 `userData/downloads`'),
    'docs/architecture.md still claims normal downloads go to userData/downloads');
  assert.ok(architecture.includes('passwords.enc') && architecture.includes('credentialVault') &&
    architecture.includes('AndroidKeyStore AES-256-GCM'),
  'docs/architecture.md must distinguish encrypted credential vaults from plaintext subscription caches');
  assert.ok(!architecture.includes('订阅与凭据目前以本机明文私有文件保存'),
    'docs/architecture.md still calls credential storage plaintext');
  assert.ok(architecture.includes('setDomStorageEnabled(true)') && architecture.includes('mica.start.v1'),
    'docs/architecture.md must connect Android DOM Storage to mica.start.v1');

  assert.ok(architecture.includes('`previewBackup` 不消费 token') &&
    architecture.includes('`applyBackup` 在解析前消费') &&
    architecture.includes('失败后不能复用同一 token'),
  'docs/architecture.md must document backup token consumption semantics');
  assert.ok(bridge.includes('不消费 token') && bridge.includes('在解析前一次性消费 token') &&
    bridge.includes('都不能复用同一 token'),
  'docs/bridge-protocol.md must document preview/apply token semantics');
  assert.ok(architecture.includes('rollbackFailed') && bridge.includes('回滚失败时需核对本机资料'),
    'backup rollback failure semantics must stay documented');

  const desktop = read('desktop/main.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  assert.ok(desktop.includes('app.getPath("downloads")') && desktop.includes('app.setPath("downloads", downloads)'),
    'desktop download directory implementation changed');
  assert.ok(android.includes('setDomStorageEnabled(true)'), 'Android UI DOM Storage must remain enabled');
  assert.ok(desktop.includes('state.profiles.length >= 80') && android.includes('profiles.size() >= 50'),
    'profile limits changed; update architecture and bridge protocol docs');
  assert.ok(architecture.includes('最多 80 份') && architecture.includes('最多 50 份') &&
    bridge.includes('订阅上限 Windows 80 份、Android 50 份'),
  'docs must match platform-specific subscription limits');
});

test('Windows private live proxy mode, CI diagnostics and platform download limits stay documented', () => {
  const readme = read('README.md');
  assert.ok(!readme.includes('四模式离线验收'),
    'README.md must not describe every Windows test mode as offline');
  assert.ok(readme.includes('私有测试订阅的在线代理模式'),
    'README.md must point readers to the private online proxy mode');
  assert.ok(readme.includes('订阅限 2 MiB'),
    'README.md must use the 2 MiB subscription limit');
  assert.ok(readme.includes('单次最多 100 个不同任务') &&
    readme.includes('任务记录上限 Windows 100 条、Android 200 条'),
  'README.md must distinguish batch size from platform-specific download task limits');

  const testing = read('docs/testing.md');
  assert.ok(!testing.includes('无头/离屏模式'),
    'docs/testing.md must not claim packaged Windows tests run headless or offscreen');
  assert.ok(testing.includes('无参数（人工确认正常启动后关闭）') &&
    testing.includes('CI 只自动运行后四个带模式参数的进程') &&
    !testing.includes('CI 验证后关闭'),
  'docs/testing.md must distinguish manual no-argument startup from automated CI modes');
  assert.ok(!testing.includes('失败时 `Mica-windows-smoke-logs`'),
    'docs/testing.md must not claim CI diagnostic logs are uploaded only on failure');
  assert.ok(testing.includes('通过 `if: always()` 尝试收集 `Mica-windows-smoke-logs`'),
    'docs/testing.md must describe always-attempted CI diagnostic collection');
  assert.ok(testing.includes('--live-proxy-test') &&
    testing.includes('MICA_TEST_SUBSCRIPTION') &&
    testing.includes('MICA_PRIVATE_LIVE_RESULT') &&
    testing.includes('https://www.cloudflare.com/cdn-cgi/trace'),
  'docs/testing.md must document the Windows private live proxy mode and its network target');
  assert.ok(testing.includes('URL 会出现在 `adb` 命令参数中') &&
    testing.includes('异常中止后建议卸载 `.dev` 清理'),
  'docs/testing.md must warn that Android live subscription URLs appear in adb arguments');

  const architecture = read('docs/architecture.md');
  assert.ok(architecture.includes('需私有测试订阅的 `--live-proxy-test`'),
    'docs/architecture.md must list the Windows private live proxy mode');
  assert.ok(architecture.includes('85 个 Windows action 白名单') &&
    architecture.includes('协议表并集为 89 个，另 4 个仅 Android'),
  'docs/architecture.md must distinguish the 85 Windows actions from the 89-action union');
  assert.ok(architecture.includes('最多 100 条记录') &&
    architecture.includes('最多 200 条记录'),
  'docs/architecture.md must document platform-specific download task limits');

  const bridge = read('docs/bridge-protocol.md');
  assert.ok(bridge.includes('当前 **85** 个 Windows action') &&
    bridge.includes('89 个为双端并集，另 4 个仅 Android'),
  'docs/bridge-protocol.md must distinguish the 85 Windows actions from the 89-action union');
  assert.ok(bridge.includes('任务记录上限 Windows 100 条、Android 200 条'),
    'docs/bridge-protocol.md must document platform-specific download task limits');

  const desktopDownloads = read('desktop/downloads.cjs');
  const androidDownloads = read('android/app/src/main/java/cn/czzu/mica/MicaDownloads.java');
  const desktopLimit = Number(/if \(this\.items\.length >= (\d+)\)/.exec(desktopDownloads)?.[1]);
  const androidLimit = Number(/if \(items\.size\(\) >= (\d+)/.exec(androidDownloads)?.[1]);
  assert.deepEqual([desktopLimit, androidLimit], [100, 200],
    'download task limits changed; update README, architecture and bridge protocol docs');

  const main = read('desktop/main.cjs');
  assert.ok(main.includes('const liveProxyTest = process.argv.includes("--live-proxy-test")') &&
    main.includes('MICA_TEST_SUBSCRIPTION') &&
    main.includes('delete process.env.MICA_TEST_SUBSCRIPTION') &&
    main.includes('mica-smoke-${crypto.randomUUID()}'),
  'desktop private live proxy setup changed; update docs/testing.md');

  const workflow = read('.github/workflows/release.yml');
  const diagnostics = slice(workflow,
    '      - name: Keep packaged smoke diagnostics',
    '  android:');
  assert.ok(diagnostics.includes('if: always()') &&
    diagnostics.includes('name: Mica-windows-smoke-logs'),
  'release workflow diagnostic artifact behavior changed; update docs/testing.md and release-runbook.md');

  const runbook = read('docs/release-runbook.md');
  const runbookWindows = slice(runbook,
    '| `windows`（Windows x64 installer）',
    '| `android`（Android arm64 development preview）');
  assert.ok(runbookWindows.includes('`npm test`') &&
    runbookWindows.includes('npm run cores -- --platform windows'),
  'docs/release-runbook.md must match the Windows CI job steps');
  assert.ok(runbook.includes('`Mica-windows-smoke-logs` 通过 `if: always()` 收集已有诊断日志，无日志时跳过上传'),
    'docs/release-runbook.md must describe always-attempted CI diagnostic collection');
});

test('bridge safety notes, payload normalization and user-script quotas match implementation', () => {
  const limits = require('../shared/userscripts.cjs');
  assert.deepEqual({
    scripts: limits.MAX_USER_SCRIPTS,
    source: limits.MAX_USER_SCRIPT_BYTES,
    metadata: limits.MAX_USER_SCRIPT_METADATA_BYTES,
    storage: limits.MAX_USER_SCRIPT_STORAGE_BYTES,
    patterns: limits.MAX_USER_SCRIPT_PATTERNS,
    value: limits.MAX_USER_SCRIPT_VALUE_BYTES,
    values: limits.MAX_USER_SCRIPT_VALUES_BYTES,
    keys: limits.MAX_USER_SCRIPT_VALUE_KEYS,
    keyLength: limits.MAX_USER_SCRIPT_VALUE_KEY_LENGTH,
    requires: limits.MAX_USER_SCRIPT_REQUIRES,
    requireBytes: limits.MAX_USER_SCRIPT_REQUIRE_BYTES,
    requiresTotal: limits.MAX_USER_SCRIPT_REQUIRES_TOTAL,
  }, {
    scripts: 50,
    source: 256 * 1024,
    metadata: 16 * 1024,
    storage: 16 * 1024 * 1024,
    patterns: 64,
    value: 256 * 1024,
    values: 8 * 1024 * 1024,
    keys: 256,
    keyLength: 128,
    requires: 6,
    requireBytes: 128 * 1024,
    requiresTotal: 256 * 1024,
  }, 'shared user-script limits changed; update README, architecture and bridge protocol docs');

  const androidScripts = read('android/app/src/main/java/cn/czzu/mica/UserScripts.java');
  for (const constant of [
    'static final int SOURCE_LIMIT = 256 * 1024;',
    'static final int METADATA_LIMIT = 16 * 1024;',
    'static final int STORAGE_LIMIT = 16 * 1024 * 1024;',
    'static final int SCRIPT_LIMIT = 50;',
    'static final int PATTERN_LIMIT = 64;',
    'static final int VALUE_LIMIT = 256 * 1024;',
    'static final int VALUES_LIMIT = 8 * 1024 * 1024;',
    'static final int VALUE_KEYS = 256;',
    'static final int VALUE_KEY_LENGTH = 128;',
    'static final int REQUIRE_LIMIT = 6;',
    'static final int REQUIRE_BYTES = 128 * 1024;',
    'static final int REQUIRES_TOTAL = 256 * 1024;',
  ]) {
    assert.ok(androidScripts.includes(constant), `Android user-script limit changed: ${constant}`);
  }

  const kib = (value) => value / 1024;
  const mib = (value) => value / (1024 * 1024);
  const quota = `最多 ${limits.MAX_USER_SCRIPTS} 个；每个脚本源码不超过 ${kib(limits.MAX_USER_SCRIPT_BYTES)} KiB，元数据须在前 ${kib(limits.MAX_USER_SCRIPT_METADATA_BYTES)} KiB 内结束；\`userscripts.json\` 与 \`userscript-values.json\` 文件上限分别为 ${mib(limits.MAX_USER_SCRIPT_STORAGE_BYTES)} MiB、${mib(limits.MAX_USER_SCRIPT_VALUES_BYTES)} MiB；\`@match\` 与 \`@exclude-match\` 各最多 ${limits.MAX_USER_SCRIPT_PATTERNS} 条；\`@require\` 最多 ${limits.MAX_USER_SCRIPT_REQUIRES} 条、单条 ${kib(limits.MAX_USER_SCRIPT_REQUIRE_BYTES)} KiB、总计 ${kib(limits.MAX_USER_SCRIPT_REQUIRES_TOTAL)} KiB；每脚本 GM 值最多 ${limits.MAX_USER_SCRIPT_VALUE_KEYS} 个键、${kib(limits.MAX_USER_SCRIPT_VALUE_BYTES)} KiB，所有 GM 值合计 ${mib(limits.MAX_USER_SCRIPT_VALUES_BYTES)} MiB。`;
  const architecture = read('docs/architecture.md');
  const bridge = read('docs/bridge-protocol.md');
  assert.ok(architecture.includes(quota),
    'docs/architecture.md must document the shared user-script and GM storage quotas');
  assert.ok(bridge.includes(quota),
    'docs/bridge-protocol.md must document the shared user-script and GM storage quotas');
  assert.ok(read('README.md').includes('所有脚本的 GM 值合计 8 MiB'),
    'README.md must distinguish per-script GM quota from the total GM value limit');

  assert.ok(architecture.includes('`payload` 不是 JSON 对象时归一化为空对象'),
    'docs/architecture.md must match Android payload normalization');
  assert.ok(bridge.includes('无痕页拒绝修改，临时按站点放行改用 `pausePrivateSite`'),
    'docs/bridge-protocol.md must document that setAdBlock is rejected in private tabs');
  assert.ok(bridge.includes('Android 不提供内嵌 DevTools') &&
    bridge.includes('`settings` 的 `webDebugging: true` 二次确认开启'),
  'docs/bridge-protocol.md must describe Android openDevTools behavior accurately');
  assert.ok(bridge.includes('Windows 打开系统下载目录；Android 打开系统外部存储根目录'),
    'docs/bridge-protocol.md must describe openFolder destinations accurately');
  assert.ok(bridge.includes('不保存正文，无痕页拒绝'),
    'docs/bridge-protocol.md must document that readArticle is unavailable in private tabs');
  assert.ok(bridge.includes('Windows 直接打开，Android 先弹窗确认'),
    'docs/bridge-protocol.md must distinguish Windows and Android external-link confirmation');

  const desktop = read('desktop/main.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  assert.ok(desktop.includes('"setAdBlock"].includes(action)') &&
    android.includes('"setAdBlock").contains(action)'),
  'private-tab setAdBlock restrictions changed; update docs/bridge-protocol.md');
  assert.ok(android.includes('Android 不提供内嵌开发者工具'),
    'Android openDevTools behavior changed; update docs/bridge-protocol.md');
  assert.ok(desktop.includes('await shell.openPath(app.getPath("downloads"))'),
    'Windows openFolder destination changed; update docs/bridge-protocol.md');
});

test('wallpaper limits match Windows and Android image validation', () => {
  const comfort = read('desktop/comfort.cjs');
  const pageImages = read('android/app/src/main/java/cn/czzu/mica/PageImages.java');
  assert.ok(comfort.includes('const imageLimit = 12 * 1024 * 1024;') &&
    comfort.includes('w <= 16384 && h <= 16384 && w*h <= 32000000'),
  'Windows wallpaper limits changed; update README and bridge protocol docs');
  assert.ok(pageImages.includes('SafeHttp.limited(input,12 * 1024 * 1024)') &&
    pageImages.includes('width <= 16384 && height <= 16384 && (long)width * height <= 64000000') &&
    pageImages.includes('Set.of("image/jpeg","image/png","image/webp","image/heif","image/heic","image/avif")'),
  'Android wallpaper limits changed; update README and bridge protocol docs');

  const readme = read('README.md');
  assert.ok(readme.includes('Windows 请选择小于等于 12 MiB、单边不超过 16384、3200 万像素的 JPEG 或 PNG') &&
    readme.includes('Android 支持 JPEG、PNG、WebP、HEIF、HEIC、AVIF，文件不超过 12 MiB、单边不超过 16384、6400 万像素，拒绝动画图片'),
  'README.md must document both platform wallpaper limits');
  const bridge = read('docs/bridge-protocol.md');
  assert.ok(bridge.includes('Windows：≤12 MiB、单边 ≤16384、≤3200 万像素，仅 JPEG/PNG') &&
    bridge.includes('Android：≤12 MiB、单边 ≤16384、≤6400 万像素，支持 JPEG/PNG/WebP/HEIF/HEIC/AVIF 且拒绝动画'),
  'docs/bridge-protocol.md must document both platform wallpaper limits');
});

test('runtime scope docs match backup threading, DNS routes, download restart, smoke and dialogs', () => {
  const readme = read('README.md');
  const architecture = read('docs/architecture.md');
  const bridge = read('docs/bridge-protocol.md');
  const testing = read('docs/testing.md');
  const runbook = read('docs/release-runbook.md');
  const main = read('desktop/main.cjs');
  const worker = read('desktop/backup-worker.cjs');
  const preload = read('desktop/page-preload.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidProxy = read('android/app/src/main/java/cn/czzu/mica/MicaProxy.java');
  const androidDownloads = read('android/app/src/main/java/cn/czzu/mica/MicaDownloads.java');
  const workflow = read('.github/workflows/release.yml');

  assert.ok(worker.includes("workerData.op === 'parse'") &&
    worker.includes('format.exportDocument') &&
    !worker.includes('mergeBackup'),
  'Windows backup worker scope changed; update README and architecture docs');
  const backupDiff = slice(main, 'function backupDiff(data)', 'async function dispatch');
  const applyBackup = slice(main, 'case "applyBackup": {', 'case "cancelBackup":');
  assert.ok(backupDiff.includes('backupFormat.mergeBackup') &&
    applyBackup.includes('backupFormat.mergeBackup'),
  'Windows backup diff/merge moved; update README and architecture docs');
  assert.ok(readme.includes('预览差异与恢复合并仍在主进程计算') &&
    architecture.includes('`backupDiff` 与 `applyBackup` 的 `mergeBackup` 仍在主进程执行'),
  'README and architecture must distinguish backup worker and main-process merge scope');

  const update = slice(main, 'async function getUpdate() {', 'function runBackupWorker(');
  assert.ok(main.includes('await partition.fetch(url, {') &&
    main.includes('publicSubscriptionFetch') &&
    main.includes('dnsResolver = makeCustomResolver') &&
    main.includes('if (networkBlocked()) return respond({ cancel: true });') &&
    update.includes('if (networkBlocked()) throw new Error(NETWORK_BLOCKED)') &&
    update.includes('await partition.fetch(') && update.includes("credentials: 'omit'"),
  'Windows DNS/proxy routing changed; update README and architecture docs');
  assert.ok(androidProxy.includes('mode == NetworkGuard.Mode.PROXY ? loopback(mixedPort) : Proxy.NO_PROXY') &&
    androidProxy.includes('SafeHttp.routeMatches(target, guard.dnsProtection())') &&
    androidProxy.includes('SafeHttp.proxyDns(dnsSetting, strict)') &&
    android.includes('SafeHttp.fetchPublic(UPDATE_API'),
  'Android DNS/proxy routing changed; update README and architecture docs');
  assert.ok(readme.includes('订阅 URL 仅在配置包含字面 IP DNS 时由自定义解析器直连并固定地址') &&
    readme.includes('更新检查走浏览器分区') &&
    readme.includes('下载仅在已连接代理节点时走该代理，纯 DNS-only 模式仍用系统解析'),
  'README must document platform-specific custom DNS coverage');
  assert.ok(architecture.includes('订阅 `publicSubscriptionFetch` 使用 Node `https`') &&
    architecture.includes('纯 DoH 订阅请求仍走系统解析') &&
    architecture.includes('更新检查使用浏览器分区 `partition.fetch`') &&
    architecture.includes('纯 DNS-only 模式使用 `Proxy.NO_PROXY` 和系统解析'),
  'architecture must document platform-specific custom DNS coverage');

  const settingsRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `settings` |'));
  const checkUpdateRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `checkUpdate` |'));
  assert.ok(settingsRow && settingsRow.includes('Windows 先等待 `applyDnsSetting`') &&
    settingsRow.includes('Android 在未同时请求 `webDebugging: true` 时先保存其余设置'),
  'bridge protocol settings row must distinguish Windows and Android DNS application');
  const privacyRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `checkNetworkPrivacy` |'));
  assert.ok(privacyRow?.includes('不访问外部检测站') && privacyRow.includes('`armed`') &&
    ['webView', 'management', 'downloads'].every(key => privacyRow.includes('`' + key + '`') && androidProxy.includes(`result.put("${key}"`)) &&
    bridge.includes('`proxy.blocked`') && bridge.includes('`settings.proxyDnsProtection`'),
  'bridge protocol must distinguish local network checks, policy preferences and active blocking');
  assert.ok(checkUpdateRow && checkUpdateRow.includes('浏览器分区 `partition.fetch`') &&
    checkUpdateRow.includes('Android 使用 `SafeHttp`'),
  'bridge protocol checkUpdate row must document platform network paths');
  assert.ok(architecture.includes('Windows 在 `applyBackup` 内等待 `dispatch("settings")`') &&
    architecture.includes('较早返回的 `settingsRestored=true` 不代表 DNS 已校验成功') &&
    bridge.includes('较早返回的 `settingsRestored` 不代表 DNS 已成功'),
  'backup restore DNS timing must be documented on both platforms');
  assert.ok(main.includes('await Promise.allSettled([partition?.setProxy(config)') &&
    architecture.includes('Windows 通过 `session.setProxy`'),
  'Windows browser proxy setup must use session.setProxy');
  assert.ok(androidProxy.includes('process == spawned) proxyLost("代理内核已停止")') &&
    androidProxy.includes('guard.block(); status = reason;') && androidProxy.includes('SafeHttp.blockNetwork(); owner.pauseDownloads();') &&
    androidProxy.includes('owner.hideWebPages(); owner.changed();'),
  'Android proxy core exit behavior changed; update README and architecture docs');
  assert.ok(readme.includes('DNS 结果异步更新，失败时回退并 toast 提示') &&
    readme.includes('Windows 代理内核意外退出时默认阻止直连') &&
    readme.includes('Android 则标记代理失败、暂停下载并隐藏网页'),
  'README must describe platform-specific proxy core exit recovery');
  assert.ok(architecture.includes('两端都会清除 DNS 设置并恢复应用直连网络') &&
    architecture.includes('Android 则标记代理失败、暂停下载并隐藏网页，需重新连接或明确断开') &&
    architecture.includes('两种代理内核退出都保留已保存的 DNS 偏好'),
  'architecture must document DNS core exit recovery semantics');

  assert.ok(androidDownloads.includes('item.status = "paused"; item.error = "上次会话已结束；继续时校验服务器后重新下载";') &&
    androidDownloads.includes('partial(item).delete();'),
  'Android restart download behavior changed; update README, architecture and bridge docs');
  assert.ok(readme.includes('跨进程重启会保留任务记录并把未完成任务标为已暂停') &&
    readme.includes('用户继续时重新校验服务器后从头下载'),
  'README must describe Android restart downloads as paused and revalidated');
  assert.ok(architecture.includes('跨进程重启会保留任务记录并把未完成任务置为 `paused`') &&
    architecture.includes('用户继续时重新校验服务器后从头下载'),
  'architecture must describe Android restart downloads as paused and revalidated');
  assert.ok(bridge.includes('Android 重启后会把未完成任务载入为 `paused` 并清空片段') &&
    bridge.includes('继续时重新校验服务器并从头下载'),
  'bridge protocol must describe Android restart downloads');
  assert.ok(!readme.includes('跨进程重启会安全重新开始') &&
    !architecture.includes('跨进程重启安全重新开始'),
  'docs must not imply Android downloads resume across process restarts');

  assert.ok(preload.includes('webFrame.executeJavaScript(code, false)') &&
    readme.includes('由隔离预加载脚本在页面脚本前取回，再经 `webFrame.executeJavaScript` 注入页面主世界') &&
    architecture.includes('由隔离 preload 在页面脚本前取回代码，再经 `webFrame.executeJavaScript` 注入页面主世界'),
  'user-script document-start injection path must be documented accurately');

  const smoke = slice(main, 'async function smokeTest()', 'app.whenReady().then');
  assert.ok(smoke.includes('navigateTab(tab, "https://example.com")') &&
    smoke.includes('await newTab()') &&
    smoke.includes('saveSessionState();') &&
    !smoke.includes('initializeTabs()') &&
    !smoke.includes('app.relaunch'),
  'Windows smoke test scope changed; update docs/testing.md');
  assert.ok(!testing.includes('更新元数据逻辑、验证重启恢复等') &&
    testing.includes('不执行第二次启动来核对重启恢复') &&
    testing.includes('只会在结尾保存会话状态'),
  'docs/testing.md must not claim smoke verifies restart recovery');

  assert.ok(main.includes('safe.length > 320 ? safe.slice(0, 320)') &&
    android.includes('safe.length() > 240 ? safe.substring(0,240)'),
  'external scheme confirmation truncation changed; update README and architecture docs');
  assert.ok(readme.includes('Windows 最多显示 320 字符、Android 最多 240 字符') &&
    architecture.includes('Windows 最多显示 320 字符、Android 最多显示 240 字符'),
  'docs must state external scheme confirmation display limits');

  assert.ok(workflow.includes("if: startsWith(github.ref, 'refs/tags/v')") &&
    readme.includes('若手动选择 `v*.*.*` tag ref，`publish` 条件仍会满足并创建预发布草稿') &&
    runbook.includes('若在 `workflow_dispatch` 中手动选择 `v*.*.*` tag ref，`publish` 条件仍满足并会创建草稿 Release；选择分支 ref 的手动运行只构建、验测并上传 artifact，不创建 Release'),
  'release workflow tag-ref behavior must stay documented');

  const connectProxyRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `connectProxy` |'));
  const disconnectProxyRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `disconnectProxy` |'));
  assert.ok(connectProxyRow && connectProxyRow.includes('Android 对 WebView 与 `SafeHttp` 管理请求') &&
    disconnectProxyRow && disconnectProxyRow.includes('Android WebView 与 `SafeHttp`'),
  'bridge proxy rows must describe Android WebView and SafeHttp scope');

  const bookmarkRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `bookmark` |'));
  const removeBookmarkRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `removeBookmark` |'));
  const editBookmarkRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `editBookmark` |'));
  const addBookmark = slice(main, 'async function addBookmark', 'async function downloadFromPage');
  const removeBookmarkCase = slice(main, 'case "removeBookmark": {', 'case "editBookmark":');
  assert.ok(!addBookmark.includes('checkRevision') &&
    bookmarkRow && !bookmarkRow.includes('bookmarkRevision') &&
    bookmarkRow.includes('2000'),
  'bookmark row must not claim bookmarkRevision validation');
  assert.ok(removeBookmarkCase.includes('payload.revision') &&
    removeBookmarkCase.includes('payload.url') &&
    removeBookmarkRow && removeBookmarkRow.includes('按 `url`（缺省当前页）删除') &&
    removeBookmarkRow.includes('可带 `revision`'),
  'removeBookmark row must describe URL deletion and optional revision validation');
  assert.ok(read('desktop/library.cjs').includes('url: items[pos].url') &&
    editBookmarkRow && editBookmarkRow.includes('网址与时间保持不变'),
  'editBookmark row must state that URL and time remain unchanged');
  assert.ok(bridge.includes('原生弹窗显示来源、协议与链接（Windows 最多 320 字符、Android 最多 240 字符，超长截断）') &&
    !bridge.includes('协议与完整参数'),
  'bridge protocol section 7 must not claim the full custom-scheme URL is displayed');
  assert.ok(architecture.includes('负责在页面脚本前取回并派发已启用的 `@run-at document-start` 用户脚本到页面主世界'),
    'architecture module table must describe the isolated preload as fetch/dispatch only');

  const newTabDesktop = slice(main, 'case "newTab":', 'case "moveTab":');
  const newTabAndroid = slice(android, 'case "newTab":', 'case "closePrivateTabs":');
  const newTabRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `newTab` |'));
  const newTabReadsExtras = /payload(?:\.(?:url|background)|\.(?:get|has)\("(?:url|background)"\))/;
  assert.ok(newTabDesktop.includes('payload.isPrivate') &&
    newTabAndroid.includes('payload.get("isPrivate")') &&
    !newTabReadsExtras.test(newTabDesktop) &&
    !newTabReadsExtras.test(newTabAndroid),
  'newTab payload handling changed; update docs/bridge-protocol.md');
  assert.ok(newTabRow && newTabRow.includes('仅识别 `isPrivate`') &&
    newTabRow.includes('忽略 `url`、`background`'),
  'bridge protocol newTab row must describe ignored url/background payloads');

  const androidBack = slice(android, 'case "back":', 'case "forward":');
  const backRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `back` |'));
  assert.ok(androidBack.includes('if (immersive) setImmersive(active(),false); else historyStep(active(),PageMotion.BACK);'),
    'Android back behavior changed; update docs/bridge-protocol.md');
  assert.ok(backRow && backRow.includes('本次不执行历史后退'),
    'bridge protocol back row must state that leaving immersive consumes the back action');

  const previewImport = slice(read('src/library.ts'), 'export function previewImport(', 'return { records, duplicate, invalid };');
  const desktopBookmarkMerge = slice(read('desktop/library.cjs'), 'function merge(items, records)', 'function selectedByUrls');
  const androidLibrary = read('android/app/src/main/java/cn/czzu/mica/BrowserLibrary.java');
  const bookmarkImportRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `importBookmarks` |'));
  assert.ok(previewImport.includes('if (seen.has(u.href)) { duplicate++; continue; }') &&
    previewImport.includes('existing.length + records.length > MAX_BOOKMARKS') &&
    desktopBookmarkMerge.includes('items.length + records.length > MAX_BOOKMARKS') &&
    desktopBookmarkMerge.includes('if (seen.has(url)) throw') &&
    androidLibrary.includes('current.size() + rows.getAsJsonArray().size() > MAX_BOOKMARKS') &&
    androidLibrary.includes('if (!seen.add(parsed.toString())) throw'),
  'bookmark import preview/native validation changed; update docs/bridge-protocol.md');
  assert.ok(bookmarkImportRow && bookmarkImportRow.includes('界面预览先解析导入文件') &&
    bookmarkImportRow.includes('原生合并校验') &&
    bookmarkImportRow.includes('原生拒绝重复记录或超限'),
  'bridge protocol importBookmarks row must distinguish preview dedupe from native validation');

  const desktopDisconnect = slice(main, 'case "disconnectProxy": {', 'case "selectNode": {');
  const androidDisconnect = slice(androidProxy, 'synchronized void disconnect()', 'synchronized void shutdown()');
  assert.ok(desktopDisconnect.includes('if (state.settings.dns)') &&
    desktopDisconnect.includes('await applyDnsSetting(state.settings.dns)') &&
    androidDisconnect.includes('if (!dnsSetting.isEmpty())') && androidDisconnect.includes('guard.release()') &&
    androidDisconnect.includes('startDnsOnly(dnsSetting)'),
  'disconnectProxy DNS-only restoration changed; update docs/bridge-protocol.md');
  assert.ok(disconnectProxyRow && disconnectProxyRow.includes('DNS-only 本机解析内核') &&
    disconnectProxyRow.includes('未配置 DNS 才恢复纯直连'),
  'bridge protocol disconnectProxy row must describe DNS-only restoration');

  const desktopSelectNode = slice(main, 'case "selectNode": {', 'case "checkUpdate":');
  const androidSelectNode = slice(android, 'case "selectNode": {', 'case "checkUpdate":');
  const selectNodeRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `selectNode` |'));
  assert.ok(desktopSelectNode.includes('!state.proxy.enabled') &&
    desktopSelectNode.includes('await startCore(p, name)') &&
    androidSelectNode.includes('if (proxy.enabled()) proxy.connect(profile,name,generation); else profile.selected = name'),
  'selectNode platform behavior changed; update docs/bridge-protocol.md');
  assert.ok(selectNodeRow && selectNodeRow.includes('Windows 仅在代理已连接时') &&
    selectNodeRow.includes('Android 已连接时立即切换重连') &&
    selectNodeRow.includes('未连接时仅把节点保存为所选节点'),
  'bridge protocol selectNode row must distinguish Windows and Android offline behavior');

  const androidDevTools = slice(android, 'case "openDevTools":', 'case "downloadAction":');
  const openDevToolsRow = bridge.split(/\r?\n/).find((line) => line.startsWith('| `openDevTools` |'));
  assert.ok(androidDevTools.includes('if (!Boolean.TRUE.equals(settings.get("developerMode"))) throw') &&
    androidDevTools.includes('throw new IllegalStateException("Android 不提供内嵌开发者工具'),
  'Android openDevTools error behavior changed; update docs/bridge-protocol.md');
  assert.ok(openDevToolsRow && openDevToolsRow.includes('无论开发者模式关闭还是开启都以错误拒绝') &&
    openDevToolsRow.includes('`chrome://inspect` 引导'),
  'bridge protocol openDevTools row must state that Android always rejects the action');

  const androidSettingsDispatch = slice(android, '} else if (action.equals("settings") && payload.has("dns")', '} else if (List.of("download"');
  const androidUpdateSettings = slice(android, 'private void updateSettings(', 'private void applyDnsAsync');
  assert.ok(androidSettingsDispatch.includes('&& !(hasBoolean(payload,"webDebugging")') &&
    androidSettingsDispatch.includes('applyDnsAsync(targetDns,id);') &&
    androidSettingsDispatch.includes('updateSettings(payload); confirmWebDebugging(id);') &&
    androidUpdateSettings.includes('if (nextDns != null) applyDnsAsync(nextDns,null);'),
  'Android combined DNS/webDebugging settings behavior changed; update docs/bridge-protocol.md');
  assert.ok(settingsRow && settingsRow.includes('Android 在未同时请求 `webDebugging: true` 时') &&
    settingsRow.includes('若同时带 `dns`，走调试确认分支') &&
    settingsRow.includes('`updateSettings` 会异步发起 DNS 校验且不等待其完成') &&
    bridge.includes('含 `dns` 且未请求 `webDebugging: true`') &&
    bridge.includes('若同时含 `dns` 则由 `updateSettings` 异步发起 DNS 校验且不等待完成'),
  'bridge protocol settings docs must describe combined DNS/webDebugging dispatch');
});

test('tab, bookmark, credential, download and page-save action contracts match docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const desktopLibrary = read('desktop/library.cjs');
  const androidLibrary = read('android/app/src/main/java/cn/czzu/mica/BrowserLibrary.java');
  const sharedCredentials = read('shared/credentials.cjs');
  const androidCredentials = read('android/app/src/main/java/cn/czzu/mica/CredentialVault.java');
  const desktopDownloads = read('desktop/downloads.cjs');
  const androidDownloads = read('android/app/src/main/java/cn/czzu/mica/MicaDownloads.java');
  const desktopRate = read('desktop/rate.cjs');
  const desktopPageSave = read('desktop/page-save.cjs');
  const androidPageSave = read('android/app/src/main/java/cn/czzu/mica/PageSave.java');
  const comfort = read('desktop/comfort.cjs');
  const pageImages = read('android/app/src/main/java/cn/czzu/mica/PageImages.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  const desktopSwitch = slice(desktop, 'case "switchTab": {', 'case "closeTab":');
  const androidSwitch = slice(android, 'case "switchTab": {', 'case "closeTab":');
  assert.ok(desktopSwitch.includes('target.isPrivate || activeTab()?.isPrivate') &&
    androidSwitch.includes('active().isPrivate || tab.isPrivate'),
  'switchTab expectedUrl platform guard changed; update docs/bridge-protocol.md');
  assert.ok(row('switchTab')?.includes('带 `expectedUrl` 时当前与目标标签都必须为普通页且目标网址完全匹配'),
    'bridge switchTab row must document the ordinary-tab expectedUrl guard');

  assert.ok(desktop.includes("if (payload.tabId !== state.activeId) throw new Error('标签页已变化');") &&
    android.includes('workspace.reopen(active(),string(payload,"tabId","")') &&
    desktop.includes('return tab.id;') &&
    android.includes('return tab.id;'),
  'reopenTab active-tab binding or return value changed; update docs/bridge-protocol.md');
  assert.ok(row('reopenTab')?.includes('需带当前 `tabId`') &&
    row('reopenTab')?.includes('返回新标签 ID') &&
    row('reopenTab')?.includes('保留固定状态与相对位置'),
  'bridge reopenTab row must document tabId binding, returned id and placement');

  const desktopCloseTabs = slice(desktop, 'case "closeTabs": {', 'case "copyTabLink":');
  const androidCloseTabs = slice(android, 'case "closeTabs": {', 'case "copyTabLink":');
  assert.ok(desktopCloseTabs.includes('return ids.length;') &&
    androidCloseTabs.includes('return ids.size();'),
  'closeTabs return value changed; update docs/bridge-protocol.md');
  assert.ok(row('closeTabs')?.includes('返回实际关闭数量'),
    'bridge closeTabs row must document the closed count result');

  const desktopBookmarkBatch = slice(desktop, 'case "removeBookmarks":', 'case "pickBookmarkFile":');
  const androidBookmarkBatch = slice(android, 'case "removeBookmarks": {', 'case "editBookmark":');
  assert.ok(desktopBookmarkBatch.includes('return next.length;') &&
    androidBookmarkBatch.includes('return next.size();'),
  'bookmark batch remaining-count result changed; update docs/bridge-protocol.md');
  assert.ok(row('bookmark')?.includes('返回 `true` 表示新增、`false` 表示取消收藏') &&
    row('removeBookmark')?.includes('返回 `true` 表示已删除、`false` 表示不存在') &&
    row('removeBookmarks')?.includes('返回删除后的收藏总数') &&
    row('moveBookmarks')?.includes('返回移动后的收藏总数'),
  'bridge bookmark rows must document boolean and remaining-count results');

  assert.ok(desktopLibrary.includes('text(title,160,true)') &&
    desktopLibrary.includes('text(folder,40)') &&
    androidLibrary.includes('text(payload,"title",160,true)') &&
    androidLibrary.includes('text(payload,"folder",40,false)'),
  'bookmark edit field bounds changed; update docs/bridge-protocol.md');
  assert.ok(row('editBookmark')?.includes('`title` ≤160、`folder` ≤40 字符') &&
    row('moveBookmarks')?.includes('`folder` ≤40 字符'),
  'bridge bookmark edit/move rows must document title and folder limits');

  assert.ok(desktopLibrary.includes('return items.length;') &&
    android.includes('reply(request,export.size(),null);') &&
    row('exportBookmarks')?.includes('成功返回导出条数，取消返回 `null`'),
  'exportBookmarks result contract changed; update docs/bridge-protocol.md');
  assert.ok(row('pickBookmarkFile')?.includes('成功返回 UTF-8 文本，取消返回 `null`'),
    'bridge pickBookmarkFile row must document its text/null result');

  const desktopHistory = slice(desktop, 'case "removeHistory":', 'case "removeSearchQuery":');
  const androidHistory = slice(android, 'case "removeHistory":', 'case "removeSearchQuery":');
  assert.ok(desktopHistory.includes('library.checkRevision(payload.revision, state.historyRevision)') &&
    desktopHistory.includes('payload.indices') &&
    androidHistory.includes('BrowserLibrary.checkRevision(payload,historyRevision)') &&
    androidHistory.includes('payload.getAsJsonArray("indices")') &&
    row('removeHistory')?.includes('必带 `revision` 与 `indices`'),
  'removeHistory payload contract changed; update docs/bridge-protocol.md');

  assert.ok(sharedCredentials.includes('const MAX_CREDENTIALS = 10000;') &&
    sharedCredentials.includes('const MAX_VAULT_BYTES = 8 * 1024 * 1024;') &&
    sharedCredentials.includes('cleanLabel(payload.label, 80)') &&
    sharedCredentials.includes('cleanText(payload.username, 200, false)') &&
    sharedCredentials.includes('cleanNote(payload.note)') && sharedCredentials.includes('note.length > 500') &&
    sharedCredentials.includes('cleanSecret(payload.password, 512, true)') &&
    sharedCredentials.includes('u.href.length > 2048') &&
    androidCredentials.includes('static final int MAX_CREDENTIALS = 10000;') &&
    androidCredentials.includes('static final int MAX_ENCRYPTED_BYTES = 8 * 1024 * 1024;') &&
    androidCredentials.includes('cleanText(cred,"label",80)') &&
    androidCredentials.includes('cleanUsername(cred)') && androidCredentials.includes('cleanText(row,"username",200)') &&
    androidCredentials.includes('cleanNote(cred)') && androidCredentials.includes('note.length() > 500') &&
    androidCredentials.includes('cleanPassword(password,true)') &&
    androidCredentials.includes('normalized.length() > 2048'),
  'credential vault bounds changed; update docs/bridge-protocol.md');
  const desktopCapture = slice(desktop, "if (action === 'captureCredential') {", "if (action === 'savePage') {");
  const androidCapture = slice(android, 'private void captureCredentialAsync', 'private static String cleanTitle');
  assert.ok(desktopCapture.includes('username.length > 200 || password.length > 512') &&
    desktopCapture.includes("url: new URL(tab.url).origin + '/'") &&
    androidCapture.includes('username.length() > 200 || password.length() > 512') &&
    androidCapture.includes('encodedPath("/").query(null).fragment(null)') &&
    androidCapture.includes('out.put("username"') &&
    androidCapture.includes('out.put("password"') &&
    !androidCapture.includes('substring(0,'),
  'captureCredential length rejection or origin-only URL changed; update docs/bridge-protocol.md');
  assert.ok(desktop.includes('return { filledUser: !!filled?.filledUser, filledPassword: !!filled?.filledPassword, hasPasswordField: !!filled?.hasPasswordField, label: row.label };') &&
    android.includes('out.put("filledUser"') &&
    android.includes('out.put("filledPassword"') &&
    android.includes('out.put("hasPasswordField"') &&
    desktop.includes('return { id };') &&
    android.includes('Map.of("id",savedId)') &&
    desktop.includes('return { label: row.label };') &&
    android.includes('Map.of("label",String.valueOf(row.get("label")))'),
  'credential action result fields changed; update docs/bridge-protocol.md');
  assert.ok(bridge.includes('密码本共同边界：最多 10000 条') &&
    bridge.includes('加密密码库的读写大小上限双端均为 8 MiB') &&
    bridge.includes('`label` ≤80、`username` ≤200、`note` ≤500、`password` ≤512') &&
    bridge.includes('超长拒绝，不截断') &&
    bridge.includes('`saveCredential` 需 `revision` 与 `credential` 对象并返回 `{ id }`') &&
    bridge.includes('`fillCredential` 返回 `{ filledUser, filledPassword, hasPasswordField, label }`') &&
    bridge.includes('`captureCredential` 返回 `{ url, label, username, password }`') &&
    bridge.includes('`copyCredential` 返回 `{ label }`'),
  'docs/bridge-protocol.md must document credential field bounds and result shapes');

  const desktopAdd = slice(desktopDownloads, 'async add(url, options = {}) {', '  pump() {');
  const androidAdd = slice(androidDownloads, 'String add(String raw)', 'synchronized Item byId');
  assert.ok(androidAdd.includes('SafeHttp.publicHost(url)') && androidAdd.includes('SafeHttp.requireNetwork()'));
  assert.ok(desktopAdd.includes('return id;') && androidAdd.includes('return item.id;'),
    'download add result changed; update docs/bridge-protocol.md');
  assert.ok(desktopRate.includes('id.length>64') &&
    androidDownloads.includes('id.length()>64') &&
    row('download')?.includes('新建下载任务并返回任务 ID') &&
    row('downloadBatch')?.includes('每个 1–64 字符'),
  'download id result or bounds changed; update docs/bridge-protocol.md');

  assert.ok(desktopPageSave.includes("['png','pdf'].includes(format)") &&
    desktopPageSave.includes("viewport && format!=='png'") &&
    desktopPageSave.includes('width<=8192') &&
    desktopPageSave.includes('height<=30000 && width*height<=24000000') &&
    desktopPageSave.includes('MAX_BYTES = 64*1024*1024') &&
    desktopPageSave.includes('20000') &&
    androidPageSave.includes('width>0 && width<=8192 && height>0 && height<=30000 && (long)width*height<=12000000') &&
    androidPageSave.includes('270000L') &&
    androidPageSave.includes('done.accept(true,null)'),
  'savePage format, size or timeout bounds changed; update docs/bridge-protocol.md');
  assert.ok(bridge.includes('Windows 长截图限 8192×30000 且不超过 2400 万像素、输出不超过 64 MiB、采集超时 20 秒') &&
    bridge.includes('Android 长截图限 8192×30000 且不超过 1200 万像素并检查可用内存') &&
    bridge.includes('PDF 只拉起系统打印并立即返回 `true`'),
  'docs/bridge-protocol.md must document platform page-save bounds and PDF return timing');

  assert.ok(comfort.includes('result.length <= 700000') &&
    pageImages.includes('data:image/jpeg;base64,') &&
    pageImages.includes('700000') &&
    row('pickWallpaper')?.includes('成功返回 JPEG data URL（≤700000 字符），取消返回 `null`'),
  'pickWallpaper result contract changed; update docs/bridge-protocol.md');
});

test('settings, proxy and UI event contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const core = read('shared/core.cjs');
  const desktopRate = read('desktop/rate.cjs');
  const androidGate = read('android/app/src/main/java/cn/czzu/mica/DownloadGate.java');
  const autoSleep = read('shared/auto-sleep.cjs');
  const androidSleep = read('android/app/src/main/java/cn/czzu/mica/AutoSleep.java');
  const androidHttp = read('android/app/src/main/java/cn/czzu/mica/SafeHttp.java');
  const app = read('src/App.tsx');
  const androidScripts = read('android/app/src/main/java/cn/czzu/mica/UserScripts.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  assert.ok(core.includes('template.length > 2048') &&
    core.includes('template.split("%s").length !== 2') &&
    core.includes('parts.length > 3') &&
    core.includes('value.length > 500') &&
    core.includes('seen.has(normalized)') &&
    androidHttp.includes('template.length() > 2048') &&
    androidHttp.includes('result.size() >= 3') &&
    androidHttp.includes('value.length() > 500') &&
    androidHttp.includes('result.add(normalized)'),
  'search-template or DNS settings bounds changed; update docs/bridge-protocol.md');
  assert.ok(desktopRate.includes('const limits = [0,128,256,512,1024,2048,4096,8192,16384];') &&
    androidGate.includes('RATES=List.of(0,128,256,512,1024,2048,4096,8192,16384)') &&
    autoSleep.includes('const AUTO_SLEEP_MINUTES = [5, 15, 30, 60];') &&
    autoSleep.includes('const MAX_ALLOW = 256;') &&
    androidSleep.includes('MINUTES = List.of(5, 15, 30, 60)') &&
    androidSleep.includes('MAX_ALLOW = 256'),
  'download-limit or auto-sleep setting bounds changed; update docs/bridge-protocol.md');
  assert.ok(desktop.includes('["light", "dark", "system"].includes(payload.theme)') &&
    desktop.includes('[2, 4, 8, 16].includes(Number(payload.connections))') &&
    desktop.includes('["bing", "duckduckgo"].includes(payload.searchEngine)') &&
    android.includes('List.of("light","dark","system").contains(theme)') &&
    android.includes('List.of(2,4,8,16).contains(nextConnections)') &&
    android.includes('List.of("bing","duckduckgo").contains(engine)'),
  'settings enum values changed; update docs/bridge-protocol.md');
  assert.ok(bridge.includes('`theme` 取 `light`/`dark`/`system`') &&
    bridge.includes('`connections` 取 `2`/`4`/`8`/`16`') &&
    bridge.includes('`downloadLimit`（KiB/s）取 `0`/`128`/`256`/`512`/`1024`/`2048`/`4096`/`8192`/`16384`') &&
    bridge.includes('`autoSleepMinutes` 取 `5`/`15`/`30`/`60`') &&
    bridge.includes('`sleepAllow` 为最多 256 条纯域名') &&
    bridge.includes('自定义模板 ≤2048 字符、仅 HTTP(S)、不含账号密码且必须且只能有一个 `%s`') &&
    bridge.includes('`dns` 最多 3 个不重复的公网 IPv4/IPv6、`tcp://公网 IP[:端口]` 或 HTTPS DoH 地址，总文本 ≤500 字符'),
  'docs/bridge-protocol.md must document exact settings field bounds');

  const desktopConnect = slice(desktop, 'case "connectProxy": {', 'case "disconnectProxy": {');
  const androidConnect = slice(android, 'case "connectProxy": {', 'case "disconnectProxy":');
  assert.ok(desktopConnect.includes('await startCore(p, p.selected);') &&
    desktopConnect.includes("Object.hasOwn(payload, 'node')") &&
    desktopConnect.includes('await startCore(p, payload.node)') &&
    desktopConnect.includes('await saveProfiles()') &&
    androidConnect.includes('string(payload,"node",profile.selected)'),
  'connectProxy node selection changed; update docs/bridge-protocol.md');
  assert.ok(row('connectProxy')?.includes('双端可用可选 `node`') &&
    row('connectProxy')?.includes('缺省使用保存的 `selected`') && row('connectProxy')?.includes('不回退第一个节点'),
  'bridge connectProxy row must document exact node retry on both platforms');

  assert.ok(app.includes('event.command === "find"') &&
    app.includes('event.command === "focusAddress"') &&
    app.includes('event.command === "backOverlay"') &&
    app.includes('event.command === "downloads" || event.command === "scripts" || event.command === "history" || event.command === "bookmarks"') &&
    app.includes('setPanel(null);') &&
    app.includes('setDrawer(false);') &&
    app.includes('setFindPage("");'),
  'native ui event handling changed; update docs/bridge-protocol.md section 5');
  assert.ok(bridge.includes('`find` 打开页内查找') &&
    bridge.includes('`focusAddress` 聚焦并全选地址栏') &&
    bridge.includes('`downloads`/`scripts`/`history`/`bookmarks` 收起抽屉并打开对应面板') &&
    bridge.includes('`backOverlay` 依次关闭地址栏、抽屉、更多菜单、面板子层或查找栏') &&
    bridge.includes('`escape`/`showTab` 收起抽屉、面板与查找栏并回到当前标签页'),
  'docs/bridge-protocol.md must document each native ui command');

  assert.ok(desktop.includes('return userScriptSummary(script);') &&
    androidScripts.includes('return script.summary();') &&
    row('installUserScript')?.includes('成功返回脚本摘要，取消返回 `null`'),
  'installUserScript result contract changed; update docs/bridge-protocol.md');
  assert.ok(android.includes('main.postDelayed(() -> { if (!done[0]) { done[0] = true; reply(request,false,null); } }, 3000);') &&
    row('runUserScriptCommand')?.includes('Android 3 秒未返回按 `false` 处理'),
  'runUserScriptCommand timeout contract changed; update docs/bridge-protocol.md');
});

test('release workflow draft artifact list matches runbook exactly', () => {
  const workflow = read('.github/workflows/release.yml');
  const runbook = read('docs/release-runbook.md');
  const windowsUpload = slice(workflow, 'name: Mica-windows-x64', 'name: Mica-windows-smoke-logs');
  const androidUpload = slice(workflow, 'name: Mica-android-arm64-dev', 'android-signed:');
  const publish = slice(workflow, '  publish:', '          body: |');

  for (const pattern of [
    '${{ steps.windows.outputs.directory }}/*-Windows-x64-Setup.exe',
    '${{ steps.windows.outputs.directory }}/*.blockmap',
    '${{ steps.windows.outputs.directory }}/*.sha256',
    '${{ steps.windows.outputs.directory }}/*-SOURCE.tar.gz',
    '${{ steps.windows.outputs.directory }}/LICENSE-*.txt',
    '${{ steps.windows.outputs.directory }}/NOTICE-*.txt',
    '${{ steps.windows.outputs.directory }}/THIRD_PARTY_NOTICES.md',
    '${{ steps.windows.outputs.directory }}/build-manifest.json',
  ]) {
    assert.ok(windowsUpload.includes(pattern), `Windows CI artifact upload changed: ${pattern}`);
  }
  for (const pattern of [
    'release/*-Android-arm64.apk',
    'release/SHA256SUMS-android.txt',
    'release/*-SOURCE.tar.gz',
    'release/*.sha256',
    'release/LICENSE-*.txt',
  ]) {
    assert.ok(androidUpload.includes(pattern), `Android CI artifact upload changed: ${pattern}`);
  }
  assert.ok(publish.includes('name: Mica-windows-x64') &&
    publish.includes('name: Mica-android-arm64-dev') &&
    publish.includes('files: release/*'),
  'publish job must merge the Windows and Android development artifacts into the draft release');

  const names = [
    'Mica-<v>-Windows-x64-Setup.exe',
    'Mica-<v>-Windows-x64-Setup.exe.blockmap',
    'Mica-<v>-Windows-x64-Setup.exe.sha256',
    'mihomo-v1.19.35-SOURCE.tar.gz',
    'mihomo-v1.19.35-SOURCE.tar.gz.sha256',
    'LICENSE-Mica.txt',
    'LICENSE-mihomo.txt',
    'NOTICE-mihomo.txt',
    'THIRD_PARTY_NOTICES.md',
    'build-manifest.json',
    'Mica-<v>-dev-Android-arm64.apk',
    'SHA256SUMS-android.txt',
  ];
  assert.ok(runbook.includes('`publish` 合并后的 12 项文件精确为') &&
    runbook.includes('前 10 项来自 `Mica-windows-x64` artifact') &&
    runbook.includes('后 2 项仅由 `Mica-android-arm64-dev` artifact 提供'),
  'docs/release-runbook.md must explain the exact merged draft payload split');
  for (const name of names) {
    assert.ok(runbook.includes(`\`${name}\``), `docs/release-runbook.md is missing draft artifact ${name}`);
  }
});

test('Tab snapshot common and platform-specific fields match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const architecture = read('docs/architecture.md');
  const types = read('src/types.ts');
  const desktop = read('desktop/main.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const sites = read('desktop/sites.cjs');
  const desktopPageTools = read('desktop/page-tools.cjs');
  const androidPageTools = read('android/app/src/main/java/cn/czzu/mica/PageTools.java');
  const desktopSnapshot = slice(desktop, 'function snapshot(full = true)', 'function emitSnapshot()');
  const androidSnapshot = slice(android,
    'private Map<String,Object> buildSnapshot(boolean full)',
    'private final class AndroidBridge');

  for (const field of [
    'id: string;',
    'title: string;',
    'url: string;',
    'loading?: boolean;',
    'isPrivate?: boolean;',
    'pinned?: boolean;',
    'sleeping?: boolean;',
    'audible?: boolean;',
    'muted?: boolean;',
    'zoom?: number;',
    'desktopMode?: boolean;',
    "mediaPermission?: 'ask' | 'allow' | 'block' | 'denied';",
    'documentRevision?: number;',
    'blockedCount?: number;',
    'pausedHost?: string;',
    'canGoBack?: boolean;',
    'canGoForward?: boolean;',
    'scriptCommands?: { id: string; caption: string }[];',
    'error?: string;',
  ]) {
    assert.ok(types.includes(field), `src/types.ts Tab field changed: ${field}`);
  }

  assert.ok(desktopSnapshot.includes("mediaPermission: tab.id === state.activeId ? sites.status(state.tabs[index]) : 'denied'") &&
    desktopSnapshot.includes('sleeping: !!tab.restored && !tab.isPrivate') &&
    desktopSnapshot.includes('audible: !tab.isPrivate && !!view?.webContents?.isCurrentlyAudible?.()') &&
    desktopSnapshot.includes('muted: !tab.isPrivate && !!view?.webContents?.isAudioMuted?.()') &&
    desktopSnapshot.includes('documentRevision: tab.documentRevision ?? 0') &&
    desktopSnapshot.includes('zoom: zoomFor(tab)?.get(tab.url) ?? 100') &&
    desktopSnapshot.includes('scriptCommands: userScriptCommands.get(tab.id) || []') &&
    !desktopSnapshot.includes('desktopMode'),
  'Windows snapshot Tab fields changed; update docs/bridge-protocol.md section 4.1');
  assert.ok(androidSnapshot.includes('value.put("pausedHost",tab.pausedHost); value.put("blockedCount",tab.blockedCount.get());') &&
    androidSnapshot.includes('value.put("sleeping",tab.sleeping && !tab.isPrivate && !HOME.equals(tab.url));') &&
    androidSnapshot.includes('value.put("desktopMode",tab.desktopMode);') &&
    androidSnapshot.includes('value.put("documentRevision",tab.documentRevision);') &&
    androidSnapshot.includes('value.put("scriptCommands", scriptCommandsList(tab));') &&
    androidSnapshot.includes('value.put("canGoBack",tab.view != null && tab.view.canGoBack());') &&
    androidSnapshot.includes('if (!tab.error.isEmpty()) value.put("error",tab.error);') &&
    !androidSnapshot.includes('mediaPermission') &&
    !androidSnapshot.includes('audible') &&
    !androidSnapshot.includes('muted'),
  'Android snapshot Tab fields changed; update docs/bridge-protocol.md section 4.1');

  assert.ok(desktopPageTools.includes('const validZoom = n => Number.isInteger(n) && n >= 50 && n <= 200 && n % 10 === 0;') &&
    desktopPageTools.includes('const MAX_SITES = 200;') &&
    androidPageTools.includes('zoom.getAsString().matches("[5-9]0|1[0-9]0|200")') &&
    androidPageTools.includes('static final int LIMIT = 200;'),
  'Tab zoom bounds changed; update docs/bridge-protocol.md section 4.1');
  assert.ok(desktop.includes('tab.documentRevision = (tab.documentRevision ?? 0) + 1;') &&
    desktop.includes('tab.blockedCount = 0;') &&
    android.includes('tab.documentRevision++;') &&
    android.includes('tab.blockedCount.set(0);') &&
    desktop.includes('userScriptCommands.delete(tab.id);') &&
    android.includes('tab.scriptCommands.clear();') &&
    desktop.includes(':(c[0-9]{1,3})') &&
    android.includes(':(c[0-9]{1,3})'),
  'Tab document revision, blocked count or script command lifecycle changed; update docs/bridge-protocol.md section 4.1');
  assert.ok(sites.includes("return this.#modes.get(origin) ?? 'ask';") &&
    sites.includes("this.#modes.set(page.origin, 'allow');") &&
    sites.includes("mode !== 'ask' && mode !== 'block'"),
  'Windows mediaPermission statuses changed; update docs/bridge-protocol.md section 4.1');

  for (const phrase of [
    '`mediaPermission`、`audible`、`muted`',
    '`desktopMode`',
    '`zoom` 为 50–200 的整十数',
    '`documentRevision` 从 0 起',
    '`scriptCommands` 是当前文档已启用用户脚本注册的 `{ id, caption }[]`',
    '`blockedCount` 是当前文档已拦截子资源次数',
    '`pausedHost` 是当前无痕标签临时放行的顶层主机',
    'Android 每次必带、默认 0',
    'Windows 仅在 `pausePrivateSite` 设置后出现',
    '其他标签、无痕页、非 HTTPS 页面以及加载中/错误页一律 `denied`',
  ]) {
    assert.ok(bridge.includes(phrase), `docs/bridge-protocol.md must document Tab contract: ${phrase}`);
  }
  assert.ok(bridge.includes('| 仅 Windows |') && bridge.includes('| 仅 Android |'),
    'docs/bridge-protocol.md must distinguish Windows-only and Android-only Tab fields');
  assert.ok(architecture.includes('Windows 额外输出 `mediaPermission`、`audible`、`muted`') &&
    architecture.includes('Android 额外输出 `desktopMode`') &&
    architecture.includes('字段级语义与增量规则见 [bridge-protocol.md](bridge-protocol.md) 第 4.1 节'),
  'docs/architecture.md must summarize platform-specific Tab snapshot fields');
});

test('remaining bridge action payload and return contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const playback = read('desktop/playback.cjs');
  const desktopPageTools = read('desktop/page-tools.cjs');
  const selection = read('shared/selection.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidPageTools = read('android/app/src/main/java/cn/czzu/mica/PageTools.java');
  const workspace = read('android/app/src/main/java/cn/czzu/mica/TabWorkspace.java');
  const videoRoom = read('android/app/src/main/java/cn/czzu/mica/VideoRoom.java');
  const desktopLibrary = read('desktop/library.cjs');
  const androidLibrary = read('android/app/src/main/java/cn/czzu/mica/BrowserLibrary.java');
  const androidDownloads = read('android/app/src/main/java/cn/czzu/mica/MicaDownloads.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  assert.ok(desktopPageTools.includes('tab.id !== payload.tabId') &&
    desktopPageTools.includes('viewportRevision !== payload.viewportRevision') &&
    desktopPageTools.includes('(tab.documentRevision ?? 0) !== payload.documentRevision') &&
    desktopPageTools.includes('tab.url !== payload.expectedUrl') &&
    androidPageTools.includes('viewport.matches(payload,tab.id)') &&
    androidPageTools.includes('Long.toString(tab.documentRevision).equals(revision.getAsString())') &&
    androidPageTools.includes('tab.url.equals(expected.getAsString())') &&
    androidPageTools.includes('tab.url.equals(webUrl)'),
  'page action binding changed; update docs/bridge-protocol.md');

  const desktopArrange = slice(desktop, 'function arrangeTabs(', 'function reopenTab()');
  const androidArrange = slice(android, 'case "setTabPinned":', 'case "immersive":');
  assert.ok(desktopArrange.includes("if (tab.isPrivate) throw new Error('无痕页不支持固定')") &&
    desktopArrange.includes("if (typeof payload.pinned !== 'boolean') throw new Error('固定状态无效')") &&
    desktopArrange.includes('if (!!tab.pinned === payload.pinned) return null;') &&
    desktopArrange.includes('index = state.tabs.filter(item => item !== tab && item.pinned).length;') &&
    desktopArrange.includes('index = state.tabs.findIndex(item => item.id === payload.targetId);') &&
    desktopArrange.includes('if (!target || target === tab || !!target.pinned !== !!tab.pinned)') &&
    desktopArrange.includes('state.tabs.splice(index, 0, tab);') &&
    desktopArrange.includes('return null;') &&
    androidArrange.includes('if (!hasBoolean(payload,"pinned"))') &&
    androidArrange.includes('workspace.setPinned(tabById(string(payload,"id","")),payload.get("pinned").getAsBoolean());') &&
    androidArrange.includes('workspace.move(tabById(string(payload,"id","")),tabById(string(payload,"targetId","")));') &&
    androidArrange.includes('return null;') &&
    workspace.includes('if (tab.isPrivate) throw new IllegalArgumentException("无痕标签页不能固定");') &&
    workspace.includes('if (tab.pinned == pinned) return;') &&
    workspace.includes('if (tab == target || tab.pinned != target.pinned) throw new IllegalArgumentException("请在同一固定分组内移动标签页");') &&
    workspace.includes('tabs.add(boundary(),tab);'),
  'setTabPinned or moveTab contract changed; update docs/bridge-protocol.md');
  assert.ok(row('setTabPinned')?.includes('必带 `id` 与布尔 `pinned`') &&
    row('setTabPinned')?.includes('无痕拒绝') &&
    row('setTabPinned')?.includes('状态不变为 no-op，成功返回 `null`') &&
    row('setTabPinned')?.includes('固定后进入固定区、取消后回到未固定区首位') &&
    row('moveTab')?.includes('必带 `id` 与 `targetId`') &&
    row('moveTab')?.includes('目标须存在、不是自身且与源标签处于同一固定状态分组') &&
    row('moveTab')?.includes('只调整顺序、不重新加载网页，成功返回 `null`'),
  'bridge setTabPinned and moveTab rows must document grouping and null results');

  const desktopVideo = slice(playback, 'function videoAction(', 'async function sleepTab(');
  const androidVideoAction = slice(videoRoom, 'static Map<String,Object> action(', 'static Map<String,Object> parse(');
  const androidVideo = slice(android, 'private void videoControl(', 'private static final String SLEEP_GUARD');
  assert.ok(desktopVideo.includes("if (['sample','pip','fullscreen'].includes(command)) return {command};") &&
    desktopVideo.includes("if (command==='seek' && Number.isFinite(seconds) && Number.isFinite(duration) && duration>=1 && duration<=604800 && seconds>=0 && seconds<duration)") &&
    desktopVideo.includes("const gesture = ['pip','fullscreen'].includes(action.command);") &&
    desktopVideo.includes("if (gesture) throw new Error('播放器未允许此操作，请使用网页播放器按钮')") &&
    desktopVideo.includes('if (!current()) return null;') &&
    desktopVideo.includes('if (value!==true) throw new Error') &&
    desktopVideo.includes('return {position:value.position,duration:value.duration,playing:value.playing};') &&
    androidVideoAction.includes('if ("sample".equals(command))') &&
    androidVideoAction.includes('if ("seek".equals(command) && seconds>=0 && seconds<duration && duration>=1 && duration<=604800)') &&
    !androidVideoAction.includes('"pip"') &&
    !androidVideoAction.includes('"fullscreen"') &&
    androidVideo.includes('Tab tab=regularPage(payload);') &&
    androidVideo.includes('if (videoRequest!=null) { reply(request,null,null); return; }') &&
    androidVideo.includes('reply(request,current?VideoRoom.parse(raw):null,null);') &&
    androidVideo.includes('},4500);'),
  'videoControl command, gesture or result contract changed; update docs/bridge-protocol.md');
  assert.ok(row('videoControl')?.includes('Windows 支持 `sample`、`seek`、`pip`、`fullscreen`，Android 桥仅支持 `sample`/`seek`') &&
    row('videoControl')?.includes('`1≤duration≤604800`、`0≤seconds<duration`') &&
    row('videoControl')?.includes('`sample`/`seek` 返回 `{ position, duration, playing }` 或 `null`') &&
    row('videoControl')?.includes('`pip`/`fullscreen` 成功返回 `true`，不可用时拒绝') &&
    row('videoControl')?.includes('Android `videoControl` 4.5 s 未回包按 `null` 处理'),
  'bridge videoControl row must document platform commands, bounds, results and timeout');

  const desktopSearch = slice(desktop, "if (action === 'searchSelection') {", "if (action === 'readArticle')");
  const androidSearch = slice(android, 'private void searchSelection(', 'private void savePage');
  assert.ok(selection.includes('const MAX_SELECTION = 200;') &&
    selection.includes("raw.replace(CONTROL, ' ').replace(/\\s+/g, ' ').trim().slice(0, MAX_SELECTION).trim()") &&
    desktopSearch.includes('const query = selectionQuery(typeof raw === \'string\' ? raw : \'\');') &&
    desktopSearch.includes('const url = selectionSearchUrl(query, state.settings.searchEngine, state.settings.searchTemplate);') &&
    desktopSearch.includes('recordSearchQueries(query, false);') &&
    desktopSearch.includes('const id = await newTab(undefined, false);') &&
    desktopSearch.includes('return id;') &&
    androidSearch.includes('Tab tab = regularPage(payload);') &&
    androidSearch.includes('if (selectionRequest != null) throw new IllegalStateException("正在读取选中文字");') &&
    androidSearch.includes('String query = SafeHttp.selectionQuery(selected);') &&
    androidSearch.includes('if (query.isEmpty()) { reply(request, null, "请先在网页中选中文字"); return; }') &&
    androidSearch.includes('Tab next = newTab(false);') &&
    androidSearch.includes('reply(request, true, null);') &&
    androidSearch.includes('}, 4000);'),
  'searchSelection cleaning, tab creation or result contract changed; update docs/bridge-protocol.md');
  assert.ok(row('searchSelection')?.includes('需当前普通网页绑定') &&
    row('searchSelection')?.includes('清洗控制字符并压缩空白后最多 200 字符') &&
    row('searchSelection')?.includes('空选区或无痕页拒绝') &&
    row('searchSelection')?.includes('Windows 返回新标签 ID，Android 返回 `true`') &&
    row('searchSelection')?.includes('Android 读取超过 4 s 或已有读取请求时拒绝/超时'),
  'bridge searchSelection row must document binding, cleaning, results and Android concurrency');

  const desktopSleep = slice(playback, 'async function sleepTab(', 'module.exports=');
  const desktopSleepDispatch = slice(desktop, "case 'sleepTab': {", "case 'videoControl':");
  const androidSleep = slice(android, 'private void sleepTab(', 'private void scheduleAutoSleep');
  assert.ok(desktopSleep.includes('active().id===payload.tabId') &&
    desktopSleep.includes('!active().isPrivate') &&
    desktopSleep.includes('active()!==tab') &&
    desktopSleep.includes('!tab.isPrivate && !tab.pinned && !tab.loading && !tab.error && !tab.restored') &&
    desktopSleep.includes('tab.documentRevision===payload.documentRevision') &&
    desktopSleep.includes('tab.url===payload.expectedUrl') &&
    desktopSleep.includes('tab.url===wc.getURL()') &&
    desktopSleep.includes('!wc.isLoadingMainFrame() && !wc.isDevToolsOpened() && !wc.isCurrentlyAudible()') &&
    playback.includes('input:not([type="hidden"])') &&
    playback.includes('pictureInPictureElement') &&
    playback.includes('fullscreenElement') &&
    playback.includes('video,audio') &&
    desktopSleepDispatch.includes('await sleepTab(tab,payload') &&
    desktopSleepDispatch.includes('saveSessionState(); emitSnapshot(); return true;') &&
    androidSleep.includes('!foreground || current == null || current.isPrivate || viewportState.protectedWindow || hasPrivateTabs()') &&
    androidSleep.includes('!viewportState.matches(payload, activeId)') &&
    androidSleep.includes('if (tab == current || tab.isPrivate || tab.pinned || HOME.equals(tab.url) || tab.view == null || tab.popup != null') &&
    androidSleep.includes('tab.documentRevision != (long) document') &&
    androidSleep.includes('tab.url.equals(expected)') &&
    androidSleep.includes('SLEEP_GUARD') &&
    androidSleep.includes('reply(request, false, null);') &&
    androidSleep.includes('reply(request, true, null);') &&
    androidSleep.includes('}, 4000);'),
  'sleepTab eligibility, binding or platform result contract changed; update docs/bridge-protocol.md');
  assert.ok(row('sleepTab')?.includes('需 `id`（待休眠后台标签）及当前页绑定') &&
    row('sleepTab')?.includes('仅普通、非固定、非起始页、已加载') &&
    row('sleepTab')?.includes('无输入控件（`type="hidden"` 除外）/可编辑区域/iframe/object/embed') &&
    row('sleepTab')?.includes('无全屏或画中画、音视频均暂停或结束且未发声') &&
    row('sleepTab')?.includes('Windows 成功返回 `true`，不满足直接拒绝') &&
    row('sleepTab')?.includes('Android 初始不满足拒绝，异步检查期间变化返回 `false`，成功返回 `true`') &&
    row('sleepTab')?.includes('4 s 超时或处理失败返回错误'),
  'bridge sleepTab row must document eligibility, binding and platform result semantics');

  const desktopWindow = slice(desktop, 'case "window":', 'default:');
  const androidWindow = slice(android, 'case "window":', 'default: throw new IllegalArgumentException("不支持的原生操作")');
  assert.ok(desktopWindow.includes('if (payload.command === "minimize") mainWindow.minimize();') &&
    desktopWindow.includes('else if (payload.command === "maximize")') &&
    desktopWindow.includes('? mainWindow.unmaximize()') &&
    desktopWindow.includes(': mainWindow.maximize();') &&
    desktopWindow.includes('else if (payload.command === "close") mainWindow.close();') &&
    desktopWindow.includes('else throw new Error("窗口操作无效");') &&
    desktopWindow.includes('return null;') &&
    androidWindow.includes('case "window": return null;'),
  'window action command or return contract changed; update docs/bridge-protocol.md');
  assert.ok(row('window')?.includes('Windows 必带 `command` 为 `minimize`/`maximize`/`close`') &&
    row('window')?.includes('`maximize` 在已最大化时还原') &&
    row('window')?.includes('无效命令拒绝、成功返回 `null`') &&
    row('window')?.includes('Android 无自绘窗口按钮，作为兼容 no-op 忽略命令并返回 `null`'),
  'bridge window row must document command validation and Android no-op');

  const desktopImport = slice(desktop, 'case "importBookmarks":', 'case "removeBookmarks":');
  const androidImport = slice(android, 'case "importBookmarks": {', 'case "removeHistory":');
  const desktopMerge = slice(desktopLibrary, 'function merge(items, records)', 'function selectedByUrls');
  const androidMerge = slice(androidLibrary, 'static List<Map<String,Object>> merge(', 'static List<Map<String,Object>> removeByUrls');
  assert.ok(desktopLibrary.includes('const MAX_BOOKMARKS = 2000;') &&
    desktopMerge.includes('if (!Array.isArray(records) || !records.length)') && desktopMerge.includes('if (items.length + records.length > MAX_BOOKMARKS)') &&
    desktopLibrary.includes('url.length > 8192') &&
    desktopLibrary.includes('if (/^https?:\\/\\/[^/?#]*@/i.test(url))') &&
    desktopLibrary.includes('appassets\\.androidplatform\\.net') &&
    desktopMerge.includes('if (seen.has(url)) throw') &&
    desktopMerge.includes('time < 1 || time > 8640000000000000') &&
    desktopLibrary.includes('text(title,160,true)') &&
    desktopLibrary.includes('text(folder,40)') &&
    desktopImport.includes('library.checkRevision(payload.revision, state.bookmarkRevision);') &&
    desktopImport.includes('library.merge(state.bookmarks, payload.records)') &&
    desktopImport.includes('return null;') &&
    androidLibrary.includes('static final int MAX_BOOKMARKS = 2000;') &&
    androidMerge.includes('rows.getAsJsonArray().size() == 0)') && androidMerge.includes('current.size() + rows.getAsJsonArray().size() > MAX_BOOKMARKS') &&
    androidMerge.includes('text(row,"url",8192,true)') &&
    androidMerge.includes('if (!seen.add(parsed.toString())) throw') &&
    androidMerge.includes('time <= 0 || time > 8640000000000000L') &&
    androidMerge.includes('text(row,"title",160,true)') &&
    androidMerge.includes('text(row,"folder",40,false)') &&
    androidImport.includes('BrowserLibrary.checkRevision(payload,bookmarkRevision);') &&
    androidImport.includes('BrowserLibrary.merge(bookmarks,payload.get("records"))') &&
    androidImport.includes('return null;'),
  'importBookmarks revision, field or duplicate validation changed; update docs/bridge-protocol.md');
  assert.ok(row('importBookmarks')?.includes('界面预览先解析导入文件') &&
    row('importBookmarks')?.includes('原生合并校验') &&
    row('importBookmarks')?.includes('`revision` 与非空 `records`') &&
    row('importBookmarks')?.includes('原始合计不超过 2000') &&
    row('importBookmarks')?.includes('标题 1–160、文件夹 ≤40') &&
    row('importBookmarks')?.includes('原生拒绝重复记录或超限') &&
    row('importBookmarks')?.includes('成功返回 `null`'),
  'bridge importBookmarks row must document native validation and null result');

  const desktopHistory = slice(desktop, 'case "removeHistory":', 'case "removeSearchQuery":');
  const androidHistory = slice(android, 'case "removeHistory":', 'case "removeSearchQuery":');
  assert.ok(desktop.includes('if (clear) closedTabs = [];') &&
    desktopHistory.includes('library.checkRevision(payload.revision, state.historyRevision);') &&
    desktopHistory.includes('replaceHistory(action === "clearHistory" ? [] : library.removeRows(state.history, payload.indices), action === "clearHistory");') &&
    desktopHistory.includes('return null;') &&
    androidHistory.includes('BrowserLibrary.checkRevision(payload,historyRevision);') &&
    androidHistory.includes('boolean all = action.equals("clearHistory");') &&
    androidHistory.includes('if (all) workspace.clear();') &&
    androidHistory.includes('return null;'),
  'clearHistory revision or closed-stack cleanup changed; update docs/bridge-protocol.md');
  assert.ok(row('clearHistory')?.includes('必带 `revision`') &&
    row('clearHistory')?.includes('清空访问历史并清空恢复关闭栈，成功返回 `null`'),
  'bridge clearHistory row must document revision, cleanup and null result');

  const desktopOpen = slice(desktop, 'case "openDownload": {', 'case "importProfile": {');
  const androidOpenDownload = slice(android, 'private void openDownload(', 'private void openOfficialRelease');
  const androidOpenFolder = slice(android, 'case "openFolder": {', 'case "openRelease":');
  const androidCompleted = slice(androidDownloads, 'synchronized File completed(String id)', 'private final DownloadGate');
  assert.ok(desktopOpen.includes('item.status !== "completed" || !fs.existsSync(item.path)') &&
    desktopOpen.includes('const error = await shell.openPath(item.path);') &&
    desktopOpen.includes('if (error) throw new Error("无法打开下载文件");') &&
    desktopOpen.includes('await shell.openPath(app.getPath("downloads"));') &&
    desktopOpen.includes('return null;') &&
    androidCompleted.includes('if (!"completed".equals(item.status) || !finished(item).isFile())') &&
    androidOpenDownload.includes('File file = downloads.completed(id);') &&
    androidOpenDownload.includes('FileProvider.getUriForFile') &&
    androidOpenDownload.includes('Intent.createChooser(intent,"打开已下载文件")') &&
    androidOpenDownload.includes('toast("没有能打开该文件的应用");') &&
    androidOpenFolder.includes('content://com.android.externalstorage.documents/root/primary') &&
    androidOpenFolder.includes('catch (ActivityNotFoundException e) { toast(') &&
    androidOpenFolder.includes('return null;'),
  'openDownload or openFolder platform behavior changed; update docs/bridge-protocol.md');
  assert.ok(row('openDownload')?.includes('必带 `id`，仅允许已完成且存在的任务文件') &&
    row('openDownload')?.includes('Windows 调用系统打开，文件不存在或打开失败抛错') &&
    row('openDownload')?.includes('Android 通过 `FileProvider` 调起系统选择器，无可用应用时 toast') &&
    row('openDownload')?.includes('成功均返回 `null`') &&
    row('openFolder')?.includes('Windows 打开系统下载目录；Android 打开系统外部存储根目录') &&
    row('openFolder')?.includes('Android 无可用文件管理器时 toast 并返回 `null`'),
  'bridge openDownload and openFolder rows must document platform destinations and null results');
});

test('tab and navigation bridge action contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const core = read('shared/core.cjs');
  const history = read('shared/history.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidHttp = read('android/app/src/main/java/cn/czzu/mica/SafeHttp.java');
  const androidLibrary = read('android/app/src/main/java/cn/czzu/mica/BrowserLibrary.java');
  const androidPageTools = read('android/app/src/main/java/cn/czzu/mica/PageTools.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  const desktopNewTabDispatch = slice(desktop, 'case "newTab":', 'case "moveTab":');
  const desktopNewTab = slice(desktop, 'async function newTab(', 'function switchTab(');
  const androidNewTabDispatch = slice(android, 'case "newTab":', 'case "closePrivateTabs":');
  const androidNewTab = slice(android, 'private Tab newTab(', 'private String reopenTab(');
  assert.ok(desktopNewTabDispatch.includes('if (Object.hasOwn(payload, "isPrivate") && typeof payload.isPrivate !== "boolean")') &&
    desktopNewTabDispatch.includes('return newTab(undefined, payload.isPrivate ?? !!activeTab()?.isPrivate);') &&
    desktopNewTab.includes('state.tabs.length >= MAX_SESSION_TABS') &&
    desktopNewTab.includes('return tab.id;') &&
    androidNewTabDispatch.includes('if (payload.has("isPrivate") && !hasBoolean(payload,"isPrivate"))') &&
    androidNewTabDispatch.includes('return newTab(payload.has("isPrivate") ? payload.get("isPrivate").getAsBoolean() : active().isPrivate).id;') &&
    androidNewTab.includes('tabs.size() >= SessionState.TAB_LIMIT') &&
    androidNewTab.includes('if (webDebuggingEnabled || pendingDebugging != null) throw') &&
    androidNewTab.includes('tabs.add(tab); switchTab(tab.id); return tab;'),
  'newTab payload, capacity, private-debug guard or returned id changed; update docs/bridge-protocol.md');
  assert.ok(row('newTab')?.includes('仅识别 `isPrivate`') &&
    row('newTab')?.includes('若提供必须为布尔值') &&
    row('newTab')?.includes('忽略 `url`、`background`') &&
    row('newTab')?.includes('普通与无痕合计最多 40 个，成功返回新标签 ID') &&
    row('newTab')?.includes('Android 在 WebView 调试已开启或待确认时拒绝新建无痕标签'),
  'bridge newTab row must document payload validation, capacity, debug guard and returned id');

  const desktopSwitchDispatch = slice(desktop, 'case "switchTab": {', 'case "closeTab":');
  const androidSwitchDispatch = slice(android, 'case "switchTab": {', 'case "closeTab":');
  const desktopSwitch = slice(desktop, 'function switchTab(', 'function arrangeTabs(');
  const androidSwitch = slice(android, 'private void switchTab(', 'private void retirePrivateSession');
  assert.ok(desktopSwitchDispatch.includes('if (Object.hasOwn(payload,\'expectedUrl\'))') &&
    desktopSwitchDispatch.includes('if (!target || target.isPrivate || activeTab()?.isPrivate || payload.expectedUrl !== target.url)') &&
    desktopSwitchDispatch.includes('return switchTab(String(payload.id || ""));') &&
    desktopSwitch.includes('if (!tab) throw new Error("标签页不存在");') &&
    desktopSwitch.includes('return null;') &&
    androidSwitchDispatch.includes('if (payload.has("expectedUrl"))') &&
    androidSwitchDispatch.includes('if (active().isPrivate || tab.isPrivate || !tab.url.equals(string(payload,"expectedUrl","")))') &&
    androidSwitchDispatch.includes('switchTab(targetId); return null;') &&
    androidSwitch.includes('Tab tab = tabById(id);'),
  'switchTab id validation, expectedUrl guard or null result changed; update docs/bridge-protocol.md');
  assert.ok(row('switchTab')?.includes('必带 `id`，不存在则拒绝') &&
    row('switchTab')?.includes('带 `expectedUrl` 时当前与目标标签都必须为普通页且目标网址完全匹配') &&
    row('switchTab')?.includes('成功返回 `null`'),
  'bridge switchTab row must document id validation, expectedUrl guard and null result');

  const desktopCloseDispatch = slice(desktop, 'case "closeTab":', 'case "closeTabs":');
  const desktopClose = slice(desktop, 'function closeTab(', 'let autoSleepBusy');
  const androidCloseDispatch = slice(android, 'case "closeTab":', 'case "closeTabs":');
  const androidClose = slice(android, 'private void closeTab(', 'private void closePrivateTabs');
  assert.ok(desktopCloseDispatch.includes('return closeTab(String(payload.id || ""));') &&
    desktopClose.includes('if (i < 0) return null;') &&
    desktopClose.includes('closedTabs.push({ url: entry.url') &&
    desktopClose.includes('if (!state.tabs.length)') &&
    desktopClose.includes('const previous = ended && state.tabs.find(t => t.id === lastNormalId);') &&
    desktopClose.includes('return null;') &&
    androidCloseDispatch.includes('closeTab(string(payload,"id","")); return null;') &&
    androidClose.includes('Tab tab = tabById(id);') &&
    androidClose.includes('workspace.remember(tab,index);') &&
    androidClose.includes('if (tabs.isEmpty()) newTab(false);') &&
    androidClose.includes('switchTab((ended ? lastNormalOr(adjacent) : adjacent).id);'),
  'closeTab id handling, reopen stack or fallback selection changed; update docs/bridge-protocol.md');
  assert.ok(row('closeTab')?.includes('必带 `id`') &&
    row('closeTab')?.includes('关闭普通网页会进入恢复关闭栈') &&
    row('closeTab')?.includes('最后一个标签关闭后自动补普通起始页') &&
    row('closeTab')?.includes('关闭活动无痕末页时优先回到上次普通标签') &&
    row('closeTab')?.includes('Windows 对未知 `id` 为 no-op，Android 拒绝，成功返回 `null`'),
  'bridge closeTab row must document unknown-id differences, reopen stack and null result');

  const desktopCloseTabs = slice(desktop, 'case "closeTabs": {', 'case "copyTabLink":');
  const androidCloseTabs = slice(android, 'case "closeTabs": {', 'case "copyTabLink":');
  assert.ok(desktopCloseTabs.includes('if (activeTab()?.isPrivate) throw') &&
    desktopCloseTabs.includes('const target = mode === "sleeping" ? null : state.tabs.find') &&
    desktopCloseTabs.includes('if (mode !== "sleeping" && !target) throw') &&
    desktopCloseTabs.includes('return ids.length;') &&
    androidCloseTabs.includes('if (active().isPrivate) throw') &&
    androidCloseTabs.includes('Tab target = mode.equals("sleeping") ? null : tabById') &&
    androidCloseTabs.includes('return ids.size();'),
  'closeTabs target validation or count changed; update docs/bridge-protocol.md');
  assert.ok(row('closeTabs')?.includes('`mode` 为 `others`/`right` 时必须带目标 `id`，`sleeping` 不需要') &&
    row('closeTabs')?.includes('按 `mode`（其余普通页/目标右侧普通页/已休眠普通页）批量关闭') &&
    row('closeTabs')?.includes('活动页或目标为无痕时拒绝，返回实际关闭数量'),
  'bridge closeTabs row must document target id, mode scope and closed count');

  const desktopClosePrivate = slice(desktop, 'case "closePrivateTabs":', 'case "viewport":');
  const androidClosePrivate = slice(android, 'case "closePrivateTabs":', 'case "setAdBlock":');
  const androidClosePrivateFunction = slice(android, 'private void closePrivateTabs(', 'private void viewport(');
  assert.ok(desktopClosePrivate.includes('return closeTab(null, true);') &&
    desktopClose.includes('if (i < 0) return null;') &&
    desktopClose.includes('retirePrivateGroup();') &&
    desktopClose.includes('const previous = ended && state.tabs.find(t => t.id === lastNormalId);') &&
    androidClosePrivate.includes('closePrivateTabs(); return null;') &&
    androidClosePrivateFunction.includes('if (!hasPrivateTabs()) return;') &&
    androidClosePrivateFunction.includes('retirePrivateSession();') &&
    androidClosePrivateFunction.includes('switchTab(lastNormalOr(tabs.get(0)).id);'),
  'closePrivateTabs no-op, cleanup or fallback changed; update docs/bridge-protocol.md');
  assert.ok(row('closePrivateTabs')?.includes('没有无痕标签时为 no-op') &&
    row('closePrivateTabs')?.includes('触发无痕会话清理') &&
    row('closePrivateTabs')?.includes('关闭活动末页后回到上次普通标签（没有普通页则补起始页）') &&
    row('closePrivateTabs')?.includes('成功返回 `null`'),
  'bridge closePrivateTabs row must document no-op, cleanup, fallback and null result');

  const desktopCopyTab = slice(desktop, 'case "copyTabLink": {', 'case "setTabMuted":');
  const androidCopyTab = slice(android, 'case "copyTabLink": {', 'case "reopenTab":');
  assert.ok(desktopCopyTab.includes('const tab = state.tabs.find(t => t.id === String(payload.id || ""));') &&
    desktopCopyTab.includes('if (!tab) throw new Error("标签页不存在");') &&
    desktopCopyTab.includes('if (tab.isPrivate) throw new Error("无痕页不支持复制链接");') &&
    desktopCopyTab.includes('clipboard.writeText(tab.url);') &&
    desktopCopyTab.includes('return null;') &&
    androidCopyTab.includes('Tab tab = tabById(string(payload,"id",""));') &&
    androidCopyTab.includes('if (tab.isPrivate) throw new IllegalStateException("无痕页不支持复制链接");') &&
    androidCopyTab.includes('clipboard.setPrimaryClip(ClipData.newPlainText("Mica 标签链接", tab.url));') &&
    androidCopyTab.includes('toast("已复制标签链接");') &&
    androidCopyTab.includes('return null;'),
  'copyTabLink id, private rejection, clipboard or null result changed; update docs/bridge-protocol.md');
  assert.ok(row('copyTabLink')?.includes('必带 `id`') &&
    row('copyTabLink')?.includes('指定标签不存在或无痕时拒绝') &&
    row('copyTabLink')?.includes('把标签保存的 URL 原样写入系统剪贴板（Android 另 toast）') &&
    row('copyTabLink')?.includes('成功返回 `null`'),
  'bridge copyTabLink row must document payload, private guard, clipboard and null result');

  const desktopNavigate = slice(desktop, 'async function navigateTab(', 'function requestNewTab');
  const desktopNavigateDispatch = slice(desktop, 'case "navigate":', 'case "back":');
  const androidNavigate = slice(android, 'private void navigate(Tab tab, String input)', 'private void loadExisting(');
  const androidNavigateDispatch = slice(android, 'case "navigate":', 'case "back":');
  assert.ok(core.includes('function normalizeUrl(input, searchEngine = "bing", searchTemplateValue = "")') &&
    core.includes('if (!value || value.length > 8192)') &&
    core.includes('"@bing": "bing"') &&
    core.includes('"@ddg": "duckduckgo"') &&
    core.includes('"@duckduckgo": "duckduckgo"') &&
    core.includes('"@google": "google"') &&
    core.includes('!["https:", "http:"].includes(url.protocol)') &&
    core.includes('url.username ||') &&
    core.includes('url.password') &&
    history.includes('if (typeof input !== \'string\' || isAddressInput(input)) return \'\';') &&
    desktopNavigate.includes('const url = normalizeUrl(') &&
    desktopNavigate.includes('recordSearchQueries(input, tab.isPrivate);') &&
    desktopNavigate.includes('pageFind.stop(tab);') &&
    desktopNavigate.includes('if (url === "mica://newtab")') &&
    desktopNavigate.includes('if (!tab.view) attachView(tab);') &&
    desktopNavigate.includes('return;') &&
    !desktopNavigate.includes('return url;') &&
    !desktopNavigate.includes('return tab;') &&
    desktopNavigateDispatch.includes('return navigateTab(activeTab(), String(payload.input || ""));') &&
    androidHttp.includes('if (value.isEmpty() || value.length() > 8192)') &&
    androidHttp.includes('if (!isAddressInput(value)) value = searchUrl(value, engine, template);') &&
    androidNavigate.includes('String url = SafeHttp.normalize(') &&
    androidNavigate.includes('if (!url.equals(tab.url)) recordSearchQuery(input, tab.isPrivate);') &&
    androidNavigate.includes('leavePage(tab); clearFind(tab);') &&
    androidNavigate.includes('if (HOME.equals(url))') &&
    androidNavigate.includes('else { tab.title = cleanTitle(null, url); tab.loaded = false; loadExisting(tab); }') &&
    androidLibrary.includes('if (input == null || SafeHttp.isAddressInput(input)) return "";') &&
    androidNavigateDispatch.includes('navigate(active(),string(payload,"input","")); return null;'),
  'navigate normalization, search history or result contract changed; update docs/bridge-protocol.md');
  assert.ok(row('navigate')?.includes('必带非空 `input`（trim 后 ≤8192）') &&
    row('navigate')?.includes('裸主机补 `https://`') &&
    row('navigate')?.includes('支持 `@bing`/`@ddg`/`@duckduckgo`/`@google` 临时前缀') &&
    row('navigate')?.includes('仅接受 HTTP(S) 或 `mica://newtab`') &&
    row('navigate')?.includes('普通页只记录实际搜索词、不记录网址') &&
    row('navigate')?.includes('Windows 成功无业务返回值（`undefined`），Android 返回 `null`'),
  'bridge navigate row must document normalization, search recording and platform result values');

  const desktopNavigation = slice(desktop, 'function navigation(', 'function coreExecutable');
  const desktopHistoryDispatch = slice(desktop, 'case "back":', 'case "bookmark":');
  const androidHistoryStep = slice(android, 'private void historyStep(', 'private void pageEvent(');
  const androidHistoryDispatch = slice(android, 'case "back":', 'case "bookmark":');
  assert.ok(desktopNavigation.includes('if (command === "back" && tab.view?.webContents.navigationHistory.canGoBack())') &&
    desktopNavigation.includes('navigationHistory.goBack();') &&
    desktopNavigation.includes('command === "forward" &&') &&
    desktopNavigation.includes('navigationHistory.canGoForward()') &&
    desktopNavigation.includes('navigationHistory.goForward();') &&
    desktopNavigation.includes('return null;') &&
    desktopHistoryDispatch.includes('if (action === "reload" && payload.stop === true)') &&
    androidHistoryStep.includes('if (tab.view != null && tab.view.canGoBackOrForward(step))') &&
    androidHistoryStep.includes('leavePage(tab); clearFind(tab); tab.error = ""; tab.view.goBackOrForward(step);') &&
    androidHistoryDispatch.includes('if (immersive) setImmersive(active(),false); else historyStep(active(),PageMotion.BACK);') &&
    androidHistoryDispatch.includes('case "forward": historyStep(active(),PageMotion.FORWARD); return null;'),
  'back or forward boundary and return behavior changed; update docs/bridge-protocol.md');
  assert.ok(row('back')?.includes('无参数') &&
    row('back')?.includes('已到历史起点或页面未加载时为 no-op') &&
    row('back')?.includes('Android 处于浏览器栏隐藏状态时只退出隐藏状态，本次不执行历史后退') &&
    row('back')?.includes('成功返回 `null`') &&
    row('forward')?.includes('无参数') &&
    row('forward')?.includes('已到历史终点或页面未加载时为 no-op') &&
    row('forward')?.includes('成功返回 `null`'),
  'bridge back and forward rows must document no-op boundaries and null results');

  const desktopReload = slice(desktop, 'case "reload":', 'case "bookmark":');
  const androidReload = slice(android, 'case "reload":', 'case "bookmark":');
  assert.ok(desktopReload.includes('payload.stop === true') &&
    desktopReload.includes('tab?.loading && tab.id === payload.tabId && tab.url !== "mica://newtab"') &&
    desktopReload.includes('!Object.hasOwn(payload, "expectedUrl") || payload.expectedUrl === tab.url') &&
    desktopReload.includes('tab.view?.webContents.stop();') &&
    desktopReload.includes('return navigation(action);') &&
    desktopNavigation.includes('else if (command === "reload") tab.view?.webContents.reload();') &&
    androidReload.includes('hasBoolean(payload,"stop") && payload.get("stop").getAsBoolean()') &&
    androidReload.includes('tab != null && tab.loading && tab.id.equals(string(payload,"tabId",""))') &&
    androidReload.includes('!payload.has("expectedUrl") || tab.url.equals(string(payload,"expectedUrl",""))') &&
    androidReload.includes('if (tab.view != null) tab.view.stopLoading();') &&
    androidReload.includes('tab.loading = false; changed(); positionPages();') &&
    !androidReload.includes('&& tab.view != null)') &&
    androidReload.includes('if (!HOME.equals(active().url)) { if (active().view == null) navigate(active(),active().url); else reload(active()); } return null;'),
  'reload stop binding or platform lazy-tab behavior changed; update docs/bridge-protocol.md');
  assert.ok(row('reload')?.includes('起始页为 no-op') &&
    row('reload')?.includes('Windows 对未加载的恢复标签为 no-op，Android 会重新加载其 URL') &&
    row('reload')?.includes('`stop: true` 时仅当 `tabId` 为当前活动页、正在加载且可选 `expectedUrl` 匹配') &&
    row('reload')?.includes('Android 也可取消等待启动路由的首次加载') &&
    row('reload')?.includes('迟到或不匹配为 no-op，始终返回 `null`'),
  'bridge reload row must document stop binding and platform lazy-tab behavior');

  const androidDesktopMode = slice(android, 'case "setDesktopMode": {', 'case "copyLink":');
  const androidDesktopModeHelper = slice(android, 'private static void applyDesktopMode(', 'private void sendLink(');
  assert.ok(androidDesktopMode.includes('Tab tab = currentPage(payload);') &&
    androidDesktopMode.includes('if (!hasBoolean(payload,"enabled"))') &&
    androidDesktopMode.includes('if (enabled != tab.desktopMode) { clearFind(tab); applyDesktopMode(tab,enabled); reload(tab); }') &&
    androidDesktopMode.includes('return null;') &&
    androidDesktopModeHelper.includes('options.setUseWideViewPort(enabled || tab.mobileWide);') &&
    androidDesktopModeHelper.includes('options.setLoadWithOverviewMode(enabled || tab.mobileOverview);') &&
    androidDesktopModeHelper.includes('options.setUserAgentString(enabled ? PageTools.desktopAgent(tab.mobileAgent) : tab.mobileAgent);') &&
    androidDesktopModeHelper.includes('tab.desktopMode = enabled;'),
  'setDesktopMode binding, no-op or reload behavior changed; update docs/bridge-protocol.md');
  assert.ok(row('setDesktopMode')?.includes('Android 专用') &&
    row('setDesktopMode')?.includes('需当前页完整绑定与布尔 `enabled`，状态相同为 no-op') &&
    row('setDesktopMode')?.includes('清除查找、切换桌面 UA/视口设置并重载，返回 `null`'),
  'bridge setDesktopMode row must document enabled validation, no-op and reload');

  const desktopMute = slice(desktop, 'case "setTabMuted":', 'case "navigate":');
  assert.ok(desktopMute.includes('const tab = state.tabs.find(t => t.id === String(payload.id || ""));') &&
    desktopMute.includes('if (!tab || typeof payload.muted !== "boolean") throw new Error("标签页不存在");') &&
    desktopMute.includes('if (tab.isPrivate) throw new Error("无痕页不支持静音控制");') &&
    desktopMute.includes('const wc = tab.view?.webContents;') &&
    desktopMute.includes('if (!wc) throw new Error("标签页尚未加载");') &&
    desktopMute.includes('wc.setAudioMuted(payload.muted);') &&
    desktopMute.includes('emitSnapshot();') &&
    desktopMute.includes('return null;'),
  'setTabMuted payload, loaded-view guard or result changed; update docs/bridge-protocol.md');
  assert.ok(row('setTabMuted')?.includes('Windows 专用') &&
    row('setTabMuted')?.includes('必带 `id` 与布尔 `muted`') &&
    row('setTabMuted')?.includes('标签须存在、为普通页且已有 WebView（未加载或恢复页拒绝）') &&
    row('setTabMuted')?.includes('设置静音并推送快照，返回 `null`'),
  'bridge setTabMuted row must document id, boolean, loaded-view guard and null result');

  const desktopLink = slice(desktop, 'case "copyLink": {', 'case "switchTab": {');
  const androidLink = slice(android, 'case "copyLink":', 'case "navigate":');
  const androidSendLink = slice(android, 'private void sendLink(', 'private static void clearFind(');
  const androidShareable = slice(androidPageTools, 'static String shareableLink(', 'static boolean wallpaperHome');
  assert.ok(desktopLink.includes('const wc = currentPage(tab, viewportRevision, payload);') &&
    desktopLink.includes('if (tab.isPrivate) throw new Error(\'无痕页不支持分享\');') &&
    desktopLink.includes('clipboard.writeText(wc.getURL());') &&
    desktopLink.includes('return null;') &&
    androidLink.includes('case "copyLink":') &&
    androidLink.includes('case "shareLink": sendLink(currentPage(payload),action.equals("shareLink")); return null;') &&
    androidShareable.includes('if (tab.isPrivate) throw new IllegalStateException("请在普通网页复制或分享链接");') &&
    androidShareable.includes('return tab.url;') &&
    androidSendLink.includes('new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,url)') &&
    androidSendLink.includes('Intent.createChooser(intent,"分享链接")') &&
    androidSendLink.includes('clipboard.setPrimaryClip(ClipData.newPlainText("链接",url));') &&
    androidSendLink.includes('share ? "无法打开系统分享面板" : "无法复制链接"'),
  'copyLink or shareLink binding, private guard or system action changed; update docs/bridge-protocol.md');
  assert.ok(row('copyLink')?.includes('需当前普通网页完整绑定且无痕页拒绝') &&
    row('copyLink')?.includes('把当前 URL 写入系统剪贴板') &&
    row('copyLink')?.includes('Android 剪贴板不可用时拒绝') &&
    row('copyLink')?.includes('成功返回 `null`') &&
    row('shareLink')?.includes('Android 专用') &&
    row('shareLink')?.includes('需当前普通网页完整绑定且无痕页拒绝') &&
    row('shareLink')?.includes('通过系统 `ACTION_SEND` 选择器分享完整 URL') &&
    row('shareLink')?.includes('面板不可用时拒绝，成功返回 `null`'),
  'bridge copyLink and shareLink rows must document binding, private guards and null results');
});

test('developer mode and user script bridge action contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const shared = read('shared/userscripts.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidScripts = read('android/app/src/main/java/cn/czzu/mica/UserScripts.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  const sharedParse = slice(shared, 'function parseUserScript(', 'function requireUrl(');
  const androidParse = slice(androidScripts, 'static Parsed parse(String source)', 'private static String requireUrl(');
  assert.ok(sharedParse.includes('Buffer.byteLength(source, "utf8") > MAX_USER_SCRIPT_BYTES') &&
    sharedParse.includes('bytes > MAX_USER_SCRIPT_METADATA_BYTES') &&
    sharedParse.includes('trimmed !== "// ==UserScript=="') &&
    sharedParse.includes('trimmed === "// ==/UserScript=="') &&
    sharedParse.includes('metadata.name.length > 120') &&
    sharedParse.includes('metadata.version.length > 64') &&
    sharedParse.includes('(metadata.description || "").length > 500') &&
    sharedParse.includes('(metadata.namespace || "").length > 200') &&
    sharedParse.includes('!RUN_AT.includes(value)') &&
    sharedParse.includes('grantNone && grants.length') &&
    sharedParse.includes('Object.hasOwn(metadata, "noframes") && metadata.noframes !== ""') &&
    androidParse.includes('metadataBytes > METADATA_LIMIT') &&
    androidParse.includes('START.equals(line)') &&
    androidParse.includes('END.equals(line)') &&
    androidParse.includes('case "name": maximum = 120;') &&
    androidParse.includes('case "version": maximum = 64;') &&
    androidParse.includes('case "description": maximum = 500;') &&
    androidParse.includes('case "namespace": maximum = 200;') &&
    androidParse.includes('!RUN_AT.contains(value)') &&
    androidParse.includes('grantNone && !grants.isEmpty()') &&
    androidParse.includes('case "noframes": maximum = 0;'),
  'user script metadata validation changed; update docs/bridge-protocol.md');
  assert.ok(row('previewUserScript')?.includes('元数据块在前 16 KiB 内以 `// ==/UserScript==` 结束') &&
    row('previewUserScript')?.includes('`@name` 非空 ≤120 字符') &&
    row('previewUserScript')?.includes('1–64 条 `@match`') &&
    row('previewUserScript')?.includes('默认 `1.0`') &&
    row('previewUserScript')?.includes('`@grant` 为 `none` 或') &&
    row('previewUserScript')?.includes('`@description` ≤500') &&
    row('previewUserScript')?.includes('`@namespace` ≤200') &&
    row('previewUserScript')?.includes('`@run-at` 为 `document-start`/`document-end`（默认）/`document-idle`') &&
    row('previewUserScript')?.includes('`@noframes` 无值') &&
    row('previewUserScript')?.includes('`@require` ≤6 条不重复公网 HTTPS') &&
    row('previewUserScript')?.includes('`@match` 与 `@exclude-match` 各 ≤64 条、每条 ≤512 字符') &&
    row('previewUserScript')?.includes('`@grant` 子集') &&
    row('previewUserScript')?.includes('{ name, version, description, matches, excludeMatches, grants, requires, runAt }'),
  'bridge previewUserScript row must document metadata validation and returned fields');

  const desktopInstall = slice(desktop, 'async function installUserScript(', 'async function injectUserScripts(');
  const desktopRequire = slice(desktop, 'async function fetchUserScriptRequire(', 'async function fetchUserScriptRequires(');
  const androidConfirm = slice(android, 'private void confirmUserScriptInstall(', 'private static boolean hasBoolean(');
  assert.ok(desktopInstall.includes('userScripts.length >= MAX_USER_SCRIPTS') &&
    desktopInstall.includes('userScriptInstallBusy') &&
    desktopInstall.includes('buttons: ["取消", "安装（默认关闭）"]') &&
    desktopInstall.includes('if (response !== 1) return null;') &&
    desktopInstall.includes('enabled: false') &&
    desktopInstall.includes('return userScriptSummary(script);') &&
    desktopRequire.includes('setTimeout(() => controller.abort(), 20000)') &&
    desktopRequire.includes('finalUrl.protocol !== "https:"') &&
    desktopRequire.includes('type.startsWith("text/html")') &&
    androidConfirm.includes('userScripts.checkInstall()') &&
    androidConfirm.includes('setPositiveButton("安装（默认禁用）"') &&
    androidConfirm.includes('reply(requestId,null,null)') &&
    androidConfirm.includes('userScripts.install(parsed, fetched)') &&
    androidScripts.includes('Script script = new Script(UUID.randomUUID().toString(),false,fresh,checked);'),
  'installUserScript confirmation, require download or summary contract changed; update docs/bridge-protocol.md');
  assert.ok(row('installUserScript')?.includes('取消返回 `null`') &&
    row('installUserScript')?.includes('脚本数 <50') &&
    row('installUserScript')?.includes('单条超时 20 s') &&
    row('installUserScript')?.includes('最终重定向仍为 HTTPS') &&
    row('installUserScript')?.includes('返回脚本摘要 `{ id, enabled: false, ...metadata }`') &&
    row('installUserScript')?.includes('默认禁用'),
  'bridge installUserScript row must document confirmation, require fetches, limits and summary');

  const desktopDispatchScripts = slice(desktop, 'case "setUserScriptEnabled": {', 'case "openDevTools":');
  const androidDispatchScripts = slice(android, 'case "previewUserScript":', 'case "openDevTools":');
  assert.ok(desktopDispatchScripts.includes('if (typeof payload.enabled !== "boolean")') &&
    desktopDispatchScripts.includes('if (!payload.enabled) forgetUserScriptRuntime(script.id);') &&
    desktopDispatchScripts.includes('emitSnapshot();') &&
    desktopDispatchScripts.includes('if (userScriptValues.delete(script.id))') &&
    desktopDispatchScripts.includes('forgetUserScriptRuntime(script.id);') &&
    desktopDispatchScripts.includes('const match = /^([0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}):(c[0-9]{1,3})$/.exec(String(payload.commandId || ""));') &&
    desktopDispatchScripts.includes('const wc = currentPage(tab, viewportRevision, payload);') &&
    desktopDispatchScripts.includes('if (tab.isPrivate) throw new Error("无痕浏览不提供此项操作");') &&
    desktopDispatchScripts.includes('return result === true;') &&
    androidDispatchScripts.includes('if (!hasBoolean(payload,"enabled"))') &&
    androidDispatchScripts.includes('userScripts.setEnabled(string(payload,"id",""),payload.get("enabled").getAsBoolean()); scriptsChanged(); return null;') &&
    androidDispatchScripts.includes('userScripts.remove(string(payload,"id","")); scriptsChanged(); return null;') &&
    android.includes('main.postDelayed(() -> { if (!done[0]) { done[0] = true; reply(request,false,null); } }, 3000);') &&
    android.includes('Matcher matcher = Pattern.compile("^([0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}):(c[0-9]{1,3})$")') &&
    androidScripts.includes('if (values.remove(id) != null && !valuesFailed)'),
  'setUserScriptEnabled, removeUserScript or runUserScriptCommand contract changed; update docs/bridge-protocol.md');
  assert.ok(row('setUserScriptEnabled')?.includes('必带已安装脚本的 `id` 与布尔 `enabled`') &&
    row('setUserScriptEnabled')?.includes('推送快照并 toast 提示刷新网页，成功返回 `null`') &&
    row('setUserScriptEnabled')?.includes('关闭时清除该脚本的页面运行时 nonce') &&
    row('removeUserScript')?.includes('清除它的 `GM_*` 本机存储数据') &&
    row('removeUserScript')?.includes('清理页面运行时 nonce、推送快照并 toast 提示刷新网页，成功返回 `null`') &&
    row('runUserScriptCommand')?.includes('`tabId`/`viewportRevision`/`documentRevision`/`expectedUrl`') &&
    row('runUserScriptCommand')?.includes('`c1`–`c199`') &&
    row('runUserScriptCommand')?.includes('Android 3 秒未返回按 `false` 处理'),
  'bridge enable, remove and command rows must document payload, cleanup, binding and timeout');
});

test('credential, privacy and site permission bridge contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const desktopSites = read('desktop/sites.cjs');
  const sharedAdBlock = read('shared/adblock.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidAdBlock = read('android/app/src/main/java/cn/czzu/mica/AdBlock.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  const desktopCredentialPage = slice(desktop, "if (action === 'credentialHint') {", "if (action === 'savePage') {");
  const androidFormRunner = slice(android, 'private void credentialHintAsync(', 'private static String cleanTitle(');
  assert.ok(desktopCredentialPage.includes('const row = state.credentials.find(item => item.id === payload.id);') &&
    desktopCredentialPage.includes('if (!row || state.credentialsLocked) throw new Error') &&
    desktop.includes('executeJavaScriptInIsolatedWorld(618,') &&
    desktopCredentialPage.includes("runCredentialForm(tab, wc, isCurrent, 'hint', true)") &&
    desktopCredentialPage.includes("hint?.kind === 'register' || hint?.kind === 'login' ? hint.kind : null") &&
    desktopCredentialPage.includes("runCredentialForm(tab, wc, isCurrent, 'fill', payload.focused === true, row)") &&
    desktopCredentialPage.includes("runCredentialForm(tab, wc, isCurrent, 'capture', payload.focused === true)") &&
    androidFormRunner.includes('formCall(tab,"hint",true,null)') &&
    androidFormRunner.includes('kind.equals("login") || kind.equals("register") ? kind : null') &&
    androidFormRunner.includes('main.postDelayed(() -> {') &&
    androidFormRunner.includes('}, 15000);') &&
    androidFormRunner.includes('if (credentialRequest != null) throw new IllegalStateException') &&
    androidFormRunner.includes('formCall(tab,"fill",focusedCredential(payload),cred)') &&
    androidFormRunner.includes('formCall(tab,"capture",focusedCredential(payload),null)'),
  'credential hint, form injection or concurrency changed; update docs/bridge-protocol.md');
  assert.ok(row('credentialHint')?.includes('不读取字段内容') &&
    row('credentialHint')?.includes('返回 `"login"`、`"register"` 或 `null`') &&
    row('fillCredential')?.includes('并发请求均拒绝') &&
    row('fillCredential')?.includes('15 秒超时') &&
    row('fillCredential')?.includes('来源必须一致（协议、主机、端口）') &&
    row('captureCredential')?.includes('超长拒绝，不截断'),
  'bridge credential form rows must document hint privacy, origin, concurrency and limits');

  const desktopCredentialDispatch = slice(desktop, 'case "saveCredential": {', 'case "exportBackup": {');
  const androidCredentialDispatch = slice(android, 'case "saveCredential": {', 'case "cancelBackup":');
  assert.ok(desktopCredentialDispatch.includes('library.checkRevision(payload.revision, state.credentialRevision)') &&
    desktopCredentialDispatch.includes('return { id };') &&
    desktopCredentialDispatch.includes('return null;') &&
    desktopCredentialDispatch.includes('return { label: row.label };') &&
    androidCredentialDispatch.includes('BrowserLibrary.checkRevision(payload,credentialRevision)') &&
    androidCredentialDispatch.includes('Map.of("id",savedId)') &&
    androidCredentialDispatch.includes('Map.of("label",String.valueOf(row.get("label")))') &&
    androidCredentialDispatch.includes('credentialsLocked'),
  'credential save, remove or copy contract changed; update docs/bridge-protocol.md');
  assert.ok(row('saveCredential')?.includes('必带 `revision` 与 `credential` 对象') &&
    row('saveCredential')?.includes('返回 `{ id }`') &&
    row('removeCredential')?.includes('成功返回 `null`') &&
    row('copyCredential')?.includes('无痕、密码库锁定或记录不存在时拒绝') &&
    row('copyCredential')?.includes('返回 `{ label }`'),
  'bridge credential CRUD rows must document revision guards and return shapes');

  assert.ok(sharedAdBlock.includes('const MAX_RULES = 256;') &&
    sharedAdBlock.includes("typeof value?.enabled !== 'boolean'") &&
    sharedAdBlock.includes('return {') &&
    androidAdBlock.includes('input.getAsJsonArray().size() > 256') &&
    androidAdBlock.includes('return Map.of("enabled",enabled,"custom",custom,"allow",allow,"builtIn",builtIn.size());') &&
    desktop.includes('atomicJson(dataPath("adblock.json"), next.settings);') &&
    android.includes('preferences.edit().putString("adBlock",SafeHttp.JSON.toJson(next.snapshot())).apply();'),
  'ad block config validation or persistence changed; update docs/bridge-protocol.md');
  assert.ok(row('setAdBlock')?.includes('每组最多 256 条纯 ASCII 域名') &&
    row('setAdBlock')?.includes('返回含 `enabled`/`custom`/`allow`/`builtIn` 的配置对象') &&
    row('pausePrivateSite')?.includes('当前活动无痕标签主机完全一致') &&
    row('pausePrivateSite')?.includes('成功推送快照并返回 `null`'),
  'bridge ad block rows must document domain validation, config result and private-site pause');

  assert.ok(desktopSites.includes("if (mode !== 'ask' && mode !== 'block')") &&
    desktopSites.includes("return this.#modes.get(origin) ?? 'ask';") &&
    desktopSites.includes("storages: ['localstorage', 'indexdb', 'filesystem', 'serviceworkers', 'cachestorage']") &&
    desktopSites.includes("if (result?.response !== 1) return false;") &&
    desktopSites.includes('return true;') &&
    android.includes('main.postDelayed(expire,60000);') &&
    android.includes('reply(request,false,null);') &&
    android.includes('() -> reply(request,true,null)'),
  'site media or clear-site-data contract changed; update docs/bridge-protocol.md');
  assert.ok(row('setSiteMedia')?.includes('`mode` 仅允许 `ask`') &&
    row('setSiteMedia')?.includes('不终止既有采集') &&
    row('clearSiteData')?.includes('确认框 60 秒有效期') &&
    row('clearSiteData')?.includes('清理成功返回 `true`') &&
    row('clearSiteData')?.includes('取消或过期返回 `false`'),
  'bridge privacy rows must document media modes, confirmation and boolean results');
});

test('backup token and file selection bridge contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const desktopBackup = read('desktop/backup.cjs');
  const sharedBackup = require('../shared/backup.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidStore = read('android/app/src/main/java/cn/czzu/mica/BackupStore.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  assert.equal(sharedBackup.MAX_BACKUP_BYTES, 8 * 1024 * 1024, 'backup container limit changed');
  assert.equal(sharedBackup.MAX_PLAIN_BYTES, 6 * 1024 * 1024, 'plain backup payload limit changed');
  const desktopExport = slice(desktop, 'case "exportBackup": {', 'case "pickBackupFile": {');
  const androidExport = slice(android, 'private void exportBackupAsync(', 'private void pickBackupFileAsync(');
  assert.ok(desktopExport.includes("if (encrypted && state.credentialsLocked) throw new NativeActionError('VAULT_LOCKED'") &&
    desktopExport.includes('credentials: state.credentialsLocked ? [] : state.credentials') &&
    desktopExport.includes('backupFormat.checkPassphrase(payload.passphrase)') &&
    desktopExport.includes('await buildBackupInWorker(input, payload.categories, encrypted, passphrase)') &&
    desktopExport.includes('return { ...file, encrypted, counts };') &&
    desktopBackup.includes("flag: 'wx', mode: 0o600") &&
    androidExport.includes('if (encrypted && credentialsLocked) throw new IllegalStateException') &&
    androidExport.includes('pickerRevision = bookmarkRevision') &&
    androidExport.includes('pickerStarted = android.os.SystemClock.elapsedRealtime()'),
  'exportBackup lock, categories, worker or picker binding changed; update docs/bridge-protocol.md');
  assert.ok(row('exportBackup')?.includes('密码库锁定时加密导出拒绝，但普通备份不含密码本且 payload ≤6 MiB，此时可导出') &&
    row('exportBackup')?.includes('以 `wx`/`0o600` 独占写入 `.json`') &&
    row('exportBackup')?.includes('绑定当前普通标签与收藏修订号') &&
    row('exportBackup')?.includes('`counts.startSettings` 计整组（0 或 1）'),
  'bridge exportBackup row must document locked-vault, exclusive write and picker binding');

  const desktopPick = slice(desktop, 'case "pickBackupFile": {', 'case "previewBackup": {');
  const desktopPreview = slice(desktop, 'case "previewBackup": {', 'case "applyBackup": {');
  const androidComplete = slice(android, 'private void previewBackupAsync(', 'private void failPlanned(');
  assert.ok(desktopBackup.includes('PENDING_MS = 5 * 60 * 1000') &&
    desktopBackup.includes('pending = { raw, token, expires: Date.now() + PENDING_MS };') &&
    desktopBackup.includes('if (!pending || !token || token !== pending.token || Date.now() > pending.expires)') &&
    desktopPick.includes('return { token, encrypted: true, needsPassphrase: true };') &&
    desktopPick.includes('return { token, encrypted: false, needsPassphrase: false, exported: preview.exported,') &&
    desktopPreview.includes('backupIO.take(payload.token, false)') &&
    desktopPreview.includes('return { token: payload.token, encrypted: preview.encrypted, exported: preview.exported,') &&
    androidStore.includes('PENDING_MS = 5 * 60 * 1000L') &&
    androidStore.includes('String take(String expected, boolean consume, long now)') &&
    androidStore.includes('if (consume) clear();') &&
    android.includes('backupSelection.defer(() -> {') &&
    android.includes('backupSelection.resume(foreground && !destroyed);') &&
    androidComplete.includes('backupSelection.take(token,false,System.currentTimeMillis())') &&
    androidComplete.includes('backupSelection.take(token,true,System.currentTimeMillis())') &&
    android.includes('backupSelection.resume(true);'),
  'backup token stash, preview or Android picker resume changed; update docs/bridge-protocol.md');
  assert.ok(row('pickBackupFile')?.includes('加密头返回 `{ token, encrypted: true, needsPassphrase: true }`') &&
    row('pickBackupFile')?.includes('在 `onResume` 恢复前台后只消费一次') &&
    row('previewBackup')?.includes('不消费 token，可在 5 分钟内重复预览') &&
    row('previewBackup')?.includes('返回 `{ token, encrypted, exported, version, counts, diff }`'),
  'bridge pickBackupFile and previewBackup rows must document token shapes and consumption');
});

test('download and page save bridge contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const desktopPageSave = read('desktop/page-save.cjs');
  const desktopComfort = read('desktop/comfort.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidPageSave = read('android/app/src/main/java/cn/czzu/mica/PageSave.java');
  const androidPageTools = read('android/app/src/main/java/cn/czzu/mica/PageTools.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  assert.ok(desktopPageSave.includes('width>0 && width<=8192 && height>0 && height<=30000 && width*height<=24000000') &&
    desktopPageSave.includes('MAX_BYTES = 64*1024*1024') &&
    desktopPageSave.includes('setTimeout(()=>reject(new Error(\'截图超时，请重试\')),20000)') &&
    desktopPageSave.includes("fs.open(tmp,'wx',0o600)") &&
    desktopPageSave.includes('await fs.rename(tmp,choice.filePath)') &&
    desktopPageSave.includes("data.toString('ascii',0,5)!=='%PDF-'") &&
    androidPageSave.includes('width>0 && width<=8192 && height>0 && height<=30000 && (long)width*height<=12000000') &&
    androidPageSave.includes('(long)width*height*4+16777216L<=available') &&
    androidPageSave.includes('270000L') &&
    androidPageSave.includes('"pdf".equals(format)') &&
    desktop.includes("if (payload.viewport !== true) throw new Error('截图模式无效');") &&
    desktop.includes('clipboard.writeImage(nativeImage.createFromBuffer(data));'),
  'savePage or copyScreenshot bounds, atomic write or PDF handling changed; update docs/bridge-protocol.md');
  assert.ok(row('savePage')?.includes('Android 桥请求超时 300 s、选择结果 270 s 过期，Windows 截图采集超时 20 s') &&
    row('savePage')?.includes('≤2400 万像素、输出 ≤64 MiB') &&
    row('savePage')?.includes('`wx`/`0o600` 写入后原子改名') &&
    row('savePage')?.includes('≤1200 万像素并检查 Bitmap 内存') &&
    row('savePage')?.includes('`pdf` 只拉起系统打印并立即返回 `true`') &&
    row('copyScreenshot')?.includes('`viewport: true`') &&
    row('copyScreenshot')?.includes('成功返回 `true`'),
  'bridge savePage and copyScreenshot rows must document platform limits, timeouts and results');

  assert.ok(desktopComfort.includes('const imageLimit = 12 * 1024 * 1024;') &&
    desktopComfort.includes('w <= 16384 && h <= 16384 && w*h <= 32000000') &&
    desktopComfort.includes('for (const limit of [1600,1200,900,640])') &&
    desktopComfort.includes('result.length <= 700000') &&
    android.includes('PickerRevision = tab.documentRevision') === false &&
    android.includes('pickerRevision = tab.documentRevision; pickerStarted = android.os.SystemClock.elapsedRealtime();') &&
    android.includes('android.os.SystemClock.elapsedRealtime() - started >= 300000L') &&
    android.includes('PageImages.wallpaper(input)'),
  'pickWallpaper decoding, resize or picker binding changed; update docs/bridge-protocol.md');
  assert.ok(row('pickWallpaper')?.includes('绑定当前普通首页 `tabId`/`documentRevision`') &&
    row('pickWallpaper')?.includes('按 1600/1200/900/640 逐级缩放重编码') &&
    row('pickWallpaper')?.includes('Android 选择器 300 s 过期且界面桥请求同为 300 s'),
  'bridge pickWallpaper row must document home binding, resize steps and picker timeout');

  assert.ok(desktopComfort.includes('paragraphs.length > 800') &&
    desktopComfort.includes('paragraphs.reduce((n,s) => n + s.length, 0) > 100000') &&
    android.includes('main.postDelayed(() -> {') &&
    android.includes('},15000);') &&
    androidPageTools.includes('raw.length() > 620000') &&
    androidPageTools.includes('title.length() > 240'),
  'readArticle or translatePage validation changed; update docs/bridge-protocol.md');
  assert.ok(row('readArticle')?.includes('Android 原始提取结果另限 620000 字符并设 15 s 超时') &&
    row('readArticle')?.includes('返回 `{ title, paragraphs, truncated }` 或 `null`') &&
    row('translatePage')?.includes('每段／选区 ≤1200 字符') &&
    row('translatePage')?.includes('`zh-CN`/`zh-TW`/`en`/`ja`'),
  'bridge readArticle and translatePage rows must document bounds, timeout and result shape');
});

test('proxy, settings and update bridge contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidProxy = read('android/app/src/main/java/cn/czzu/mica/MicaProxy.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  const desktopImport = slice(desktop, 'case "importProfile": {', 'case "removeProfile": {');
  const androidImport = slice(android, 'case "importProfile": {', 'case "removeProfile": {');
  assert.ok(desktopImport.includes('state.profiles.length >= 80') &&
    desktopImport.includes('.slice(0, 60)') &&
    desktopImport.includes('maxBytes: 2 * 1024 * 1024') &&
    desktopImport.includes('nodes.length > 3000') &&
    desktopImport.includes('return { id: profile.id, count: nodes.length, excludedUnsafeTls };') &&
    androidImport.includes('profiles.size() >= 50') &&
    androidImport.includes('SafeHttp.PROFILE_LIMIT') &&
    androidImport.includes('MicaProxy.parseImport(') &&
    androidProxy.includes('result.put("count", nodes.size()); result.put("excludedUnsafeTls", excludedUnsafeTls);'),
  'importProfile limits, naming or summary changed; update docs/bridge-protocol.md');
  assert.ok(row('importProfile')?.includes('≤60 字符，缺省「我的订阅」') &&
    row('importProfile')?.includes('订阅上限 Windows 80 份、Android 50 份') &&
    row('importProfile')?.includes('Windows 返回 `{ id, count, excludedUnsafeTls }`') &&
    row('importProfile')?.includes('返回含 `id`/`name`/`updated`/`count`/`excludedUnsafeTls`/`nodes` 的订阅摘要'),
  'bridge importProfile row must document limits and platform return shapes');

  const desktopRemove = slice(desktop, 'case "removeProfile": {', 'case "connectProxy": {');
  const desktopConnect = slice(desktop, 'case "connectProxy": {', 'case "disconnectProxy": {');
  const desktopDisconnect = slice(desktop, 'case "disconnectProxy": {', 'case "selectNode": {');
  const androidProxyDispatch = slice(android, 'case "removeProfile": {', 'case "checkUpdate":');
  assert.ok(desktopRemove.includes('if (state.proxy.profileId === p.id) await stopCore();') &&
    desktopRemove.includes('await fsp.rm(dataPath("profiles", `${p.id}.json`), { force: true });') &&
    desktopConnect.includes('await startCore(p, p.selected);') &&
    desktopDisconnect.includes('await stopCore();') &&
    desktopDisconnect.includes('await applyDnsSetting(state.settings.dns);') &&
    desktopDisconnect.includes('state.settings.dns = ""; dnsResolver = null; saveBrowserState();') &&
    androidProxyDispatch.includes('string(payload,"id",string(payload,"profileId",""))') &&
    androidProxyDispatch.includes('string(payload,"node",profile.selected)') &&
    androidProxyDispatch.includes('if (proxy.enabled()) proxy.connect(profile,name,generation); else profile.selected = name;'),
  'proxy profile lifecycle or DNS-only fallback changed; update docs/bridge-protocol.md');
  assert.ok(row('removeProfile')?.includes('Android 兼容 `profileId`') &&
    row('connectProxy')?.includes('双端可用可选 `node`') &&
    row('disconnectProxy')?.includes('DNS-only 本机解析内核（Windows 失败时清除已保存 DNS）') &&
    row('selectNode')?.includes('Android 可用 `profileId`/`id` 与 `node`/`name`'),
  'bridge proxy rows must document payload aliases, selected node and DNS-only fallback');

  const desktopCheckUpdate = slice(desktop, 'async function getUpdate() {', 'function runBackupWorker(');
  const androidCheckUpdate = slice(android, 'private Map<String,Object> checkUpdate()', 'private static String updateMessage(');
  const desktopOpenRelease = slice(desktop, 'case "openRelease": {', 'case "openExternal": {');
  const androidOpenRelease = slice(android, 'private void openOfficialRelease(', 'private void confirmExternal(');
  assert.ok(desktopCheckUpdate.includes('signal: AbortSignal.timeout(15000)') &&
    desktopCheckUpdate.includes('const bytes = await readBodyLimited(response, 1024 * 1024);') &&
    desktopCheckUpdate.includes('if (response.status === 404)') &&
    androidCheckUpdate.includes('SafeHttp.fetchPublic(UPDATE_API,1024 * 1024,"application/vnd.github+json")') &&
    androidCheckUpdate.includes('return updateFailure(error,BuildConfig.DEBUG);') &&
    desktopOpenRelease.includes('url.startsWith("https://github.com/smcloudcat/mica/releases/")') &&
    desktopOpenRelease.includes('await shell.openExternal(url);') &&
    androidOpenRelease.includes('url.equals(RELEASE_PAGE) || url.equals(RELEASE_PAGE + "/") || url.startsWith(RELEASE_PAGE + "/tag/")') &&
    androidOpenRelease.includes('confirmExternal(url);'),
  'checkUpdate or openRelease network/validation changed; update docs/bridge-protocol.md');
  assert.ok(row('checkUpdate')?.includes('响应体上限 1 MiB、Windows 请求超时 15 s') &&
    row('checkUpdate')?.includes('404 返回 `available: false` 与官方发布页、不报错') &&
    row('openRelease')?.includes('Android 缺省打开发布首页，仅允许首页或 `releases/tag/...` 且先弹窗确认') &&
    row('openRelease')?.includes('成功均返回 `null`'),
  'bridge update rows must document size, timeout, 404 and release URL rules');
});

test('bookmarks, history and search query bridge contracts match source and docs', () => {
  const bridge = read('docs/bridge-protocol.md');
  const desktop = read('desktop/main.cjs');
  const desktopLibrary = read('desktop/library.cjs');
  const android = read('android/app/src/main/java/cn/czzu/mica/MainActivity.java');
  const androidLibrary = read('android/app/src/main/java/cn/czzu/mica/BrowserLibrary.java');
  const row = (action) => bridge.split(/\r?\n/).find((line) => line.startsWith(`| \`${action}\` |`));

  const desktopAddBookmark = slice(desktop, 'async function addBookmark(', 'async function downloadFromPage(');
  const androidBookmark = slice(android, 'case "bookmark": {', 'case "editBookmark":');
  assert.ok(desktopAddBookmark.includes('if (tab?.isPrivate) throw new Error') &&
    desktopAddBookmark.includes('if (state.bookmarks.length >= 2000)') &&
    desktopAddBookmark.includes('replaceBookmarks([{ title, url, time: Date.now() }, ...state.bookmarks]);') &&
    desktopAddBookmark.includes('return false;') &&
    androidBookmark.includes('if (next.size() >= BrowserLibrary.MAX_BOOKMARKS) throw new IllegalStateException') &&
    androidBookmark.includes('next.add(0, BrowserLibrary.record(') && androidBookmark.includes('replaceBookmarks(next)') &&
    androidBookmark.includes('return !removed;'),
  'bookmark toggle, capacity or insertion order changed; update docs/bridge-protocol.md');
  assert.ok(row('bookmark')?.includes('可选 `url`（缺省当前页）、Windows 可选 `title` ≤160') &&
    row('bookmark')?.includes('新增插入列表首位，已有网址再次调用即取消'),
  'bridge bookmark row must document payload, capacity and toggle semantics');

  const desktopBatchBookmarks = slice(desktop, 'case "removeBookmarks":', 'case "pickBookmarkFile":');
  const androidBatchBookmarks = slice(android, 'case "removeBookmarks": {', 'case "editBookmark":');
  assert.ok(desktopBatchBookmarks.includes('library.checkRevision(payload.revision, state.bookmarkRevision)') &&
    desktopBatchBookmarks.includes('library.removeByUrls(state.bookmarks, urls)') &&
    desktopBatchBookmarks.includes('library.moveByUrls(state.bookmarks, urls, payload.folder)') &&
    desktopBatchBookmarks.includes('return next.length;') &&
    desktopLibrary.includes("if (wanted.size !== urls.length) throw new NativeActionError('INVALID_INPUT'") &&
    desktopLibrary.includes("if (found.length !== wanted.size) throw new NativeActionError('STALE_DOCUMENT'") &&
    androidBatchBookmarks.includes('BrowserLibrary.removeByUrls(bookmarks,payload.get("urls"))') &&
    androidBatchBookmarks.includes('return next.size();') &&
    androidLibrary.includes('if (!wanted.isEmpty()) throw ActionErrors.invalid(ActionErrors.Code.STALE_DOCUMENT'),
  'batch bookmark validation or count result changed; update docs/bridge-protocol.md');
  assert.ok(row('removeBookmarks')?.includes('必带 `revision` 与 `urls`（非空、不重复、每条 ≤8192、均须存在，单次 ≤2000）') &&
    row('removeBookmarks')?.includes('返回删除后的收藏总数') &&
    row('moveBookmarks')?.includes('双端支持') && androidBatchBookmarks.includes('BrowserLibrary.moveByUrls(') &&
    row('moveBookmarks')?.includes('返回移动后的收藏总数'),
  'bridge batch bookmark rows must document validation and returned counts');

  assert.ok(desktopLibrary.includes('const FILE_LIMIT = 2 * 1024 * 1024;') &&
    desktopLibrary.includes("format: 'mica-bookmarks-v1'") &&
    desktopLibrary.includes("fs.writeFile(choice.filePath, bytes, { flag: 'wx', mode: 0o600 })") &&
    desktopLibrary.includes('return items.length;') &&
    androidLibrary.includes('byte[] bytes = SafeHttp.JSON.toJson(Map.of("format","mica-bookmarks-v1","bookmarks",items))') &&
    android.includes('reply(request,export.size(),null);'),
  'bookmark file export format, bounds or exclusive write changed; update docs/bridge-protocol.md');
  assert.ok(row('exportBookmarks')?.includes('`format: "mica-bookmarks-v1"`') &&
    row('exportBookmarks')?.includes('`wx`/`0o600` 独占写入并要求 `.json` 后缀'),
  'bridge exportBookmarks row must document format and exclusive write');

  const desktopHistory = slice(desktop, 'case "removeHistory":', 'case "saveCredential": {');
  const androidHistory = slice(android, 'case "removeHistory":', 'case "removeSearchQuery":');
  assert.ok(desktopHistory.includes("library.checkRevision(payload.revision, state.historyRevision)") &&
    desktopHistory.includes('replaceHistory(action === "clearHistory" ? [] : library.removeRows(state.history, payload.indices), action === "clearHistory")') &&
    desktopHistory.includes("library.checkRevision(payload.revision, state.searchQueryRevision)") &&
    androidHistory.includes('BrowserLibrary.checkRevision(payload,historyRevision)') &&
    androidHistory.includes('if (all) workspace.clear();') &&
    androidHistory.includes('workspace.forget(') &&
    android.includes('BrowserLibrary.checkRevision(payload,searchQueryRevision)') &&
    androidLibrary.includes('if (selection.size() == 0 || selection.size() > current.size())') &&
    androidLibrary.includes('if (n < 0 || n >= current.size() || !remove.add((int)n))'),
  'history or search query index validation and closed-tab cleanup changed; update docs/bridge-protocol.md');
  assert.ok(row('removeHistory')?.includes('索引指向原生快照原序号，不是筛选后的行号') &&
    row('clearHistory')?.includes('清空访问历史并清空恢复关闭栈') &&
    row('removeSearchQuery')?.includes('按原生快照原序号删除单条搜索词记录') &&
    row('removeSearchQueries')?.includes('一次校验、一次递增修订号'),
  'bridge history and search rows must document native indices, revision and closed-tab cleanup');
});
