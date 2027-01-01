const { contextBridge } = require('electron');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const file = process.argv.find(arg => arg.startsWith('--mica-layout-fixture='))?.slice(22);
if (!file || path.basename(file) !== 'layout-fixture.json' ||
    !/^mica-(?:bookmarks|csv)-ui-/.test(path.basename(path.dirname(file))) ||
    path.dirname(path.dirname(file)) !== os.tmpdir() || fs.lstatSync(file).isSymbolicLink()) {
  throw new Error('Only a disposable UI layout fixture is allowed');
}
const state = JSON.parse(fs.readFileSync(file, 'utf8'));
if (state.platform !== 'android') throw new Error('Unexpected layout fixture');
contextBridge.exposeInMainWorld('mica', {
  async invoke(action) {
    if (action === 'snapshot') return structuredClone(state);
    if (action === 'viewport') return null;
    throw new Error('Read-only layout fixture');
  },
  onEvent() { return () => {}; },
});
