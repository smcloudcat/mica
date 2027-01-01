const test = require('node:test');
const assert = require('node:assert/strict');
const { EventEmitter } = require('node:events');
const fs = require('node:fs');
const path = require('node:path');

function fixture(activatingShowWorks) {
  let created;
  class Window extends EventEmitter {
    constructor(options) {
      super();
      created = this;
      this.options = options;
      this.visible = false;
      this.destroyed = false;
      this.calls = [];
      this.webContents = Object.assign(new EventEmitter(), {
        getURL: () => this.url,
        setWindowOpenHandler: () => {},
      });
    }
    setMenu() {}
    async loadURL(url) { this.url = url; }
    show() { this.calls.push('show'); this.visible = activatingShowWorks; }
    showInactive() { this.calls.push('showInactive'); this.visible = true; }
    isVisible() { return this.visible; }
    isDestroyed() { return this.destroyed; }
    destroy() { this.destroyed = true; this.emit('closed'); }
  }
  const module = { exports: {} };
  const source = fs.readFileSync(path.join(__dirname, '../desktop/page-source.cjs'), 'utf8');
  new Function('require', 'module', source)(name => {
    assert.equal(name, 'electron');
    return { BrowserWindow: Window, Menu: {} };
  }, module);
  const owner = new EventEmitter();
  const page = Object.assign(new EventEmitter(), {
    getURL: () => 'https://example.org/article#section', session: {},
  });
  return { show: module.exports.showPageSource, owner, page, window: () => created };
}

for (const activatingShowWorks of [true, false]) {
  test(`source viewer is visible when activating show ${activatingShowWorks ? 'succeeds' : 'is declined'}`, async () => {
    const f = fixture(activatingShowWorks);
    let checks = 0;
    await f.show(f.owner, f.page, () => { checks++; });
    const win = f.window();
    assert.equal(checks, 1);
    assert.equal(win.url, 'view-source:https://example.org/article');
    assert.equal(win.isVisible(), true);
    assert.deepEqual(win.calls, activatingShowWorks ? ['show'] : ['show', 'showInactive']);
    assert.equal(win.options.webPreferences.javascript, false);
    assert.equal(win.options.webPreferences.session, f.page.session);
    assert.equal(win.options.webPreferences.sandbox, true);
    win.destroy();
    assert.equal(f.page.listenerCount('did-start-navigation'), 0);
  });
}

test('a stale source binding closes the window without either show operation', async () => {
  const f = fixture(false);
  await assert.rejects(f.show(f.owner, f.page, () => { throw new Error('changed'); }), /changed/);
  assert.equal(f.window().isDestroyed(), true);
  assert.deepEqual(f.window().calls, []);
});
