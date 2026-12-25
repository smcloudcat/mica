const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const ts = require('typescript');

function loadBridgeWithFailingAndroidPostMessage() {
  const source = fs.readFileSync(path.join(__dirname, '../src/bridge.ts'), 'utf8');
  const compiled = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2022,
    },
  }).outputText;
  const timers = [];
  const cleared = [];
  const maps = [];
  class TrackingMap extends Map {
    constructor(...args) {
      super(...args);
      maps.push(this);
    }
  }
  const module = { exports: {} };
  const context = vm.createContext({
    Map: TrackingMap,
    module,
    exports: module.exports,
    require,
    window: {
      MicaAndroid: {
        postMessage() {
          throw new Error('Android bridge unavailable');
        },
      },
    },
    setTimeout(callback, delay) {
      const timer = { callback, delay };
      timers.push(timer);
      return timer;
    },
    clearTimeout(timer) {
      cleared.push(timer);
    },
    TextEncoder,
    structuredClone,
    crypto: require('node:crypto').webcrypto,
  });
  vm.runInContext(compiled, context, { filename: 'src/bridge.ts' });
  return { bridge: module.exports.bridge, timers, cleared, maps, host: context.window };
}

test('Android picker cancellation, empty article and denied clear remain distinguishable from bridge errors', async () => {
  const { bridge, host, timers, cleared, maps } = loadBridgeWithFailingAndroidPostMessage();
  const sent = [];
  host.MicaAndroid.postMessage = raw => sent.push(JSON.parse(raw));
  const pick = bridge.invoke('pickWallpaper', {tabId:'home'});
  const read = bridge.invoke('readArticle');
  const clear = bridge.invoke('clearSiteData');
  const failed = bridge.invoke('readArticle');
  assert.deepEqual(timers.map(t => t.delay), [300000, 90000, 90000, 90000]);
  assert.equal(new Set(sent.map(m => m.requestId)).size, 4);
  const respond = (i, fields) => host.micaReceive(JSON.stringify({requestId:sent[i].requestId, ...fields}));
  respond(2, {result:false});
  respond(0, {}); // Default Gson omits a null result from the map.
  respond(0, {result:'late'});
  respond(1, {result:null});
  respond(3, {error:'已切换网页'});
  await assert.rejects(failed, /已切换网页/);
  assert.deepEqual(await Promise.all([pick, read, clear]), [null, null, false]);
  assert.deepEqual(cleared, [timers[2], timers[0], timers[1], timers[3]]);
  assert.deepEqual(maps.map(map => map.size), [0]);
});

test('both Android backup document operations allow the five minute picker window', async () => {
  const { bridge, host, timers, maps } = loadBridgeWithFailingAndroidPostMessage();
  const requests = [];
  host.MicaAndroid.postMessage = raw => requests.push(JSON.parse(raw));
  const pending = ['pickBackupFile','exportBackup'].map(action => bridge.invoke(action));
  assert.deepEqual(timers.map(t => t.delay), [300000,300000]);
  for (const request of requests) host.micaReceive({requestId:request.requestId,result:null});
  assert.deepEqual(await Promise.all(pending), [null,null]);
  assert.equal(maps[0].size,0);
});

test('Android postMessage synchronous failure clears its timer and rejects invoke', async () => {
  const { bridge, timers, cleared, maps } = loadBridgeWithFailingAndroidPostMessage();

  await assert.rejects(bridge.invoke('snapshot'), /Android bridge unavailable/);
  assert.equal(timers.length, 1);
  assert.deepEqual(cleared, timers);
  assert.deepEqual(maps.map(map => map.size), [0]);
});

test('save page keeps the long picker timeout and batch, video and sleep payloads reach the native side', async () => {
  const { bridge, host, timers, cleared, maps } = loadBridgeWithFailingAndroidPostMessage();
  const sent = [];
  host.MicaAndroid.postMessage = raw => sent.push(JSON.parse(raw));
  const save = bridge.invoke('savePage', { tabId: 'tab-1', format: 'png' });
  const batch = bridge.invoke('downloadBatch', { ids: ['a', 'b'], command: 'pause' });
  const video = bridge.invoke('videoControl', { tabId: 'tab-1', command: 'seek', seconds: 12, duration: 120 });
  const sleep = bridge.invoke('sleepTab', { id: 'tab-2', tabId: 'tab-1', viewportRevision: 3, documentRevision: 7, expectedUrl: 'https://news.example/' });
  assert.deepEqual(timers.map(t => t.delay), [300000, 90000, 90000, 90000]);
  assert.deepEqual(sent.map(m => m.action), ['savePage', 'downloadBatch', 'videoControl', 'sleepTab']);
  assert.deepEqual(sent[0].payload, { tabId: 'tab-1', format: 'png' });
  assert.deepEqual(sent[1].payload, { ids: ['a', 'b'], command: 'pause' });
  assert.deepEqual(sent[2].payload, { tabId: 'tab-1', command: 'seek', seconds: 12, duration: 120 });
  assert.equal(sent[3].payload.expectedUrl, 'https://news.example/');
  const respond = (i, fields) => host.micaReceive(JSON.stringify({ requestId: sent[i].requestId, ...fields }));
  respond(0, { result: true });
  respond(1, { result: { changed: 1, skipped: 1 } });
  respond(2, { result: { position: 12, duration: 120, playing: true } });
  respond(3, { result: true });
  assert.equal(await save, true);
  assert.deepEqual({ ...(await batch) }, { changed: 1, skipped: 1 });
  assert.deepEqual({ ...(await video) }, { position: 12, duration: 120, playing: true });
  assert.equal(await sleep, true);
  assert.deepEqual(cleared, timers);
  assert.deepEqual(maps.map(map => map.size), [0]);
});

test('desktop preload exposes management, backup and page actions and rejects anything outside the allow list', async () => {
  const preload = fs.readFileSync(path.join(__dirname, '../desktop/preload.cjs'), 'utf8');
  let exposed;
  const invoked = [];
  const context = vm.createContext({
    require(name) {
      assert.equal(name, 'electron');
      return {
        contextBridge: { exposeInMainWorld(name, api) { exposed = { name, api }; } },
        ipcRenderer: {
          invoke(...args) { invoked.push(args); return Promise.resolve('ok'); },
          on() {},
          removeListener() {},
        },
      };
    },
  });
  vm.runInContext(preload, context, { filename: 'desktop/preload.cjs' });
  assert.equal(exposed.name, 'mica');
  const actions = ['videoControl', 'savePage', 'sleepTab', 'downloadBatch', 'pickWallpaper', 'readArticle', 'translatePage', 'setSiteMedia', 'clearSiteData',
    'removeSearchQuery', 'removeSearchQueries', 'clearSearchQueries', 'removeBookmarks',
    'fillCredential', 'captureCredential', 'saveCredential', 'removeCredential', 'copyCredential',
    'exportBackup', 'pickBackupFile', 'previewBackup', 'applyBackup', 'cancelBackup'];
  for (const action of actions) {
    assert.equal(await exposed.api.invoke(action, { sample: action }), 'ok');
  }
  assert.deepEqual(invoked, actions.map(action => ['mica:invoke', action, { sample: action }]));
  await assert.rejects(exposed.api.invoke('executeJavaScript'), /Unknown action/);
  assert.equal(invoked.length, actions.length);
});
