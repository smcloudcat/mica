const test = require('node:test');
const assert = require('node:assert/strict');
const { randomUUID } = require('node:crypto');
const { compileAdBlock, domain } = require('../shared/adblock.cjs');
const rules = require('../shared/rules/ad-domains.json');
const { parseSession, serializeSession } = require('../shared/session.cjs');

const custom = { enabled: true, custom: ['Ads.Example.', 'ads.example'], allow: ['News.Example'] };

test('built-in list is unique, normalized and respects DNS label boundaries', () => {
  const f = compileAdBlock();
  assert.equal(f.builtIn, rules.length);
  for (const rule of rules) {
    assert.equal(domain(rule), rule);
    assert.equal(f.blocks('site.example', rule), true);
    assert.equal(f.blocks('site.example', `cdn.${rule.toUpperCase()}.`), true);
    assert.equal(f.blocks('site.example', `not${rule}`), false);
    assert.equal(f.blocks('site.example', `${rule}.external.example`), false);
    assert.equal(f.blocks('site.example', rule, true), false);
  }
});

test('custom deny includes subdomains, site allow only matches the top host, pause is ephemeral', () => {
  const f = compileAdBlock(custom);
  assert.deepEqual(f.settings, {enabled:true,custom:['ads.example'],allow:['news.example']});
  assert.equal(f.blocks('news.example.', 'googleads.g.doubleclick.net'), false);
  assert.equal(f.blocks('www.news.example', 'cdn.ads.example'), true);
  assert.equal(f.blocks('ads.example', 'cdn.ads.example', true), false);
  assert.equal(f.blocks('site.example', 'ads.example', false, 'site.example'), false);
  assert.equal(f.blocks('other.example', 'ads.example', false, 'site.example'), true);
  assert.equal(f.blocks('', 'ads.example'), true);
  assert.equal(compileAdBlock({...custom, enabled:false}).blocks('site.example', 'ads.example'), false);
  assert.deepEqual(compileAdBlock(JSON.parse(JSON.stringify(f.settings))).settings, f.settings);
});

test('invalid lists are rejected as a whole rather than installing a partial policy', () => {
  for (const raw of ['', 'com', 'a..b', 'a.test..', 'a.test:443', '*.example.com', 'a.test/a', '-a.test', 'a-.test', 'https://a.test', '1.2.3.4', 'x.test\n', 'a'.repeat(64)+'.com', false, null, {}]) {
    assert.throws(() => compileAdBlock({...custom, custom: ['ok.example', raw]}), /第 2 条/);
    assert.throws(() => compileAdBlock({...custom, allow: [raw]}), /白名单/);
  }
  assert.throws(() => compileAdBlock({...custom, enabled:1}), /布尔/);
  assert.throws(() => compileAdBlock({...custom, allow:Array(257).fill('a.example')}), /256/);
  assert.throws(() => compileAdBlock({...custom, custom:'a.example'}));
});

test('private tabs are absent even from mixed, private-only, or legacy persisted sessions', () => {
  const normal = {id:randomUUID(), url:'mica://newtab', title:'New'};
  const secret = {id:randomUUID(), isPrivate:true, url:'https://private.example/', title:'Private'};
  const saved = serializeSession([secret, normal], secret.id);
  assert.deepEqual(saved.tabs,[normal]);
  assert.equal(saved.activeId, normal.id);
  assert.deepEqual(serializeSession([secret], secret.id), {schemaVersion:2,activeId:'',tabs:[]});
  assert.deepEqual(parseSession([secret]).tabs,[]);
});
