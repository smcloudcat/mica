// 跨文件资料事务（0.8.1）：先全部暂存并落盘，再逐个换入；任何一步失败都回滚已换入的文件。
// 所有调用均为异步 fs.promises，避免大资料写入阻塞主进程事件循环；io 可注入用于故障测试。
const fsp = require('node:fs').promises;

class BackupTransactionError extends Error {
  constructor(message, stage, cause, rollbackFailed) {
    super(message);
    this.name = 'BackupTransactionError';
    this.stage = stage;
    this.cause = cause;
    this.rollbackFailed = !!rollbackFailed;
  }
}

async function removeQuietly(io, file) {
  try { await io.unlink(file); } catch { /* Already gone or never created. */ }
}

async function writeDurable(io, file, data, mode) {
  // Only an exclusive open gives this transaction ownership of the temporary file.
  const handle = await io.open(file, 'wx', mode);
  try {
    try {
      await handle.writeFile(data);
      await handle.sync();
    } finally {
      await handle.close();
    }
  } catch (error) {
    await removeQuietly(io, file);
    throw error;
  }
}

async function commitFiles(files, io = fsp) {
  if (!Array.isArray(files) || !files.length) return { files: [] };
  const targets = new Set();
  for (const item of files) {
    if (!item || typeof item.file !== 'string' || !item.file || targets.has(item.file))
      throw new Error('备份事务目标无效或重复');
    targets.add(item.file);
  }
  const staged = [];
  try {
    for (const item of files) {
      if (typeof io.mkdir === 'function') await io.mkdir(require('node:path').dirname(item.file), { recursive: true });
      const stage = `${item.file}.${process.pid}.${staged.length}.txn`;
      await writeDurable(io, stage, item.data, item.mode ?? 0o600);
      staged.push({ item, stage });
    }
    for (const entry of staged) {
      try {
        entry.original = await io.readFile(entry.item.file);
        entry.existed = true;
      } catch (error) {
        if (error && error.code === 'ENOENT') { entry.original = null; entry.existed = false; }
        else throw error;
      }
    }
  } catch (error) {
    for (const entry of staged) await removeQuietly(io, entry.stage);
    throw new BackupTransactionError('本地存储暂存失败，未写入任何资料', 'stage', error, false);
  }
  const committed = [];
  try {
    for (const entry of staged) {
      await io.rename(entry.stage, entry.item.file);
      committed.push(entry);
    }
  } catch (error) {
    let rollbackFailed = false;
    for (const entry of committed.slice().reverse()) {
      try {
        if (entry.existed) {
          const restore = `${entry.item.file}.${process.pid}.${staged.indexOf(entry)}.restore`;
          await writeDurable(io, restore, entry.original, entry.item.mode ?? 0o600);
          try { await io.rename(restore, entry.item.file); }
          catch (error) { await removeQuietly(io, restore); throw error; }
        } else {
          await io.unlink(entry.item.file);
        }
      } catch {
        rollbackFailed = true;
      }
    }
    for (const entry of staged) await removeQuietly(io, entry.stage);
    throw new BackupTransactionError(
      rollbackFailed ? '本地存储提交失败，且部分文件未能回滚' : '本地存储提交失败，已回滚本次已写入的文件',
      'commit', error, rollbackFailed);
  }
  return { files: committed.map(entry => entry.item.key) };
}

module.exports = { commitFiles, BackupTransactionError, writeDurable };
