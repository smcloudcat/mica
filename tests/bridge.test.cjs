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
  return { bridge: module.exports.bridge, timers, cleared, maps };
}

test('Android postMessage synchronous failure clears its timer and rejects invoke', async () => {
  const { bridge, timers, cleared, maps } = loadBridgeWithFailingAndroidPostMessage();

  await assert.rejects(bridge.invoke('snapshot'), /Android bridge unavailable/);
  assert.equal(timers.length, 1);
  assert.deepEqual(cleared, timers);
  assert.deepEqual(maps.map(map => map.size), [0]);
});
