#!/usr/bin/env node
/* 对比度复算（B1）：从 src/tokens.css 读语义色，按 WCAG 2.x 相对亮度算关键配对。
   用法：node scripts/contrast-audit.cjs [--check]
   - 默认：打印 Markdown 表（供评审报告与验收记录引用）；
   - --check：按登记表校验——标 pass 的必须达标，标 pending 的必须仍低于阈值且目标值可达标。
   阈值：正文 / 次级文字 ≥ 4.5:1；大字、焦点环、必要图形 ≥ 3:1。 */
'use strict';
const fs = require('node:fs');
const path = require('node:path');

const TOKENS_PATH = path.join(__dirname, '..', 'src', 'tokens.css');

function stripComments(css) {
  return css.replace(/\/\*[\s\S]*?\*\//g, '');
}

function readBlock(css, header) {
  const start = css.indexOf(header);
  if (start < 0) return '';
  const open = css.indexOf('{', start);
  const close = css.indexOf('}', open);
  return close < 0 ? '' : css.slice(open + 1, close);
}

function parseDecls(body) {
  const out = {};
  for (const part of body.split(';')) {
    const m = part.match(/^\s*(--[\w-]+)\s*:\s*(.+?)\s*$/);
    if (m) out[m[1]] = m[2].replace(/\s+/g, ' ').trim();
  }
  return out;
}

function readTokens() {
  const css = stripComments(fs.readFileSync(TOKENS_PATH, 'utf8'));
  return {
    light: parseDecls(readBlock(css, ':root {')),
    dark: parseDecls(readBlock(css, ':root[data-theme="dark"] {')),
  };
}

function parseColor(value) {
  if (typeof value !== 'string') return null;
  const v = value.trim().toLowerCase();
  if (v.startsWith('#')) {
    let h = v.slice(1);
    if (h.length === 3 || h.length === 4) h = h.split('').map(c => c + c).join('');
    if (h.length !== 6 && h.length !== 8) return null;
    const n = i => parseInt(h.slice(i, i + 2), 16);
    return { r: n(0), g: n(2), b: n(4), a: h.length === 8 ? n(6) / 255 : 1 };
  }
  const m = v.match(/^rgba?\(\s*([\d.]+)\s*,\s*([\d.]+)\s*,\s*([\d.]+)\s*(?:,\s*([\d.]+)\s*)?\)$/);
  if (!m) return null;
  return { r: +m[1], g: +m[2], b: +m[3], a: m[4] === undefined ? 1 : +m[4] };
}

function over(fg, bg) {
  const a = fg.a;
  return { r: fg.r * a + bg.r * (1 - a), g: fg.g * a + bg.g * (1 - a), b: fg.b * a + bg.b * (1 - a), a: 1 };
}

function luminance({ r, g, b }) {
  const f = c => {
    const s = c / 255;
    return s <= 0.03928 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
  };
  return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
}

function ratio(fg, bg) {
  const l1 = luminance(fg);
  const l2 = luminance(bg);
  const hi = Math.max(l1, l2);
  const lo = Math.min(l1, l2);
  return (hi + 0.05) / (lo + 0.05);
}

function resolve(tokens, name, base) {
  let color = parseColor(tokens[name]);
  if (!color) throw new Error(`token not found or not a color: ${name}`);
  if (color.a < 1) {
    if (!base) throw new Error(`translucent token needs a base: ${name}`);
    color = over(color, parseColor(tokens[base]));
  }
  return color;
}

/* 登记表：min 为阈值；pending 表示 B1 等价替换阶段保留的已知欠账，target 为 B6 收口时的替换取值（fg 或 bg 侧） */
const PAIRS = [
  { theme: 'light', label: '正文 / 页面底色', fg: '--color-text', bg: '--color-bg', min: 4.5 },
  { theme: 'light', label: '正文 / 卡片实底', fg: '--color-text', bg: '--color-solid', min: 4.5 },
  { theme: 'light', label: '次级文字 / 页面底色', fg: '--color-text-secondary', bg: '--color-bg', min: 4.5, pending: { fgTarget: '#59687c' } },
  { theme: 'light', label: '次级文字 / 卡片实底', fg: '--color-text-secondary', bg: '--color-solid', min: 4.5, pending: { fgTarget: '#59687c' } },
  { theme: 'light', label: '辅助文字 / 页面底色', fg: '--color-text-muted', bg: '--color-bg', min: 4.5, pending: { fgTarget: '#636d7d' } },
  { theme: 'light', label: '主按钮文字 / 强调底', fg: '--color-on-accent', bg: '--color-accent', min: 4.5, pending: { bgTarget: '#526f98' } },
  { theme: 'light', label: '焦点环 / 页面底色', fg: '--color-focus', bg: '--color-bg', min: 3, pending: { fgTarget: '#526f98' } },
  { theme: 'light', label: '成功文字 / 卡片实底', fg: '--color-success', bg: '--color-solid', min: 4.5 },
  { theme: 'light', label: '成功文字 / 成功底色', fg: '--color-success', bg: '--color-success-soft', min: 4.5 },
  { theme: 'light', label: '错误文字 / 卡片实底', fg: '--color-danger', bg: '--color-solid', min: 4.5 },
  { theme: 'light', label: '错误文字 / 错误底色', fg: '--color-danger', bg: '--color-danger-soft', min: 4.5 },
  { theme: 'light', label: '危险按钮文字 / 危险按钮底', fg: '--color-danger', bg: '--color-danger-soft', min: 4.5 },
  { theme: 'dark', label: '正文 / 页面底色', fg: '--color-text', bg: '--color-bg', min: 4.5 },
  { theme: 'dark', label: '正文 / 卡片实底', fg: '--color-text', bg: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '次级文字 / 卡片实底', fg: '--color-text-secondary', bg: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '辅助文字 / 卡片实底', fg: '--color-text-muted', bg: '--color-solid', min: 4.5, pending: { fgTarget: '#9baac0' } },
  { theme: 'dark', label: '主按钮文字 / 强调底', fg: '--color-on-accent', bg: '--color-accent', min: 4.5, pending: { fgTarget: '#202630' } },
  { theme: 'dark', label: '焦点环 / 页面底色', fg: '--color-focus', bg: '--color-bg', min: 3 },
  { theme: 'dark', label: '成功文字 / 卡片实底', fg: '--color-success', bg: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '成功文字 / 成功底色', fg: '--color-success', bg: '--color-success-soft', base: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '错误文字 / 卡片实底', fg: '--color-danger', bg: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '错误文字 / 错误底色', fg: '--color-danger', bg: '--color-danger-soft', base: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '危险按钮文字 / 危险按钮底', fg: '--color-danger', bg: '--color-danger-soft', base: '--color-solid', min: 4.5 },
];

function audit() {
  const tokens = readTokens();
  return PAIRS.map(pair => {
    // 两主题同值的令牌（如 --color-focus / --color-on-accent）只写在 :root，深色查表时回落到浅色定义
    const t = { ...tokens.light, ...tokens[pair.theme] };
    const fg = resolve(t, pair.fg);
    const bg = resolve(t, pair.bg, pair.base);
    const value = ratio(fg, bg);
    const pass = value >= pair.min;
    let targetRatio = null;
    if (pair.pending) {
      const fg2 = pair.pending.fgTarget ? parseColor(pair.pending.fgTarget) : fg;
      const bg2 = pair.pending.bgTarget ? parseColor(pair.pending.bgTarget) : bg;
      targetRatio = ratio(fg2, bg2);
    }
    return { ...pair, value, pass, targetRatio };
  });
}

function formatTable(rows) {
  const lines = [
    '| 主题 | 配对 | 当前比值 | 阈值 | 判定 | B6 目标值 | 目标比值 |',
    '| --- | --- | ---: | ---: | --- | --- | ---: |',
  ];
  for (const row of rows) {
    const target = row.pending
      ? [row.pending.fgTarget ? `前景 ${row.pending.fgTarget}` : '', row.pending.bgTarget ? `底色 ${row.pending.bgTarget}` : ''].filter(Boolean).join('，')
      : '—';
    lines.push(`| ${row.theme === 'light' ? '浅色' : '深色'} | ${row.label} | ${row.value.toFixed(2)}:1 | ${row.min}:1 | ${row.pass ? '通过' : '待 B6'} | ${target} | ${row.targetRatio ? row.targetRatio.toFixed(2) + ':1' : '—'} |`);
  }
  return lines.join('\n');
}

function check(rows) {
  const errors = [];
  for (const row of rows) {
    const name = `${row.theme} ${row.label}`;
    if (!row.pending && !row.pass) errors.push(`${name} 标为通过，但实测 ${row.value.toFixed(2)}:1 < ${row.min}:1`);
    if (row.pending && row.pass) errors.push(`${name} 已达标（${row.value.toFixed(2)}:1），请从 pending 移出并更新登记表`);
    if (row.pending && !(row.targetRatio >= row.min)) errors.push(`${name} 的 B6 目标值不达标（${row.targetRatio?.toFixed(2)}:1 < ${row.min}:1）`);
  }
  return errors;
}

if (require.main === module) {
  const rows = audit();
  if (process.argv.includes('--check')) {
    const errors = check(rows);
    if (errors.length) {
      console.error('对比度登记表校验失败：\n- ' + errors.join('\n- '));
      process.exit(1);
    }
    const pending = rows.filter(r => r.pending).length;
    console.log(`对比度登记表校验通过：${rows.length} 对，${rows.length - pending} 对达标，${pending} 对登记为 B6 待收口。`);
  } else {
    console.log(formatTable(rows));
    console.log(`\n合计 ${rows.length} 对：${rows.filter(r => r.pass).length} 对达标，${rows.filter(r => r.pending).length} 对登记为 B6 待收口。`);
  }
}

module.exports = { readTokens, parseColor, ratio, audit, check, formatTable };
