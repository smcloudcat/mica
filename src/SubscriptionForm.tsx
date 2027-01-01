import { useState } from "react";
import { ClipboardPaste, Link2, LoaderCircle, LockKeyhole, Plus } from "lucide-react";

type Draft = { name: string; format: string; password: string; url?: string; yaml?: string };

export function SubscriptionForm({ busy, submit, pasteOnly = false }: { busy: string; submit: (draft: Draft) => Promise<boolean>; pasteOnly?: boolean }) {
  const [paste, setPaste] = useState(pasteOnly);
  const [name, setName] = useState("我的订阅");
  const [source, setSource] = useState("");
  const [format, setFormat] = useState("auto");
  const [password, setPassword] = useState("");
  const encrypted = format === "aes" || format === "age";
  const passwordLabel = format === "age" ? "密码或 AGE 私钥" : format === "aes" ? "解密密码" : "解密密码或 AGE 私钥（可选）";
  const changeSource = (next: boolean) => {
    if (paste === next) return;
    setSource("");
    setPassword("");
    setPaste(next);
  };
  return (
    <form className="subscription-form" autoComplete="off" spellCheck={false} onSubmit={async event => {
      event.preventDefault();
      if (busy || !name.trim() || !source.trim() || (encrypted && !password)) return;
      setPassword("");
      const input = paste ? { yaml: source } : { url: source.trim() };
      if (await submit({ name, format, password, ...input })) {
        setSource("");
        setFormat("auto");
      }
    }}>
      <fieldset disabled={!!busy}>
        <label>订阅名称<input required maxLength={60} value={name} onChange={e => setName(e.target.value)} /></label>
        <div className="segmented" role="group" aria-label="订阅来源">
          <button type="button" disabled={pasteOnly} className={!paste ? 'active' : ''} aria-pressed={!paste} onClick={() => changeSource(false)}><Link2 size={15} />订阅地址</button>
          <button type="button" data-testid="subscription-paste" className={paste ? 'active' : ''} aria-pressed={paste} onClick={() => changeSource(true)}><ClipboardPaste size={15} />粘贴内容</button>
        </div>
        {paste ? <textarea required aria-label="订阅内容" rows={4} maxLength={2097152} placeholder="Clash YAML、节点链接或加密文本"
          value={source} onChange={e => setSource(e.target.value)} /> :
          <input required aria-label="订阅地址" type="url" maxLength={8192} autoComplete="off" placeholder="https://" value={source} onChange={e => setSource(e.target.value)} />}
        <div className="subscription-options">
          <label>订阅格式
            <select aria-label="订阅格式" value={format} onChange={e => { setFormat(e.target.value); setPassword(""); }}>
              <option value="auto">自动识别</option>
              <option value="base64">Base64</option>
              <option value="aes">AES</option>
              <option value="age">AGE</option>
            </select>
          </label>
          {format !== "base64" && <label>{passwordLabel}
            <input type="password" data-testid="subscription-secret" required={encrypted} maxLength={1024}
              autoComplete="new-password" value={password} onChange={e => setPassword(e.target.value)} />
          </label>}
        </div>
        <div className="form-actions">
          <span><LockKeyhole size={14} />仅本机解密，不保存解密密码</span>
          <button className="primary" disabled={!source.trim() || !name.trim() || (encrypted && !password)}>
            {busy === "profile" ? <LoaderCircle size={16} className="spin" /> : <Plus size={16} />}导入订阅
          </button>
        </div>
      </fieldset>
    </form>
  );
}
