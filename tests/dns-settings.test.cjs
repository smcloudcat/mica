const test = require('node:test');
const assert = require('node:assert/strict');
const { dnsServers, plainDnsServers, mihomoDns, runtimeConfig } = require('../shared/core.cjs');
const { proxyDns, resolverOptions, routeMatches, inspectWebRTC } = require('../desktop/network-privacy.cjs');

test('proxy protection filters unencrypted upstreams and never supplies a plaintext fallback', () => {
  const defaults = resolverOptions(true);
  assert.equal(defaults.secureDnsMode, 'secure');
  assert.equal(defaults.enableBuiltInResolver, true);
  for (const raw of ['', '1.1.1.1', 'tcp://223.5.5.5']) {
    const dns = mihomoDns(proxyDns(raw, true));
    assert.deepEqual(dns.nameserver, defaults.secureDnsServers);
    for (const key of ['nameserver', 'default-nameserver', 'proxy-server-nameserver', 'direct-nameserver']) {
      assert.ok(dns[key].length && dns[key].every(value => value.startsWith('https://')));
    }
    assert.deepEqual(dns.fallback, []);
    assert.equal(proxyDns(raw, false), raw);
  }
  assert.equal(proxyDns('tcp://1.1.1.1,https://doh.pub,8.8.8.8', true), 'https://doh.pub/dns-query');
  assert.equal(resolverOptions(false).secureDnsMode, 'automatic');
});

test('self-check does not pass a DIRECT fallback, failed inspection or a missing page', async () => {
  assert.equal(await routeMatches({ resolveProxy: async () => 'PROXY 127.0.0.1:8080; DIRECT' }, 8080), false);
  assert.equal(await routeMatches({ resolveProxy: async () => { throw new Error(); } }, 8080), false);
  assert.equal(inspectWebRTC([]), 'idle');
  assert.equal(inspectWebRTC([{ view: { webContents: { isDestroyed: () => false, getWebRTCIPHandlingPolicy: () => 'default' } } }]), 'failed');
});

test('custom DNS accepts 1-3 unique public IPs, TCP DNS and HTTPS DoH URLs', () => {
  assert.deepEqual(dnsServers(''), []);
  assert.deepEqual(dnsServers(null), []);
  assert.deepEqual(dnsServers('1.1.1.1'), ['1.1.1.1']);
  assert.deepEqual(dnsServers(' 1.1.1.1, 8.8.8.8，223.5.5.5 '), ['1.1.1.1', '8.8.8.8', '223.5.5.5']);
  assert.deepEqual(dnsServers('[2606:4700:4700::1111]'), ['2606:4700:4700::1111']);
  assert.deepEqual(dnsServers('https://dns.alidns.com/dns-query'), ['https://dns.alidns.com/dns-query']);
  assert.deepEqual(dnsServers('https://doh.pub'), ['https://doh.pub/dns-query']);
  assert.deepEqual(dnsServers('https://1.1.1.1/dns-query'), ['https://1.1.1.1/dns-query']);
  assert.deepEqual(dnsServers('https://223.5.5.5:8443/dns-query'), ['https://223.5.5.5:8443/dns-query']);
  assert.deepEqual(dnsServers('tcp://223.5.5.5'), ['tcp://223.5.5.5:53']);
  assert.deepEqual(dnsServers('tcp://[2606:4700:4700::1111]:5353'), ['tcp://[2606:4700:4700::1111]:5353']);
  assert.deepEqual(
    dnsServers('https://dns.alidns.com/dns-query, 223.5.5.5'),
    ['https://dns.alidns.com/dns-query', '223.5.5.5'],
  );
  assert.deepEqual(plainDnsServers('https://dns.alidns.com/dns-query,223.5.5.5,tcp://1.1.1.1'), ['223.5.5.5']);

  for (const bad of [
    '1.1.1.1,1.1.1.1', '1.1.1.1,8.8.8.8,9.9.9.9,223.5.5.5',
    'https://doh.pub/dns-query,https://doh.pub/dns-query',
    '127.0.0.1', '10.0.0.1', '192.168.1.1', '169.254.169.254', '100.64.0.1', '0.0.0.0',
    '::1', 'fc00::1', '::ffff:127.0.0.1', 'dns.example.com',
    'http://1.1.1.1/dns-query', 'https://127.0.0.1/dns-query', 'https://192.168.1.1/dns-query',
    'https://user:pw@dns.alidns.com/dns-query', 'https://dns.alidns.com/dns-query?x=1',
    'https://dns.alidns.com/dns-query#frag', 'https://localhost/dns-query',
    'tcp://127.0.0.1', 'tcp://dns.alidns.com', 'tcp://1.1.1.1:99999',
    '1.1.1.1:53', 'a'.repeat(501),
  ]) assert.throws(() => dnsServers(bad), bad);
});

test('mihomo runtime config uses DoH bootstrap, respect-rules and validated upstreams', () => {
  assert.deepEqual(mihomoDns(''), { enable: false });
  const bootstrap = ['https://223.5.5.5/dns-query', 'https://1.12.12.12/dns-query'];
  assert.deepEqual(mihomoDns('1.1.1.1,[2606:4700:4700::1111]'), {
    enable: true, 'enhanced-mode': 'normal', 'respect-rules': true,
    nameserver: ['1.1.1.1', '[2606:4700:4700::1111]'],
    'default-nameserver': bootstrap,
    'proxy-server-nameserver': bootstrap,
    'direct-nameserver': ['1.1.1.1', '[2606:4700:4700::1111]'],
    fallback: [], 'use-hosts': false, ipv6: false,
  });
  const doh = mihomoDns('https://dns.alidns.com/dns-query');
  assert.deepEqual(doh.nameserver, ['https://dns.alidns.com/dns-query']);
  assert.deepEqual(doh['default-nameserver'], bootstrap);

  const cfg = runtimeConfig([{ name: 'N', type: 'direct' }], 17890, 18080, 'secret', 'N', 'https://dns.alidns.com/dns-query');
  assert.equal(cfg.dns.enable, true);
  assert.deepEqual(cfg.dns.nameserver, ['https://dns.alidns.com/dns-query']);
  assert.equal(cfg['mixed-port'], 17890);
  assert.deepEqual(cfg.rules, ['MATCH,Mica']);
  const plain = runtimeConfig([{ name: 'N', type: 'direct' }], 17890, 18080, 'secret', 'N');
  assert.deepEqual(plain.dns, { enable: false });
});
