const { domain } = require('./adblock.cjs');

const AUTO_SLEEP_MINUTES = [5, 15, 30, 60];
const MAX_ALLOW = 256;

function allowList(values) {
  if (values === undefined || values === null) return [];
  if (!Array.isArray(values) || values.length > MAX_ALLOW)
    throw new Error(`不休眠网站最多 ${MAX_ALLOW} 条`);
  const set = new Set();
  for (const [i, raw] of values.entries()) {
    const host = domain(raw);
    if (!host) throw new Error(`不休眠网站第 ${i + 1} 条无效，请填写纯域名`);
    set.add(host);
  }
  return [...set];
}

function allows(url, allow) {
  if (!Array.isArray(allow) || !allow.length) return false;
  let host;
  try { host = domain(new URL(url).hostname); } catch { return false; }
  if (!host) return false;
  let candidate = host;
  while (candidate.includes('.')) {
    if (allow.includes(candidate)) return true;
    candidate = candidate.slice(candidate.indexOf('.') + 1);
  }
  return allow.includes(candidate);
}

function dueForAutoSleep(tab, activeId, now, settings) {
  if (!settings?.autoSleep) return false;
  if (!tab || tab.id === activeId || tab.isPrivate || tab.pinned || tab.restored) return false;
  if (!tab.view || tab.loading || tab.error) return false;
  if (!/^https?:\/\//i.test(String(tab.url || ''))) return false;
  if (!Number.isFinite(tab.lastActiveAt) || tab.lastActiveAt <= 0 || now - tab.lastActiveAt < settings.autoSleepMinutes * 60000) return false;
  return !allows(tab.url, settings.sleepAllow || []);
}

module.exports = { AUTO_SLEEP_MINUTES, allowList, allows, dueForAutoSleep };
