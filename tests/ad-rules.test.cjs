const test = require('node:test');
const assert = require('node:assert/strict');
const { parseFilters, buildRules, serialize, domain, CORE } = require('../scripts/update-ad-rules.cjs');
const rules = require('../shared/rules/ad-domains.json');

test('parseFilters keeps only plain and pure third-party domain rules', () => {
  const text = [
    '[Adblock Plus 2.0]',
    '! comment',
    '||ads.example^',
    '||track.example^$third-party',
    '||cdn.example^$3p',
    '||important.example^$important',
    '||script.example^$script,third-party',
    '||popup.example^$popup',
    '||domain.example^$domain=news.example',
    '||path.example/ads.js',
    '||wild*.example^',
    '||allowed.example^',
    '@@||allowed.example^',
    '||sub.allowed.example^',
    '@@||sub.allowed.example^$script',
    '0.0.0.0 hosts.example',
    '||1.2.3.4^',
    '||UPPER.Example.^',
    '||ads.example^',
  ].join('\n');
  const parsed = parseFilters(text);
  assert.deepEqual([...parsed.rules].sort(), ['ads.example', 'allowed.example', 'cdn.example', 'sub.allowed.example', 'track.example', 'upper.example']);
  assert.deepEqual([...parsed.exceptions].sort(), ['allowed.example', 'sub.allowed.example']);
});

test('buildRules merges core domains and excludes exception domains and their subdomains', () => {
  const built = buildRules(['||ads.example^\n||allowed.example^\n@@||allowed.example^\n||sub.allowed.example^\n']);
  assert.deepEqual(built, [...new Set([...CORE, 'ads.example'])].sort());
  assert.ok(built.includes('doubleclick.net'));
  assert.ok(!built.includes('allowed.example'));
  assert.ok(!built.includes('sub.allowed.example'));
});

test('serialize round-trips and keeps four entries per line', () => {
  const sample = ['a.example', 'b.example', 'c.example', 'd.example', 'e.example'];
  const text = serialize(sample);
  assert.deepEqual(JSON.parse(text), sample);
  assert.equal(text.split('\n')[1].match(/"/g).length, 8);
  assert.equal(text.trim().split('\n').length, 4);
});

test('bundled rules are sorted, normalized, unique and cover the core hosts', () => {
  assert.ok(rules.length > 10000);
  assert.equal(new Set(rules).size, rules.length);
  assert.deepEqual(rules, [...rules].sort());
  for (const host of CORE) assert.ok(rules.includes(host), host);
  for (const host of ['doubleclick.net', 'googleadservices.com', 'googlesyndication.com',
    'cpro.baidu.com', 'pos.baidu.com', 'gdt.qq.com', 'googletagmanager.com', 'adsrvr.org',
    'criteo.com', 'taboola.com', 'amazon-adsystem.com']) assert.ok(rules.includes(host), host);
  for (const host of rules) assert.equal(domain(host), host);
  assert.equal(rules.some((host) => /^\d+(\.\d+){3}$/.test(host)), false);
});
