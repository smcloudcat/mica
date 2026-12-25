const fs = require('node:fs');
const path = require('node:path');
const { normalizeVault, MAX_CREDENTIALS } = require('../shared/credentials.cjs');

const MAX_FILE = 2 * 1024 * 1024;
// Encrypted with the OS key (Electron safeStorage -> Windows DPAPI). Never falls
// back to plaintext; a corrupt or undecryptable file locks the vault in place.
class VaultStore {
  constructor({ safeStorage, file }) {
    this.safeStorage = safeStorage;
    this.file = file;
  }
  available() {
    try { return !!this.safeStorage && this.safeStorage.isEncryptionAvailable(); }
    catch { return false; }
  }
  load() {
    let stat = null;
    try { stat = fs.statSync(this.file); } catch (error) {
      if (error.code === 'ENOENT') return { items: [], locked: !this.available() };
      return { items: [], locked: true };
    }
    if (!stat.isFile() || stat.size > MAX_FILE) return { items: [], locked: true };
    if (!this.available()) return { items: [], locked: true };
    try {
      const raw = fs.readFileSync(this.file, 'utf8').trim();
      const plain = this.safeStorage.decryptString(Buffer.from(raw, 'base64'));
      const parsed = JSON.parse(plain);
      if (!Array.isArray(parsed) || parsed.length > MAX_CREDENTIALS * 2) return { items: [], locked: true };
      return { items: normalizeVault(parsed), locked: false };
    } catch {
      return { items: [], locked: true };
    }
  }
  // 仅加密并校验，不落盘：供跨文件备份事务统一暂存与提交。
  encode(items) {
    if (!this.available()) throw new Error('本机系统加密不可用，未保存密码');
    const rows = normalizeVault(items);
    const cipher = this.safeStorage.encryptString(JSON.stringify(rows));
    const encoded = cipher.toString('base64');
    if (Buffer.byteLength(encoded) > MAX_FILE) throw new Error('密码本数据过大，未保存');
    return { rows, data: Buffer.from(encoded, 'utf8') };
  }
  save(items) {
    const { rows, data } = this.encode(items);
    const tmp = `${this.file}.${process.pid}.tmp`;
    fs.mkdirSync(path.dirname(this.file), { recursive: true });
    fs.writeFileSync(tmp, data, { mode: 0o600 });
    fs.renameSync(tmp, this.file);
    return rows;
  }
}
module.exports = { VaultStore };
