const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { Worker } = require('node:worker_threads');
const ts = require('typescript');
const { CODES, NativeActionError, classifyActionError, encodeActionError, decodeActionError } = require('../shared/action-errors.cjs');
const { buildBackup, encryptBackup } = require('../shared/backup.cjs');
const ui = {};
new Function('exports',ts.transpileModule(fs.readFileSync(path.join(__dirname,'../src/action-errors.ts'),'utf8'),
  {compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022}}).outputText)(ui);

test('native codes survive localized message changes and wire decoding accepts only the fixed version and catalog', () => {
  const java=fs.readFileSync(path.join(__dirname,'../android/app/src/main/java/cn/czzu/mica/ActionErrors.java'),'utf8');
  const javaCodes=java.match(/enum Code\s*\{([^}]+)\}/)[1].match(/[A-Z_]+/g);
  assert.deepEqual(javaCodes,CODES);
  for (const code of CODES) {
    const wire=encodeActionError(new NativeActionError(code,'SECRET https://private.example/ C:\\private',{cause:new Error('SECRET')}));
    assert.deepEqual(wire,{version:1,code});
    assert.equal(decodeActionError(wire).code,code);
    const error=ui.nativeActionError({...wire,message:'SECRET ENOSPC'},'exportBackup');
    assert.equal(error.code,code); assert.equal(error.action,'exportBackup');
    assert.equal(ui.actionError(new Error('MICA_ACTION_ERROR_V1:'+code),'exportBackup').code,code);
    assert.doesNotMatch(error.message+JSON.stringify(error),/SECRET|private|https:/);
  }
  for (const wire of [null,{},'ENOSPC',{version:2,code:'DISK_FULL'}, {version:1,code:'__proto__'},
    {version:1,code:'UNKNOWN',message:'ENOSPC SECRET'}]) {
    assert.equal(ui.nativeActionError(wire).code,'OPERATION_FAILED');
    assert.equal(decodeActionError(wire).code,'OPERATION_FAILED');
  }
  assert.equal(ui.actionError(new Error('MICA_ACTION_ERROR_V1:ENOSPC SECRET')).code,'OPERATION_FAILED');
  assert.equal(classifyActionError({code:'DECRYPT_FAILED',message:'SECRET'}),'OPERATION_FAILED');
});

test('native failures retain authoritative causes while legacy errors stay compatible and bounded', () => {
  const source=new NativeActionError('VAULT_LOCKED','LOCAL_DIAGNOSTIC');
  assert.equal(encodeActionError(new Error('wrapper',{cause:source})).code,'VAULT_LOCKED');
  const cycle=new Error('opaque'); cycle.cause=cycle;
  assert.equal(encodeActionError(cycle).code,'OPERATION_FAILED');
  for (const message of ['回滚失败','ENOSPC','密码本已锁定','口令错误','NETWORK_BLOCKED','列表已更新',
    '文件超过上限','timeout','EACCES','Android bridge unavailable','ECONNRESET','写入失败','格式无效','opaque'])
    assert.equal(classifyActionError(new Error(message)),ui.actionError(new Error(message)).code,message);
});

test('backup worker preserves typed decrypt/input failures and never emits its message or passphrase', async () => {
  const raw=encryptBackup(buildBackup({bookmarks:[]}), 'synthetic-correct-password');
  const run=passphrase=>new Promise((resolve,reject)=>{
    const worker=new Worker(path.join(__dirname,'../desktop/backup-worker.cjs'),{workerData:{op:'parse',raw,passphrase}});
    worker.once('message',resolve);worker.once('error',reject);
  });
  for (const [passphrase,code] of [['synthetic-wrong-password','DECRYPT_FAILED'],['short','INVALID_INPUT']]) {
    const result=await run(passphrase);
    assert.deepEqual(result,{ok:false,error:{version:1,code}});
    assert.doesNotMatch(JSON.stringify(result),/password|passphrase|synthetic|stack|message/);
  }
  assert.equal((await run('synthetic-correct-password')).ok,true);
});

test('backup file writes preserve disk and permission codes instead of swallowing them as a generic save failure', async () => {
  const backup=require('../desktop/backup.cjs'), original=fs.promises.writeFile;
  try {
    for(const [errno,code] of [['ENOSPC','DISK_FULL'],['EACCES','PERMISSION_DENIED'],['EPERM','PERMISSION_DENIED'],['EIO','SAVE_FAILED']]) {
      fs.promises.writeFile=async()=>{throw Object.assign(new Error('PRIVATE_PATH SECRET'),{code:errno});};
      await assert.rejects(backup.writeAsync('synthetic.json','{}'),error=>error.code===code&&
        JSON.stringify(encodeActionError(error))===JSON.stringify({version:1,code}));
    }
  } finally {fs.promises.writeFile=original;}
});

test('authorized IPC errors are code-only, untrusted senders never dispatch, passive credential races remain null', async () => {
  const source=fs.readFileSync(path.join(__dirname,'../desktop/main.cjs'),'utf8');
  const handler=source.slice(source.indexOf('ipcMain.handle("mica:invoke",'));
  let invoke, calls=0, failure;
  const frame={}, sender={mainFrame:frame};
  const context={ipcMain:{handle(_name,fn){invoke=fn;}}, mainWindow:{isDestroyed:()=>false,webContents:sender},
    shutdownPhase:'running',NativeActionError,encodeActionError,
    dispatch:async()=>{calls++;if(failure)throw failure;return null;}};
  vm.runInNewContext(handler,context);
  assert.deepEqual(JSON.parse(JSON.stringify(await invoke({sender:{},senderFrame:frame},'snapshot',{}))),
    {micaError:{version:1,code:'PERMISSION_DENIED'}});
  assert.equal(calls,0);
  failure=new NativeActionError('VAULT_LOCKED','SECRET https://private.example/');
  assert.deepEqual(JSON.parse(JSON.stringify(await invoke({sender,senderFrame:frame},'saveCredential',{}))),
    {micaError:{version:1,code:'VAULT_LOCKED'}});
  assert.equal(await invoke({sender,senderFrame:frame},'credentialHint',{}),null);
  context.shutdownPhase='closing';
  assert.equal((await invoke({sender,senderFrame:frame},'saveCredential',{})).micaError.code,'BRIDGE_UNAVAILABLE');
});
