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
  const invariant = ['--color-on-strong', '--color-private'];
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
  assert.equal(light['--color-focus'], '#526f98', '浅色焦点环 B6 收口值');
  assert.equal(dark['--color-focus'], '#8b9fbe', '深色焦点环保持高对比值');
  assert.equal(light['--color-on-accent'], '#fff');
  assert.equal(dark['--color-on-accent'], '#202630', '深色强调底为浅色，主按钮文字改用深色');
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
    'styles.css': 200,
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

test('contrast close-out: all 23 registered pairs meet thresholds', () => {
  const rows = audit.audit();
  assert.equal(rows.length, 23);
  assert.deepEqual(audit.check(rows), []);
  assert.equal(rows.filter(row => !row.pass).length, 0, 'B6 收口后 23 对应全部达标');
  assert.ok(rows.some(row => row.label === '正文 / 页面底色' && row.theme === 'light' && row.value > 9.7));
  const lightSecondary = rows.find(row => row.theme === 'light' && row.label === '次级文字 / 页面底色');
  assert.ok(lightSecondary.value >= 5.1, '浅色次级文字收口后应 ≥ 5.1:1');
  const darkButton = rows.find(row => row.theme === 'dark' && row.label === '主按钮文字 / 强调底');
  assert.ok(darkButton.value >= 6.3, '深色主按钮文字收口后应 ≥ 6.3:1');
});

test('danger actions use soft background, danger text and danger border', () => {
  const ui = strip(read('ui/ui.css'));
  assert.match(
    ui,
    /\.ui-btn-danger\s*\{[^}]*background:\s*var\(--color-danger-soft\)[^}]*border-color:\s*var\(--color-danger\)[^}]*color:\s*var\(--color-danger\)/,
    '共享危险按钮必须是浅底 + 危险色文字 + 描边',
  );
  const styles = read('styles.css');
  assert.doesNotMatch(styles, /\.library \.destructive\s*\{[^}]*background:\s*#[0-9a-f]{3,8}/i, '旧危险按钮不能再写实心红底');
  assert.match(styles, /\.library \.destructive\s*\{[^}]*background:\s*var\(--color-danger-soft\)[^}]*border-color:\s*var\(--color-danger\)[^}]*color:\s*var\(--color-danger\)/);
  assert.match(styles, /\.danger-button\s*\{\s*color:\s*var\(--color-danger\)/, '遗留危险文字按钮改用危险色令牌');
});
