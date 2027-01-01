import { useEffect, useRef, useState } from 'react';
import { Check, KeyRound, X } from 'lucide-react';
import { bridge } from './bridge';
import { IconButton } from './ui/IconButton';
import type { CredentialMeta, Snapshot } from './types';
import type { pageBinding } from './PageTools';

export function CredentialHintSwitch({ enabled = true }: {enabled?: boolean}) {
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  async function toggle() {
    setBusy(true); setFailed(false);
    try { await bridge.invoke('settings', {credentialHints: !enabled}); }
    catch { setFailed(true); }
    finally { setBusy(false); }
  }
  return <div className="setting-row credential-switch">
    <strong>登录后询问保存密码，已有记录时提示填入</strong>
    <button type="button" role="switch" aria-label="登录和注册时提示保存或填入密码" aria-checked={enabled} disabled={busy}
      className={`toggle ${enabled ? 'on' : ''}`} onClick={() => void toggle()}><i /></button>
    {failed && <span role="alert">无法保存偏好</span>}
  </div>;
}
export function credentialOrigin(value: string) {
  try {
    const url = new URL(value);
    const local = url.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);
    return (url.protocol === 'https:' || local) && !url.username && !url.password ? url.origin : '';
  }
  catch { return ''; }
}
type Submission = {id: string; origin: string; username: string; kind: 'login' | 'register'; previousId?: string};

// Only pending metadata enters chrome. Submitted passwords stay in native memory until explicit confirmation.
export default function CredentialPrompt({ page, state }: { page: ReturnType<typeof pageBinding>; state: Snapshot }) {
  const binding = useRef(page).current;
  const [login, setLogin] = useState(false);
  const [quickDismissed, setQuickDismissed] = useState(false);
  const [selected, select] = useState('');
  const [submission, setSubmission] = useState<Submission | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [done, setDone] = useState('');
  const origin = credentialOrigin(binding.expectedUrl);
  const enabled = !!origin && state.settings.credentialHints !== false;
  const generation = useRef(0);
  const accounts = state.credentials.filter(row => credentialOrigin(row.url) === origin).sort((a, b) => b.updated - a.updated);
  const account = accounts.find(row => row.id === selected) ?? accounts[0];
  useEffect(() => {
    if (!enabled || busy) return;
    const current = ++generation.current;
    let timer: ReturnType<typeof setTimeout>;
    async function inspect() {
      if (!document.hidden) {
        const pending = await bridge.invoke('credentialSubmission', {...binding, operation: 'status'}).catch(() => null) as Submission | null;
        const hint = !pending && !quickDismissed && accounts.length ? await bridge.invoke('credentialHint', binding).catch(() => null) : null;
        if (current !== generation.current) return;
        setSubmission(!document.hidden && pending?.origin === origin ? pending : null);
        setLogin(!document.hidden && hint === 'login');
      } else { setSubmission(null); setLogin(false); }
      timer = setTimeout(inspect, 700);
    }
    void inspect();
    return () => { generation.current++; clearTimeout(timer); };
  }, [binding, enabled, busy, state.credentialRevision, quickDismissed]);
  useEffect(() => {
    if (!done) return;
    const timer = setTimeout(() => setDone(''), 2400);
    return () => clearTimeout(timer);
  }, [done]);
  if (!enabled || !origin || (!submission && !(login && account && !quickDismissed) && !done)) return null;
  const host = new URL(origin).host;
  const name = (row: CredentialMeta) => row.username || row.label;
  async function perform(action: 'fill' | 'save' | 'dismiss') {
    if (busy) return;
    setBusy(true); setError('');
    try {
      if (action === 'fill' && account) {
        const result = await bridge.invoke('fillCredential', {...binding, focused: true, id: account.id}) as {filledPassword?: boolean};
        if (!result?.filledPassword) throw new Error('未找到可填入的登录表单');
        setDone('已填入登录信息'); setQuickDismissed(true);
      } else if (action === 'save' && submission) {
        await bridge.invoke('credentialSubmission', {...binding, operation: 'confirm', id: submission.id, revision: state.credentialRevision});
        setDone(submission.previousId ? '密码已更新' : '已加密保存到本机'); setSubmission(null);
      } else if (action === 'dismiss') {
        if (submission) await bridge.invoke('credentialSubmission', {...binding, operation: 'dismiss', id: submission.id});
        setSubmission(null); setQuickDismissed(true); setDone('');
      }
    } catch (reason) { setError(reason instanceof Error ? reason.message.replace(/^Error invoking remote method .*?: Error: /, '') : '操作未完成'); }
    finally { setBusy(false); }
  }
  return <section className="credential-prompt" aria-label="密码本" data-testid="credential-prompt">
    <div className="credential-line"><KeyRound size={17} aria-hidden="true"/>
      {done ? <strong role="status">{done}</strong> : submission ? <>
        <span className="credential-caption" role="status"><strong>{submission.previousId ? '更新密码？' : submission.kind === 'register' ? '保存注册账号密码？' : '保存账号密码？'}</strong>
          <bdi title={submission.username}>{submission.username}</bdi><bdi dir="ltr" title={host}>{host}</bdi></span>
        <button className="primary" data-testid="credential-confirm" disabled={busy} onClick={() => void perform('save')}><Check size={15}/>{submission.previousId ? '确认更新' : '加密保存'}</button>
      </> : <>
        {accounts.length > 1 ? <select aria-label="选择登录账号" value={account.id} disabled={busy} data-testid="credential-accounts" onChange={event => select(event.target.value)}>
          {accounts.map(row => <option key={row.id} value={row.id}>{name(row)}</option>)}</select> : <bdi title={name(account)}>{name(account)}</bdi>}
        <button className="primary" data-testid="credential-quick-fill" disabled={busy} onClick={() => void perform('fill')}>填入</button>
      </>}
      <IconButton label={submission ? '不保存本次账号密码' : '关闭本页密码提示'} disabled={busy} data-testid="credential-dismiss" onClick={() => void perform('dismiss')}><X size={16}/></IconButton>
    </div>
    {error && <div className="credential-alert" role="alert">{error}</div>}
  </section>;
}
