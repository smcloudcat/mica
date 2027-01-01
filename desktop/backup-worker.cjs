// 备份的线程外工作（0.8.1）：导出时整理、序列化与口令派生（PBKDF2），导入/预览时解密与校验；
// 主进程只负责选文件、修订校验、落盘事务与收结果，不再同步阻塞事件循环。
const { parentPort, workerData } = require('node:worker_threads');
const format = require('../shared/backup.cjs');
const { encodeActionError } = require('../shared/action-errors.cjs');

try {
  if (workerData.op === 'parse') {
    const preview = format.parseBackup(workerData.raw, workerData.passphrase);
    parentPort.postMessage({ ok: true, preview });
  } else {
    const doc = format.exportDocument(workerData.input, workerData.categories);
    const data = format.buildBackup(doc, { encrypted: workerData.encrypted });
    const text = workerData.encrypted
      ? format.encryptBackup(data, workerData.passphrase)
      : JSON.stringify(data);
    const counts = Object.fromEntries(format.CATEGORIES.map(key => [key,
      key === 'settings' ? Object.keys(data.settings).length
        : key === 'startSettings' ? (data.startSettings ? 1 : 0)
          : (data[key]?.length ?? 0)]));
    parentPort.postMessage({ ok: true, text, counts });
  }
} catch (error) {
  parentPort.postMessage({ ok: false, error: encodeActionError(error) });
}
