const builtIn = require('./rules/ad-domains.json');
const MAX_RULES = 256;
const LABEL = /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/;

function domain(raw) {
  if (typeof raw !== 'string' || raw.length > 254 || /[^A-Za-z0-9.-]/.test(raw)) return '';
  const host = raw.toLowerCase().replace(/\.$/, '');
  const labels = host.split('.');
  return host.length <= 253 && labels.length > 1 && labels.every(x => LABEL.test(x)) &&
    /[a-z]/.test(labels.at(-1)) ? host : '';
}
function list(values, label) {
  if (!Array.isArray(values) || values.length > MAX_RULES) throw new Error(`${label}最多 ${MAX_RULES} 条`);
  const set = new Set();
  for (const [i, raw] of values.entries()) {
    const host = domain(raw);
    if (!host) throw new Error(`${label}第 ${i+1} 条无效，请填写纯域名，不含协议、路径、端口或通配符`);
    set.add(host);
  }
  return [...set];
}
// Built-in rules ship with the app and are generated/validated at build time; they are not capped at 256.
function builtInList(values) {
  if (!Array.isArray(values)) throw new Error('内置规则必须为域名列表');
  const set = new Set();
  for (const [i, raw] of values.entries()) {
    const host = domain(raw);
    if (!host) throw new Error(`内置规则第 ${i+1} 条无效`);
    set.add(host);
  }
  return [...set];
}
const defaults = builtInList(builtIn);
function compileAdBlock(value = { enabled: true, custom: [], allow: [] }) {
  if (typeof value?.enabled !== 'boolean') throw new Error('广告拦截开关必须为布尔值');
  const { enabled } = value;
  const custom = list(value.custom, '自定义拦截');
  const allow = list(value.allow, '网站白名单');
  const denied = new Set([...defaults, ...custom]), allowed = new Set(allow);
  return {
    settings: { enabled, custom, allow },
    builtIn: defaults.length,
    // Exceptions apply only to the top-level host, never the referrer or an iframe.
    blocks(top, resource, mainFrame = false, pausedHost = '') {
      if (!enabled || mainFrame) return false;
      const site = domain(top);
      if (site && (site === pausedHost || allowed.has(site))) return false;
      let candidate = domain(resource);
      while (candidate.includes('.')) {
        if (denied.has(candidate)) return true;
        candidate = candidate.slice(candidate.indexOf('.') + 1);
      }
      return false;
    },
  };
}
module.exports = { compileAdBlock, domain, builtInList };
