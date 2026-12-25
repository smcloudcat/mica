import { useRef, useState, type ChangeEvent } from "react";
import {
  Check,
  Code2,
  FileCode2,
  FileUp,
  LoaderCircle,
  Plus,
  Shield,
  Trash2,
} from "lucide-react";
import { bridge, isPreview } from "./bridge";
import type { Snapshot, UserScriptMetadata, UserScriptSummary } from "./types";

const MAX_SOURCE_BYTES = 256 * 1024;
const encoder = new TextEncoder();
const EXAMPLE_SOURCE = `// ==UserScript==
// @name         Mica 示例徽标
// @version      1.0.0
// @description  仅在 example.com 增加一个不访问网络的小徽标，并记录运行次数。
// @match        https://example.com/*
// @grant        GM_addStyle
// @grant        GM_getValue
// @grant        GM_setValue
// @run-at       document-end
// ==/UserScript==

(() => {
  'use strict';
  if (document.getElementById('mica-example-badge')) return;
  const runs = Number(GM_getValue('runs', 0)) + 1;
  GM_setValue('runs', runs);
  GM_addStyle(\`
    #mica-example-badge {
      position: fixed; right: 16px; bottom: 16px;
      padding: 8px 12px; border-radius: 8px;
      background: #294567; color: #ffffff;
      font: 12px system-ui, sans-serif; z-index: 2147483647;
      pointer-events: none;
    }
  \`);
  const badge = document.createElement('span');
  badge.id = 'mica-example-badge';
  badge.textContent = 'Mica 示例脚本已运行 ' + runs + ' 次';
  document.body.appendChild(badge);
})();
`;

function readMetadata(value: unknown): UserScriptMetadata {
  if (!value || typeof value !== "object")
    throw new Error("未收到脚本元数据，请重新预览。");
  const data = value as Record<string, unknown>;
  if (
    typeof data.name !== "string" ||
    !data.name.trim() ||
    typeof data.version !== "string" ||
    typeof data.description !== "string" ||
    !Array.isArray(data.matches) ||
    !data.matches.length ||
    !data.matches.every((pattern) => typeof pattern === "string") ||
    !Array.isArray(data.excludeMatches) ||
    !data.excludeMatches.every((pattern) => typeof pattern === "string") ||
    !Array.isArray(data.requires) ||
    !data.requires.every((url) => typeof url === "string") ||
    !Array.isArray(data.grants) ||
    !data.grants.every((grant) => typeof grant === "string") ||
    typeof data.runAt !== "string"
  )
    throw new Error("脚本元数据格式不受支持，请检查应用版本。");
  return {
    name: data.name,
    version: data.version,
    description: data.description,
    matches: [...data.matches] as string[],
    excludeMatches: [...data.excludeMatches] as string[],
    requires: [...data.requires] as string[],
    grants: [...data.grants] as string[],
    runAt: data.runAt,
  };
}

function Patterns({ metadata }: { metadata: UserScriptMetadata }) {
  return (
    <dl className="script-patterns">
      <div>
        <dt>生效范围 · @match</dt>
        <dd>
          {metadata.matches.map((pattern, index) => (
            <code key={`${index}-${pattern}`}>{pattern}</code>
          ))}
        </dd>
      </div>
      <div>
        <dt>排除范围 · @exclude-match</dt>
        <dd>
          {metadata.excludeMatches.length ? (
            metadata.excludeMatches.map((pattern, index) => (
              <code key={`${index}-${pattern}`}>{pattern}</code>
            ))
          ) : (
            <span>未声明排除范围</span>
          )}
        </dd>
      </div>
      <div>
        <dt>依赖脚本 · @require</dt>
        <dd>
          {metadata.requires.length ? (
            metadata.requires.map((url, index) => <code key={`${index}-${url}`}>{url}</code>)
          ) : (
            <span>无</span>
          )}
        </dd>
      </div>
      <div>
        <dt>GM 能力 · @grant</dt>
        <dd>
          {metadata.grants.length ? (
            metadata.grants.map((grant) => <code key={grant}>{grant}</code>)
          ) : (
            <span>未声明（仅普通网页权限）</span>
          )}
        </dd>
      </div>
      <div>
        <dt>执行时机 · @run-at</dt>
        <dd><code>{metadata.runAt}</code></dd>
      </div>
    </dl>
  );
}

export default function UserScriptsPanel({
  scripts,
  platform,
  notify,
}: {
  scripts: UserScriptSummary[];
  platform: Snapshot["platform"];
  notify: (message: string) => void;
}) {
  const [source, setSource] = useState("");
  const [fileName, setFileName] = useState("");
  const [preview, setPreview] = useState<{
    source: string;
    metadata: UserScriptMetadata;
  } | null>(null);
  const [busy, setBusy] = useState("");
  const [error, setError] = useState("");
  const [message, setMessage] = useState("");
  const [pendingDelete, setPendingDelete] = useState<string | null>(null);
  const fileInput = useRef<HTMLInputElement>(null);
  const locked = useRef(false);
  const revision = useRef(0);
  const sourceSize = encoder.encode(source).byteLength;
  const enabledCount = scripts.filter((script) => script.enabled).length;
  const validPreview = preview !== null && preview.source === source;

  const replaceSource = (next: string, name = "") => {
    revision.current += 1;
    setPreview(null);
    setError("");
    setMessage("");
    setSource(next);
    setFileName(name);
  };

  const run = async (key: string, action: () => Promise<void>) => {
    if (locked.current) return;
    locked.current = true;
    setBusy(key);
    setError("");
    setMessage("");
    try {
      await action();
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : "操作未完成，请重试。");
    } finally {
      locked.current = false;
      setBusy("");
    }
  };

  const importFile = (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.currentTarget.files?.[0];
    event.currentTarget.value = "";
    if (locked.current) return;
    // A file selection always invalidates the previous preview, even if reading fails.
    replaceSource("");
    if (!file) return;
    void run("read", async () => {
      if (!file.name.toLowerCase().endsWith(".user.js"))
        throw new Error("请选择以 .user.js 结尾的用户脚本文件。");
      if (file.size > MAX_SOURCE_BYTES)
        throw new Error("脚本文件不能超过 256 KiB；尚未读取该文件。");
      const text = await file.text();
      if (encoder.encode(text).byteLength > MAX_SOURCE_BYTES)
        throw new Error("脚本源码的 UTF-8 大小不能超过 256 KiB。");
      replaceSource(text, file.name);
    });
  };

  const previewSource = () => {
    if (locked.current) return;
    const exactSource = source;
    const currentRevision = revision.current;
    setPreview(null);
    void run("preview", async () => {
      if (!exactSource.trim()) throw new Error("请先粘贴或导入脚本源码。");
      if (encoder.encode(exactSource).byteLength > MAX_SOURCE_BYTES)
        throw new Error("脚本源码的 UTF-8 大小不能超过 256 KiB。");
      const metadata = readMetadata(
        await bridge.invoke("previewUserScript", { source: exactSource }),
      );
      if (revision.current !== currentRevision) return;
      setPreview({ source: exactSource, metadata });
    });
  };

  const installSource = () => {
    if (locked.current || !preview || preview.source !== source) return;
    // Use the immutable, validated source, never the possibly changed editor contents.
    const exactSource = preview.source;
    void run("install", async () => {
      const result = await bridge.invoke("installUserScript", { source: exactSource });
      if (result === null) {
        setMessage("已取消安装，未添加脚本。");
        return;
      }
      if (!result || typeof result !== "object" || !("id" in result))
        throw new Error("应用未返回安装结果，请核对下方脚本列表后重试。");
      replaceSource("");
      notify("用户脚本已安装，默认关闭。启用后请重新加载匹配的网页。");
    });
  };

  // 已有脚本时导入卡折叠为次级入口：摘要行已给出标题与提示，展开后不再重复标题。
  const renderImportCard = (secondary: boolean) => (
      <div className="settings-card script-import-card">
        {!secondary && (
          <div className="card-heading">
            <span className="feature-icon"><FileCode2 size={20} /></span>
            <div>
              <h3>导入用户脚本</h3>
              <p>先查看源码，再预览范围；安装前由原生应用再次确认。</p>
            </div>
          </div>
        )}
        <div className="script-source-tools">
          {platform !== "android" && (
            <>
              <input
                type="file"
                ref={fileInput}
                accept=".user.js"
                className="script-file-input"
                aria-label="导入本地 .user.js 文件"
                data-testid="script-import"
                disabled={!!busy}
                onChange={importFile}
              />
              <button
                type="button"
                className="subtle"
                data-testid="script-file-button"
                disabled={!!busy}
                onClick={() => fileInput.current?.click()}
              >
                <FileUp size={15} />导入 .user.js 文件
              </button>
            </>
          )}
          <button
            type="button"
            className="subtle"
            data-testid="script-example"
            disabled={!!busy}
            onClick={() => {
              if (!locked.current) replaceSource(EXAMPLE_SOURCE, "示例脚本（尚未安装）");
            }}
          >
            <Code2 size={15} />填入示例脚本
          </button>
          <span>上限 256 KiB · 不从网络下载源码</span>
        </div>
        {platform === "android" && (
          <p className="script-input-help">Android 目前支持粘贴源码；不申请任意文件访问权限。</p>
        )}
        <label htmlFor="script-source">脚本源码</label>
        <textarea
          id="script-source"
          className="script-source"
          data-testid="script-source"
          aria-describedby="script-source-help"
          rows={12}
          spellCheck={false}
          autoCapitalize="off"
          autoCorrect="off"
          autoComplete="off"
          maxLength={MAX_SOURCE_BYTES}
          placeholder={"// ==UserScript==\n// @name 我的脚本\n// @match https://example.com/*\n// @grant none\n// ==/UserScript==\n"}
          value={source}
          disabled={!!busy}
          onChange={(event) => {
            if (!locked.current) replaceSource(event.target.value);
          }}
        />
        <div className="script-source-meta" id="script-source-help">
          <span>{fileName || "粘贴完整的 UserScript 头和 JavaScript 源码"}</span>
          <span className={sourceSize > MAX_SOURCE_BYTES ? "script-error-text" : ""}>
            {(sourceSize / 1024).toFixed(1)} / 256 KiB（UTF-8）
          </span>
        </div>
        <div className="script-preview-actions">
          <p>编辑源码或更换文件后，必须重新预览。示例只匹配 example.com，不访问网络。</p>
          <button
            type="button"
            className="primary"
            data-testid="script-preview"
            disabled={!!busy || !source.trim() || sourceSize > MAX_SOURCE_BYTES}
            onClick={previewSource}
          >
            {busy === "preview" || busy === "read" ? <LoaderCircle size={16} className="spin" /> : <FileCode2 size={16} />}
            {busy === "read" ? "读取文件…" : busy === "preview" ? "预览中…" : "预览脚本"}
          </button>
        </div>
        {isPreview && (
          <p className="script-input-help">当前为界面演示：仅作基础元数据检查，不是完整原生校验或安全审计；不会执行、安装脚本。</p>
        )}
        {validPreview && preview && (
          <section className="script-preview-card" aria-labelledby="script-preview-title" data-testid="script-metadata">
            <div className="script-preview-heading">
              <span className="script-status"><Check size={15} />{isPreview ? "基础信息演示" : "元数据预览"}</span>
              <span className="muted">安装后默认关闭</span>
            </div>
            <h3 id="script-preview-title">{preview.metadata.name}<span>v{preview.metadata.version || "未声明"}</span></h3>
            <p className="script-description">{preview.metadata.description || "作者未提供描述。"}</p>
            <Patterns metadata={preview.metadata} />
            <div className="script-install-row">
              <p>请确认以上作用范围并自行审阅源码。下一步将在应用原生对话框确认权限。</p>
              <button type="button" className="primary" data-testid="script-install" disabled={!!busy} onClick={installSource}>
                {busy === "install" ? <LoaderCircle size={16} className="spin" /> : <Plus size={16} />}
                {busy === "install" ? "等待确认…" : "安装（默认关闭）"}
              </button>
            </div>
          </section>
        )}
        {error && <p className="script-feedback script-error-text" role="alert">{error}</p>}
        {message && <p className="script-feedback" role="status">{message}</p>}
      </div>
  );

  return (
    <div className="scripts-panel" data-testid="scripts-panel">
      <div className="panel-intro scripts-intro">
        <p>用少量页面脚本，调整熟悉的网站。源码和配置只保存在本机。</p>
        <span className="pill">{scripts.length} 个脚本 · {enabledCount} 个已启用</span>
      </div>
      <div className="script-warning" role="note">
        <Shield size={19} />
        <div>
          <strong>只安装你信任并审阅过的脚本</strong>
          <p>脚本可读取、修改或发送匹配网站中你能访问的数据。名称、描述和匹配范围由作者声明，不代表已通过安全审计。</p>
        </div>
      </div>
      {!scripts.length && renderImportCard(false)}
      <div className="section-heading scripts-list-heading">
        <h2>已安装脚本 <span>{scripts.length.toString().padStart(2, "0")}</span></h2>
        <span className="muted" data-testid="script-enabled-count">{enabledCount} 个已启用</span>
      </div>
      {scripts.length === 0 ? (
        <div className="empty scripts-empty">
          <span><Code2 size={29} /></span>
          <h3>从一个小小的改动开始。</h3>
          <p>可以先填入示例脚本，查看它的源码与生效范围。<br />不会自动安装或启用。</p>
        </div>
      ) : (
        <div className="script-list">
          {scripts.map((script) => (
            <article className={`script-card ${script.enabled ? "enabled" : ""}`} key={script.id} data-testid="script-card">
              <div className="script-card-heading">
                <span className="feature-icon"><FileCode2 size={19} /></span>
                <div className="script-card-title">
                  <h3>{script.name}</h3>
                  <p>v{script.version || "未声明"} · {script.enabled ? "已启用" : "已关闭"}</p>
                </div>
                <button
                  type="button"
                  role="switch"
                  aria-label={`${script.enabled ? "停用" : "启用"}脚本 ${script.name}`}
                  title={`${script.enabled ? "停用" : "启用"}后请重新加载网页`}
                  aria-checked={script.enabled}
                  className={`toggle ${script.enabled ? "on" : ""}`}
                  data-testid={`script-toggle-${script.id}`}
                  disabled={!!busy}
                  onClick={() => void run(`toggle-${script.id}`, async () => {
                    await bridge.invoke("setUserScriptEnabled", { id: script.id, enabled: !script.enabled });
                  })}
                ><i /></button>
                <button
                  type="button"
                  className="icon-btn"
                  aria-label={`删除脚本 ${script.name}`}
                  title={`删除脚本 ${script.name}`}
                  data-testid={`script-remove-${script.id}`}
                  disabled={!!busy}
                  onClick={() => setPendingDelete(script.id)}
                ><Trash2 size={16} /></button>
              </div>
              <p className="script-description">{script.description || "作者未提供描述。"}</p>
              <details className="script-scope">
                <summary>查看匹配规则（{script.matches.length} 个生效范围）</summary>
                <Patterns metadata={script} />
              </details>
              {pendingDelete === script.id && (
                <div className="script-delete-confirm" role="group" aria-label={`确认删除 ${script.name}`}>
                  <p>删除“{script.name}”？已在网页上执行的改动不会自动撤销，请重新加载网页。</p>
                  <div>
                    <button type="button" className="subtle" disabled={!!busy} onClick={() => setPendingDelete(null)}>取消</button>
                    <button type="button" className="subtle danger-button" data-testid="script-confirm-remove" disabled={!!busy} onClick={() => void run(`remove-${script.id}`, async () => {
                      await bridge.invoke("removeUserScript", { id: script.id });
                      setPendingDelete(null);
                    })}>确认删除</button>
                  </div>
                </div>
              )}
            </article>
          ))}
        </div>
      )}
      {scripts.length > 0 && (
        <details className="script-import-secondary" data-testid="script-import-secondary">
          <summary>导入用户脚本<span className="muted">查看源码、预览范围后再安装</span></summary>
          {renderImportCard(true)}
        </details>
      )}
      <div className="info-note script-runtime-note">
        <Shield size={17} />
        <div>
          <strong>轻量用户脚本，不是 Chrome 扩展</strong>
          <p>仅在普通 HTTP(S) 网页的顶层页面中，以普通页面 JavaScript 权限运行，不提供原生桥或文件系统。支持声明的 GM_* 子集：GM_getValue／GM_setValue／GM_deleteValue（每脚本最多 256 KiB 本机存储）、GM_addStyle、GM_addElement、GM_registerMenuCommand（命令显示在页面工具中）。@run-at 支持 document-start／document-end／document-idle；Android 的 document-start 取决于系统 WebView，不支持时回退到页面加载后执行。@require 支持公网 HTTPS 地址（最多 6 条、单个 128 KiB、总计 256 KiB），仅在确认安装时下载并保存在本机，之后运行不再联网；不支持 @resource、远程更新、GM_xmlhttpRequest 等网络或特权接口。</p>
          <p>安装后默认关闭。启用、停用或删除后，需要重新加载网页；删除脚本会同时清除它的 GM 存储。脚本与网页共享主世界，请勿在脚本存储中保存高敏感密钥。</p>
        </div>
      </div>
    </div>
  );
}
