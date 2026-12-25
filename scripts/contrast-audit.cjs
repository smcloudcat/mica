#!/usr/bin/env node
/* 对比度复算（B1 登记，B6 收口）：从 src/tokens.css 读语义色，按 WCAG 2.x 相对亮度算关键配对。
   用法：node scripts/contrast-audit.cjs [--check]
   - 默认：打印 Markdown 表（供评审报告与验收记录引用）；
   - --check：23 对登记配色必须全部达到阈值。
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

/* 登记表（B1 划定 23 对；B6 已全部收口，无待办项）。
   min 为阈值；带 base 的半透明底先叠加到实底再计算。 */
const PAIRS = [
  { theme: 'light', label: '正文 / 页面底色', fg: '--color-text', bg: '--color-bg', min: 4.5 },
  { theme: 'light', label: '正文 / 卡片实底', fg: '--color-text', bg: '--color-solid', min: 4.5 },
  { theme: 'light', label: '次级文字 / 页面底色', fg: '--color-text-secondary', bg: '--color-bg', min: 4.5 },
  { theme: 'light', label: '次级文字 / 卡片实底', fg: '--color-text-secondary', bg: '--color-solid', min: 4.5 },
  { theme: 'light', label: '辅助文字 / 页面底色', fg: '--color-text-muted', bg: '--color-bg', min: 4.5 },
  { theme: 'light', label: '主按钮文字 / 强调底', fg: '--color-on-accent', bg: '--color-accent', min: 4.5 },
  { theme: 'light', label: '焦点环 / 页面底色', fg: '--color-focus', bg: '--color-bg', min: 3 },
  { theme: 'light', label: '成功文字 / 卡片实底', fg: '--color-success', bg: '--color-solid', min: 4.5 },
  { theme: 'light', label: '成功文字 / 成功底色', fg: '--color-success', bg: '--color-success-soft', min: 4.5 },
  { theme: 'light', label: '错误文字 / 卡片实底', fg: '--color-danger', bg: '--color-solid', min: 4.5 },
  { theme: 'light', label: '错误文字 / 错误底色', fg: '--color-danger', bg: '--color-danger-soft', min: 4.5 },
  { theme: 'light', label: '危险按钮文字 / 危险按钮底', fg: '--color-danger', bg: '--color-danger-soft', min: 4.5 },
  { theme: 'dark', label: '正文 / 页面底色', fg: '--color-text', bg: '--color-bg', min: 4.5 },
  { theme: 'dark', label: '正文 / 卡片实底', fg: '--color-text', bg: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '次级文字 / 卡片实底', fg: '--color-text-secondary', bg: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '辅助文字 / 卡片实底', fg: '--color-text-muted', bg: '--color-solid', min: 4.5 },
  { theme: 'dark', label: '主按钮文字 / 强调底', fg: '--color-on-accent', bg: '--color-accent', min: 4.5 },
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
    // 两主题可能不同值的令牌都要在两块里定义；缺省时仍回落到浅色定义，方便增量调试
    const t = { ...tokens.light, ...tokens[pair.theme] };
    const fg = resolve(t, pair.fg);
    const bg = resolve(t, pair.bg, pair.base);
    const value = ratio(fg, bg);
    return { ...pair, value, pass: value >= pair.min };
  });
}

function formatTable(rows) {
  const lines = [
    '| 主题 | 配对 | 当前比值 | 阈值 | 判定 |',
    '| --- | --- | ---: | ---: | --- |',
  ];
  for (const row of rows) {
    lines.push(`| ${row.theme === 'light' ? '浅色' : '深色'} | ${row.label} | ${row.value.toFixed(2)}:1 | ${row.min}:1 | ${row.pass ? '通过' : '未达标'} |`);
  }
  return lines.join('\n');
}

function check(rows) {
  const errors = [];
  for (const row of rows) {
    if (!row.pass) errors.push(`${row.theme} ${row.label} 实测 ${row.value.toFixed(2)}:1 < ${row.min}:1`);
  }
  return errors;
}

if (require.main === module) {
  const rows = audit();
  if (process.argv.includes('--check')) {
    const errors = check(rows);
    if (errors.length) {
      console.error('对比度校验失败：\n- ' + errors.join('\n- '));
      process.exit(1);
    }
    console.log(`对比度校验通过：${rows.length} 对全部达标（B6 已收口，无待办项）。`);
  } else {
    console.log(formatTable(rows));
    console.log(`\n合计 ${rows.length} 对：${rows.filter(r => r.pass).length} 对达标，${rows.filter(r => !r.pass).length} 对未达标。`);
  }
}

module.exports = { readTokens, parseColor, ratio, audit, check, formatTable };
