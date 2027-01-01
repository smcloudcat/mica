const fs = require('node:fs');
const path = require('node:path');
const { NativeActionError } = require('../shared/action-errors.cjs');
const { DEFAULTS, normalize, publicSettings } = require('../shared/translation-settings.cjs');

class TranslationSettings {
  constructor(safeStorage, file) { this.crypto = safeStorage; this.file = file; this.value = { ...DEFAULTS }; this.locked = false; }
  load() {
    try {
      const stat = fs.statSync(this.file);
      if (!stat.isFile() || stat.size > 16384 || !this.crypto.isEncryptionAvailable()) throw new Error();
      this.value = normalize(JSON.parse(this.crypto.decryptString(Buffer.from(fs.readFileSync(this.file, 'utf8'), 'base64'))));
    } catch (error) { if (error.code !== 'ENOENT') this.locked = true; }
  }
  public() { return publicSettings(this.value, this.locked); }
  save(input) {
    if (this.locked || !this.crypto.isEncryptionAvailable()) throw new NativeActionError('VAULT_LOCKED', '本机系统加密不可用或翻译配置已锁定，未保存');
    const next = normalize(input, this.value);
    if (next.autoTranslate && (!this.value.autoTranslate || next.provider !== this.value.provider || next.endpoint !== this.value.endpoint || next.model !== this.value.model) && input.confirmed !== true)
      throw new Error('请先确认自动发送网页正文；AI 接口可能产生费用');
    const cipher = this.crypto.encryptString(JSON.stringify(next)).toString('base64');
    fs.mkdirSync(path.dirname(this.file), { recursive: true });
    const temporary = `${this.file}.${process.pid}.tmp`;
    try { fs.writeFileSync(temporary, cipher, { mode: 0o600 }); fs.renameSync(temporary, this.file); }
    finally { try { fs.unlinkSync(temporary); } catch {} }
    this.value = next;
    return this.public();
  }
}
module.exports = { TranslationSettings };
