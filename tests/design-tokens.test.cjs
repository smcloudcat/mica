const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const audit = require('../scripts/contrast-audit.cjs');

const SRC = path.join(__dirname, '../src');
const read = name => fs.readFileSync(path.join(SRC, name), 'utf8');
const strip = css => css.replace(/\/\*[\s\S]*?\*\//g, '');
const { light, dark } = audit.readTokens();

test('token scales match the 0.8.0 blueprint', () => {
  assert.deepEqual(
    [1, 2, 3, 4, 5, 6, 7, 8].map(i => light[`--space-${i}`]),
    ['4px', '8px', '12px', '16px', '20px', '24px', '32px', '48px'],
  );
  assert.equal(light['--radius-sm'], '8px');
  assert.equal(light['--radius-md'], '12px');
  assert.equal(light['--radius-lg'], '18px');
  assert.deepEqual(
    ['2xs', 'xs', 'sm', 'base', 'md', 'lg', 'xl', '2xl'].map(k => light[`--font-size-${k}`]),
    ['11px', '12px', '13px', '14px', '16px', '18px', '22px', '28px'],
  );
  assert.equal(light['--touch-android'], '48px');
  assert.equal(light['--touch-windows'], '36px');
  assert.equal(light['--control-height'], '40px');
  assert.equal(light['--row-min-windows'], '44px');
  assert.equal(light['--row-min-android'], '56px');
});

test('theme-dependent color tokens exist in both themes; invariant ones are not duplicated', () => {
  const invariant = ['--color-focus', '--color-on-accent'];
  const themeKeys = Object.keys(light).filter(key => key.startsWith('--color-') || key === '--shadow-soft');
  for (const key of themeKeys) {
    if (invariant.includes(key)) {
      assert.equal(dark[key], undefined, `${key} 两主题同值，只应写在 :root`);
    } else {
      assert.ok(dark[key], `${key} 缺少深色取值`);
    }
  }
  for (const key of Object.keys(dark)) {
    assert.ok(key in light, `深色块多出未在 :root 定义的令牌 ${key}`);
  }
});

test('every var() in stylesheets resolves to a defined token', () => {
  const files = fs.readdirSync(SRC).filter(file => file.endsWith('.css'));
  const defined = new Set();
  for (const file of files) {
    for (const match of strip(read(file)).matchAll(/(--[\w-]+)\s*:/g)) defined.add(match[1]);
  }
  // 侧栏宽度等变量由 TSX 以内联 style 写入
  for (const file of fs.readdirSync(SRC).filter(name => /\.tsx?$/.test(name))) {
    for (const match of read(file).matchAll(/'(--[\w-]+)'/g)) defined.add(match[1]);
  }
  const missing = [];
  for (const file of files) {
    for (const match of strip(read(file)).matchAll(/var\(\s*(--[\w-]+)\s*(,)?/g)) {
      if (!match[2] && !defined.has(match[1])) missing.push(`${file}: ${match[1]}`);
    }
  }
  assert.deepEqual(missing, []);
});

test('shared components use tokens only — no raw colors in ui.css', () => {
  const css = strip(read('ui/ui.css'));
  const literals = css.match(/#[0-9a-fA-F]{3,8}\b|rgba?\([^)]*\)|hsla?\([^)]*\)/g) || [];
  assert.deepEqual(literals, [], 'ui.css 不应出现原始色值，改用 tokens.css 的变量');
  for (const match of css.matchAll(/var\(\s*(--[\w-]+)/g)) {
    assert.ok(match[1] in light, `ui.css 引用了未定义令牌 ${match[1]}`);
  }
  assert.equal((css.match(/\{/g) || []).length, (css.match(/\}/g) || []).length, 'ui.css 花括号必须配平');
});

test('color literal ratchet: legacy stylesheets only go down', () => {
  // 上限 = 当前实测数量，只降不升；新增界面一律用 tokens.css 变量，不抬高上限
  const ceiling = {
    'styles.css': 218,
    'appearance.css': 0,
    'android-shell.css': 0,
    'panels.css': 0,
    'tab-workspace.css': 18,
    'page-tools.css': 0,
    'start-page.css': 61,
    'reading.css': 5,
    'watch.css': 0,
  };
  for (const [file, max] of Object.entries(ceiling)) {
    const css = strip(read(file));
    const count = (css.match(/#[0-9a-fA-F]{3,8}\b|rgba?\([^)]*\)|hsla?\([^)]*\)/g) || []).length;
    assert.ok(count <= max, `${file} 原始色值 ${count} 个，超过登记上限 ${max}：新样式请改用 tokens.css 的变量`);
  }
});

test('contrast register: pass pairs meet thresholds, pending pairs keep a passing B6 target', () => {
  const rows = audit.audit();
  assert.deepEqual(audit.check(rows), []);
  assert.equal(rows.filter(row => row.pending).length, 7, '待收口条目变化时请同步更新报告与登记表');
  assert.ok(rows.some(row => row.label === '正文 / 页面底色' && row.theme === 'light' && row.value > 9.7));
});
