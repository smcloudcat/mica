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

test('Android postMessage synchronous failure clears its timer and rejects invoke', async () => {
  const { bridge, timers, cleared, maps } = loadBridgeWithFailingAndroidPostMessage();

  await assert.rejects(bridge.invoke('snapshot'), /Android bridge unavailable/);
  assert.equal(timers.length, 1);
  assert.deepEqual(cleared, timers);
  assert.deepEqual(maps.map(map => map.size), [0]);
});
