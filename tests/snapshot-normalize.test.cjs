const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require('typescript');

// Extract `initial` and `normalizeSnapshot` verbatim from src/App.tsx so tests exercise the real code.
function loadNormalize() {
  const file = path.join(__dirname, '../src/App.tsx');
  const source = fs.readFileSync(file, 'utf8');
  const sf = ts.createSourceFile(file, source, ts.ScriptTarget.ES2022, true, ts.ScriptKind.TSX);
  let initialText = '';
  let fnText = '';
  sf.forEachChild((node) => {
    if (ts.isVariableStatement(node) && node.declarationList.declarations.some((d) => ts.isIdentifier(d.name) && d.name.text === 'initial')) {
      initialText = node.getText(sf);
    }
    if (ts.isFunctionDeclaration(node) && node.name && node.name.text === 'normalizeSnapshot') {
      fnText = node.getText(sf);
    }
  });
  assert.ok(initialText && fnText, 'initial snapshot and normalizeSnapshot found in src/App.tsx');
  const combined = initialText + '\n' + fnText + '\nmodule.exports = { initial, normalizeSnapshot };\n';
  const js = ts.transpileModule(combined, {
    fileName: 'extracted.ts',
    compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
  }).outputText;
  const context = vm.createContext({
    module: { exports: {} },
    window: { MicaAndroid: true },
  });
  vm.runInContext(`const isPreview = false; const previewPlatform = 'android';\n${js}`, context, { filename: 'extracted.js' });
  return context.module.exports;
}

function baseSnap(overrides = {}) {
  const { initial } = loadNormalize();
  return { ...initial, tabs: [{ id: 't1' }], activeId: 't1', ...overrides };
}

test('cold-start full snapshot with native revision 0 replaces initial empty placeholder arrays', () => {
  const { initial, normalizeSnapshot } = loadNormalize();
  const bm = [{ url: 'https://a.example/', title: 'A', time: 1 }, { url: 'https://b.example/', title: 'B', time: 2 }];
  const hist = [{ url: 'https://h.example/', title: 'H', time: 3 }];
  const queries = [{ text: 'mica', time: 4 }];
  // Android cold start: MainActivity in-memory revisions start at 0 while SharedPreferences already has data.
  // First snapshot received via invoke('snapshot') with React useState(initial) as previous.
  const next = normalizeSnapshot(baseSnap({
    bookmarkRevision: 0, historyRevision: 0, searchQueryRevision: 0,
    bookmarks: bm, history: hist, searchQueries: queries,
  }), initial);
  assert.equal(next.bookmarks.length, 2, 'initial empty placeholder must not overwrite full bookmarks array');
  assert.equal(next.history.length, 1, 'initial empty placeholder must not overwrite full history array');
  assert.equal(next.searchQueries.length, 1, 'initial empty placeholder must not overwrite full searchQueries array');
});

test('cold-start checklist fixture distinguishes an empty library from six existing records', () => {
  const { parseBackup, mergeBackup } = require('../shared/backup.cjs');
  const raw = fs.readFileSync(path.join(__dirname, 'fixtures/cold-start-library.json'), 'utf8');
  const { data, counts } = parseBackup(raw);
  const expected = { bookmarks: 2, history: 3, searchQueries: 1 };
  assert.deepEqual(counts, { ...expected, credentials: 0, scripts: 0, settings: 0, startSettings: 0 });
  const categories = Object.keys(expected);
  const seeded = mergeBackup({}, data, categories);
  assert.deepEqual(seeded.added, expected);

  const { initial, normalizeSnapshot } = loadNormalize();
  const cold = normalizeSnapshot({ ...initial, ...seeded.next,
    bookmarkRevision: 0, historyRevision: 0, searchQueryRevision: 0,
  }, initial);
  for (const key of categories) assert.deepEqual(cold[key], data[key]);
  const preview = mergeBackup(cold, data, categories);
  assert.deepEqual(preview.added, { bookmarks: 0, history: 0, searchQueries: 0 });
  assert.deepEqual(preview.duplicates, expected);
});

test('subsequent delta push omitting arrays reuses real previous array references across tab updates', () => {
  const { initial, normalizeSnapshot } = loadNormalize();
  const bm = [{ url: 'https://a.example/', title: 'A', time: 1 }, { url: 'https://b.example/', title: 'B', time: 2 }];
  const hist = [{ url: 'https://h.example/', title: 'H', time: 3 }];
  const queries = [{ text: 'mica', time: 4 }];
  const first = normalizeSnapshot(baseSnap({
    bookmarkRevision: 0, historyRevision: 0, searchQueryRevision: 0,
    bookmarks: bm, history: hist, searchQueries: queries,
  }), initial);

  // Delta push while revisions unchanged (e.g. tab loading state changes, arrays omitted by native).
  const deltaRaw = { ...baseSnap({ bookmarkRevision: 0, historyRevision: 0, searchQueryRevision: 0, activeId: 't3' }) };
  delete deltaRaw.bookmarks; delete deltaRaw.history; delete deltaRaw.searchQueries;
  const second = normalizeSnapshot(deltaRaw, first);
  assert.strictEqual(second.bookmarks, first.bookmarks, 'omitted bookmarks must reuse exact previous array reference');
  assert.strictEqual(second.history, first.history, 'omitted history must reuse exact previous array reference');
  assert.strictEqual(second.searchQueries, first.searchQueries, 'omitted searchQueries must reuse exact previous array reference');
  assert.equal(second.bookmarks.length, 2);

  // Incremented revision with explicit array replaces reference and contents.
  const changed = normalizeSnapshot(baseSnap({
    bookmarkRevision: 1, historyRevision: 0, searchQueryRevision: 0,
    bookmarks: [...bm, { url: 'https://c.example/', title: 'C', time: 5 }], history: hist, searchQueries: queries,
  }), second);
  assert.equal(changed.bookmarks.length, 3);
  assert.notStrictEqual(changed.bookmarks, second.bookmarks);
  assert.strictEqual(changed.history, second.history, 'unchanged history array still reuses reference when explicit copy arrives');
});

test('abnormal omitted array with mismatched revision falls back to empty rather than throwing', () => {
  const { initial, normalizeSnapshot } = loadNormalize();
  const first = normalizeSnapshot(baseSnap({ bookmarkRevision: 5, bookmarks: [{ url: 'https://a.example/', title: 'A', time: 1 }] }), initial);
  assert.equal(first.bookmarks.length, 1);
  const raw = baseSnap({ bookmarkRevision: 6 });
  delete raw.bookmarks;
  const next = normalizeSnapshot(raw, first);
  assert.equal(next.bookmarks.length, 0, 'omitted array with changed revision falls back safely');
});

test('credential revision zero is not an empty placeholder and deltas preserve references except on lock or change', () => {
  const { initial, normalizeSnapshot } = loadNormalize();
  const credentials = [{ id: 'one', label: 'Example', url: 'https://example.com/', host: 'example.com', username: 'alice', note: '', updated: 1 }];
  const first = normalizeSnapshot(baseSnap({ credentialRevision: 0, credentials }), initial);
  assert.equal(first.credentials, credentials);
  const delta = baseSnap({ credentialRevision: 0 }); delete delta.credentials;
  assert.equal(normalizeSnapshot(delta, first).credentials, credentials);
  const changed = normalizeSnapshot({ ...delta, credentialRevision: 1, credentials: [...credentials] }, first);
  assert.notEqual(changed.credentials, credentials);
  const locked = normalizeSnapshot({ ...delta, credentialsLocked: true }, first);
  assert.equal(locked.credentials.length, 0);
  assert.equal(normalizeSnapshot(delta, locked).credentials.length, 0, 'unlock without full array cannot resurrect locked summaries');
});
