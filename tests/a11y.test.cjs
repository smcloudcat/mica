const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');

const root = path.join(__dirname, '..');
const read = file => fs.readFileSync(path.join(root, file), 'utf8');
const tsxFiles = fs.readdirSync(path.join(root, 'src')).filter(name => name.endsWith('.tsx'));

test('focus ring covers native controls, links and ARIA widgets', () => {
  const css = read('src/styles.css');
  const rule = css.match(/([^{}]*:focus-visible[^{}]*)\{([^}]*)\}/);
  assert.ok(rule, '缺少全局焦点环规则');
  for (const selector of ['button:focus-visible', 'input:focus-visible', 'textarea:focus-visible', 'select:focus-visible', 'a:focus-visible', '[role="button"]:focus-visible', '[role="tab"]:focus-visible', '[role="switch"]:focus-visible']) {
    assert.ok(rule[1].includes(selector), '焦点环缺少 ' + selector);
  }
  assert.match(rule[2], /outline:\s*2px solid var\(--color-focus\)/, '焦点环必须是 2px 实线且用令牌');
});

test('reduced motion disables transitions and animations globally', () => {
  const css = read('src/styles.css');
  assert.match(css, /@media \(prefers-reduced-motion: reduce\)\s*\{\s*\*\s*\{[^}]*transition:\s*none\s*!important[^}]*animation:\s*none\s*!important/s);
  const ui = read('src/ui/ui.css');
  assert.match(ui, /@media \(prefers-reduced-motion: reduce\)\s*\{\s*\.ui-btn-spinner/);
  assert.match(ui, /prefers-reduced-motion: reduce[\s\S]*\.ui-slow-track i\s*\{[^}]*animation:\s*none/);
});

test('every icon-only button component carries an accessible label', () => {
  const missing = [];
  for (const file of tsxFiles) {
    const source = read('src/' + file);
    for (const match of source.matchAll(/<IconButton\b([\s\S]*?)>/g)) {
      if (!/\blabel\s*=/.test(match[1])) missing.push(`${file}:${source.slice(0, match.index).split('\n').length}`);
    }
    for (const match of source.matchAll(/<(?:button|Button)\b([\s\S]*?)role="switch"([\s\S]*?)>/g)) {
      const attrs = match[1] + match[2];
      if (!/aria-label(?:ledby)?\s*=/.test(attrs)) missing.push(`${file}:${source.slice(0, match.index).split('\n').length} (switch)`);
    }
  }
  assert.deepEqual(missing, [], '可访问名称缺失：' + missing.join(', '));
});

test('touch targets: switches, segmented controls and about links meet 36/48 tokens', () => {
  const styles = read('src/styles.css');
  assert.match(styles, /\.toggle\s*\{[^}]*height:\s*var\(--touch-windows\)/);
  assert.match(styles, /\.platform-android \.toggle\s*\{[^}]*height:\s*var\(--touch-android\)/);
  assert.match(styles, /\.toggle::before\s*\{[^}]*width:\s*38px[^}]*height:\s*24px/s, '轨道保持 38×24 视觉尺寸');
  const panels = read('src/panels.css');
  assert.match(panels, /\.settings-panel \.segmented button\s*\{[^}]*min-height:\s*var\(--touch-windows\)/);
  assert.match(panels, /\.platform-android \.settings-panel \.segmented button\s*\{[^}]*min-height:\s*var\(--touch-android\)/);
  assert.match(panels, /data-section="about"\] \.about-links button\s*\{[^}]*min-height:\s*var\(--touch-windows\)/);
  assert.match(panels, /\.platform-android [^{]*about-links button\s*\{[^}]*min-height:\s*var\(--touch-android\)/);
});

test('layout files keep zero color literals outside the registered legacy sheet', () => {
  for (const file of ['src/ui/ui.css', 'src/panels.css', 'src/android-shell.css', 'src/appearance.css']) {
    const css = read(file).replace(/\/\*[\s\S]*?\*\//g, '');
    const literals = css.match(/#[0-9a-fA-F]{3,8}\b|rgba?\([^)]*\)|hsla?\([^)]*\)/g) || [];
    assert.deepEqual(literals, [], file + ' 出现色值字面量');
  }
});
