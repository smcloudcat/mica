const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const fsp = fs.promises;
const os = require('node:os');
const path = require('node:path');
const { commitFiles, BackupTransactionError } = require('../desktop/fs-txn.cjs');

function workspace(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-fs-txn-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}
function ioWith(overrides = {}) {
  return {
    mkdir: (...args) => fsp.mkdir(...args),
    open: (...args) => fsp.open(...args),
    readFile: (...args) => fsp.readFile(...args),
    rename: (...args) => fsp.rename(...args),
    unlink: (...args) => fsp.unlink(...args),
    ...overrides,
  };
}
const leftovers = dir => fs.readdirSync(dir).filter(name => /\.(txn|restore)$/.test(name));

test('multi-file commit stages durably, then replaces every target together', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json'), b = path.join(dir, 'b.json'), c = path.join(dir, 'c.json');
  fs.writeFileSync(a, 'old-a');
  const synced = [];
  const io = ioWith({
    async open(...args) {
      const handle = await fsp.open(...args);
      const sync = handle.sync.bind(handle);
      handle.sync = async () => { synced.push(path.basename(args[0])); return sync(); };
      return handle;
    },
  });
  const result = await commitFiles([
    { key: 'bookmarks', file: a, data: 'new-a' },
    { key: 'history', file: b, data: Buffer.from('new-b') },
    { key: 'scripts', file: c, data: 'new-c' },
  ], io);
  assert.deepEqual(result.files, ['bookmarks', 'history', 'scripts']);
  assert.equal(fs.readFileSync(a, 'utf8'), 'new-a');
  assert.equal(fs.readFileSync(b, 'utf8'), 'new-b');
  assert.equal(fs.readFileSync(c, 'utf8'), 'new-c');
  assert.equal(synced.length, 3, 'each staged file is fsynced before any rename');
  assert.deepEqual(leftovers(dir), []);
});

test('a staging failure on a later file leaves every target and inode untouched', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json'), b = path.join(dir, 'b.json');
  fs.writeFileSync(a, 'old-a');
  let opened = 0;
  const io = ioWith({
    async open(...args) {
      opened++;
      if (opened === 2) { const error = new Error('no space left on device'); error.code = 'ENOSPC'; throw error; }
      return fsp.open(...args);
    },
  });
  await assert.rejects(
    commitFiles([{ key: 'bookmarks', file: a, data: 'new-a' }, { key: 'history', file: b, data: 'new-b' }], io),
    error => error instanceof BackupTransactionError && error.stage === 'stage' && error.rollbackFailed === false);
  assert.equal(fs.readFileSync(a, 'utf8'), 'old-a');
  assert.equal(fs.existsSync(b), false);
  assert.deepEqual(leftovers(dir), []);
});

test('partial writes and failed syncs leave no staging file blocking an immediate retry', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json'), b = path.join(dir, 'b.json');
  fs.writeFileSync(a, 'old-a');
  const files = [{ file: a, data: 'new-a' }, { file: b, data: 'new-b' }];
  for (const operation of ['writeFile', 'sync']) {
    const io = ioWith({
      async open(file, ...args) {
        const handle = await fsp.open(file, ...args);
        if (file.startsWith(b + '.')) handle[operation] = async () => {
          if (operation === 'writeFile') await handle.write('partial');
          throw Object.assign(new Error('disk full'), { code: 'ENOSPC' });
        };
        return handle;
      },
    });
    await assert.rejects(commitFiles(files, io), error => error.stage === 'stage' && error.cause.code === 'ENOSPC');
    assert.equal(fs.readFileSync(a, 'utf8'), 'old-a');
    assert.equal(fs.existsSync(b), false);
    assert.deepEqual(leftovers(dir), []);
  }
  await commitFiles(files);
  assert.equal(fs.readFileSync(b, 'utf8'), 'new-b');
});

test('exclusive create collisions never remove a pre-existing staging or rollback file', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json'), b = path.join(dir, 'b.json');
  const files = [{ file: a, data: 'new-a' }, { file: b, data: 'new-b' }];
  fs.writeFileSync(a, 'old-a');
  const stage = `${a}.${process.pid}.0.txn`, restore = `${a}.${process.pid}.0.restore`;
  fs.writeFileSync(stage, 'existing');
  await assert.rejects(commitFiles(files), error => error.cause.code === 'EEXIST');
  assert.equal(fs.readFileSync(stage, 'utf8'), 'existing');
  fs.unlinkSync(stage);
  fs.writeFileSync(restore, 'existing');
  const io = ioWith({ async rename(from, to) {
    if (to === b) throw new Error('rename denied');
    return fsp.rename(from, to);
  } });
  await assert.rejects(commitFiles(files, io), error => error.rollbackFailed);
  assert.equal(fs.readFileSync(restore, 'utf8'), 'existing');
});

test('a rename failure rolls back already-replaced files and removes newly created ones', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json'), b = path.join(dir, 'b.json'), c = path.join(dir, 'c.json');
  fs.writeFileSync(a, 'old-a');
  fs.writeFileSync(c, 'old-c');
  const io = ioWith({
    async rename(from, to) {
      if (to === b) { const error = new Error('rename denied'); error.code = 'EPERM'; throw error; }
      return fsp.rename(from, to);
    },
  });
  await assert.rejects(
    commitFiles([
      { key: 'bookmarks', file: a, data: 'new-a' },
      { key: 'history', file: b, data: 'new-b' },
      { key: 'scripts', file: c, data: 'new-c' },
    ], io),
    error => error instanceof BackupTransactionError && error.stage === 'commit' && error.rollbackFailed === false);
  // a was replaced before b failed; it must be restored. c was never attempted and b never existed.
  assert.equal(fs.readFileSync(a, 'utf8'), 'old-a');
  assert.equal(fs.existsSync(b), false);
  assert.equal(fs.readFileSync(c, 'utf8'), 'old-c');
  assert.deepEqual(leftovers(dir), []);
});

test('rollback removes a target that did not exist before the transaction', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json'), b = path.join(dir, 'b.json');
  fs.writeFileSync(b, 'old-b');
  const io = ioWith({
    async rename(from, to) {
      if (to === b) { const error = new Error('rename denied'); error.code = 'EPERM'; throw error; }
      return fsp.rename(from, to);
    },
  });
  await assert.rejects(commitFiles([{ key: 'bookmarks', file: a, data: 'new-a' }, { key: 'history', file: b, data: 'new-b' }], io), BackupTransactionError);
  assert.equal(fs.existsSync(a), false, 'newly created target is removed on rollback');
  assert.equal(fs.readFileSync(b, 'utf8'), 'old-b');
  assert.deepEqual(leftovers(dir), []);
});

test('an unsuccessful rollback is reported instead of claiming atomicity', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json'), b = path.join(dir, 'b.json');
  fs.writeFileSync(a, 'old-a');
  fs.writeFileSync(b, 'old-b');
  let failedOnce = false;
  const io = ioWith({
    async rename(from, to) {
      if (to === b && !failedOnce) { failedOnce = true; const error = new Error('rename denied'); error.code = 'EPERM'; throw error; }
      if (String(from).endsWith('.restore')) { const error = new Error('disk offline'); error.code = 'EIO'; throw error; }
      return fsp.rename(from, to);
    },
  });
  await assert.rejects(
    commitFiles([{ key: 'bookmarks', file: a, data: 'new-a' }, { key: 'history', file: b, data: 'new-b' }], io),
    error => error instanceof BackupTransactionError && error.stage === 'commit' && error.rollbackFailed === true && /未能回滚/.test(error.message));
  assert.deepEqual(leftovers(dir), []);
});

test('duplicate or malformed targets are rejected before touching the filesystem', async t => {
  const dir = workspace(t);
  const a = path.join(dir, 'a.json');
  await assert.rejects(commitFiles([{ key: 'one', file: a, data: '1' }, { key: 'two', file: a, data: '2' }]), /无效或重复/);
  await assert.rejects(commitFiles([{ key: 'bad', file: '', data: '1' }]), /无效或重复/);
  assert.equal(fs.existsSync(a), false);
});
