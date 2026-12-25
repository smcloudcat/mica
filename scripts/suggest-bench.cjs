#!/usr/bin/env node
/* 06 节合成数据微基准：重跑三档高命中联想、无命中与 JSON 编码。
   方法沿用评审报告：1 个首页标签、唯一示例 URL、中文标题和合成时间；
   检索「讲义」命中全部，与 xyz123 无命中比较；每档每函数预热 10 次、采样 100 次。
   只测 suggestions 与 JSON.stringify 的纯函数耗时，不含 IPC、磁盘、GC 波动或 React 绘制。 */
const fs = require('fs');
const path = require('path');
const ts = require('typescript');

const root = path.join(__dirname, '..');
// MICA_BENCH_LIB 可指向另一份 library.ts（如上一提交），用于同机 A/B 对照。
const libraryPath = process.env.MICA_BENCH_LIB ? path.resolve(process.env.MICA_BENCH_LIB) : path.join(root, 'src/library.ts');
const source = fs.readFileSync(libraryPath, 'utf8');
const js = ts.transpileModule(source, {
  fileName: 'library.ts',
  compilerOptions: { target: ts.ScriptTarget.ES2022, module: ts.ModuleKind.CommonJS },
}).outputText;
const libraryExports = {};
new Function('exports', 'require', js)(libraryExports, name => {
  if (name.startsWith('.')) return require(path.resolve(root, 'src', name));
  return require(name);
});
const { suggestions } = libraryExports;

const TIERS = [
  { bookmarks: 100, history: 200, queries: 50 },
  { bookmarks: 2000, history: 2000, queries: 500 },
  { bookmarks: 2000, history: 5000, queries: 500 },
];
const WARMUP = 10;
const SAMPLES = 100;
const BASE_TIME = Date.UTC(2026, 11, 20, 8, 0, 0);

function buildData(tier) {
  const bookmarks = Array.from({ length: tier.bookmarks }, (_, i) => ({
    url: `https://notes.example.org/notes/bookmark/${i}`,
    title: `示例收藏${i + 1}：讲义 A`,
    folder: `课程${i % 5}`,
    visits: (i % 3) + 1,
    time: BASE_TIME - i * 60000,
  }));
  const history = Array.from({ length: tier.history }, (_, i) => ({
    url: `https://notes.example.org/notes/history/${i}`,
    title: `示例历史${i + 1}：讲义 A`,
    visits: (i % 5) + 1,
    time: BASE_TIME - i * 60000,
  }));
  const searchQueries = Array.from({ length: tier.queries }, (_, i) => ({
    text: `讲义${i + 1}`,
    time: BASE_TIME - i * 90000,
  }));
  const tabs = [{ id: 'home', title: '新的一页', url: 'mica://newtab' }];
  return { activeId: 'home', tabs, bookmarks, history, searchQueries, bookmarkRevision: 1, historyRevision: 1, searchQueryRevision: 1 };
}

function percentile(sorted, p) {
  if (!sorted.length) return 0;
  const index = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return sorted[index];
}

function measure(fn, input) {
  for (let i = 0; i < WARMUP; i++) fn(input);
  const times = [];
  let last;
  for (let i = 0; i < SAMPLES; i++) {
    const start = process.hrtime.bigint();
    last = fn(input);
    times.push(Number(process.hrtime.bigint() - start) / 1e6);
  }
  times.sort((a, b) => a - b);
  return { p50: percentile(times, 50), p95: percentile(times, 95), last };
}

function round(value, digits = 2) {
  return Number(value.toFixed(digits));
}

function run() {
  const rows = [];
  for (const tier of TIERS) {
    const state = buildData(tier);
    const hit = measure(query => suggestions(query, state), '讲义');
    const miss = measure(query => suggestions(query, state), 'xyz123');
    const payload = { platform: 'windows', version: '0.8.1', activeId: state.activeId, tabs: state.tabs,
      bookmarks: state.bookmarks, history: state.history, searchQueries: state.searchQueries,
      bookmarkRevision: 1, historyRevision: 1, searchQueryRevision: 1 };
    const encode = measure(doc => JSON.stringify(doc).length, payload);
    // 下载进度增量事件只含下载列表（进度、速度与 40 个速度样本），不再携带整份快照。
    const delta = [{ id: 'd1', name: 'synthetic.iso', url: 'https://downloads.example.org/synthetic.iso', total: 1073741824,
      received: 536870912, speed: 8388608, connections: 8, status: 'downloading',
      samples: Array.from({ length: 40 }, (_, i) => 8000000 + i * 1000) }];
    const deltaBytes = Buffer.byteLength(JSON.stringify({ type: 'downloads', data: delta }));
    rows.push({
      tier: `${tier.bookmarks}/${tier.history}/${tier.queries}`,
      hitP50: round(hit.p50),
      hitP95: round(hit.p95),
      missP95: round(miss.p95),
      jsonP95: round(encode.p95),
      bytes: encode.last,
      hits: hit.last.length,
      deltaBytes,
    });
  }
  return rows;
}

if (require.main === module) {
  const rows = run();
  console.log(`Mica 联想微基准 · Node ${process.version} · 预热 ${WARMUP} 次 / 采样 ${SAMPLES} 次`);
  console.log('收藏/历史/搜索词 | 命中 P50 | 命中 P95 | 无命中 P95 | JSON P95 | 样本字节 | 返回条数 | 下载增量字节');
  for (const row of rows) {
    console.log(`${row.tier} | ${row.hitP50} ms | ${row.hitP95} ms | ${row.missP95} ms | ${row.jsonP95} ms | ${row.bytes} | ${row.hits} | ${row.deltaBytes}`);
  }
  console.log('基线（0.7.2，报告 06 节）：100/200/50 → 命中 P50 0.62 / P95 1.03；2000/2000/500 → 7.88 / 9.32；2000/5000/500 → 14.51 / 16.17 ms');
}

module.exports = { run, TIERS };
