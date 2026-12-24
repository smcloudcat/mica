const test = require('node:test');
const assert = require('node:assert/strict');
const { AUTO_SLEEP_MINUTES, allowList, allows, dueForAutoSleep } = require('../shared/auto-sleep.cjs');

const MIN = 60000;
const URL = 'https://news.example.com/article';

test('allowList normalizes domains and enforces limits', () => {
  assert.deepEqual(allowList(['Mail.Example.COM.', 'mail.example.com', 'example.org']), ['mail.example.com', 'example.org']);
  assert.deepEqual(allowList(undefined), []);
  assert.throws(() => allowList(['*.example.com']), /第 1 条无效/);
  assert.throws(() => allowList(['https://example.com']), /第 1 条无效/);
  assert.throws(() => allowList(Array.from({ length: 257 }, (_, i) => `a${i}.example`)), /256/);
});

test('allows matches the host and its subdomains only', () => {
  const allow = ['example.com'];
  assert.equal(allows('https://example.com/', allow), true);
  assert.equal(allows('https://news.example.com/a', allow), true);
  assert.equal(allows('https://notexample.com/', allow), false);
  assert.equal(allows('https://example.com.evil.test/', allow), false);
  assert.equal(allows('https://news.example.com/', ['other.example']), false);
  assert.equal(allows('not a url', allow), false);
});

test('dueForAutoSleep requires enabled, idle, eligible ordinary tabs', () => {
  const now = 10_000_000;
  const idle = now - 30 * MIN;
  const tab = { id: 't1', url: URL, view: {}, loading: false, error: '', isPrivate: false, pinned: false, restored: false, lastActiveAt: idle };
  const settings = { autoSleep: true, autoSleepMinutes: 30, sleepAllow: [] };
  assert.equal(AUTO_SLEEP_MINUTES.includes(30), true);
  assert.equal(dueForAutoSleep(tab, 'active', now, settings), true);
  assert.equal(dueForAutoSleep(tab, 't1', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, isPrivate: true }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, pinned: true }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, restored: true }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, view: null }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, loading: true }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, error: '失败' }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, url: 'mica://newtab' }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, lastActiveAt: now - 29 * MIN }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep({ ...tab, lastActiveAt: 0 }, 'active', now, settings), false);
  assert.equal(dueForAutoSleep(tab, 'active', now, { ...settings, autoSleep: false }), false);
  assert.equal(dueForAutoSleep(tab, 'active', now, { ...settings, autoSleepMinutes: 60 }), false);
  assert.equal(dueForAutoSleep(tab, 'active', now, { ...settings, sleepAllow: ['example.com'] }), false);
  assert.equal(dueForAutoSleep(tab, 'active', now, { ...settings, sleepAllow: ['other.example'] }), true);
});
