import { useEffect, useMemo, useRef, useState } from 'react';
import { Check, Copy, Eye, EyeOff, FileInput, KeyRound, Pencil, Plus, RefreshCw, Sparkles, Trash2, X } from 'lucide-react';
import type { CredentialMeta, Snapshot } from './types';
import { CredentialHintSwitch, credentialOrigin } from './CredentialPrompt';
import { DEFAULT_PASSWORD_OPTIONS, generatePassword, type PasswordOptions } from './password-gen';
import { PAGE_SIZE } from './library';
import { credentialImportMessage, useCredentialActions } from './credential-actions';
import { Notice } from './ui/Notice';
import { Button } from './ui/Button';
import { filterCredentials } from './credential-index';

type Draft = { id?: string; label: string; url: string; username: string; password: string; note: string };

export function normalizeCredentialDraftUrl(value: string) {
  const raw = value.trim();
  if (!raw || raw.length > 2048) return raw;
  const withScheme = /^[a-z][a-z\d+.-]*:/i.test(raw) ? raw : `https://${raw}`;
  try {
    const url = new URL(withScheme);
    if (!['http:', 'https:'].includes(url.protocol)) return raw;
    url.hash = '';
    return url.href;
  } catch { return raw; }
}

function pagePayload(state: Snapshot, id: string, url: string, revision?: number) {
  const tab = state.tabs.find(t => t.id === id);
  return {
    tabId: id,
    expectedUrl: url,
    viewportRevision: state.viewportRevision ?? 0,
    documentRevision: tab?.documentRevision ?? revision ?? 0,
  };
}

export default function CredentialsPanel({ state, readOnly, invoke, close, notify }: {
  state: Snapshot;
  readOnly: boolean;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
  close: () => void;
  notify?: (message: string) => void;
}) {
  const active = state.tabs.find(t => t.id === state.activeId);
  const origin = credentialOrigin(active?.url ?? '');
  const activeHost = origin ? new URL(origin).host : '';
  const canUsePage = !readOnly && !state.credentialsLocked && !!origin && !!active;
  const [query, setQuery] = useState('');
  const [limit, setLimit] = useState(PAGE_SIZE);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [showPassword, setShowPassword] = useState(false);
  const [genOpen, setGenOpen] = useState(false);
  const [gen, setGen] = useState<PasswordOptions>(DEFAULT_PASSWORD_OPTIONS);
  const [localBusy, setBusy] = useState(false);
  const gate = useRef(false);
  const [message, setMessage] = useState('');
  const [confirmRemove, setConfirmRemove] = useState<{ id: string; revision: number } | null>(null);
  const mutations = useCredentialActions(`${state.activeId}:${active?.documentRevision ?? 0}:${active?.url ?? ''}:${readOnly}`,
    state.credentialRevision, state.activeId, readOnly || state.credentialsLocked || state.platform === 'preview', gate);
  const busy = localBusy || !!mutations.pending;

  useEffect(() => { setLimit(PAGE_SIZE); }, [query, origin, state.credentialRevision]);

  const filtered = useMemo(() => filterCredentials(state.credentials, query, origin ?? ''), [state.credentials, query, origin]);

  async function run(action: string, payload: Record<string, unknown>) {
    if (gate.current) return undefined;
    gate.current = true;
    setBusy(true); setMessage('');
    try { return await invoke(action, payload); }
    finally { gate.current = false; setBusy(false); }
  }

  async function fill(item: CredentialMeta) {
    if (!active || readOnly || state.platform === 'preview') {
      setMessage('请在普通网页中打开密码本进行填充。');
      return;
    }
    const result = await run('fillCredential', { id: item.id, ...pagePayload(state, active.id, active.url, active.documentRevision) }) as
      { filledUser?: boolean; filledPassword?: boolean; hasPasswordField?: boolean } | undefined;
    if (!result) return;
    if (result.filledPassword || result.filledUser) {
      notify?.(`已填入「${item.label}」的登录信息。`);
      close();
    } else setMessage(result.hasPasswordField ? '找到密码框但未能写入，请手动粘贴。' : '未在当前页面找到可见的登录输入框，请确认已打开登录表单。');
  }

  async function copy(item: CredentialMeta) {
    if (state.platform === 'preview') { setMessage('界面预览不保存真实密码，请在原生应用中使用。'); return; }
    const result = await run('copyCredential', { id: item.id }) as { label: string } | undefined;
    if (result) setMessage(`已复制「${item.label}」的密码到系统剪贴板，请尽快粘贴（剪贴板内容可能被其他应用读取）。`);
  }

  async function capture() {
    if (!active || !canUsePage) { setMessage('请先切换到已打开登录页的普通网页。'); return; }
    setDraft({ label: activeHost, url: origin + '/', username: '', password: '', note: '' });
    setShowPassword(false); setGenOpen(false);
    const result = await run('captureCredential', pagePayload(state, active.id, active.url, active.documentRevision)) as
      { label?: string; url?: string; username?: string; password?: string } | undefined;
    if (!result) return; // Keep the blank draft open so manual entry remains possible.
    setDraft({ label: result.label || activeHost, url: result.url || origin + '/', username: result.username || '', password: result.password || '', note: '' });
    if (!result.username && !result.password) setMessage('未在页面识别到已输入的账号或密码，已打开手动填写。');
  }

  function rollPassword(next: PasswordOptions) {
    try {
      const value = generatePassword(next);
      setDraft(d => d ? { ...d, password: value } : d);
      setShowPassword(true); setGenOpen(false);
      setMessage('');
    } catch (error) { setMessage(error instanceof Error ? error.message : '生成密码失败'); }
  }

  async function save() {
    if (!draft || busy || readOnly) return;
    const url = normalizeCredentialDraftUrl(draft.url);
    if (!draft.label.trim()) { setMessage('请填写名称，便于之后识别。'); return; }
    if (!draft.password && !draft.id) { setMessage('请填写密码。'); return; }
    const result = await run('saveCredential', {
      revision: state.credentialRevision,
      credential: { id: draft.id, label: draft.label.trim(), url, username: draft.username, password: draft.password, note: draft.note.trim() },
    }) as { id: string } | undefined;
    if (result) { setDraft(null); setMessage('已用系统加密保存到本机密码本。'); }
  }

  async function remove(id: string) {
    if (!confirmRemove || confirmRemove.id !== id) return;
    if (await mutations.remove(id, confirmRemove.revision)) { setConfirmRemove(null); setMessage('已删除该密码记录。'); }
  }

  async function importCsv() {
    if (readOnly || draft || busy || state.credentialsLocked) return;
    setConfirmRemove(null);
    setMessage('');
    await mutations.importCsv();
  }

  const locked = busy || state.credentialsLocked || state.platform === 'preview';
  return <section className="library credentials-panel" data-testid="credentials-panel">
    <div className="library-intro">
      <p>{readOnly ? '无痕浏览不显示密码本编辑操作；填充和复制请切换到普通标签页。' : '密码使用系统加密（Windows DPAPI／Android Keystore）仅保存在本机，不云同步；界面不会列出已存密码明文。'}</p>
      {!readOnly && state.platform !== 'preview' && <CredentialHintSwitch enabled={state.settings.credentialHints !== false} />}
      {!readOnly && <div className="library-actions">
        <button className="subtle" data-testid="credential-new" disabled={locked || busy} onClick={() => { setDraft({ label: activeHost || '', url: origin ? origin + '/' : '', username: '', password: '', note: '' }); setGenOpen(false); setShowPassword(false); setMessage(''); setConfirmRemove(null); }}><Plus size={15}/>新增密码</button>
        <button className="subtle" data-testid="credential-import" disabled={locked || !!draft} onClick={() => void importCsv()}><FileInput size={15}/>导入 CSV</button>
        {canUsePage && <button className="subtle" data-testid="credential-capture" disabled={locked || busy} onClick={() => void capture()}><Sparkles size={15}/>读取当前网页账号密码</button>}
      </div>}
    </div>
    {state.credentialsLocked && <p className="library-prompt" role="alert">本机密码库无法解密或系统加密服务不可用，已锁定保护且不会覆盖原文件。请勿反复修改，重启或检查系统加密后再试。</p>}
    {message && <p role="status" className="library-message" data-testid="credential-message">{message}</p>}
    {mutations.pending && <p role="status" className="library-message" data-testid="credential-pending">{mutations.pending === 'import' ? '正在选择或导入密码文件…' : '正在删除密码记录…'}</p>}
    {(['import', 'remove'] as const).map(scope => {
      const failure = mutations.failures[scope];
      if (!failure) return null;
      const target = scope === 'remove' ? state.credentials.find(row => row.id === failure.id) : undefined;
      const retry = scope === 'import' ? () => void importCsv() : () => {
        if (target) { setDraft(null); setConfirmRemove({ id: target.id, revision: state.credentialRevision }); mutations.dismiss('remove'); }
      };
      return <Notice key={scope} tone="error" className="credential-action-error" title={scope === 'import' ? '密码导入未完成' : '密码记录未能删除'} testId={`credential-${scope}-error`}
        actions={<>
          {failure.error.code !== 'VAULT_LOCKED' && failure.error.code !== 'ROLLBACK_FAILED' && (scope === 'import' || target) &&
            <Button variant="secondary" disabled={locked || !!draft} icon={<RefreshCw size={15}/>} data-testid={`credential-${scope}-retry`} onClick={retry}>
              {scope === 'import' ? '重新选择文件' : '重新确认删除'}
            </Button>}
          <Button variant="ghost" disabled={busy} icon={<X size={15}/>} onClick={() => mutations.dismiss(scope)}>关闭提示</Button>
        </>}>
        {failure.error.code === 'BRIDGE_UNAVAILABLE' ? '未收到有效回执，请先核对密码本中的记录，再重新操作。' : failure.error.message}
        {scope === 'remove' && !target && <span>该记录已不在密码本中，无需再次删除。</span>}
        <code className="action-error-code" data-testid={`credential-${scope}-error-code`}>{failure.error.code}</code>
      </Notice>;
    })}
    {mutations.receipt && <p role="status" className="library-message" data-testid="credential-import-receipt"
      data-partial={mutations.receipt.conflict + mutations.receipt.invalid + mutations.receipt.capacity > 0 ? 'true' : 'false'}>
      {credentialImportMessage(mutations.receipt)}
    </p>}

    {draft && <form className="library-edit credential-editor" data-testid="credential-editor" autoComplete="off" onSubmit={event => { event.preventDefault(); void save(); }}>
      <label>名称（如 GitHub）<input data-testid="credential-label" maxLength={80} autoComplete="off" disabled={busy} value={draft.label} onChange={e => setDraft({ ...draft, label: e.target.value })}/></label>
      <label>登录网址<input data-testid="credential-url" maxLength={2048} dir="ltr" autoComplete="off" disabled={busy} value={draft.url} onChange={e => setDraft({ ...draft, url: e.target.value })}/></label>
      <label>账号／用户名<input data-testid="credential-username" maxLength={200} autoComplete="off" disabled={busy} value={draft.username} onChange={e => setDraft({ ...draft, username: e.target.value })}/></label>
      <label>密码 {draft.id ? <small>（留空保持原密码）</small> : null}
        <span className="credential-password-row">
          <input type={showPassword ? 'text' : 'password'} data-testid="credential-password" maxLength={512} autoComplete="new-password" disabled={busy}
            value={draft.password} onChange={e => setDraft({ ...draft, password: e.target.value })}/>
          <button type="button" className="icon-btn" aria-label={showPassword ? '隐藏密码' : '显示密码'} disabled={busy} onClick={() => setShowPassword(!showPassword)}>{showPassword ? <EyeOff size={15}/> : <Eye size={15}/>}</button>
        </span>
      </label>
      <label className="credential-note">备注（可选）<textarea rows={2} maxLength={500} autoComplete="off" disabled={busy} value={draft.note} onChange={e => setDraft({ ...draft, note: e.target.value })}/></label>
      <div className="library-actions credential-note">
        <button type="button" className="subtle" data-testid="credential-generate-toggle" disabled={busy} onClick={() => setGenOpen(!genOpen)}><Sparkles size={15}/>密码生成器</button>
      </div>
      {genOpen && <div className="credential-generator credential-note">
        <label>长度 <input type="number" min={8} max={64} value={gen.length} onChange={e => setGen({ ...gen, length: Number(e.target.value) })}/></label>
        <label><input type="checkbox" checked={gen.lower} onChange={e => setGen({ ...gen, lower: e.target.checked })}/>小写字母</label>
        <label><input type="checkbox" checked={gen.upper} onChange={e => setGen({ ...gen, upper: e.target.checked })}/>大写字母</label>
        <label><input type="checkbox" checked={gen.digits} onChange={e => setGen({ ...gen, digits: e.target.checked })}/>数字</label>
        <label><input type="checkbox" checked={gen.symbols} onChange={e => setGen({ ...gen, symbols: e.target.checked })}/>符号</label>
        <button type="button" className="subtle" data-testid="credential-generate" disabled={busy} onClick={() => rollPassword(gen)}><RefreshCw size={15}/>生成并填入</button>
      </div>}
      <div className="library-actions">
        <button type="button" className="subtle" disabled={busy} onClick={() => { setDraft(null); setGenOpen(false); }}>取消</button>
        <button type="submit" className="primary" data-testid="credential-save" disabled={busy}><Check size={15}/>加密保存</button>
      </div>
    </form>}

    <div className="library-filter">
      <label className="library-search"><KeyRound size={17}/>
        <input type="search" data-testid="credential-search" autoComplete="off" placeholder={activeHost ? `搜索密码本（当前网站 ${activeHost} 优先显示）` : '搜索名称、网址或账号'} aria-label="搜索密码本"
          value={query} maxLength={200} onChange={e => setQuery(e.target.value)}/>
      </label>
    </div>
    {!readOnly && !canUsePage && state.credentials.length > 0 && <p className="library-summary">打开一个普通网页后，点击条目旁的「填充」即可自动输入账号和密码。</p>}
    {!filtered.length && <div className="empty"><span><KeyRound size={30}/></span>
      <h3>{state.credentials.length ? '没有匹配的记录' : '密码本还是空的'}</h3>
      <p>{state.credentials.length ? '换个关键词试试。' : '可手动新增，或在登录网页输好账号密码后点「读取当前网页账号密码」。'}</p>
    </div>}
    <div className="collection-list">
      {filtered.slice(0, limit).map(item => (
        <div className="collection-item" key={item.id}>
          <div className="credential-main">
            <span className="collection-icon"><KeyRound size={18}/></span>
            <div>
              <strong dir="auto">{item.label}{origin && origin === credentialOrigin(item.url) ? <em className="credential-badge">当前网站</em> : null}</strong>
              <small>{item.username || '未设置用户名'} · {credentialOrigin(item.url) || item.host}</small>
              {item.note && <small className="credential-note-text">{item.note}</small>}
            </div>
          </div>
          <div className="credential-actions">
            {canUsePage && origin === credentialOrigin(item.url) && <button className="subtle" data-testid={`credential-fill-${item.id}`} disabled={busy} onClick={() => void fill(item)}>填充</button>}
            {!readOnly && <button className="subtle" disabled={busy || state.credentialsLocked} aria-label={`复制 ${item.label} 密码`} onClick={() => void copy(item)}><Copy size={14}/>复制密码</button>}
            {!readOnly && <button className="icon-btn" aria-label="编辑密码记录" disabled={busy} onClick={() => { setConfirmRemove(null); setGenOpen(false); setShowPassword(false); setDraft({ id: item.id, label: item.label, url: item.url, username: item.username, password: '', note: item.note }); }}><Pencil size={15}/></button>}
            {!readOnly && <button className="icon-btn" aria-label="删除密码记录" disabled={locked} onClick={() => { setDraft(null); setConfirmRemove({ id: item.id, revision: state.credentialRevision }); }}><Trash2 size={15}/></button>}
          </div>
          {confirmRemove?.id === item.id && <div className="library-prompt credential-note" role="alert" data-testid="credential-remove-confirmation">
            <p>删除「{item.label}」？此操作无法撤销。</p>
            <div className="library-actions"><button className="subtle" disabled={busy} onClick={() => setConfirmRemove(null)}>取消</button><button className="primary destructive" data-testid="credential-confirm-remove" disabled={busy} onClick={() => void remove(item.id)}>确认删除</button></div>
          </div>}
        </div>
      ))}
    </div>
    {filtered.length > limit && <button className="subtle library-more" data-testid="credential-more" disabled={busy}
      onClick={() => setLimit(n => n + PAGE_SIZE)}>继续显示（余 {filtered.length - limit} 条）</button>}
  </section>;
}
