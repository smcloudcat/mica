// On an already started, wide-screen release build, inspect only library panels.
// node scripts/android-panel-check.cjs <serial> all|bookmarks|history <ordinary-backup.json>
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { DOMParser } = require('@xmldom/xmldom');
const { validateReleaseInputs } = require('./verify-release.cjs');
const pkg = 'cn.czzu.mica';
const normalize = text => text.replace(/\s+/g, ' ').trim();

function parseNodes(raw) {
  const end = raw.indexOf('</hierarchy>');
  assert.ok(end >= 0 && raw.startsWith('<?xml'), 'Incomplete UI hierarchy');
  const fail = () => { throw new Error('Invalid UI XML'); };
  const xml = new DOMParser({ errorHandler: { warning: fail, error: fail, fatalError: fail } })
    .parseFromString(raw.slice(0, end + '</hierarchy>'.length), 'text/xml');
  const nodes = Array.from(xml.getElementsByTagName('node'));
  assert.ok(nodes[0]?.getAttribute('package') === pkg, 'Mica must be in the foreground');
  return nodes.filter(n => n.getAttribute('package') === pkg).map(n => {
    let sidebar = false;
    for (let p = n; p.nodeType === 1; p = p.parentNode) {
      if (p.getAttribute('resource-id') === 'mica-sidebar') sidebar = true;
    }
    return { sidebar, text: normalize(n.getAttribute('text') || n.getAttribute('content-desc')),
      role: n.getAttribute('class').split('.').pop(), enabled: n.getAttribute('enabled') === 'true',
      clickable: n.getAttribute('clickable') === 'true', bounds: n.getAttribute('bounds') };
  });
}

function checkRows(nodes, key, expected) {
  const heading = key === 'bookmarks' ? '我的收藏' : '浏览足迹';
  const content = nodes.filter(n => !n.sidebar);
  const start = content.findIndex(n => n.text === heading + '.' || n.text === heading);
  assert.ok(start >= 0, 'Missing panel heading');
  const panel = content.slice(start + 1);
  const count = panel.findIndex(n => n.text === `共 ${expected.length} 条`);
  assert.ok(count >= 0, `${key}: incorrect total`);
  if (key === 'bookmarks' && expected.length) {
    assert.ok(panel.some(n => n.text === '导出全部' && n.enabled), 'Bookmark export disabled');
  }
  const checks = panel.slice(count + 1).filter(n => n.role === 'CheckBox');
  assert.equal(checks.length, expected.length, `${key}: not all rows visible`);
  const sorted = [...expected].sort((a, b) => b.time - a.time);
  for (const [i, item] of sorted.entries()) {
    const title = normalize(key === 'searchQueries' ? item.text : item.title || item.url);
    const prefix = key === 'searchQueries' ? '选择搜索 ' : '选择 ';
    assert.ok(checks[i].text === prefix + title, `${key}: title/order mismatch at ${i}`);
    const index = panel.indexOf(checks[i]);
    const previous = i ? panel.indexOf(checks[i - 1]) : count;
    const row = panel.slice(previous + 1, index).find(n => n.role === 'Button' && n.text.startsWith(title + ' '));
    assert.ok(row, `${key}: missing row button at ${i}`);
    if (key === 'bookmarks') assert.ok(row.text.includes(item.url), `Bookmark URL mismatch at ${i}`);
    if (key === 'history') {
      const visits = /访问 (\d+) 次$/.exec(row.text);
      assert.ok(Number(visits?.[1] || 1) === (item.visits ?? 1), `Visit count mismatch at ${i}`);
    }
  }
}

async function main() {
  const [serial, panel, file] = process.argv.slice(2);
  assert.ok(serial && /^[\w.:-]+$/.test(serial) && ['all', 'bookmarks', 'history'].includes(panel) && file,
    'Expected <serial> all|bookmarks|history <ordinary-backup.json>');
  const expected = JSON.parse(fs.readFileSync(file, 'utf8'));
  assert.ok(expected.format === 'mica-backup-v2' && ['bookmarks', 'history', 'searchQueries'].every(k => Array.isArray(expected[k])), 'Invalid ordinary backup');
  const { version, versionCode } = validateReleaseInputs(require('../package.json'),
    fs.readFileSync(path.join(__dirname, '../android/app/build.gradle'), 'utf8'));
  const adb = (...args) => execFileSync('adb', ['-s', serial, ...args], { encoding: 'utf8', timeout: 20000, windowsHide: true, stdio: ['ignore', 'pipe', 'pipe'] });
  const installed = adb('shell', 'dumpsys', 'package', pkg);
  assert.equal(/\bversionName=(\S+)/.exec(installed)?.[1], version, 'Unexpected version');
  assert.equal(Number(/\bversionCode=(\d+)/.exec(installed)?.[1]), versionCode, 'Unexpected version code');
  const pid = adb('shell', 'pidof', pkg).trim();
  assert.match(pid, /^\d+$/);
  async function waitFor(predicate) {
    for (let i = 0; i < 5; i++) {
      const nodes = parseNodes(adb('exec-out', 'uiautomator', 'dump', '/dev/tty'));
      if (predicate(nodes)) return nodes;
      await new Promise(resolve => setTimeout(resolve, 300));
    }
    throw new Error('Required Mica panel not visible');
  }
  const tap = (nodes, text, sidebar) => {
    const hits = nodes.filter(n => n.sidebar === sidebar && n.enabled && n.clickable && n.text === text);
    assert.equal(hits.length, 1, 'Expected one unambiguous control');
    const bounds = /^\[(\d+),(\d+)\]\[(\d+),(\d+)\]$/.exec(hits[0].bounds);
    assert.ok(bounds, 'Missing control bounds');
    const [x, y, right, bottom] = bounds.slice(1).map(Number);
    assert.ok(right > x && bottom > y && adb('shell', 'pidof', pkg).trim() === pid, 'Control or process changed');
    adb('shell', 'input', 'tap', String(Math.floor((x + right) / 2)), String(Math.floor((y + bottom) / 2)));
  };
  let nodes = await waitFor(list => list.some(n => n.sidebar && n.text === version) && list.some(n => !n.sidebar && n.text === '自定义首页'));
  const keys = panel === 'all' ? ['bookmarks', 'history', 'searchQueries'] : [panel];
  for (const key of keys) {
    const heading = key === 'bookmarks' ? '我的收藏' : '浏览足迹';
    const label = key === 'bookmarks' && expected.bookmarks.length ? `${heading} ${expected.bookmarks.length}` : heading;
    tap(nodes, key === 'searchQueries' ? `搜索记录 ${expected.searchQueries.length}` : label, key !== 'searchQueries');
    nodes = await waitFor(list => list.some(n => !n.sidebar && n.text === heading + '.') &&
      list.some(n => !n.sidebar && n.text === `共 ${expected[key].length} 条`));
    checkRows(nodes, key, expected[key]);
  }
  assert.equal(adb('shell', 'pidof', pkg).trim(), pid, 'Process changed');
  console.log('MICA_ANDROID_PANEL_OK', `pid=${pid} version=${version}/${versionCode}`, keys.map(k => `${k}=${expected[k].length}`).join(' '));
}

if (require.main === module) main().catch(error => {
  console.error('MICA_ANDROID_PANEL_FAILED', error.code === 'ERR_ASSERTION' ? error.message : error.name);
  process.exitCode = 1;
});
module.exports = { parseNodes, checkRows };
