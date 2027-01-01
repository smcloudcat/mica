const { randomUUID } = require('node:crypto');
const { credentialOrigin: origin } = require('../shared/credentials.cjs');
class CredentialSubmissions {
  constructor(clock = Date.now) { this.pending = new Map(); this.timers = new Map(); this.clock = clock; }
  clear(tab) {
    if (tab) { clearTimeout(this.timers.get(tab.id)); this.timers.delete(tab.id); this.pending.delete(tab.id); }
    else { for (const timer of this.timers.values()) clearTimeout(timer); this.timers.clear(); this.pending.clear(); }
  }
  receive(tab, value) {
    if (!tab || tab.isPrivate || !value || value.url !== tab.url || !origin(value.url) ||
        !['login', 'register'].includes(value.kind) || typeof value.username !== 'string' || !value.username.trim() ||
        value.username.length > 200 || typeof value.password !== 'string' || !value.password || value.password.length > 512 ||
        /[\u0000-\u001f\u007f-\u009f]/.test(value.username + value.password)) return false;
    this.clear(tab);
    this.pending.set(tab.id, { id: randomUUID(), origin: origin(value.url), username: value.username.trim(), password: value.password,
      kind: value.kind, created: this.clock() });
    const id = tab.id, timer = setTimeout(() => this.clear({id}), 90000);
    timer.unref?.(); this.timers.set(id, timer);
    return true;
  }
  get(tab) {
    const value = this.pending.get(tab?.id);
    if (!value || tab.isPrivate || value.origin !== origin(tab.url) || this.clock() - value.created >= 90000) { this.clear(tab); return null; }
    return value;
  }
  status(tab, rows, formPresent, failed) {
    const value = this.get(tab);
    if (!value) return null;
    const matches = rows.filter(row => origin(row.url) === value.origin && row.username === value.username);
    if (failed || matches.some(row => row.password === value.password)) { this.clear(tab); return null; }
    if (formPresent || this.clock() - value.created < 600 || matches.length > 1) return null;
    return { id: value.id, origin: value.origin, username: value.username, kind: value.kind, previousId: matches[0]?.id };
  }
  confirm(tab, id, rows) {
    const value = this.get(tab);
    if (!value || value.id !== id) throw new Error('保存提示已失效，请重新登录或在密码本中手动添加');
    const matches = rows.filter(row => origin(row.url) === value.origin && row.username === value.username);
    if (matches.length > 1) throw new Error('存在多条同名记录，请在密码本中选择更新');
    return { ...matches[0], url: matches[0]?.url ?? value.origin + '/', label: matches[0]?.label ?? new URL(value.origin).host,
      username: value.username, password: value.password };
  }
}
module.exports = { CredentialSubmissions, origin };
