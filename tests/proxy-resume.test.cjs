const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { readProxyResume } = require('../desktop/proxy-resume.cjs');
const profiles = [{ id: 'saved-profile', selected: 'Saved second', nodes: [{ name: 'Saved first' }, { name: 'Saved second' }] }];
function fixture(t) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-proxy-resume-unit-'));
  t.after(() => fs.rmSync(root, { recursive: true, force: true }));
  return path.join(root, 'proxy-resume.json');
}

test('proxy resume restores only the exact recorded profile and node, not the first available selection', t => {
  const file = fixture(t);
  fs.writeFileSync(file, JSON.stringify({ version: 1, enabled: true, profileId: 'saved-profile', node: 'Saved first' }));
  const result = readProxyResume(file, profiles);
  assert.equal(result.requested, true);
  assert.equal(result.target.profile, profiles[0]); assert.equal(result.target.node, 'Saved first');
  assert.equal(profiles[0].selected, 'Saved second');
  for (const record of [{ profileId: 'missing', node: 'Saved first' }, { profileId: 'saved-profile', node: 'missing' }]) {
    fs.writeFileSync(file, JSON.stringify({ version: 1, enabled: true, ...record }));
    assert.deepEqual(readProxyResume(file, profiles), { requested: true, target: null });
  }
});

test('an explicit disconnect overrides a stale legacy guard and never starts another profile', t => {
  const file = fixture(t);
  fs.writeFileSync(file, JSON.stringify({ version: 1, enabled: false }));
  assert.deepEqual(readProxyResume(file, profiles, { profileId: 'saved-profile' }), { requested: false, target: null });
});

test('older guards migrate only with an available saved selection; a clean first launch stays disconnected', t => {
  const file = fixture(t);
  assert.deepEqual(readProxyResume(file, profiles), { requested: false, target: null });
  const result = readProxyResume(file, profiles, { profileId: 'saved-profile' });
  assert.equal(result.target.node, 'Saved second');
  for (const legacy of [{ profileId: 'missing' }, {}])
    assert.deepEqual(readProxyResume(file, profiles, legacy), { requested: true, target: null });
  assert.equal(readProxyResume(file, [{ ...profiles[0], selected: 'missing' }], { profileId: 'saved-profile' }).target, null);
});

test('corrupt, oversized, nonregular and unsupported resume records fail closed without rewriting the file', t => {
  const file = fixture(t);
  for (const text of ['{', 'null', '[]', '{"version":2,"enabled":true}', '{"version":1,"enabled":"false"}', ' '.repeat(16385)]) {
    fs.writeFileSync(file, text);
    assert.deepEqual(readProxyResume(file, profiles), { requested: true, target: null });
    assert.equal(fs.readFileSync(file, 'utf8'), text);
  }
  fs.writeFileSync(file, Buffer.from([0xff, 0xfe]));
  assert.deepEqual(readProxyResume(file, profiles), { requested: true, target: null });
  fs.unlinkSync(file); fs.mkdirSync(file);
  assert.deepEqual(readProxyResume(file, profiles), { requested: true, target: null });
});
