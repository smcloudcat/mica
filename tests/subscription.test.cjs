const { test, before } = require('node:test');
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const { decodeSubscription } = require('../desktop/subscription.cjs');
const { parseProfileImport } = require('../shared/core.cjs');

before(() => { require('../scripts/build-subscription.cjs').buildDecoder('host'); });

const source = 'proxies: [{name: A, type: socks5, server: node.example, port: 443}]';
const encode = text => Buffer.from(Buffer.from(text).toString('base64url'));

test('native decoder preserves YAML and filters Base64 URIs through the normal policy', async () => {
  assert.equal(await decodeSubscription(Buffer.from(source)), source);
  assert.equal(await decodeSubscription(encode(source), 'base64'), source);
  const input = encode('trojan://pass@node.example:443#Safe\nvless://x@other.example:443?allowInsecure=1#Blocked');
  const profile = parseProfileImport(await decodeSubscription(input));
  assert.equal(profile.excludedUnsafeTls, 1);
  assert.deepEqual(profile.nodes.map(n => n.name), ['Safe']);
  const privateLink = await decodeSubscription(encode('socks5://127.0.0.1:80'));
  assert.throws(() => parseProfileImport(privateLink), /私有/);
  const unsafe = await decodeSubscription(encode('trojan://pass@node.example:443?insecure=1#Unsafe'));
  assert.throws(() => parseProfileImport(unsafe), /证书/);
});

test('AES subscription decrypts an independently generated nested Base64 envelope, bad password returns no contents', async () => {
  const password = ' synthetic 口令 ';
  const iv = crypto.randomBytes(16);
  const cipher = crypto.createCipheriv('aes-128-cbc', crypto.createHash('md5').update(password).digest(), iv);
  const bytes = Buffer.from(Buffer.concat([iv, cipher.update(encode(source)), cipher.final()]).toString('base64'));
  assert.equal(await decodeSubscription(bytes, 'auto', password), source);
  assert.equal(await decodeSubscription(bytes, 'aes', password), source);
  await assert.rejects(decodeSubscription(bytes, 'auto'), /需要解密密码/);
  await assert.rejects(decodeSubscription(bytes, 'aes', 'incorrect'), /订阅解密失败/);
  await assert.rejects(decodeSubscription(Buffer.from(source), 'age', 'incorrect'), /订阅解密失败/);
  await assert.rejects(decodeSubscription(Buffer.from(source), 'auto', 'incorrect'), /订阅解密失败/);
});

test('subscription errors never include source lines, and input is bounded before launching', async () => {
  await assert.rejects(decodeSubscription(Buffer.alloc(2097153)), /2 MiB/);
  await assert.rejects(decodeSubscription(Buffer.from(source), 'auto', 'a\nb'), /无效字符/);
  await assert.rejects(decodeSubscription(Buffer.from(source), 'auto', '密'.repeat(350)), /过长/);
  await assert.rejects(decodeSubscription(Buffer.from(source), 'unknown'), /未知订阅格式/);
  await assert.rejects(decodeSubscription(Buffer.from('%%%'), 'base64'), /Base64/);
  assert.throws(() => parseProfileImport('proxies: [invalid: "sensitive-example'), e => !e.message.includes('sensitive-example'));
});
