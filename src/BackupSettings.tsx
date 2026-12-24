import { useState } from 'react';
import { Check, Download, Eye, EyeOff, KeyRound, ShieldCheck, Upload, X } from 'lucide-react';
import type { Snapshot } from './types';
import { isWallpaperImage, readStartSettings, saveStartSettings, validateLinks, type StartSettings } from './start-settings';

type Counts = Record<string, number>;
type Pending = { token: string; encrypted: boolean; needsPassphrase: boolean; exported?: number; counts?: Counts };
type Preview = { token: string; encrypted: boolean; exported: number; counts: Counts };

const LABELS: Record<string, string> = {
  bookmarks: '我的收藏', history: '浏览足迹', searchQueries: '搜索记录',
  credentials: '密码本（含密码）', scripts: '用户脚本', settings: '界面设置', startSettings: '首页快捷网站与壁纸',
};
const ALL_CATEGORIES = Object.keys(LABELS);
const defaultSelection = () => Object.fromEntries(ALL_CATEGORIES.map(k => [k, k !== 'startSettings'])) as Record<string, boolean>;

function restoreStartSettings(raw: unknown): boolean {
  if (!raw || typeof raw !== 'object') return false;
  const doc = raw as Partial<StartSettings>;
  try {
    const layout = doc.layout === 'compact' ? 'compact' : 'standard';
    const wall = doc.wallpaper;
    const wallpaper = wall && (['mountain', 'tide', 'dusk'].includes(wall.kind)
      || (wall.kind === 'custom' && isWallpaperImage(wall.image))) ? wall : { kind: 'mountain' as const };
    const links = validateLinks(doc.links ?? []);
    saveStartSettings({ layout, wallpaper, links });
    return true;
  } catch { return false; }
}

export default function BackupSettings({ state, invoke, readOnly }: {
  state: Snapshot;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
  readOnly: boolean;
}) {
  const [passphrase, setPassphrase] = useState('');
  const [showPass, setShowPass] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [pending, setPending] = useState<Pending | null>(null);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [selection, setSelection] = useState<Record<string, boolean>>(defaultSelection);

  const locked = busy || readOnly || state.platform === 'preview';
  const clearImport = () => { setPending(null); setPreview(null); setSelection(defaultSelection()); void invoke('cancelBackup'); };

  async function run(action: string, payload: Record<string, unknown> = {}) {
    setBusy(true); setMessage(''); setError('');
    try { return await invoke(action, payload); }
    catch (reason) { setError(reason instanceof Error ? reason.message : '操作未完成'); return undefined; }
    finally { setBusy(false); }
  }

  async function exportData(encrypted: boolean) {
    if (encrypted && passphrase.length < 8) { setError('请先填写至少 8 位的备份口令。'); return; }
    const result = await run('exportBackup', {
      encrypted, passphrase: encrypted ? passphrase : undefined,
      startSettings: readStartSettings(),
    }) as { file: string; bytes: number; encrypted: boolean; counts?: Counts } | null | undefined;
    if (!result) return;
    const summary = result.counts ? Object.entries(result.counts).filter(([, n]) => n > 0)
      .map(([k, n]) => `${LABELS[k] || k} ${n}`).join('、') : '';
    setMessage(`已导出 ${result.file}（${(result.bytes / 1024).toFixed(1)} KB，${result.encrypted ? '口令加密' : '不含密码'}）。${summary ? `包含：${summary}。` : ''}`);
  }

  async function pickFile() {
    clearImport();
    const result = await run('pickBackupFile') as Pending | null | undefined;
    if (!result) return;
    setPending(result);
    if (!result.needsPassphrase) setPreview({ token: result.token, encrypted: false, exported: result.exported ?? 0, counts: result.counts ?? {} });
  }

  async function decryptPreview() {
    if (!pending || passphrase.length < 8) { setError('请输入备份时使用的口令（至少 8 位）。'); return; }
    const result = await run('previewBackup', { token: pending.token, passphrase }) as Preview | undefined;
    if (result) setPreview(result);
  }

  async function apply() {
    if (!preview) return;
    const categories = ALL_CATEGORIES.filter(k => selection[k] && (preview.counts[k] ?? 0) > 0);
    const result = await run('applyBackup', {
      token: preview.token, passphrase: preview.encrypted ? passphrase : '',
      categories,
    }) as { added: Record<string, number>; skipped: Record<string, number>; settingsError?: string; startSettings?: unknown } | undefined;
    if (!result) return;
    let startRestored = false;
    if (selection.startSettings && result.startSettings) startRestored = restoreStartSettings(result.startSettings);
    const added = Object.entries(result.added).filter(([, n]) => n > 0).map(([k, n]) => `${LABELS[k] || k} +${n}`).join('、');
    setMessage(`导入完成：${added || '没有新增记录，重复项已跳过。'}${startRestored ? '；首页快捷网站已恢复。' : ''}${result.settingsError ? `；部分设置未恢复：${result.settingsError}` : ''}`);
    setPassphrase(''); clearImport();
  }

  return <div className="settings-card backup-settings" data-testid="backup-settings">
    <h3><ShieldCheck size={18} />数据备份与恢复</h3>
    <p className="backup-note">把收藏、浏览足迹、搜索记录、用户脚本、界面设置和密码本打包迁移到另一台设备或留作本机备份。导入采用合并去重，不覆盖已有记录；密码只在加密备份中出现。</p>
    {readOnly && <p className="backup-note" role="alert">无痕浏览不提供数据导入与导出，请切换到普通标签页。</p>}
    {state.credentialsLocked && <p className="backup-note" role="alert">密码本已锁定，暂不能导出包含密码的完整备份；可导出不含密码的普通备份。</p>}

    <div className="setting-row backup-row">
      <div>
        <strong>备份口令</strong>
        <p>用于加密完整备份（PBKDF2-SHA256 + AES-256-GCM，与安卓端互通），至少 8 位。请妥善保管：口令遗忘无法找回备份。</p>
      </div>
      <span className="backup-passphrase-row">
        <input type={showPass ? 'text' : 'password'} data-testid="backup-passphrase-input" autoComplete="new-password"
          placeholder="至少 8 位" maxLength={128} disabled={locked} value={passphrase}
          onChange={e => { setPassphrase(e.target.value); setError(''); }} />
        <button type="button" className="icon-btn" aria-label={showPass ? '隐藏口令' : '显示口令'} disabled={locked} onClick={() => setShowPass(!showPass)}>
          {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
        </button>
      </span>
    </div>

    <div className="backup-actions">
      <button type="button" className="subtle" data-testid="backup-export-encrypted" disabled={locked || state.credentialsLocked}
        onClick={() => void exportData(true)}><KeyRound size={15} />导出加密完整备份</button>
      <button type="button" className="subtle" data-testid="backup-export-plain" disabled={locked}
        onClick={() => void exportData(false)}><Download size={15} />导出普通备份（不含密码）</button>
      <button type="button" className="subtle" data-testid="backup-import-pick" disabled={locked}
        onClick={() => void pickFile()}><Upload size={15} />选择备份文件导入</button>
    </div>

    {pending && <div className="backup-import" data-testid="backup-import">
      <strong>备份文件已选择</strong>
      <p>{pending.needsPassphrase
        ? '这是一份口令加密的完整备份。请输入备份口令后预览内容。'
        : `普通备份 · ${pending.exported ? new Date(pending.exported).toLocaleString('zh-CN') : '时间未知'}。请选择要合并的类别：`}</p>
      {pending.needsPassphrase && <div className="backup-actions">
        <button type="button" className="subtle" data-testid="backup-preview" disabled={locked} onClick={() => void decryptPreview()}><Check size={15} />解密并预览</button>
        <button type="button" className="subtle" disabled={locked} onClick={clearImport}><X size={15} />取消</button>
      </div>}
    </div>}

    {preview && <div className="backup-import" data-testid="backup-preview-result">
      <strong>{preview.encrypted ? '加密完整备份' : '普通备份'} · {new Date(preview.exported).toLocaleString('zh-CN')}</strong>
      <div className="backup-categories">
        {ALL_CATEGORIES.filter(k => (preview.counts[k] ?? 0) > 0).map(k => <label key={k}>
          <input type="checkbox" disabled={locked} checked={!!selection[k]} onChange={e => setSelection({ ...selection, [k]: e.target.checked })} />
          {LABELS[k]} <small>{k === 'settings' ? `${preview.counts[k]} 项` : k === 'startSettings' ? '恢复首页' : `${preview.counts[k]} 条`}</small>
        </label>)}
      </div>
      <p className="backup-note">相同网址、搜索词、密码记录或脚本 ID 会跳过；界面设置与首页仅在勾选时恢复。</p>
      <div className="backup-actions">
        <button type="button" className="primary" data-testid="backup-apply" disabled={locked} onClick={() => void apply()}><Check size={15} />合并导入</button>
        <button type="button" className="subtle" disabled={locked} onClick={clearImport}>取消</button>
      </div>
    </div>}

    {message && <p role="status" className="backup-status" data-testid="backup-message">{message}</p>}
    {error && <p role="alert" className="backup-error" data-testid="backup-error">{error}</p>}
  </div>;
}
