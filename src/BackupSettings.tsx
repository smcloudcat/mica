import { useEffect, useState, type MutableRefObject } from 'react';
import { Check, Download, Eye, EyeOff, KeyRound, RefreshCw, ShieldCheck, Upload, X } from 'lucide-react';
import type { Snapshot } from './types';
import { isWallpaperImage, readStartSettings, saveStartSettings, validateLinks, type StartSettings } from './start-settings';

type Counts = Record<string, number>;
type Diff = { added?: Counts; duplicates?: Counts; capacity?: Counts; settings?: number; startSettings?: number };
type Receipt = {
  added: Counts; skipped: Counts; duplicates: Counts; capacity: Counts; errors?: Record<string, string>;
  settingsRestored: boolean; settingsError?: string; startSettings?: unknown;
};
type Pending = { token: string; encrypted: boolean; needsPassphrase: boolean; exported?: number; version?: string; counts?: Counts; diff?: Diff };
type Preview = { token: string; encrypted: boolean; exported: number; version?: string; counts: Counts; diff?: Diff };
type Notice = { scope: 'export' | 'restore'; message?: string; error?: string };
type ReceiptRow = { key: string; label: string; text: string; ok: boolean };

const LABELS: Record<string, string> = {
  bookmarks: '我的收藏', history: '浏览足迹', searchQueries: '搜索记录',
  credentials: '密码本（含密码）', scripts: '用户脚本', settings: '界面设置', startSettings: '首页快捷网站与壁纸',
};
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
  if (key === 'settings') return Object.keys(state.settings ?? {}).filter(name => (state.settings as Record<string, unknown>)[name] !== undefined).length;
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
  const [passphrase, setPassphrase] = useState('');
  const [showPass, setShowPass] = useState(false);
  const [busy, setBusy] = useState('');
  const [notice, setNotice] = useState<Notice | null>(null);
  const [pending, setPending] = useState<Pending | null>(null);
  const [preview, setPreview] = useState<Preview | null>(null);
  const [selection, setSelection] = useState<Record<string, boolean>>(defaultRestoreSelection);
  const [receipt, setReceipt] = useState<{ rows: ReceiptRow[]; ok: boolean } | null>(null);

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
  const diffTotals = (() => {
    const totals = { added: 0, duplicates: 0, capacity: 0 };
    if (!preview?.diff) return totals;
    for (const key of DATA_CATEGORIES) {
      if (!available.includes(key)) continue;
      totals.added += preview.diff.added?.[key] ?? 0;
      totals.duplicates += preview.diff.duplicates?.[key] ?? 0;
      totals.capacity += preview.diff.capacity?.[key] ?? 0;
    }
    return totals;
  })();

  const resetImport = () => { setPending(null); setPreview(null); setSelection(defaultRestoreSelection()); };

  useEffect(() => {
    if (!backRef) return;
    backRef.current = () => {
      if (!pending && !preview && !receipt) return false;
      if (typeof window !== 'undefined' && typeof window.confirm === 'function'
        && !window.confirm('恢复尚未完成，返回将丢弃已选择的备份文件。继续返回？')) return true;
      resetImport(); setReceipt(null); setPassphrase(''); setShowPass(false);
      setNotice(null);
      try { void invoke('cancelBackup'); } catch { /* No data was written. */ }
      return false;
    };
    return () => { if (backRef) backRef.current = null; };
  }, [pending, preview, receipt, backRef, invoke]);

  async function clearImport() {
    if (locked) return;
    resetImport(); setReceipt(null); setPassphrase(''); setShowPass(false);
    setNotice(null);
    setBusy('cancel');
    try { await invoke('cancelBackup'); } catch { /* No data was written. */ }
    finally { setBusy(''); }
  }

  async function restartPick() {
    if (locked) return;
    resetImport(); setReceipt(null); setPassphrase(''); setShowPass(false);
    setNotice(null);
    await pickFile();
  }

  function applyPreset(kind: 'all' | 'data' | 'settings') {
    if (kind === 'all') setExportSel(Object.fromEntries(ALL_CATEGORIES.map(key => [key, true])));
    else if (kind === 'data') setExportSel(Object.fromEntries(ALL_CATEGORIES.map(key => [key, DATA_CATEGORIES.includes(key)])));
    else setExportSel(Object.fromEntries(ALL_CATEGORIES.map(key => [key, key === 'settings' || key === 'startSettings'])));
  }

  async function exportData(encryptedBackup: boolean) {
    if (locked) return;
    if (encryptedBackup && passphrase.length < 8) {
      setNotice({ scope: 'export', error: '请先填写至少 8 位的备份口令。' });
      return;
    }
    const picked = ALL_CATEGORIES.filter(key => exportSel[key] && (key !== 'credentials' || encryptedBackup));
    if (!picked.length) {
      setNotice({ scope: 'export', error: '请至少选择一类要导出的数据。' });
      return;
    }
    setBusy('export'); setNotice(null);
    try {
      const result = await invoke('exportBackup', {
        encrypted: encryptedBackup, passphrase: encryptedBackup ? passphrase : undefined,
        startSettings: readStartSettings(), categories: picked,
      }) as { file: string; bytes: number; encrypted: boolean; counts?: Counts } | null | undefined;
      if (!result) return;
      const summary = result.counts ? Object.entries(result.counts).filter(([, n]) => n > 0)
        .map(([key, n]) => `${LABELS[key] || key} ${n}`).join('、') : '';
      setNotice({
        scope: 'export',
        message: `已导出 ${result.file}（${(result.bytes / 1024).toFixed(1)} KB，${result.encrypted ? '口令加密' : '不含密码'}）。${summary ? `包含：${summary}。` : ''}`,
      });
    } catch (reason) {
      const detail = reason instanceof Error ? reason.message : '操作未完成';
      if (!/^(已取消|用户取消|取消操作|cancell?ed)$/i.test(detail)) setNotice({ scope: 'export', error: detail });
    } finally { setBusy(''); }
  }

  async function pickFile() {
    if (locked) return;
    if (pending) { resetImport(); try { await invoke('cancelBackup'); } catch { /* No data was written. */ } }
    setReceipt(null); setPassphrase(''); setShowPass(false);
    setBusy('pick'); setNotice(null);
    try {
      const result = await invoke('pickBackupFile') as Pending | null | undefined;
      if (!result) return;
      setPending(result);
      if (!result.needsPassphrase) {
        setPreview({ token: result.token, encrypted: false, exported: result.exported ?? 0, version: result.version, counts: result.counts ?? {}, diff: result.diff });
      }
    } catch (reason) {
      const detail = reason instanceof Error ? reason.message : '操作未完成';
      if (!/^(已取消|用户取消|取消操作|cancell?ed)$/i.test(detail)) setNotice({ scope: 'restore', error: detail });
    } finally { setBusy(''); }
  }

  async function decryptPreview() {
    if (locked) return;
    if (!pending || passphrase.length < 8) {
      setNotice({ scope: 'restore', error: '请输入备份时使用的口令（至少 8 位）。' });
      return;
    }
    setBusy('preview'); setNotice(null);
    try {
      const result = await invoke('previewBackup', { token: pending.token, passphrase }) as Preview | undefined;
      if (result) setPreview(result);
    } catch (reason) {
      const detail = reason instanceof Error ? reason.message : '操作未完成';
      if (!/^(已取消|用户取消|取消操作|cancell?ed)$/i.test(detail)) setNotice({ scope: 'restore', error: detail });
    } finally { setBusy(''); }
  }

  async function apply() {
    if (locked || !preview || !categories.length) return;
    setBusy('apply'); setNotice(null);
    let result: Receipt | undefined;
    try {
      result = await invoke('applyBackup', {
        token: preview.token, passphrase: preview.encrypted ? passphrase : '', categories,
      }) as Receipt | undefined;
    } catch (reason) {
      const detail = reason instanceof Error ? reason.message : '操作未完成';
      if (!/^(已取消|用户取消|取消操作|cancell?ed)$/i.test(detail)) setNotice({ scope: 'restore', error: detail });
      resetImport(); setPassphrase(''); setShowPass(false);
      setBusy('');
      return;
    }
    const chosen = categories.slice();
    resetImport(); setPassphrase(''); setShowPass(false);
    setBusy('');
    if (!result) return;
    const details: string[] = [], failures: string[] = [];
    const rows: ReceiptRow[] = [];
    for (const key of chosen) {
      if (key === 'settings') {
        const ok = result.settingsRestored && !result.settingsError;
        if (ok) { details.push('界面设置已恢复'); rows.push({ key, label: LABELS[key], text: '界面设置已恢复', ok }); }
        else {
          const text = `界面设置未完全恢复：${result.settingsError || '请检查设置'}`;
          failures.push(text); rows.push({ key, label: LABELS[key], text, ok: false });
        }
      } else if (key === 'startSettings') {
        if (restoreStartSettings(result.startSettings)) { details.push('首页快捷网站与壁纸已恢复'); rows.push({ key, label: LABELS[key], text: '首页快捷网站与壁纸已恢复', ok: true }); }
        else { failures.push('首页设置保存失败，请检查本机存储空间'); rows.push({ key, label: LABELS[key], text: '首页设置保存失败，请检查本机存储空间', ok: false }); }
      } else {
        const added = result.added[key] ?? 0, skipped = result.skipped[key] ?? 0;
        const duplicates = result.duplicates?.[key] ?? 0, capacity = result.capacity?.[key] ?? 0;
        const detail = `新增 ${added}，跳过 ${skipped}（重复 ${duplicates}，容量不足 ${capacity}）`;
        details.push(`${LABELS[key]}：${detail}`);
        const error = result.errors?.[key] || (skipped > duplicates + capacity ? '有记录未能写入' : '');
        if (error) failures.push(`${LABELS[key]}：${error}`);
        rows.push({ key, label: LABELS[key], text: error ? `${detail}；${error}` : detail, ok: !error });
      }
    }
    setReceipt({ rows, ok: !failures.length });
    setNotice({
      scope: 'restore',
      message: details.length ? `${failures.length ? '导入结果' : '导入完成'}：${details.join('；')}。` : undefined,
      error: failures.length ? `${failures.join('；')}。` : undefined,
    });
  }

  return (
    <div className="backup-settings migration-cards" data-testid="backup-settings">
      <p className="settings-section-lead">把本机数据带走，或从另一台设备迁回。普通备份不含密码本；导入始终合并去重，不覆盖已有记录。</p>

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
            disabled={locked} onClick={() => { setFormat('plain'); setNotice(current => current?.scope === 'export' ? null : current); }}>
            <strong>普通 JSON</strong>
            <small>不含密码本，可读、便于排查</small>
          </button>
          <button type="button" className={format === 'encrypted' ? 'active' : ''} data-testid="backup-format-encrypted" aria-pressed={format === 'encrypted'}
            disabled={locked || state.credentialsLocked}
            title={state.credentialsLocked ? '密码本已锁定，暂不能导出包含密码的完整备份' : undefined}
            onClick={() => { setFormat('encrypted'); setNotice(current => current?.scope === 'export' ? null : current); }}>
            <strong>加密完整备份</strong>
            <small>含密码本 · PBKDF2 + AES-256-GCM，与安卓端互通</small>
          </button>
        </div>
        {state.credentialsLocked && <p className="backup-note" role="alert">密码本已锁定，暂不能导出包含密码的完整备份；可导出不含密码的普通备份。</p>}
        {encrypted && (
          <div className="passphrase-field">
            <label htmlFor="backup-passphrase">备份口令</label>
            <div className="passphrase-row">
              <input id="backup-passphrase" type={showPass ? 'text' : 'password'} data-testid="passphrase-input" autoComplete="new-password"
                placeholder="至少 8 位" maxLength={128} disabled={locked} value={passphrase}
                onChange={event => setPassphrase(event.target.value)} />
              <button type="button" className="icon-btn" aria-label={showPass ? '隐藏口令' : '显示口令'} disabled={locked} onClick={() => setShowPass(!showPass)}>
                {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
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
                    <small>{key === 'credentials' ? (encrypted ? `${categoryCount(state, key)} 条` : '仅加密完整备份包含') : key === 'settings' ? `${categoryCount(state, key)} 项` : key === 'startSettings' ? '恢复首页' : `${categoryCount(state, key)} 条`}</small>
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
        {notice?.scope === 'export' && notice.message && <p role="status" className="backup-status" data-testid="backup-message">{notice.message}</p>}
        {notice?.scope === 'export' && notice.error && <p role="alert" className="backup-error" data-testid="backup-error">{notice.error}</p>}
      </section>

      <section className="migration-card backup-restore" data-testid="backup-restore" data-setting-id="restore-backup">
        <header className="migration-card-head">
          <span className="migration-icon" aria-hidden="true"><Upload size={20} /></span>
          <div>
            <h3>恢复数据</h3>
            <p>固定三步：选择文件 → 预览差异 → 回执。合并去重，不覆盖已有记录。</p>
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
                  <input type={showPass ? 'text' : 'password'} data-testid="restore-passphrase" autoComplete="off"
                    placeholder="备份口令（至少 8 位）" maxLength={128} disabled={locked} value={passphrase}
                    onChange={event => setPassphrase(event.target.value)} />
                  <button type="button" className="icon-btn" aria-label={showPass ? '隐藏口令' : '显示口令'} disabled={locked} onClick={() => setShowPass(!showPass)}>
                    {showPass ? <EyeOff size={15} /> : <Eye size={15} />}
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
              {preview.diff
                ? `预计新增 ${diffTotals.added} 条，重复 ${diffTotals.duplicates} 条，超出容量 ${diffTotals.capacity} 条。`
                : '预览数量是备份中的有效记录数，不是实际新增数。'}
            </p>
            <div className="backup-categories">
              {available.map(key => {
                const added = preview.diff?.added?.[key], duplicates = preview.diff?.duplicates?.[key], capacity = preview.diff?.capacity?.[key];
                const suffix = key === 'settings'
                  ? `${preview.counts[key]} 项 · 覆盖型变更：将替换当前设置`
                  : key === 'startSettings'
                    ? '覆盖型变更：将替换当前首页'
                    : key === 'scripts'
                      ? `${preview.counts[key]} 条 · 导入后建议先停用`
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
                : '界面设置与首页设置属于覆盖型变更，默认不勾选；重复或超出容量的记录会跳过，脚本导入后建议先停用再启用。'}
            </p>
            <div className="backup-step-actions">
              <button type="button" className="primary" data-testid="backup-apply" disabled={locked || !categories.length} onClick={() => void apply()}>
                <Check size={15} />合并导入
              </button>
              <button type="button" className="subtle" disabled={locked} onClick={() => void clearImport()}><X size={15} />取消</button>
            </div>
          </div>
        )}

        {step === 3 && receipt && (
          <div className="backup-receipt" data-testid="backup-receipt">
            <strong><ShieldCheck size={16} />{receipt.ok ? '导入完成' : '导入部分完成'}</strong>
            <ul>
              {receipt.rows.map(row => (
                <li key={row.key} data-ok={row.ok ? 'true' : 'false'}>
                  <span>{row.label}</span>
                  <small>{row.text}</small>
                </li>
              ))}
            </ul>
            <div className="backup-step-actions">
              {!receipt.ok && (
                <button type="button" className="subtle" data-testid="backup-retry" disabled={locked} onClick={() => void restartPick()}>
                  <RefreshCw size={15} />重新选择文件
                </button>
              )}
              <button type="button" className="primary" data-testid="backup-done" disabled={locked}
                onClick={() => { setReceipt(null); setNotice(null); }}>
                <Check size={15} />完成
              </button>
            </div>
          </div>
        )}

        {busy && busy !== 'export' && <p role="status" className="backup-status">正在处理，请稍候…</p>}
        {notice?.scope === 'restore' && notice.message && <p role="status" className="backup-status" data-testid="backup-message">{notice.message}</p>}
        {notice?.scope === 'restore' && notice.error && <p role="alert" className="backup-error" data-testid="backup-error">{notice.error}</p>}
      </section>
    </div>
  );
}
