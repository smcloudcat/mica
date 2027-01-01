import { useEffect, useRef, useState } from 'react';
import { AlignLeft, ArrowLeft, Columns2, Languages, PlugZap, RotateCcw, Save, Settings2, Square } from 'lucide-react';
import { bridge, isPreview } from './bridge';
import { pageBinding } from './PageTools';
import { IconButton } from './ui/IconButton';
import { translationAllowed } from './translation-policy';
import { ActionError, actionError } from './action-errors';
import { translationStatus, translationIdle as idle, translationErrorMessage, type TranslationStatus as Status } from './translation-state';
import type { Snapshot, Tab } from './types';
import './translation.css';

type Configuration = { provider: 'google' | 'ai'; endpoint: string; model: string; hasKey: boolean; locked: boolean;
  autoTranslate: boolean; target: string; mode: 'bilingual' | 'translated' };
const languages = [['zh-CN', '简体中文'], ['zh-TW', '繁體中文'], ['en', 'English'], ['ja', '日本語'], ['ko', '한국어'],
  ['fr', 'Français'], ['de', 'Deutsch'], ['es', 'Español'], ['ru', 'Русский'], ['pt', 'Português'], ['ar', 'العربية']];
function caption(value: Status) {
  return ({ idle: '尚未翻译', collecting: '正在提取正文', translating: `正在翻译 ${value.completed ?? 0} / ${value.total ?? 0}`,
    done: '翻译完成', cancelled: '已停止翻译', error: '翻译未完成' })[value.status];
}
export function useTranslation(state: Snapshot, tab: Tab | undefined, key: string, visible = true, panelOpen = false) {
  const [refresh, setRefresh] = useState(0);
  const [foreground, setForeground] = useState(() => !document.hidden);
  const [configuration, setConfiguration] = useState<Configuration | null>(null);
  const [readyKey, setReadyKey] = useState('');
  const attempted = useRef(new Set<string>());
  const enabled = translationAllowed(tab) && !isPreview;
  type Operation = 'start' | 'restore' | 'cancel';
  const context = useRef({ key, enabled, alive: true, sequence: 0, pending: null as Operation | null });
  if (context.current.key !== key || context.current.enabled !== enabled)
    context.current = { key, enabled, alive: true, sequence: 0, pending: null };
  const owner = context.current;
  const current = () => context.current === owner && owner.alive;
  const [record, setRecord] = useState({ owner, value: idle as Status });
  const emptyControl = { pending: null as Operation | null, operationError: null as ActionError | null, statusError: null as ActionError | null };
  const [controlRecord, setControlRecord] = useState({ owner, ...emptyControl });
  const control = controlRecord.owner === owner && enabled ? controlRecord : emptyControl;
  const updateControl = (patch: Partial<typeof emptyControl>) => setControlRecord(old => ({
    ...(old.owner === owner ? old : emptyControl), ...patch, owner,
  }));
  const configurationSequence = useRef(0);
  const value = record.owner === owner && enabled ? record.value : idle;
  const setValue = (next: Status) => setRecord({ owner, value: next });
  const binding = tab ? pageBinding(state, tab) : null;
  useEffect(() => {
    owner.alive = true;
    return () => { owner.alive = false; owner.sequence++; };
  }, [key, enabled]);
  useEffect(() => {
    const changed = () => setForeground(!document.hidden);
    document.addEventListener('visibilitychange', changed);
    return () => document.removeEventListener('visibilitychange', changed);
  }, []);
  useEffect(() => {
    let alive = true;
    const sequence = ++configurationSequence.current;
    if (!isPreview) void bridge.invoke('translationSettings', {operation: 'get'}).then(value => {
      if (alive && sequence === configurationSequence.current) setConfiguration(value as Configuration);
    }).catch(() => {});
    return () => { alive = false; };
  }, []);
  useEffect(() => {
    if (!enabled || !binding || !foreground || (!visible && !panelOpen)) return;
    let alive = true;
    let timer: ReturnType<typeof setTimeout>;
    async function poll() {
      const sequence = owner.sequence;
      let working = false;
      try {
        if (owner.pending) return;
        const next = translationStatus(await bridge.invoke('translatePage', { ...binding, operation: 'status' }));
        if (!next) throw new ActionError('OPERATION_FAILED', 'translatePage');
        if (!alive || !current() || sequence !== owner.sequence) return;
        setValue(next); updateControl({ statusError: null }); setReadyKey(key);
        working = ['collecting', 'translating'].includes(next.status);
      } catch (reason) {
        if (alive && current() && sequence === owner.sequence) updateControl({ statusError: actionError(reason, 'translatePage') });
      } finally {
        if (alive && current() && (working || owner.pending)) timer = setTimeout(poll, 400);
      }
    }
    void poll();
    return () => { alive = false; clearTimeout(timer); };
  }, [key, enabled, refresh, foreground, visible, panelOpen]);
  async function command(operation: 'start' | 'restore' | 'cancel', payload: Record<string, unknown> = {}) {
    if (!current()) throw new ActionError('STALE_DOCUMENT', 'translatePage');
    if (!enabled || !binding) throw new ActionError('INVALID_INPUT', 'translatePage');
    if (owner.pending && (operation !== 'cancel' || owner.pending === 'cancel')) return value;
    const sequence = ++owner.sequence;
    owner.pending = operation;
    updateControl({ pending: operation, operationError: null });
    if (tab) attempted.current.add(JSON.stringify([tab.id, tab.url, tab.documentRevision]));
    try {
      const next = translationStatus(await bridge.invoke('translatePage', { ...binding, ...payload, operation }));
      if (!next) throw new ActionError('OPERATION_FAILED', 'translatePage');
      if (current() && sequence === owner.sequence) { setValue(next); updateControl({ statusError: null }); }
      return next;
    } catch (reason) {
      const error = actionError(reason, 'translatePage');
      if (current() && sequence === owner.sequence) updateControl({ operationError: error });
      throw error;
    } finally {
      if (current() && sequence === owner.sequence) {
        owner.pending = null; updateControl({ pending: null }); setRefresh(old => old + 1);
      }
    }
  }
  async function saveConfiguration(settings: Record<string, unknown>) {
    const sequence = ++configurationSequence.current;
    const next = await bridge.invoke('translationSettings', {operation: 'save', settings}) as Configuration;
    if (sequence === configurationSequence.current) { setConfiguration(next); setRefresh(old => old + 1); }
    return next;
  }
  useEffect(() => {
    if (!configuration?.autoTranslate || configuration.locked || !enabled || !visible || !foreground || !tab || tab.loading || readyKey !== key ||
        value.status !== 'idle' || control.pending || control.operationError || control.statusError) return;
    const document = JSON.stringify([tab.id, tab.url, tab.documentRevision]);
    if (attempted.current.has(document)) return;
    const timer = setTimeout(() => {
      if (window.document.hidden) return;
      if (attempted.current.size > 256) attempted.current.clear();
      void command('start', {target: configuration.target, mode: configuration.mode, scope: 'page', confirmed: true, automatic: true}).catch(() => {});
    }, 800);
    return () => clearTimeout(timer);
  }, [key, readyKey, enabled, visible, foreground, tab?.loading, configuration, value.status, control.pending, control.operationError, control.statusError]);
  return { value, command, configuration, saveConfiguration, ...control, refreshStatus: () => setRefresh(old => old + 1) };
}
type Model = ReturnType<typeof useTranslation>;
export function TranslationPanel({ tab, model, back, initialScope }: {
  tab: Tab; model: Model; back: () => void; initialScope: 'page' | 'selection';
}) {
  const { value, command, configuration, saveConfiguration, pending, operationError, statusError, refreshStatus } = model;
  const [target, setTarget] = useState(value.target ?? configuration?.target ?? 'zh-CN');
  const [mode, setMode] = useState<'bilingual' | 'translated'>(value.mode ?? configuration?.mode ?? 'bilingual');
  const [scope, setScope] = useState(initialScope);
  const [consent, setConsent] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<ActionError | null>(null);
  const [editing, setEditing] = useState(false);
  const [provider, setProvider] = useState<'google' | 'ai'>(configuration?.provider ?? 'google');
  const [endpoint, setEndpoint] = useState(configuration?.endpoint ?? '');
  const [aiModel, setAIModel] = useState(configuration?.model ?? '');
  const [apiKey, setApiKey] = useState('');
  const [clearKey, setClearKey] = useState(false);
  const [automatic, setAutomatic] = useState(configuration?.autoTranslate ?? false);
  const [message, setMessage] = useState('');
  const preferencesInitialized = useRef(!!configuration);
  const preferencesEdited = useRef(false);
  const saving = useRef(false);
  useEffect(() => {
    if (!configuration) return;
    if (!preferencesInitialized.current) {
      if (!preferencesEdited.current) { setTarget(value.target ?? configuration.target); setMode(value.mode ?? configuration.mode); }
      preferencesInitialized.current = true;
    }
    setProvider(configuration.provider); setEndpoint(configuration.endpoint); setAIModel(configuration.model);
    setAutomatic(configuration.autoTranslate); setApiKey(''); setClearKey(false); setConsent(false);
  }, [configuration?.provider, configuration?.endpoint, configuration?.model, configuration?.hasKey, configuration?.locked, configuration?.autoTranslate]);
  const working = ['collecting', 'translating'].includes(value.status) || pending === 'start';
  const allowed = translationAllowed(tab);
  const dirty = !!configuration && (provider !== configuration.provider || endpoint !== configuration.endpoint || aiModel !== configuration.model ||
    automatic !== configuration.autoTranslate || !!apiKey || clearKey);
  const preferencesDirty = !!configuration && (target !== configuration.target || mode !== configuration.mode);
  async function savePreferences() {
    if (saving.current || busy || !preferencesDirty) return;
    saving.current = true; setBusy(true); setError(null); setMessage('');
    try {
      await saveConfiguration({ target, mode });
      setMessage('语言与显示偏好已保存');
    } catch (reason) { setError(cleanError(reason)); }
    finally { saving.current = false; setBusy(false); }
  }
  async function save() {
    setBusy(true); setError(null); setMessage('');
    try {
      if (automatic && (!configuration?.autoTranslate || provider !== configuration.provider || endpoint !== configuration.endpoint || aiModel !== configuration.model) && !window.confirm('开启自动翻译后，Mica 会自动将当前及以后打开的普通公开 HTTPS 网页正文发送至所选服务。正文可能含个人信息，AI 接口可能产生费用。是否开启？')) return;
      await saveConfiguration({provider, endpoint, model: aiModel, apiKey, clearKey, autoTranslate: automatic, target, mode, confirmed: true});
      setMessage('翻译配置已加密保存'); setApiKey('');
    } catch (reason) { setError(cleanError(reason)); }
    finally { setBusy(false); }
  }
  async function test() {
    setBusy(true); setError(null); setMessage('');
    try {
      const result = await bridge.invoke('translationSettings', {operation: 'test'}) as {ok: boolean; elapsedMs: number};
      setMessage(result.ok ? `连接成功 · ${result.elapsedMs} ms` : '连接测试未完成');
    } catch (reason) { setError(cleanError(reason)); }
    finally { setBusy(false); }
  }
  async function perform(operation: 'start' | 'restore' | 'cancel') {
    if (busy) return;
    try { await command(operation, operation === 'start' ? { target, mode, scope, confirmed: consent } : {}); }
    catch { /* The document-bound model owns command failures. */ }
  }
  return <section className="translation-panel" data-testid="translation-panel">
    <div className="translation-heading"><Languages size={22}/><strong dir="ltr">{new URL(tab.url).hostname}</strong></div>
    {!allowed ? <p role="status">仅支持普通的公开 HTTPS 网页。无痕页、本地地址和 IP 地址不发送翻译。</p> : <>
      <div className="translation-service-heading"><strong>{configuration?.provider === 'ai' ? `AI · ${configuration.model}` : 'Google 翻译'}</strong>
        <button className="subtle" data-testid="translation-settings-toggle" onClick={() => setEditing(!editing)} aria-expanded={editing}><Settings2 size={16}/>翻译设置</button></div>
      {editing && <div className="translation-settings" data-testid="translation-settings">
        <label>翻译服务<select aria-label="翻译服务" value={provider} disabled={busy || working} onChange={event => {setProvider(event.target.value as 'google' | 'ai'); setConsent(false);}}>
          <option value="google">Google</option><option value="ai">AI 自定义接口</option>
        </select></label>
        {provider === 'ai' && <>
          <label>Chat Completions 接口<input aria-label="AI 翻译接口" value={endpoint} maxLength={2048} spellCheck={false} autoComplete="off" disabled={busy || working} placeholder="https://api.example.org/v1/chat/completions" onChange={event => setEndpoint(event.target.value)}/></label>
          <label>模型<input aria-label="AI 翻译模型" value={aiModel} maxLength={160} autoComplete="off" disabled={busy || working} placeholder="glm-5.3-flash" onChange={event => setAIModel(event.target.value)}/></label>
          <label>API 密钥<input type="password" aria-label="AI 翻译密钥" value={apiKey} maxLength={512} autoComplete="new-password" spellCheck={false} disabled={busy || working || clearKey}
            placeholder={configuration?.hasKey ? '已加密保存；留空保留原密钥' : '可选；仅发送给上方接口'} onChange={event => setApiKey(event.target.value)}/></label>
          {configuration?.hasKey && <label className="translation-check"><input type="checkbox" checked={clearKey} disabled={busy || working} onChange={event => setClearKey(event.target.checked)}/>清除已保存的 API 密钥</label>}
          <p>密钥仅用于所填接口，不发送给 Google；更换接口需重新输入或清除密钥。AI 翻译可能产生费用。</p>
        </>}
        <label className="translation-check"><input type="checkbox" data-testid="translation-automatic" checked={automatic} disabled={busy} onChange={event => setAutomatic(event.target.checked)}/>自动翻译普通 HTTPS 网页</label>
        <p>开启后自动发送网页正文至所选服务；无痕页、本地页面和表单仍不翻译。</p>
        <div className="translation-actions"><button className="primary" data-testid="translation-settings-save" disabled={busy || !configuration || configuration.locked} onClick={() => void save()}><Save size={16}/>保存设置</button>
          <button className="subtle" data-testid="translation-settings-test" disabled={busy || working || dirty || !configuration || configuration.locked} onClick={() => void test()}><PlugZap size={16}/>测试连接</button></div>
      </div>}
      <div className="translation-options">
        <fieldset disabled={busy || working}><legend>翻译范围</legend>
          <div className="translation-segment" role="group" aria-label="翻译范围">
            <button type="button" aria-pressed={scope === 'page'} onClick={() => setScope('page')}>整页正文</button>
            <button type="button" data-testid="translate-scope-selection" aria-pressed={scope === 'selection'} onClick={() => setScope('selection')}>选中文本</button>
          </div>
        </fieldset>
        <label className="translation-language">译为<select aria-label="翻译目标语言" value={target} disabled={busy || working} onChange={event => {preferencesEdited.current = true; setTarget(event.target.value); setMessage('');}}>
          {languages.map(([code, label]) => <option key={code} value={code}>{label}</option>)}
        </select><span>源语言：自动检测</span></label>
        {scope === 'page' && <fieldset disabled={busy || working}><legend>显示方式</legend>
          <div className="translation-segment" role="group" aria-label="翻译显示方式">
            <button type="button" aria-pressed={mode === 'bilingual'} onClick={() => {preferencesEdited.current = true; setMode('bilingual'); setMessage('');}}><Columns2 size={16}/>双语对照</button>
            <button type="button" aria-pressed={mode === 'translated'} onClick={() => {preferencesEdited.current = true; setMode('translated'); setMessage('');}}><AlignLeft size={16}/>仅看译文</button>
          </div>
        </fieldset>}
      </div>
      <div className="translation-actions"><button className="subtle" data-testid="translation-preferences-save" disabled={busy || working || !preferencesDirty || configuration?.locked}
        onClick={() => void savePreferences()}><Save size={16}/>保存语言偏好</button></div>
      {message && <p className="translation-message" role="status" data-testid="translation-settings-message">{message}</p>}
      <div className="translation-consent">
        <p>翻译服务：{configuration?.provider === 'ai' ? new URL(configuration.endpoint).host + ' · ' + configuration.model : 'Google'}。确认后发送本次{scope === 'page' ? '可见正文' : '选中文本'}，不发送网址、Cookie、表单或密码字段。正文也可能包含个人信息。</p>
        <label><input type="checkbox" checked={consent} disabled={busy || working} data-testid="translation-consent" onChange={event => setConsent(event.target.checked)}/>同意发送本次文本</label>
      </div>
      <div className="translation-actions">
        <button className="primary" data-testid="confirm-translate" disabled={!consent || busy || working || !!pending || dirty || !configuration || configuration.locked} onClick={() => void perform('start')}><Languages size={17}/>{value.status === 'error' || operationError ? '重新翻译' : scope === 'page' ? '翻译此页' : '翻译选中文本'}</button>
        {working && <button className="subtle" disabled={busy || pending === 'cancel' || pending === 'restore'} data-testid="cancel-translate" onClick={() => void perform('cancel')}><Square size={15}/>停止</button>}
        {value.status !== 'idle' && <button className="subtle" disabled={busy || !!pending} data-testid="restore-translate" onClick={() => void perform('restore')}><RotateCcw size={16}/>恢复原文</button>}
        <button className="subtle" data-testid="translation-return" onClick={back}><ArrowLeft size={16}/>返回网页</button>
      </div>
      <div className="translation-status" role="status" data-testid="translation-status">
        <span>{pending ? {start: '正在准备翻译', cancel: '正在停止翻译', restore: '正在恢复原文'}[pending] : caption(value)}</span>
        {working && <progress max={value.total || 1} value={value.completed ?? 0} aria-label="翻译进度"/>}
        {!!value.total && <small>{value.completed ?? 0} / {value.total} 段{value.scope === 'page' ? ` · 已应用 ${value.applied ?? 0} 段` : ''}</small>}
        {value.truncated && <small>已达到本次正文上限，部分内容未翻译。</small>}
      </div>
      {statusError && <div data-testid="translation-status-warning"><p>进度暂不可用，保留上次状态。</p>
        <TranslationFailure error={statusError} kind="status"/>
        <button className="subtle" data-testid="translation-status-refresh" disabled={!!pending} onClick={refreshStatus}><RotateCcw size={16}/>刷新状态</button></div>}
      {operationError && <TranslationFailure error={operationError} kind="operation"/>}
      {value.error && <TranslationFailure error={value.error} kind="task"/>}
      {error && <TranslationFailure error={error} kind="settings"/>}
      {value.scope === 'selection' && value.text && <div className="translation-result" data-testid="translation-result" dir="auto" lang={value.target}>{value.text}</div>}
    </>}
  </section>;
}
function cleanError(reason: unknown) {
  return actionError(reason, 'translationSettings');
}
function TranslationFailure({ error, kind }: { error: ActionError; kind: 'task' | 'operation' | 'status' | 'settings' }) {
  return <div role="alert" className="translation-error" data-testid={`translation-${kind}-error`}>
    <p>{kind === 'task' ? translationErrorMessage(error) : error.message}</p><code data-testid="translation-error-code">{error.code}</code>
  </div>;
}
export function TranslationBar({ model, open }: { model: Model; open: () => void }) {
  const { value, command, pending, operationError, statusError } = model;
  const error = operationError || statusError || value.error;
  if (value.status === 'idle' && !error && !pending) return null;
  async function perform(operation: 'cancel' | 'restore') {
    try { await command(operation); } catch { /* The same model is shared with the panel. */ }
  }
  return <div className="translation-bar" data-testid="translation-bar" aria-label="网页翻译">
    <Languages size={17}/><button className="translation-caption" onClick={open}>{error ? translationErrorMessage(error) : pending ? '正在处理翻译' : caption(value)}
      {error && <code data-testid="translation-bar-error-code">{error.code}</code>}</button>
    <span className="translation-bar-actions">
      {(['collecting', 'translating'].includes(value.status) || pending === 'start') && <IconButton label="停止翻译" disabled={pending === 'cancel' || pending === 'restore'} onClick={() => void perform('cancel')}><Square size={15}/></IconButton>}
      {value.status !== 'idle' && <IconButton label="恢复原文" disabled={!!pending} onClick={() => void perform('restore')}><RotateCcw size={16}/></IconButton>}
    </span>
  </div>;
}
