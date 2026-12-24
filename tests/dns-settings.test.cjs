const test = require('node:test');
const assert = require('node:assert/strict');
const { dnsServers, mihomoDns, runtimeConfig } = require('../shared/core.cjs');

test('custom DNS accepts only 1-3 unique public literal IPs', () => {
  assert.deepEqual(dnsServers(''), []);
  assert.deepEqual(dnsServers(null), []);
  assert.deepEqual(dnsServers('1.1.1.1'), ['1.1.1.1']);
  assert.deepEqual(dnsServers(' 1.1.1.1, 8.8.8.8，223.5.5.5 '), ['1.1.1.1', '8.8.8.8', '223.5.5.5']);
  assert.deepEqual(dnsServers('[2606:4700:4700::1111]'), ['2606:4700:4700::1111']);
  for (const bad of [
    '1.1.1.1,1.1.1.1', '1.1.1.1,8.8.8.8,9.9.9.9,223.5.5.5',
    '127.0.0.1', '10.0.0.1', '192.168.1.1', '169.254.169.254', '100.64.0.1', '0.0.0.0',
    '::1', 'fc00::1', '::ffff:127.0.0.1', 'dns.example.com', 'https://1.1.1.1/dns-query',
    '1.1.1.1:53', 'a'.repeat(201),
  ]) assert.throws(() => dnsServers(bad), bad);
});

test('mihomo runtime config embeds validated DNS without altering direct mode', () => {
  assert.deepEqual(mihomoDns(''), { enable: false });
  assert.deepEqual(mihomoDns('1.1.1.1,[2606:4700:4700::1111]'), {
    enable: true, 'enhanced-mode': 'normal',
    nameserver: ['1.1.1.1', '[2606:4700:4700::1111]'],
    'proxy-server-nameserver': ['1.1.1.1', '[2606:4700:4700::1111]'],
    'direct-nameserver': ['1.1.1.1', '[2606:4700:4700::1111]'],
    fallback: [], 'use-hosts': false, ipv6: false,
  });
  const cfg = runtimeConfig([{ name: 'N', type: 'direct' }], 17890, 18080, 'secret', 'N', '1.1.1.1');
  assert.equal(cfg.dns.enable, true);
  assert.deepEqual(cfg.dns.nameserver, ['1.1.1.1']);
  assert.equal(cfg['mixed-port'], 17890);
  assert.deepEqual(cfg.rules, ['MATCH,Mica']);
  const plain = runtimeConfig([{ name: 'N', type: 'direct' }], 17890, 18080, 'secret', 'N');
  assert.deepEqual(plain.dns, { enable: false });
});
