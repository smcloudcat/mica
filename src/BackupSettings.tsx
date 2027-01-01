import { useEffect, useState, type MutableRefObject } from 'react';
import { Check, Download, Eye, EyeOff, KeyRound, RefreshCw, ShieldAlert, ShieldCheck, Upload, X } from 'lucide-react';
import type { Snapshot } from './types';
import { actionError, type ActionErrorCode } from './action-errors';
import { BACKUP_LABELS as LABELS, backupReceipt, type BackupReceipt } from './backup-receipt';
import { isWallpaperImage, readStartSettings, saveStartSettings, validateLinks, type StartSettings } from './start-settings';

type Counts = Record<string, number>;
type Diff = { added?: Counts; duplicates?: Counts; capacity?: Counts; settings?: number; startSettings?: number };
type Pending = { token: string; encrypted: boolean; needsPassphrase: boolean; exported?: number; version?: string; counts?: Counts; diff?: Diff };
type Preview = { token: string; encrypted: boolean; exported: number; version?: string; counts: Counts; diff?: Diff };
type Notice = { scope: 'export' | 'restore'; message?: string; error?: string; code?: ActionErrorCode };
const ALL_CATEGORIES = Object.keys(LABELS);
const DATA_CATEGORIES = ['bookmarks', 'history', 'searchQueries', 'credentials', 'scripts'];

// 导出默认沿用现约定：首页设置不默认勾选；恢复默认不替换偏好（界面设置与首页设置不默认勾选）。
const defaultExportSelection = () =>
  Object.fromEntries(ALL_CATEGORIES.map(key => [key, key !== 'startSettings'])) as Record<string, boolean>;
const defaultRestoreSelection = () =>
  Object.fromEntries(ALL_CATEGORIES.map(key => [key, DATA_CATEGORIES.includes(key)])) as Record<string, boolean>;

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

function formatBytes(value: number) {
  if (value < 1024) return `${value} B`;
  if (value < 1024 * 1024) return `${(value / 1024).toFixed(1)} KB`;
  return `${(value / (1024 * 1024)).toFixed(2)} MB`;
}

function categoryCount(state: Snapshot, key: string) {
  if (key === 'bookmarks') return state.bookmarks?.length ?? 0;
  if (key === 'history') return state.history?.length ?? 0;
  if (key === 'searchQueries') return state.searchQueries?.length ?? 0;
  if (key === 'credentials') return state.credentials?.length ?? 0;
  if (key === 'scripts') return state.scripts?.length ?? 0;
  if (key === 'settings') return Object.entries(state.settings ?? {}).filter(([name, value]) => name !== 'webDebugging' && value != null).length;
  if (key === 'startSettings') return 1;
  return 0;
}

function estimateBytes(state: Snapshot, selection: Record<string, boolean>, encrypted: boolean) {
  const sizeOf = (value: unknown) => {
    try { return JSON.stringify(value ?? null).length; } catch { return 0; }
  };
  let bytes = 0;
  if (selection.bookmarks) bytes += sizeOf(state.bookmarks);
  if (selection.history) bytes += sizeOf(state.history);
  if (selection.searchQueries) bytes += sizeOf(state.searchQueries);
  if (selection.scripts) bytes += sizeOf(state.scripts) + (state.scripts?.length ?? 0) * 900;
  if (selection.settings) bytes += sizeOf(state.settings);
  if (selection.startSettings) bytes += sizeOf(readStartSettings());
  if (selection.credentials && encrypted) bytes += (state.credentials?.length ?? 0) * 260;
  return encrypted ? Math.ceil(bytes * 1.4) + 512 : bytes;
}

export default function BackupSettings({ state, invoke, readOnly, backRef }: {
  state: Snapshot;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
  readOnly: boolean;
  backRef?: MutableRefObject<(() => boolean) | null>;
}) {
  const [format, setFormat] = useState<'plain' | 'encrypted'>('plain');
  const [exportSel, setExportSel] = useState<Record<string, boolean>>(defaultExportSelection);
  const [exportPass, setExportPass] = useState('');
  const [showExportPass, setShowExportPass] = useState(false);
  const [restorePass, setRestorePass] = useState('');
  const [showRestorePass, setShowRestorePass] = useState(false);
  const [busy, setBusy] = useState('');
  const [exportNotice, setExportNotice] = useState<Notice | null>(null);
  const [restoreNotice, setRestoreNotice] = useState<Notice | null>(null);
  const setNotice = (notice: Notice) => (notice.scope === 'export' ? setExportNotice : setRestoreNotice)(notice);
  const [pending, setPending] = useState<Pending | null>(null);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [selection, setSelection] = useState<Record<string, boolean>>(defaultRestoreSelection);
  const [receipt, setReceipt] = useState<BackupReceipt | null>(null);

  const locked = !!busy || readOnly || state.platform === 'preview';
  const step: 1 | 2 | 3 = receipt ? 3 : preview ? 2 : 1;
  const encrypted = format === 'encrypted';
  const selectedExport = ALL_CATEGORIES.filter(key => exportSel[key] && (key !== 'credentials' || encrypted));
  const totalExportCount = selectedExport.reduce((sum, key) => sum + categoryCount(state, key), 0);
  const estimateText = selectedExport.length
    ? `将导出 ${selectedExport.length} 类 · 约 ${totalExportCount} 条（项） · 预计约 ${formatBytes(estimateBytes(state, exportSel, encrypted))}（实际以保存文件为准）`
    : '请至少选择一类要导出的数据。';

  const available = ALL_CATEGORIES.filter(key => (preview?.counts[key] ?? 0) > 0);
  const categories = available.filter(key => selection[key]);
  const replacements = categories.filter(key => key === 'settings' || key === 'startSettings')
    .map(key => key === 'startSettings' ? '首页（布局、快捷网站和壁纸）' : '界面设置');
  const onlySettings = replacements.length > 0 && replacements.length === categories.length;
  const applyLabel = onlySettings
    ? (categories.length === 1 && categories[0] === 'startSettings' ? '替换首页' : '替换设置')
    : replacements.length ? '确认导入' : '合并导入';
  const diffTotals = (() => {
    const totals = { added: 0, duplicates: 0, capacity: 0 };
    if (!preview?.diff) return totals;
    for (const key of DATA_CATEGORIES) {
      if (!categories.includes(key)) continue;
      totals.added += preview.diff.added?.[key] ?? 0;
      totals.duplicates += preview.diff.duplicates?.[key] ?? 0;
      totals.capacity += preview.diff.capacity?.[key] ?? 0;
    }
    return totals;
  })();

  const clearExportPass = () => { setExportPass(''); setShowExportPass(false); };
  const showFailure = (scope: Notice['scope'], reason: unknown) => {
    const message = reason instanceof Error ? reason.message : '';
    if (/^(已取消|用户取消|取消操作|cancell?ed)$/i.test(message)) return;
    const error = actionError(reason);
    setNotice({ scope, error: error.message, code: error.code });
  };
  const resetImport = () => {
    setPending(null); setPreview(null); setSelection(defaultRestoreSelection());
    setRestorePass(''); setShowRestorePass(false);
  };

  useEffect(() => {
    if (!backRef) return;
    backRef.current = () => {
      if (!pending && !preview && !receipt) return false;
      if (receipt) return false;
      if (typeof window !== 'undefined' && typeof window.confirm === 'function'
        && !window.confirm('恢复尚未完成，返回将丢弃已选择的备份文件。继续返回？')) return true;
      resetImport(); setReceipt(null);
      setExportNotice(null); setRestoreNotice(null);
      try { void invoke('cancelBackup'); } catch { /* No data was written. */ }
      return false;
    };
    return () => { if (backRef) backRef.current = null; };
  }, [pending, preview, receipt, backRef, invoke]);

  async function clearImport() {
    if (locked) return;
    resetImport(); setReceipt(null);
    setRestoreNotice(null);
    setBusy('cancel');
    try { await invoke('cancelBackup'); } catch { /* No data was written. */ }
    finally { setBusy(''); }
  }

  function applyPreset(kind: 'all' | 'data' | 'settings') {
    if (kind === 'all') setExportSel(Object.fromEntries(ALL_CATEGORIES.map(key => [key, true])));
    else if (kind === 'data') setExportSel(Object.fromEntries(ALL_CATEGORIES.map(key => [key, DATA_CATEGORIES.includes(key)])));
    else setExportSel(Object.fromEntries(ALL_CATEGORIES.map(key => [key, key === 'settings' || key === 'startSettings'])));
  }

  async function exportData(encryptedBackup: boolean) {
    if (locked) return;
    if (encryptedBackup && exportPass.length < 8) {
      setNotice({ scope: 'export', error: '请先填写至少 8 位的备份口令。' });
      return;
    }
    const picked = ALL_CATEGORIES.filter(key => exportSel[key] && (key !== 'credentials' || encryptedBackup));
    if (!picked.length) {
      setNotice({ scope: 'export', error: '请至少选择一类要导出的数据。' });
      return;
    }
    setBusy('export'); setExportNotice(null);
    try {
      const result = await invoke('exportBackup', {
        encrypted: encryptedBackup, passphrase: encryptedBackup ? exportPass : undefined,
        ...(picked.includes('startSettings') ? { startSettings: readStartSettings() } : {}), categories: picked,
      }) as { file: string; bytes: number; encrypted: boolean; counts?: Counts } | null | undefined;
      if (!result) return;
      clearExportPass();
      const summary = result.counts ? Object.entries(result.counts).filter(([, n]) => n > 0)
        .map(([key, n]) => `${LABELS[key] || key} ${n}`).join('、') : '';
      setNotice({
        scope: 'export',
        message: `已导出${result.file ? ` ${result.file}` : '备份'}（${(result.bytes / 1024).toFixed(1)} KB，${result.encrypted ? '口令加密' : '不含密码'}）。${summary ? `包含：${summary}。` : ''}`,
      });
    } catch (reason) {
      showFailure('export', reason);
    } finally { setBusy(''); }
  }

  async function pickFile() {
    if (locked) return;
    resetImport(); setReceipt(null);
    setBusy('pick'); setRestoreNotice(null);
    if (pending) { try { await invoke('cancelBackup'); } catch { /* No data was written. */ } }
    try {
      const result = await invoke('pickBackupFile') as Pending | null | undefined;
      if (!result) return;
      setPending(result);
      if (!result.needsPassphrase) {
        setPreview({ token: result.token, encrypted: false, exported: result.exported ?? 0, version: result.version, counts: result.counts ?? {}, diff: result.diff });
      }
    } catch (reason) {
      showFailure('restore', reason);
    } finally { setBusy(''); }
  }

  async function decryptPreview() {
    if (locked) return;
    if (!pending || restorePass.length < 8) {
      setNotice({ scope: 'restore', error: '请输入备份时使用的口令（至少 8 位）。' });
      return;
    }
    setBusy('preview'); setRestoreNotice(null);
    try {
      const result = await invoke('previewBackup', { token: pending.token, passphrase: restorePass }) as Preview | undefined;
      if (result) setPreview(result);
    } catch (reason) {
      showFailure('restore', reason);
    } finally { setBusy(''); }
  }

  async function apply() {
    if (locked || !preview || !categories.length) return;
    setBusy('apply'); setRestoreNotice(null);
    let result: unknown;
    try {
      result = await invoke('applyBackup', {
        token: preview.token, passphrase: preview.encrypted ? restorePass : '', categories,
      });
    } catch (reason) {
      showFailure('restore', reason);
      resetImport();
      setBusy('');
      return;
    }
    const chosen = categories.slice();
    const expected = preview.counts;
    resetImport();
    setBusy('');
    const nextReceipt = backupReceipt(result, chosen, expected, restoreStartSettings);
    setReceipt(nextReceipt);
    setNotice({
      scope: 'restore',
      message: nextReceipt.message,
      error: nextReceipt.error,
    });
  }

  return (
    <div className="backup-settings migration-cards" data-testid="backup-settings">
      <p className="settings-section-lead">资料按记录合并去重。勾选恢复界面设置或首页时，会替换本机对应的设置。</p>

      <section className="migration-card backup-export" data-testid="backup-export" data-setting-id="export-backup">
        <header className="migration-card-head">
          <span className="migration-icon" aria-hidden="true"><Download size={20} /></span>
          <div>
            <h3>导出备份</h3>
            <p>先选格式，再按类别勾选；确认类别计数与预计大小后调起系统保存框。</p>
          </div>
        </header>
        {readOnly && <p className="backup-note" role="alert">无痕浏览不提供数据导入与导出，请切换到普通标签页。</p>}
        <div className="backup-format" role="group" aria-label="备份格式">
          <button type="button" className={format === 'plain' ? 'active' : ''} data-testid="backup-format-plain" aria-pressed={format === 'plain'}
            disabled={locked} onClick={() => { setFormat('plain'); clearExportPass(); setExportNotice(null); }}>
            <strong>普通 JSON</strong>
            <small>所选内容以明文保存，不含密码本</small>
          </button>
          <button type="button" className={format === 'encrypted' ? 'active' : ''} data-testid="backup-format-encrypted" aria-pressed={format === 'encrypted'}
            disabled={locked || state.credentialsLocked}
            title={state.credentialsLocked ? '密码本已锁定，暂不能导出包含密码的完整备份' : undefined}
            onClick={() => { setFormat('encrypted'); setExportNotice(null); }}>
            <strong>加密完整备份</strong>
            <small>含密码本 · PBKDF2 + AES-256-GCM，与安卓端互通</small>
          </button>
        </div>
        {state.credentialsLocked && <p className="backup-note" role="alert">密码本已锁定，暂不能导出包含密码的完整备份；可导出不含密码的普通备份。</p>}
        {encrypted && (
          <div className="passphrase-field">
            <label htmlFor="backup-passphrase">备份口令</label>
            <div className="passphrase-row">
              <input id="backup-passphrase" type={showExportPass ? 'text' : 'password'} data-testid="passphrase-input" autoComplete="new-password"
                placeholder="至少 8 位" maxLength={128} disabled={locked} value={exportPass}
                onChange={event => setExportPass(event.target.value)} />
              <button type="button" className="icon-btn" aria-label={showExportPass ? '隐藏口令' : '显示口令'} disabled={locked} onClick={() => setShowExportPass(!showExportPass)}>
                {showExportPass ? <EyeOff size={15} /> : <Eye size={15} />}
              </button>
            </div>
            <p className="backup-note">至少 8 位。请妥善保管：口令遗忘无法找回备份。</p>
          </div>
        )}
        <div className="backup-export-categories">
          <div className="backup-export-head">
            <strong>导出内容</strong>
            <div className="backup-presets">
              <button type="button" className="subtle" data-testid="export-preset-all" disabled={locked} onClick={() => applyPreset('all')}>全部</button>
              <button type="button" className="subtle" data-testid="export-preset-data" disabled={locked} onClick={() => applyPreset('data')}>仅数据</button>
              <button type="button" className="subtle" data-testid="export-preset-settings" disabled={locked} onClick={() => applyPreset('settings')}>仅设置</button>
            </div>
          </div>
          <div className="export-categories">
            {ALL_CATEGORIES.map(key => {
              const disabled = locked || (key === 'credentials' && !encrypted);
              const checked = key === 'credentials' ? (encrypted && !!exportSel[key]) : !!exportSel[key];
              return (
                <label key={key} className={disabled ? 'is-disabled' : ''}>
                  <input type="checkbox" data-testid={`export-category-${key}`} disabled={disabled} checked={checked}
                    onChange={event => setExportSel({ ...exportSel, [key]: event.target.checked })} />
                  <span>
                    {LABELS[key]}{' '}
                    <small>{key === 'credentials' ? (encrypted ? `${categoryCount(state, key)} 条` : '仅加密完整备份包含') : key === 'settings' ? `${categoryCount(state, key)} 项` : key === 'startSettings' ? '1 组，含首页布局' : `${categoryCount(state, key)} 条`}</small>
                  </span>
                </label>
              );
            })}
          </div>
        </div>
        <p className="backup-estimate" data-testid="backup-estimate">{estimateText}</p>
        <div className="backup-actions">
          <button type="button" className="primary" data-testid={encrypted ? 'backup-export-encrypted' : 'backup-export-plain'}
            disabled={locked || !selectedExport.length || (encrypted && state.credentialsLocked)} onClick={() => void exportData(encrypted)}>
            {encrypted ? <KeyRound size={15} /> : <Download size={15} />}
            {encrypted ? '导出加密完整备份' : '导出普通备份（不含密码）'}
          </button>
        </div>
        {busy === 'export' && <p role="status" className="backup-status">正在处理，请稍候…</p>}
        {exportNotice?.message && <p role="status" className="backup-status" data-testid="backup-message">{exportNotice.message}</p>}
        {exportNotice?.error && <p role="alert" className="backup-error" data-testid="backup-error">{exportNotice.error}
          {exportNotice.code && <small className="action-error-code" data-testid="backup-error-code">{exportNotice.code}</small>}</p>}
      </section>

      <section className="migration-card backup-restore" data-testid="backup-restore" data-setting-id="restore-backup">
        <header className="migration-card-head">
          <span className="migration-icon" aria-hidden="true"><Upload size={20} /></span>
          <div>
            <h3>恢复数据</h3>
            <p>重复记录保留本机版本。界面设置与首页默认不恢复。</p>
          </div>
        </header>
        <ol className="backup-steps" aria-label="恢复步骤">
          <li data-testid="restore-step-1" className={step === 1 ? 'active' : step > 1 ? 'done' : ''} aria-current={step === 1 ? 'step' : undefined}><b>1</b><span>选择文件</span></li>
          <li data-testid="restore-step-2" className={step === 2 ? 'active' : step > 2 ? 'done' : ''} aria-current={step === 2 ? 'step' : undefined}><b>2</b><span>预览差异</span></li>
          <li data-testid="restore-step-3" className={step === 3 ? 'active' : ''} aria-current={step === 3 ? 'step' : undefined}><b>3</b><span>回执</span></li>
        </ol>

        {step === 1 && (
          <div className="backup-step-body" data-testid="backup-step-pick">
            <p className="backup-step-lead">选择由 Mica 导出的 JSON 备份；加密文件会在本步要求输入口令，口令错误不会改动本机数据。</p>
            <div className="backup-actions">
              <button type="button" className="primary" data-testid="backup-import-pick" disabled={locked} onClick={() => void pickFile()}>
                <Upload size={15} />选择备份文件
              </button>
            </div>
            {pending && pending.needsPassphrase && (
              <div className="backup-import" data-testid="backup-import">
                <strong>加密完整备份</strong>
                <p>这是一份口令加密的完整备份。请输入备份时使用的口令，再解密预览。</p>
                <div className="passphrase-row">
                  <input type={showRestorePass ? 'text' : 'password'} data-testid="restore-passphrase" aria-label="恢复备份口令" autoComplete="off"
                    placeholder="备份口令（至少 8 位）" maxLength={128} disabled={locked} value={restorePass}
                    onChange={event => setRestorePass(event.target.value)} />
                  <button type="button" className="icon-btn" aria-label={showRestorePass ? '隐藏口令' : '显示口令'} disabled={locked} onClick={() => setShowRestorePass(!showRestorePass)}>
                    {showRestorePass ? <EyeOff size={15} /> : <Eye size={15} />}
                  </button>
                </div>
                <div className="backup-actions">
                  <button type="button" className="primary" data-testid="backup-preview" disabled={locked} onClick={() => void decryptPreview()}>
                    <Check size={15} />解密并预览
                  </button>
                  <button type="button" className="subtle" disabled={locked} onClick={() => void clearImport()}><X size={15} />取消</button>
                </div>
              </div>
            )}
          </div>
        )}

        {step === 2 && preview && (
          <div className="backup-import" data-testid="backup-preview-result">
            <strong>{preview.encrypted ? '加密完整备份' : '普通备份'} · {new Date(preview.exported).toLocaleString('zh-CN')}</strong>
            <p className="backup-meta" data-testid="backup-preview-meta">
              {preview.version ? `来源版本 v${preview.version} · ` : ''}
              {!onlySettings && (preview.diff
                ? `预计新增 ${diffTotals.added} 条，重复 ${diffTotals.duplicates} 条，超出容量 ${diffTotals.capacity} 条。`
                : '预览数量是备份中的有效记录数，不是实际新增数。')}
              {!!replacements.length && `将替换本机${replacements.join('和')}。`}
            </p>
            <div className="backup-categories">
              {available.map(key => {
                const added = preview.diff?.added?.[key], duplicates = preview.diff?.duplicates?.[key], capacity = preview.diff?.capacity?.[key];
                const suffix = key === 'settings'
                  ? `${preview.counts[key]} 项 · 覆盖型变更：将替换当前设置`
                  : key === 'startSettings'
                    ? '覆盖型变更：整组替换，不合并快捷网站'
                    : added !== undefined
                      ? `${preview.counts[key]} 条 · 新增 ${added}／重复 ${duplicates ?? 0}／超额 ${capacity ?? 0}`
                      : `${preview.counts[key]} 条`;
                return (
                  <label key={key}>
                    <input type="checkbox" data-testid={`restore-category-${key}`} disabled={locked} checked={!!selection[key]}
                      onChange={event => setSelection({ ...selection, [key]: event.target.checked })} />
                    <span>{LABELS[key]} <small>{suffix}</small></span>
                  </label>
                );
              })}
            </div>
            <p className="backup-note">
              {!available.length ? '这份备份里没有可导入的数据。' : !categories.length ? '请至少选择一类数据。'
                : categories.includes('scripts') ? '新增脚本沿用备份中的启用状态。不信任脚本来源时，请取消勾选「用户脚本」。'
                  : onlySettings ? '如需保留本机设置，请先另存一份备份。'
                    : '重复或超出容量的记录会跳过。'}
            </p>
            <div className="backup-step-actions">
              <button type="button" className="primary" data-testid="backup-apply" disabled={locked || !categories.length} onClick={() => void apply()}>
                <Check size={15} />{applyLabel}
              </button>
              <button type="button" className="subtle" disabled={locked} onClick={() => void clearImport()}><X size={15} />取消</button>
            </div>
          </div>
        )}

        {step === 3 && receipt && (
          <div className="backup-receipt" data-testid="backup-receipt">
            <strong data-testid="backup-receipt-title">{receipt.outcome === 'complete' ? <ShieldCheck size={16} /> : <ShieldAlert size={16} />}{receipt.title}</strong>
            <ul>
              {receipt.rows.map(row => (
                <li key={row.key} data-testid={`backup-receipt-${row.key}`} data-ok={row.ok ? 'true' : 'false'}>
                  <span>{row.label}</span>
                  <small>{row.text}</small>
                  {row.code && <small className="action-error-code" data-testid="backup-receipt-code">{row.code}</small>}
                </li>
              ))}
            </ul>
            <div className="backup-step-actions">
              {receipt.retryAllowed && (
                <button type="button" className="subtle" data-testid="backup-retry" disabled={locked} onClick={() => void pickFile()}>
                  <RefreshCw size={15} />重新选择文件
                </button>
              )}
              <button type="button" className="primary" data-testid="backup-done" disabled={locked}
                onClick={() => { setReceipt(null); setRestoreNotice(null); }}>
                {receipt.outcome === 'complete' ? <><Check size={15} />完成</> : <><X size={15} />关闭回执</>}
              </button>
            </div>
          </div>
        )}

        {busy && busy !== 'export' && <p role="status" className="backup-status">正在处理，请稍候…</p>}
        {restoreNotice?.message && <p role="status" className="backup-status" data-testid="backup-message">{restoreNotice.message}</p>}
        {restoreNotice?.error && <p role="alert" className="backup-error" data-testid="backup-error">{restoreNotice.error}
          {restoreNotice.code && <small className="action-error-code" data-testid="backup-error-code">{restoreNotice.code}</small>}</p>}
      </section>
    </div>
  );
}
