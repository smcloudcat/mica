const fs = require('node:fs');
const path = require('node:path');
const { randomUUID } = require('node:crypto');
const { isIP } = require('node:net');
const { aiBody, aiResult, DEFAULTS } = require('../shared/translation-settings.cjs');
const { NativeActionError, encodeActionError } = require('../shared/action-errors.cjs');

const program = fs.readFileSync(path.join(__dirname, '../shared/translation-page.js'), 'utf8');
const ENDPOINT = 'https://translate.googleapis.com/translate_a/single?client=gtx&dt=t';
const LANGUAGES = ['zh-CN', 'zh-TW', 'en', 'ja', 'ko', 'fr', 'de', 'es', 'ru', 'pt', 'ar'];
const LIMITS = { segments: 160, characters: 40000, segment: 1200, response: 131072, translated: 6000 };

function options(url, payload) {
  let value;
  try { if (typeof url !== 'string' || url.length > 8192) throw new Error(); value = new URL(url); } catch { throw new Error('只能翻译公开的 HTTPS 网页'); }
  const host = value.hostname;
  if (value.protocol !== 'https:' || value.username || value.password || !host.includes('.') || host.endsWith('.') ||
      isIP(host) || host.includes(':') || /(?:^|\.)(?:localhost|local|internal|home|lan|test|invalid|example|localdomain|onion|arpa|corp|private|intranet|alt)$/.test(host) ||
      /(?:^|\.)appassets\.androidplatform\.net$/.test(host)) throw new Error('只能翻译公开的 HTTPS 网页');
  if (payload.confirmed !== true) throw new Error('请先确认将网页文本发送至所选翻译服务');
  if (!LANGUAGES.includes(payload.target) || !['bilingual', 'translated'].includes(payload.mode) ||
      !['page', 'selection'].includes(payload.scope)) throw new Error('翻译语言或模式无效');
  return { target: payload.target, mode: payload.mode, scope: payload.scope };
}
function texts(value) {
  if (!value || !Array.isArray(value.texts) || value.texts.length > LIMITS.segments || typeof value.truncated !== 'boolean' ||
      value.texts.some(text => typeof text !== 'string' || !text.trim() || text.length > LIMITS.segment) ||
      value.texts.reduce((n, text) => n + text.length, 0) > LIMITS.characters) throw new NativeActionError('INVALID_INPUT', '网页返回的翻译内容无效或过长');
  return value;
}
function result(raw) {
  if (typeof raw !== 'string' || Buffer.byteLength(raw) > LIMITS.response) throw new NativeActionError('CAPACITY_EXCEEDED', '翻译服务响应过长');
  let value;
  try { value = JSON.parse(raw); } catch { throw new NativeActionError('INVALID_INPUT', '翻译服务返回了无效内容'); }
  if (!Array.isArray(value) || !Array.isArray(value[0]) || !value[0].length || value[0].length > 300 ||
      value[0].some(row => !Array.isArray(row) || typeof row[0] !== 'string')) throw new NativeActionError('INVALID_INPUT', '翻译服务返回了无效内容');
  const text = value[0].map(row => row[0]).join('');
  if (!text.trim() || text.length > LIMITS.translated) throw new NativeActionError('INVALID_INPUT', '译文为空或过长');
  return text;
}
async function request(session, text, target, signal, service = DEFAULTS) {
  const ai = service.provider === 'ai';
  const response = await session.fetch(ai ? service.endpoint : ENDPOINT, {
    method: 'POST', redirect: 'error', credentials: 'omit', cache: 'no-store', signal,
    headers: { 'Content-Type': ai ? 'application/json' : 'application/x-www-form-urlencoded;charset=UTF-8', Accept: 'application/json',
      ...(ai && service.apiKey ? { Authorization: `Bearer ${service.apiKey}` } : {}) },
    body: ai ? JSON.stringify(aiBody(text, target, service.model)) : new URLSearchParams({ sl: 'auto', tl: target, q: text }).toString(),
  }).catch(error => {
    if (signal.aborted && signal.reason instanceof NativeActionError) throw signal.reason;
    if (error instanceof NativeActionError) throw error;
    throw new NativeActionError(error?.name === 'TimeoutError' || error?.code === 'ETIMEDOUT' ? 'TIMEOUT' : 'NETWORK_FAILED');
  });
  if (!response.ok || !response.body || Number(response.headers.get('content-length') || 0) > LIMITS.response) {
    await response.body?.cancel().catch(() => {});
    throw new NativeActionError([401, 403].includes(response.status) ? 'PERMISSION_DENIED' :
      response.status === 429 || Number(response.headers.get('content-length') || 0) > LIMITS.response
        ? 'CAPACITY_EXCEEDED' : 'NETWORK_FAILED');
  }
  const reader = response.body.getReader(), chunks = [];
  let size = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > LIMITS.response) throw new NativeActionError('CAPACITY_EXCEEDED', '翻译服务响应过长');
      chunks.push(Buffer.from(value));
    }
  } catch (error) {
    if (signal.aborted && signal.reason instanceof NativeActionError) throw signal.reason;
    throw error instanceof NativeActionError ? error : new NativeActionError('NETWORK_FAILED');
  } finally { await reader.cancel().catch(() => {}); }
  const raw = Buffer.concat(chunks, size).toString('utf8');
  if (!ai) return result(raw);
  let data;
  try { data = JSON.parse(raw); return aiResult(data); }
  catch { throw new NativeActionError('INVALID_INPUT', 'AI 翻译响应无效'); }
}

class Translations {
  constructor(fetchText) { this.jobs = new Map(); this.pending = new Set(); this.epochs = new Map(); this.fetchText = fetchText; }
  status(tab) {
    const job = this.jobs.get(tab.id);
    if (!job || job.document !== tab.documentRevision || job.url !== tab.url) return { status: 'idle' };
    const { status, completed, total, applied, truncated, scope, target, mode, error, text } = job;
    return { status, completed, total, applied, truncated, scope, target, mode, error, text };
  }
  cancel(tab, forget = false) {
    if (!tab) return;
    this.epochs.set(tab.id, (this.epochs.get(tab.id) || 0) + 1);
    const job = this.jobs.get(tab.id);
    if (forget) this.epochs.delete(tab.id);
    if (!job) return;
    if (['collecting', 'translating'].includes(job.status) || this.pending.has(tab.id)) job.status = 'cancelled';
    for (const controller of job.controllers) controller.abort();
    job.controllers.clear();
    if (forget) this.jobs.delete(tab.id);
  }
  cancelAll() { for (const id of new Set([...this.jobs.keys(), ...this.pending])) this.cancel({ id }); }
  async run(wc, command) {
    let timer;
    try {
      return await Promise.race([
        wc.executeJavaScriptInIsolatedWorld(618, [{ code: `(${program})(${JSON.stringify(command)})` }]),
        new Promise((_, reject) => { timer = setTimeout(() => reject(new NativeActionError('TIMEOUT', '网页处理超时')), 15000); }),
      ]);
    } catch (error) { throw error instanceof NativeActionError ? error : new NativeActionError('BRIDGE_UNAVAILABLE', '无法处理当前网页，请重试'); }
    finally { clearTimeout(timer); }
  }
  async exclusive(tab, operation) {
    if (this.pending.has(tab.id)) throw new Error('翻译操作正在处理，请稍后重试');
    this.pending.add(tab.id);
    try { return await operation(); } finally { this.pending.delete(tab.id); }
  }
  restore(tab, wc, isCurrent) { return this.exclusive(tab, () => this.restorePage(tab, wc, isCurrent)); }
  async restorePage(tab, wc, isCurrent) {
    const job = this.jobs.get(tab.id);
    this.cancel(tab);
    if (job && job.document === tab.documentRevision && job.url === tab.url) {
      const restored = await this.run(wc, { operation: 'restore', id: job.id });
      if (!isCurrent()) throw new NativeActionError('STALE_DOCUMENT', '网页已变化，请重新操作');
      if (typeof restored !== 'boolean' || !restored && (job.applied > 0 || job.unconfirmedApply))
        throw new NativeActionError('INVALID_INPUT', '原文恢复回执无效');
    }
    this.jobs.delete(tab.id);
    return { status: 'idle' };
  }
  start(tab, wc, payload, isCurrent, service = DEFAULTS) {
    const settings = options(tab.url, payload);
    return this.exclusive(tab, async () => {
      const restoring = this.restorePage(tab, wc, isCurrent), epoch = this.epochs.get(tab.id);
      await restoring;
      if (!isCurrent() || this.epochs.get(tab.id) !== epoch) throw new NativeActionError('STALE_DOCUMENT', '网页或网络已变化，或翻译已取消，请重新确认');
      const job = { ...settings, service: { ...service }, id: randomUUID(), document: tab.documentRevision, url: tab.url, status: 'collecting',
        total: 0, completed: 0, applied: 0, truncated: false, unconfirmedApply: 0, controllers: new Set() };
      this.jobs.set(tab.id, job);
      void this.work(tab, wc, job, isCurrent);
      return this.status(tab);
    });
  }
  async work(tab, wc, job, isCurrent) {
    const valid = () => this.jobs.get(tab.id) === job && ['collecting', 'translating'].includes(job.status) && isCurrent();
    try {
      const extracted = texts(await this.run(wc, { operation: 'collect', id: job.id, target: job.target, mode: job.mode, scope: job.scope }));
      if (!valid()) { if (this.jobs.get(tab.id) === job) this.cancel(tab); return; }
      job.truncated = extracted.truncated;
      if (!extracted.texts.length) throw new NativeActionError('INVALID_INPUT', job.scope === 'selection' ? '请先在正文中选中文字（不包含表单或代码）' : '本页没有可翻译的正文');
      const groups = new Map();
      extracted.texts.forEach((text, index) => { const indexes = groups.get(text) || []; indexes.push(index); groups.set(text, indexes); });
      const queue = Array.from(groups, ([text, indexes]) => ({ text, indexes }));
      job.total = extracted.texts.length;
      job.status = 'translating';
      const worker = async () => {
        while (queue.length && valid()) {
          const item = queue.shift(), controller = new AbortController();
          job.controllers.add(controller);
          const timeout = setTimeout(() => controller.abort(new NativeActionError('TIMEOUT')), job.service.provider === 'ai' ? 60000 : 20000);
          let translated;
          try { translated = await this.fetchText(item.text, job.target, controller.signal, job.service); }
          catch (error) { throw controller.signal.aborted && controller.signal.reason instanceof NativeActionError ? controller.signal.reason : error; }
          finally { clearTimeout(timeout); job.controllers.delete(controller); }
          if (!valid()) return;
          if (job.scope === 'selection') job.text = translated;
          else {
            job.unconfirmedApply++;
            const applied = await this.run(wc, { operation: 'apply', id: job.id,
              entries: item.indexes.map(index => ({ index, text: translated })) });
            if (!valid()) return;
            if (!Number.isInteger(applied) || applied < 0 || applied > item.indexes.length)
              throw new NativeActionError('INVALID_INPUT', '网页写回回执无效');
            job.unconfirmedApply--;
            job.applied += applied;
          }
          job.completed += item.indexes.length;
        }
      };
      await Promise.all([worker(), worker()]);
      if (valid()) job.status = 'done';
      else if (this.jobs.get(tab.id) === job && ['collecting', 'translating'].includes(job.status)) this.cancel(tab);
    } catch (error) {
      if (!valid()) { if (this.jobs.get(tab.id) === job) this.cancel(tab); return; }
      job.status = 'error';
      job.error = encodeActionError(error);
      for (const controller of job.controllers) controller.abort();
      job.controllers.clear();
    }
  }
}
module.exports = { Translations, options, texts, result, request, ENDPOINT, LANGUAGES, LIMITS };
