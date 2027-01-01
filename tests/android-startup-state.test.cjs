const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const read = name => fs.readFileSync(path.resolve(__dirname, '../android/app/src/main/java/cn/czzu/mica', name), 'utf8');
const activity = read('MainActivity.java'), state = read('LocalState.java');
const between = (text, start, end) => text.slice(text.indexOf(start), text.indexOf(end, text.indexOf(start) + start.length));

test('Android parallel startup publishes complete detached state before any native chrome or page exists', () => {
  const create = between(activity, '@Override public void onCreate', '@Override protected void onNewIntent');
  const start = create.indexOf('LocalState.start(preferences)'), publish = create.indexOf('applyLocalState(LocalState.await(initialState))');
  assert.ok(start > 0 && publish > start);
  for (const code of ['WebView.setWebContentsDebuggingEnabled(false)', 'privateSession.initialize()', 'AdBlock.defaults(rules)', 'loadSettings()'])
    assert.ok(create.indexOf(code) > start && create.indexOf(code) < publish, code);
  for (const code of ['new MicaProxy(', 'new WebView(', 'restoreTabs()', 'openBrowserIntent(getIntent())', 'ui.loadUrl(UI_URL)'])
    assert.ok(create.indexOf(code) > publish, code);
  assert.match(create, /finally\s*\{ initialState\.cancel\(true\); \}/);
  assert.match(state, /new Thread\(task, "mica-startup-read"\)\.start\(\)/);
  assert.match(state, /return task\.get\(\)/);
  assert.doesNotMatch(state, /\b(?:Activity|Handler|WebView)\b(?!,)|preferences\.edit\(|\.post\(|\.commit\(/);
});

test('Android lifecycle writes and bridge reads cannot turn unready or destroyed state into an empty library', () => {
  for (const signature of ['private void saveLocal()', 'private void saveSession()']) {
    const body = activity.slice(activity.indexOf(signature), activity.indexOf(signature) + 150);
    assert.match(body, /if \(!localStateReady \|\| destroyed\) return;/);
  }
  for (const signature of ['private Map<String,Object> buildSnapshot(boolean full)', 'private void persistCredentials(', 'private void replaceBookmarks('])
    assert.match(activity.slice(activity.indexOf(signature), activity.indexOf(signature) + 160), /requireLocalState\(\);/);
  const bridge = between(activity, 'private final class AndroidBridge', 'private void reply(');
  assert.ok(bridge.indexOf('requireLocalState();') < bridge.indexOf('if ((action.equals('));
  const publish = between(activity, 'private void applyLocalState(', 'private void requireLocalState()');
  assert.match(publish, /destroyed \|\| Looper.myLooper\(\) != Looper.getMainLooper\(\)/);
  for (const name of ['bookmarks', 'history', 'searchQueries', 'credentials']) assert.ok(publish.indexOf(`${name}.addAll(state.${name})`) < publish.indexOf('localStateReady = true'));
  assert.match(state, /catch \(InterruptedException interrupted\)\s*\{\s*Thread.currentThread\(\).interrupt\(\);/);
  assert.match(state, /ExecutionException \| CancellationException/);
});
